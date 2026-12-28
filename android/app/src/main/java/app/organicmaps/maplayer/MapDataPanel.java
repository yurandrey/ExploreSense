package app.organicmaps.maplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.RelativeLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.settings.UnitLocale;
import app.organicmaps.sdk.widget.placepage.CoordinatesFormat;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.measurements.PhoneMeasurements;
import app.organicmaps.measurements.MeasurementFormatter;
import app.organicmaps.sdk.measurements.Measurement.Quantity;
import java.util.EnumSet;
import app.organicmaps.sdk.util.DebugFunctions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Optional local data overlay. Does not start location updates or record any data. */
public final class MapDataPanel
{
  public static final String ENABLED_KEY = "exploresense_map_data_panel";
  public static final String FIELDS_KEY = "exploresense_map_data_fields";

  public enum Field
  {
    COORDINATES("coordinates", R.string.es_panel_coordinates),
    ACCURACY("accuracy", R.string.es_panel_accuracy),
    ALTITUDE("altitude", R.string.es_panel_altitude),
    SPEED("speed", R.string.es_panel_speed),
    COURSE("course", R.string.es_panel_course),
    AGE("age", R.string.es_panel_age),
    SOURCE("source", R.string.es_panel_source),
    MAGNETIC_HEADING("magnetic_heading", R.string.es_instrument_magnetic, Quantity.MAGNETIC_HEADING_DEG),
    TRUE_HEADING("true_heading", R.string.es_instrument_true, Quantity.TRUE_HEADING_DEG),
    PRESSURE("pressure", R.string.es_instrument_pressure, Quantity.PRESSURE_PA),
    PRESSURE_ALTITUDE("pressure_altitude", R.string.es_instrument_pressure_altitude, Quantity.PRESSURE_ALTITUDE_M),
    CALIBRATED_ALTITUDE("calibrated_altitude", R.string.es_instrument_calibrated_altitude, Quantity.CALIBRATED_ALTITUDE_M),
    AUTO_ALTITUDE("auto_altitude", R.string.es_auto_altitude, Quantity.AUTO_ALTITUDE_M),
    VERTICAL_SPEED("vertical_speed", R.string.es_instrument_vertical_speed, Quantity.VERTICAL_SPEED_MPS),
    TEMPERATURE("temperature", R.string.es_instrument_temperature, Quantity.TEMPERATURE_C),
    HUMIDITY("humidity", R.string.es_instrument_humidity, Quantity.HUMIDITY_PERCENT),
    LIGHT("light", R.string.es_instrument_light, Quantity.LIGHT_LX),
    MAP_ZOOM("map_zoom", R.string.es_panel_map_zoom);

    public final String key;
    public final int label;
    public final Quantity quantity;
    Field(String key, int label) { this(key, label, null); }
    Field(String key, int label, Quantity quantity)
    {
      this.key = key;
      this.label = label;
      this.quantity = quantity;
    }
  }

  private final TextView mView;
  private final Context mContext;
  private final LocationHelper mLocation;
  private final Runnable mRefresh = this::refresh;
  private boolean mRunning;
  private final PhoneMeasurements mMeasurements;
  private PhoneMeasurements.Subscription mSubscription;
  private Set<Quantity> mSubscribed = EnumSet.noneOf(Quantity.class);

  public static Field[] availableFields(Context context)
  {
    if (DebugFunctions.isEnabled(context)) return Field.values();
    ArrayList<Field> fields = new ArrayList<>();
    for (Field field : Field.values())
      if (field != Field.MAP_ZOOM) fields.add(field);
    return fields.toArray(new Field[0]);
  }

  public static Set<String> visibleFields(Context context)
  {
    Set<String> fields = fields(context);
    if (!DebugFunctions.isEnabled(context)) fields.remove(Field.MAP_ZOOM.key);
    return fields;
  }

  // Retain a selected debug field when editing ordinary fields in normal mode.
  public static void setVisibleFields(Context context, Set<String> selected)
  {
    Set<String> merged = new HashSet<>(selected);
    if (!DebugFunctions.isEnabled(context) && fields(context).contains(Field.MAP_ZOOM.key))
      merged.add(Field.MAP_ZOOM.key);
    setFields(context, merged);
  }

  public static Set<String> defaultFields()
  {
    return new HashSet<>(Arrays.asList("coordinates", "accuracy", "altitude", "speed", "age", "source"));
  }

  public static boolean isEnabled(Context context)
  {
    return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(ENABLED_KEY, false);
  }

  public static void setEnabled(Context context, boolean enabled)
  {
    PreferenceManager.getDefaultSharedPreferences(context).edit().putBoolean(ENABLED_KEY, enabled).apply();
  }

  public static Set<String> fields(Context context)
  {
    Set<String> stored = PreferenceManager.getDefaultSharedPreferences(context).getStringSet(FIELDS_KEY, defaultFields());
    return stored == null ? defaultFields() : new HashSet<>(stored);
  }

  public static void setFields(Context context, Set<String> fields)
  {
    PreferenceManager.getDefaultSharedPreferences(context).edit()
        .putStringSet(FIELDS_KEY, new HashSet<>(fields)).apply();
  }

  public MapDataPanel(@NonNull RelativeLayout parent, @NonNull Runnable onConfigure)
  {
    mContext = parent.getContext();
    mLocation = MwmApplication.from(mContext).getLocationHelper();
    mMeasurements = MwmApplication.from(mContext).getPhoneMeasurements();
    mView = new TextView(mContext);
    mView.setTextSize(12);
    mView.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
    mView.setMinHeight(dp(48));
    mView.setPadding(dp(12), dp(8), dp(12), dp(8));
    mView.setLineSpacing(dp(2), 1f);
    mView.setTextColor(ThemeUtils.getColor(mContext, R.attr.iconTint));
    GradientDrawable background = new GradientDrawable();
    background.setColor(ThemeUtils.getColor(mContext, R.attr.menuBackground));
    background.setCornerRadius(dp(16));
    mView.setBackground(background);
    mView.setElevation(dp(1));
    mView.setVisibility(View.GONE);
    mView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    mView.setClickable(true);
    mView.setFocusable(true);
    mView.setOnClickListener(v -> onConfigure.run());
    androidx.appcompat.widget.TooltipCompat.setTooltipText(mView, mContext.getString(R.string.es_panel_configure));
    mView.setMaxWidth(dp(Math.max(100, Math.min(360,
        mContext.getResources().getConfiguration().screenWidthDp - 160))));
    RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(
        RelativeLayout.LayoutParams.WRAP_CONTENT, RelativeLayout.LayoutParams.WRAP_CONTENT);
    params.addRule(RelativeLayout.ALIGN_PARENT_TOP);
    params.addRule(RelativeLayout.CENTER_HORIZONTAL);
    params.topMargin = dp(8);
    params.leftMargin = dp(80);
    params.rightMargin = dp(80);
    parent.addView(mView, params);
  }

  private int dp(int value)
  {
    return Math.round(value * mContext.getResources().getDisplayMetrics().density);
  }

  public void setActive(boolean active)
  {
    mView.removeCallbacks(mRefresh);
    mRunning = active && isEnabled(mContext) && !visibleFields(mContext).isEmpty();
    mView.setVisibility(mRunning ? View.VISIBLE : View.GONE);
    updateSubscription(mRunning ? visibleFields(mContext) : java.util.Collections.emptySet());
    if (mRunning)
      refresh();
  }

  private void updateSubscription(Set<String> selected)
  {
    Set<Quantity> requested = EnumSet.noneOf(Quantity.class);
    for (Field field : Field.values())
      if (field.quantity != null && selected.contains(field.key)) requested.add(field.quantity);
    if (mSubscribed.equals(requested)) return;
    // Acquire the new demand before releasing the old one; unchanged sensors
    // are not stopped or reset when the user changes panel fields.
    PhoneMeasurements.Subscription replacement = requested.isEmpty() ? null : mMeasurements.subscribe(requested);
    if (mSubscription != null) mSubscription.close();
    mSubscription = replacement;
    mSubscribed = requested;
  }

  private void refresh()
  {
    if (!mRunning)
      return;
    if (!isEnabled(mContext))
    {
      setActive(false);
      return;
    }

    Set<String> fields = visibleFields(mContext);
    if (fields.isEmpty())
    {
      setActive(false);
      return;
    }

    updateSubscription(fields);
    Location fix = mLocation.isActive() ? mLocation.getSavedLocation() : null;
    long age = fix == null ? -1 : Math.max(0,
        (SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos()) / 1000000000L);
    boolean fresh = fix != null && age <= 30;
    ArrayList<String> lines = new ArrayList<>();
    if (fields.contains(Field.COORDINATES.key))
    {
      String coordinates = null;
      if (fix != null && Map.isEngineCreated())
      {
        SharedPreferences prefs = MwmApplication.prefs(mContext);
        CoordinatesFormat format = CoordinatesFormat.displayFromId(
            prefs.getInt(CoordinatesFormat.PREFERENCE_KEY, CoordinatesFormat.LatLonDecimal.getId()));
        coordinates = format.labeled(fix.getLatitude(), fix.getLongitude(), "");
        if (coordinates != null && !fresh)
          coordinates = mContext.getString(R.string.es_panel_last_fix, coordinates);
      }
      lines.add(coordinates == null ? label(Field.COORDINATES, null) : coordinates);
    }
    boolean metric = UnitLocale.getUnits() != UnitLocale.UNITS_FOOT;
    ArrayList<String> measurements = new ArrayList<>();
    if (fields.contains(Field.ACCURACY.key))
      measurements.add(label(Field.ACCURACY, fresh && fix.hasAccuracy() ?
          String.format(Locale.getDefault(), "± %.0f %s", fix.getAccuracy() * (metric ? 1 : 3.280839895),
              mContext.getString(metric ? R.string.es_panel_metres : R.string.es_panel_feet)) : null));
    if (fields.contains(Field.ALTITUDE.key))
      measurements.add(label(Field.ALTITUDE, fresh && fix.hasAltitude() ?
          Framework.nativeFormatAltitude(fix.getAltitude()) : null));
    if (fields.contains(Field.SPEED.key))
      measurements.add(label(Field.SPEED, fresh && fix.hasSpeed() ?
          Framework.nativeFormatSpeed(fix.getSpeed()) : null));
    if (fields.contains(Field.COURSE.key))
      measurements.add(label(Field.COURSE, fresh && fix.hasBearing() ?
          String.format(Locale.ROOT, "%03d°", Math.round(fix.getBearing()) % 360) : null));
    if (fields.contains(Field.SOURCE.key))
      lines.add(label(Field.SOURCE, fix == null ? null : LocationSourceLabel.describe(mContext, fix.getProvider())));
    if (fields.contains(Field.AGE.key))
      measurements.add(label(Field.AGE, age >= 0 ? mContext.getString(R.string.es_panel_seconds, age) : null));
    if (fields.contains(Field.MAP_ZOOM.key))
      measurements.add(label(Field.MAP_ZOOM, Map.isEngineCreated() ?
          Integer.toString(Framework.nativeGetDrawScale()) : null));
    long now = SystemClock.elapsedRealtimeNanos();
    for (Field field : Field.values())
      if (field.quantity != null && fields.contains(field.key))
        measurements.add(label(field, MeasurementFormatter.value(mContext, mMeasurements, field.quantity, now)));
    // Pair measurements only when the actual font and available width allow it.
    // Avoid a long translated label pushing the next value off the overlay.
    int width=Math.max(1,mView.getMaxWidth()-mView.getPaddingLeft()-mView.getPaddingRight());
    android.text.TextPaint paint=new android.text.TextPaint(mView.getPaint());
    paint.setTypeface(Typeface.create(paint.getTypeface(),Typeface.BOLD));
    for (int i=0;i<measurements.size();i++)
    {
      String first=measurements.get(i);
      if(i+1<measurements.size())
      {
        String pair=first+"   "+measurements.get(i+1);
        if(paint.measureText(pair)<=width)
        {
          lines.add(pair);
          i++;
          continue;
        }
      }
      lines.add(first);
    }
    SpannableStringBuilder display=new SpannableStringBuilder();
    for(String line:lines)
    {
      if(display.length()>0) display.append('\n');
      int start=display.length();
      display.append(line);
      // Coordinates have their own format (including stale-fix notice).
      // Mark values only for known label prefixes, never parse arbitrary coordinates.
      for(Field field:Field.values())
      {
        String prefix=mContext.getString(field.label)+": ";
        if(!line.startsWith(prefix)) continue;
        int split=line.indexOf("   ",prefix.length());
        int end=split<0?line.length():split;
        if(end>prefix.length())
          display.setSpan(new StyleSpan(Typeface.BOLD),start+prefix.length(),start+end,
              Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if(split>=0)
        {
          String second=line.substring(split+3);
          for(Field next:Field.values())
          {
            String nextPrefix=mContext.getString(next.label)+": ";
            if(second.startsWith(nextPrefix) && second.length()>nextPrefix.length())
            {
              display.setSpan(new StyleSpan(Typeface.BOLD),start+split+3+nextPrefix.length(),
                  start+line.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
              break;
            }
          }
        }
        break;
      }
    }
    if(!android.text.TextUtils.equals(mView.getText(),display)) mView.setText(display);
    mView.postDelayed(mRefresh, 1000);
  }

  private String label(Field field, String value)
  {
    return mContext.getString(field.label) + ": " + (value == null ? "—" : value);
  }
}
