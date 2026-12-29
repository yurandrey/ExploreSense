package app.organicmaps.terrain;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Application-side DEM access. All callers must run disk operations off the
 * main thread. Use the shared serial executor; no automatic network work. */
public final class TerrainData
{
  private static final ExecutorService WORKER=Executors.newSingleThreadExecutor();
  private static final String PREFS="exploresense_terrain",SELECTED="selected_dataset";
  private static final long MAX_TIFF_BYTES=128L*1024*1024;
  private static boolean calculating;
  private TerrainData() {}

  public static void execute(Runnable task) { WORKER.execute(task); }

  private static SharedPreferences preferences(Context context)
  { return context.getSharedPreferences(PREFS,Context.MODE_PRIVATE); }

  public static String selectedId(Context context)
  { return preferences(context).getString(SELECTED,null); }

  private static TerrainCatalog catalog(Context context) throws IOException
  {
    File root=new File(context.getFilesDir().getCanonicalFile(),"terrain-datasets");
    if(!root.isDirectory() && !root.mkdir()) throw new IOException("DEM directory unavailable");
    if(!root.getCanonicalFile().equals(root)) throw new IOException("Aliased DEM directory");
    return new TerrainCatalog(root);
  }

  public record Inventory(String selected,List<TerrainCatalog.Entry> entries,long usableBytes)
  { public Inventory { entries=List.copyOf(entries); } }

  public static synchronized Inventory inventory(Context context) throws IOException
  {
    return new Inventory(selectedId(context),catalog(context).list(),context.getFilesDir().getUsableSpace());
  }

  public static synchronized void select(Context context,String id) throws IOException
  {
    if(calculating) throw new IllegalStateException("DEM calculation in progress");
    if(id!=null) catalog(context).select(id);
    var editor=preferences(context).edit();
    if(id==null) editor.remove(SELECTED); else editor.putString(SELECTED,id);
    if(!editor.commit()) throw new IOException("Cannot persist DEM selection");
  }

  public static synchronized TerrainCatalog.Dataset createHgt(Context context,String id,
      TerrainStore.Description description) throws IOException
  { return catalog(context).createHgt(id,description); }

  public static synchronized TerrainCatalog.Dataset createCopernicus(Context context,String id,
      CopernicusStore.Description description) throws IOException
  { return catalog(context).createCopernicus(id,description); }

  public static synchronized void verify(Context context,String id) throws IOException
  { catalog(context).verify(id); }

  public static synchronized int discardInterrupted(Context context,String id) throws IOException
  { return catalog(context).discardInterruptedImports(id); }

  public static synchronized TerrainCoverage.Plan plan(Context context,String id,
      TerrainRegion region,TerrainCoverage.Purpose purpose) throws IOException
  { return catalog(context).plan(id,region,purpose); }

  /** Explicit single-file SAF import. HGT streams directly into its validated
   * store; TIFF requires a bounded seekable scratch file. No retained URI
   * permission and no provider filename trust. */
  public static synchronized boolean importTile(Context context,String id,
      TerrainCatalog.Format format,TerrainTileKey key,Uri uri) throws IOException
  {
    if(format==null || key==null || uri==null) throw new IllegalArgumentException("Missing DEM import");
    var catalog=catalog(context);
    var dataset=catalog.select(id);
    if(dataset.format()!=format) throw new IOException("DEM dataset format changed");
    try(InputStream in=context.getContentResolver().openInputStream(uri))
    {
      if(in==null) throw new IOException("Cannot open DEM document");
      if(format==TerrainCatalog.Format.HGT) return catalog.importHgt(id,key.fileName(),in);
      File stage=File.createTempFile("dem-input-",".tif",context.getCacheDir());
      try
      {
        long size=0;
        byte[] buffer=new byte[32768];
        try(var out=new FileOutputStream(stage))
        {
          for(int n;(n=in.read(buffer))!=-1;)
          {
            if(Thread.currentThread().isInterrupted())
              throw new java.io.InterruptedIOException("DEM import cancelled");
            if(n==0) throw new IOException("DEM document stream stalled");
            size+=n;
            if(size>MAX_TIFF_BYTES) throw new IOException("DEM input too large");
            out.write(buffer,0,n);
          }
        }
        return catalog.importCopernicus(id,key,stage);
      }
      finally { if(stage.exists() && !stage.delete()) android.util.Log.w("TerrainData","DEM scratch cleanup failed"); }
    }
  }

  /** Revalidate persisted ID on every operation; missing/corrupt selection
   * fails rather than falling back to another datum or dataset. */
  public static synchronized <T> T calculate(Context context,long cacheBytes,
      TerrainCatalog.Calculation<T> operation) throws IOException
  {
    var catalog=catalog(context);
    String id=selectedId(context);
    if(id==null) throw new IOException("No DEM dataset selected");
    catalog.select(id);
    calculating=true;
    try { return catalog.calculate(cacheBytes,operation); }
    finally { calculating=false; }
  }
}
