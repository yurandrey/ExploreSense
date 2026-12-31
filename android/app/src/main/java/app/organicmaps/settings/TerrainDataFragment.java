package app.organicmaps.settings;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import app.organicmaps.R;
import app.organicmaps.terrain.*;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** Local data management only. Long operations are explicitly requested,
 * serialized off the UI thread, and never deliver to a replaced view. */
@Keep
public final class TerrainDataFragment extends Fragment
{
  public static final String EXTRA_REGION="es_dem_map_region";
  public static final String EXTRA_MAP_ROOT="es_dem_map_root",EXTRA_MAP_NAME="es_dem_map_name",
      EXTRA_MAP_BYTES="es_dem_map_bytes",EXTRA_MAP_BOUNDS="es_dem_map_bounds",
      EXTRA_MAP_WORKSPACE="es_dem_map_workspace",
      EXTRA_TERRAIN_ONLY="es_dem_terrain_only",EXTRA_PREFERRED_PROVIDER="es_dem_preferred_provider";
  private String mapRoot,mapName;
  private long mapBytes;
  private boolean mapWorkspace,mapSubmitted,terrainOnly;
  private TerrainDownload.Provider preferredProvider;
  private double[] mapBounds;
  private java.util.List<TerrainRegion> mapRegions=java.util.List.of();
  private long mapApproval;
  private static final long MIB=1024L*1024;
  private TerrainRegion mapRegion;
  private final Handler main=new Handler(Looper.getMainLooper());
  private InstrumentPage page;
  private long generation;
  private boolean busy;
  private java.util.concurrent.atomic.AtomicBoolean downloadStop;
  private AlertDialog dialog;
  private ActivityResultLauncher<String[]> picker;
  private String pendingId,pendingKey;
  private TerrainCatalog.Format pendingFormat;
  private Uri pendingUri;

  @Override public void onCreate(@Nullable Bundle state)
  {
    super.onCreate(state);
    Bundle args=getArguments();
    if(args!=null)
    {
      mapRoot=args.getString(EXTRA_MAP_ROOT);
      mapName=args.getString(EXTRA_MAP_NAME);
      mapBytes=Math.max(0,args.getLong(EXTRA_MAP_BYTES));
      mapWorkspace=args.getBoolean(EXTRA_MAP_WORKSPACE);
      terrainOnly=args.getBoolean(EXTRA_TERRAIN_ONLY);
      String preferred=args.getString(EXTRA_PREFERRED_PROVIDER);
      if(preferred!=null && !terrainOnly)
        try { preferredProvider=TerrainDownload.Provider.valueOf(preferred); }
        catch(IllegalArgumentException ignored) { preferredProvider=null; }
      mapBounds=args.getDoubleArray(EXTRA_MAP_BOUNDS);
      if(mapRoot!=null && mapBounds!=null && mapBounds.length>0 &&
          mapBounds.length<=2048 && mapBounds.length%4==0)
      {
        try
        {
          var regions=new java.util.ArrayList<TerrainRegion>();
          for(int i=0;i<mapBounds.length;i+=4)
            regions.add(new TerrainRegion(mapBounds[i],mapBounds[i+1],mapBounds[i+2],mapBounds[i+3]));
          mapRegions=java.util.List.copyOf(regions);
        }
        catch(IllegalArgumentException e) { mapRegions=java.util.List.of(); }
      }
      double[] bounds=args.getDoubleArray(EXTRA_REGION);
      if(bounds!=null && bounds.length==4)
        try { mapRegion=new TerrainRegion(bounds[0],bounds[1],bounds[2],bounds[3]); }
        catch(IllegalArgumentException e) { mapRegion=null; }
    }
    if(state!=null)
    {
      mapSubmitted=state.getBoolean("dem_maps_submitted");
      pendingId=state.getString("dem_id");
      pendingKey=state.getString("dem_key");
      String format=state.getString("dem_format");
      if(format!=null)
        try
        {
          pendingFormat=TerrainCatalog.Format.valueOf(format);
          if(pendingFormat==TerrainCatalog.Format.HGT) clearPending();
        }
        catch(IllegalArgumentException e) { clearPending(); }
    }
    picker=registerForActivityResult(new ActivityResultContracts.OpenDocument(),uri->{
      if(uri==null) { clearPending();return; }
      if(pendingId==null || pendingKey==null || pendingFormat==null) return;
      pendingUri=uri;
      deliverImport();
    });
  }

  @Override public void onSaveInstanceState(@NonNull Bundle out)
  {
    super.onSaveInstanceState(out);
    out.putBoolean("dem_maps_submitted",mapSubmitted);
    out.putString("dem_id",pendingId);out.putString("dem_key",pendingKey);
    if(pendingFormat!=null) out.putString("dem_format",pendingFormat.name());
  }

  @Override public View onCreateView(@NonNull LayoutInflater inflater,
      @Nullable ViewGroup parent,@Nullable Bundle state)
  {
    generation++;busy=false;
    page=new InstrumentPage(requireContext());
    return page.root;
  }

  @Override public void onViewCreated(@NonNull View view,@Nullable Bundle state)
  {
    super.onViewCreated(view,state);
    if(mapRoot!=null && !terrainOnly && !mapSubmitted && preferredProvider!=null &&
        !mapRegions.isEmpty() && state==null)
      prepareMapReview(preferredProvider);
    else refresh();
  }

  @Override public void onResume()
  {
    super.onResume();
    deliverImport();
  }

  @Override public void onPause()
  {
    mapApproval++;
    dismissDialog();
    super.onPause();
  }

  @Override public void onDestroyView()
  {
    if(downloadStop!=null) downloadStop.set(true);
    downloadStop=null;
    generation++;mapApproval++;dismissDialog();page=null;busy=false;
    super.onDestroyView();
  }

  private void dismissDialog()
  {
    if(dialog!=null) { dialog.dismiss();dialog=null; }
  }

  private void clearPending()
  { pendingId=null;pendingKey=null;pendingFormat=null;pendingUri=null; }

  private Context app() { return requireContext().getApplicationContext(); }

  private <T> void run(Callable<T> work,Consumer<T> success)
  {
    if(page==null || busy) return;
    busy=true;
    long token=++generation;
    page.body.removeAllViews();
    page.description(page.body,R.string.es_ui_dem_working);
    TerrainData.execute(()->{
      try
      {
        T result=work.call();
        main.post(()->{
          if(page==null || token!=generation) return;
          busy=false;success.accept(result);deliverImport();
        });
      }
      catch(Exception e)
      {
        android.util.Log.w("TerrainData","DEM operation failed",e);
        main.post(()->{
          if(page==null || token!=generation) return;
          busy=false;downloadStop=null;
          page.body.removeAllViews();
          page.heading(page.body,R.string.es_ui_dem_error);
          page.text(page.body,14,false).setText(e.getMessage());
          if(mapRoot!=null && !terrainOnly && !mapSubmitted)
            page.button(page.body,R.string.es_ui_dem_bundle_map_only).setOnClickListener(v->submitMaps(null));
          page.button(page.body,R.string.es_ui_dem_refresh).setOnClickListener(v->refresh());
          deliverImport();
        });
      }
    });
  }

  private void refresh()
  {
    if(mapRoot!=null) { renderMapOptions();return; }
    Context context=app();
    run(()->TerrainData.inventory(context),this::render);
  }

  /** The normal map-only path stays available even if DEM is unavailable.
   * No DEM job is submitted until the existing map download consent and
   * optional workspace scope have been accepted. */
  private void renderMapOptions()
  {
    if(page==null) return;
    page.body.removeAllViews();
    var card=page.card(page.body);
    page.heading(card,terrainOnly?R.string.es_ui_dem_region_only:R.string.es_ui_dem_bundle_title);
    page.text(card,18,false).setText(mapName==null?mapRoot:mapName);
    if(!terrainOnly)
    {
      page.text(card,14,false).setText(getString(R.string.es_ui_dem_bundle_map_size,(mapBytes+MIB-1)/MIB));
      page.description(card,R.string.es_ui_dem_bundle_intro);
      if(mapSubmitted) page.description(card,R.string.es_ui_dem_bundle_map_queued);
      else page.button(card,R.string.es_ui_dem_bundle_map_only).setOnClickListener(v->submitMaps(null));
    }
    else page.description(card,R.string.es_ui_dem_region_only_help);
    if(mapRegions.isEmpty())
    {
      page.description(card,R.string.es_ui_dem_region_unavailable);
      return;
    }
    for(var provider:TerrainDownload.Provider.values())
    {
      int label=terrainOnly || mapSubmitted?
          (provider==TerrainDownload.Provider.GLO30?R.string.es_ui_dem_resolution_30:R.string.es_ui_dem_resolution_90):
          (provider==TerrainDownload.Provider.GLO30?R.string.es_ui_dem_bundle_30:R.string.es_ui_dem_bundle_90);
      page.primaryButton(card,label).setOnClickListener(v->{
        if(!isResumed() || busy) return;
        prepareMapReview(provider);
      });
    }
  }

  private void prepareMapReview(TerrainDownload.Provider provider)
  {
    Context context=app();
    run(()->TerrainData.prepareDownload(context,provider,mapRegions,TerrainDownload.DEFAULT_BUDGET),
        this::reviewDownload);
  }

  private void submitMaps(@Nullable TerrainDownload.Review review)
  {
    if(page==null || busy || !isResumed() || mapRoot==null) return;
    if(review!=null && !review.allowed()) return;
    if(review!=null && (!review.regions().equals(mapRegions) || !sameMapSelection()))
    {
      android.widget.Toast.makeText(requireContext(),R.string.es_ui_dem_bundle_changed,
          android.widget.Toast.LENGTH_LONG).show();
      return;
    }
    if(terrainOnly || mapSubmitted)
    {
      if(review!=null && review.missingCount()>0) startDownload(review);
      return;
    }
    long token=generation,approval=++mapApproval;
    app.organicmaps.downloader.MapTerrainDownloads.enqueueMaps(requireActivity(),mapRoot,mapWorkspace,()->
        main.post(()->{
          if(page==null || token!=generation || approval!=mapApproval || !isResumed() || busy) return;
          mapApproval++;
          mapSubmitted=true;
          if(review!=null && !sameMapSelection())
          {
            renderMapOptions();
            android.widget.Toast.makeText(requireContext(),R.string.es_ui_dem_bundle_changed,
                android.widget.Toast.LENGTH_LONG).show();
            return;
          }
          if(review!=null && review.missingCount()>0) startDownload(review);
          else renderMapOptions();
        }));
  }

  private boolean sameMapSelection()
  {
    return mapRoot!=null && java.util.Arrays.equals(mapBounds,
        app.organicmaps.sdk.downloader.MapManager.nativeGetTerrainLeafBounds(mapRoot));
  }

  private void mutate(Callable<?> work)
  {
    run(work,ignored->refresh());
  }

  private void render(TerrainData.Inventory inventory)
  {
    if(page==null) return;
    page.body.removeAllViews();
    var overview=page.card(page.body);
    page.heading(overview,R.string.es_ui_dem_title);
    page.description(overview,R.string.es_ui_dem_intro);
    page.heading(overview,R.string.es_ui_dem_map_policy);
    var mode=TerrainData.mapDownloadMode(requireContext());
    page.text(overview,14,false).setText(getString(R.string.es_ui_dem_map_policy_current,policyLabel(mode)));
    page.button(overview,R.string.es_ui_dem_map_policy).setOnClickListener(v->chooseMapPolicy());
    page.text(overview,14,false).setText(getString(R.string.es_ui_dem_free,
        inventory.usableBytes()/MIB));
    String selected=inventory.selected();
    boolean valid=false;
    for(var entry:inventory.entries())
      if(entry.available() && entry.dataset().usableForTerrain() && entry.id().equals(selected)) valid=true;
    page.text(overview,16,false).setText(selected==null?getString(R.string.es_ui_dem_none):
        getString(valid?R.string.es_ui_dem_active:R.string.es_ui_dem_unavailable,selected));
    if(selected!=null)
      page.button(overview,R.string.es_ui_dem_disable).setOnClickListener(v->{
        Context context=app();
        mutate(()->{ TerrainData.select(context,null);return null; });
      });
    if(mapRegion!=null)
    {
      page.description(overview,R.string.es_ui_dem_map_region_help);
      page.text(overview,14,false).setText(getString(R.string.es_ui_dem_map_bounds,
          coordinate(mapRegion.south()),coordinate(mapRegion.west()),
          coordinate(mapRegion.north()),coordinate(mapRegion.east())));
    }
    page.primaryButton(overview,mapRegion==null?R.string.es_ui_dem_download:R.string.es_ui_dem_map_area)
        .setOnClickListener(v->downloadRegion());
    page.button(overview,R.string.es_ui_dem_create).setOnClickListener(v->create());
    page.button(overview,R.string.es_ui_dem_refresh).setOnClickListener(v->refresh());

    var cache=page.card(page.body);
    page.heading(cache,R.string.es_ui_terrain_cache_title);
    page.description(cache,R.string.es_ui_terrain_cache_info);
    int limit=TerrainData.rasterCacheLimitMiB(requireContext());
    page.text(cache,14,false).setText(limit==0?getString(R.string.es_ui_terrain_cache_disabled):
        getString(R.string.es_ui_terrain_cache_current,limit));
    page.button(cache,R.string.es_ui_terrain_cache_limit).setOnClickListener(v->chooseCacheLimit());
    page.button(cache,R.string.es_ui_terrain_cache_clear).setOnClickListener(v->confirmCacheClear());

    var geoid=page.card(page.body);
    page.heading(geoid,R.string.es_ui_geoid_title);
    page.description(geoid,R.string.es_ui_geoid_info);
    page.description(geoid,switch(inventory.geoid())
    {
      case MISSING -> R.string.es_ui_geoid_missing;
      case READY -> R.string.es_ui_geoid_ready;
      case DAMAGED -> R.string.es_ui_geoid_damaged;
    });
    if(inventory.geoid()==GeoidData.State.MISSING)
      page.primaryButton(geoid,R.string.es_ui_geoid_download).setOnClickListener(v->confirmGeoidDownload());

    for(var entry:inventory.entries())
    {
      var card=page.card(page.body);
      var title=page.text(card,18,false);
      title.setTypeface(title.getTypeface(),android.graphics.Typeface.BOLD);
      title.setText(entry.id());
      if(!entry.available())
      {
        page.description(card,R.string.es_ui_dem_error);
        page.text(card,14,false).setText(entry.error());
        continue;
      }
      var d=entry.dataset();
      page.text(card,15,false).setText(d.info().dataset()+" · "+d.info().release()+
          "\n"+d.info().datum().name());
      page.text(card,14,false).setText(getString(R.string.es_ui_dem_usage,d.tiles(),
          d.recordBytes()/MIB,d.budget()/MIB));
      page.text(card,14,false).setText(d.info().attribution());
      if(!d.usableForTerrain()) page.description(card,R.string.es_ui_dem_legacy_inactive);
      if(d.usableForTerrain() && !d.id().equals(selected))
        page.primaryButton(card,R.string.es_ui_dem_select).setOnClickListener(v->{
          Context context=app();
          mutate(()->{ TerrainData.select(context,d.id());return null; });
        });
      if(d.usableForTerrain() && !TerrainDownload.reservedId(d.id()))
        page.button(card,R.string.es_ui_dem_import).setOnClickListener(v->importDialog(d));
      page.button(card,R.string.es_ui_dem_verify).setOnClickListener(v->{
        Context context=app();
        mutate(()->{ TerrainData.verify(context,d.id());return null; });
      });
      if(d.interruptedImports()>0)
      {
        page.text(card,14,false).setText(getString(R.string.es_ui_dem_interrupted,d.interruptedImports()));
        page.button(card,R.string.es_ui_dem_cleanup).setOnClickListener(v->confirmCleanup(d));
      }
    }
  }

  private void confirmGeoidDownload()
  {
    if(page==null || busy || !isResumed()) return;
    dismissDialog();
    dialog=new MaterialAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_ui_geoid_download)
        .setMessage(R.string.es_ui_geoid_consent)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(android.R.string.ok,(d,w)->{
          if(dialog==d && isResumed() && !busy) startGeoidDownload();
        }).create();
    var reviewed=dialog;
    reviewed.setOnDismissListener(d->{ if(dialog==reviewed) dialog=null; });
    reviewed.show();
  }

  private void startGeoidDownload()
  {
    if(page==null || busy || !isResumed()) return;
    var stop=new java.util.concurrent.atomic.AtomicBoolean();
    downloadStop=stop;
    Context context=app();
    run(()->GeoidData.install(context,stop::get),result->{
      downloadStop=null;refresh();
    });
    page.description(page.body,R.string.es_ui_geoid_working);
    page.button(page.body,android.R.string.cancel).setOnClickListener(v->stop.set(true));
  }

  private String policyLabel(TerrainData.MapDownloadMode mode)
  {
    return getString(switch(mode)
    {
      case OFF -> R.string.es_ui_dem_bundle_map_only;
      case GLO30 -> R.string.es_ui_dem_bundle_30;
      case GLO90 -> R.string.es_ui_dem_bundle_90;
    });
  }

  private void chooseCacheLimit()
  {
    if(page==null || busy || !isResumed()) return;
    dismissDialog();
    var box=form();
    var value=field(box,R.string.es_ui_terrain_cache_limit,
        Integer.toString(TerrainData.rasterCacheLimitMiB(requireContext())),InputType.TYPE_CLASS_NUMBER);
    dialog=new MaterialAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_ui_terrain_cache_title).setView(box)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(android.R.string.ok,null).create();
    var reviewed=dialog;
    reviewed.setOnDismissListener(d->{ if(dialog==reviewed) dialog=null; });
    reviewed.show();
    reviewed.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
      if(dialog!=reviewed || !isResumed() || busy) return;
      int mib;
      try
      {
        mib=Integer.parseInt(value.getText().toString().trim());
        if(mib<0 || mib>TerrainData.MAX_CACHE_MIB) throw new IllegalArgumentException();
      }
      catch(IllegalArgumentException failure)
      { value.setError(getString(R.string.es_ui_terrain_cache_limit_error));return; }
      Context context=app();
      reviewed.dismiss();
      mutate(()->{ TerrainData.setRasterCacheLimitMiB(context,mib);return null; });
    });
  }

  private void confirmCacheClear()
  {
    if(page==null || busy || !isResumed()) return;
    dismissDialog();
    dialog=new MaterialAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_ui_terrain_cache_clear)
        .setMessage(R.string.es_ui_terrain_cache_clear_confirm)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(android.R.string.ok,(d,w)->{
          if(dialog!=d || !isResumed() || busy) return;
          Context context=app();
          mutate(()->{ TerrainData.clearRasterCache(context);return null; });
        }).create();
    var reviewed=dialog;
    reviewed.setOnDismissListener(d->{ if(dialog==reviewed) dialog=null; });
    reviewed.show();
  }

  private void chooseMapPolicy()
  {
    if(page==null || busy || !isResumed()) return;
    dismissDialog();
    var modes=TerrainData.MapDownloadMode.values();
    var labels=new String[modes.length];
    for(int i=0;i<modes.length;i++) labels[i]=policyLabel(modes[i]);
    var selected=new int[]{TerrainData.mapDownloadMode(requireContext()).ordinal()};
    dialog=new MaterialAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_ui_dem_map_policy)
        .setSingleChoiceItems(labels,selected[0],(d,i)->selected[0]=i)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(android.R.string.ok,(d,w)->{
          if(dialog!=d || !isResumed() || busy) return;
          Context context=app();
          var mode=modes[selected[0]];
          mutate(()->{ TerrainData.setMapDownloadMode(context,mode);return null; });
        }).create();
    var reviewed=dialog;
    reviewed.setOnDismissListener(d->{ if(dialog==reviewed) dialog=null; });
    reviewed.show();
  }

  private LinearLayout form()
  {
    var box=new LinearLayout(requireContext());
    box.setOrientation(LinearLayout.VERTICAL);
    int pad=page.dp(20);
    box.setPadding(pad,0,pad,0);
    return box;
  }

  private EditText field(LinearLayout form,int label,String initial,int input)
  {
    var caption=new android.widget.TextView(requireContext());
    caption.setText(label);form.addView(caption);
    var field=new EditText(requireContext());
    field.setSingleLine(true);field.setInputType(input);field.setText(initial);
    field.setContentDescription(getString(label));form.addView(field);
    return field;
  }

  private static String coordinate(double value)
  { return java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString(); }

  private static double parseCoordinate(EditText value)
  { return Double.parseDouble(value.getText().toString().trim().replace(',','.')); }

  private void downloadRegion()
  {
    if(page==null || busy || !isResumed()) return;
    dismissDialog();
    var box=form();
    var provider=new Spinner(requireContext());
    var adapter=new ArrayAdapter<>(requireContext(),android.R.layout.simple_spinner_item,
        new String[]{"Copernicus GLO-30 (30 m)","Copernicus GLO-90 (90 m)"});
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    provider.setAdapter(adapter);
    provider.setContentDescription(getString(R.string.es_ui_dem_format));box.addView(provider);
    int decimal=InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL|InputType.TYPE_NUMBER_FLAG_SIGNED;
    var south=field(box,R.string.es_ui_dem_south,mapRegion==null?"":coordinate(mapRegion.south()),decimal);
    var west=field(box,R.string.es_ui_dem_west,mapRegion==null?"":coordinate(mapRegion.west()),decimal);
    var north=field(box,R.string.es_ui_dem_north,mapRegion==null?"":coordinate(mapRegion.north()),decimal);
    var east=field(box,R.string.es_ui_dem_east,mapRegion==null?"":coordinate(mapRegion.east()),decimal);
    var budget=field(box,R.string.es_ui_dem_budget,"4096",InputType.TYPE_CLASS_NUMBER);
    var scroll=new android.widget.ScrollView(requireContext());scroll.addView(box);
    dialog=new MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.es_ui_dem_download)
        .setMessage(R.string.es_ui_dem_region_help).setView(scroll)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(R.string.es_ui_dem_plan,null).create();
    var reviewed=dialog;
    reviewed.setOnDismissListener(d->{ if(dialog==reviewed) dialog=null; });
    reviewed.show();
    reviewed.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
      if(dialog!=reviewed || !isResumed() || busy) return;
      TerrainRegion region;
      long bytes;
      try
      {
        region=new TerrainRegion(parseCoordinate(south),parseCoordinate(west),
            parseCoordinate(north),parseCoordinate(east));
      }
      catch(IllegalArgumentException e)
      { south.setError(getString(R.string.es_ui_dem_region_error));return; }
      try
      {
        long mib=Long.parseLong(budget.getText().toString());
        if(mib<64 || mib>2097152) throw new IllegalArgumentException();
        bytes=mib*MIB;
      }
      catch(IllegalArgumentException e) { budget.setError(getString(R.string.es_ui_dem_budget_error));return; }
      var source=TerrainDownload.Provider.values()[provider.getSelectedItemPosition()];
      Context context=app();
      reviewed.dismiss();
      run(()->TerrainData.prepareDownload(context,source,region,bytes),this::reviewDownload);
    });
  }

  private void reviewDownload(TerrainDownload.Review review)
  {
    if(page==null) return;
    page.body.removeAllViews();
    var card=page.card(page.body);
    page.heading(card,R.string.es_ui_dem_plan);
    page.text(card,16,false).setText("Copernicus "+review.provider().name());
    if(review.regions().size()==1)
    {
      var bounds=review.regions().get(0);
      page.text(card,14,false).setText(getString(R.string.es_ui_dem_map_bounds,
          coordinate(bounds.south()),coordinate(bounds.west()),coordinate(bounds.north()),coordinate(bounds.east())));
    }
    else page.text(card,14,false).setText(getString(R.string.es_ui_dem_bundle_regions,review.regions().size()));
    var plan=review.coverage();
    page.text(card,15,false).setText(getString(R.string.es_ui_dem_plan_counts,
        plan.missingPrimary().size(),plan.missingHalo().size(),
        (plan.missingRecordBytes()+MIB-1)/MIB,plan.remainingBudget()/MIB));
    if(mapRoot!=null && !terrainOnly)
    {
      page.text(card,16,false).setText(getString(R.string.es_ui_dem_bundle_total,
          (mapBytes+MIB-1)/MIB,(plan.missingRecordBytes()+MIB-1)/MIB,
          (mapBytes+plan.missingRecordBytes()+MIB-1)/MIB));
      page.description(card,R.string.es_ui_dem_bundle_estimate);
      if(!mapSubmitted) page.button(card,R.string.es_ui_dem_bundle_map_only)
          .setOnClickListener(v->submitMaps(null));
    }
    page.description(card,R.string.es_ui_dem_download_notice);
    page.text(card,14,false).setText(review.provider().attribution());
    if(review.missingCount()==0)
    {
      page.description(card,R.string.es_ui_dem_already);
      if(mapRoot!=null && !terrainOnly && !mapSubmitted)
        page.primaryButton(card,R.string.es_ui_dem_bundle_start).setOnClickListener(v->submitMaps(review));
      if(review.existing()) page.primaryButton(card,R.string.es_ui_dem_select).setOnClickListener(v->{
        Context context=app();
        mutate(()->{ TerrainData.select(context,review.provider().id());return null; });
      });
    }
    else if(!review.allowed()) page.description(card,R.string.es_ui_dem_plan_blocked);
    else page.primaryButton(card,mapRoot!=null && !terrainOnly && !mapSubmitted?
        R.string.es_ui_dem_bundle_start:R.string.es_ui_dem_download).setOnClickListener(v->{
      if(isResumed() && !busy)
      {
        if(mapRoot!=null) submitMaps(review);
        else startDownload(review);
      }
    });
    page.button(card,mapRoot!=null?R.string.es_ui_dem_change_resolution:R.string.es_ui_dem_refresh)
        .setOnClickListener(v->refresh());
  }

  private void startDownload(TerrainDownload.Review review)
  {
    if(page==null || busy || !isResumed()) return;
    var stop=new java.util.concurrent.atomic.AtomicBoolean();
    downloadStop=stop;
    Context context=app();
    long token=generation+1;
    // The progress view belongs to the reviewed generation only.
    var status=new android.widget.TextView(requireContext());
    run(()->TerrainData.download(context,review,(done,total,key)->main.post(()->{
      if(page!=null && generation==token && downloadStop==stop)
        status.setText(getString(R.string.es_ui_dem_progress,done,total,key.fileName()));
    }),stop::get),result->{
      downloadStop=null;
      showDownloadResult(review,result);
    });
    page.body.addView(status);
    status.setText(getString(R.string.es_ui_dem_progress,0,review.missingCount(),""));
    page.button(page.body,android.R.string.cancel).setOnClickListener(v->stop.set(true));
  }

  private void showDownloadResult(TerrainDownload.Review review,TerrainDownload.Result result)
  {
    if(page==null) return;
    page.body.removeAllViews();
    var card=page.card(page.body);
    page.heading(card,R.string.es_ui_dem_download);
    page.text(card,16,false).setText(getString(R.string.es_ui_dem_download_result,
        result.imported(),result.alreadyPresent(),result.unavailable().size()));
    if(!result.unavailable().isEmpty())
    {
      page.description(card,R.string.es_ui_dem_unavailable_help);
      StringBuilder names=new StringBuilder();
      for(var key:result.unavailable()) names.append(key.fileName()).append(' ');
      page.text(card,14,false).setText(names);
    }
    if(review.existing() || result.imported()>0 || result.alreadyPresent()>0)
      page.primaryButton(card,R.string.es_ui_dem_select).setOnClickListener(v->{
        Context context=app();
        mutate(()->{ TerrainData.select(context,review.provider().id());return null; });
      });
    page.button(card,R.string.es_ui_dem_refresh).setOnClickListener(v->refresh());
  }

  private void create()
  {
    if(page==null || busy || !isResumed()) return;
    dismissDialog();
    var box=form();
    String[] formats={"Copernicus GLO-30 DGED","Copernicus GLO-90 DGED",
        "Copernicus GLO-30 COG","Copernicus GLO-90 COG"};
    var format=new Spinner(requireContext());
    var adapter=new ArrayAdapter<>(requireContext(),android.R.layout.simple_spinner_item,formats);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    format.setAdapter(adapter);format.setContentDescription(getString(R.string.es_ui_dem_format));
    box.addView(format);
    var id=field(box,R.string.es_ui_dem_id,"",InputType.TYPE_CLASS_TEXT);
    var release=field(box,R.string.es_ui_dem_release,"",InputType.TYPE_CLASS_TEXT);
    var attribution=field(box,R.string.es_ui_dem_attribution,"",InputType.TYPE_CLASS_TEXT);
    var budget=field(box,R.string.es_ui_dem_budget,"1024",InputType.TYPE_CLASS_NUMBER);
    var scroll=new android.widget.ScrollView(requireContext());scroll.addView(box);
    dialog=new MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.es_ui_dem_create)
        .setView(scroll).setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(android.R.string.ok,null).create();
    var reviewed=dialog;
    reviewed.setOnDismissListener(d->{ if(dialog==reviewed) dialog=null; });
    reviewed.show();
    reviewed.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
      if(dialog!=reviewed || !isResumed() || busy) return;
      String name=id.getText().toString().trim(),version=release.getText().toString().trim(),
          credit=attribution.getText().toString().trim();
      if(TerrainDownload.reservedId(name) || !name.matches("[a-z0-9][a-z0-9_-]{0,63}"))
      { id.setError(getString(R.string.es_ui_dem_id_error));return; }
      long bytes;
      try
      {
        long mib=Long.parseLong(budget.getText().toString().trim());
        if(mib<64 || mib>2097152) throw new IllegalArgumentException();
        bytes=mib*MIB;
      }
      catch(IllegalArgumentException e) { budget.setError(getString(R.string.es_ui_dem_budget_error));return; }
      if(version.isEmpty() || version.length()>128)
      { release.setError(getString(R.string.es_ui_dem_required));return; }
      if(credit.isEmpty() || credit.length()>512)
      { attribution.setError(getString(R.string.es_ui_dem_required));return; }
      int kind=format.getSelectedItemPosition();
      Context context=app();
      reviewed.dismiss();
      var desc=new CopernicusStore.Description(kind%2==0?CopernicusDged.Product.GLO30:
          CopernicusDged.Product.GLO90,version,credit,bytes,kind>=2?
          CopernicusStore.Layout.CROPPED_COG:CopernicusStore.Layout.CLOSED_DGED,
          CopernicusStore.Encoding.UINT16_BLOCKS);
      mutate(()->TerrainData.createCopernicus(context,name,desc));
    });
  }

  private void importDialog(TerrainCatalog.Dataset dataset)
  {
    if(page==null || busy || !isResumed() || pendingId!=null || !dataset.usableForTerrain()) return;
    dismissDialog();
    var box=form();
    var key=field(box,R.string.es_ui_dem_tile,"",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
    dialog=new MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.es_ui_dem_import)
        .setMessage(getString(R.string.es_ui_dem_import_help,dataset.id())).setView(box)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(android.R.string.ok,null).create();
    var reviewed=dialog;
    reviewed.setOnDismissListener(d->{ if(dialog==reviewed) dialog=null; });
    reviewed.show();
    reviewed.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
      if(dialog!=reviewed || !isResumed() || busy) return;
      TerrainTileKey parsed;
      try { parsed=TerrainTileKey.parseCoordinateId(key.getText().toString().trim()); }
      catch(IllegalArgumentException e)
      { key.setError(getString(R.string.es_ui_dem_tile_error));return; }
      pendingId=dataset.id();pendingKey=parsed.fileName();pendingFormat=dataset.format();
      reviewed.dismiss();
      try { picker.launch(new String[]{"*/*"}); }
      catch(RuntimeException e)
      {
        clearPending();
        android.widget.Toast.makeText(requireContext(),R.string.es_ui_dem_error,
            android.widget.Toast.LENGTH_LONG).show();
      }
    });
  }

  private void deliverImport()
  {
    if(page==null || busy || !isResumed() || pendingUri==null) return;
    Context context=app();
    String id=pendingId,key=pendingKey;
    TerrainCatalog.Format format=pendingFormat;
    Uri uri=pendingUri;
    clearPending();
    mutate(()->TerrainData.importTile(context,id,format,TerrainTileKey.parse(key),uri));
  }

  private void confirmCleanup(TerrainCatalog.Dataset dataset)
  {
    if(page==null || busy || !isResumed()) return;
    dismissDialog();
    dialog=new MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.es_ui_dem_cleanup)
        .setMessage(R.string.es_ui_dem_cleanup_help).setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(android.R.string.ok,(d,w)->{
          if(dialog!=d || !isResumed() || busy) return;
          Context context=app();
          mutate(()->TerrainData.discardInterrupted(context,dataset.id()));
        }).create();
    var reviewed=dialog;
    reviewed.setOnDismissListener(d->{ if(dialog==reviewed) dialog=null; });
    reviewed.show();
  }
}
