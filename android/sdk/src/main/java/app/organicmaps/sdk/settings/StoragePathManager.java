package app.organicmaps.sdk.settings;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.R;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.StorageUtils;
import app.organicmaps.sdk.util.log.Logger;
import java.io.File;
import java.io.FilenameFilter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class StoragePathManager
{
  private static final String TAG = StoragePathManager.class.getSimpleName();
  private static final String DATA_FILE_EXT = Framework.nativeGetDataFileExt();
  private static final int THREEHUNDRED_MB = 300000000;
  public static final FilenameFilter MOVABLE_FILES_FILTER = (dir, filename) -> filename.endsWith(DATA_FILE_EXT);

  public interface OnStorageListChangedListener
  {
    void onStorageListChanged(List<StorageItem> storageItems, int currentStorageIndex);
  }

  private OnStorageListChangedListener mStoragesChangedListener;
  private BroadcastReceiver mInternalReceiver;
  private final Context mContext;

  public final List<StorageItem> mStorages = new ArrayList<>();
  public final List<StorageItem> mRemovableStorages = new ArrayList<>();
  public final List<StorageItem> mNonremovableStorages = new ArrayList<>();
  public int mCurrentStorageIndex = -1;
  private StorageItem mInternalStorage = null;
  private StorageItem mExternalStorage = null;

  public StoragePathManager(@NonNull Context context)
  {
    mContext = context;
  }

  protected void finalize() throws Throwable
  {
    // Make sure watchers are detached.
    stopExternalStorageWatching();
    super.finalize();
  }

  /**
   * Observes status of connected media and retrieves list of available external storages.
   *
   * TODO: ATM its used to update settings UI only - watch and handle storage changes constantly at the app level
   */
  public void startExternalStorageWatching(final @Nullable OnStorageListChangedListener storagesChangedListener)
  {
    mStoragesChangedListener = storagesChangedListener;
    mInternalReceiver = new BroadcastReceiver() {
      @Override
      public void onReceive(Context context, Intent intent)
      {
        scanAvailableStorages();

        if (mStoragesChangedListener != null)
          mStoragesChangedListener.onStorageListChanged(mStorages, mCurrentStorageIndex);
      }
    };

    mContext.registerReceiver(mInternalReceiver, getMediaChangesIntentFilter());
  }

  private static IntentFilter getMediaChangesIntentFilter()
  {
    final IntentFilter filter = new IntentFilter();
    filter.addAction(Intent.ACTION_MEDIA_MOUNTED);
    filter.addAction(Intent.ACTION_MEDIA_REMOVED);
    filter.addAction(Intent.ACTION_MEDIA_EJECT);
    filter.addAction(Intent.ACTION_MEDIA_SHARED);
    filter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
    filter.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);
    filter.addAction(Intent.ACTION_MEDIA_UNMOUNTABLE);
    filter.addAction(Intent.ACTION_MEDIA_CHECKING);
    filter.addAction(Intent.ACTION_MEDIA_NOFS);
    filter.addDataScheme(ContentResolver.SCHEME_FILE);

    return filter;
  }

  public void stopExternalStorageWatching()
  {
    if (mInternalReceiver != null)
    {
      mContext.unregisterReceiver(mInternalReceiver);
      mInternalReceiver = null;
      mStoragesChangedListener = null;
    }
  }

  /**
   * Adds a storage into the list if it passes sanity checks.
   */
  private void addStorageOption(File dir, boolean isInternal, String configPath)
  {
    // Internal storage must always exists, but Android is unpredictable.
    // External storages can be null in some cases.
    // https://github.com/organicmaps/organicmaps/issues/632
    if (dir == null)
    {
      Logger.w(TAG, "The system returned 'null' " + (isInternal ? "internal" : "external") + " storage");
      return;
    }

    String path;
    try
    {
      path = dir.getCanonicalPath();
    }
    catch (IOException e)
    {
      Logger.e(TAG, "IOException at getCanonicalPath for " + dir.getPath(), e);
      return;
    }
    // Add the trailing separator because the native code assumes that all paths have it.
    path = StorageUtils.addTrailingSeparator(path);
    // Ensure we check the same path we save into storages list later.
    dir = new File(path);

    final boolean isCurrent = path.equals(configPath);
    final long totalSize = dir.getTotalSpace();
    final long freeSize = dir.getUsableSpace();

    String commentedPath =
        path + (StorageUtils.addTrailingSeparator(dir.getPath()).equals(path) ? "" : " (" + dir.getPath() + ")") + " - "
        + (isCurrent ? "currently configured, " : "") + (isInternal ? "internal" : "external") + ", " + freeSize
        + " available of " + totalSize + " bytes";

    boolean isEmulated = false;
    boolean isRemovable = false;
    boolean isReadonly = false;
    String state = null;
    String label = null;
    if (!isInternal)
    {
      try
      {
        isEmulated = Environment.isExternalStorageEmulated(dir);
        isRemovable = Environment.isExternalStorageRemovable(dir);
        state = Environment.getExternalStorageState(dir);
        commentedPath += (isEmulated ? ", emulated" : "") + (isRemovable ? ", removable" : "")
                       + (state != null ? ", state=" + state : "");
      }
      catch (IllegalArgumentException e)
      {
        // Thrown if the dir is not a valid storage device.
        // https://github.com/organicmaps/organicmaps/issues/538
        Logger.w(TAG, "External storage checks failed for " + commentedPath);
      }

      // Get additional storage information for Android 7+.
      if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N)
      {
        final StorageManager sm = (StorageManager) mContext.getSystemService(Context.STORAGE_SERVICE);
        if (sm != null)
        {
          final StorageVolume sv = sm.getStorageVolume(dir);
          if (sv != null)
          {
            label = sv.getDescription(mContext);
            commentedPath += (sv.isPrimary() ? ", primary" : "")
                           + (!TextUtils.isEmpty(sv.getUuid()) ? ", uuid=" + sv.getUuid() : "")
                           + (!TextUtils.isEmpty(label) ? ", label='" + label + "'" : "");
          }
          else
            Logger.w(TAG, "Can't get StorageVolume for " + commentedPath);
        }
        else
          Logger.w(TAG, "Can't get StorageManager for " + commentedPath);
      }
    }

    if (state != null && !Environment.MEDIA_MOUNTED.equals(state) && !Environment.MEDIA_MOUNTED_READ_ONLY.equals(state))
    {
      Logger.w(TAG, "Not mounted: " + commentedPath);
      return;
    }

    if (!dir.exists())
    {
      Logger.w(TAG, "Not exists: " + commentedPath);
      return;
    }
    if (!dir.isDirectory())
    {
      Logger.w(TAG, "Not a directory: " + commentedPath);
      return;
    }

    // For writability check use a test dir creation instead of canWrite() to get more information
    // and avoid possible false negatives.
    if (!StorageUtils.isDirWritable(dir))
    {
      if (Environment.MEDIA_MOUNTED_READ_ONLY.equals(state))
        Logger.w(TAG, "Mounted read-only: " + commentedPath);
      isReadonly = true;
      commentedPath = "read-only " + commentedPath;
    }

    if (TextUtils.isEmpty(label))
      label = isInternal ? mContext.getString(R.string.maps_storage_internal)
                         : (isRemovable ? mContext.getString(R.string.maps_storage_removable)
                                        : (isEmulated ? mContext.getString(R.string.maps_storage_shared)
                                                      : mContext.getString(R.string.maps_storage_external)));

    StorageItem storage = new StorageItem(path, freeSize, totalSize, label, isReadonly);
    mStorages.add(storage);
    if (isRemovable)
      mRemovableStorages.add(storage);
    else
      mNonremovableStorages.add(storage);
    if (isCurrent)
      mCurrentStorageIndex = mStorages.size() - 1;
    if (isInternal)
      mInternalStorage = storage;
    else if (!isRemovable)
      mExternalStorage = storage;
    Logger.i(TAG, "Accepted " + commentedPath);
  }

  /**
   * Updates the list of available storages.
   */
  public void scanAvailableStorages() throws AssertionError
  {
    // Current configured storage directory, can be empty on the first run.
    final String configPath = Config.getStoragePath();
    Logger.i(TAG, "Currently configured storage: " + (TextUtils.isEmpty(configPath) ? "N/A" : configPath));

    Logger.i(TAG, "Begin scanning storages");
    mStorages.clear();
    mRemovableStorages.clear();
    mNonremovableStorages.clear();
    mCurrentStorageIndex = -1;
    mInternalStorage = null;
    mExternalStorage = null;

    // External storages (SD cards and other).
    for (File externalDir : mContext.getExternalFilesDirs(null))
    {
      addStorageOption(externalDir, false, configPath);
    }

    File internalDir = mContext.getFilesDir();
    addStorageOption(internalDir, true, configPath);

    Logger.i(TAG, "End scanning storages");

    if (mStorages.isEmpty())
      // Shut down the app.
      throw new AssertionError("Can't find available storages");

    if (!TextUtils.isEmpty(configPath) && mCurrentStorageIndex == -1)
    {
      Logger.w(TAG, "Currently configured storage is not available!");
    }
  }

  /**
   * Determine whether the storage contains map files.
   */
  private static boolean containsMapData(String storagePath)
  {
    return StorageUtils.getDirSizeRecursively(new File(storagePath),
                                              (dir, filename) -> filename.endsWith(DATA_FILE_EXT))
  > 0;
  }

  /**
   * Returns the fastest shared writable storage with enough free space.
   */
  public StorageItem getDefaultStorage()
  {
    StorageItem res = null;

    for (StorageItem storage : mNonremovableStorages)
      if ((res == null || storage.mFreeSize > THREEHUNDRED_MB && res.mFreeSize < storage.mFreeSize) && !storage.mIsReadonly)
        res = storage;

    if (res != null)
      return res;

    for (StorageItem storage : mRemovableStorages)
      if ((res == null || storage.mFreeSize > THREEHUNDRED_MB && res.mFreeSize < storage.mFreeSize) && !storage.mIsReadonly)
        res = storage;

    if (res != null)
      return res;

    for (StorageItem storage : mStorages)
      if ((res == null || res.mFreeSize < storage.mFreeSize) && !storage.mIsReadonly)
        res = storage;

    return res != null ? res : (mExternalStorage != null ? mExternalStorage : mInternalStorage);
  }

  // Bind the canonical app-specific path to Android's volume identity.
  // Never identify a removable volume solely by its mount path.
  private static String rootIdentity(Context context,String path) throws IOException
  {
    File dir=new File(path);
    String canonical=StorageUtils.addTrailingSeparator(dir.getCanonicalPath());
    // Identity resolution is read-only. Do not create/delete a test
    // directory on a candidate that may be the wrong physical volume.
    if(!canonical.equals(StorageUtils.addTrailingSeparator(path)) || !dir.isDirectory() ||
        !dir.canRead() || !dir.canWrite() || dir.list()==null)
      throw new IOException("Map storage is not available");
    if(canonical.equals(StorageUtils.addTrailingSeparator(context.getFilesDir().getCanonicalPath())))
      return "private:"+canonical;
    boolean listed=false;
    for(File external:context.getExternalFilesDirs(null))
      if(external!=null && canonical.equals(StorageUtils.addTrailingSeparator(external.getCanonicalPath())))
        listed=true;
    if(!listed) throw new IOException("Map storage is not an app-specific volume");
    try
    {
      if(!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(dir)))
        throw new IOException("Map storage is not mounted writable");
      // StorageVolume UUID is public from API 24. Older Android can
      // safely identify only private and primary emulated storage.
      if(android.os.Build.VERSION.SDK_INT<android.os.Build.VERSION_CODES.N)
      {
        File primary=context.getExternalFilesDir(null);
        if(primary!=null && canonical.equals(StorageUtils.addTrailingSeparator(primary.getCanonicalPath())) &&
            Environment.isExternalStorageEmulated(dir) && !Environment.isExternalStorageRemovable(dir))
          return "primary:"+canonical;
        throw new IOException("Stable removable volume identity requires Android 7 or later");
      }
      StorageManager manager=(StorageManager)context.getSystemService(Context.STORAGE_SERVICE);
      StorageVolume volume=manager==null?null:manager.getStorageVolume(dir);
      if(volume==null) throw new IOException("Map storage volume is unknown");
      String uuid=volume.getUuid();
      if(volume.isPrimary() && !volume.isRemovable() && Environment.isExternalStorageEmulated(dir))
        return "primary:"+canonical;
      if(!TextUtils.isEmpty(uuid)) return "volume:"+uuid+":"+canonical;
      throw new IOException("Map storage volume has no stable identity");
    }
    catch(IllegalArgumentException error) {throw new IOException("Map storage volume is unavailable",error);}
  }

  private static String resolveRoot(Context context,String identity) throws IOException
  {
    List<File> candidates=new ArrayList<>();
    candidates.add(context.getFilesDir());
    for(File external:context.getExternalFilesDirs(null))
      if(external!=null) candidates.add(external);
    for(File candidate:candidates)
    {
      try
      {
        String path=StorageUtils.addTrailingSeparator(candidate.getCanonicalPath());
        if(rootIdentity(context,path).equals(identity)) return path;
      }
      catch(IOException ignored) { /* Another volume is not a fallback. */ }
    }
    throw new IOException("Selected map storage is unavailable; reconnect the original volume");
  }

  /** Resolve the durable authority before native platform initialization.
   * Only a genuinely new installation without a configured path may scan
   * for maps. Never fall back from an unavailable configured/active root. */
  public static String findMapsStorage(@NonNull Context context) throws IOException
  {
    MapStorageAuthority authority=MapStorageAuthority.forContext(context);
    MapStorageAuthority.Selection selection=authority.read();
    if(selection!=null)
    {
      String path=resolveRoot(context,selection.active());
      // An interrupted copy has no authority. Retain all files; explicit
      // retry can verify identical targets. No automatic copy or deletion.
      if(!selection.pending().isEmpty()) authority.abort(selection.version());
      return path;
    }

    StoragePathManager mgr=new StoragePathManager(context);
    mgr.scanAvailableStorages();
    String path=null;
    if(mgr.mCurrentStorageIndex!=-1)
      path=mgr.mStorages.get(mgr.mCurrentStorageIndex).mPath;
    else if(!TextUtils.isEmpty(Config.getStoragePath()))
      throw new IOException("Configured map storage is unavailable");
    else
    {
      for(StorageItem storage:mgr.mStorages)
        if(!storage.mIsReadonly && containsMapData(storage.mPath))
        {
          path=storage.mPath;
          break;
        }
      if(path==null)
      {
        StorageItem storage=mgr.getDefaultStorage();
        if(storage==null) throw new IOException("No map storage available");
        path=storage.mPath;
      }
    }
    authority.initialize(rootIdentity(context,path));
    return path;
  }

  public record MoveIntent(long version,String source,String destination,String oldPath,String newPath) {}

  /** Main thread, under the native owner move lease. */
  public static MoveIntent beginMove(Context context,String oldPath,String newPath) throws IOException
  {
    MapStorageAuthority authority=MapStorageAuthority.forContext(context);
    String source=rootIdentity(context,oldPath),destination=rootIdentity(context,newPath);
    MapStorageAuthority.Selection selection=authority.read();
    if(selection==null || !selection.active().equals(source))
      throw new IOException("Map storage authority does not match the live root");
    // A prior failed begin/abort may have left an intent, but no other
    // worker can be active under this lease. Reconcile before new intent.
    if(!selection.pending().isEmpty())
    {
      authority.abort(selection.version());
      selection=authority.read();
      if(selection==null || !selection.active().equals(source) || !selection.pending().isEmpty())
        throw new IOException("Cannot reconcile previous map move");
    }
    long version=authority.begin(selection.version(),destination);
    return new MoveIntent(version,source,destination,oldPath,newPath);
  }

  private static void stopOnUncertainAuthority(Exception error)
  {
    Logger.e(TAG,"Cannot reconcile live map storage authority; stopping process",error);
    // Continuing on the old root after an uncertain commit could mutate
    // the wrong copy. The next launch reads the durable record afresh.
    android.os.Process.killProcess(android.os.Process.myPid());
    throw new IllegalStateException("Map storage authority requires restart",error);
  }

  /** Main thread, under the same lease, only after worker acknowledgement.
   * Returns false if the source remains authoritative. Never deletes data. */
  public static boolean finishMove(Context context,MoveIntent intent,boolean copied)
  {
    MapStorageAuthority authority;
    try {authority=MapStorageAuthority.forContext(context);}
    catch(IOException error)
    {
      // No commit attempted, so source remains authoritative.
      Logger.e(TAG,"Cannot open map authority",error);
      return false;
    }
    try
    {
      if(copied)
        copied=rootIdentity(context,intent.oldPath()).equals(intent.source()) &&
            rootIdentity(context,intent.newPath()).equals(intent.destination());
    }
    catch(IOException error) {copied=false;Logger.e(TAG,"Map volume changed during copy",error);}
    if(!copied)
    {
      try {authority.abort(intent.version());}
      catch(IOException error) {Logger.e(TAG,"Map move abort needs reconciliation",error);}
      return false;
    }
    try {authority.commitVerified(intent.version(),intent.source(),intent.destination());}
    catch(IOException error)
    {
      // An I/O error is not proof of rollback. Reopen and inspect the
      // exact authority before either switching or releasing the lease.
      try
      {
        MapStorageAuthority.Selection selection=authority.read();
        if(selection!=null && selection.active().equals(intent.source()))
        {
          if(selection.version()==intent.version() && selection.pending().equals(intent.destination()))
          {
            try {authority.abort(selection.version());}
            catch(IOException abortError) {Logger.e(TAG,"Map move abort needs reconciliation",abortError);}
          }
          return false;
        }
        if(selection==null || !selection.active().equals(intent.destination()) || !selection.pending().isEmpty())
          throw new IOException("Unexpected map authority after commit",error);
      }
      catch(IOException reconcileError) {stopOnUncertainAuthority(reconcileError);}
    }
    try
    {
      // Check identity again before native registration. If the committed
      // volume disappeared, restart must report unavailable, not fall back.
      if(!rootIdentity(context,intent.newPath()).equals(intent.destination()))
        throw new IOException("Committed map volume changed");
      Framework.nativeChangeWritableDir(intent.newPath());
      Config.setStoragePath(intent.newPath()); // compatibility/UI mirror only
      return true;
    }
    catch(IOException | RuntimeException error)
    {
      stopOnUncertainAuthority(error);
      return false;
    }
  }

  /** Revalidate identities on the worker immediately before opening
   * files. The owner checks them again after worker acknowledgement. */
  public static boolean copyMove(Context context,MoveIntent intent) throws IOException
  {
    if(!rootIdentity(context,intent.oldPath()).equals(intent.source()) ||
        !rootIdentity(context,intent.newPath()).equals(intent.destination()))
      return false;
    return moveStorage(intent.newPath(),intent.oldPath());
  }

  /** Copy and verify map files on a worker under the owner move lease.
   * Source files remain until a separate durable retirement protocol exists. */
  public static boolean moveStorage(@NonNull final String newPath, @NonNull final String oldPath)
  {
    if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper())
      throw new IllegalStateException("Map storage copy requires worker");
    return Framework.nativeCopyMapStorage(oldPath,newPath);
  }
}
