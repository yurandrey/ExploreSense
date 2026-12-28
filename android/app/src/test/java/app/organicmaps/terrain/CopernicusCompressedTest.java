package app.organicmaps.terrain;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DeflaterOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class CopernicusCompressedTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final CopernicusDged.Product PRODUCT=CopernicusDged.Product.GLO90;
  private static final TerrainTileKey KEY=new TerrainTileKey(85,30);
  private static final int HEADER=16384,BLOCK=128;
  private static void tag(ByteBuffer b,int id,int type,int count,int value)
  {
    b.putShort((short)id).putShort((short)type).putInt(count);
    if(type==3 && count==1) b.putShort((short)value).putShort((short)0);
    else b.putInt(value);
  }

  private static float sample(int row,int column)
  { return -100.125f+row*.25f+column*.5f; }

  private File fixture(boolean cropped,boolean tiled,boolean predictor,ByteOrder order,
      boolean area,int fault) throws IOException
  { return writeFixture(folder.newFile(),KEY,cropped,tiled,predictor,order,area,fault); }

  static File writeFixture(File file,TerrainTileKey key,boolean cropped,boolean tiled,
      boolean predictor,ByteOrder order,boolean area,int fault) throws IOException
  {
    int rows=PRODUCT.rows-(cropped?1:0),cols=PRODUCT.columns(key)-(cropped?1:0);
    int width=tiled?BLOCK:cols,height=tiled?BLOCK:100;
    int across=(cols+width-1)/width,down=(rows+height-1)/height;
    List<byte[]> blocks=new ArrayList<>();
    for(int by=0;by<down;by++)
      for(int bx=0;bx<across;bx++)
      {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(var zip=new DeflaterOutputStream(bytes))
        {
          int count=tiled?height:Math.min(height,rows-by*height);
          byte[] encoded=new byte[4*width];
          var raw=ByteBuffer.wrap(encoded).order(order);
          for(int y=0;y<count;y++)
          {
            int r=by*height+y;
            raw.clear();
            for(int x=0;x<width;x++)
            {
              int c=bx*width+x;
              float value=r>=rows || c>=cols?0:r==0 && c==1?-32767:sample(r,c);
              if(predictor)
              {
                int bits=Float.floatToIntBits(value);
                for(int p=0;p<4;p++) encoded[p*width+x]=(byte)(bits>>>(24-8*p));
              }
              else raw.putFloat(value);
            }
            if(predictor)
              for(int i=encoded.length-1;i>0;i--) encoded[i]=(byte)(encoded[i]-encoded[i-1]);
            zip.write(encoded);
          }
          if(fault==1 && by==0 && bx==0) zip.write(42);
        }
        byte[] block=bytes.toByteArray();
        if(fault==2 && by==0 && bx==0) block=java.util.Arrays.copyOf(block,block.length-1);
        if(fault==3 && by==0 && bx==0) block=java.util.Arrays.copyOf(block,block.length+1);
        blocks.add(block);
      }
    ByteBuffer b=ByteBuffer.allocate(HEADER).order(order);
    byte endian=(byte)(order==ByteOrder.LITTLE_ENDIAN?'I':'M');
    b.put(endian).put(endian).putShort((short)42).putInt(8);
    b.putShort((short)(tiled?17:16));
    tag(b,254,4,1,0);tag(b,256,4,1,cols);tag(b,257,4,1,rows);tag(b,258,3,1,32);
    tag(b,259,3,1,8);tag(b,262,3,1,1);tag(b,277,3,1,1);tag(b,284,3,1,1);
    tag(b,317,3,1,predictor?3:1);tag(b,339,3,1,3);
    if(tiled)
    {
      tag(b,322,4,1,width);tag(b,323,4,1,height);
      tag(b,324,4,blocks.size(),512);tag(b,325,4,blocks.size(),1024);
    }
    else
    {
      tag(b,273,4,blocks.size(),512);tag(b,278,4,1,height);
      tag(b,279,4,blocks.size(),1024);
    }
    tag(b,33550,12,3,2048);tag(b,33922,12,6,2080);tag(b,34735,3,20,2200);
    b.putInt(cropped?3000:0);
    b.position(3000);b.putShort((short)0).putInt(0); // ignored overview directory
    b.position(512);int offset=HEADER;
    for(byte[] block:blocks) { b.putInt(offset);offset+=block.length; }
    b.position(1024);for(byte[] block:blocks) b.putInt(block.length);
    double dx=1.0/(PRODUCT.columns(key)-1),dy=1.0/(PRODUCT.rows-1);
    b.position(2048);b.putDouble(dx).putDouble(dy).putDouble(0);
    b.position(2080);b.putDouble(0).putDouble(0).putDouble(0)
        .putDouble(key.west()-(area?dx/2:0)).putDouble(key.south()+1+(area?dy/2:0)).putDouble(0);
    b.position(2200);
    for(int v:new int[]{1,1,0,4,1024,0,1,2,1025,0,1,area?1:2,2048,0,1,4326,4096,0,1,3855})
      b.putShort((short)v);
    try(var out=new FileOutputStream(file))
    {
      out.write(b.array());for(byte[] block:blocks) out.write(block);
    }
    return file;
  }

  @Test public void predictorMatchesIndependentGdalEncodedRow()
  {
    // GDAL/libtiff-generated float predictor bytes, same for little and big
    // endian TIFF, for [-100.125, 0, 123.5, -32767].
    byte[] encoded={(byte)194,62,66,(byte)132,2,56,(byte)247,8,65,(byte)192,0,
        (byte)254,2,0,0,0};
    CopernicusDged.undoFloatPredictor(encoded);
    float[] expected={-100.125f,0,123.5f,-32767};
    for(int c=0;c<4;c++)
    {
      int bits=0;
      for(int plane=0;plane<4;plane++) bits=bits<<8 | encoded[plane*4+c]&255;
      assertEquals(expected[c],Float.intBitsToFloat(bits),0);
    }
  }

  @Test public void compressedClosedStripsAndTilesPreserveExactSamples() throws IOException
  {
    for(var order:new ByteOrder[]{ByteOrder.LITTLE_ENDIAN,ByteOrder.BIG_ENDIAN})
      for(boolean tiled:new boolean[]{false,true})
        for(boolean predictor:new boolean[]{false,true})
        {
          var t=CopernicusDged.read(fixture(false,tiled,predictor,order,false,0),KEY,PRODUCT);
          assertEquals(sample(0,0),t.sampleAt(0,0),0);
          assertTrue(Float.isNaN(t.sampleAt(0,1)));
          assertEquals(sample(1200,120),t.sampleAt(1200,120),0);
          assertEquals(sample(629,93),t.sampleAt(629,93),0);
        }
  }

  @Test public void croppedCogNeverInventsRemovedBoundarySamples() throws IOException
  {
    for(boolean area:new boolean[]{false,true})
    {
      File f=fixture(true,true,true,ByteOrder.LITTLE_ENDIAN,area,0);
      assertThrows(IOException.class,()->CopernicusDged.read(f,KEY,PRODUCT));
      var t=CopernicusDged.readCog(f,KEY,PRODUCT);
      assertEquals(sample(1199,119),t.sampleAt(1199,119),0);
      assertTrue(Float.isNaN(t.sampleAt(1200,119)));
      assertTrue(Float.isNaN(t.sampleAt(1199,120)));
      assertTrue(Double.isNaN(t.height(85,30.5)));
      assertTrue(Double.isNaN(t.height(85.5,31)));
      assertEquals(sample(600,60),t.height(85.5,30.5),1e-8);
    }
  }

  @Test public void deflateMustConsumeExactExpandedAndCompressedBytes() throws IOException
  {
    for(int fault=1;fault<=3;fault++)
    {
      File f=fixture(true,true,true,ByteOrder.LITTLE_ENDIAN,false,fault);
      assertThrows(IOException.class,()->CopernicusDged.readCog(f,KEY,PRODUCT));
    }
  }

  @Test public void wrongRegistrationAndUnsupportedPredictorRejected() throws IOException
  {
    File f=fixture(true,true,true,ByteOrder.LITTLE_ENDIAN,false,0);
    assertThrows(IOException.class,()->CopernicusDged.readCog(f,new TerrainTileKey(85,31),PRODUCT));
    try(var out=new RandomAccessFile(f,"rw")) {out.seek(10+8*12+8);out.write(new byte[]{2,0});}
    assertThrows(IOException.class,()->CopernicusDged.readCog(f,KEY,PRODUCT));
  }
}
