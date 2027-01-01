package app.organicmaps.settings;
import androidx.annotation.Keep;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.annotation.NonNull;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.settings.StorageItem;
import app.organicmaps.sdk.settings.StoragePathManager;
import app.organicmaps.sdk.util.StorageUtils;
import app.organicmaps.sdk.util.concurrency.ThreadPool;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.util.SharingUtils;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textview.MaterialTextView;
import java.io.File;
import java.io.IOException;
import java.util.List;

@Keep
public class StoragePathFragment extends BaseSettingsFragment
{
  private MaterialTextView mHeader;

  private StoragePathAdapter mAdapter;
  private StoragePathManager mPathManager;

  private ActivityResultLauncher<SharingUtils.SharingIntent> shareLauncher;
  @Override
  protected int getLayoutRes()
  {
    return R.layout.fragment_prefs_storage;
  }

  @Override
  public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState)
  {
    View root = super.onCreateView(inflater, container, savedInstanceState);
    mPathManager = new StoragePathManager(requireActivity());
    mAdapter = new StoragePathAdapter(mPathManager, requireActivity());

    mHeader = root.findViewById(R.id.header);
    final ListView list = root.findViewById(R.id.list);
    list.setOnItemClickListener((parent, view, position, id) -> changeStorage(position));
    list.setAdapter(mAdapter);

    shareLauncher = SharingUtils.RegisterLauncher(this);

    return root;
  }

  @Override
  public void onResume()
  {
    super.onResume();
    mPathManager.startExternalStorageWatching((items, idx) -> updateList());
    mPathManager.scanAvailableStorages();
    updateList();
  }

  @Override
  public void onPause()
  {
    mPathManager.stopExternalStorageWatching();
    super.onPause();
  }

  private void updateList()
  {
    final long dirSize = StorageUtils.getDirSizeRecursively(new File(Framework.nativeGetWritableDir()),
                                                            StoragePathManager.MOVABLE_FILES_FILTER);
    mHeader.setText(getString(R.string.maps_storage_downloaded) + ": "
                    + Formatter.formatShortFileSize(requireActivity(), dirSize));
    mAdapter.update(dirSize);
  }

  /**
   * Asks for user confirmation and starts to move to a new storage location.
   *
   * @param newIndex new storage location index
   */
  public void changeStorage(int newIndex)
  {
    final int currentIndex = mPathManager.mCurrentStorageIndex;
    final List<StorageItem> storages = mPathManager.mStorages;
    if (newIndex == currentIndex || currentIndex == -1 || storages.get(newIndex).mIsReadonly
        || !mAdapter.isStorageBigEnough(newIndex))
      return;

    final String oldPath = storages.get(currentIndex).mPath;
    final String newPath = storages.get(newIndex).mPath;

    new MaterialAlertDialogBuilder(requireActivity())
        .setCancelable(false)
        .setTitle(R.string.move_maps)
        .setMessage(R.string.exploresense_map_copy_retains_source)
        .setPositiveButton(R.string.ok, (dlg, which) -> moveStorage(newPath, oldPath))
        .setNegativeButton(R.string.cancel, (dlg, which) -> dlg.dismiss())
        .create()
        .show();
  }

  /**
   * Shows a progress dialog and runs a move files thread.
   */
  private void moveStorage(@NonNull final String newPath, @NonNull final String oldPath)
  {
    if (!StorageUtils.addTrailingSeparator(Framework.nativeGetWritableDir()).equals(oldPath) ||
        !Framework.nativeTryBeginMapStorageMove())
    {
      new MaterialAlertDialogBuilder(requireActivity())
          .setMessage(R.string.cant_change_this_setting)
          .setPositiveButton(R.string.ok, null).show();
      return;
    }
    final Context context=requireActivity().getApplicationContext();
    final StoragePathManager.MoveIntent intent;
    try {intent=StoragePathManager.beginMove(context,oldPath,newPath);}
    catch(IOException | RuntimeException error)
    {
      Framework.nativeEndMapStorageMove();
      app.organicmaps.sdk.util.log.Logger.e("StoragePathFragment","Cannot begin map move",error);
      new MaterialAlertDialogBuilder(requireActivity())
          .setMessage(R.string.move_maps_error).setPositiveButton(R.string.ok,null).show();
      return;
    }
    try
    {
      final Dialog dialog = UiUtils.createAndShowAlertDialog(requireActivity(),
                                                             R.string.wait_several_minutes);
      ThreadPool.getStorage().execute(() -> {
        boolean moved = false;
        try
        {
          moved = StoragePathManager.copyMove(context,intent);
        }
        catch (IOException | RuntimeException error)
        {
          app.organicmaps.sdk.util.log.Logger.e("StoragePathFragment", "Map storage move failed", error);
        }
        final boolean copied = moved;
        UiThread.run(() -> {
          try
          {
            // Complete the storage switch even if this Fragment was
            // detached while the worker was running. Never switch to a
            // failed destination. Release the lease only after switching.
            final boolean result=StoragePathManager.finishMove(context,intent,copied);
            if (dialog.isShowing())
              dialog.dismiss();
            if (!isAdded() || getView() == null)
              return;
            if (!result)
            {
              new MaterialAlertDialogBuilder(requireActivity())
                  .setTitle(R.string.move_maps_error)
                  .setPositiveButton(
                      R.string.report_a_bug,
                      (dlg, which) -> Utils.sendBugReport(shareLauncher, requireActivity(), "Error moving map files", ""))
                  .show();
            }
            mPathManager.scanAvailableStorages();
            updateList();
          }
          finally
          {
            Framework.nativeEndMapStorageMove();
          }
        });
      });
    }
    catch (RuntimeException error)
    {
      try {StoragePathManager.finishMove(context,intent,false);}
      finally {Framework.nativeEndMapStorageMove();}
      throw error;
    }
  }

  @Override
  public boolean onBackPressed()
  {
    return false;
  }
}
