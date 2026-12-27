package app.organicmaps.workspace;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Additive attachment exchange scoped to exact acknowledged live notes.
 * Missing bytes do not imply deletion. Note history and attachment bytes
 * remain separate; no image is eligible merely because it exists locally. */
public final class WorkspaceImageSync
{
  private WorkspaceImageSync() {}
  public interface Store
  {
    /** Null only for confirmed absence; a damaged copy is an error. */
    byte[] read(String reference) throws IOException;
    void put(String reference,byte[] bytes) throws IOException;
  }
  @FunctionalInterface public interface Guard { void check() throws IOException; }
  public record Result(int uploaded,int downloaded,int missing,boolean more) {}

  public static Set<String> references(WorkspaceReplica.Snapshot snapshot,
      Map<UUID,String> acknowledged,List<WorkspaceNote> local) throws IOException
  {
    if(!snapshot.sharedComplete()) throw new IOException("Incomplete workspace");
    List<String> bodies=new ArrayList<>();
    Set<UUID> seen=new java.util.HashSet<>();
    for(WorkspaceNote note:local)
    {
      if(!seen.add(note.id)) throw new IOException("Duplicate local note");
      String base=acknowledged.get(note.id);
      if(base==null) continue;
      WorkspaceHistory history=snapshot.history(note.id,WorkspaceNote.KIND);
      if(history.state()!=WorkspaceHistory.State.LIVE || !history.headIds().equals(Set.of(base))) continue;
      WorkspaceRevision head=history.heads().get(0);
      if(Arrays.equals(note.encode(),head.payload())) bodies.add(note.text);
    }
    return MarkdownAttachmentArchive.references(bodies);
  }

  private static void verify(String ref,byte[] data) throws IOException
  {
    if(data!=null && !ref.equals(MarkdownImageStore.reference(data)))
      throw new IOException("Image content mismatch");
  }

  /** Scan the exact scoped inventory, but limit new writes per pass.
   * Each pass reports missing bytes separately from an interrupted operation. */
  public static Result reconcile(Set<String> refs,Store local,Store shared,Guard guard,int limit)
      throws IOException
  {
    if(refs.size()>1024 || limit<1 || limit>1024) throw new IOException("Image sync limit");
    int uploaded=0,downloaded=0,missing=0;
    boolean more=false;
    for(String ref:new java.util.TreeSet<>(refs))
    {
      guard.check();
      if(!MarkdownImageStore.validReference(ref)) throw new IOException("Invalid image reference");
      byte[] a=local.read(ref),b=shared.read(ref);
      verify(ref,a); verify(ref,b);
      if(a==null && b==null) { missing++; continue; }
      if(a!=null && b!=null)
      {
        if(!Arrays.equals(a,b)) throw new IOException("Image collision");
        continue;
      }
      if(uploaded+downloaded>=limit) { more=true; continue; }
      guard.check();
      Store target=a==null?local:shared;
      byte[] data=a==null?b:a;
      // The store must never overwrite any existing bytes.
      target.put(ref,data);
      guard.check();
      if(!Arrays.equals(data,target.read(ref))) throw new IOException("Image transfer not verified");
      if(a==null) downloaded++; else uploaded++;
    }
    return new Result(uploaded,downloaded,missing,more);
  }
}
