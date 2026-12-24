package app.organicmaps.sdk.external;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;

public class Nmea0183Test
{
  private static final String GGA = "$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47";
  private static final String RMC = "$GPRMC,123519,A,4807.038,N,01131.000,E,022.4,084.4,230394,003.1,W*6A";

  private static String frame(String body)
  {
    int checksum = 0;
    for (int i = 0; i < body.length(); i++) checksum ^= body.charAt(i);
    return "$" + body + "*" + String.format(Locale.ROOT, "%02X", checksum);
  }

  @Test public void knownGgaAndRmc()
  {
    Nmea0183.Sentence gga = Nmea0183.parse(GGA);
    assertNotNull(gga);
    assertTrue(gga.positionValid);
    assertEquals(48.1173, gga.latitude, 0.000001);
    assertEquals(11.5166666667, gga.longitude, 0.000001);
    assertEquals(8, gga.satellitesUsed);
    assertEquals(545.4, gga.mslAltitudeM, 0.001);
    assertEquals(592.3, gga.ellipsoidAltitudeM(), 0.001);
    assertTrue(Double.isNaN(gga.latitudeSigmaM));
    Nmea0183.Sentence rmc = Nmea0183.parse(RMC);
    assertNotNull(rmc);
    assertTrue(rmc.positionValid);
    assertEquals(22.4 * 1852.0 / 3600.0, rmc.speedMps, 0.000001);
    assertEquals(84.4, rmc.courseDegrees, 0.001);
    assertEquals("230394", rmc.utcDateDdMmYy);
  }

  @Test public void noFixAndInvalidFrames()
  {
    assertNull(Nmea0183.parse(GGA.substring(0, GGA.length() - 2) + "00"));
    assertFalse(Nmea0183.parse(frame("GNGGA,123519,4807.038,N,01131.000,E,0,00,,0,M,0,M,,")).positionValid);
    assertFalse(Nmea0183.parse(frame("GNGGA,123519,4807.038,N,01131.000,E,6,00,,0,M,0,M,,")).positionValid);
    assertFalse(Nmea0183.parse(frame("GNRMC,123519,V,4807.038,N,01131.000,E,0,0,230394,,,N")).positionValid);
    assertFalse(Nmea0183.parse(frame("GNRMC,123519,A,9061.000,N,01131.000,E,0,0,230394,,,A")).positionValid);
    Nmea0183.Sentence gst = Nmea0183.parse(frame("GNGST,123519,1,2,3,4,0.8,1.1,2.4"));
    assertEquals(0.8, gst.latitudeSigmaM, 0.001);
    assertEquals(1.1, gst.longitudeSigmaM, 0.001);
    assertFalse(gst.positionValid);
  }

  @Test public void fragmentedStreamAndResynchronization()
  {
    List<Nmea0183.Sentence> received = new ArrayList<>();
    NmeaStreamDecoder decoder = new NmeaStreamDecoder((sentence, time) -> received.add(sentence));
    byte[] bytes = ("junk$broken" + GGA + "\r\n" + RMC + "\r\n").getBytes(StandardCharsets.US_ASCII);
    for (int i = 0; i < bytes.length; i++)
      decoder.accept(bytes, i, 1, i);
    assertEquals(2, received.size());
    assertEquals(Nmea0183.Kind.GGA, received.get(0).kind);
    assertEquals(Nmea0183.Kind.RMC, received.get(1).kind);
  }
}
