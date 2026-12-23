package app.organicmaps.maplayer;

import app.organicmaps.sdk.widget.placepage.ExploreCoordinates;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.decoder.Decoder;
import org.junit.Test;
import static org.junit.Assert.*;

public class PointQrTest
{
  @Test public void roundTrip() throws Exception
  {
    for (double[] point : new double[][] {{0, 0}, {56.9496, 24.1052}, {-33.9, 151.2}, {90, -180}})
    {
      String uri = ExploreCoordinates.geoUri(point[0], point[1]);
      BitMatrix full = PointQrDialog.encode(uri);
      int[] box = full.getEnclosingRectangle();
      assertNotNull(box);
      assertTrue(box[0] >= 4 && box[1] >= 4);
      BitMatrix symbol = new BitMatrix(box[2], box[3]);
      for (int y = 0; y < box[3]; y++)
        for (int x = 0; x < box[2]; x++)
          if (full.get(box[0] + x, box[1] + y))
            symbol.set(x, y);
      assertEquals(uri, new Decoder().decode(symbol).getText());
    }
  }
}
