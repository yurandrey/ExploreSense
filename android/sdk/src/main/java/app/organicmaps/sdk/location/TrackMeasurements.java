package app.organicmaps.sdk.location;

import app.organicmaps.sdk.measurements.Measurement;
import java.util.EnumSet;
import java.util.ArrayList;

/** Stable recording-only scalar identifiers. This is not the external-device API. */
public final class TrackMeasurements
{
  public enum Field
  {
    PRESSURE(1,Measurement.Quantity.PRESSURE_PA,"Pa"),
    TEMPERATURE(2,Measurement.Quantity.TEMPERATURE_C,"°C"),
    HUMIDITY(3,Measurement.Quantity.HUMIDITY_PERCENT,"%"),
    LIGHT(4,Measurement.Quantity.LIGHT_LX,"lx"),
    VERTICAL_SPEED(5,Measurement.Quantity.VERTICAL_SPEED_MPS,"m/s"),
    PRESSURE_ALTITUDE(6,Measurement.Quantity.PRESSURE_ALTITUDE_M,"m"),
    CALIBRATED_ALTITUDE(7,Measurement.Quantity.CALIBRATED_ALTITUDE_M,"m"),
    AUTO_ALTITUDE(8,Measurement.Quantity.AUTO_ALTITUDE_M,"m"),
    MAGNETIC_HEADING(9,Measurement.Quantity.MAGNETIC_HEADING_DEG,"deg"),
    TRUE_HEADING(10,Measurement.Quantity.TRUE_HEADING_DEG,"deg"),
    POSITION_SPEED(11,null,"m/s"),
    ELLIPSOID_ALTITUDE(12,null,"m"),
    GNSS_EGM2008_ALTITUDE(13,null,"m"),
    BAROMETER_EGM2008_ALTITUDE(14,Measurement.Quantity.AUTO_ALTITUDE_M,"m");

    public final int id,bit;
    public final Measurement.Quantity quantity;
    public final String unit;
    Field(int id,Measurement.Quantity quantity,String unit)
    { this.id=id; bit=1<<(id-1); this.quantity=quantity; this.unit=unit; }
  }

  public static final int ALL_MASK=(1<<14)-1;
  // Field 8 predates the explicit EGM2008 reference. Retain it for reading
  // old recordings, but map an old recording preference to the new field.
  public static int recordingMask(int mask)
  {
    if(!validMask(mask)) throw new IllegalArgumentException("Invalid field mask");
    return (mask&Field.AUTO_ALTITUDE.bit)==0?mask:
        (mask&~Field.AUTO_ALTITUDE.bit)|Field.BAROMETER_EGM2008_ALTITUDE.bit;
  }

  public static Field[] recordingFields()
  {
    return java.util.Arrays.stream(Field.values()).filter(f->f!=Field.AUTO_ALTITUDE &&
        f!=Field.GNSS_EGM2008_ALTITUDE).toArray(Field[]::new);
  }

  /** Conversion of the exact accepted GPS fix using a preloaded offline model.
   * No disk, network, alternative observation or automatic datum fallback. */
  @FunctionalInterface public interface AltitudeNormalizer
  { double normalize(double lat,double lon,double ellipsoidalMeters); }

  public static double normalizedGnss(AltitudeNormalizer normalizer,int source,boolean mock,
      double lat,double lon,double height,double verticalAccuracy)
  {
    if(normalizer==null || source!=2 || mock ||
        !(lat>=-90 && lat<=90 && lon>=-180 && lon<=180) ||
        !(height>=-32767 && height<=32767) ||
        !(verticalAccuracy>0 && verticalAccuracy<=30)) return Double.NaN;
    try
    {
      double result=normalizer.normalize(lat,lon,height);
      return result>=-32767 && result<=32767?result:Double.NaN;
    }
    catch(RuntimeException e) { return Double.NaN; }
  }
  public static boolean validMask(int mask) { return mask>=0 && (mask&~ALL_MASK)==0; }
  public static EnumSet<Measurement.Quantity> quantities(int mask)
  {
    if (!validMask(mask)) throw new IllegalArgumentException("Invalid field mask");
    EnumSet<Measurement.Quantity> result=EnumSet.noneOf(Measurement.Quantity.class);
    for (Field field:Field.values())
      if ((mask&field.bit)!=0 && field.quantity!=null) result.add(field.quantity);
    return result;
  }

  public interface Source { Measurement latest(Measurement.Quantity quantity); }

  public static final class Batch
  {
    private final ArrayList<Double> values=new ArrayList<>();
    private final int mask;
    private final long fixNs,nowNs,startedNs;
    public Batch(int mask,long fixNs,long nowNs,long startedNs)
    {
      if (!validMask(mask) || fixNs<=0 || nowNs<fixNs || startedNs>fixNs)
        throw new IllegalArgumentException("Invalid sample context");
      this.mask=mask; this.fixNs=fixNs; this.nowNs=nowNs; this.startedNs=startedNs;
    }
    public void addMeasurement(Field field,Measurement m)
    {
      if ((mask&field.bit)==0 || m==null || field.quantity==null || field.quantity!=m.quantity ||
          !"phone".equals(m.sourceId) || m.monotonicNs<startedNs || !m.isFresh(nowNs) ||
          Math.abs(m.monotonicNs-fixNs)>field.quantity.freshnessNs) return;
      // Only a tracking, EGM2008-anchored pressure reading is supplied by
      // the app. Enforce a tighter fix association than general sensors.
      if(field==Field.BAROMETER_EGM2008_ALTITUDE &&
          (!m.derived || Math.abs(m.monotonicNs-fixNs)>5_000_000_000L ||
           !(m.value>=-500 && m.value<=11000))) return;
      add(field,m.value,Double.isNaN(m.uncertainty)?-1:m.uncertainty,
          (m.monotonicNs-fixNs)/1e6,1,m.derived);
    }
    public void addPosition(Field field,double value,double uncertainty,int source)
    {
      if (field==Field.GNSS_EGM2008_ALTITUDE || field.quantity!=null || source<2 || source>5 ||
          (field==Field.POSITION_SPEED && value<0)) return;
      add(field,value,Double.isFinite(uncertainty)&&uncertainty>=0?uncertainty:-1,0,source,false);
    }
    /** GNSS input accuracy is a quality gate, not a bound for the
     * geoid-corrected observation; do not invent output uncertainty. */
    public void addNormalizedGnss(double value)
    {
      // Canonical track-height channel: not an optional sensor preference.
      if(value>=-32767 && value<=32767)
        add(Field.GNSS_EGM2008_ALTITUDE,value,-1,0,2,true);
    }
    private void add(Field field,double value,double uncertainty,double offset,int source,boolean derived)
    {
      if (((mask&field.bit)==0 && field!=Field.GNSS_EGM2008_ALTITUDE) || !Double.isFinite(value)) return;
      values.add((double)field.id); values.add(value); values.add(uncertainty);
      values.add(offset); values.add((double)source); values.add(derived?1.0:0.0);
    }
    public double[] encode()
    {
      double[] result=new double[values.size()];
      for (int i=0;i<result.length;i++) result[i]=values.get(i);
      return result;
    }
  }

  public static int positionSource(String provider)
  {
    if ("gps".equals(provider)) return 2;
    if ("network".equals(provider)) return 3;
    if ("fused".equals(provider)) return 4;
    return 5;
  }

  private TrackMeasurements() {}
}
