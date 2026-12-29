package app.organicmaps.terrain;

import java.io.*;
import java.net.URI;
import java.net.URL;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Explicit resource acquisition. Transport must enforce approved HTTPS
 * hosts and redirects. No implicit networking on open or conversion. */
public final class Egm2008Resource
{
  private static final String NAME="egm2008-5.esg";
  private static final String ARCHIVE_SHA256=
      "408f05e0c04a9f2e17b9ea2d27123f936e9dea60128bb3411a272f8ddbe318dd";
  private static final long MAX_ARCHIVE=32L*1024*1024;
  private static final long MAX_PGM=Egm2008Grid.SAMPLE_BYTES+Egm2008Grid.MAX_HEADER;
  private static final int MAGIC=0x45534731; // ESG1
  private static final Object LOCK=new Object();
  private Egm2008Resource() {}

  public static URL url() throws IOException
  {
    return URI.create("https://downloads.sourceforge.net/project/geographiclib/geoids-distrib/egm2008-5.zip").toURL();
  }

  private static MessageDigest digest()
  {
    try { return MessageDigest.getInstance("SHA-256"); }
    catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
  }

  private static byte[] pin(String hex)
  {
    if(hex.length()!=64) throw new IllegalArgumentException("Invalid geoid archive digest");
    byte[] result=new byte[32];
    for(int i=0;i<32;i++) result[i]=(byte)Integer.parseInt(hex.substring(2*i,2*i+2),16);
    return result;
  }

  private static File destination(File directory) throws IOException
  {
    if(directory==null || !directory.isDirectory()) throw new IOException("Geoid directory unavailable");
    File file=new File(directory.getCanonicalFile(),NAME);
    if(!file.getCanonicalFile().equals(file)) throw new IOException("Aliased geoid path");
    return file;
  }

  /** Validates local integrity and parses the complete grid. Never downloads. */
  public static Egm2008Grid open(File directory) throws IOException
  {
    synchronized(LOCK) { return read(destination(directory)); }
  }

  private static Egm2008Grid read(File file) throws IOException
  {
    if(!file.isFile() || file.length()<36+Egm2008Grid.SAMPLE_BYTES ||
        file.length()>36+MAX_PGM) throw new IOException("Invalid geoid resource length");
    try(var in=new DataInputStream(new BufferedInputStream(new FileInputStream(file))))
    {
      if(in.readInt()!=MAGIC) throw new IOException("Unknown geoid resource format");
      byte[] expected=new byte[32];in.readFully(expected);
      var md=digest();
      Egm2008Grid grid=Egm2008Grid.read(new DigestInputStream(in,md));
      if(!MessageDigest.isEqual(expected,md.digest())) throw new IOException("Geoid checksum mismatch");
      return grid;
    }
  }

  private static byte[] copy(InputStream in,OutputStream out,long limit,BooleanSupplier stop)
      throws IOException
  {
    var md=digest();
    byte[] buffer=new byte[32768];long total=0;
    while(true)
    {
      TerrainVisibility.check(stop);
      int n=in.read(buffer);
      if(n<0) break;
      if(n==0 || n>limit-total) throw new IOException("Invalid geoid download length");
      out.write(buffer,0,n);md.update(buffer,0,n);total+=n;
    }
    TerrainVisibility.check(stop);
    if(total==0) throw new IOException("Empty geoid resource");
    return md.digest();
  }

  /** Existing verified resource is reused without a network request.
   * Existing damaged resources are not silently replaced or deleted. */
  public static boolean install(File directory,TerrainDownload.Transport transport,
      BooleanSupplier stop) throws IOException
  { return install(directory,transport,stop,pin(ARCHIVE_SHA256)); }

  static boolean install(File directory,TerrainDownload.Transport transport,
      BooleanSupplier stop,byte[] expectedArchive) throws IOException
  {
    if(transport==null || stop==null || expectedArchive==null || expectedArchive.length!=32)
      throw new IllegalArgumentException("Invalid geoid install");
    synchronized(LOCK)
    {
      TerrainVisibility.check(stop);
      File dest=destination(directory);
      if(dest.exists()) { read(dest);return false; }
      if(directory.getUsableSpace()<MAX_ARCHIVE+MAX_PGM+36)
        throw new IOException("Insufficient space for geoid resource");
      File archive=File.createTempFile(".geoid-archive-",".tmp",directory);
      File stage=null;
      try
      {
        byte[] actual;
        try(var in=transport.open(url());var out=new FileOutputStream(archive))
        {
          if(in==null) throw new IOException("Cannot open geoid download");
          actual=copy(in,out,MAX_ARCHIVE,stop);
        }
        if(!MessageDigest.isEqual(expectedArchive,actual))
          throw new IOException("Geoid archive SHA-256 mismatch");
        stage=File.createTempFile(".geoid-grid-",".tmp",directory);
        byte[] hash;
        try(var zip=new ZipFile(archive))
        {
          ZipEntry pgm=null;
          var entries=zip.entries();int count=0;
          while(entries.hasMoreElements())
          {
            var entry=entries.nextElement();
            if(++count>128) throw new IOException("Too many geoid archive entries");
            if(entry.getName().equals("geoids/egm2008-5.pgm") ||
                entry.getName().equals("egm2008-5.pgm"))
            {
              if(pgm!=null || entry.isDirectory()) throw new IOException("Ambiguous geoid archive");
              pgm=entry;
            }
          }
          if(pgm==null || pgm.getSize()<Egm2008Grid.SAMPLE_BYTES || pgm.getSize()>MAX_PGM)
            throw new IOException("Missing or invalid geoid grid entry");
          try(var in=zip.getInputStream(pgm);var out=new FileOutputStream(stage))
          {
            var header=new DataOutputStream(out);
            header.writeInt(MAGIC);header.write(new byte[32]);
            hash=copy(in,out,MAX_PGM,stop);
            out.getFD().sync();
          }
        }
        try(var out=new RandomAccessFile(stage,"rw"))
        { out.seek(4);out.write(hash);out.getFD().sync(); }
        read(stage);
        TerrainVisibility.check(stop);
        if(dest.exists() || !stage.renameTo(dest)) throw new IOException("Cannot publish geoid grid");
        return true;
      }
      finally
      {
        if(stage!=null && stage.exists()) stage.delete();
        if(archive.exists()) archive.delete();
      }
    }
  }
}
