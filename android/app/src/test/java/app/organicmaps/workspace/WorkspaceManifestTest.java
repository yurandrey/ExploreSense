package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorkspaceManifestTest
{
  @Test public void stableMarkerRejectsWrongIdentityAndPartialData() throws Exception
  {
    WorkspaceManifest manifest = new WorkspaceManifest(new UUID(0, 1));
    assertEquals(manifest.id(), WorkspaceManifest.decode(manifest.filename(), manifest.encode()).id());
    WorkspaceManifest other = new WorkspaceManifest(new UUID(0, 2));
    try { WorkspaceManifest.decode(other.filename(), manifest.encode()); fail(); }
    catch (IOException expected) {}
    try { WorkspaceManifest.decode(manifest.filename(), new byte[] {1}); fail(); }
    catch (IOException expected) {}
    try { WorkspaceManifest.decode(manifest.filename() + ".part", manifest.encode()); fail(); }
    catch (IOException expected) {}
    assertTrue(WorkspaceManifest.looksLikeMarker(manifest.filename() + ".part"));
    assertFalse(WorkspaceManifest.looksLikeMarker("notes.md"));
  }

  @Test public void unknownVersionRejected() throws Exception
  {
    WorkspaceManifest manifest = new WorkspaceManifest(new UUID(0, 1));
    byte[] changed = new String(manifest.encode(), StandardCharsets.US_ASCII)
        .replace("-v1", "-v2").getBytes(StandardCharsets.US_ASCII);
    try { WorkspaceManifest.decode(manifest.filename(), changed); fail(); }
    catch (IOException expected) {}
  }
}
