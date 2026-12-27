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
  @FunctionalInterface public interface ReferenceGuard { void check(String reference) throws IOException; }
  public record Result(int uploaded,int downloaded,int missing,int inspected,String cursor,boolean more) {}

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

  /** Bounded batch in sorted order. The cursor is advisory, never a durable
   * acknowledgement; the next complete cycle checks earlier references again. */
  public static Result reconcile(Set<String> refs,Store local,Store shared,Guard guard,
      String cursor,int limit) throws IOException
  {
    return reconcile(refs,local,shared,guard,ref->{},cursor,limit);
  }

  /** Revalidate the individual reference immediately before a transfer.
   * The original batch scope never expands during reconciliation. */
  public static Result reconcile(Set<String> refs,Store local,Store shared,Guard guard,
      ReferenceGuard authorization,String cursor,int limit) throws IOException
  {
    if(refs.size()>1024 || limit<1 || limit>16 ||
        (cursor!=null && !MarkdownImageStore.validReference(cursor)))
      throw new IOException("Image sync limit");
    for(String ref:refs)
      if(!MarkdownImageStore.validReference(ref)) throw new IOException("Invalid image reference");
    int uploaded=0,downloaded=0,missing=0,inspected=0;
    boolean more=false;
    String last=cursor;
    var ordered=new java.util.TreeSet<>(refs);
    if(cursor!=null) ordered=new java.util.TreeSet<>(ordered.tailSet(cursor,false));
    for(String ref:ordered)
    {
      if(inspected>=limit) { more=true; break; }
      guard.check();
      if(!MarkdownImageStore.validReference(ref)) throw new IOException("Invalid image reference");
      byte[] a=local.read(ref),b=shared.read(ref);
      verify(ref,a); verify(ref,b);
      inspected++;
      last=ref;
      if(a==null && b==null) { missing++; continue; }
      if(a!=null && b!=null)
      {
        if(!Arrays.equals(a,b)) throw new IOException("Image collision");
        continue;
      }
      guard.check();
      Store target=a==null?local:shared;
      byte[] data=a==null?b:a;
      // The store must never overwrite any existing bytes.
      authorization.check(ref);
      guard.check();
      target.put(ref,data);
      guard.check();
      if(!Arrays.equals(data,target.read(ref))) throw new IOException("Image transfer not verified");
      if(a==null) downloaded++; else uploaded++;
    }
    guard.check();
    return new Result(uploaded,downloaded,missing,inspected,more?last:null,more);
  }
}
