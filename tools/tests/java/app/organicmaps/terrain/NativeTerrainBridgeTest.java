// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import app.organicmaps.sdk.terrain.NativeTerrain;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Actual JNI calls on host JVM; the shared library is built from the same
 * JNI source and C++ kernel as the Android target. Not an APK/device test. */
public final class NativeTerrainBridgeTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();

  @Test public void javaStoredTileNativeReadAndLease() throws Exception
  {
    File root=folder.newFolder("terrain-\u00e9");
    var key=new TerrainTileKey(84,30);
    var store=CopernicusStore.create(root,new CopernicusStore.Description(
        CopernicusDged.Product.GLO90,"fixture","\u00a9 DEM \ud83d\uddfa",64L*1024*1024,
        CopernicusStore.Layout.CLOSED_DGED,CopernicusStore.Encoding.UINT16_BLOCKS));
    assertTrue(store.importTile(key,CopernicusCompressedTest.writeFixture(folder.newFile(),
        key,false,true,true,ByteOrder.LITTLE_ENDIAN,false,0)));
    var javaSurface=store.source(65536);
    try(var nativeSurface=new NativeCopernicusSurface(root,65536))
    {
      assertEquals(javaSurface.info(),nativeSurface.info());
      for(var point:new TerrainGeometry.Point[]{new TerrainGeometry.Point(85,30),
          new TerrainGeometry.Point(85,30+1.0/240),new TerrainGeometry.Point(85-127.5/1200,30+127.5/240),
          new TerrainGeometry.Point(82.5,35)})
      {
        var expected=javaSurface.elevation(point);
        var actual=nativeSurface.elevation(point);
        assertEquals(expected.status(),actual.status());
        assertEquals(expected.heightMeters(),actual.heightMeters(),1e-8);
        assertEquals(javaSurface.spacingAt(point),nativeSurface.spacingAt(point));
      }
      assertThrows(IOException.class,()->NativeTerrain.openSurface(root,0));
      nativeSurface.verifyAll();
    }
    try(var opened=NativeTerrain.openSurface(root,0))
    {
      assertThrows(IllegalArgumentException.class,()->opened.elevation(Double.NaN,0));
      assertEquals(NativeTerrain.Status.NO_TILE,opened.elevation(0,0).status());
    }
    var closed=NativeTerrain.openSurface(root,0);
    closed.close();closed.close();
    assertThrows(IllegalStateException.class,()->closed.elevation(85,30));
    try(var out=new RandomAccessFile(new File(root, "N84E030.estb"),"rw"))
    {
      long length=out.length();
      out.seek(length-1);int b=out.readUnsignedByte();
      out.seek(length-1);out.writeByte(b^1);
    }
    try(var damaged=NativeTerrain.openSurface(root,0))
    { assertThrows(IOException.class,damaged::verifyAll); }
  }

  @Test public void geoidAndHandleCapacity() throws Exception
  {
    File file=folder.newFile("egm2008-5.esg");
    byte[] header="P5\n# Offset -108\n# Scale 0.003\n4320 2161\n65535\n".getBytes(StandardCharsets.US_ASCII);
    byte[] pgm=Arrays.copyOf(header,header.length+2*4320*2161);
    for(int i=header.length;i<pgm.length;i+=2) { pgm[i]=(byte)0x9c;pgm[i+1]=0x40; }
    try(var out=Files.newOutputStream(file.toPath()))
    {
      out.write("ESG1".getBytes(StandardCharsets.US_ASCII));
      out.write(MessageDigest.getInstance("SHA-256").digest(pgm));out.write(pgm);
    }
    try(var a=NativeTerrain.openGeoid(file);var b=NativeTerrain.openGeoid(file);
        var c=NativeTerrain.openGeoid(file);var d=NativeTerrain.openGeoid(file))
    {
      for(var grid:new NativeTerrain.Geoid[]{a,b,c,d})
        assertEquals(88,grid.orthometricHeight(60,24,100),1e-8);
      assertThrows(IOException.class,()->NativeTerrain.openGeoid(file));
      assertThrows(IllegalArgumentException.class,()->a.orthometricHeight(60,24,Double.NaN));
    }
    var closed=NativeTerrain.openGeoid(file);
    closed.close();
    assertThrows(IllegalStateException.class,()->closed.orthometricHeight(0,0,100));
    try(var out=new RandomAccessFile(file,"rw"))
    { out.seek(4);int b=out.readUnsignedByte();out.seek(4);out.writeByte(b^1); }
    assertThrows(IOException.class,()->NativeTerrain.openGeoid(file));
  }
}
