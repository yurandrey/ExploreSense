package app.organicmaps.sdk.widget.placepage;

import org.junit.Test;
import static org.junit.Assert.*;

public class ExploreCoordinatesTest
{
  @Test public void decimalAndMinutes()
  {
    assertEquals("56.949600, 24.105200", ExploreCoordinates.decimal(56.9496, 24.1052));
    assertEquals("90° 00.000′ N, 180° 00.000′ W", ExploreCoordinates.decimalMinutes(89.999999, -179.999999));
    assertEquals("geo:-12.250000,14.500000", ExploreCoordinates.geoUri(-12.25, 14.5));
    assertNull(ExploreCoordinates.decimal(Double.NaN, 0));
    assertNull(ExploreCoordinates.decimal(0, 181));
    assertNull(ExploreCoordinates.wgs84ToSk42(0, 0));
  }

  @Test public void compareProjReference()
  {
    // PROJ 9 / EPSG:15865 inverse, followed by Krassovsky TM with 6 degree zones.
    double[][] references = {
      {56.9496,24.1052,56.94978901070084,24.107338897606855,5,6318158.220210383,5323997.337705426},
      {55.7558,37.6173,55.75575895811973,37.61920401754953,7,6182341.213823459,7413307.415161834},
      {59.9343,30.3351,59.93432994310836,30.337382214588672,6,6649866.53311382,6351155.778545084},
      {43.1155,131.8855,43.115178095692634,131.8844349239062,22,4779640.503998718,22734770.41703141},
      {65,179.9,64.99997687653338,179.89680804834455,30,7214593.227919973,30636623.410793807},
      {60,-175,60.00013661291764,-175.00277531904618,31,6655886.577060268,31611435.248845994}
    };
    for (double[] point : references)
    {
      double[] sk = ExploreCoordinates.wgs84ToSk42(point[0], point[1]);
      double[] gk = ExploreCoordinates.gaussKruger(point[0], point[1]);
      assertEquals(point[2], sk[0], 2e-8);
      assertEquals(point[3], sk[1], 2e-8);
      assertEquals(point[4], gk[0], 0);
      assertEquals(point[5], gk[1], 0.1);
      assertEquals(point[6], gk[2], 0.1);
    }
  }
}
