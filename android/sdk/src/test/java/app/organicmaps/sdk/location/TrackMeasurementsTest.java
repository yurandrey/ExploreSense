package app.organicmaps.sdk.location;

import app.organicmaps.sdk.measurements.Measurement;
import static org.junit.Assert.*;
import org.junit.Test;

public class TrackMeasurementsTest
{
  private static final long NOW = 100_000_000_000L;
  private static final long FIX = NOW - 1_000_000_000L;
  private static final long START = NOW - 10_000_000_000L;

  @Test public void optionalFieldsAndSourceAreFiltered()
  {
    var f = TrackMeasurements.Field.LIGHT;
    var batch = new TrackMeasurements.Batch(f.bit, FIX, NOW, START);
    batch.addMeasurement(f, new Measurement("phone", f.quantity, 0, Double.NaN, FIX, false));
    batch.addMeasurement(f, new Measurement("external", f.quantity, 100, 1, FIX, false));
    batch.addMeasurement(TrackMeasurements.Field.PRESSURE,
        new Measurement("phone", Measurement.Quantity.PRESSURE_PA, 101325, 10, FIX, false));
    assertArrayEquals(new double[]{4,0,-1,0,1,0}, batch.encode(), 0);
  }

  @Test public void staleAndEarlierSegmentValuesAreNotRecorded()
  {
    var f = TrackMeasurements.Field.VERTICAL_SPEED;
    var batch = new TrackMeasurements.Batch(f.bit, FIX, NOW, START);
    batch.addMeasurement(f, new Measurement("phone", f.quantity, 1, 0, NOW-4_000_000_000L, true));
    batch.addMeasurement(f, new Measurement("phone", f.quantity, 1, 0, NOW+1, true));
    var pressure = TrackMeasurements.Field.PRESSURE;
    var other = new TrackMeasurements.Batch(pressure.bit, FIX, NOW, START);
    other.addMeasurement(pressure, new Measurement("phone", pressure.quantity, 101325, 10, START-1, false));
    assertEquals(0, other.encode().length);
    assertEquals(0, batch.encode().length);
    batch.addMeasurement(f, new Measurement("phone", f.quantity, -2, 0.1, FIX+500_000_000L, true));
    assertArrayEquals(new double[]{5,-2,0.1,500,1,1}, batch.encode(), 1e-10);
  }

  @Test public void exactGpsHeightRequiresReliableFixAndOfflineModel()
  {
    TrackMeasurements.AltitudeNormalizer model=(lat,lon,h)->h-40;
    assertEquals(0,TrackMeasurements.normalizedGnss(model,2,false,60,30,40,5),0);
    assertEquals(-10,TrackMeasurements.normalizedGnss(model,2,false,60,30,30,5),0);
    assertTrue(Double.isNaN(TrackMeasurements.normalizedGnss(null,2,false,60,30,40,5)));
    for(int source:new int[]{1,3,4,5})
      assertTrue(Double.isNaN(TrackMeasurements.normalizedGnss(model,source,false,60,30,40,5)));
    assertTrue(Double.isNaN(TrackMeasurements.normalizedGnss(model,2,true,60,30,40,5)));
    assertTrue(Double.isNaN(TrackMeasurements.normalizedGnss(model,2,false,60,30,40,-1)));
    assertTrue(Double.isNaN(TrackMeasurements.normalizedGnss(model,2,false,60,30,40,31)));
    assertTrue(Double.isNaN(TrackMeasurements.normalizedGnss(model,2,false,60,30,Double.NaN,5)));
    var field=TrackMeasurements.Field.GNSS_EGM2008_ALTITUDE;
    var batch=new TrackMeasurements.Batch(field.bit,FIX,NOW,START);
    batch.addPosition(field,123,1,2);
    batch.addNormalizedGnss(Double.NaN);
    batch.addNormalizedGnss(0);
    assertArrayEquals(new double[]{13,0,-1,0,2,1},batch.encode(),0);
  }

  @Test public void gnssEgm2008IsAutomaticallyRecordedWithoutAnOptionalMask()
  {
    var gnss=TrackMeasurements.Field.GNSS_EGM2008_ALTITUDE;
    assertFalse(java.util.Arrays.asList(TrackMeasurements.recordingFields()).contains(gnss));
    var batch=new TrackMeasurements.Batch(0,FIX,NOW,START);
    batch.addNormalizedGnss(0);
    batch.addNormalizedGnss(Double.NaN);
    assertArrayEquals(new double[]{13,0,-1,0,2,1},batch.encode(),0);
  }

  @Test public void legacyAutoPreferenceMigratesWithoutRelabelingExistingRecords()
  {
    var legacy=TrackMeasurements.Field.AUTO_ALTITUDE;
    var baro=TrackMeasurements.Field.BAROMETER_EGM2008_ALTITUDE;
    assertEquals(8,legacy.id);
    assertEquals(14,baro.id);
    assertEquals(baro.bit,TrackMeasurements.recordingMask(legacy.bit));
    assertEquals(baro.bit,TrackMeasurements.recordingMask(legacy.bit|baro.bit));
    assertFalse(java.util.Arrays.asList(TrackMeasurements.recordingFields()).contains(legacy));
    assertFalse(java.util.Arrays.asList(TrackMeasurements.recordingFields()).contains(
        TrackMeasurements.Field.GNSS_EGM2008_ALTITUDE));
    assertTrue(TrackMeasurements.quantities(baro.bit).contains(Measurement.Quantity.AUTO_ALTITUDE_M));
    assertTrue(TrackMeasurementGraph.isAltitude(baro));
    assertTrue(TrackMeasurementGraph.isAltitude(TrackMeasurements.Field.GNSS_EGM2008_ALTITUDE));
    var batch=new TrackMeasurements.Batch(baro.bit,FIX,NOW,START);
    batch.addMeasurement(baro,new Measurement("phone",baro.quantity,40,Double.NaN,FIX,false));
    batch.addMeasurement(baro,new Measurement("phone",baro.quantity,40,Double.NaN,FIX-6_000_000_000L,true));
    assertEquals(0,batch.encode().length);
    batch.addMeasurement(baro,new Measurement("phone",baro.quantity,0,Double.NaN,FIX,true));
    assertArrayEquals(new double[]{14,0,-1,0,1,1},batch.encode(),0);
  }

  @Test public void positionFieldsAndMasks()
  {
    var speed = TrackMeasurements.Field.POSITION_SPEED;
    var altitude = TrackMeasurements.Field.ELLIPSOID_ALTITUDE;
    var batch = new TrackMeasurements.Batch(speed.bit | altitude.bit, FIX, NOW, START);
    batch.addPosition(speed, -1, 0, 2);
    batch.addPosition(speed, 4, 0, 1);
    batch.addPosition(speed, 0, Double.NaN, TrackMeasurements.positionSource("gps"));
    batch.addPosition(altitude, -20, 1.5, TrackMeasurements.positionSource("fused"));
    assertArrayEquals(new double[]{11,0,-1,0,2,0,12,-20,1.5,0,4,0}, batch.encode(), 0);
    assertTrue(TrackMeasurements.quantities(speed.bit | altitude.bit).isEmpty());
    assertTrue(TrackMeasurements.validMask(0));
    assertTrue(TrackMeasurements.validMask(4095));
    assertTrue(TrackMeasurements.validMask(16383));
    assertFalse(TrackMeasurements.validMask(16384));
  }
}
