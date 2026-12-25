package app.organicmaps.backup;

import static app.organicmaps.sdk.util.StorageUtils.isFolderWritable;
import static app.organicmaps.sdk.util.Utils.dimen;
import static app.organicmaps.settings.BackupSettingsFragment.MAX_BACKUPS_DEFAULT_COUNT;
import static app.organicmaps.settings.BackupSettingsFragment.MAX_BACKUPS_KEY;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.AbsoluteSizeSpan;
import androidx.annotation.NonNull;
import androidx.documentfile.provider.DocumentFile;
import app.organicmaps.R;
import app.organicmaps.sdk.util.log.Logger;
import java.time.LocalDateTime;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class BackupUtils
{
  private static final String BACKUP_PREFIX = "exploresense_backup_";
  private static final String OWNER_FILE = "exploresense-owner.txt";
  private static final byte[] OWNER_CONTENT = "ExploreSense bookmark backup v1\n".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] OWNER_CONTENT_V2 = "ExploreSense user data backup v2\n".getBytes(StandardCharsets.US_ASCII);
  private static final String BACKUP_EXTENSION = ".kmz";
  private static final DateTimeFormatter DATE_FORMATTER =
      DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").withLocale(Locale.US);
  private static final String TAG = BackupUtils.class.getSimpleName();

  public static CharSequence formatReadableFolderPath(Context context, @NonNull Uri uri)
  {
    if ("com.android.providers.downloads.documents".equals(uri.getAuthority()))
      return context.getString(R.string.es_backup_downloads);
    String docId = DocumentsContract.getTreeDocumentId(uri);
    String volumeId;
    String subPath = "";

    int colonIndex = docId.indexOf(':');
    if (colonIndex >= 0)
    {
      volumeId = docId.substring(0, colonIndex);
      subPath = docId.substring(colonIndex + 1);
    }
    else
    {
      volumeId = docId;
    }

    String volumeName;
    if ("primary".equalsIgnoreCase(volumeId))
      volumeName = context.getString(app.organicmaps.sdk.R.string.maps_storage_shared);
    else
      volumeName = context.getString(app.organicmaps.sdk.R.string.maps_storage_removable);

    SpannableStringBuilder sb = new SpannableStringBuilder();
    sb.append(volumeName + ": \n", new AbsoluteSizeSpan(dimen(context, R.dimen.text_size_body_3)),
              Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    sb.append("/" + subPath, new AbsoluteSizeSpan(dimen(context, R.dimen.text_size_body_4)),
              Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    return sb;
  }

  public static int getMaxBackups(SharedPreferences prefs)
  {
    String rawValue = prefs.getString(MAX_BACKUPS_KEY, String.valueOf(MAX_BACKUPS_DEFAULT_COUNT));
    try
    {
      int count = Integer.parseInt(rawValue);
      return count == 3 || count == 10 ? count : MAX_BACKUPS_DEFAULT_COUNT;
    }
    catch (NumberFormatException e)
    {
      Logger.e(
          TAG,
          "Failed to parse max backups count, raw value: " + rawValue + " set to default: " + MAX_BACKUPS_DEFAULT_COUNT,
          e);
      prefs.edit().putString(MAX_BACKUPS_KEY, String.valueOf(MAX_BACKUPS_DEFAULT_COUNT)).apply();
      return MAX_BACKUPS_DEFAULT_COUNT;
    }
  }

  public static DocumentFile createUniqueBackupFolder(@NonNull DocumentFile parentDir, LocalDateTime backupTime)
  {
    String folderName = BACKUP_PREFIX + backupTime.format(DATE_FORMATTER) + "_" +
        UUID.randomUUID().toString().substring(0, 8);
    return parentDir.createDirectory(folderName);
  }

  public static String getBackupName(LocalDateTime backupTime)
  {
    String formattedBackupTime = backupTime.format(DATE_FORMATTER);
    return BACKUP_PREFIX + formattedBackupTime + BACKUP_EXTENSION;
  }

  /** Mark only a successfully written archive. Legacy folders have no marker. */
  public static boolean markOwned(Context context, DocumentFile folder)
  {
    DocumentFile marker = folder.createFile("text/plain", OWNER_FILE);
    if (marker == null) return false;
    try (OutputStream out = context.getContentResolver().openOutputStream(marker.getUri(), "wt"))
    {
      if (out == null) return false;
      out.write(OWNER_CONTENT_V2);
      out.flush();
      return true;
    }
    catch (IOException | RuntimeException ignored) { return false; }
  }

  private static final class OwnedBackup
  {
    final DocumentFile archive, marker;
    OwnedBackup(DocumentFile archive,DocumentFile marker) { this.archive = archive; this.marker = marker; }
  }

  private static OwnedBackup ownedBackup(Context context, DocumentFile folder)
  {
    String name = folder.getName();
    if (!folder.isDirectory() || name == null ||
        !name.matches("exploresense_backup_[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{2}-[0-9]{2}-[0-9]{2}_[0-9a-f]{8}"))
      return null;
    DocumentFile[] children = folder.listFiles();
    if (children.length != 2) return null;
    DocumentFile marker = null;
    DocumentFile archive = null;
    for (DocumentFile child : children)
    {
      if (!child.isFile()) return null;
      String childName = child.getName();
      if (OWNER_FILE.equals(childName)) marker = child;
      else if ("bookmarks.kmz".equals(childName) || "backup.zip".equals(childName)) archive = child;
      else return null;
    }
    if (marker == null || archive == null || archive.length() <= 0) return null;
    try (InputStream in = context.getContentResolver().openInputStream(marker.getUri()))
    {
      if (in == null) return null;
      byte[] expectedOwner = "backup.zip".equals(archive.getName()) ? OWNER_CONTENT_V2 : OWNER_CONTENT;
      for (byte expected : expectedOwner)
        if (in.read() != (expected & 0xFF)) return null;
      return in.read() == -1 ? new OwnedBackup(archive,marker) : null;
    }
    catch (IOException | RuntimeException ignored) { return null; }
  }

  /** No recursive deletion: only the two exact owned files can be removed. */
  public static boolean deleteOwnedBackup(Context context, DocumentFile folder)
  {
    OwnedBackup owned = ownedBackup(context,folder);
    if (owned == null || !owned.archive.delete()) return false;
    if (!owned.marker.delete()) return false;
    // Do not call recursive deletion even if a provider has added other files.
    // Leave the empty folder rather than risk a concurrent external write.
    return true;
  }

  public static DocumentFile[] getBackupFolders(Context context, DocumentFile parentDir)
  {
    List<DocumentFile> backupFolders = new ArrayList<>();
    for (DocumentFile file : parentDir.listFiles())
    {
      if (ownedBackup(context, file) != null)
        backupFolders.add(file);
    }
    return backupFolders.toArray(new DocumentFile[0]);
  }

  /** Only the system local-storage document provider, never a cloud provider. */
  public static boolean isLocalBackupFolder(String path)
  {
    if (TextUtils.isEmpty(path)) return false;
    Uri uri = Uri.parse(path);
    if (!LocalBackupDocuments.isLocal(uri)) return false;
    try { return !TextUtils.isEmpty(DocumentsContract.getTreeDocumentId(uri)); }
    catch (IllegalArgumentException ignored) { return false; }
  }

  public static boolean isBackupFolderAvailable(Context context, String storedFolderPath)
  {
    return isLocalBackupFolder(storedFolderPath) && isFolderWritable(context, storedFolderPath);
  }
}
