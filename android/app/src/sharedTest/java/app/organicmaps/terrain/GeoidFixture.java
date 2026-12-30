// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/** Deterministic complete ESG1 fixture; not actual EGM2008 reference data. */
final class GeoidFixture
{
  private GeoidFixture() {}
  static void write(File file,boolean affine) throws Exception
  {
    byte[] header="P5\n# Offset -108\n# Scale 0.003\n4320 2161\n65535\n".getBytes(StandardCharsets.US_ASCII);
    byte[] pgm=Arrays.copyOf(header,header.length+2*4320*2161);
    int i=header.length;
    for(int y=0;y<2161;y++)
      for(int x=0;x<4320;x++)
      {
        int value=!affine || y==0?40000:y==2160?30000:35000+2*y+x;
        pgm[i++]=(byte)(value>>>8);pgm[i++]=(byte)value;
      }
    try(var out=new FileOutputStream(file))
    {
      out.write("ESG1".getBytes(StandardCharsets.US_ASCII));
      out.write(MessageDigest.getInstance("SHA-256").digest(pgm));out.write(pgm);
    }
  }
  static void corrupt(File file) throws IOException
  {
    long modified=file.lastModified();
    try(var out=new java.io.RandomAccessFile(file,"rw"))
    { out.seek(4);int b=out.readUnsignedByte();out.seek(4);out.writeByte(b^1); }
    // Ensure the change is observable even on coarse timestamp filesystems.
    if(!file.setLastModified(modified+10000)) throw new IOException("Fixture timestamp");
  }
}
