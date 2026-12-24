package app.organicmaps.sdk.external;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;

public class NmeaEpochAssemblerTest
{
  private static Nmea0183.Sentence parse(String body)
  {
    int checksum = 0;
    for (int i = 0; i < body.length(); i++) checksum ^= body.charAt(i);
    Nmea0183.Sentence s = Nmea0183.parse("$" + body + "*" + String.format(Locale.ROOT, "%02X", checksum));
    assertNotNull(s);
    return s;
  }

  private static Nmea0183.Sentence gga(String time)
  {
    return parse("GNGGA," + time + ",4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,");
  }

  private static Nmea0183.Sentence rmc(String time, String validity)
  {
    return parse("GNRMC," + time + "," + validity + ",4807.038,N,01131.000,E,10,84.4,241226,,,A");
  }

  private static Nmea0183.Sentence gst(String time)
  {
    return parse("GNGST," + time + ",1,2,3,4,0.8,1.1,2.4");
  }

  @Test public void sameEpochAndDifferentTalkers()
  {
    List<NmeaEpochAssembler.Fix> fixes = new ArrayList<>();
    NmeaEpochAssembler a = new NmeaEpochAssembler("receiver1", fixes::add);
    a.accept(gst("123519.00"), 100);
    a.accept(gga("123519.000"), 200);
    a.accept(rmc("123519", "A"), 300);
    assertEquals(1, fixes.size());
    NmeaEpochAssembler.Fix fix = fixes.get(0);
    assertEquals("receiver1", fix.sourceId);
    assertEquals(100L, fix.receivedMonotonicNs);
    assertEquals(48.1173, fix.latitude, 0.000001);
    assertEquals(592.3, fix.ellipsoidAltitudeM, 0.001);
    assertEquals(10 * 1852.0 / 3600.0, fix.speedMps, 0.001);
    assertEquals(0.8, fix.latitudeSigmaM, 0.001);
    a.accept(gga("123519"), 400);
    a.tick(1_000_000_000L);
    assertEquals(1, fixes.size());
  }

  @Test public void doesNotCarryMeasurementsAcrossEpochs()
  {
    List<NmeaEpochAssembler.Fix> fixes = new ArrayList<>();
    NmeaEpochAssembler a = new NmeaEpochAssembler("receiver2", fixes::add);
    a.accept(gga("123519"), 100);
    a.accept(rmc("123520", "A"), 200);
    assertEquals(1, fixes.size());
    assertTrue(Double.isNaN(fixes.get(0).speedMps));
    a.tick(1_000_000_000L);
    assertEquals(2, fixes.size());
    assertTrue(Double.isNaN(fixes.get(1).mslAltitudeM));
    assertTrue(Double.isNaN(fixes.get(1).latitudeSigmaM));
  }

  @Test public void invalidFixAndOldPacketsNeverReviveEpoch()
  {
    List<NmeaEpochAssembler.Fix> fixes = new ArrayList<>();
    NmeaEpochAssembler a = new NmeaEpochAssembler("receiver3", fixes::add);
    a.accept(gga("123519"), 100);
    a.accept(rmc("123519", "V"), 200);
    a.tick(1_000_000_000L);
    a.accept(rmc("123519", "A"), 1_100_000_000L);
    a.accept(gga("123518"), 1_200_000_000L);
    a.tick(2_000_000_000L);
    assertTrue(fixes.isEmpty());
  }

  @Test public void midnightAndDisconnect()
  {
    List<NmeaEpochAssembler.Fix> fixes = new ArrayList<>();
    NmeaEpochAssembler a = new NmeaEpochAssembler("receiver4", fixes::add);
    a.accept(gga("235959"), 100);
    a.accept(gga("000000"), 200);
    assertEquals(1, fixes.size());
    a.accept(gga("235959"), 300);
    a.tick(1_000_000_000L);
    assertEquals(2, fixes.size());
    a.accept(gga("000001"), 1_100_000_000L);
    a.reset();
    a.tick(2_000_000_000L);
    assertEquals(2, fixes.size());
  }
  @Test public void contradictoryDuplicateCannotReviveInvalidEpoch()
  {
    List<NmeaEpochAssembler.Fix> fixes = new ArrayList<>();
    NmeaEpochAssembler a = new NmeaEpochAssembler("receiver5", fixes::add);
    a.accept(rmc("123519", "V"), 100);
    a.accept(rmc("123519", "A"), 200);
    a.accept(gga("123519"), 300);
    a.accept(gst("123519"), 400);
    assertTrue(fixes.isEmpty());
  }

}
