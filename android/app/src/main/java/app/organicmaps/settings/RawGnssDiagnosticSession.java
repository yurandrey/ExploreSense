package app.organicmaps.settings;

import android.annotation.SuppressLint;
import android.content.Context;
import android.location.GnssMeasurement;
import android.location.GnssMeasurementsEvent;
import android.location.LocationManager;
import android.location.OnNmeaMessageListener;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.RequiresApi;
import androidx.core.location.LocationManagerCompat;
import app.organicmaps.sdk.location.NmeaDop;
import app.organicmaps.sdk.util.LocationUtils;
import java.util.ArrayDeque;
import java.util.Locale;

/** Volatile GNSS diagnostics, only registered on explicit screen entry. */
@RequiresApi(24)
final class RawGnssDiagnosticSession
{
  private final Context context;
  private final LocationManager manager;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final ArrayDeque<String> sentences = new ArrayDeque<>();
  private boolean active, nmeaRegistered, measurementsRegistered;
  private long sentenceCount, measurementCount, nmeaNs = -1, measurementNs = -1, dopNs = -1;
  private int generation;
  private NmeaDop dop;
  private String raw = "";
  private OnNmeaMessageListener nmea;
  private GnssMeasurementsEvent.Callback callback;

  RawGnssDiagnosticSession(Context context)
  {
    this.context = context.getApplicationContext();
    manager = (LocationManager) this.context.getSystemService(Context.LOCATION_SERVICE);
  }

  @SuppressLint("MissingPermission")
  void start()
  {
    stop();
    if (manager == null || !LocationUtils.checkFineLocationPermission(context)) return;
    active = true;
    final int session = ++generation;
    nmea = (message, timestamp) -> {
      if (!active || generation != session || message == null || message.length() > 1024) return;
      nmeaNs = SystemClock.elapsedRealtimeNanos();
      ++sentenceCount;
      sentences.addLast(message.trim());
      while (sentences.size() > 12) sentences.removeFirst();
      NmeaDop parsed = NmeaDop.parse(message);
      if (parsed != null) { dop = parsed; dopNs = nmeaNs; }
    };
    callback = new GnssMeasurementsEvent.Callback() {
      @Override public void onGnssMeasurementsReceived(GnssMeasurementsEvent event)
      {
        if (!active || generation != session) return;
        ++measurementCount;
        long now = SystemClock.elapsedRealtimeNanos();
        if (measurementNs > 0 && now - measurementNs < 500_000_000L) return;
        measurementNs = now;
        StringBuilder text = new StringBuilder("GNSS clock: ")
            .append(event.getClock().getTimeNanos()).append(" ns\n");
        int shown = 0;
        for (GnssMeasurement measurement : event.getMeasurements())
        {
          if (shown++ >= 64) break;
          text.append(String.format(Locale.US, "%d/%d · C/N₀ %.1f dB-Hz · SV %d ns · rate %.2f m/s ±%.2f\n",
              measurement.getConstellationType(), measurement.getSvid(), measurement.getCn0DbHz(),
              measurement.getReceivedSvTimeNanos(), measurement.getPseudorangeRateMetersPerSecond(),
              measurement.getPseudorangeRateUncertaintyMetersPerSecond()));
          text.append(String.format(Locale.US, "  ADR %.3f m · state 0x%X · ADR state 0x%X",
              measurement.getAccumulatedDeltaRangeMeters(), measurement.getState(),
              measurement.getAccumulatedDeltaRangeState()));
          if (measurement.hasCarrierFrequencyHz())
            text.append(String.format(Locale.US, " · %.3f MHz", measurement.getCarrierFrequencyHz() / 1e6));
          text.append('\n');
        }
        if (event.getMeasurements().size() > 64)
          text.append("64 / ").append(event.getMeasurements().size()).append('\n');
        raw = text.toString();
      }
    };
    try { nmeaRegistered = manager.addNmeaListener(nmea, handler); }
    catch (RuntimeException ignored) {}
    // Compat avoids the Android 11 pre-QPR1 raw measurement callback crash.
    try { measurementsRegistered = LocationManagerCompat.registerGnssMeasurementsCallback(manager, callback, handler); }
    catch (RuntimeException ignored) {}
  }

  void stop()
  {
    active = false;
    ++generation;
    if (manager != null && nmea != null)
      try { manager.removeNmeaListener(nmea); } catch (RuntimeException ignored) {}
    if (manager != null && callback != null)
      try { LocationManagerCompat.unregisterGnssMeasurementsCallback(manager, callback); }
      catch (RuntimeException ignored) {}
    nmea = null;
    callback = null;
    nmeaRegistered = false;
    measurementsRegistered = false;
    sentences.clear();
    raw = "";
    sentenceCount = measurementCount = 0;
    nmeaNs = measurementNs = dopNs = -1;
    dop = null;
  }

  private static String age(long stamp)
  {
    long now = SystemClock.elapsedRealtimeNanos();
    return stamp <= 0 || stamp > now ? "—" : String.format(Locale.US, "%.1f s", (now - stamp) / 1e9);
  }

  private static String number(double value)
  {
    return Double.isNaN(value) ? "—" : String.format(Locale.US, "%.2f", value);
  }

  String nmeaSummary()
  {
    StringBuilder result = new StringBuilder(nmeaRegistered ? "ON" : "OFF")
        .append(" · ").append(sentenceCount).append(" · ").append(age(nmeaNs));
    long now = SystemClock.elapsedRealtimeNanos();
    boolean fresh = dop != null && dopNs > 0 && now >= dopNs && now - dopNs <= 20_000_000_000L;
    result.append("\nPDOP / HDOP / VDOP: ").append(fresh ?
        number(dop.pdop) + " / " + number(dop.hdop) + " / " + number(dop.vdop) : "— / — / —");
    for (String line : sentences) result.append('\n').append(line);
    return result.toString();
  }

  String rawSummary()
  {
    return (measurementsRegistered ? "ON" : "OFF") + " · " + measurementCount +
        " · " + age(measurementNs) + "\n" + raw;
  }
}
