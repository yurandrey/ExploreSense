package app.organicmaps.maplayer;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.maplayer.Mode;
import app.organicmaps.sdk.terrain.NativeTerrain;
import app.organicmaps.terrain.TerrainData;
import app.organicmaps.terrain.TerrainRasterController;
import app.organicmaps.terrain.TerrainContourController;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import app.organicmaps.sdk.util.SharedPropertiesUtils;
import app.organicmaps.util.ThemeSwitcher;
import app.organicmaps.util.bottomsheet.MenuBottomSheetFragment;
import com.google.android.material.button.MaterialButton;
import java.util.ArrayList;
import java.util.List;

public class ToggleMapLayerFragment extends Fragment
{
  private static final String LAYERS_MENU_ID = "LAYERS_MENU_BOTTOM_SHEET";
  @Nullable
  private LayersAdapter mAdapter;
  private MapButtonsController mMapButtonsController;
  private MaterialButton contourButton;

  @Nullable
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState)
  {
    View mRoot = inflater.inflate(R.layout.fragment_toggle_map_layer, container, false);

    mMapButtonsController =
        (MapButtonsController) requireActivity().getSupportFragmentManager().findFragmentById(R.id.map_buttons);
    MaterialButton mCloseButton = mRoot.findViewById(R.id.close_button);
    mCloseButton.setOnClickListener(view -> closeLayerBottomSheet());

    initRecycler(mRoot);
    MaterialButton terrain=mRoot.findViewById(R.id.terrain_raster_layer);
    updateTerrainButton(terrain);
    terrain.setOnClickListener(v->chooseTerrainLayer(terrain));
    contourButton=mRoot.findViewById(R.id.terrain_contour_layer);
    updateContourButton();
    contourButton.setOnClickListener(v->chooseContours());
    MaterialButton viewshed=mRoot.findViewById(R.id.terrain_viewshed_layer);
    viewshed.setSelected(app.organicmaps.terrain.TerrainViewshedController.hasOverlay(requireActivity()));
    viewshed.setOnClickListener(v->chooseViewshed(viewshed));
    return mRoot;
  }

  private void chooseViewshed(MaterialButton button)
  {
    var activity=requireActivity();
    var description=app.organicmaps.terrain.TerrainViewshedController.summary(activity);
    if(description==null)
    {
      new MaterialAlertDialogBuilder(activity).setTitle(R.string.es_viewshed_title)
          .setMessage(R.string.es_viewshed_start_hint).setPositiveButton(android.R.string.ok,null).show();
      button.setSelected(false);
      return;
    }
    var content=new android.widget.LinearLayout(activity);
    content.setOrientation(android.widget.LinearLayout.VERTICAL);
    int pad=Math.round(24*getResources().getDisplayMetrics().density);
    content.setPadding(pad,pad/2,pad,pad/2);
    var info=new android.widget.TextView(activity);
    info.setText(description);content.addView(info);
    var label=new android.widget.TextView(activity);
    var opacity=new android.widget.SeekBar(activity);
    opacity.setMax(90);
    opacity.setProgress(app.organicmaps.terrain.TerrainViewshedController.opacityPercent(activity)-10);
    label.setText(getString(R.string.es_raster_opacity,opacity.getProgress()+10));
    opacity.setContentDescription(label.getText());
    content.addView(label);content.addView(opacity);
    opacity.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener()
    {
      @Override public void onProgressChanged(android.widget.SeekBar bar,int progress,boolean fromUser)
      {
        label.setText(getString(R.string.es_raster_opacity,progress+10));
        bar.setContentDescription(label.getText());
        if(fromUser) app.organicmaps.terrain.TerrainViewshedController.setOpacity(activity,progress+10);
      }
      @Override public void onStartTrackingTouch(android.widget.SeekBar bar) {}
      @Override public void onStopTrackingTouch(android.widget.SeekBar bar) {}
    });
    var scroll=new android.widget.ScrollView(activity);scroll.addView(content);
    new MaterialAlertDialogBuilder(activity).setTitle(R.string.es_viewshed_title).setView(scroll)
        .setPositiveButton(android.R.string.ok,null)
        .setNeutralButton(R.string.es_viewshed_clear,(dialog,which)->{
          app.organicmaps.terrain.TerrainViewshedController.dismiss(activity);
          button.setSelected(false);
        }).show();
  }

  private void updateContourButton()
  {
    if(contourButton==null) return;
    var context=requireContext();
    boolean enabled=TerrainContourController.enabled(context);
    int interval=TerrainContourController.interval(context);
    String value=!enabled?getString(R.string.es_raster_layer_off):interval==0?
        getString(R.string.es_contour_auto):getString(R.string.es_contour_meters,interval);
    contourButton.setText(getString(R.string.es_contour_current,value));
    contourButton.setSelected(enabled);
  }
  private void chooseContours()
  {
    var context=requireContext();
    int[] intervals={-1,0,5,10,20,25,50,100,200};
    String[] labels=new String[intervals.length];
    int checked=0;
    for(int i=0;i<intervals.length;i++)
    {
      labels[i]=intervals[i]<0?getString(R.string.es_raster_layer_off):intervals[i]==0?
          getString(R.string.es_contour_auto):getString(R.string.es_contour_meters,intervals[i]);
      if(TerrainContourController.enabled(context) && intervals[i]==TerrainContourController.interval(context))
        checked=i;
    }
    var marks=new android.widget.CheckBox(context);
    marks.setText(R.string.es_contour_hachures);
    marks.setChecked(TerrainContourController.hachures(context));
    var chosen=new int[]{checked};
    new MaterialAlertDialogBuilder(context).setTitle(R.string.es_contour_title)
        .setSingleChoiceItems(labels,checked,(dialog,which)->chosen[0]=which)
        .setView(marks)
        .setPositiveButton(android.R.string.ok,(dialog,which)->{
          int value=intervals[chosen[0]];
          if(value>=0 && TerrainData.selectedId(context)==null)
          {
            android.widget.Toast.makeText(context,R.string.es_raster_layer_select_dem,
                android.widget.Toast.LENGTH_LONG).show();
            return;
          }
          TerrainContourController.configure(context,value>=0,
              value<0?TerrainContourController.interval(context):value,marks.isChecked());
          updateContourButton();
          if(mAdapter!=null) mAdapter.notifyDataSetChanged();
          if(mMapButtonsController!=null) mMapButtonsController.updateLayerButton();
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private static int terrainTitle(NativeTerrain.RasterLayer layer)
  {
    if(layer==null) return R.string.es_raster_layer_off;
    return switch(layer)
    {
      case HILLSHADE -> R.string.es_raster_layer_hillshade;
      case SLOPE -> R.string.es_raster_layer_slope;
      case ASPECT -> R.string.es_raster_layer_aspect;
      case SHADED_SLOPE -> R.string.es_raster_layer_shaded_slope;
      case SHADED_ASPECT -> R.string.es_raster_layer_shaded_aspect;
    };
  }

  private void updateTerrainButton(MaterialButton button)
  {
    var layer=TerrainRasterController.layer(requireContext());
    button.setText(layer==null?getString(R.string.es_raster_layer_current,getString(terrainTitle(null))):
        getString(R.string.es_raster_layer_current_opacity,getString(terrainTitle(layer)),
            TerrainRasterController.opacityPercent(requireContext())));
    button.setSelected(layer!=null);
  }

  private void chooseTerrainLayer(MaterialButton button)
  {
    Context context=requireContext();
    NativeTerrain.RasterLayer[] options={null,NativeTerrain.RasterLayer.HILLSHADE,
        NativeTerrain.RasterLayer.SLOPE,NativeTerrain.RasterLayer.ASPECT,
        NativeTerrain.RasterLayer.SHADED_SLOPE,NativeTerrain.RasterLayer.SHADED_ASPECT};
    String[] labels=new String[options.length];
    int checked=0;
    var current=TerrainRasterController.layer(context);
    for(int i=0;i<options.length;i++)
    {
      labels[i]=getString(terrainTitle(options[i]));
      if(options[i]==current) checked=i;
    }
    // A scrollable single custom view: avoid ambiguous AlertDialog list
    // plus custom panel sizing on compact phones.
    var content=new android.widget.LinearLayout(context);
    content.setOrientation(android.widget.LinearLayout.VERTICAL);
    int pad=(int)(16*context.getResources().getDisplayMetrics().density+0.5f);
    content.setPadding(pad,pad,pad,pad);
    var choices=new android.widget.RadioGroup(context);
    choices.setOrientation(android.widget.RadioGroup.VERTICAL);
    for(int i=0;i<labels.length;i++)
    {
      var radio=new android.widget.RadioButton(context);
      radio.setId(i+1);
      radio.setText(labels[i]);
      choices.addView(radio);
    }
    choices.check(checked+1);
    content.addView(choices);
    var legend=new TerrainLegendView(context);
    legend.showLayer(current);
    content.addView(legend,new android.widget.LinearLayout.LayoutParams(-1,-2));
    var lighting=new TerrainLightingControls(context);
    lighting.setVisibility(TerrainRasterController.usesLighting(current)?View.VISIBLE:View.GONE);
    content.addView(lighting,new android.widget.LinearLayout.LayoutParams(-1,-2));
    choices.setOnCheckedChangeListener((group,id)->{
      if(id>=1 && id<=options.length)
      {
        legend.showLayer(options[id-1]);
        lighting.setVisibility(TerrainRasterController.usesLighting(options[id-1])?View.VISIBLE:View.GONE);
      }
    });
    var opacityLabel=new android.widget.TextView(context);
    var opacity=new android.widget.SeekBar(context);
    opacity.setMax(90);
    opacity.setProgress(TerrainRasterController.opacityPercent(context)-10);
    opacityLabel.setText(getString(R.string.es_raster_opacity,opacity.getProgress()+10));
    opacity.setContentDescription(getString(R.string.es_raster_opacity,opacity.getProgress()+10));
    content.addView(opacityLabel);
    content.addView(opacity,new android.widget.LinearLayout.LayoutParams(-1,-2));
    opacity.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener()
    {
      @Override public void onProgressChanged(android.widget.SeekBar bar,int progress,boolean fromUser)
      {
        String text=getString(R.string.es_raster_opacity,progress+10);
        opacityLabel.setText(text);bar.setContentDescription(text);
      }
      @Override public void onStartTrackingTouch(android.widget.SeekBar bar) {}
      @Override public void onStopTrackingTouch(android.widget.SeekBar bar) {}
    });
    var scroll=new android.widget.ScrollView(context);
    scroll.addView(content);
    var dialog=new MaterialAlertDialogBuilder(context)
        .setTitle(R.string.es_raster_layer_title)
        .setView(scroll)
        .setPositiveButton(android.R.string.ok,null)
        .setNegativeButton(android.R.string.cancel,null)
        .create();
    dialog.show();
    dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
          var selected=options[choices.getCheckedRadioButtonId()-1];
          if(selected!=null && TerrainData.selectedId(context)==null)
          {
            android.widget.Toast.makeText(context,R.string.es_raster_layer_select_dem,
                android.widget.Toast.LENGTH_LONG).show();
            return;
          }
          try
          {
            if(TerrainRasterController.usesLighting(selected))
              TerrainRasterController.configure(context,selected,opacity.getProgress()+10,
                  lighting.mode(),lighting.selectedUtcMs());
            else
              TerrainRasterController.configure(context,selected,opacity.getProgress()+10);
          }
          catch(IllegalArgumentException failure) { return; }
          updateTerrainButton(button);
          if(mMapButtonsController!=null) mMapButtonsController.updateLayerButton();
          dialog.dismiss();
        });
  }

  private void initRecycler(@NonNull View root)
  {
    RecyclerView recycler = root.findViewById(R.id.recycler);
    RecyclerView.LayoutManager layoutManager =
        new LinearLayoutManager(requireContext(), LinearLayoutManager.VERTICAL, false);
    recycler.setLayoutManager(layoutManager);
    mAdapter = new LayersAdapter(getLayersItems());
    recycler.setAdapter(mAdapter);
    recycler.setNestedScrollingEnabled(true);
  }

  private List<LayerBottomSheetItem> getLayersItems()
  {
    List<Mode> availableLayers = LayersUtils.getAvailableLayers();
    List<LayerBottomSheetItem> items = new ArrayList<>();
    for (Mode layer : availableLayers)
    {
      items.add(LayerBottomSheetItem.create(requireContext(), layer, this::onItemClick));
    }
    return items;
  }

  private void onItemClick(@NonNull View v, @NonNull LayerBottomSheetItem item)
  {
    Mode mode = item.getMode();
    Context context = v.getContext();
    SharedPropertiesUtils.setLayerMarkerShownForLayerMode(mode);
    if(mode==Mode.ISOLINES && !mode.isEnabled(context))
      TerrainContourController.configure(context,false,TerrainContourController.interval(context),
          TerrainContourController.hachures(context));
    mode.setEnabled(context, !mode.isEnabled(context));
    updateContourButton();
    // TODO: dirty hack :(
    if (mode == Mode.OUTDOORS)
      ThemeSwitcher.INSTANCE.restart(true);
    mAdapter.notifyDataSetChanged();
    if (mMapButtonsController != null) mMapButtonsController.updateLayerButton();
    if (mode == Mode.ISOLINES && mode.isEnabled(context))
    {
      int message = MwmApplication.from(context).getIsolinesManager().shouldShowNotification()
          ? R.string.isolines_toast_zooms_1_10 : R.string.es_isolines_source;
      android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show();
    }
  }

  private void closeLayerBottomSheet()
  {
    MenuBottomSheetFragment bottomSheet =
        (MenuBottomSheetFragment) requireActivity().getSupportFragmentManager().findFragmentByTag(LAYERS_MENU_ID);
    if (bottomSheet != null)
      bottomSheet.dismiss();
  }
}
