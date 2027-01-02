// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.zip.CRC32;

/** Independent small canonical stored ZIP64 fixture from real EST4/ESD4
 * bytes. Instrumentation only: no production archive implementation. */
final class ArchiveDocumentFixture
{
  private ArchiveDocumentFixture() {}
  private static byte[] hash(byte[] bytes) throws NoSuchAlgorithmException
  { return MessageDigest.getInstance("SHA-256").digest(bytes); }
  private static void text(DataOutputStream out,String value) throws IOException
  {
    byte[] bytes=value.getBytes(StandardCharsets.UTF_8);
    out.writeInt(bytes.length);out.write(bytes);
  }
  private static void resource(DataOutputStream out,int kind,String key,byte[] bytes)
      throws IOException,NoSuchAlgorithmException
  {
    out.writeByte(kind);text(out,"Copernicus");text(out,key);text(out,"fixture");
    text(out,"Copernicus DEM");text(out,"synthetic");
    out.writeLong(bytes.length);out.write(hash(bytes));out.writeInt(1);out.writeInt(0);
  }
  static void writeMap(File file,String region,byte[] map)
      throws IOException,NoSuchAlgorithmException
  {
    if(map.length==0 || map.length>2*1024*1024) throw new IOException("Map fixture size");
    var manifest=new ByteArrayOutputStream();
    try(var out=new DataOutputStream(manifest))
    {
      out.writeBytes("ESPM1");out.write(new byte[32]);out.writeLong(261105);
      out.writeInt(1);out.writeInt(1);text(out,region);text(out,region);
      out.writeByte(1);text(out,"CoMaps");text(out,region);text(out,"261105");
      text(out,"ODbL-1.0");text(out,"OpenStreetMap contributors; CoMaps");
      out.writeLong(map.length);out.write(hash(map));out.writeInt(1);out.writeInt(0);
      out.flush();out.write(hash(manifest.toByteArray()));
    }
    writeZip(file,manifest.toByteArray(),java.util.List.of(map));
  }
  private static void le(ByteArrayOutputStream out,long value,int count)
  { for(int i=0;i<count;i++) out.write((int)(value>>>(8*i))&255); }
  private record Entry(String name,long size,long crc,long offset) {}
  private static Entry entry(ByteArrayOutputStream out,String name,byte[] data) throws IOException
  {
    var crc=new CRC32();crc.update(data);
    var e=new Entry(name,data.length,crc.getValue(),out.size());
    byte[] ascii=name.getBytes(StandardCharsets.US_ASCII);
    le(out,0x04034b50,4);le(out,45,2);le(out,8,2);le(out,0,2);
    le(out,0,2);le(out,33,2);le(out,0,4);le(out,0xffffffffL,4);le(out,0xffffffffL,4);
    le(out,ascii.length,2);le(out,20,2);out.write(ascii);le(out,1,2);le(out,16,2);
    le(out,0,8);le(out,0,8);out.write(data);
    le(out,0x08074b50,4);le(out,e.crc(),4);le(out,e.size(),8);le(out,e.size(),8);
    return e;
  }
  private static void central(ByteArrayOutputStream out,Entry e) throws IOException
  {
    byte[] ascii=e.name().getBytes(StandardCharsets.US_ASCII);
    le(out,0x02014b50,4);le(out,0x032d,2);le(out,45,2);le(out,8,2);le(out,0,2);
    le(out,0,2);le(out,33,2);le(out,e.crc(),4);le(out,0xffffffffL,4);le(out,0xffffffffL,4);
    le(out,ascii.length,2);le(out,28,2);le(out,0,2);le(out,0,2);le(out,0,2);
    le(out,0x81a40000L,4);le(out,0xffffffffL,4);out.write(ascii);le(out,1,2);le(out,24,2);
    le(out,e.size(),8);le(out,e.size(),8);le(out,e.offset(),8);
  }
  static void write(File file,String record,byte[] data,byte[] metadata)
      throws IOException,NoSuchAlgorithmException
  {
    write(file,java.util.Map.of(record,data),metadata);
  }
  static void write(File file,java.util.Map<String,byte[]> records,byte[] metadata)
      throws IOException,NoSuchAlgorithmException
  {
    var sorted=new java.util.TreeMap<>(records);
    if(sorted.isEmpty() || sorted.size()>4 || metadata.length>4096 ||
        sorted.values().stream().anyMatch(data->data.length>16*1024*1024))
      throw new IOException("Fixture size limit");
    var manifest=new ByteArrayOutputStream();
    try(var out=new DataOutputStream(manifest))
    {
      out.writeBytes("ESPM1");out.write(new byte[32]);out.writeLong(261105);
      out.writeInt(1);out.writeInt(sorted.size()+1);text(out,"Fixture");text(out,"Fixture");
      for(var item:sorted.entrySet()) resource(out,3,item.getKey(),item.getValue());
      resource(out,7,"dataset.esd",metadata);
      out.flush();out.write(hash(manifest.toByteArray()));
    }
    var payloads=new ArrayList<byte[]>(sorted.values());
    payloads.add(metadata);
    writeZip(file,manifest.toByteArray(),payloads);
  }
  private static void writeZip(File file,byte[] manifest,java.util.List<byte[]> payloads) throws IOException
  {
    var zip=new ByteArrayOutputStream();
    var entries=new ArrayList<Entry>();
    entries.add(entry(zip,"manifest.espm",manifest));
    int index=0;
    for(var data:payloads) entries.add(entry(zip,"payload/"+index++ +".bin",data));
    long start=zip.size();
    for(var e:entries) central(zip,e);
    long size=zip.size()-start,footer=zip.size();
    le(zip,0x06064b50,4);le(zip,44,8);le(zip,0x032d,2);le(zip,45,2);
    le(zip,0,4);le(zip,0,4);le(zip,entries.size(),8);le(zip,entries.size(),8);le(zip,size,8);le(zip,start,8);
    le(zip,0x07064b50,4);le(zip,0,4);le(zip,footer,8);le(zip,1,4);
    le(zip,0x06054b50,4);le(zip,0,2);le(zip,0,2);le(zip,0xffff,2);le(zip,0xffff,2);
    le(zip,0xffffffffL,4);le(zip,0xffffffffL,4);le(zip,0,2);
    try(var out=new FileOutputStream(file)) {zip.writeTo(out);}
  }
}
