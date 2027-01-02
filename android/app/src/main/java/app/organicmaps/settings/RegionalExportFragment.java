// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.settings;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import app.organicmaps.R;
import app.organicmaps.backup.SettingsArchive;
import app.organicmaps.sdk.downloader.CountryItem;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.downloader.RegionalMapExports;
import app.organicmaps.terrain.ArchiveRegionSelection;
import app.organicmaps.terrain.ManagedRegionalExport;
import app.organicmaps.terrain.TerrainData;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Temporary Android presentation of the native regional archive API.
 * No owner capability survives view destruction except until an active
 * worker acknowledges cancellation. No destination is opened on review. */
@Keep
public final class RegionalExportFragment extends Fragment
{
  private final Handler main=new Handler(Looper.getMainLooper());
  private final ArchiveRegionSelection selection=new ArchiveRegionSelection();
  private final ArrayDeque<String> parents=new ArrayDeque<>();
  private InstrumentPage page;
  private String root,notice;
  private boolean maps=true,fine,coarse;
  private Operation operation;

  private static final class Operation
  {
    final AtomicBoolean stop=new AtomicBoolean();
    final RegionalMapExports.Session map;
    final ManagedRegionalExport dem;
    boolean worker,picking;
    Operation(RegionalMapExports.Session map,ManagedRegionalExport dem)
    {this.map=map;this.dem=dem;}
    RegionalMapExports.Result write(Context context,Uri uri) throws IOException
    {return dem==null?map.exportDocument(context,uri,stop::get):dem.export(context,uri,stop::get);}
    void close() {if(dem==null) map.close();else dem.close();}
  }

  private final ActivityResultLauncher<Intent> destination=registerForActivityResult(
      new ActivityResultContracts.StartActivityForResult(),result->{
        var op=operation;
        if(op==null || !op.picking)
        {
          if(result.getResultCode()==Activity.RESULT_OK && page!=null)
          {notice=getString(R.string.es_resource_expired);renderSelection();}
          return;
        }
        op.picking=false;
        if(result.getResultCode()!=Activity.RESULT_OK || result.getData()==null)
        {finish(op,R.string.es_resource_cancelled);return;}
        Uri uri=result.getData().getData();
        if(page==null || !SettingsArchive.isLocalDocument(uri))
        {finish(op,R.string.es_backup_local_only);return;}
        write(op,uri);
      });

  @Override public void onAttach(@NonNull Context context)
  {
    super.onAttach(context);
    app.organicmaps.util.Utils.detachFragmentIfCoreNotInitialized(context,this);
  }

  @Override public View onCreateView(@NonNull LayoutInflater inflater,
      @Nullable ViewGroup container,@Nullable Bundle state)
  {
    page=new InstrumentPage(requireContext());
    return page.root;
  }

  @Override public void onViewCreated(@NonNull View view,@Nullable Bundle state)
  {
    super.onViewCreated(view,state);
    if(root==null) root=MapManager.nativeGetRoot();
    if(operation==null) renderSelection();else renderWorking();
  }

  @Override public void onDestroyView()
  {
    page=null;
    var op=operation;
    if(op!=null)
    {
      op.stop.set(true);
      if(!op.worker) finish(op,R.string.es_resource_cancelled);
    }
    super.onDestroyView();
  }

  private CheckBox check(LinearLayout parent,int label,boolean checked)
  {
    var box=new CheckBox(requireContext());
    box.setText(label);box.setChecked(checked);box.setMinHeight(page.dp(48));
    parent.addView(box);
    return box;
  }

  private void renderSelection()
  {
    if(page==null || operation!=null) return;
    page.body.removeAllViews();
    if(notice!=null) page.text(page.body,14,false).setText(notice);
    var kinds=page.card(page.body);
    page.heading(kinds,R.string.es_resource_contents);
    var m=check(kinds,R.string.es_resource_maps,maps);
    var f=check(kinds,R.string.es_resource_fine,fine);
    var c=check(kinds,R.string.es_resource_coarse,coarse);
    var count=page.text(kinds,16,false);
    var inspect=page.button(kinds,R.string.es_resource_show_selection);
    inspect.setOnClickListener(v->showSelection());
    var review=page.primaryButton(kinds,R.string.es_resource_review);
    Runnable update=()->{
      inspect.setEnabled(selection.size()>0);
      count.setText(getString(R.string.es_resource_selected,selection.size()));
      review.setEnabled(selection.size()>0 && (maps || fine || coarse));
    };
    m.setOnCheckedChangeListener((b,v)->{maps=v;update.run();});
    f.setOnCheckedChangeListener((b,v)->{fine=v;update.run();});
    c.setOnCheckedChangeListener((b,v)->{coarse=v;update.run();});
    review.setOnClickListener(v->prepare());
    page.button(kinds,R.string.es_resource_clear).setOnClickListener(v->{selection.clear();renderSelection();});
    update.run();
    var regions=page.card(page.body);
    page.heading(regions,R.string.es_resource_regions);
    page.description(regions,R.string.es_resource_select_help);
    if(!parents.isEmpty())
    {
      page.text(regions,16,false).setText(MapManager.nativeGetName(root));
      page.button(regions,R.string.es_resource_up).setOnClickListener(v->{root=parents.pop();renderSelection();});
      page.button(regions,R.string.es_resource_group_add).setOnClickListener(v->group(true));
      page.button(regions,R.string.es_resource_group_remove).setOnClickListener(v->group(false));
    }
    var items=new ArrayList<CountryItem>();
    // Available mode with no location includes installed and absent
    // children. Do not request map search, updates or location.
    MapManager.nativeListItems(root,0,0,false,false,items);
    items.sort(Comparator.comparing((CountryItem i)->i.name==null?i.id:i.name)
        .thenComparing(i->i.id));
    var seen=new java.util.HashSet<String>();
    for(var item:items)
    {
      if(item.id==null || item.id.startsWith("World") || !seen.add(item.id)) continue;
      String name=item.name==null?item.id:item.name;
      if(MapManager.nativeIsWorkspaceMapLeaf(item.id))
      {
        var box=new CheckBox(requireContext());
        box.setText(name);box.setChecked(selection.contains(item.id));box.setMinHeight(page.dp(48));
        regions.addView(box);
        box.setOnCheckedChangeListener((b,selected)->{
          try {selection.set(List.of(item.id),selected);}
          catch(IllegalArgumentException failure)
          {notice=getString(R.string.es_resource_selection_failed);renderSelection();return;}
          update.run();
        });
      }
      else
      {
        var button=page.button(regions,R.string.es_resource_regions);
        button.setText(name+" ›");
        button.setOnClickListener(v->{parents.push(root);root=item.id;renderSelection();});
      }
    }
    page.root.scrollTo(0,0);
  }

  private void showSelection()
  {
    var ids=selection.snapshot();
    if(ids.length==0 || page==null) return;
    var labels=new String[ids.length];
    for(int i=0;i<ids.length;i++)
    {
      String name=MapManager.nativeGetName(ids[i]);
      labels[i]=name==null || name.equals(ids[i])?ids[i]:name+" ("+ids[i]+")";
    }
    java.util.Arrays.sort(labels,java.text.Collator.getInstance());
    new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_resource_show_selection)
        .setItems(labels,null)
        .setPositiveButton(android.R.string.ok,null).show();
  }

  private void group(boolean add)
  {
    var leaves=new ArrayList<String>();
    try
    {
      if(!MapManager.nativeListWorkspaceMapLeaves(root,leaves))
        throw new IllegalArgumentException("Group expansion unavailable");
      selection.set(leaves,add);
      notice=null;
    }
    catch(IllegalArgumentException failure) {notice=getString(R.string.es_resource_group_limit);}
    renderSelection();
  }

  private void prepare()
  {
    if(operation!=null || selection.size()==0 || (!maps && !fine && !coarse)) return;
    notice=null;
    try
    {
      var ids=selection.snapshot();
      if(fine || coarse)
      {
        var dem=ManagedRegionalExport.prepare(ids,maps,fine,coarse);
        if(dem==null) {notice=getString(R.string.es_resource_busy);renderSelection();return;}
        var op=new Operation(null,dem);
        operation=op;
        Context context=requireContext().getApplicationContext();
        op.worker=true;
        renderWorking();
        try
        {
          TerrainData.execute(()->{
            RegionalMapExports.Review result=null;
            try {result=dem.review(context,op.stop::get);}
            catch(Exception failure) {android.util.Log.w("RegionalExport","Review failed",failure);}
            var reviewed=result;
            main.post(()->{
              op.worker=false;
              if(op.stop.get() || page==null) finish(op,R.string.es_resource_cancelled);
              else if(reviewed==null) finish(op,R.string.es_resource_review_failed);
              else renderReview(op,reviewed);
            });
          });
        }
        catch(RuntimeException failure) {op.worker=false;finish(op,R.string.es_resource_review_failed);}
      }
      else
      {
        var map=RegionalMapExports.prepare(ids);
        if(map==null) {notice=getString(R.string.es_resource_busy);renderSelection();return;}
        var op=new Operation(map,null);
        operation=op;
        renderReview(op,map.reviewMaps());
      }
    }
    catch(Exception failure)
    {
      android.util.Log.w("RegionalExport","Admission failed",failure);
      if(operation!=null && !operation.worker) finish(operation,R.string.es_resource_review_failed);
      else if(operation==null) {notice=getString(R.string.es_resource_review_failed);renderSelection();}
    }
  }

  private void renderWorking()
  {
    if(page==null) return;
    page.body.removeAllViews();
    page.description(page.body,R.string.es_resource_working);
    var cancel=page.button(page.body,android.R.string.cancel);
    cancel.setOnClickListener(v->{
      var op=operation;
      if(op==null) return;
      op.stop.set(true);cancel.setEnabled(false);
      if(!op.worker && !op.picking) finish(op,R.string.es_resource_cancelled);
    });
  }

  private void demReview(RegionalMapExports.DemReview dem,int label)
  {
    if(dem==null) return;
    page.heading(page.body,label);
    page.text(page.body,14,false).setText(getString(R.string.es_resource_dem_review,
        dem.records(),dem.missingPrimary(),dem.missingHalo(),dem.interruptedImports(),
        Formatter.formatFileSize(requireContext(),dem.payloadBytes())));
  }

  private void renderReview(Operation op,RegionalMapExports.Review review)
  {
    if(operation!=op || page==null) {finish(op,R.string.es_resource_cancelled);return;}
    page.body.removeAllViews();
    page.heading(page.body,R.string.es_resource_review);
    page.text(page.body,16,false).setText(getString(R.string.es_resource_selected,selection.size()));
    page.button(page.body,R.string.es_resource_show_selection).setOnClickListener(v->showSelection());
    page.text(page.body,16,false).setText(getString(R.string.es_resource_payload,
        Formatter.formatFileSize(requireContext(),review.payloadBytes())));
    if(maps) page.text(page.body,14,false).setText(getString(R.string.es_resource_map_review,
        Formatter.formatFileSize(requireContext(),review.mapBytes()),review.missingMaps()));
    demReview(review.fine(),R.string.es_resource_fine);
    demReview(review.coarse(),R.string.es_resource_coarse);
    page.description(page.body,R.string.es_resource_partial_help);
    boolean hasData=review.mapBytes()>0 || (review.fine()!=null && review.fine().records()>0) ||
        (review.coarse()!=null && review.coarse().records()>0);
    var save=page.primaryButton(page.body,R.string.es_resource_save);
    save.setEnabled(review.canExport() && hasData);
    if(!save.isEnabled()) page.description(page.body,R.string.es_resource_review_failed);
    save.setOnClickListener(v->chooseDestination(op));
    page.button(page.body,android.R.string.cancel).setOnClickListener(v->finish(op,R.string.es_resource_cancelled));
  }

  private void chooseDestination(Operation op)
  {
    if(operation!=op || op.worker || op.picking) return;
    op.picking=true;
    Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
        .addCategory(Intent.CATEGORY_OPENABLE)
        .putExtra(Intent.EXTRA_LOCAL_ONLY,true)
        .putExtra(Intent.EXTRA_TITLE,"ExploreSense-resources.espack")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    try {destination.launch(intent);}
    catch(RuntimeException failure) {op.picking=false;finish(op,R.string.error_no_file_manager_app);}
  }

  private void write(Operation op,Uri uri)
  {
    if(operation!=op || op.worker || op.stop.get()) {finish(op,R.string.es_resource_cancelled);return;}
    Context context=requireContext().getApplicationContext();
    op.worker=true;renderWorking();
    try
    {
      TerrainData.execute(()->{
        RegionalMapExports.Result result=null;
        try {result=op.write(context,uri);}
        catch(Exception failure) {android.util.Log.w("RegionalExport","Export failed",failure);}
        var written=result;
        main.post(()->{
          op.worker=false;
          finish(op,written!=null?R.string.es_resource_export_ok:R.string.es_resource_write_failed);
        });
      });
    }
    catch(RuntimeException failure) {op.worker=false;finish(op,R.string.es_resource_write_failed);}
  }

  private void finish(Operation op,int message)
  {
    if(operation!=op || op.worker) return;
    op.stop.set(true);
    // Always release on owner, even when the view is gone. Never release
    // from a cancellation request while native/provider I/O is active.
    op.close();
    operation=null;
    if(page!=null)
    {
      notice=getString(message);
      renderSelection();
    }
  }
}
