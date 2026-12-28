package app.organicmaps.terrain;

import java.io.*;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Private, local store of immutable HGT records. Single application process:
 * all instances serialize operations through LOCK. No external writers.
 * A file is published only after sync and readback verification. Directory
 * fsync and power-loss durability are not guaranteed by java.io.File.
 */
public final class TerrainStore
{
  private static final Object LOCK=new Object();
  private static final String MANIFEST="dataset.esd";
  private static final int MAGIC=0x45534431; // ESD1
  private static final int TILE_MAGIC=0x45535431; // EST1
  private static final int HASH=32;
  private static final int HEADER=4+4+4+HASH+HASH;
  private static final int MAX_MANIFEST=4096;
  private static final int MAX_TILES=180*360;
  public static final long MAX_BUDGET=2L*1024*1024*1024*1024;

  public record Description(HgtTerrainSource.Metadata metadata,String attribution,long byteBudget)
  {
    public Description
    {
      if(metadata==null || metadata.datum()==TerrainGrid.Datum.UNKNOWN ||
          attribution==null || attribution.trim().isEmpty() || attribution.length()>512 ||
          byteBudget<2L*metadata.side()*metadata.side()+HEADER || byteBudget>MAX_BUDGET)
        throw new IllegalArgumentException("Invalid dataset description");
    }
  }

  public record Coverage(List<TerrainTileKey> tiles,long recordBytes,long budget,int interruptedImports)
  {
    public Coverage { tiles=List.copyOf(tiles); }
  }

  private final File root;
  private final Description description;
  private final byte[] binding;

  private TerrainStore(File root,Description description,byte[] binding)
  { this.root=root; this.description=description; this.binding=binding; }

  public Description description() { return description; }

  private static MessageDigest digest()
  {
    try { return MessageDigest.getInstance("SHA-256"); }
    catch(NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
  }

  private static File child(File root,String name) throws IOException
  {
    File file=new File(root,name);
    if(!file.getCanonicalFile().equals(file)) throw new IOException("Aliased DEM path: "+name);
    return file;
  }

  private static File[] entries(File root) throws IOException
  {
    File[] files=root.listFiles();
    if(files==null) throw new IOException("DEM directory unavailable");
    return files;
  }

  private static byte[] encode(Description d) throws IOException
  {
    ByteArrayOutputStream bytes=new ByteArrayOutputStream();
    try(var out=new DataOutputStream(bytes))
    {
      out.writeInt(MAGIC);
      out.writeUTF(d.metadata().dataset());
      out.writeUTF(d.metadata().release());
      out.writeUTF(d.metadata().datum().name());
      out.writeInt(d.metadata().side());
      out.writeUTF(d.attribution());
      out.writeLong(d.byteBudget());
    }
    return bytes.toByteArray();
  }

  private static byte[] readManifest(File file) throws IOException
  {
    if(!file.isFile() || file.length()<=HASH || file.length()>MAX_MANIFEST)
      throw new IOException("Invalid DEM manifest length");
    byte[] data=new byte[(int)file.length()-HASH], expected=new byte[HASH];
    try(var in=new DataInputStream(new FileInputStream(file)))
    {
      in.readFully(data);
      in.readFully(expected);
      if(in.read()!=-1 || !MessageDigest.isEqual(digest().digest(data),expected))
        throw new IOException("DEM manifest checksum mismatch");
    }
    return data;
  }

  private static Description decode(byte[] data) throws IOException
  {
    try(var in=new DataInputStream(new ByteArrayInputStream(data)))
    {
      if(in.readInt()!=MAGIC) throw new IOException("Unknown DEM manifest format");
      var metadata=new HgtTerrainSource.Metadata(in.readUTF(),in.readUTF(),
          TerrainGrid.Datum.valueOf(in.readUTF()),in.readInt());
      var result=new Description(metadata,in.readUTF(),in.readLong());
      if(in.read()!=-1) throw new IOException("Trailing DEM manifest data");
      return result;
    }
    catch(IllegalArgumentException ex) { throw new IOException("Invalid DEM manifest",ex); }
  }

  /** Requires an existing empty directory. Never initializes over other data. */
  public static TerrainStore create(File directory,Description description) throws IOException
  {
    if(directory==null || description==null) throw new IllegalArgumentException("Missing dataset");
    synchronized(LOCK)
    {
      File root=directory.getCanonicalFile();
      if(entries(root).length!=0) throw new IOException("DEM directory is not empty");
      byte[] data=encode(description);
      byte[] hash=digest().digest(data);
      if(data.length+HASH>MAX_MANIFEST) throw new IOException("DEM manifest too large");
      File stage=File.createTempFile(".manifest-",".tmp",root);
      try
      {
        try(var stream=new FileOutputStream(stage))
        {
          stream.write(data);
          stream.write(hash);
          stream.getFD().sync();
        }
        if(!MessageDigest.isEqual(hash,digest().digest(readManifest(stage))))
          throw new IOException("Manifest readback mismatch");
        publish(stage,child(root,MANIFEST));
      }
      finally { if(stage.exists()) stage.delete(); }
      return open(root);
    }
  }

  public static TerrainStore open(File directory) throws IOException
  {
    synchronized(LOCK)
    {
      File root=directory.getCanonicalFile();
      byte[] data=readManifest(child(root,MANIFEST));
      return new TerrainStore(root,decode(data),digest().digest(data));
    }
  }

  private void checkBinding() throws IOException
  {
    if(!MessageDigest.isEqual(binding,digest().digest(readManifest(child(root,MANIFEST)))))
      throw new IOException("DEM dataset changed");
  }

  private long payloadBytes() { return 2L*description.metadata().side()*description.metadata().side(); }
  public long tileRecordBytes() { return HEADER+payloadBytes(); }
  private static String recordName(TerrainTileKey key) { return key.fileName()+".est"; }

  private static void publish(File stage,File destination) throws IOException
  {
    if(destination.exists() || !stage.renameTo(destination))
      throw new IOException("Cannot publish DEM record: "+destination.getName());
  }

  /** Inventory is declared file coverage, not proof every sample is valid.
   * Header and length are checked; use verifyAll for full payload integrity. */
  public Coverage coverage() throws IOException
  {
    synchronized(LOCK)
    {
      checkBinding();
      List<TerrainTileKey> keys=new ArrayList<>();
      int interrupted=0;
      for(File file:entries(root))
      {
        String name=file.getName();
        if(name.equals(MANIFEST)) continue;
        if(isStage(name))
        {
          if(!child(root,name).isFile()) throw new IOException("Invalid DEM staging entry");
          interrupted++;
          continue;
        }
        if(!name.endsWith(".hgt.est")) throw new IOException("Unexpected DEM entry: "+name);
        TerrainTileKey key;
        try { key=TerrainTileKey.parse(name.substring(0,name.length()-4)); }
        catch(IllegalArgumentException ex) { throw new IOException("Invalid DEM entry",ex); }
        if(!recordName(key).equals(name) || keys.size()>=MAX_TILES)
          throw new IOException("Invalid DEM inventory");
        try(var in=recordInput(child(root,name))) { readHeader(in,key); }
        keys.add(key);
      }
      keys.sort(Comparator.comparingInt(TerrainTileKey::south).thenComparingInt(TerrainTileKey::west));
      long bytes=keys.size()*tileRecordBytes();
      if(bytes>description.byteBudget()) throw new IOException("DEM dataset exceeds declared budget");
      return new Coverage(keys,bytes,description.byteBudget(),interrupted);
    }
  }

  private static boolean isStage(String name)
  { return name.startsWith(".tile-") && name.endsWith(".tmp"); }

  /** Explicitly remove only interrupted tile staging files, never committed records.
   * Call from an approved maintenance operation, not on open or on query. */
  public int discardInterruptedImports() throws IOException
  {
    synchronized(LOCK)
    {
      coverage();
      int removed=0;
      for(File entry:entries(root))
      {
        if(!isStage(entry.getName())) continue;
        File file=child(root,entry.getName());
        if(!file.isFile() || !file.delete()) throw new IOException("Cannot discard DEM staging file");
        removed++;
      }
      return removed;
    }
  }

  private DataInputStream recordInput(File file) throws IOException
  {
    if(!file.isFile() || file.length()!=tileRecordBytes()) throw new IOException("Invalid DEM record length");
    return new DataInputStream(new BufferedInputStream(new FileInputStream(file)));
  }

  private byte[] readHeader(DataInputStream in,TerrainTileKey key) throws IOException
  {
    if(in.readInt()!=TILE_MAGIC || in.readInt()!=key.south() || in.readInt()!=key.west())
      throw new IOException("DEM record identity mismatch");
    byte[] manifestHash=new byte[HASH], expected=new byte[HASH];
    in.readFully(manifestHash);
    in.readFully(expected);
    if(!MessageDigest.isEqual(binding,manifestHash)) throw new IOException("Wrong DEM dataset");
    return expected;
  }

  /** Verify payload checksum without constructing a grid. */
  private byte[] verifyRecord(File file,TerrainTileKey key) throws IOException
  {
    try(var in=recordInput(file))
    {
      byte[] expected=readHeader(in,key);
      MessageDigest md=digest();
      byte[] buffer=new byte[32768];
      long remaining=payloadBytes();
      while(remaining>0)
      {
        int n=(int)Math.min(buffer.length,remaining);
        in.readFully(buffer,0,n);
        md.update(buffer,0,n);
        remaining-=n;
      }
      byte[] actual=md.digest();
      if(in.read()!=-1 || !MessageDigest.isEqual(expected,actual))
        throw new IOException("DEM payload checksum mismatch: "+key.fileName());
      return actual;
    }
  }

  public void verifyAll() throws IOException
  {
    synchronized(LOCK)
    {
      for(var key:coverage().tiles()) verifyRecord(child(root,recordName(key)),key);
    }
  }

  /**
   * Import an exact unpacked HGT stream; caller owns it. Identical imports are
   * idempotent, different data for an existing key is rejected. No overwrites.
   * Returns true only for a newly published tile.
   */
  public boolean importTile(String name,InputStream input) throws IOException
  {
    if(input==null) throw new IllegalArgumentException("Missing HGT stream");
    TerrainTileKey key=TerrainTileKey.parse(name);
    synchronized(LOCK)
    {
      Coverage inventory=coverage();
      if(inventory.interruptedImports()!=0)
        throw new IOException("Review interrupted DEM imports before importing more");
      File destination=child(root,recordName(key));
      boolean exists=destination.exists();
      if(!exists && inventory.recordBytes()+tileRecordBytes()>description.byteBudget())
        throw new IOException("DEM storage budget exceeded");
      File stage=File.createTempFile(".tile-",".tmp",root);
      try
      {
        MessageDigest md=digest();
        try(var out=new RandomAccessFile(stage,"rw"))
        {
          out.writeInt(TILE_MAGIC);
          out.writeInt(key.south());
          out.writeInt(key.west());
          out.write(binding);
          out.write(new byte[HASH]);
          byte[] buffer=new byte[32768];
          var in=new DataInputStream(input);
          long remaining=payloadBytes();
          while(remaining>0)
          {
            int n=(int)Math.min(buffer.length,remaining);
            in.readFully(buffer,0,n);
            out.write(buffer,0,n);
            md.update(buffer,0,n);
            remaining-=n;
          }
          if(in.read()!=-1) throw new IOException("Trailing HGT data");
          out.seek(HEADER-HASH);
          out.write(md.digest());
          out.getFD().sync();
        }
        byte[] actual=verifyRecord(stage,key);
        checkBinding();
        if(exists)
        {
          if(!MessageDigest.isEqual(actual,verifyRecord(destination,key)))
            throw new IOException("Conflicting DEM tile; existing data preserved");
          return false;
        }
        publish(stage,destination);
        return true;
      }
      finally { if(stage.exists()) stage.delete(); }
    }
  }

  /** Used by a source on cache miss. Checksum is computed during decoding. */
  TerrainGrid readTile(TerrainTileKey key,Runnable beforeDecode) throws IOException
  {
    synchronized(LOCK)
    {
      checkBinding();
      File file=child(root,recordName(key));
      if(!file.exists()) return null;
      try(var in=recordInput(file))
      {
        byte[] expected=readHeader(in,key);
        beforeDecode.run();
        MessageDigest md=digest();
        var stream=new DigestInputStream(in,md);
        TerrainGrid grid=HgtTileReader.read(stream,payloadBytes(),key,description.metadata().datum());
        if(!MessageDigest.isEqual(expected,md.digest())) throw new IOException("DEM payload checksum mismatch");
        return grid;
      }
    }
  }

  public HgtTerrainSource source(long cacheBytes) throws IOException
  { return new HgtTerrainSource(this,cacheBytes); }
}
