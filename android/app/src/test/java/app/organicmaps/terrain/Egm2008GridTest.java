package app.organicmaps.terrain;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class Egm2008GridTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final String HEADER="P5\n# Description synthetic fixture\n# Offset -108\n# Scale 0.003\n4320 2161\n65535\n";
  private static final int W=Egm2008Grid.WIDTH,H=Egm2008Grid.HEIGHT;

  private static void writePgm(OutputStream target) throws IOException
  {
    var out=new DataOutputStream(target);
    out.write(HEADER.getBytes(StandardCharsets.US_ASCII));
    for(int y=0;y<H;y++)
      for(int x=0;x<W;x++)
        out.writeChar(y==0?40000:y==H-1?30000:35000+2*y+x);
    out.flush();
  }

  private File pgm() throws IOException
  {
    File file=folder.newFile();
    try(var out=new BufferedOutputStream(new FileOutputStream(file))) { writePgm(out); }
    return file;
  }

  private Egm2008Grid grid() throws IOException
  { try(var in=new FileInputStream(pgm())) { return Egm2008Grid.read(in); } }

  @Test public void cubicReproducesAffineInteriorAndCorrectConversionSign() throws IOException
  {
    var g=grid();
    var point=new TerrainGeometry.Point(60.025,30.025);
    double expected=-108+.003*(35000+2*(90-60.025)*12+30.025*12);
    assertEquals(expected,g.separation(point),1e-10);
    assertEquals(123-expected,g.orthometricHeight(point,123),1e-10);
    var normalized=HeightReference.normalize(new HeightReference.Height(123,TerrainGrid.Datum.WGS84_ELLIPSOID),point,g);
    assertEquals(TerrainGrid.Datum.EGM2008,normalized.datum());
    assertEquals(123-expected,normalized.meters(),1e-10);
    assertThrows(IllegalArgumentException.class,()->g.orthometricHeight(point,Double.NaN));
  }

  @Test public void polesAndDateLineAreConsistent() throws IOException
  {
    var g=grid();
    assertEquals(12,g.separation(new TerrainGeometry.Point(90,80)),1e-10);
    assertEquals(-18,g.separation(new TerrainGeometry.Point(-90,-120)),1e-10);
    assertEquals(g.separation(new TerrainGeometry.Point(45,180)),
        g.separation(new TerrainGeometry.Point(45,-180)),0);
    assertEquals(g.separation(new TerrainGeometry.Point(45,179.999999)),
        g.separation(new TerrainGeometry.Point(45,-179.999999)),1e-6);
  }

  @Test public void invalidHeaderOrTruncatedGridFailsClosed() throws IOException
  {
    for(String header:new String[]{HEADER.replace("4320","4321"),HEADER.replace("0.003","-1"),
        HEADER.replace("65535","255"),HEADER.replace("P5","P2"),
        HEADER.replace("# Offset -108","# Offset -108\n# Offset -108"),HEADER})
      assertThrows(IOException.class,()->Egm2008Grid.read(new ByteArrayInputStream(
          header.getBytes(StandardCharsets.US_ASCII))));
  }

  private File zip() throws IOException
  {
    File file=folder.newFile();
    try(var out=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(file))))
    {
      out.putNextEntry(new ZipEntry("geoids/egm2008-5.pgm"));
      writePgm(out);out.closeEntry();
      out.putNextEntry(new ZipEntry("geoids/readme.txt"));out.write(42);out.closeEntry();
    }
    return file;
  }

  private static byte[] hash(File file) throws Exception
  {
    var md=MessageDigest.getInstance("SHA-256");
    try(var in=new FileInputStream(file))
    {
      byte[] b=new byte[32768];
      for(int n;(n=in.read(b))!=-1;) md.update(b,0,n);
    }
    return md.digest();
  }

  @Test public void pinnedInstallIsIdempotentAndLocalCorruptionFails() throws Exception
  {
    File root=folder.newFolder(),archive=zip();
    byte[] expected=hash(archive);
    assertTrue(Egm2008Resource.install(root,url->{
      assertEquals(Egm2008Resource.url(),url);return new FileInputStream(archive);
    },()->false,expected));
    assertEquals(1,root.list().length);
    assertEquals(12,Egm2008Resource.open(root).separation(new TerrainGeometry.Point(90,0)),1e-10);
    assertFalse(Egm2008Resource.install(root,url->{fail("Unexpected network");return null;},
        ()->false,expected));
    File installed=new File(root,"egm2008-5.esg");
    try(var out=new RandomAccessFile(installed,"rw"))
    {
      // Corrupt an interior sample, not the header or constant pole row.
      long p=installed.length()-2L*W*10;out.seek(p);int value=out.readUnsignedByte();
      out.seek(p);out.writeByte(value^1);
    }
    assertThrows(IOException.class,()->Egm2008Resource.open(root));
    assertThrows(IOException.class,()->Egm2008Resource.install(root,url->{
      fail("Unexpected network");return null;
    },()->false,expected));
    assertTrue(installed.isFile());
  }

  @Test public void untrustedArchiveAndCancellationPublishNothing() throws Exception
  {
    File root=folder.newFolder(),archive=zip();
    byte[] expected=hash(archive);
    assertThrows(IOException.class,()->Egm2008Resource.install(root,url->new FileInputStream(archive),
        ()->false,new byte[32]));
    assertEquals(0,root.list().length);
    assertThrows(InterruptedIOException.class,()->Egm2008Resource.install(root,url->{
      fail("Unexpected network");return null;
    },()->true,expected));
    assertEquals(0,root.list().length);
  }
}
