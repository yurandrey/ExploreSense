package app.organicmaps.workspace;

/** Advisory process-local result. No text, device data or note contents in logs.
 * A missing result is unknown, and a failure never authorizes data changes. */
public final class WorkspaceNoteSyncStatus
{
  public static final class Result
  {
    private final ActiveWorkspace binding;
    public final long conflicts;
    public final boolean failed;

    private Result(ActiveWorkspace binding, long conflicts, boolean failed)
    {
      this.binding = binding;
      this.conflicts = conflicts;
      this.failed = failed;
    }
  }

  private static volatile Result last;
  private WorkspaceNoteSyncStatus() {}

  static void success(ActiveWorkspace binding, long conflicts)
  {
    last = new Result(binding, conflicts, false);
  }

  static void failed(ActiveWorkspace binding)
  {
    Result previous = get(binding);
    last = new Result(binding, previous == null ? 0 : previous.conflicts, true);
  }

  public static Result get(ActiveWorkspace binding)
  {
    Result result = last;
    return result != null && result.binding.equals(binding) ? result : null;
  }
}
