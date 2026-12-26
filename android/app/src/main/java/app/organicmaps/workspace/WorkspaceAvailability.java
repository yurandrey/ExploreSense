package app.organicmaps.workspace;

import android.content.Context;
import androidx.annotation.UiThread;
import app.organicmaps.sdk.util.concurrency.ThreadPool;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Capture only coarse states of resources already in the shared inventory.
 * JNI on UI thread, folder I/O on the inherited storage executor. */
@UiThread
public final class WorkspaceAvailability
{
  private WorkspaceAvailability() {}

  public static void publish(Context context, WorkspaceSession session)
  {
    if (!session.inventory.complete()) return;
    boolean registered = false;
    for (WorkspaceDeviceRecord.Entry device : session.devices)
      if (device.id.equals(session.device.id()) && device.state == WorkspaceHistory.State.LIVE)
        registered = true;
    if (!registered) return;
    Map<UUID, AvailabilityReport.State> states = new TreeMap<>();
    for (ResourceInventory.Entry entry : session.inventory.entries())
    {
      switch (MapResourceAdapter.state(entry.key))
      {
        case INSTALLED: case OUTDATED:
          states.put(entry.key.id(), AvailabilityReport.State.AVAILABLE);
          break;
        case QUEUED: case ACTIVE: case APPLYING:
          states.put(entry.key.id(), AvailabilityReport.State.PENDING);
          break;
        case MISSING: case FAILED:
          states.put(entry.key.id(), AvailabilityReport.State.UNAVAILABLE);
          break;
        default: break;
      }
    }
    AvailabilityReport report = new AvailabilityReport(session.binding.id, session.device.id(),
        System.currentTimeMillis(), states);
    Context app = context.getApplicationContext();
    ThreadPool.getStorage().execute(() -> {
      try { session.binding.open(app).publishAvailability(report); }
      catch (Exception ignored) {}
    });
  }
}
