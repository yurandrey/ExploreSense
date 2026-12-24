package app.organicmaps.backup;

import static app.organicmaps.backup.BackupUtils.getBackupFolders;
import static app.organicmaps.sdk.util.StorageUtils.copyFileToDocumentFile;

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
    ThreadPool.getWorker().execute(() -> {
      ErrorCode errorCode = null;
      switch (result.getCode())
      {
      case BookmarkSharingResult.SUCCESS ->
      {
        if (!saveBackup(result))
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
        errorCode = ErrorCode.EMPTY_CATEGORY;
        Logger.e(TAG, "Failed to create backup. Category is empty");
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

  private boolean saveBackup(@NonNull BookmarkSharingResult result)
  {
    boolean isSuccess = false;
    if (!BackupUtils.isLocalBackupFolder(backupFolderPath))
      return false;
    Uri folderUri = Uri.parse(backupFolderPath);
    try
    {
      DocumentFile parentFolder = DocumentFile.fromTreeUri(activity, folderUri);
      if (parentFolder != null && parentFolder.canWrite())
      {
        LocalDateTime now = LocalDateTime.now();
        DocumentFile backupFolder = BackupUtils.createUniqueBackupFolder(parentFolder, now);
        if (backupFolder != null)
        {
          DocumentFile backupFile = backupFolder.createFile(result.getMimeType(), "bookmarks.kmz");
          if (backupFile != null && copyFileToDocumentFile(activity, new File(result.getSharingPath()), backupFile))
          {
            Logger.i(TAG, "Local bookmark backup saved");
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
    long[] categoryIds = new long[categories.size()];
    for (int i = 0; i < categories.size(); i++)
      categoryIds[i] = categories.get(i).getId();
    return BookmarkManager.INSTANCE.prepareCategoriesForBackup(categoryIds, this);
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
