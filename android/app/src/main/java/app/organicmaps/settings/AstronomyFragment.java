package app.organicmaps.settings;

import android.animation.ValueAnimator;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.location.Location;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.view.animation.LinearInterpolator;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.measurements.Astronomy;
import app.organicmaps.sdk.measurements.Astronomy.Body;
import app.organicmaps.sdk.measurements.Astronomy.DayEvents;
import app.organicmaps.sdk.measurements.Astronomy.Horizontal;
import app.organicmaps.sdk.measurements.Measurement;
import app.organicmaps.widget.CompassRose;
import app.organicmaps.terrain.*;
import app.organicmaps.measurements.PhoneMeasurements;
import java.util.EnumSet;
import java.util.concurrent.atomic.AtomicBoolean;
import android.os.Handler;
import android.os.Looper;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** User-requested local ephemeris. No new location request, network or background job. */
@Keep
public final class AstronomyFragment extends Fragment
{
  private static final int[] PHASES = {
      R.string.es_astro_new, R.string.es_astro_wax_crescent, R.string.es_astro_first_quarter,
      R.string.es_astro_wax_gibbous, R.string.es_astro_full, R.string.es_astro_wane_gibbous,
      R.string.es_astro_last_quarter, R.string.es_astro_wane_crescent
  };
  private final Handler terrainMain=new Handler(Looper.getMainLooper());
  private AtomicBoolean terrainStop;
  private EditText observerHeight,terrainRadius;
  private TextView terrainText;
  private Button terrainCalculate;
  private TerrainGeometry.Point currentPosition;
  private PhoneMeasurements phone;
  private PhoneMeasurements.Subscription altitudeSubscription;
  private final Runnable refreshAltitude=new Runnable()
  {
    @Override public void run()
    {
      if(!isResumed() || phone==null || altitudeSubscription==null) return;
      phone.latestGnssHeight();
      terrainMain.postDelayed(this,2000);
    }
  };
  private long selected;
  private EditText latitude, longitude, height;
  private Button date, time;
  private CheckBox utc;
  private TextView zoneLabel, sunText, moonText, starText, shadowText, selectedCalendarText, weekCalendarText;
  private SolarRose solarRose;
  private EventRose ordinaryRose,terrainRose;
  private TextView ordinaryCurrentText,terrainCurrentText;
  private PhoneMeasurements solarPhone;
  private PhoneMeasurements.Subscription solarSubscription;
  private final Runnable refreshSolarOrientation=new Runnable()
  {
    @Override public void run()
    {
      if(!isResumed() || solarSubscription==null) return;
      refreshSolarReadouts();
      terrainMain.postDelayed(this,40);
    }
  };
  private AstronomyDayChart dayChart;
  private LinearLayout timelinePanel, momentPanel;
  private TextView prompt, timelineMoment;
  private Button play;
  private ValueAnimator playback;
  private android.app.Dialog momentPicker;
  private long pickerGeneration;
  private Bundle lastViewState;
  private long selectedCalendarInstant, weekCalendarInstant;
  private long timelineStart, timelineEnd, lastMomentUpdate;
  private String solarDetails, lunarDetails;
  private double chartLat, chartLon, chartRod;
  private final TextWatcher inputs = new TextWatcher() {
    @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
    @Override public void onTextChanged(CharSequence s, int start, int before, int count) { clearResults(); }
    @Override public void afterTextChanged(Editable s) {}
  };

  @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater,
      @Nullable ViewGroup parent, @Nullable Bundle state)
  {
    Context context = requireContext();
    if(lastViewState!=null) state=lastViewState;
    lastViewState=null;
    selected = state == null ? System.currentTimeMillis() : state.getLong("instant", System.currentTimeMillis());
    InstrumentPage page = new InstrumentPage(context);
    LinearLayout position=page.card(page.body);
    page.heading(position,R.string.es_ui_astro_position);
    latitude = number(position, R.string.es_astro_latitude, true);
    longitude = number(position, R.string.es_astro_longitude, true);
    if (state != null)
    {
      latitude.setText(state.getString("latitude", ""));
      longitude.setText(state.getString("longitude", ""));
    }
    page.button(position, R.string.es_astro_use_position).setOnClickListener(v -> usePosition());
    LinearLayout moment=page.card(page.body);
    page.heading(moment,R.string.es_ui_astro_moment);
    LinearLayout dateTime = page.buttonRow(moment);
    date = page.button(dateTime, R.string.es_astro_date);
    time = page.button(dateTime, R.string.es_astro_time);
    date.setOnClickListener(v -> pickDate());
    time.setOnClickListener(v -> pickTime());
    page.button(moment, R.string.es_astro_now).setOnClickListener(v -> {
      selected = System.currentTimeMillis();
      refreshMoment();
      clearResults();
    });
    utc = new CheckBox(context);
    utc.setText(R.string.es_astro_utc);
    utc.setChecked(state != null && state.getBoolean("utc"));
    moment.addView(utc);
    zoneLabel = page.text(moment, 14, false);
    utc.setOnCheckedChangeListener((button, checked) -> {
      refreshMoment();
      clearResults();
    });
    LinearLayout shadowSettings=page.card(page.body);
    page.heading(shadowSettings,R.string.es_astro_solar_compass);
    height = number(shadowSettings, R.string.es_astro_rod, false);
    height.setText(state == null ? "1" : state.getString("height", "1"));
    page.primaryButton(page.body, R.string.es_astro_calculate).setOnClickListener(v -> calculate());
    prompt=page.description(page.body,R.string.es_astro_calculate_prompt);
    momentPanel=new LinearLayout(context);
    momentPanel.setOrientation(LinearLayout.VERTICAL);
    page.body.addView(momentPanel,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    timelinePanel=page.card(momentPanel);
    page.heading(timelinePanel,R.string.es_astro_day_chart);
    timelineMoment=page.readout(timelinePanel,22,true);
    dayChart = new AstronomyDayChart(context);
    timelinePanel.addView(dayChart, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, page.dp(300)));
    page.description(timelinePanel,R.string.es_astro_chart_legend);
    dayChart.setSelectionListener(fraction -> {
      stopPlayback();
      showTimelineFraction(fraction,true);
    });
    LinearLayout playbackRow = page.buttonRow(timelinePanel);
    play = page.primaryButton(playbackRow, R.string.es_astro_play);
    play.setOnClickListener(v -> {
      if (playback != null) stopPlayback();
      else startPlayback();
    });
    page.button(playbackRow, R.string.es_astro_previous_hour).setOnClickListener(v -> shiftHour(-1));
    page.button(playbackRow, R.string.es_astro_next_hour).setOnClickListener(v -> shiftHour(1));
    LinearLayout sun=page.card(momentPanel);
    page.heading(sun,R.string.es_astro_sun);
    sunText=page.text(sun,16,false);
    page.description(sun,R.string.es_ui_astro_event_legend);
    ordinaryCurrentText=page.text(sun,15,false);
    ordinaryRose=new EventRose(context);
    sun.addView(ordinaryRose,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,page.dp(220)));
    LinearLayout moon=page.card(momentPanel);
    page.heading(moon,R.string.es_astro_moon);
    moonText=page.text(moon,16,false);
    LinearLayout star=page.card(momentPanel);
    page.heading(star,R.string.es_astro_polaris);
    starText=page.text(star,16,false);
    LinearLayout shadow=page.card(momentPanel);
    page.heading(shadow,R.string.es_astro_solar_compass);
    shadowText=page.text(shadow,16,false);
    solarRose = new SolarRose(context);
    shadow.addView(solarRose, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, page.dp(240)));
    LinearLayout terrainCard=page.card(page.body);
    page.heading(terrainCard,R.string.es_ui_astro_terrain_title);
    page.description(terrainCard,R.string.es_ui_astro_terrain_help);
    observerHeight=number(terrainCard,R.string.es_ui_astro_observer_height,true);
    observerHeight.setText(state==null?"":state.getString("observer_height",""));
    terrainRadius=number(terrainCard,R.string.es_ui_astro_terrain_radius,false);
    terrainRadius.setText(state==null?"20":state.getString("terrain_radius","20"));
    terrainCalculate=page.primaryButton(terrainCard,R.string.es_ui_astro_terrain_calculate);
    terrainCalculate.setOnClickListener(v->calculateTerrainSun());
    page.button(terrainCard,android.R.string.cancel).setOnClickListener(v->clearTerrainResult());
    terrainText=page.text(terrainCard,15,false);
    page.description(terrainCard,R.string.es_ui_astro_event_legend);
    terrainCurrentText=page.text(terrainCard,15,false);
    terrainRose=new EventRose(context);
    terrainCard.addView(terrainRose,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,page.dp(220)));
    observerHeight.addTextChangedListener(inputs);
    terrainRadius.addTextChangedListener(inputs);
    LinearLayout calendarCard=page.card(page.body);
    page.heading(calendarCard,R.string.es_astro_calendar_title);
    page.button(calendarCard,R.string.es_astro_calendar_date).setOnClickListener(v -> calculateCalendar(false));
    selectedCalendarText=page.text(calendarCard,15,false);
    page.button(calendarCard,R.string.es_astro_calendar).setOnClickListener(v -> calculateCalendar(true));
    weekCalendarText=page.text(calendarCard,15,false);
    page.button(page.body,R.string.es_ui_astro_help).setOnClickListener(v->
        new app.organicmaps.util.PaletteAlertDialogBuilder(requireContext())
            .setTitle(R.string.es_ui_astro_help).setMessage(R.string.es_astro_help)
            .setPositiveButton(android.R.string.ok,null).show());
    latitude.addTextChangedListener(inputs);
    longitude.addTextChangedListener(inputs);
    height.addTextChangedListener(inputs);
    refreshMoment();
    clearResults();
    // Restore only results explicitly requested before recreation; never resume animation.
    if(state!=null)
    {
      if(state.getBoolean("moment_calculated")) calculate();
      if(state.getBoolean("date_calculated")) calculateCalendar(false,state.getLong("date_anchor",selected));
      if(state.getBoolean("week_calculated")) calculateCalendar(true,state.getLong("week_anchor",selected));
    }
    return page.root;
  }

  private EditText number(LinearLayout parent, int hint, boolean signed)
  {
    EditText value = new EditText(parent.getContext());
    TextView label=new TextView(parent.getContext());
    label.setText(hint);
    label.setTextSize(14);
    parent.addView(label,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    value.setId(View.generateViewId());
    value.setSaveEnabled(false);
    label.setLabelFor(value.getId());
    value.setMinHeight(Math.round(48*getResources().getDisplayMetrics().density));
    value.setSingleLine(true);
    value.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL |
        (signed ? InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
    parent.addView(value, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return value;
  }

  private static double read(EditText input)
  {
    try { return Double.parseDouble(input.getText().toString().trim().replace(',', '.')); }
    catch (NumberFormatException ignored) { return Double.NaN; }
  }

  private TimeZone zone() { return utc.isChecked() ? TimeZone.getTimeZone("UTC") : TimeZone.getDefault(); }

  private Calendar calendar(long instant)
  {
    Calendar cal = new GregorianCalendar(zone(), Locale.ROOT);
    cal.setTimeInMillis(instant);
    return cal;
  }

  private String format(long instant, String pattern)
  {
    SimpleDateFormat fmt = new SimpleDateFormat(pattern, Locale.getDefault());
    fmt.setTimeZone(zone());
    return fmt.format(new Date(instant));
  }

  private void refreshMoment()
  {
    if (date == null || time == null || utc == null) return;
    DateFormat df = DateFormat.getDateInstance(DateFormat.MEDIUM);
    df.setTimeZone(zone());
    date.setText(df.format(new Date(selected)));
    time.setText(format(selected, "HH:mm:ss"));
    if(timelineMoment!=null) timelineMoment.setText(format(selected,"HH:mm:ss Z"));
    zoneLabel.setText(getString(R.string.es_astro_zone, zone().getID(), format(selected, "Z")));
  }

  private void pickDate()
  {
    Calendar c = calendar(selected);
    if(!isResumed()) return;
    dismissMomentPicker();
    final Button reviewed=date;
    final long token=pickerGeneration;
    DatePickerDialog dialog=new DatePickerDialog(requireContext(), (view, year, month, day) -> {
      if(isResumed() && date==reviewed && token==pickerGeneration && momentPicker!=null)
        setMoment(year, month, day, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
    }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH));
    showMomentPicker(dialog);
  }

  private void pickTime()
  {
    Calendar c = calendar(selected);
    if(!isResumed()) return;
    dismissMomentPicker();
    final Button reviewed=time;
    final long token=pickerGeneration;
    TimePickerDialog dialog=new TimePickerDialog(requireContext(), (view, hour, minute) -> {
      if(isResumed() && time==reviewed && token==pickerGeneration && momentPicker!=null)
        setMoment(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH), hour, minute);
    }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true);
    showMomentPicker(dialog);
  }

  private void showMomentPicker(android.app.Dialog dialog)
  {
    momentPicker=dialog;
    dialog.setOnDismissListener(d->{ if(momentPicker==dialog) { momentPicker=null; pickerGeneration++; } });
    dialog.show();
  }

  private void dismissMomentPicker()
  {
    android.app.Dialog old=momentPicker;
    momentPicker=null;
    pickerGeneration++;
    if(old!=null) old.dismiss();
  }

  private void setMoment(int year, int month, int day, int hour, int minute)
  {
    if (date == null) return;
    if (year < 1900 || year > 2100)
    {
      message(R.string.es_astro_bad_date);
      return;
    }
    Calendar next = new GregorianCalendar(zone(), Locale.ROOT);
    next.clear();
    next.setLenient(false);
    next.set(year, month, day, hour, minute, 0);
    try { selected = next.getTimeInMillis(); }
    catch (IllegalArgumentException ex) { message(R.string.es_astro_bad_date); return; }
    refreshMoment();
    clearResults();
  }

  private void usePosition()
  {
    Location fix = MwmApplication.from(requireContext()).getLocationHelper().getSavedLocation();
    long now = SystemClock.elapsedRealtimeNanos();
    if (fix == null || fix.isFromMockProvider() || fix.getElapsedRealtimeNanos() <= 0 ||
        now < fix.getElapsedRealtimeNanos() || now - fix.getElapsedRealtimeNanos() > 30_000_000_000L ||
        !fix.hasAccuracy() || !(fix.getAccuracy() >= 0 && fix.getAccuracy() <= 10000))
    {
      message(R.string.es_astro_no_position);
      return;
    }
    latitude.setText(String.format(Locale.ROOT, "%.6f", fix.getLatitude()));
    longitude.setText(String.format(Locale.ROOT, "%.6f", fix.getLongitude()));
    try { currentPosition=new TerrainGeometry.Point(read(latitude),read(longitude)); }
    catch(IllegalArgumentException ex) { currentPosition=null;return; }
    startObserverMeasurements();
  }

  private void message(int id)
  {
    if (isAdded()) Toast.makeText(requireContext(), id, Toast.LENGTH_SHORT).show();
  }

  private void clearResults()
  {
    clearTerrainResult();
    clearMomentResults();
    if (selectedCalendarText != null) { selectedCalendarText.setText(""); selectedCalendarText.setVisibility(View.GONE); }
    if (weekCalendarText != null) { weekCalendarText.setText(""); weekCalendarText.setVisibility(View.GONE); }
  }

  private void clearMomentResults()
  {
    if (sunText == null) return;
    stopPlayback();
    timelineStart = timelineEnd = 0;
    solarDetails = lunarDetails = null;
    if (momentPanel != null) momentPanel.setVisibility(View.GONE);
    if (prompt != null) prompt.setVisibility(View.VISIBLE);
    sunText.setText(R.string.es_astro_calculate_prompt);
    moonText.setText("—");
    starText.setText("—");
    shadowText.setText("—");
    solarRose.bearing = Double.NaN;
    solarRose.setVisibility(View.GONE);
    solarRose.invalidate();
    if(ordinaryRose!=null) ordinaryRose.show(null,null,null);
    syncSolarOrientation();
  }

  private void clearTerrainResult()
  {
    if(terrainStop!=null) terrainStop.set(true);
    terrainStop=null;
    if(terrainText!=null) terrainText.setText("");
    if(terrainRose!=null) terrainRose.show(null,null,null);
    syncSolarOrientation();
    if(terrainCalculate!=null) terrainCalculate.setEnabled(true);
  }

  private void calculateTerrainSun()
  {
    if(!isResumed() || terrainStop!=null || terrainText==null) return;
    stopPlayback();
    final TerrainGeometry.Point point;
    final HeightReference.Height actual;
    final String mode;
    final double radius=read(terrainRadius)*1000;
    try
    {
      point=new TerrainGeometry.Point(read(latitude),read(longitude));
      if(Math.abs(point.latitude())==90 || !(radius>=1000 && radius<=50000))
        throw new IllegalArgumentException("Invalid horizon area");
      String entered=observerHeight.getText().toString().trim();
      if(!entered.isEmpty())
      {
        double meters=read(observerHeight);
        if(!(meters>=-1000 && meters<=12106.8)) throw new IllegalArgumentException("Invalid observer height");
        actual=new HeightReference.Height(meters,TerrainGrid.Datum.EGM2008);
        mode=getString(R.string.es_ui_astro_observer_manual);
      }
      else
      {
        // Only a position explicitly copied from the device may use live
        // height. Never apply the phone's height to a remote map point.
        var fix=phone==null?null:phone.latestGnssHeight();
        var measured=phone!=null && point.equals(currentPosition) && fix!=null &&
            TerrainGeometry.distance(point,fix.point())<=1 ?phone.latestActualHeight():null;
        actual=measured;
        mode=getString(measured==null?R.string.es_ui_astro_observer_surface:R.string.es_ui_astro_observer_live);
      }
    }
    catch(IllegalArgumentException ex)
    {
      terrainText.setText(R.string.es_ui_astro_terrain_invalid);
      return;
    }

    long start=dayStart(selected),end=nextDay(start);
    int year=calendar(selected).get(Calendar.YEAR);
    if(year<1900 || year>2100) { terrainText.setText(R.string.es_astro_bad_date);return; }
    var settings=new TerrainViewshed.Settings(radius,180,Math.min(512,(int)Math.ceil(radius/80)),1);
    var stop=new AtomicBoolean();
    terrainStop=stop;
    terrainCalculate.setEnabled(false);
    terrainRose.show(null,null,null);
    syncSolarOrientation();
    terrainText.setText(R.string.es_ui_dem_working);
    Context context=requireContext().getApplicationContext();
    TerrainData.execute(()->{
      try
      {
        var result=TerrainData.calculate(context,16L*1024*1024,
            source->TerrainObserverTools.sun(source,point,actual,settings,start,end,stop::get));
        terrainMain.post(()->{
          if(terrainStop!=stop || !isResumed() || terrainText==null) return;
          terrainStop=null;terrainCalculate.setEnabled(true);
          var text=new StringBuilder(format(start,"yyyy-MM-dd")).append("\n")
              .append(getString(R.string.es_ui_astro_terrain_sampling,radius/1000,
                  settings.radialSpacingMeters()/2,settings.angularSpacingDegrees()));
          text.append("\n").append(result.source().dataset()).append(" · ").append(result.source().release());
          if(result.observer().isEmpty())
          {
            terrainText.setText(text.append("\n").append(getString(R.string.es_ui_astro_terrain_missing)).toString());
            return;
          }
          var observer=result.observer().get();
          text.append("\n").append(mode).append("\n").append(getString(R.string.es_ui_astro_observer_result,
              observer.surfaceMeters(),observer.effectiveMeters()));
          if(observer.raised()) text.append("\n").append(getString(R.string.es_ui_astro_observer_raised,observer.actualMeters()));
          var solar=result.calculation();
          var directions=SolarEventDirections.terrain(solar);
          terrainRose.show(directions,point,solar.horizon());
          syncSolarOrientation();
          text.append("\n").append(eventDirections(directions));
          if(solar.complete())
          {
            long minutes=Math.round(solar.aboveMs()/60000.0);
            text.append("\n").append(getString(R.string.es_astro_daylight,minutes/60,minutes%60));
            if(solar.aboveMs()==0) text.append(" · ").append(getString(R.string.es_astro_below_all_day));
            else if(solar.aboveMs()==end-start) text.append(" · ").append(getString(R.string.es_astro_above_all_day));
          }
          else text.append("\n").append(getString(R.string.es_ui_astro_terrain_partial));
          terrainText.setText(text.toString());
        });
      }
      catch(Exception e)
      {
        terrainMain.post(()->{
          if(terrainStop!=stop || !isResumed() || terrainText==null) return;
          terrainStop=null;terrainCalculate.setEnabled(true);
          terrainText.setText(R.string.es_ui_astro_terrain_unavailable);
        });
      }
    });
  }

  private long dayStart(long instant)
  {
    Calendar day = calendar(instant);
    day.set(Calendar.HOUR_OF_DAY, 0);
    day.set(Calendar.MINUTE, 0);
    day.set(Calendar.SECOND, 0);
    day.set(Calendar.MILLISECOND, 0);
    return day.getTimeInMillis();
  }

  private long nextDay(long start)
  {
    Calendar next = calendar(start);
    next.add(Calendar.DAY_OF_MONTH, 1);
    return dayStart(next.getTimeInMillis());
  }

  private String times(List<Long> events)
  {
    if (events.isEmpty()) return "—";
    StringBuilder result = new StringBuilder();
    for (long event : events)
    {
      if (result.length() != 0) result.append(", ");
      result.append(format(event, "HH:mm Z"));
    }
    return result.toString();
  }

  private String crossings(int label, DayEvents events, long duration)
  {
    String result = getString(R.string.es_astro_crossings, getString(label),
        times(events.rises), times(events.sets));
    if (events.aboveMs == duration) result += " · " + getString(R.string.es_astro_above_all_day);
    else if (events.aboveMs == 0) result += " · " + getString(R.string.es_astro_below_all_day);
    return result;
  }

  private String eventDirections(SolarEventDirections.Result result)
  {
    var text=new StringBuilder();
    for(var event:result.events())
    {
      if(text.length()>0) text.append("\n");
      String az=event.hasDirection()?getString(R.string.es_astro_angle,event.azimuthDegrees()):"—";
      text.append(getString(event.rising()?R.string.es_ui_astro_event_rise:R.string.es_ui_astro_event_set,
          format(event.utcMs(),"HH:mm Z"),az));
    }
    if(!result.hasRise())
    {
      if(text.length()>0) text.append("\n");
      text.append(getString(result.complete()?R.string.es_ui_astro_no_rise:R.string.es_ui_astro_unknown_rise));
    }
    if(!result.hasSet())
    {
      if(text.length()>0) text.append("\n");
      text.append(getString(result.complete()?R.string.es_ui_astro_no_set:R.string.es_ui_astro_unknown_set));
    }
    return text.toString();
  }

  private String daylight(DayEvents events)
  {
    long minutes = Math.round(events.aboveMs / 60000.0);
    return getString(R.string.es_astro_daylight, minutes / 60, minutes % 60);
  }

  private String direction(Horizontal pos)
  {
    String az = Double.isNaN(pos.azimuthDeg) ? "—" : getString(R.string.es_astro_angle, pos.azimuthDeg);
    return getString(R.string.es_astro_direction, az, pos.altitudeDeg);
  }

  private String phase(long instant)
  {
    Astronomy.LunarPhase p = Astronomy.phase(instant);
    return getString(R.string.es_astro_phase, getString(PHASES[p.sector]), p.illuminated * 100);
  }

  private void calculate()
  {
    clearMomentResults();
    double lat = read(latitude), lon = read(longitude), rod = read(height);
    if (!(lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180))
    {
      message(R.string.es_astro_bad_coordinates);
      return;
    }
    int year = calendar(selected).get(Calendar.YEAR);
    if (year < 1900 || year > 2100)
    {
      message(R.string.es_astro_bad_date);
      return;
    }
    try
    {
      long start = dayStart(selected), end = nextDay(start), duration = end - start;
      DayEvents solar = Astronomy.events(Body.SUN, lat, lon, start, end, Astronomy.SUN_HORIZON);
      DayEvents lunar = Astronomy.events(Body.MOON, lat, lon, start, end, Astronomy.MOON_HORIZON);
      var directions=SolarEventDirections.ordinary(new TerrainGeometry.Point(lat,lon),solar);
      ordinaryRose.show(directions,new TerrainGeometry.Point(lat,lon),null);
      solarDetails = getString(R.string.es_ui_astro_ordinary_events)+"\n"+eventDirections(directions)
          + (solar.aboveMs==duration ? "\n"+getString(R.string.es_astro_above_all_day) :
              solar.aboveMs==0 ? "\n"+getString(R.string.es_astro_below_all_day) : "")
          + "\n" + daylight(solar)
          + "\n" + crossings(R.string.es_astro_civil, Astronomy.events(Body.SUN, lat, lon, start, end, -6), duration)
          + "\n" + crossings(R.string.es_astro_nautical, Astronomy.events(Body.SUN, lat, lon, start, end, -12), duration)
          + "\n" + crossings(R.string.es_astro_astronomical, Astronomy.events(Body.SUN, lat, lon, start, end, -18), duration);
      lunarDetails = crossings(R.string.es_astro_moon_horizon, lunar, duration);
      timelineStart = start; timelineEnd = end;
      chartLat = lat; chartLon = lon; chartRod = rod;
      dayChart.setDay(lat, lon, start, end, zone(),solar);
      momentPanel.setVisibility(View.VISIBLE);
      prompt.setVisibility(View.GONE);
      showTimelineFraction((selected-start)/(double)duration,true);
      syncSolarOrientation();
    }
    catch (IllegalArgumentException ex)
    {
      clearMomentResults();
      message(R.string.es_astro_bad_date);
    }
  }

  private void updateInstantDetails()
  {
    Horizontal sun = Astronomy.position(Body.SUN, chartLat, chartLon, selected);
    Horizontal moon = Astronomy.position(Body.MOON, chartLat, chartLon, selected);
    Horizontal star = Astronomy.position(Body.POLARIS, chartLat, chartLon, selected);
    sunText.setText(direction(sun) + "\n" + solarDetails);
    moonText.setText(direction(moon) + "\n" + phase(selected) + "\n" + lunarDetails);
    starText.setText(direction(star) + (star.altitudeDeg <= 0 ?
        "\n" + getString(R.string.es_astro_below_horizon) : ""));
    Astronomy.Shadow shadow = Astronomy.shadow(sun, chartRod);
    if (!(chartRod >= 0.001 && chartRod <= 1000)) shadowText.setText(R.string.es_astro_bad_rod);
    else if (shadow == null) shadowText.setText(R.string.es_astro_no_shadow);
    else shadowText.setText(getString(R.string.es_astro_shadow_result,
        shadow.lengthM, shadow.azimuthDeg, shadow.northRelativeDeg)
        + "\n" + getString(R.string.es_astro_compass_help));
    boolean visible = chartRod >= 0.001 && chartRod <= 1000 && shadow != null;
    solarRose.bearing = visible ? shadow.azimuthDeg : Double.NaN;
    solarRose.setVisibility(visible ? View.VISIBLE : View.GONE);
    solarRose.invalidate();
  }

  private void showTimelineFraction(double fraction, boolean exact)
  {
    if (timelineEnd <= timelineStart || dayChart == null) return;
    fraction = Math.max(0,Math.min(1,fraction));
    selected = Math.min(timelineEnd-1,timelineStart+Math.round((timelineEnd-timelineStart)*fraction));
    dayChart.setMoment(selected);
    long now = SystemClock.elapsedRealtime();
    if (exact || now-lastMomentUpdate >= 100)
    {
      lastMomentUpdate = now;
      refreshMoment();
      updateInstantDetails();
    }
  }

  private void shiftHour(int direction)
  {
    if (timelineEnd <= timelineStart) return;
    stopPlayback();
    showTimelineFraction((selected-timelineStart+direction*3600000L)/(double)(timelineEnd-timelineStart),true);
  }

  private void startPlayback()
  {
    if (timelineEnd <= timelineStart || !isResumed()) return;
    float start = (float)((selected-timelineStart)/(double)(timelineEnd-timelineStart));
    if (start >= 0.999f) start = 0;
    ValueAnimator animator = ValueAnimator.ofFloat(start,1f);
    animator.setInterpolator(new LinearInterpolator());
    animator.setDuration(Math.max(100,Math.round((1-start)*24000)));
    animator.addUpdateListener(value -> showTimelineFraction((Float)value.getAnimatedValue(),false));
    animator.addListener(new android.animation.AnimatorListenerAdapter() {
      @Override public void onAnimationEnd(android.animation.Animator value)
      {
        if (playback != animator) return;
        playback = null;
        play.setText(R.string.es_astro_play);
        showTimelineFraction(1,true);
      }
    });
    playback = animator;
    play.setText(R.string.es_instrument_pause);
    animator.start();
  }

  private void stopPlayback()
  {
    ValueAnimator old = playback;
    playback = null;
    if (old != null)
    {
      old.cancel();
      if (timelineEnd > timelineStart && dayChart != null && selected >= timelineStart && selected < timelineEnd)
        showTimelineFraction((selected-timelineStart)/(double)(timelineEnd-timelineStart),true);
    }
    if (play != null) play.setText(R.string.es_astro_play);
  }

  /** Live arrows use the real clock, not the selected date or playback cursor.
   * Sensor subscription exists only while a calculated rose is on this screen. */
  private boolean hasSolarRose()
  {
    return ordinaryRose!=null && ordinaryRose.result!=null ||
        terrainRose!=null && terrainRose.result!=null;
  }

  private void syncSolarOrientation()
  {
    if(!hasSolarRose())
    {
      stopSolarOrientation();
      refreshSolarReadouts();
      return;
    }
    if(isResumed() && solarSubscription==null)
    {
      solarPhone=MwmApplication.from(requireContext()).getPhoneMeasurements();
      solarSubscription=solarPhone.subscribe(EnumSet.of(Measurement.Quantity.TRUE_HEADING_DEG));
      refreshSolarOrientation.run();
    }
    else refreshSolarReadouts();
  }

  private void stopSolarOrientation()
  {
    terrainMain.removeCallbacks(refreshSolarOrientation);
    if(solarSubscription!=null) solarSubscription.close();
    solarSubscription=null;
    solarPhone=null;
  }

  private void refreshSolarReadouts()
  {
    if(utc==null) return;
    Measurement sample=solarPhone==null?null:solarPhone.latest(Measurement.Quantity.TRUE_HEADING_DEG);
    double heading=sample!=null && sample.isFresh(SystemClock.elapsedRealtimeNanos())?
        sample.value:Double.NaN;
    long now=System.currentTimeMillis();
    refreshSolarRose(ordinaryRose,ordinaryCurrentText,heading,now,false);
    refreshSolarRose(terrainRose,terrainCurrentText,heading,now,true);
  }

  private void refreshSolarRose(EventRose rose,TextView output,double heading,long now,boolean terrain)
  {
    if(rose==null || output==null) return;
    if(rose.result==null)
    {
      if(output.getVisibility()!=View.GONE)
      {
        output.setVisibility(View.GONE);
        output.setText("");
      }
      return;
    }
    output.setVisibility(View.VISIBLE);
    if(!rose.refresh(heading,now)) return;
    String orientation=getString(Double.isFinite(heading)?R.string.es_ui_astro_live_heading:
        R.string.es_ui_astro_fixed_heading);
    if(rose.current==null)
    {
      output.setText(getString(R.string.es_ui_astro_sun_now_unavailable)+"\n"+orientation);
      return;
    }
    var sun=rose.current;
    int state=switch(sun.visibility()) {
      case ABOVE -> R.string.es_ui_astro_sun_visible;
      case BELOW -> terrain?R.string.es_ui_astro_sun_hidden:R.string.es_ui_astro_sun_night;
      case UNKNOWN -> R.string.es_ui_astro_sun_unknown;
    };
    String az=sun.hasDirection()?getString(R.string.es_astro_angle,sun.azimuthDegrees()):"—";
    output.setText(getString(R.string.es_ui_astro_sun_now,format(now,"yyyy-MM-dd HH:mm:ss Z"),
        getString(R.string.es_astro_direction,az,sun.altitudeDegrees()),getString(state))
        +"\n"+orientation);
  }

  @Override public void onResume()
  {
    super.onResume();
    if(currentPosition!=null) startObserverMeasurements();
    syncSolarOrientation();
  }

  private void startObserverMeasurements()
  {
    if(!isResumed() || altitudeSubscription!=null) return;
    phone=MwmApplication.from(requireContext()).getPhoneMeasurements();
    altitudeSubscription=phone.subscribe(EnumSet.of(app.organicmaps.sdk.measurements.Measurement.Quantity.AUTO_ALTITUDE_M));
    refreshAltitude.run();
  }

  private void stopObserverMeasurements()
  {
    terrainMain.removeCallbacks(refreshAltitude);
    if(altitudeSubscription!=null) altitudeSubscription.close();
    altitudeSubscription=null;phone=null;
  }

  @Override public void onPause()
  {
    clearTerrainResult();
    stopObserverMeasurements();
    dismissMomentPicker();
    stopPlayback();
    stopSolarOrientation();
    super.onPause();
  }

  /** Week starts today in the selected zone, independent of the selected ephemeris date. */
  private void calculateCalendar(boolean week)
  {
    calculateCalendar(week,week ? System.currentTimeMillis() : selected);
  }

  private void calculateCalendar(boolean week,long instant)
  {
    TextView output = week ? weekCalendarText : selectedCalendarText;
    output.setText("");
    output.setVisibility(View.GONE);
    double lat = read(latitude), lon = read(longitude);
    if (!(lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180))
    {
      message(R.string.es_astro_bad_coordinates);
      return;
    }
    int year = calendar(instant).get(Calendar.YEAR);
    if (year < 1900 || year > 2100)
    {
      message(R.string.es_astro_bad_date);
      return;
    }
    try
    {
      long start = dayStart(instant);
      StringBuilder text = new StringBuilder(zone().getID()).append("\n\n");
      int days = week ? 7 : 1;
      for (int i = 0; i < days; i++)
      {
        long end = nextDay(start), duration = end - start;
        if (i != 0) text.append("\n\n");
        DayEvents sun = Astronomy.events(Body.SUN, lat, lon, start, end, Astronomy.SUN_HORIZON);
        DayEvents moon = Astronomy.events(Body.MOON, lat, lon, start, end, Astronomy.MOON_HORIZON);
        text.append(format(start, "yyyy-MM-dd")).append("\n")
            .append(eventDirections(SolarEventDirections.ordinary(new TerrainGeometry.Point(lat,lon),sun))).append("\n")
            .append(sun.aboveMs==duration?getString(R.string.es_astro_above_all_day)+"\n":
                sun.aboveMs==0?getString(R.string.es_astro_below_all_day)+"\n":"")
            .append(daylight(sun)).append("\n")
            .append(crossings(R.string.es_astro_civil, Astronomy.events(Body.SUN, lat, lon, start, end, -6), duration)).append("\n")
            .append(crossings(R.string.es_astro_nautical, Astronomy.events(Body.SUN, lat, lon, start, end, -12), duration)).append("\n")
            .append(crossings(R.string.es_astro_astronomical, Astronomy.events(Body.SUN, lat, lon, start, end, -18), duration)).append("\n")
            .append(crossings(R.string.es_astro_moon_horizon, moon, duration)).append("\n")
            .append(phase(start + duration / 2));
        start = end;
      }
      output.setText(text);
      output.setVisibility(View.VISIBLE);
      if(week) weekCalendarInstant=instant;
      else selectedCalendarInstant=instant;
    }
    catch (IllegalArgumentException ex)
    {
      output.setText("");
      message(R.string.es_astro_bad_date);
    }
  }

  private void saveForm(@NonNull Bundle out)
  {
    if(latitude==null && lastViewState!=null)
    {
      out.putAll(lastViewState);
      return;
    }
    out.putLong("instant", selected);
    if (latitude != null)
    {
      out.putString("latitude", latitude.getText().toString());
      out.putString("longitude", longitude.getText().toString());
      out.putString("height", height.getText().toString());
      out.putString("observer_height",observerHeight.getText().toString());
      out.putString("terrain_radius",terrainRadius.getText().toString());
      out.putBoolean("utc", utc.isChecked());
      out.putBoolean("moment_calculated",timelineEnd>timelineStart && momentPanel.getVisibility()==View.VISIBLE);
      out.putBoolean("date_calculated",selectedCalendarText.getVisibility()==View.VISIBLE);
      out.putBoolean("week_calculated",weekCalendarText.getVisibility()==View.VISIBLE);
      out.putLong("date_anchor",selectedCalendarInstant);
      out.putLong("week_anchor",weekCalendarInstant);
    }
  }

  @Override public void onSaveInstanceState(@NonNull Bundle out)
  {
    saveForm(out);
    super.onSaveInstanceState(out);
  }

  @Override public void onDestroyView()
  {
    dismissMomentPicker();
    stopPlayback();
    lastViewState=new Bundle();
    saveForm(lastViewState);
    latitude.removeTextChangedListener(inputs);
    longitude.removeTextChangedListener(inputs);
    height.removeTextChangedListener(inputs);
    clearTerrainResult();
    stopObserverMeasurements();
    observerHeight.removeTextChangedListener(inputs);
    terrainRadius.removeTextChangedListener(inputs);
    observerHeight=terrainRadius=null;terrainText=null;terrainCalculate=null;currentPosition=null;
    dayChart = null;
    timelinePanel = momentPanel = null;
    prompt=timelineMoment=null;
    play = null;
    latitude = longitude = height = null;
    date = time = null;
    utc = null;
    zoneLabel = sunText = moonText = starText = shadowText = selectedCalendarText = weekCalendarText = null;
    solarRose = null;
    stopSolarOrientation();
    ordinaryRose=terrainRose=null;
    ordinaryCurrentText=terrainCurrentText=null;
    super.onDestroyView();
  }

  /** Shared rotating true-north frame for event and live solar directions.
   * North-up fallback is labelled; no magnetic heading substitution. */
  private static final class EventRose extends View
  {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    private final int ink;
    private SolarEventDirections.Result result;
    private TerrainGeometry.Point point;
    private TerrainHorizon.Result horizon;
    private SolarEventDirections.Current current;
    private double heading=Double.NaN;
    private long lastSecond=Long.MIN_VALUE;
    EventRose(Context context)
    {
      super(context);
      ink=new TextView(context).getCurrentTextColor();
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
      setVisibility(GONE);
    }
    void show(SolarEventDirections.Result value,TerrainGeometry.Point site,TerrainHorizon.Result skyline)
    {
      result=value;point=site;horizon=skyline;current=null;
      lastSecond=Long.MIN_VALUE;
      setVisibility(value!=null?VISIBLE:GONE);
      invalidate();
    }

    /** Returns true only when the adjacent readout needs updating. */
    boolean refresh(double trueHeading,long now)
    {
      boolean orientationChanged=Double.isFinite(heading)!=Double.isFinite(trueHeading);
      boolean rotationChanged=Double.compare(heading,trueHeading)!=0;
      heading=trueHeading;
      long second=now/1000L;
      boolean newMoment=second!=lastSecond;
      if(newMoment)
      {
        lastSecond=second;
        try
        {
          current=horizon==null?SolarEventDirections.ordinaryCurrent(point,now):
              SolarEventDirections.terrainCurrent(horizon,now);
        }
        catch(IllegalArgumentException ex) { current=null; }
      }
      if(rotationChanged || newMoment) invalidate();
      return orientationChanged || newMoment;
    }
    @Override protected void onDraw(Canvas canvas)
    {
      super.onDraw(canvas);
      if(result==null) return;
      float dp=getResources().getDisplayMetrics().density;
      float x=getWidth()/2f,y=getHeight()/2f,r=Math.min(x,y)-14*dp;
      if(r<42*dp) return;
      paint.setColor(ink);
      paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(dp);paint.setAlpha(130);
      canvas.drawCircle(x,y,r,paint);
      for(int a=0;a<360;a+=15)
      {
        double angle=Math.toRadians(SolarEventDirections.screenBearing(a,heading));
        float dx=(float)Math.sin(angle),dy=-(float)Math.cos(angle);
        float inner=r-dp*(a%30==0?8:4);
        canvas.drawLine(x+inner*dx,y+inner*dy,x+r*dx,y+r*dy,paint);
      }
      paint.setAlpha(255);paint.setStyle(Paint.Style.FILL);
      paint.setTextAlign(Paint.Align.CENTER);paint.setTextSize(13*dp);
      int[] labels={R.string.es_compass_north,R.string.es_compass_east,
          R.string.es_compass_south,R.string.es_compass_west};
      for(int i=0;i<4;i++)
      {
        double angle=Math.toRadians(SolarEventDirections.screenBearing(i*90,heading));
        canvas.drawText(getContext().getString(labels[i]),x+(r-19*dp)*(float)Math.sin(angle),
            y-(r-19*dp)*(float)Math.cos(angle)+4*dp,paint);
      }
      for(var event:result.events())
      {
        if(!event.hasDirection()) continue;
        canvas.save();canvas.rotate((float)SolarEventDirections.screenBearing(event.azimuthDegrees(),heading),x,y);
        float length=(r-32*dp)*(event.rising()?.82f:.65f);
        paint.setStrokeWidth(2*dp);paint.setStyle(Paint.Style.STROKE);
        if(!event.rising()) paint.setPathEffect(new android.graphics.DashPathEffect(new float[]{5*dp,4*dp},0));
        canvas.drawLine(x,y,x,y-length,paint);
        paint.setPathEffect(null);
        float head=Math.min(10*dp,length*.45f),half=Math.min(6*dp,length*.30f);
        path.reset();path.moveTo(x,y-length);
        path.lineTo(x-half,y-length+head);path.lineTo(x+half,y-length+head);path.close();
        paint.setStyle(event.rising()?Paint.Style.FILL:Paint.Style.STROKE);
        canvas.drawPath(path,paint);
        canvas.restore();
      }
      if(current!=null && current.hasDirection())
      {
        boolean lightInk=androidx.core.graphics.ColorUtils.calculateLuminance(ink)>.5;
        int color=switch(current.visibility()) {
          case ABOVE -> lightInk?0xffffc45b:0xff9a5000;
          case BELOW -> lightInk?0xff9fc5ff:0xff285ca8;
          case UNKNOWN -> ink;
        };
        canvas.save();
        canvas.rotate((float)SolarEventDirections.screenBearing(current.azimuthDegrees(),heading),x,y);
        float length=r-32*dp;
        paint.setColor(color);paint.setAlpha(255);
        paint.setStrokeWidth(3*dp);paint.setStyle(Paint.Style.STROKE);
        if(current.visibility()==TerrainSunEvents.State.UNKNOWN)
          paint.setPathEffect(new android.graphics.DashPathEffect(new float[]{3*dp,4*dp},0));
        float head=Math.min(14*dp,length*.45f),half=Math.min(9*dp,length*.30f);
        canvas.drawLine(x,y,x,y-length+head,paint);
        paint.setPathEffect(null);
        path.reset();path.moveTo(x,y-length);
        path.lineTo(x-half,y-length+head);path.lineTo(x+half,y-length+head);path.close();
        paint.setStyle(current.visibility()==TerrainSunEvents.State.ABOVE?Paint.Style.FILL:Paint.Style.STROKE);
        canvas.drawPath(path,paint);
        canvas.restore();
      }
      paint.setColor(ink);paint.setStyle(Paint.Style.FILL);canvas.drawCircle(x,y,3*dp,paint);
    }
  }

  private static final class SolarRose extends View
  {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final int ink;
    double bearing = Double.NaN;
    SolarRose(Context context)
    {
      super(context);
      ink = new TextView(context).getCurrentTextColor();
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    @Override protected void onDraw(Canvas canvas)
    {
      super.onDraw(canvas);
      float dp = getResources().getDisplayMetrics().density;
      float radius = Math.min(getWidth(), getHeight()) / 2f - 10 * dp;
      if (radius < 40 * dp || Double.isNaN(bearing)) return;
      CompassRose.draw(getContext(), canvas, paint, path, ink, getWidth()/2f, getHeight()/2f,
          radius, bearing, bearing, 0, true);
    }
  }
}
