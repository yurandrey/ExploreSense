package app.organicmaps.downloader;

import android.app.Activity;
import android.content.Intent;
import android.widget.Toast;
import app.organicmaps.R;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.settings.TerrainDataActivity;
import app.organicmaps.settings.TerrainDataFragment;
import app.organicmaps.workspace.WorkspaceMapDownloads;

/** Entry point only for explicit downloads from the region catalogue.
 * Existing route, workspace sync, update and retry paths are unchanged. */
public final class MapTerrainDownloads
{
  private MapTerrainDownloads() {}

  public static void request(Activity activity,String root,String name,long mapBytes,boolean workspaceAware)
  {
    if(activity.isFinishing() || activity.isDestroyed()) return;
    double[] bounds=MapManager.nativeGetTerrainLeafBounds(root);
    if(bounds==null || bounds.length==0 || bounds.length%4!=0 || bounds.length>2048)
    {
      Toast.makeText(activity,R.string.es_ui_dem_region_unavailable,Toast.LENGTH_LONG).show();
      enqueueMaps(activity,root,workspaceAware,null);
      return;
    }
    Intent intent=new Intent(activity,TerrainDataActivity.class);
    intent.putExtra(TerrainDataFragment.EXTRA_MAP_ROOT,root);
    intent.putExtra(TerrainDataFragment.EXTRA_MAP_NAME,name);
    intent.putExtra(TerrainDataFragment.EXTRA_MAP_BYTES,Math.max(0,mapBytes));
    intent.putExtra(TerrainDataFragment.EXTRA_MAP_BOUNDS,bounds);
    intent.putExtra(TerrainDataFragment.EXTRA_MAP_WORKSPACE,workspaceAware);
    activity.startActivity(intent);
  }

  public static void enqueueMaps(Activity activity,String root,boolean workspaceAware,Runnable onAccept)
  {
    if(workspaceAware) WorkspaceMapDownloads.request(activity,root,onAccept);
    else MapManagerHelper.warn3gAndDownload(activity,root,onAccept);
  }
}
