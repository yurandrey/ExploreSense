package app.organicmaps.workspace;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

/** Identical independently calculated ESR1 content IDs in native tests. */
public class WorkspaceRevisionFixtureTest
{
  @Test public void sharedCanonicalFixtures() throws Exception
  {
    UUID object = new UUID(1, 1), a = new UUID(0, 1), b = new UUID(0, 2);
    WorkspaceRevision root = new WorkspaceRevision(object, a, "note", Set.of(), false,
        "\u0417\u0430\u043c\u0435\u0442\u043a\u0430\n\u2600".getBytes(StandardCharsets.UTF_8));
    WorkspaceRevision left = new WorkspaceRevision(object, a, "note", Set.of(root.id()), false,
        "A".getBytes(StandardCharsets.UTF_8));
    WorkspaceRevision right = new WorkspaceRevision(object, b, "note", Set.of(root.id()), true, new byte[0]);
    WorkspaceRevision merged = new WorkspaceRevision(object, b, "note", Set.of(right.id(), left.id()), false,
        "resolved".getBytes(StandardCharsets.UTF_8));
    assertEquals("e3645b967051c3226b0c64475df527d1c09e5c1e6593de467add9c04cf9bceaa", root.id());
    assertEquals("ee33423f241ce5d495712c1568031bf5d535c6ad2b22c469147c59c36b6d2cd5", left.id());
    assertEquals("f3ae058629e4a605e7484bd721f26f111c45708200c5c17d4e592c5b907e88ae", right.id());
    assertEquals("7ee95dda19aca8ddbc731483f739bacd1e80b22ce4db51d9c3d618afc4663cdf", merged.id());
    for (WorkspaceRevision r : new WorkspaceRevision[] {root, left, right, merged})
      assertArrayEquals(r.encode(), WorkspaceRevision.decode(r.id(), r.encode()).encode());
  }
}
