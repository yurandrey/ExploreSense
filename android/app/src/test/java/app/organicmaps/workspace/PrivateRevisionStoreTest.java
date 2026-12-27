package app.organicmaps.workspace;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class PrivateRevisionStoreTest
{
  @Rule public TemporaryFolder tmp = new TemporaryFolder();

  private static WorkspaceRevision revision()
  {
    return new WorkspaceRevision(UUID.randomUUID(), UUID.randomUUID(),
        "test", Set.of(), false, new byte[]{1,2,3,4});
  }

  private static void rejected(RevisionStore store, WorkspaceRevision revision) throws Exception
  {
    try { store.publish(revision); fail("Unexpected successful publication"); }
    catch (IOException expected) {}
  }

  @Test public void shortWriteCannotBecomeCanonical() throws Exception
  {
    File dir = tmp.newFolder();
    WorkspaceRevision previous = revision(), next = revision();
    var normal = new PrivateRevisionStore(dir);
    normal.publish(previous);
    var broken = new PrivateRevisionStore(dir, (out, bytes) -> out.write(bytes, 0, bytes.length/2));
    rejected(broken,next);
    assertEquals(List.of(previous.id()),normal.listIds());
    assertArrayEquals(previous.encode(),normal.read(previous.id()).encode());
    normal.publish(next);
    assertArrayEquals(next.encode(),new PrivateRevisionStore(dir).read(next.id()).encode());
  }

  @Test public void simulatedDiskFullAfterPartialWriteLeavesPriorHistory() throws Exception
  {
    File dir = tmp.newFolder();
    var normal = new PrivateRevisionStore(dir);
    WorkspaceRevision previous = revision(), next = revision();
    normal.publish(previous);
    var broken = new PrivateRevisionStore(dir, (out, bytes) -> {
      out.write(bytes,0,8);
      throw new IOException("Simulated storage exhaustion");
    });
    rejected(broken,next);
    assertEquals(List.of(previous.id()),normal.listIds());
    assertArrayEquals(previous.encode(),normal.read(previous.id()).encode());
    normal.publish(next);
    assertArrayEquals(next.encode(),normal.read(next.id()).encode());
  }

  @Test public void corruptCanonicalRecordIsNotOverwritten() throws Exception
  {
    File dir = tmp.newFolder();
    WorkspaceRevision record = revision();
    File canonical = new File(dir,record.id()+".esr");
    byte[] damaged = {7,8,9};
    Files.write(canonical.toPath(),damaged);
    rejected(new PrivateRevisionStore(dir),record);
    assertArrayEquals(damaged,Files.readAllBytes(canonical.toPath()));
  }

  @Test public void existingRecordDoesNotInvokeWriterAgain() throws Exception
  {
    File dir = tmp.newFolder();
    WorkspaceRevision record = revision();
    new PrivateRevisionStore(dir).publish(record);
    var broken = new PrivateRevisionStore(dir,(out, bytes)->fail("Existing revision was rewritten"));
    broken.publish(record);
    assertArrayEquals(record.encode(),broken.read(record.id()).encode());
  }

  @Test public void failedSharedPublicationCanRetryFromPrivateHistory() throws Exception
  {
    File local = tmp.newFolder(), remote = tmp.newFolder();
    WorkspaceRevision record = revision();
    var known = new PrivateRevisionStore(local);
    var broken = new PrivateRevisionStore(remote,(out, bytes)->{
      out.write(bytes,0,8);
      throw new IOException("Simulated shared write failure");
    });
    var replica = new WorkspaceReplica(known,broken);
    try { replica.publish(record); fail("Shared failure ignored"); }
    catch (IOException expected) {}
    assertArrayEquals(record.encode(),known.read(record.id()).encode());
    assertTrue(broken.listIds().isEmpty());
    var shared = new PrivateRevisionStore(remote);
    var reopened = new WorkspaceReplica(new PrivateRevisionStore(local),shared);
    assertFalse(reopened.refresh().sharedComplete());
    reopened.retryKnown(record.id());
    assertTrue(reopened.refresh().sharedComplete());
    assertArrayEquals(record.encode(),shared.read(record.id()).encode());
  }
}
