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
    ELLIPSOID_ALTITUDE(12,null,"m");

    public final int id,bit;
    public final Measurement.Quantity quantity;
    public final String unit;
    Field(int id,Measurement.Quantity quantity,String unit)
    { this.id=id; bit=1<<(id-1); this.quantity=quantity; this.unit=unit; }
  }

  public static final int ALL_MASK=(1<<12)-1;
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
      add(field,m.value,Double.isNaN(m.uncertainty)?-1:m.uncertainty,
          (m.monotonicNs-fixNs)/1e6,1,m.derived);
    }
    public void addPosition(Field field,double value,double uncertainty,int source)
    {
      if (field.quantity!=null || source<2 || source>5 ||
          (field==Field.POSITION_SPEED && value<0)) return;
      add(field,value,Double.isFinite(uncertainty)&&uncertainty>=0?uncertainty:-1,0,source,false);
    }
    private void add(Field field,double value,double uncertainty,double offset,int source,boolean derived)
    {
      if ((mask&field.bit)==0 || !Double.isFinite(value)) return;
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
