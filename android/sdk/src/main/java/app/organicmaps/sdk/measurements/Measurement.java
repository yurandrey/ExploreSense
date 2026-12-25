package app.organicmaps.sdk.measurements;

/** Internal scalar measurement prototype, not a finalized external-device API.
 * Time is local elapsed realtime; unknown uncertainty is NaN. No history. */
public final class Measurement
{
  public enum Quantity
  {
    PRESSURE_PA("Pa", 30), TEMPERATURE_C("°C", 60), HUMIDITY_PERCENT("%", 60),
    LIGHT_LX("lx", 60), MAGNETIC_HEADING_DEG("deg", 5),
    TRUE_HEADING_DEG("deg", 5), PRESSURE_ALTITUDE_M("m", 30),
    CALIBRATED_ALTITUDE_M("m", 30), AUTO_ALTITUDE_M("m", 30), VERTICAL_SPEED_MPS("m/s", 3);

    public final String unit;
    public final long freshnessNs;
    Quantity(String unit, long seconds)
    {
      this.unit = unit;
      freshnessNs = seconds * 1_000_000_000L;
    }
  }

  public final String sourceId;
  public final Quantity quantity;
  public final double value;
  public final double uncertainty;
  public final long monotonicNs;
  public final boolean derived;

  public Measurement(String sourceId, Quantity quantity, double value,
                     double uncertainty, long monotonicNs, boolean derived)
  {
    if (sourceId == null || sourceId.isEmpty() || quantity == null ||
        Double.isNaN(value) || Double.isInfinite(value) ||
        Double.isInfinite(uncertainty) || uncertainty < 0 || monotonicNs <= 0 ||
        !valid(quantity, value))
      throw new IllegalArgumentException("Invalid measurement");
    this.sourceId = sourceId;
    this.quantity = quantity;
    this.value = value;
    this.uncertainty = uncertainty;
    this.monotonicNs = monotonicNs;
    this.derived = derived;
  }

  private static boolean valid(Quantity q, double value)
  {
    switch (q)
    {
      case PRESSURE_PA: return value > 0;
      case HUMIDITY_PERCENT: return value >= 0 && value <= 100;
      case LIGHT_LX: return value >= 0;
      case MAGNETIC_HEADING_DEG:
      case TRUE_HEADING_DEG: return value >= 0 && value < 360;
      case TEMPERATURE_C: return value >= -273.15;
      default: return true;
    }
  }

  public long ageNs(long nowNs) { return nowNs >= monotonicNs ? nowNs - monotonicNs : -1; }

  public boolean isFresh(long nowNs)
  {
    long age = ageNs(nowNs);
    return age >= 0 && age <= quantity.freshnessNs;
  }
}
