package app.organicmaps.sdk.external;

/** Scalar sample from a user-connected device. Values are in documented units;
 * uncertainty is NaN if not provided. Monotonic timestamp is local receipt time.
 * This is a data model, not an automatic recorder or network client.
 */
public final class ExternalSensorSample
{
  public enum Quantity
  {
    TEMPERATURE_C, PRESSURE_PA, HUMIDITY_PERCENT, WIND_SPEED_MPS,
    WIND_DIRECTION_DEG, MAGNETIC_HEADING_DEG, TRUE_HEADING_DEG,
    ALTITUDE_M, BATTERY_V, BATTERY_PERCENT, DISTANCE_M
  }

  public final String sourceId;
  public final Quantity quantity;
  public final double value;
  public final double uncertainty;
  public final long receivedMonotonicNs;

  public ExternalSensorSample(String sourceId, Quantity quantity, double value,
                              double uncertainty, long receivedMonotonicNs)
  {
    if (sourceId == null || sourceId.isEmpty() || quantity == null ||
        Double.isNaN(value) || Double.isInfinite(value) ||
        Double.isInfinite(uncertainty) || uncertainty < 0 || receivedMonotonicNs < 0)
      throw new IllegalArgumentException("Invalid sensor sample");
    this.sourceId = sourceId;
    this.quantity = quantity;
    this.value = value;
    this.uncertainty = uncertainty;
    this.receivedMonotonicNs = receivedMonotonicNs;
  }
}
