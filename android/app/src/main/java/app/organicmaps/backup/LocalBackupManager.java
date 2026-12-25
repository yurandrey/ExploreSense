package app.organicmaps.backup;

import static app.organicmaps.backup.BackupUtils.getBackupFolders;

import android.app.Activity;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.documentfile.provider.DocumentFile;
import app.organicmaps.sdk.bookmarks.data.BookmarkCategory;
import app.organicmaps.sdk.bookmarks.data.BookmarkManager;
import app.organicmaps.sdk.bookmarks.data.BookmarkSharingResult;
import app.organicmaps.sdk.util.concurrency.ThreadPool;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.io.File;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

public class LocalBackupManager implements BookmarkManager.BookmarksSharingListener
{
  public static final String TAG = LocalBackupManager.class.getSimpleName();

  private final Activity activity;
  private final String backupFolderPath;
  private final int maxBackups;
  private Listener listener;
  private byte[] settingsSnapshot;

  public LocalBackupManager(@NonNull Activity activity, @NonNull String backupFolderPath, int maxBackups)
  {
    this.activity = activity;
    this.backupFolderPath = backupFolderPath;
    this.maxBackups = maxBackups == 3 || maxBackups == 10 ? maxBackups : 10;
  }

  public void doBackup()
  {
    if (listener != null)
      listener.onBackupStarted();
    try { settingsSnapshot = SettingsArchive.snapshot(activity); }
    catch (Exception ex)
    {
      if (listener != null) listener.onBackupFailed(ErrorCode.FILE_ERROR);
      return;
    }
    if (!prepareBookmarkCategoriesForSharing() && listener != null)
      listener.onBackupFailed(ErrorCode.FILE_ERROR);
  }

  public void setListener(@NonNull Listener listener)
  {
    this.listener = listener;
  }

  @Override
  public void onPreparedFileForSharing(@NonNull BookmarkSharingResult result)
  {
    ThreadPool.getStorage().execute(() -> {
      ErrorCode errorCode = null;
      switch (result.getCode())
      {
      case BookmarkSharingResult.SUCCESS ->
      {
        if (!saveBackup(new File(result.getSharingPath())))
        {
          Logger.e(TAG, "Failed to save backup. See system log above");
          errorCode = ErrorCode.FILE_ERROR;
        }
        else
        {
          Logger.i(TAG, "Backup was created and saved successfully");
        }
      }
      case BookmarkSharingResult.EMPTY_CATEGORY ->
      {
        // A genuinely empty category set is handled before requesting native export.
        // Do not report a full backup if an expected nonempty native export unexpectedly fails.
        errorCode = ErrorCode.EMPTY_CATEGORY;
      }
      case BookmarkSharingResult.ARCHIVE_ERROR ->
      {
        errorCode = ErrorCode.ARCHIVE_ERROR;
        Logger.e(TAG, "Failed to create archive of bookmarks");
      }
      case BookmarkSharingResult.FILE_ERROR ->
      {
        errorCode = ErrorCode.FILE_ERROR;
        Logger.e(TAG, "Failed create file for archive");
      }
      default ->
      {
        errorCode = ErrorCode.UNSUPPORTED;
        Logger.e(TAG, "Failed to create backup. Unknown error");
      }
      }

      // Dedicated export files are temporary and no longer shared with other consumers.
      if (result.getCode() == BookmarkSharingResult.SUCCESS)
      {
        File exported = new File(result.getSharingPath());
        try
        {
          if (exported.getCanonicalPath().startsWith(activity.getCacheDir().getCanonicalPath() + File.separator))
            exported.delete();
        }
        catch (java.io.IOException ignored) {}
      }
      ErrorCode finalErrorCode = errorCode;
      UiThread.run(() -> {
        if (listener != null)
        {
          if (finalErrorCode == null)
            listener.onBackupFinished();
          else
            listener.onBackupFailed(finalErrorCode);
        }
      });
    });
  }

  private boolean saveBackup(File kmz)
  {
    boolean isSuccess = false;
    if (!BackupUtils.isLocalBackupFolder(backupFolderPath))
      return false;
    Uri folderUri = Uri.parse(backupFolderPath);
    File staged = null;
    try
    {
      staged = UserDataArchive.prepareExport(activity,settingsSnapshot,kmz);
      DocumentFile parentFolder = DocumentFile.fromTreeUri(activity, folderUri);
      if (parentFolder != null && parentFolder.canWrite())
      {
        LocalDateTime now = LocalDateTime.now();
        DocumentFile backupFolder = BackupUtils.createUniqueBackupFolder(parentFolder, now);
        if (backupFolder != null)
        {
          DocumentFile backupFile = backupFolder.createFile("application/zip", "backup.zip");
          if (backupFile != null)
          {
            LocalBackupDocuments.writeVerified(activity, backupFile.getUri(), staged);
            Logger.i(TAG, "Local user data backup saved and verified");
            isSuccess = true;
            if (!BackupUtils.markOwned(activity, backupFolder))
              Logger.w(TAG, "Backup saved, but excluded from automatic retention");
          }
        }
        else
        {
          Logger.e(TAG, "Failed to create backup folder");
        }
      }
      if (isSuccess && parentFolder != null)
        cleanOldBackups(parentFolder);
    }
    catch (Exception e)
    {
      Logger.e(TAG, "Failed to save backup", e);
    }
    finally
    {
      if (staged != null) staged.delete();
    }
    return isSuccess;
  }

  public void cleanOldBackups(DocumentFile parentDir)
  {
    DocumentFile[] backupFolders = getBackupFolders(activity, parentDir);
    if (backupFolders.length > maxBackups)
    {
      Arrays.sort(backupFolders, Comparator.comparing(DocumentFile::getName));
      for (int i = 0; i < backupFolders.length - maxBackups; i++)
      {
        if (!BackupUtils.deleteOwnedBackup(activity, backupFolders[i]))
          Logger.w(TAG, "Skipped old backup: ownership or deletion check failed");
      }
    }
  }

  private boolean prepareBookmarkCategoriesForSharing()
  {
    if (BookmarkManager.INSTANCE.isAsyncBookmarksLoadingInProgress()) return false;
    List<BookmarkCategory> categories = BookmarkManager.INSTANCE.getCategories();
    long[] nonempty = new long[categories.size()];
    int count = 0;
    for (BookmarkCategory category : categories)
      if (category.size() > 0) nonempty[count++] = category.getId();
    if (count == 0)
    {
      ThreadPool.getStorage().execute(() -> {
        boolean ok = saveBackup(null);
        UiThread.run(() -> {
          if (listener == null) return;
          if (ok) listener.onBackupFinished();
          else listener.onBackupFailed(ErrorCode.FILE_ERROR);
        });
      });
      return true;
    }
    return BookmarkManager.INSTANCE.prepareCategoriesForBackup(Arrays.copyOf(nonempty,count), this);
  }

  public interface Listener
  {
    void onBackupStarted();

    void onBackupFinished();

    void onBackupFailed(ErrorCode errorCode);
  }

  public enum ErrorCode
  {
    EMPTY_CATEGORY,
    ARCHIVE_ERROR,
    FILE_ERROR,
    UNSUPPORTED,
  }
}
