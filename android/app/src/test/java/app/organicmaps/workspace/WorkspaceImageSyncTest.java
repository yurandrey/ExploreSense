package app.organicmaps.workspace;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

public final class WorkspaceImageSyncTest
{
  private static final UUID A=new UUID(0,1),B=new UUID(0,2),N=new UUID(0,3);
  private static final class Records implements RevisionStore
  {
    final Map<String,WorkspaceRevision> records=new HashMap<>();
    public void publish(WorkspaceRevision revision) { records.putIfAbsent(revision.id(),revision); }
    public WorkspaceRevision read(String id) throws IOException
    {
      var record=records.get(id);
      if(record==null) throw new IOException("Missing revision");
      return record;
    }
    public List<String> listIds() { return new ArrayList<>(records.keySet()); }
  }

  private static final class Images implements WorkspaceImageSync.Store
  {
    final Map<String,byte[]> data=new HashMap<>();
    int writes;
    public byte[] read(String ref) { return data.get(ref); }
    public void put(String ref,byte[] bytes) throws IOException
    {
      if(data.containsKey(ref)) throw new IOException("Overwrite attempted");
      data.put(ref,bytes.clone()); writes++;
    }
    String add(int n) throws IOException
    {
      byte[] bytes=png(n);
      String ref=MarkdownImageStore.reference(bytes);
      data.put(ref,bytes);
      return ref;
    }
  }

  private static byte[] png(int n)
  { return new byte[]{(byte)137,80,78,71,13,10,26,10,(byte)n,2,3}; }

  private static WorkspaceNote note(String text) { return new WorkspaceNote(N,"Trip","Title",text); }
  private static WorkspaceRevision live(WorkspaceNote note,UUID author,Set<String> parents)
  { return new WorkspaceRevision(note.id,author,WorkspaceNote.KIND,parents,false,note.encode()); }

  @Test public void onlyExactAcknowledgedCurrentNotesAuthorizeReferences() throws Exception
  {
    var replica=new WorkspaceReplica(new Records(),new Records());
    String ref=MarkdownImageStore.reference(png(1));
    var note=note("![]("+ref+")");
    var root=live(note,A,Set.of());
    replica.publish(root);
    var snapshot=replica.refresh();
    assertEquals(Set.of(ref),WorkspaceImageSync.references(snapshot,Map.of(N,root.id()),List.of(note)));
    assertTrue(WorkspaceImageSync.references(snapshot,Map.of(),List.of(note)).isEmpty());
    assertTrue(WorkspaceImageSync.references(snapshot,Map.of(N,root.id()),List.of(note("changed"))).isEmpty());
    assertTrue(WorkspaceImageSync.references(snapshot,Map.of(N,root.id()),List.of()).isEmpty());
    var edit=live(note("new"),A,Set.of(root.id()));
    replica.publish(edit);
    assertTrue(WorkspaceImageSync.references(replica.refresh(),Map.of(N,root.id()),List.of(note)).isEmpty());
    replica.publish(live(note("fork"),B,Set.of(root.id())));
    assertTrue(WorkspaceImageSync.references(replica.refresh(),Map.of(N,edit.id()),List.of(note("new"))).isEmpty());
  }

  @Test public void incompleteSharedHistoryCannotAuthorizeTransfer() throws Exception
  {
    var known=new Records();
    var replica=new WorkspaceReplica(known,new Records());
    var note=note("![]("+MarkdownImageStore.reference(png(1))+")");
    var root=live(note,A,Set.of());
    known.publish(root);
    try { WorkspaceImageSync.references(replica.refresh(),Map.of(N,root.id()),List.of(note)); fail(); }
    catch(IOException expected) {}
  }

  @Test public void transfersBothWaysWithoutCopyingOrphanOrDeletingMissing() throws Exception
  {
    var a=new Images(); var b=new Images();
    String sent=a.add(1),received=b.add(2),both=a.add(3),orphan=a.add(4);
    b.add(3);
    String missing=MarkdownImageStore.reference(png(5));
    var refs=Set.of(sent,received,both,missing);
    var result=WorkspaceImageSync.reconcile(refs,a,b,()->{},null,8);
    assertEquals(1,result.uploaded()); assertEquals(1,result.downloaded());
    assertEquals(1,result.missing()); assertEquals(4,result.inspected());
    assertFalse(result.more()); assertNull(result.cursor());
    assertArrayEquals(png(1),b.read(sent));
    assertArrayEquals(png(2),a.read(received));
    assertNull(b.read(orphan)); assertNotNull(a.read(orphan));
    var again=WorkspaceImageSync.reconcile(refs,a,b,()->{},null,8);
    assertEquals(0,again.uploaded()+again.downloaded()); assertEquals(1,again.missing());
    assertEquals(1,a.writes); assertEquals(1,b.writes);
  }

  @Test public void boundedBatchesAdvancePastMissingAndAlreadyPresentImages() throws Exception
  {
    var a=new Images(); var b=new Images();
    String one=MarkdownImageStore.reference(png(1)),two=a.add(2),three=a.add(3);
    var refs=Set.of(one,two,three);
    var first=WorkspaceImageSync.reconcile(refs,a,b,()->{},null,1);
    assertEquals(1,first.inspected()); assertTrue(first.more()); assertNotNull(first.cursor());
    var second=WorkspaceImageSync.reconcile(refs,a,b,()->{},first.cursor(),1);
    assertEquals(1,second.inspected()); assertTrue(second.more());
    assertTrue(second.cursor().compareTo(first.cursor())>0);
    var last=WorkspaceImageSync.reconcile(refs,a,b,()->{},second.cursor(),1);
    assertFalse(last.more()); assertNull(last.cursor());
    assertEquals(2,first.uploaded()+second.uploaded()+last.uploaded());
    assertEquals(1,first.missing()+second.missing()+last.missing());
  }

  @Test public void corruptionAndBindingChangeDoNotAuthorizeWrites() throws Exception
  {
    var a=new Images(); var b=new Images();
    String ref=a.add(1);
    b.data.put(ref,png(2));
    try { WorkspaceImageSync.reconcile(Set.of(ref),a,b,()->{},null,8); fail(); }
    catch(IOException expected) {}
    assertEquals(0,a.writes+b.writes);
    assertArrayEquals(png(2),b.read(ref));
    b.data.clear();
    int[] calls={0};
    try
    {
      WorkspaceImageSync.reconcile(Set.of(ref),a,b,()->{
        if(++calls[0]>=2) throw new IOException("Binding changed");
      },null,8);
      fail();
    }
    catch(IOException expected) {}
    assertEquals(0,a.writes+b.writes);
  }

  @Test public void invalidReferencesAndUnverifiedPublicationAreRejected() throws Exception
  {
    var a=new Images(); var b=new Images();
    String ref=a.add(1);
    try { WorkspaceImageSync.reconcile(Set.of(ref,"../bad"),a,b,()->{},null,8); fail(); }
    catch(IOException expected) {}
    assertEquals(0,b.writes);
    WorkspaceImageSync.Store broken=new WorkspaceImageSync.Store()
    {
      public byte[] read(String key) { return null; }
      public void put(String key,byte[] data) {}
    };
    try { WorkspaceImageSync.reconcile(Set.of(ref),a,broken,()->{},null,8); fail(); }
    catch(IOException expected) {}
    assertNotNull(a.read(ref));
  }
  @Test public void changedSharedNoteRevokesTransferAfterInitialPlanning() throws Exception
  {
    var replica=new WorkspaceReplica(new Records(),new Records());
    var a=new Images(); var b=new Images();
    String ref=a.add(1);
    var original=note("![]("+ref+")");
    var root=live(original,A,Set.of());
    replica.publish(root);
    var ack=Map.of(N,root.id());
    var refs=WorkspaceImageSync.references(replica.refresh(),ack,List.of(original));
    assertEquals(Set.of(ref),refs);
    replica.publish(live(note("removed image"),B,Set.of(root.id())));
    try
    {
      WorkspaceImageSync.reconcile(refs,a,b,()->{},key->{
        if(!WorkspaceImageSync.references(replica.refresh(),ack,List.of(original)).contains(key))
          throw new IOException("Authorization revoked");
      },null,8);
      fail();
    }
    catch(IOException expected) { assertEquals("Authorization revoked",expected.getMessage()); }
    assertEquals(0,b.writes);
    assertNotNull(a.read(ref));
  }

  @Test public void checksEachTransferAndDoesNotAdvanceOnRevocation() throws Exception
  {
    var a=new Images(); var b=new Images();
    String first=a.add(1),second=a.add(2);
    var ordered=new java.util.TreeSet<>(Set.of(first,second));
    var checked=new ArrayList<String>();
    try
    {
      WorkspaceImageSync.reconcile(ordered,a,b,()->{},key->{
        checked.add(key);
        if(key.equals(ordered.last())) throw new IOException("Revoked");
      },null,8);
      fail();
    }
    catch(IOException expected) { assertEquals("Revoked",expected.getMessage()); }
    assertEquals(new ArrayList<>(ordered),checked);
    assertNotNull(b.read(ordered.first()));
    assertNull(b.read(ordered.last()));
    assertEquals(1,b.writes);
  }

}
