package app.organicmaps.routing;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.LayoutInflater;
import android.graphics.Typeface;
import com.google.android.material.card.MaterialCardView;
import app.organicmaps.util.ThemeUtils;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.routing.MixedRouteDraft;
import app.organicmaps.sdk.routing.MixedRoutePlan;
import app.organicmaps.sdk.routing.MixedRoutePlan.Mode;
import app.organicmaps.sdk.routing.ResultCodes;
import app.organicmaps.sdk.routing.RouteMarkData;
import app.organicmaps.sdk.routing.RouteMarkType;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Planning-only mixed route: one explicit mode per leg, no mutation of the ordinary route. */
public final class MixedRouteDialog
{
  private static final int MAX_PREVIEW_POINTS = 40_000;
  private static final Mode[] MODES = {Mode.VEHICLE, Mode.PEDESTRIAN, Mode.BICYCLE, Mode.RULER};

  public interface PreviewListener { void onPreview(long id); }
  public interface JourneyListener { boolean onBegin(long id); }

  private final Activity activity;
  private final MixedRouteDraft draft;
  private final PreviewListener previewListener;
  private final JourneyListener journeyListener;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final List<TextView> legResults = new ArrayList<>();
  private final List<Button> modeButtons = new ArrayList<>();
  private MixedRoutePlan plan;
  private AlertDialog dialog;
  private AlertDialog modeDialog;
  private TextView status, totals, previewNote;
  private Button build, cancel, showMap, save, beginJourney;
  private boolean saving;
  private Diagram diagram;
  private long job;
  private boolean displayed, mapAvailable, keepPreview, completeResult;

  private MixedRouteDialog(Activity activity, MixedRouteDraft draft, MixedRoutePlan plan,
                           PreviewListener previewListener, JourneyListener journeyListener)
  {
    this.activity = activity;
    this.draft = draft;
    this.plan = plan;
    this.previewListener = previewListener;
    this.journeyListener = journeyListener;
  }

  public static AlertDialog show(Activity activity, RouteMarkData[] points, Router initialMode,
                                 MixedRouteDraft draft, PreviewListener previewListener, JourneyListener journeyListener)
  {
    if (points == null || points.length < 2 || points.length - 1 > MixedRoutePlan.MAX_LEGS ||
        points[0].mPointType != RouteMarkType.Start ||
        points[points.length - 1].mPointType != RouteMarkType.Finish)
    {
      Toast.makeText(activity, R.string.es_mixed_point_limit, Toast.LENGTH_SHORT).show();
      return null;
    }
    double[] coordinates = new double[points.length * 2];
    for (int i = 0; i < points.length; i++)
    {
      RouteMarkData point = points[i];
      if (point.mIsPassed)
      {
        Toast.makeText(activity, R.string.es_mixed_unavailable, Toast.LENGTH_SHORT).show();
        return null;
      }
      double lat = point.mLat, lon = point.mLon;
      if (point.mIsMyPosition)
      {
        Location fix = MwmApplication.from(activity).getLocationHelper().getSavedLocation();
        long now = SystemClock.elapsedRealtimeNanos();
        if (fix == null || fix.isFromMockProvider() || !fix.hasAccuracy() ||
            !(fix.getAccuracy() >= 0 && fix.getAccuracy() <= 100) ||
            fix.getElapsedRealtimeNanos() <= 0 || now < fix.getElapsedRealtimeNanos() ||
            now - fix.getElapsedRealtimeNanos() > 30_000_000_000L)
        {
          Toast.makeText(activity, R.string.es_mixed_location_missing, Toast.LENGTH_LONG).show();
          return null;
        }
        lat = fix.getLatitude();
        lon = fix.getLongitude();
      }
      if (!(lat >= -85.0511287798066 && lat <= 85.0511287798066 && lon >= -180 && lon <= 180))
      {
        Toast.makeText(activity, R.string.es_geo_invalid, Toast.LENGTH_SHORT).show();
        return null;
      }
      coordinates[2*i] = lat;
      coordinates[2*i+1] = lon;
    }
    Mode initial = switch (initialMode)
    {
      case Vehicle -> Mode.VEHICLE;
      case Pedestrian -> Mode.PEDESTRIAN;
      case Bicycle -> Mode.BICYCLE;
      case Transit -> Mode.PEDESTRIAN; // Legacy ordinary preference only.
      case Ruler -> Mode.RULER;
    };
    try
    {
      return new MixedRouteDialog(activity, draft, draft.reconcile(coordinates, initial), previewListener, journeyListener).open();
    }
    catch (IllegalArgumentException ex)
    {
      Toast.makeText(activity, R.string.es_mixed_unavailable, Toast.LENGTH_SHORT).show();
      return null;
    }
  }

  private AlertDialog open()
  {
    ScrollView scroll = new ScrollView(activity);
    LinearLayout body = new LinearLayout(activity);
    body.setOrientation(LinearLayout.VERTICAL);
    int pad = dp(activity, 16);
    body.setPadding(pad, pad, pad, pad);
    scroll.addView(body);
    LinearLayout legs = body;
    for (int i = 0; i < plan.legCount(); i++)
    {
      final int leg = i;
      MixedRoutePlan.Waypoint a = plan.points().get(i), b = plan.points().get(i+1);
      LinearLayout card=card(legs);
      TextView title = text(card, activity.getString(R.string.es_mixed_leg, i+1, i+2));
      title.setTextSize(18);
      title.setTypeface(title.getTypeface(),Typeface.BOLD);
      androidx.core.view.ViewCompat.setAccessibilityHeading(title,true);
      text(card, String.format(Locale.ROOT, "%.5f, %.5f\n↓\n%.5f, %.5f", a.lat, a.lon, b.lat, b.lon));
      Button mode = button(card, activity.getString(label(plan.modes().get(i))));
      mode.setOnClickListener(v -> chooseMode(leg));
      modeButtons.add(mode);
      legResults.add(text(card, "—"));
    }

    LinearLayout actions = new LinearLayout(activity);
    actions.setOrientation(LinearLayout.HORIZONTAL);
    body.addView(actions);
    build = weightedButton(actions, activity.getString(R.string.es_mixed_build),true);
    cancel = weightedButton(actions, activity.getString(R.string.es_mixed_cancel),false);
    build.setOnClickListener(v -> start());
    cancel.setOnClickListener(v -> clearJob(R.string.es_mixed_cancelled));
    LinearLayout result=card(body);
    status = text(result, activity.getString(readyForCalculation() ? R.string.es_mixed_idle : R.string.es_mixed_assign_all));
    totals = text(result, "");
    totals.setTextSize(19);
    totals.setTypeface(totals.getTypeface(),Typeface.BOLD);
    previewNote = text(result, "");
    showMap = button(body, activity.getString(R.string.es_mixed_show_map));
    showMap.setOnClickListener(v -> showOnMap());
    beginJourney = actionButton(body, activity.getString(R.string.es_mixed_begin_journey),true,false);
    beginJourney.setOnClickListener(v -> beginJourney());
    save = button(body, activity.getString(R.string.es_mixed_save));
    save.setOnClickListener(v -> saveNamed());
    diagram = new Diagram(activity);
    diagram.setVisibility(View.GONE);
    result.addView(diagram, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 240)));
    TextView help=text(body,activity.getString(R.string.es_mixed_help));
    help.setTextSize(14);
    dialog = new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_mixed_title)
        .setView(scroll).setPositiveButton(android.R.string.ok, null).create();
    dialog.setOnDismissListener(d -> {
      if (modeDialog != null)
      {
        modeDialog.dismiss();
        modeDialog = null;
      }
      handler.removeCallbacks(poll);
      if (job != 0 && !keepPreview) Framework.nativeCancelMixedPlanning(job);
      job = 0;
    });
    updateButtons(false);
    dialog.show();
    return dialog;
  }

  private void chooseMode(int leg)
  {
    CharSequence[] labels = new CharSequence[MODES.length];
    for (int i = 0; i < MODES.length; i++) labels[i] = activity.getText(label(MODES[i]));
    if (modeDialog != null) modeDialog.dismiss();
    modeDialog = new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_mixed_mode)
        .setSingleChoiceItems(labels, java.util.Arrays.asList(MODES).indexOf(plan.modes().get(leg)), (d, which) -> {
          if (plan.modes().get(leg) != MODES[which])
          {
            clearJob(R.string.es_mixed_idle);
            plan = draft.assign(leg, MODES[which]);
            modeButtons.get(leg).setText(label(MODES[which]));
            status.setText(readyForCalculation() ? R.string.es_mixed_idle : R.string.es_mixed_assign_all);
            updateButtons(false);
          }
          d.dismiss();
        }).setNegativeButton(android.R.string.cancel, null).create();
    modeDialog.setOnDismissListener(d -> {
      if (modeDialog == d) modeDialog = null;
    });
    modeDialog.show();
  }

  private static int wire(Mode mode)
  {
    return switch (mode)
    {
      case VEHICLE -> 0;
      case PEDESTRIAN -> 1;
      case BICYCLE -> 2;
      case TRANSIT -> 3;
      case RULER -> 4;
    };
  }

  private static int label(Mode mode)
  {
    if (mode == null) return R.string.es_mixed_unassigned;
    return switch (mode)
    {
      case VEHICLE -> R.string.es_mixed_vehicle;
      case PEDESTRIAN -> R.string.es_mixed_pedestrian;
      case BICYCLE -> R.string.es_mixed_bicycle;
      case TRANSIT -> R.string.es_mixed_transit_disabled;
      case RULER -> R.string.es_mixed_ruler;
    };
  }

  private boolean readyForCalculation()
  {
    return plan.ready() && !plan.modes().contains(Mode.TRANSIT);
  }

  private void start()
  {
    clearJob(R.string.es_mixed_idle);
    if (!readyForCalculation()) return;
    double[] pairs = new double[plan.points().size()*2];
    int[] modes = new int[plan.legCount()];
    for (int i = 0; i < plan.points().size(); i++)
    {
      pairs[2*i] = plan.points().get(i).lat;
      pairs[2*i+1] = plan.points().get(i).lon;
    }
    for (int i = 0; i < modes.length; i++) modes[i] = wire(plan.modes().get(i));
    job = Framework.nativeStartMixedPlanning(plan.revision, pairs, modes);
    if (job == 0)
    {
      status.setText(R.string.es_mixed_unavailable);
      return;
    }
    displayed = false;
    status.setText(R.string.es_mixed_running);
    updateButtons(true);
    handler.post(poll);
  }

  private final Runnable poll = new Runnable() {
    @Override public void run()
    {
      if (job == 0 || dialog == null || !dialog.isShowing() || activity.isFinishing()) return;
      int state = Framework.nativeGetMixedPlanningStatus(job);
      if (state == 0 || state == 3 || state == 4)
      {
        clearJob(state == 3 ? R.string.es_mixed_failed : R.string.es_mixed_cancelled);
        return;
      }
      if (state == 2 && !displayed)
      {
        displayed = true;
        showResult();
        updateButtons(false);
      }
      // Continue lightweight generation validation even after completion.
      if (job != 0) handler.postDelayed(this, displayed ? 500 : 200);
    }
  };

  private void clearJob(int message)
  {
    handler.removeCallbacks(poll);
    if (job != 0) Framework.nativeCancelMixedPlanning(job);
    job = 0;
    displayed = false;
    mapAvailable = false;
    completeResult = false;
    for (TextView result : legResults) result.setText("—");
    if (status != null) status.setText(message);
    if (totals != null) totals.setText("");
    if (previewNote != null) previewNote.setText("");
    if (diagram != null)
    {
      diagram.setLines(new ArrayList<>());
      diagram.setVisibility(View.GONE);
    }
    updateButtons(false);
  }

  private void updateButtons(boolean running)
  {
    if (build == null) return;
    build.setEnabled(!running && readyForCalculation());
    cancel.setEnabled(job != 0);
    if (showMap != null) showMap.setEnabled(!running && job != 0 && mapAvailable);
    if (beginJourney != null) beginJourney.setEnabled(!running && job != 0 && completeResult);
    if (save != null) save.setEnabled(!saving && readyForCalculation());
    if (!running && !readyForCalculation())
      status.setText(plan.modes().contains(Mode.TRANSIT) ? R.string.es_mixed_replace_transit :
          R.string.es_mixed_assign_all);
  }

  private void saveNamed()
  {
    if (!readyForCalculation() || saving) return;
    android.widget.EditText name = new android.widget.EditText(activity);
    name.setSingleLine(true);
    name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(MixedRouteLibrary.MAX_NAME)});
    name.setHint(R.string.es_mixed_name);
    if (modeDialog != null) modeDialog.dismiss();
    modeDialog = new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_mixed_save)
        .setMessage(R.string.es_mixed_save_help).setView(name)
        .setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null).create();
    modeDialog.setOnDismissListener(d -> { if (modeDialog == d) modeDialog = null; });
    modeDialog.show();
    modeDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
      String title = name.getText().toString().trim();
      if (title.isEmpty())
      {
        name.setError(activity.getString(R.string.es_mixed_name));
        return;
      }
      MixedRoutePlan snapshot = plan;
      saving = true;
      save.setEnabled(false);
      modeDialog.dismiss();
      Context context = activity.getApplicationContext();
      app.organicmaps.sdk.util.concurrency.ThreadPool.getStorage().execute(() -> {
        boolean ok = false;
        try { MixedRouteLibrary.save(context, title, snapshot); ok = true; }
        catch (Exception ignored) {}
        final boolean success = ok;
        handler.post(() -> {
          saving = false;
          if (!activity.isFinishing() && !activity.isDestroyed() && dialog.isShowing())
          {
            save.setEnabled(readyForCalculation());
            Toast.makeText(activity, success ? R.string.es_mixed_saved : R.string.es_mixed_library_error,
                Toast.LENGTH_LONG).show();
          }
        });
      });
    });
  }

  private void beginJourney()
  {
    if (job == 0 || !completeResult || !journeyListener.onBegin(job))
    {
      Toast.makeText(activity, R.string.es_mixed_unavailable, Toast.LENGTH_SHORT).show();
      return;
    }
    keepPreview = true;
    dialog.dismiss();
  }

  private void showOnMap()
  {
    if (job == 0 || !mapAvailable || !Framework.nativeShowMixedPlanningPreview(job))
    {
      Toast.makeText(activity, R.string.es_mixed_map_unavailable, Toast.LENGTH_SHORT).show();
      return;
    }
    keepPreview = true;
    previewListener.onPreview(job);
    dialog.dismiss();
  }

  private String time(double seconds)
  {
    if (!(seconds >= 0 && seconds < 1e12)) return "—";
    long s = Math.round(seconds);
    return String.format(Locale.getDefault(), "%d:%02d:%02d", s/3600, s/60%60, s%60);
  }

  private void showResult()
  {
    double[] metrics = Framework.nativeGetMixedPlanningMetrics(job);
    if (metrics == null || metrics.length != plan.legCount()*4)
    {
      clearJob(R.string.es_mixed_failed);
      return;
    }
    double distance = 0, seconds = 0;
    boolean allTime = true, previewAvailable = true;
    int success = 0, totalPoints = 0;
    List<Line> lines = new ArrayList<>();
    for (int i = 0; i < plan.legCount(); i++)
    {
      int code = (int) metrics[i*4];
      double d = metrics[i*4+1], t = metrics[i*4+2];
      if ((code == ResultCodes.NO_ERROR || code == ResultCodes.HAS_WARNINGS) && d > 0 && !Double.isInfinite(d))
      {
        success++;
        distance += d;
        allTime &= t >= 0 && !Double.isInfinite(t);
        if (t >= 0 && !Double.isInfinite(t)) seconds += t;
        legResults.get(i).setText(activity.getString(R.string.es_mixed_leg_ok, d/1000, time(t)));
        if (previewAvailable)
        {
          double[] geometry = Framework.nativeGetMixedPlanningGeometry(job, i);
          if (geometry == null || geometry.length < 4 || geometry.length%2 != 0 ||
              geometry.length/2 > MAX_PREVIEW_POINTS-totalPoints)
          {
            previewAvailable = false;
            lines.clear();
          }
          else
          {
            totalPoints += geometry.length/2;
            lines.add(new Line(i, plan.modes().get(i), geometry));
          }
        }
      }
      else
      {
        allTime = false;
        String[] maps = Framework.nativeGetMixedPlanningMissingMaps(job, i);
        String error = activity.getString(code == ResultCodes.NEED_MORE_MAPS ?
            R.string.es_mixed_missing_maps : R.string.es_mixed_leg_error, code);
        if (maps != null && maps.length > 0)
          error += "\n" + android.text.TextUtils.join(", ", maps);
        legResults.get(i).setText(error);
      }
    }
    double[] transitions = Framework.nativeGetMixedPlanningTransitions(job);
    if (transitions == null || transitions.length != (plan.legCount()-1)*6)
    {
      clearJob(R.string.es_mixed_failed);
      return;
    }
    for (int i = 0; i < plan.legCount()-1; i++)
    {
      int offset = i*6;
      double d = transitions[offset], t = transitions[offset+1];
      if (!(d > 10) || Double.isInfinite(d)) continue;
      distance += d;
      if (t >= 0 && !Double.isInfinite(t)) seconds += t;
      else allTime = false;
      legResults.get(i).append("\n" + activity.getString(R.string.es_mixed_transition_gap, d, time(t)));
      if (previewAvailable)
      {
        if (totalPoints > MAX_PREVIEW_POINTS-2)
        {
          previewAvailable = false;
          lines.clear();
        }
        else
        {
          totalPoints += 2;
          int position = 0;
          while (position < lines.size() && lines.get(position).index <= i) position++;
          lines.add(position, new Line(i, Mode.PEDESTRIAN,
              java.util.Arrays.copyOfRange(transitions, offset+2, offset+6), true));
        }
      }
    }
    mapAvailable = success > 0;
    boolean complete = success == plan.legCount();
    completeResult = complete;
    status.setText(complete ? R.string.es_mixed_complete : R.string.es_mixed_partial);
    totals.setText(activity.getString(complete ? R.string.es_mixed_total : R.string.es_mixed_subtotal,
        success, plan.legCount(), distance/1000, complete && allTime ? time(seconds) : "—"));
    if (previewAvailable && !lines.isEmpty())
    {
      diagram.setLines(lines);
      diagram.setVisibility(View.VISIBLE);
      previewNote.setText(R.string.es_mixed_diagram);
    }
    else if (success > 0) previewNote.setText(R.string.es_mixed_diagram_unavailable);
  }

  private static TextView text(LinearLayout parent, String value)
  {
    TextView view = new TextView(parent.getContext());
    view.setText(value);
    view.setPadding(0, dp(parent.getContext(), 4), 0, dp(parent.getContext(), 4));
    parent.addView(view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT));
    return view;
  }

  private static LinearLayout card(LinearLayout parent)
  {
    Context context=parent.getContext();
    MaterialCardView surface=new MaterialCardView(context);
    surface.setRadius(dp(context,16));
    surface.setStrokeWidth(0);
    surface.setCardElevation(0);
    surface.setCardBackgroundColor(ThemeUtils.getColor(context,
        com.google.android.material.R.attr.colorSurfaceContainerLow));
    LinearLayout.LayoutParams outer=new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT);
    outer.setMargins(0,dp(context,6),0,dp(context,6));
    parent.addView(surface,outer);
    LinearLayout card=new LinearLayout(context);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setPadding(dp(context,12),dp(context,8),dp(context,12),dp(context,8));
    surface.addView(card,new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT));
    return card;
  }

  private static Button button(LinearLayout parent,String value)
  {
    return actionButton(parent,value,false,false);
  }

  private static Button weightedButton(LinearLayout parent,String value,boolean primary)
  {
    return actionButton(parent,value,primary,true);
  }

  private static Button actionButton(LinearLayout parent,String value,boolean primary,boolean weighted)
  {
    Button button=(Button)LayoutInflater.from(parent.getContext()).inflate(
        primary?R.layout.es_instrument_button_primary:R.layout.es_instrument_button_secondary,parent,false);
    button.setText(value);
    button.setAllCaps(false);
    LinearLayout.LayoutParams params=weighted?
        new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1):
        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
    int pad=dp(parent.getContext(),3);
    params.setMargins(pad,pad,pad,pad);
    parent.addView(button,params);
    return button;
  }

  private static int dp(Context context, int value)
  {
    return Math.round(context.getResources().getDisplayMetrics().density * value);
  }

  private static final class Line
  {
    final int index;
    final Mode mode;
    final double[] xy;
    final boolean connection;
    Line(int index, Mode mode, double[] xy) { this(index, mode, xy, false); }
    Line(int index, Mode mode, double[] xy, boolean connection)
    { this.index = index; this.mode = mode; this.xy = xy; this.connection = connection; }
  }

  private static final class Diagram extends View
  {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private List<Line> lines = new ArrayList<>();
    private double minX, maxX, minY, maxY;

    Diagram(Context context)
    {
      super(context);
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setLines(List<Line> input)
    {
      lines = input;
      minX = minY = Double.POSITIVE_INFINITY;
      maxX = maxY = Double.NEGATIVE_INFINITY;
      double reference = Double.NaN;
      for (Line line : lines)
      {
        for (int i = 0; i < line.xy.length; i += 2)
        {
          double x = line.xy[i], y = line.xy[i+1];
          // Unwrap across the dateline, without drawing a connector between different legs.
          if (!Double.isNaN(reference)) x += 360 * Math.rint((reference-x)/360);
          line.xy[i] = x;
          reference = x;
          minX = Math.min(minX,x); maxX = Math.max(maxX,x);
          minY = Math.min(minY,y); maxY = Math.max(maxY,y);
        }
      }
      invalidate();
    }

    private int color(Mode mode)
    {
      return switch (mode)
      {
        case VEHICLE -> 0xff347dca;
        case PEDESTRIAN -> 0xff258b62;
        case BICYCLE -> 0xffd18426;
        case TRANSIT -> 0xffa05ac7;
        case RULER -> 0xff808080;
      };
    }

    @Override protected void onDraw(Canvas canvas)
    {
      super.onDraw(canvas);
      if (lines.isEmpty()) return;
      float pad = dp(getContext(), 18);
      double w = maxX-minX, h = maxY-minY;
      if (getWidth() <= 2*pad || getHeight() <= 2*pad) return;
      double scale = Math.min((getWidth()-2*pad)/Math.max(w,1e-10),
          (getHeight()-2*pad)/Math.max(h,1e-10));
      float cx = getWidth()/2f, cy = getHeight()/2f;
      double mx = (minX+maxX)/2, my = (minY+maxY)/2;
      paint.setStrokeJoin(Paint.Join.ROUND);
      paint.setStrokeCap(Paint.Cap.ROUND);
      for (Line line : lines)
      {
        paint.setColor(color(line.mode));
        float width = getResources().getDisplayMetrics().density *
            (line.mode == Mode.VEHICLE ? 2.25f : 4.5f);
        paint.setStrokeWidth(width);
        // The small schematic uses its own legend; retain the native dash ratios.
        float dash = line.mode == Mode.PEDESTRIAN ? 4 : line.mode == Mode.BICYCLE ? 8 :
            line.mode == Mode.RULER ? 16 : 0;
        paint.setPathEffect(dash > 0 ? new DashPathEffect(new float[]{width*dash/2, width}, 0) : null);
        paint.setStyle(Paint.Style.STROKE);
        path.reset();
        for (int i = 0; i < line.xy.length; i += 2)
        {
          float x = cx+(float)((line.xy[i]-mx)*scale), y = cy-(float)((line.xy[i+1]-my)*scale);
          if (i == 0) path.moveTo(x,y); else path.lineTo(x,y);
        }
        canvas.drawPath(path,paint);
        paint.setPathEffect(null);
        if (line.connection) continue;
        paint.setStyle(Paint.Style.FILL);
        float x = cx+(float)((line.xy[0]-mx)*scale), y = cy-(float)((line.xy[1]-my)*scale);
        canvas.drawCircle(x,y,dp(getContext(),4),paint);
        paint.setTextSize(dp(getContext(),12));
        canvas.drawText(Integer.toString(line.index+1),x+dp(getContext(),5),y-dp(getContext(),5),paint);
      }
    }
  }
}
