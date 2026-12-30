// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.maplayer;

import android.content.Context;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.RadioButton;
import android.widget.EditText;
import android.widget.TextView;
import app.organicmaps.R;
import app.organicmaps.terrain.TerrainRasterController;
import app.organicmaps.sdk.terrain.NativeTerrain;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/** One explicit timestamp with offset, independent of later device-zone
 * changes. No ambiguous civil times or implicit map-zone inference. */
final class TerrainLightingControls extends LinearLayout
{
  private final RadioGroup modes;
  private final EditText moment;
  private final TextView hint;
  private final long savedTime;

  TerrainLightingControls(Context context)
  {
    super(context);
    setOrientation(VERTICAL);
    var title=new TextView(context);
    title.setText(R.string.es_raster_lighting_title);
    addView(title);
    modes=new RadioGroup(context);
    modes.setOrientation(VERTICAL);
    int[] labels={R.string.es_raster_light_fixed,R.string.es_raster_light_now,R.string.es_raster_light_selected};
    for(int i=0;i<labels.length;i++)
    {
      var radio=new RadioButton(context);
      radio.setId(i+1);
      radio.setText(labels[i]);
      modes.addView(radio);
    }
    addView(modes);
    savedTime=TerrainRasterController.selectedSunTime(context);
    moment=new EditText(context);
    moment.setSingleLine(true);
    moment.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    moment.setHint(R.string.es_raster_light_time_hint);
    moment.setContentDescription(getResources().getString(R.string.es_raster_light_time_hint));
    moment.setText(Instant.ofEpochMilli(savedTime).atZone(ZoneId.systemDefault()).toOffsetDateTime()
        .truncatedTo(ChronoUnit.MINUTES).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
    addView(moment,new LayoutParams(-1,-2));
    hint=new TextView(context);
    hint.setText(R.string.es_raster_light_note);
    addView(hint);
    modes.check(TerrainRasterController.lighting(context).ordinal()+1);
    modes.setOnCheckedChangeListener((group,id)->update());
    update();
  }

  private void update()
  {
    moment.setVisibility(mode()==TerrainRasterController.Lighting.SELECTED_SUN?VISIBLE:GONE);
    hint.setVisibility(mode()==TerrainRasterController.Lighting.FIXED?GONE:VISIBLE);
  }
  TerrainRasterController.Lighting mode()
  { return TerrainRasterController.Lighting.values()[modes.getCheckedRadioButtonId()-1]; }

  long selectedUtcMs()
  {
    if(mode()!=TerrainRasterController.Lighting.SELECTED_SUN) return savedTime;
    try
    {
      long utc=OffsetDateTime.parse(moment.getText().toString().trim()).toInstant().toEpochMilli();
      if(!NativeTerrain.validSolarTime(utc)) throw new IllegalArgumentException("Date range");
      return utc;
    }
    catch(RuntimeException failure)
    {
      moment.setError(getResources().getString(R.string.es_raster_light_bad_time));
      throw new IllegalArgumentException("Invalid solar instant");
    }
  }
}
