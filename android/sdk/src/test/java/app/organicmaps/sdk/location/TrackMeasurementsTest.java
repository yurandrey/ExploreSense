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
    assertFalse(TrackMeasurements.validMask(4096));
  }
}
