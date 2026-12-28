package app.organicmaps.terrain;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class CopernicusDgedTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final CopernicusDged.Product PRODUCT=CopernicusDged.Product.GLO90;
  private static final TerrainTileKey KEY=new TerrainTileKey(60,30);
  private static final int PIXELS=4096;

  private static void tag(ByteBuffer b,int id,int type,int count,int value)
  {
    b.putShort((short)id).putShort((short)type).putInt(count);
    if(type==3 && count==1) b.putShort((short)value).putShort((short)0);
    else b.putInt(value);
  }

  private static File fixture(File dir,TerrainTileKey key,ByteOrder order,boolean voidLast)
      throws IOException
  {
    int rows=PRODUCT.rows,cols=PRODUCT.columns(key),firstRows=600;
    int firstBytes=4*cols*firstRows,secondBytes=4*cols*(rows-firstRows);
    ByteBuffer b=ByteBuffer.allocate(PIXELS).order(order);
    byte endian=(byte)(order==ByteOrder.LITTLE_ENDIAN?'I':'M');
    b.put(endian).put(endian).putShort((short)42).putInt(8);
    b.putShort((short)15);
    tag(b,256,4,1,cols);tag(b,257,4,1,rows);tag(b,258,3,1,32);
    tag(b,259,3,1,1);tag(b,262,3,1,1);
    tag(b,273,4,2,512);tag(b,277,3,1,1);tag(b,278,4,1,firstRows);
    tag(b,279,4,2,520);tag(b,284,3,1,1);tag(b,339,3,1,3);
    tag(b,33550,12,3,544);tag(b,33922,12,6,576);
    tag(b,34735,3,20,640);tag(b,42113,2,7,700);
    b.putInt(0);
    b.position(512);b.putInt(PIXELS).putInt(PIXELS+firstBytes).putInt(firstBytes).putInt(secondBytes);
    b.position(544);b.putDouble(1.0/(cols-1)).putDouble(1.0/(rows-1)).putDouble(0);
    b.position(576);b.putDouble(0).putDouble(0).putDouble(0)
        .putDouble(key.west()).putDouble(key.south()+1).putDouble(0);
    b.position(640);
    for(int v:new int[]{1,1,0,4,1024,0,1,2,1025,0,1,2,2048,0,1,4326,4096,0,1,3855})
      b.putShort((short)v);
    b.position(700);b.put(new byte[]{45,51,50,55,54,55,0});
    File file=new File(dir,key.fileName().replace(".hgt",".tif"));
    try(var out=new FileOutputStream(file))
    {
      out.write(b.array());
      ByteBuffer row=ByteBuffer.allocate(4*cols).order(order);
      for(int r=0;r<rows;r++)
      {
        row.clear();
        for(int c=0;c<cols;c++)
          row.putFloat(voidLast && r==rows-1 && c==cols-1?-32767:
              -100.125f+r*.25f+c*.5f);
        out.write(row.array());
      }
    }
    return file;
  }

  private static void patch(File f,long offset,byte[] bytes) throws IOException
  {
    try(var out=new RandomAccessFile(f,"rw")) {out.seek(offset);out.write(bytes);}
  }

  @Test public void latitudeBandsAreRectangularAndSymmetric()
  {
    int[] lat={0,49,50,60,70,80,85,89};
    int[] widths={3601,3601,2401,1801,1201,721,361,361};
    for(int i=0;i<lat.length;i++)
    {
      assertEquals(widths[i],CopernicusDged.Product.GLO30.columns(new TerrainTileKey(lat[i],0)));
      assertEquals(widths[i],CopernicusDged.Product.GLO30.columns(new TerrainTileKey(-lat[i]-1,0)));
    }
    assertEquals(601,PRODUCT.columns(KEY));
  }

  @Test public void nativeFloatValuesAndBilinearInterpolationBothByteOrders() throws IOException
  {
    for(var order:new ByteOrder[]{ByteOrder.LITTLE_ENDIAN,ByteOrder.BIG_ENDIAN})
    {
      var t=CopernicusDged.read(fixture(folder.newFolder(),KEY,order,true),KEY,PRODUCT);
      assertEquals(1201,t.rows());assertEquals(601,t.columns());
      assertEquals(-100.125,t.height(61,30),0);
      assertEquals(199.875,t.height(60.5,30.5),1e-8);
      assertEquals(-99.75,t.height(61-.5/1200,30+.5/600),1e-8);
      assertTrue(Double.isNaN(t.height(60,31)));
      assertEquals(499.375,t.height(60,31-1.0/600),1e-8);
      assertTrue(Double.isNaN(t.height(59.99,30)));
      assertEquals(4L*1201*601,t.sampleBytes());
    }
  }

  @Test public void incorrectGridAndResolutionAreRejected() throws IOException
  {
    File f=fixture(folder.newFolder(),KEY,ByteOrder.LITTLE_ENDIAN,false);
    assertThrows(IOException.class,()->CopernicusDged.read(f,new TerrainTileKey(60,31),PRODUCT));
    assertThrows(IOException.class,()->CopernicusDged.read(f,KEY,CopernicusDged.Product.GLO30));
    patch(f,640+8+8+6,new byte[]{1,0}); // RasterPixelIsArea
    assertThrows(IOException.class,()->CopernicusDged.read(f,KEY,PRODUCT));
  }

  @Test public void compressionTruncationAndOverlappingStripsRejected() throws IOException
  {
    File f=fixture(folder.newFolder(),KEY,ByteOrder.LITTLE_ENDIAN,false);
    patch(f,10+3*12+8,new byte[]{8,0}); // DEFLATE, not supported here
    assertThrows(IOException.class,()->CopernicusDged.read(f,KEY,PRODUCT));
    patch(f,10+3*12+8,new byte[]{1,0});
    patch(f,516,ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(PIXELS).array());
    assertThrows(IOException.class,()->CopernicusDged.read(f,KEY,PRODUCT));
    f=fixture(f.getParentFile(),KEY,ByteOrder.LITTLE_ENDIAN,false);
    final File truncated=f;
    try(var out=new RandomAccessFile(truncated,"rw")) {out.setLength(out.length()-1);}
    assertThrows(IOException.class,()->CopernicusDged.read(truncated,KEY,PRODUCT));
  }

  @Test public void localSourceKeepsDatumAndNativeResolutionAndMissingDistinct() throws IOException
  {
    File dir=folder.newFolder();
    fixture(dir,KEY,ByteOrder.LITTLE_ENDIAN,true);
    var source=new CopernicusTerrainSource(dir,PRODUCT,"synthetic","fixture",8L*1024*1024);
    assertEquals(TerrainGrid.Datum.EGM2008,source.info().datum());
    assertEquals(1.0/600,source.nativeLongitudeSpacing(KEY),0);
    assertEquals(1.0/1200,source.info().longitudeSpacingDegrees(),0);
    assertEquals(199.875,source.elevation(new TerrainGeometry.Point(60.5,30.5)).heightMeters(),1e-8);
    assertEquals(4L*1201*601,source.cachedSampleBytes());
    assertEquals(TerrainSurface.Status.NO_DATA,
        source.elevation(new TerrainGeometry.Point(60,31)).status());
    assertEquals(TerrainSurface.Status.NO_TILE,
        source.elevation(new TerrainGeometry.Point(60.5,31.1)).status());
    assertEquals(4L*1201*601,source.cachedSampleBytes());
    source.clearCache();assertEquals(0,source.cachedSampleBytes());
    var result=TerrainProfile.calculate(source,java.util.List.of(new TerrainGeometry.Point(60.5,30.5)),
        30,1,()->false);
    assertTrue(result.statistics().complete());
    assertEquals(TerrainGrid.Datum.EGM2008,result.source().datum());
  }
}
