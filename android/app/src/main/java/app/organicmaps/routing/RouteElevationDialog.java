package app.organicmaps.routing;

import android.app.Activity;
import android.view.LayoutInflater;
import android.view.View;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.measurements.RouteElevation;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import app.organicmaps.widget.placepage.ElevationProfileViewRenderer;

/** Opens the existing CoMaps elevation profile for a calculated route, without creating a track. */
public final class RouteElevationDialog
{
  private RouteElevationDialog() {}

  public static void show(Activity activity)
  {
    RoutingController controller = RoutingController.get();
    if (!controller.isPlanning() || !controller.isBuilt() || controller.isPreviewingTurn() ||
        controller.isRulerRouterType() || controller.isVehicleRouterType() || controller.isTransitType())
    {
      unavailable(activity);
      return;
    }
    final RouteElevation data;
    try { data = new RouteElevation(Framework.nativeGetRouteElevationSamples()); }
    catch (IllegalArgumentException ex) { unavailable(activity); return; }

    View content = LayoutInflater.from(activity).inflate(R.layout.elevation_profile_bottom_sheet,null,false);
    ElevationProfileViewRenderer renderer = new ElevationProfileViewRenderer();
    renderer.initialize(content);
    renderer.renderRoute(data);
    new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_profile_title)
        .setView(content).setPositiveButton(android.R.string.ok,null).show();
  }

  private static void unavailable(Activity activity)
  {
    new PaletteAlertDialogBuilder(activity).setTitle(R.string.es_profile_title)
        .setMessage(R.string.es_profile_unavailable).setPositiveButton(android.R.string.ok,null).show();
  }
}
