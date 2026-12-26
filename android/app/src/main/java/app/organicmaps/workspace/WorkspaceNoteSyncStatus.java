package app.organicmaps.workspace;

/** Advisory process-local result. No text, device data or note contents in logs.
 * A missing result is unknown, and a failure never authorizes data changes. */
public final class WorkspaceNoteSyncStatus
{
  public static final class Result
  {
    private final ActiveWorkspace binding;
    public final long conflicts;
    public final boolean failed, deferred;

    private Result(ActiveWorkspace binding, long conflicts, boolean failed, boolean deferred)
    {
      this.binding = binding;
      this.conflicts = conflicts;
      this.failed = failed;
      this.deferred = deferred;
    }
  }

  private static volatile Result last;
  private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());
  private static final java.util.Set<Runnable> listeners = new java.util.HashSet<>();

  /** UI-thread subscription; no note contents are exposed to observers. */
  public static void addListener(Runnable listener) { listeners.add(listener); }
  public static void removeListener(Runnable listener) { listeners.remove(listener); }

  private static void notifyListeners()
  {
    MAIN.post(() -> {
      for (Runnable listener : new java.util.ArrayList<>(listeners)) listener.run();
    });
  }
  private WorkspaceNoteSyncStatus() {}

  static void success(ActiveWorkspace binding, long conflicts)
  {
    last = new Result(binding, conflicts, false, false);
    notifyListeners();
  }

  static void failed(ActiveWorkspace binding)
  {
    Result previous = get(binding);
    last = new Result(binding, previous == null ? 0 : previous.conflicts, true, false);
    notifyListeners();
  }

  static void deferred(ActiveWorkspace binding)
  {
    Result previous = get(binding);
    last = new Result(binding, previous == null ? 0 : previous.conflicts, false, true);
    notifyListeners();
  }

  public static Result get(ActiveWorkspace binding)
  {
    Result result = last;
    return result != null && result.binding.equals(binding) ? result : null;
  }
}
