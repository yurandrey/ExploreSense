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
    return mRoot;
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
    };
  }

  private void updateTerrainButton(MaterialButton button)
  {
    var layer=TerrainRasterController.layer(requireContext());
    button.setText(getString(R.string.es_raster_layer_current,getString(terrainTitle(layer))));
    button.setSelected(layer!=null);
  }

  private void chooseTerrainLayer(MaterialButton button)
  {
    Context context=requireContext();
    NativeTerrain.RasterLayer[] options={null,NativeTerrain.RasterLayer.HILLSHADE,
        NativeTerrain.RasterLayer.SLOPE,NativeTerrain.RasterLayer.ASPECT};
    String[] labels=new String[options.length];
    int checked=0;
    var current=TerrainRasterController.layer(context);
    for(int i=0;i<options.length;i++)
    {
      labels[i]=getString(terrainTitle(options[i]));
      if(options[i]==current) checked=i;
    }
    new MaterialAlertDialogBuilder(context)
        .setTitle(R.string.es_raster_layer_title)
        .setSingleChoiceItems(labels,checked,(dialog,which)->{
          if(options[which]!=null && TerrainData.selectedId(context)==null)
          {
            android.widget.Toast.makeText(context,R.string.es_raster_layer_select_dem,
                android.widget.Toast.LENGTH_LONG).show();
            dialog.dismiss();
            return;
          }
          TerrainRasterController.setLayer(context,options[which]);
          updateTerrainButton(button);
          if(mMapButtonsController!=null) mMapButtonsController.updateLayerButton();
          dialog.dismiss();
        })
        .setNegativeButton(android.R.string.cancel,null)
        .show();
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
