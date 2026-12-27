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

  public static final class ImageResult
  {
    private final ActiveWorkspace binding;
    public final WorkspaceImageSync.Result batch;
    public final boolean failed;
    private ImageResult(ActiveWorkspace binding,WorkspaceImageSync.Result batch,boolean failed)
    { this.binding=binding; this.batch=batch; this.failed=failed; }
  }

  private static volatile ImageResult images;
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

  static void imagesSucceeded(ActiveWorkspace binding,WorkspaceImageSync.Result batch)
  {
    images=new ImageResult(binding,batch,false);
    notifyListeners();
  }

  static void imagesFailed(ActiveWorkspace binding)
  {
    ImageResult previous=getImages(binding);
    images=new ImageResult(binding,previous==null?null:previous.batch,true);
    notifyListeners();
  }

  public static ImageResult getImages(ActiveWorkspace binding)
  {
    ImageResult result=images;
    return result!=null && result.binding.equals(binding)?result:null;
  }

  public static Result get(ActiveWorkspace binding)
  {
    Result result = last;
    return result != null && result.binding.equals(binding) ? result : null;
  }
}
