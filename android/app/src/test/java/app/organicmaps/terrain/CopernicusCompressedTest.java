package app.organicmaps.terrain;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class CopernicusCompressedTest
{
  @Rule public TemporaryFolder folder=new TemporaryFolder();
  private static final CopernicusDged.Product PRODUCT=CopernicusDged.Product.GLO90;
  private static final TerrainTileKey KEY=new TerrainTileKey(85,30);
  private static float sample(int row,int column)
  { return CopernicusTiffFixture.sample(row,column); }

  private File fixture(boolean cropped,boolean tiled,boolean predictor,ByteOrder order,
      boolean area,int fault) throws IOException
  { return writeFixture(folder.newFile(),KEY,cropped,tiled,predictor,order,area,fault); }

  static File writeFixture(File file,TerrainTileKey key,boolean cropped,boolean tiled,
      boolean predictor,ByteOrder order,boolean area,int fault) throws IOException
  { return CopernicusTiffFixture.writeFixture(file,key,cropped,tiled,predictor,order,area,fault); }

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
