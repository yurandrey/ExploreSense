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
import app.organicmaps.backup.LocalBackupDocuments;
import app.organicmaps.backup.UserDataArchive;
import app.organicmaps.sdk.bookmarks.data.BookmarkCategory;
import app.organicmaps.sdk.bookmarks.data.BookmarkManager;
import app.organicmaps.sdk.bookmarks.data.BookmarkSharingResult;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import app.organicmaps.sdk.util.concurrency.ThreadPool;
import java.io.FileOutputStream;
import java.io.IOException;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import app.organicmaps.R;

@Keep
public class DataManagementSettingsFragment extends BaseXmlSettingsFragment
{
  private boolean archiveBusy;
  @Nullable private File preparedExport;
  private boolean preparedData;
  private final ActivityResultLauncher<Intent> exportData = registerForActivityResult(
      new ActivityResultContracts.StartActivityForResult(), result -> finishExportSelection(result, true));
  private final ActivityResultLauncher<Intent> exportSettings = registerForActivityResult(
      new ActivityResultContracts.StartActivityForResult(), result -> finishExportSelection(result, false));

  @Override
  public void onCreate(@Nullable Bundle savedInstanceState)
  {
    super.onCreate(savedInstanceState);
    if (savedInstanceState != null)
    {
      String name = savedInstanceState.getString("es_prepared_export");
      if (name != null && name.matches("es-export-[A-Za-z0-9_-]+[.](zip|json)"))
      {
        File candidate = new File(requireContext().getCacheDir(), name);
        try
        {
          if (candidate.isFile() && candidate.length() > 0 &&
              candidate.getCanonicalFile().equals(new File(requireContext().getCacheDir().getCanonicalFile(), name)))
          {
            preparedExport = candidate;
            preparedData = name.endsWith(".zip");
            archiveBusy = true;
          }
        }
        catch (IOException ignored) {}
      }
    }
  }

  @Override
  public void onSaveInstanceState(@NonNull Bundle outState)
  {
    super.onSaveInstanceState(outState);
    if (preparedExport != null)
      outState.putString("es_prepared_export", preparedExport.getName());
  }

  private void prepareDataExport()
  {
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
        prepareDataFile(context, settings, null);
        return;
      }
      long[] categories = new long[ids.size()];
      for (int n = 0; n < categories.length; ++n) categories[n] = ids.get(n);
      if (!manager.prepareCategoriesForBackup(categories, backup -> {
        if (backup.getCode() != BookmarkSharingResult.SUCCESS)
        {
          finishArchiveTask(R.string.es_backup_prepare_failed);
          return;
        }
        prepareDataFile(context, settings, new File(backup.getSharingPath()));
      }))
        finishArchiveTask(R.string.es_data_archive_busy);
    }
    catch (Exception ignored) { finishArchiveTask(R.string.es_backup_prepare_failed); }
  }

  private void prepareSettingsExport()
  {
    File file = null;
    try
    {
      byte[] snapshot = SettingsArchive.snapshot(requireContext());
      file = File.createTempFile("es-export-", ".json", requireContext().getCacheDir());
      try (FileOutputStream out = new FileOutputStream(file)) { out.write(snapshot); }
      if (file.length() != snapshot.length || snapshot.length == 0)
        throw new IOException("Settings staging failed");
      archiveBusy = true;
      refreshArchiveControls();
      launchPreparedExport(file, false);
    }
    catch (Exception ignored)
    {
      if (file != null) file.delete();
      finishArchiveTask(R.string.es_backup_prepare_failed);
    }
  }

  private void prepareDataFile(Context context, byte[] settings, @Nullable File kmz)
  {
    ThreadPool.getStorage().execute(() -> {
      File file = null;
      try { file = UserDataArchive.prepareExport(context, settings, kmz); }
      catch (Exception ignored) {}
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
      final File ready = file;
      app.organicmaps.sdk.util.concurrency.UiThread.run(() -> {
        if (ready == null) { finishArchiveTask(R.string.es_backup_prepare_failed); return; }
        if (!isAdded() || getView() == null || !isResumed())
        {
          ready.delete();
          archiveBusy = false;
          return;
        }
        launchPreparedExport(ready, true);
      });
    });
  }

  private void launchPreparedExport(File file, boolean data)
  {
    preparedExport = file;
    preparedData = data;
    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
        .setType(data ? "application/zip" : "application/json").addCategory(Intent.CATEGORY_OPENABLE);
    intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
    intent.putExtra(Intent.EXTRA_TITLE, data ? "ExploreSense-backup.zip" : "ExploreSense-settings.json");
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    try
    {
      (data ? exportData : exportSettings).launch(intent);
    }
    catch (android.content.ActivityNotFoundException | IllegalStateException ignored)
    {
      preparedExport = null;
      file.delete();
      finishArchiveTask(R.string.error_no_file_manager_app);
    }
  }

  private void finishExportSelection(androidx.activity.result.ActivityResult result, boolean data)
  {
    File file = preparedExport;
    boolean correctType = preparedData == data;
    preparedExport = null;
    if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null)
    {
      if (file != null) file.delete();
      archiveBusy = false;
      if (isAdded() && getView() != null) refreshArchiveControls();
      return;
    }
    Uri uri = result.getData().getData();
    if (!isAdded() || file == null || !correctType || !file.isFile())
    {
      if (file != null) file.delete();
      finishArchiveTask(R.string.es_backup_prepare_failed);
      return;
    }
    if (!SettingsArchive.isLocalDocument(uri))
    {
      file.delete();
      finishArchiveTask(R.string.es_backup_local_only);
      return;
    }
    Context context = requireContext().getApplicationContext();
    ThreadPool.getStorage().execute(() -> {
      boolean ok = false;
      try { LocalBackupDocuments.writeVerified(context, uri, file); ok = true; }
      catch (Exception ignored) {}
      finally { file.delete(); }
      finishArchiveTask(ok ? (data ? R.string.es_data_export_ok : R.string.es_settings_export_ok) :
          R.string.es_backup_write_failed);
    });
  }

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
                  UserDataArchive.RestoreResult restored = UserDataArchive.prepareRestore(context, uri);
                  File kmz = restored.kmz;
                  app.organicmaps.sdk.util.concurrency.UiThread.run(() -> {
                    if (kmz != null)
                    {
                      try { BookmarkManager.INSTANCE.loadBookmarksFile(kmz.getAbsolutePath(), true); }
                      catch (RuntimeException ignored)
                      {
                        kmz.delete();
                        finishArchiveTask(restored.notesIncluded ? R.string.es_data_restore_notes_kmz_failed :
                            restored.routesIncluded ? R.string.es_data_restore_routes_kmz_failed :
                            R.string.es_data_restore_partial);
                        return;
                      }
                    }
                    finishArchiveTask(restored.notesIncluded ?
                        (kmz == null ? R.string.es_data_restore_notes_ok : R.string.es_data_restore_notes_queued) :
                        restored.routesIncluded ?
                        (kmz == null ? R.string.es_data_restore_routes_ok : R.string.es_data_restore_routes_queued) :
                        (kmz == null ? R.string.es_settings_restore_pending : R.string.es_data_restore_queued));
                  });
                }
                catch (UserDataArchive.PartialRestoreException ignored)
                {
                  finishArchiveTask(R.string.es_data_restore_merge_failed);
                }
                catch (Exception ignored) { finishArchiveTask(R.string.es_settings_archive_failed); }
              });
            }).show();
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
      prepareDataExport();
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
      prepareSettingsExport();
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

    initBackupPrefCallback();
    initSettingsArchive();
  }

  private void initBackupPrefCallback()
  {
    final Preference pref = getPreference(getString(R.string.pref_backup));
    pref.setOnPreferenceClickListener(preference -> {
      getSettingsActivity().stackFragment(BackupSettingsFragment.class, getString(R.string.es_periodic_backup_title), null);
      return true;
    });
  }

}
