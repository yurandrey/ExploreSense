package app.organicmaps.terrain;

import java.io.*;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Private, local store of immutable rectangular float DEM records. Single application process:
 * all instances serialize operations through LOCK. No external writers.
 * A file is published only after sync and readback verification. Directory
 * fsync and power-loss durability are not guaranteed by java.io.File.
 */
public final class CopernicusStore
{
  private static final Object LOCK=new Object();
  private static final String MANIFEST="dataset.esd";
  private static final int MAGIC=0x45534432; // ESD2
  private static final int TILE_MAGIC=0x45535432; // EST2
  private static final int COG_MAGIC=0x45534433; // ESD3
  private static final int COG_TILE_MAGIC=0x45535433; // EST3
  private static final int BLOCK_MAGIC=0x45534434; // ESD4
  private static final int BLOCK_TILE_MAGIC=0x45535434; // EST4
  private static final int HASH=32;
  private static final int HEADER=4+4+4+HASH+HASH;
  private static final int MAX_MANIFEST=4096;
  private static final int MAX_TILES=180*360;
  public static final long MAX_BUDGET=2L*1024*1024*1024*1024;

  public enum Layout { CLOSED_DGED, CROPPED_COG }
  public enum Encoding { FLOAT32, UINT16_BLOCKS }

  public record Description(CopernicusDged.Product product,String release,String attribution,long byteBudget,
      Layout layout,Encoding encoding)
  {
    public Description(CopernicusDged.Product product,String release,String attribution,long byteBudget,
        Layout layout)
    { this(product,release,attribution,byteBudget,layout,Encoding.FLOAT32); }

    public Description(CopernicusDged.Product product,String release,String attribution,long byteBudget)
    { this(product,release,attribution,byteBudget,Layout.CLOSED_DGED); }

    public Description
    {
      if(layout==null || encoding==null || product==null || release==null || release.trim().isEmpty() || release.length()>128 ||
          attribution==null || attribution.trim().isEmpty() || attribution.length()>512 ||
          byteBudget<maximumRecordBytes(product,new TerrainTileKey(89,0),encoding) ||
          byteBudget>MAX_BUDGET)
        throw new IllegalArgumentException("Invalid Copernicus dataset description");
    }
  }

  public record Coverage(List<TerrainTileKey> tiles,long recordBytes,long budget,int interruptedImports)
  {
    public Coverage { tiles=List.copyOf(tiles); }
  }

  private final File root;
  private final Description description;
  private final byte[] binding;

  private CopernicusStore(File root,Description description,byte[] binding)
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
      out.writeInt(d.encoding()==Encoding.UINT16_BLOCKS?BLOCK_MAGIC:
          d.layout()==Layout.CROPPED_COG?COG_MAGIC:MAGIC);
      if(d.encoding()==Encoding.UINT16_BLOCKS) out.writeUTF(d.layout().name());
      out.writeUTF(d.product().name());
      out.writeUTF(d.release());
      out.writeUTF(TerrainGrid.Datum.EGM2008.name());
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
      int magic=in.readInt();
      Layout layout;
      if(magic==MAGIC) layout=Layout.CLOSED_DGED;
      else if(magic==COG_MAGIC) layout=Layout.CROPPED_COG;
      else if(magic==BLOCK_MAGIC) layout=Layout.valueOf(in.readUTF());
      else throw new IOException("Unknown DEM manifest format");
      var product=CopernicusDged.Product.valueOf(in.readUTF());
      String release=in.readUTF();
      if(!TerrainGrid.Datum.EGM2008.name().equals(in.readUTF()))
        throw new IOException("Wrong Copernicus vertical datum");
      var result=new Description(product,release,in.readUTF(),in.readLong(),layout,
          magic==BLOCK_MAGIC?Encoding.UINT16_BLOCKS:Encoding.FLOAT32);
      if(in.read()!=-1) throw new IOException("Trailing DEM manifest data");
      return result;
    }
    catch(IllegalArgumentException ex) { throw new IOException("Invalid DEM manifest",ex); }
  }

  /** Requires an existing empty directory. Never initializes over other data. */
  public static CopernicusStore create(File directory,Description description) throws IOException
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

  public static CopernicusStore open(File directory) throws IOException
  {
    synchronized(LOCK)
    {
      File root=directory.getCanonicalFile();
      byte[] data=readManifest(child(root,MANIFEST));
      return new CopernicusStore(root,decode(data),digest().digest(data));
    }
  }

  private void checkBinding() throws IOException
  {
    if(!MessageDigest.isEqual(binding,digest().digest(readManifest(child(root,MANIFEST)))))
      throw new IOException("DEM dataset changed");
  }

  private long payloadBytes(TerrainTileKey key)
  { return 4L*description.product().rows*description.product().columns(key); }
  public static long maximumRecordBytes(CopernicusDged.Product product,TerrainTileKey key,Encoding encoding)
  {
    return HEADER+(encoding==Encoding.UINT16_BLOCKS?
        TerrainBlockFile.maximumBytes(product.rows,product.columns(key)):
        4L*product.rows*product.columns(key));
  }
  public boolean blocked() { return description.encoding()==Encoding.UINT16_BLOCKS; }
  public long tileRecordBytes(TerrainTileKey key)
  { return maximumRecordBytes(description.product(),key,description.encoding()); }
  private String extension() { return blocked()?".estb":description.layout()==Layout.CROPPED_COG?".estc":".estf"; }
  private String recordName(TerrainTileKey key) { return key.fileName().replace(".hgt",extension()); }
  private int tileMagic() { return blocked()?BLOCK_TILE_MAGIC:description.layout()==Layout.CROPPED_COG?COG_TILE_MAGIC:TILE_MAGIC; }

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
      long bytes=0;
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
        if(!name.endsWith(extension())) throw new IOException("Unexpected DEM entry: "+name);
        TerrainTileKey key;
        try { key=TerrainTileKey.parse(name.substring(0,name.length()-5)+".hgt"); }
        catch(IllegalArgumentException ex) { throw new IOException("Invalid DEM entry",ex); }
        if(!recordName(key).equals(name) || keys.size()>=MAX_TILES)
          throw new IOException("Invalid DEM inventory");
        File record=child(root,name);
        if(blocked()) { try(var reader=openBlocks(record,key)) { reader.rows(); } }
        else { try(var in=recordInput(record,key)) { readHeader(in,key); } }
        bytes+=record.length();
        keys.add(key);
      }
      keys.sort(Comparator.comparingInt(TerrainTileKey::south).thenComparingInt(TerrainTileKey::west));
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

  private DataInputStream recordInput(File file,TerrainTileKey key) throws IOException
  {
    if(!file.isFile() || file.length()!=tileRecordBytes(key)) throw new IOException("Invalid DEM record length");
    return new DataInputStream(new BufferedInputStream(new FileInputStream(file)));
  }

  private byte[] readHeader(DataInputStream in,TerrainTileKey key) throws IOException
  {
    if(in.readInt()!=tileMagic() || in.readInt()!=key.south() || in.readInt()!=key.west())
      throw new IOException("DEM record identity mismatch");
    byte[] manifestHash=new byte[HASH], expected=new byte[HASH];
    in.readFully(manifestHash);
    in.readFully(expected);
    if(!MessageDigest.isEqual(binding,manifestHash)) throw new IOException("Wrong DEM dataset");
    return expected;
  }

  private TerrainBlockFile openBlocks(File file,TerrainTileKey key) throws IOException
  {
    if(!file.isFile() || file.length()>tileRecordBytes(key) || file.length()<=HEADER)
      throw new IOException("Invalid compressed DEM record length");
    byte[] expected;
    try(var in=new DataInputStream(new FileInputStream(file))) { expected=readHeader(in,key); }
    var reader=new TerrainBlockFile(file,HEADER);
    if(reader.rows()!=description.product().rows || reader.columns()!=description.product().columns(key) ||
        !MessageDigest.isEqual(expected,reader.indexHash()))
    {
      reader.close();
      throw new IOException("DEM block index binding mismatch");
    }
    return reader;
  }

  private void checkBoundary(char[] values,TerrainTileKey key,int by,int bx) throws IOException
  {
    if(description.layout()!=Layout.CROPPED_COG) return;
    int side=TerrainHeightCodec.BLOCK_SIDE;
    int rows=description.product().rows,cols=description.product().columns(key);
    int nr=Math.min(side,rows-by*side),nc=Math.min(side,cols-bx*side);
    if(by*side+nr==rows)
      for(int c=0;c<nc;c++)
        if(values[(nr-1)*nc+c]!=TerrainHeightCodec.NO_DATA) throw new IOException("Invalid cropped south boundary");
    if(bx*side+nc==cols)
      for(int r=0;r<nr;r++)
        if(values[r*nc+nc-1]!=TerrainHeightCodec.NO_DATA) throw new IOException("Invalid cropped east boundary");
  }

  /** Compare canonical quantized codes, not compressor-specific bytes. */
  private byte[] verifyBlocks(File file,TerrainTileKey key) throws IOException
  {
    try(var reader=openBlocks(file,key))
    {
      MessageDigest md=digest();
      for(int by=0;by<reader.blockRows();by++)
        for(int bx=0;bx<reader.blockColumns();bx++)
        {
          char[] codes=reader.readBlock(by,bx);
          checkBoundary(codes,key,by,bx);
          var buffer=java.nio.ByteBuffer.allocate(codes.length*2);
          for(char code:codes) buffer.putChar(code);
          md.update(buffer.array());
        }
      return md.digest();
    }
  }

  boolean containsBlocks(TerrainTileKey key) throws IOException
  {
    synchronized(LOCK)
    {
      checkBinding();
      File file=child(root,recordName(key));
      return file.exists();
    }
  }

  char[] readBlock(TerrainTileKey key,int by,int bx) throws IOException
  {
    synchronized(LOCK)
    {
      checkBinding();
      try(var reader=openBlocks(child(root,recordName(key)),key))
      {
        char[] values=reader.readBlock(by,bx);
        checkBoundary(values,key,by,bx);
        return values;
      }
    }
  }

  private void writeBlocks(File stage,TerrainTileKey key,CopernicusDged.Tile tile) throws IOException
  {
    try(var out=new RandomAccessFile(stage,"rw"))
    {
      out.writeInt(tileMagic());out.writeInt(key.south());out.writeInt(key.west());
      out.write(binding);out.write(new byte[HASH]);
    }
    TerrainBlockFile.write(stage,tile,HEADER);
    byte[] hash;
    try(var reader=new TerrainBlockFile(stage,HEADER)) { hash=reader.indexHash(); }
    try(var out=new RandomAccessFile(stage,"rw"))
    {
      out.seek(HEADER-HASH);out.write(hash);out.getFD().sync();
    }
  }

  /** Verify payload checksum without constructing a grid. */
  private byte[] verifyRecord(File file,TerrainTileKey key) throws IOException
  {
    if(blocked()) return verifyBlocks(file,key);
    try(var in=recordInput(file,key))
    {
      byte[] expected=readHeader(in,key);
      MessageDigest md=digest();
      byte[] buffer=new byte[32768];
      long remaining=payloadBytes(key);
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

  /** Import a local original DGED file. The supplied key is checked against
   * the actual TIFF registration. Only canonical float samples are retained.
   * Caller must keep the original file stable during the import. */
  public boolean importTile(TerrainTileKey key,File input) throws IOException
  {
    if(input==null || key==null) throw new IllegalArgumentException("Missing DGED input");
    synchronized(LOCK)
    {
      Coverage inventory=coverage();
      if(inventory.interruptedImports()!=0)
        throw new IOException("Review interrupted DEM imports before importing more");
      File destination=child(root,recordName(key));
      boolean exists=destination.exists();
      if(!blocked() && !exists && inventory.recordBytes()+tileRecordBytes(key)>description.byteBudget())
        throw new IOException("DEM storage budget exceeded");
      var tile=description.layout()==Layout.CROPPED_COG?
          CopernicusDged.readCog(input,key,description.product()):
          CopernicusDged.read(input,key,description.product());
      File stage=File.createTempFile(".tile-",".tmp",root);
      try
      {
        if(blocked()) writeBlocks(stage,key,tile);
        else
        {
        MessageDigest md=digest();
        try(var out=new RandomAccessFile(stage,"rw"))
        {
          out.writeInt(tileMagic());
          out.writeInt(key.south());out.writeInt(key.west());
          out.write(binding);out.write(new byte[HASH]);
          byte[] row=new byte[4*tile.columns()];
          var buffer=java.nio.ByteBuffer.wrap(row);
          for(int r=0;r<tile.rows();r++)
          {
            if(Thread.currentThread().isInterrupted())
              throw new InterruptedIOException("DEM import cancelled");
            buffer.clear();
            for(int c=0;c<tile.columns();c++)
              buffer.putInt(Float.floatToIntBits(tile.sampleAt(r,c)));
            out.write(row);md.update(row);
          }
          out.seek(HEADER-HASH);out.write(md.digest());out.getFD().sync();
        }
        }
        byte[] actual=verifyRecord(stage,key);
        checkBinding();
        if(exists)
        {
          if(!MessageDigest.isEqual(actual,verifyRecord(destination,key)))
            throw new IOException("Conflicting DEM tile; existing data preserved");
          return false;
        }
        if(Thread.currentThread().isInterrupted())
          throw new InterruptedIOException("DEM import cancelled");
        if(inventory.recordBytes()+stage.length()>description.byteBudget())
          throw new IOException("DEM storage budget exceeded");
        publish(stage,destination);
        return true;
      }
      finally { if(stage.exists()) stage.delete(); }
    }
  }

  /** Used by a source on cache miss. Checksum is computed during decoding. */
  CopernicusDged.Tile readTile(TerrainTileKey key,Runnable beforeDecode) throws IOException
  {
    synchronized(LOCK)
    {
      if(blocked()) throw new IOException("Use block access for compressed DEM");
      checkBinding();
      File file=child(root,recordName(key));
      if(!file.exists()) return null;
      try(var in=recordInput(file,key))
      {
        byte[] expected=readHeader(in,key);
        beforeDecode.run();
        MessageDigest md=digest();
        var stream=new DigestInputStream(in,md);
        var grid=CopernicusDged.readPayload(new DataInputStream(stream),key,description.product());
        if(stream.read()!=-1) throw new IOException("Trailing float DEM record data");
        if(!MessageDigest.isEqual(expected,md.digest())) throw new IOException("DEM payload checksum mismatch");
        if(description.layout()==Layout.CROPPED_COG)
        {
          for(int r=0;r<grid.rows();r++)
            if(!Float.isNaN(grid.sampleAt(r,grid.columns()-1)))
              throw new IOException("Invalid cropped east boundary");
          for(int c=0;c<grid.columns();c++)
            if(!Float.isNaN(grid.sampleAt(grid.rows()-1,c)))
              throw new IOException("Invalid cropped south boundary");
        }
        return grid;
      }
    }
  }

  public CopernicusTerrainSource source(long cacheBytes) throws IOException
  { return new CopernicusTerrainSource(this,cacheBytes); }

  /** Presence-only regional inventory; exact native record sizes by latitude. */
  public TerrainRegion.Plan plan(TerrainRegion region) throws IOException
  {
    if(region==null) throw new IllegalArgumentException("Missing terrain region");
    var coverage=coverage();
    var present=new java.util.HashSet<>(coverage.tiles());
    List<TerrainTileKey> installed=new ArrayList<>(),missing=new ArrayList<>();
    long needed=0;
    for(var key:region.tiles())
      if(present.contains(key)) installed.add(key);
      else { missing.add(key);needed+=tileRecordBytes(key); }
    return new TerrainRegion.Plan(installed,missing,needed,coverage.budget()-coverage.recordBytes());
  }
}
