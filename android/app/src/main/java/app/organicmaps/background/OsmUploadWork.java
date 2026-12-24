package app.organicmaps.background;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/** Legacy WorkManager name retained so previously queued uploads cannot run. */
public final class OsmUploadWork extends Worker
{
  public OsmUploadWork(@NonNull Context context, @NonNull WorkerParameters parameters)
  {
    super(context, parameters);
  }

  public static void startActionUploadOsmChanges(@NonNull Context ignored) {}

  @NonNull
  @Override
  public Result doWork() { return Result.success(); }
}
