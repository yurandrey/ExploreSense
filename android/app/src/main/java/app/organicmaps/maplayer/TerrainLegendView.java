// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.maplayer;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import app.organicmaps.R;
import app.organicmaps.sdk.terrain.NativeTerrain;

/** Provisional legend inside layer controls, not a second palette.
 * Colors and numeric samples come from the portable renderer kernel. */
final class TerrainLegendView extends LinearLayout
{
  TerrainLegendView(Context context)
  {
    super(context);
    setOrientation(VERTICAL);
  }

  private int dp(int value)
  { return Math.round(value*getResources().getDisplayMetrics().density); }

  private void line(int string)
  {
    var text=new TextView(getContext());
    text.setText(string);
    addView(text,new LayoutParams(-1,-2));
  }

  private View swatch(int color)
  {
    var view=new View(getContext());
    var shape=new GradientDrawable();
    shape.setColor(color);
    shape.setCornerRadius(dp(2));
    shape.setStroke(dp(1),Color.GRAY);
    view.setBackground(shape);
    view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    return view;
  }

  void showLayer(NativeTerrain.RasterLayer layer)
  {
    removeAllViews();
    setVisibility(layer==null?GONE:VISIBLE);
    if(layer==null) return;
    line(R.string.es_raster_legend_title);
    boolean aspect=layer==NativeTerrain.RasterLayer.ASPECT ||
        layer==NativeTerrain.RasterLayer.SHADED_ASPECT;
    boolean shaded=layer==NativeTerrain.RasterLayer.SHADED_SLOPE ||
        layer==NativeTerrain.RasterLayer.SHADED_ASPECT;
    boolean illumination=layer==NativeTerrain.RasterLayer.HILLSHADE;
    if(shaded) line(R.string.es_raster_legend_shading);
    int[] directions={R.string.es_raster_n,R.string.es_raster_ne,R.string.es_raster_e,
        R.string.es_raster_se,R.string.es_raster_s,R.string.es_raster_sw,R.string.es_raster_w,R.string.es_raster_nw};
    for(var entry:NativeTerrain.rasterLegend(layer))
    {
      var row=new LinearLayout(getContext());
      row.setGravity(android.view.Gravity.CENTER_VERTICAL);
      row.setMinimumHeight(dp(24));
      var params=new LayoutParams(dp(32),dp(16));
      params.setMarginEnd(dp(6));
      row.addView(swatch(entry.litArgb()),params);
      if(shaded)
      {
        var other=new LayoutParams(dp(32),dp(16));
        other.setMarginEnd(dp(6));
        row.addView(swatch(entry.shadowArgb()),other);
      }
      String value=aspect && entry.value()==-1?getResources().getString(R.string.es_raster_legend_flat):
          aspect?getResources().getString(R.string.es_raster_legend_direction,
              getResources().getString(directions[entry.value()/45]),entry.value()):
          getResources().getString(illumination?R.string.es_raster_legend_percent:
              R.string.es_raster_legend_degrees,entry.value());
      var text=new TextView(getContext());
      text.setText(value);
      row.addView(text,new LayoutParams(0,-2,1));
      addView(row,new LayoutParams(-1,-2));
    }
    if(aspect) line(R.string.es_raster_legend_aspect_note);
    if(illumination) line(R.string.es_raster_legend_light_note);
    line(R.string.es_raster_legend_coverage);
  }
}
