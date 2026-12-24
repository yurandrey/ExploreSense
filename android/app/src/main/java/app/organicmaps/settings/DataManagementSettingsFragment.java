package app.organicmaps.settings;
import androidx.annotation.Keep;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import app.organicmaps.backup.SettingsArchive;
import app.organicmaps.backup.UserDataArchive;
import app.organicmaps.sdk.bookmarks.data.BookmarkCategory;
import app.organicmaps.sdk.bookmarks.data.BookmarkManager;
import app.organicmaps.sdk.bookmarks.data.BookmarkSharingResult;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import app.organicmaps.sdk.util.concurrency.ThreadPool;
import java.io.OutputStream;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.TwoStatePreference;
import app.organicmaps.R;
import app.organicmaps.downloader.OnmapDownloader;
import app.organicmaps.sdk.util.Config;

@Keep
public class DataManagementSettingsFragment extends BaseXmlSettingsFragment
{
  private boolean archiveBusy;
  private final ActivityResultLauncher<Intent> exportData = registerForActivityResult(
      new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || !isAdded()) return;
        Uri uri = result.getData().getData();
        if (!SettingsArchive.isLocalDocument(uri))
        {
          archiveMessage(R.string.es_backup_local_only);
          return;
        }
        try
        {
          BookmarkManager manager = BookmarkManager.INSTANCE;
          if (manager.isAsyncBookmarksLoadingInProgress())
          {
            archiveMessage(R.string.es_data_archive_busy);
            return;
          }
          byte[] settings = SettingsArchive.snapshot(requireContext());
          Context context = requireContext().getApplicationContext();
          List<Long> ids = new ArrayList<>();
          for (BookmarkCategory category : manager.getCategories())
            if (category.size() > 0) ids.add(category.getId());
          archiveBusy = true;
          refreshArchiveControls();
          if (ids.isEmpty())
          {
            writeDataArchive(context, uri, settings, null);
            return;
          }
          long[] categories = new long[ids.size()];
          for (int i = 0; i < categories.length; ++i) categories[i] = ids.get(i);
          if (!manager.prepareCategoriesForBackup(categories, backup -> {
            if (backup.getCode() != BookmarkSharingResult.SUCCESS)
            {
              finishArchiveTask(R.string.es_settings_archive_failed);
              return;
            }
            writeDataArchive(context, uri, settings, new File(backup.getSharingPath()));
          }))
            finishArchiveTask(R.string.es_data_archive_busy);
        }
        catch (Exception ignored) { finishArchiveTask(R.string.es_settings_archive_failed); }
      });

  private final ActivityResultLauncher<Intent> importData = registerForActivityResult(
      new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || !isAdded()) return;
        Uri uri = result.getData().getData();
        if (!SettingsArchive.isLocalDocument(uri))
        {
          archiveMessage(R.string.es_backup_local_only);
          return;
        }
        new PaletteAlertDialogBuilder(requireContext())
            .setMessage(R.string.es_data_restore_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, (dialog, which) -> {
              Context context = requireContext().getApplicationContext();
              archiveBusy = true;
              refreshArchiveControls();
              ThreadPool.getStorage().execute(() -> {
                try
                {
                  File kmz = UserDataArchive.prepareRestore(context, uri);
                  app.organicmaps.sdk.util.concurrency.UiThread.run(() -> {
                    if (kmz != null)
                    {
                      try { BookmarkManager.INSTANCE.loadBookmarksFile(kmz.getAbsolutePath(), true); }
                      catch (RuntimeException ignored)
                      {
                        kmz.delete();
                        finishArchiveTask(R.string.es_data_restore_partial);
                        return;
                      }
                    }
                    finishArchiveTask(kmz == null ? R.string.es_settings_restore_pending :
                        R.string.es_data_restore_queued);
                  });
                }
                catch (Exception ignored) { finishArchiveTask(R.string.es_settings_archive_failed); }
              });
            }).show();
      });

  private void writeDataArchive(Context context, Uri uri, byte[] settings, File kmz)
  {
    ThreadPool.getStorage().execute(() -> {
      boolean ok = false;
      try
      {
        UserDataArchive.write(context, uri, settings, kmz);
        ok = true;
      }
      catch (Exception ignored) {}
      // The dedicated native backup result is not shared with ordinary exports.
      finally
      {
        if (kmz != null)
          try
          {
            if (kmz.getCanonicalPath().startsWith(context.getCacheDir().getCanonicalPath() + File.separator))
              kmz.delete();
          }
          catch (Exception ignored) {}
      }
      finishArchiveTask(ok ? R.string.es_data_export_ok : R.string.es_settings_archive_failed);
    });
  }

  private final ActivityResultLauncher<Intent> exportSettings = registerForActivityResult(
      new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || !isAdded()) return;
        Uri uri = result.getData().getData();
        if (!SettingsArchive.isLocalDocument(uri))
        {
          archiveMessage(R.string.es_backup_local_only);
          return;
        }
        try
        {
          byte[] snapshot = SettingsArchive.snapshot(requireContext());
          Context context = requireContext().getApplicationContext();
          archiveBusy = true;
          refreshArchiveControls();
          ThreadPool.getWorker().execute(() -> {
            boolean ok = false;
            try (OutputStream out = context.getContentResolver().openOutputStream(uri, "wt"))
            {
              if (out != null) { out.write(snapshot); out.flush(); ok = true; }
            }
            catch (Exception ignored) { ok = false; }
            finishArchiveTask(ok ? R.string.es_settings_export_ok : R.string.es_settings_archive_failed);
          });
        }
        catch (Exception ignored) { archiveMessage(R.string.es_settings_archive_failed); }
      });

  private final ActivityResultLauncher<Intent> importSettings = registerForActivityResult(
      new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || !isAdded()) return;
        Uri uri = result.getData().getData();
        if (!SettingsArchive.isLocalDocument(uri))
        {
          archiveMessage(R.string.es_backup_local_only);
          return;
        }
        new PaletteAlertDialogBuilder(requireContext())
            .setMessage(R.string.es_settings_restore_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, (dialog, which) -> {
              Context context = requireContext().getApplicationContext();
              archiveBusy = true;
              refreshArchiveControls();
              ThreadPool.getWorker().execute(() -> {
                boolean ok = false;
                try { SettingsArchive.stage(context, uri); ok = true; }
                catch (Exception ignored) {}
                finishArchiveTask(ok ? R.string.es_settings_restore_pending : R.string.es_settings_archive_failed);
              });
            }).show();
      });

  private void finishArchiveTask(int message)
  {
    new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
      archiveBusy = false;
      if (!isAdded() || getView() == null) return;
      refreshArchiveControls();
      archiveMessage(message);
    });
  }

  private void archiveMessage(int message)
  {
    new PaletteAlertDialogBuilder(requireContext()).setMessage(message)
        .setPositiveButton(android.R.string.ok, null).show();
  }

  private void refreshArchiveControls()
  {
    boolean pending = SettingsArchive.isPending(requireContext());
    getPreference("es_export_data").setEnabled(!archiveBusy);
    getPreference("es_import_data").setEnabled(!archiveBusy);
    getPreference("es_export_settings").setEnabled(!archiveBusy);
    getPreference("es_import_settings").setEnabled(!archiveBusy);
    getPreference("es_cancel_settings_restore").setEnabled(!archiveBusy && pending);
    Preference status = getPreference("es_settings_restore_status");
    String result = SettingsArchive.lastResult(requireContext());
    status.setSummary(pending ? R.string.es_settings_restore_pending :
        "ok".equals(result) ? R.string.es_settings_restore_ok :
        "failed".equals(result) ? R.string.es_settings_restore_failed : R.string.es_settings_restore_none);
  }

  private void initSettingsArchive()
  {
    getPreference("es_export_data").setOnPreferenceClickListener(pref -> {
      Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip")
          .addCategory(Intent.CATEGORY_OPENABLE);
      intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
      intent.putExtra(Intent.EXTRA_TITLE, "ExploreSense-backup.zip");
      try { exportData.launch(intent); }
      catch (android.content.ActivityNotFoundException ignored) { archiveMessage(R.string.error_no_file_manager_app); }
      return true;
    });
    getPreference("es_import_data").setOnPreferenceClickListener(pref -> {
      Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/zip")
          .addCategory(Intent.CATEGORY_OPENABLE);
      intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
      try { importData.launch(intent); }
      catch (android.content.ActivityNotFoundException ignored) { archiveMessage(R.string.error_no_file_manager_app); }
      return true;
    });
    getPreference("es_export_settings").setOnPreferenceClickListener(pref -> {
      Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json")
          .addCategory(Intent.CATEGORY_OPENABLE);
      intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
      intent.putExtra(Intent.EXTRA_TITLE, "ExploreSense-settings.json");
      try { exportSettings.launch(intent); }
      catch (android.content.ActivityNotFoundException ignored) { archiveMessage(R.string.error_no_file_manager_app); }
      return true;
    });
    getPreference("es_import_settings").setOnPreferenceClickListener(pref -> {
      Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/json")
          .addCategory(Intent.CATEGORY_OPENABLE);
      intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
      try { importSettings.launch(intent); }
      catch (android.content.ActivityNotFoundException ignored) { archiveMessage(R.string.error_no_file_manager_app); }
      return true;
    });
    getPreference("es_cancel_settings_restore").setOnPreferenceClickListener(pref -> {
      SettingsArchive.cancel(requireContext());
      refreshArchiveControls();
      return true;
    });
    refreshArchiveControls();
  }

  @Override
  protected int getXmlResources()
  {
    return R.xml.prefs_data_management;
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);

    initStoragePrefCallbacks();
    initBackupPrefCallback();
    initCacheCleanup();
    initSettingsArchive();
    initAutoDownloadPrefsCallbacks();
  }

  private void initCacheCleanup()
  {
    Preference pref = getPreference("exploresense_clear_cache");
    String result = app.organicmaps.util.CacheMaintenance.lastResult(requireContext());
    if (app.organicmaps.util.CacheMaintenance.pending(requireContext()))
      pref.setSummary(R.string.es_cache_pending);
    else if ("ok".equals(result))
      pref.setSummary(R.string.es_cache_done);
    else if ("partial".equals(result))
      pref.setSummary(R.string.es_cache_partial);
    pref.setOnPreferenceClickListener(preference -> {
      new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
          .setTitle(R.string.es_cache_cleanup)
          .setMessage(R.string.es_cache_confirmation)
          .setNegativeButton(android.R.string.cancel, null)
          .setPositiveButton(android.R.string.ok, (dialog, which) -> {
            boolean saved = app.organicmaps.util.CacheMaintenance.schedule(requireContext());
            pref.setSummary(saved ? R.string.es_cache_pending : R.string.es_cache_partial);
          }).show();
      return true;
    });
  }

  private void initStoragePrefCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_storage));
    pref.setOnPreferenceClickListener(preference -> {
      if (app.organicmaps.sdk.downloader.MapManager.nativeIsDownloading())
      {
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.downloading_is_active)
            .setMessage(R.string.cant_change_this_setting)
            .setPositiveButton(R.string.ok, null)
            .show();
      }
      else
      {
        getSettingsActivity().stackFragment(StoragePathFragment.class, getString(R.string.maps_storage), null);
      }
      return true;
    });
  }

  private void initBackupPrefCallback()
  {
    final Preference pref = getPreference(getString(R.string.pref_backup));
    pref.setOnPreferenceClickListener(preference -> {
      getSettingsActivity().stackFragment(BackupSettingsFragment.class, getString(R.string.pref_backup_title), null);
      return true;
    });
  }

  private void initAutoDownloadPrefsCallbacks()
  {
    final TwoStatePreference pref = getPreference(getString(R.string.pref_autodownload));
    pref.setChecked(Config.isAutodownloadEnabled());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      final boolean value = (boolean) newValue;
      Config.setAutodownloadEnabled(value);
      if (value)
        OnmapDownloader.setAutodownloadLocked(false);
      return true;
    });
  }
}
