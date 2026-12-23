package app.organicmaps.crashhandler;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.PersistableBundle;
import android.widget.Toast;
import androidx.annotation.NonNull;
import app.organicmaps.BuildConfig;
import app.organicmaps.R;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;

/** Copies local diagnostics on explicit user action; never opens a network or share intent. */
public final class CrashReportClipboard
{
  private static final int MAX_REPORT_CHARS = 96000;

  private CrashReportClipboard() {}

  @NonNull
  public static File[] findReports(@NonNull Context context)
  {
    File[] files = new File(CrashHandlerUtils.getReportDir(context)).listFiles(
        file -> file.isFile() && file.getName().matches("crash_\\d+_\\d+_(java|native)\\.txt"));
    if (files == null)
      return new File[0];
    Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
    return files;
  }

  public static void copyReports(@NonNull Context context)
  {
    File[] files = findReports(context);
    if (files.length == 0)
    {
      Toast.makeText(context, R.string.es_no_crash_report, Toast.LENGTH_SHORT).show();
      return;
    }
    StringBuilder report = new StringBuilder("ExploreSense ").append(BuildConfig.VERSION_NAME).append('\n');
    boolean readAny = false;
    boolean truncated = false;
    char[] buffer = new char[4096];
    for (File file : files)
    {
      if (report.length() >= MAX_REPORT_CHARS)
      {
        truncated = true;
        break;
      }
      try (BufferedReader reader = new BufferedReader(
          new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)))
      {
        report.append("\n--- ").append(file.getName()).append(" ---\n");
        readAny = true;
        int n;
        while (report.length() < MAX_REPORT_CHARS &&
               (n = reader.read(buffer, 0, Math.min(buffer.length, MAX_REPORT_CHARS - report.length()))) != -1)
          report.append(buffer, 0, n);
        if (report.length() >= MAX_REPORT_CHARS && reader.read() != -1)
          truncated = true;
      }
      catch (IOException e)
      {
        report.append("\n[Could not read local report]\n");
      }
    }
    if (!readAny)
    {
      Toast.makeText(context, R.string.es_no_crash_report, Toast.LENGTH_SHORT).show();
      return;
    }
    if (truncated)
      report.append("\n[Report truncated to fit clipboard]\n");
    copyText(context, report.toString());
  }

  public static void copyText(@NonNull Context context, @NonNull String text)
  {
    ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
    if (clipboard == null)
    {
      Toast.makeText(context, R.string.es_no_crash_report, Toast.LENGTH_SHORT).show();
      return;
    }
    if (text.length() > MAX_REPORT_CHARS)
      text = text.substring(0, MAX_REPORT_CHARS) + "\n[Report truncated to fit clipboard]\n";
    ClipData clip = ClipData.newPlainText("ExploreSense diagnostics", text);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
    {
      PersistableBundle extras = new PersistableBundle();
      // The platform uses this flag to suppress sensitive clipboard previews on supported devices.
      extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
      clip.getDescription().setExtras(extras);
    }
    try
    {
      clipboard.setPrimaryClip(clip);
      Toast.makeText(context, R.string.es_report_copied, Toast.LENGTH_SHORT).show();
    }
    catch (RuntimeException e)
    {
      Toast.makeText(context, R.string.es_copy_report_failed, Toast.LENGTH_SHORT).show();
    }
  }
}
