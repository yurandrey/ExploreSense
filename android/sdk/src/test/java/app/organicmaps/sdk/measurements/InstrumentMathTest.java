package app.organicmaps.sdk.measurements;

import org.junit.Test;
import static org.junit.Assert.*;

public class InstrumentMathTest
{
  @Test public void headingNormalizationAndDeclination()
  {
    assertEquals(350, InstrumentMath.normalizeHeading(-10), 0.00001);
    assertEquals(5, InstrumentMath.trueHeading(350, 15), 0.00001);
    assertEquals(355, InstrumentMath.trueHeading(5, -10), 0.00001);
    assertTrue(Double.isNaN(InstrumentMath.normalizeHeading(Double.POSITIVE_INFINITY)));
  }

  @Test public void standardPressureAltitude()
  {
    assertEquals(0, InstrumentMath.pressureAltitude(101325, 101325), 0.001);
    assertEquals(1000, InstrumentMath.pressureAltitude(89875, 101325), 1.0);
    assertTrue(InstrumentMath.pressureAltitude(103000, 101325) < 0);
    assertTrue(Double.isNaN(InstrumentMath.pressureAltitude(0, 101325)));
  }

  @Test public void calibrationInvertsPressureAltitude()
  {
    double reference = InstrumentMath.referencePressure(95000, 500);
    assertTrue(InstrumentMath.validReferencePressure(reference));
    assertEquals(500, InstrumentMath.pressureAltitude(95000, reference), 0.00001);
    assertEquals(101325, InstrumentMath.referencePressure(101325, 0), 0.00001);
    assertEquals(-100, InstrumentMath.pressureAltitude(102000,
        InstrumentMath.referencePressure(102000, -100)), 0.00001);
  }

  @Test public void rejectsInvalidCalibration()
  {
    assertTrue(Double.isNaN(InstrumentMath.referencePressure(0, 100)));
    assertTrue(Double.isNaN(InstrumentMath.referencePressure(100000, 12000)));
    assertTrue(Double.isNaN(InstrumentMath.referencePressure(100000, Double.NaN)));
    assertTrue(Double.isNaN(InstrumentMath.referencePressure(100000, 5000)));
    assertFalse(InstrumentMath.validReferencePressure(Double.POSITIVE_INFINITY));
    assertFalse(InstrumentMath.validReferencePressure(Double.NaN));
  }

  @Test public void freshnessUsesMonotonicTime()
  {
    Measurement reading = new Measurement("phone", Measurement.Quantity.PRESSURE_PA,
        100000, Double.NaN, 1_000_000_000L, false);
    assertFalse(reading.isFresh(999_999_999L));
    assertTrue(reading.isFresh(31_000_000_000L));
    assertFalse(reading.isFresh(31_000_000_001L));
    assertTrue(Double.isNaN(reading.uncertainty));
  }

  @Test(expected = IllegalArgumentException.class)
  public void invalidHumidityIsNotClamped()
  {
    new Measurement("phone", Measurement.Quantity.HUMIDITY_PERCENT, 101, Double.NaN, 1, false);
  }
}
