package app.organicmaps.workspace;

import java.util.List;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;
import static app.organicmaps.workspace.ResourceReconciler.Action.*;
import static app.organicmaps.workspace.ResourceReconciler.LocalState.*;

public class ResourceReconcilerTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2);
  private static final ResourceIntent.Key KEY = new ResourceIntent.Key("comaps", "map", "Finland_Helsinki");

  private static ResourceIntent.Evaluation eval(ResourceIntent.Action op) throws Exception
  {
    return ResourceIntent.evaluate(KEY, List.of(ResourceIntent.operation(KEY, op).append(A, List.of())));
  }

  private static ResourceReconciler.Action decide(ResourceIntent.Evaluation evaluation, UUID device,
      ResourceReconciler.LocalState local, boolean net, boolean space, boolean retry, boolean safe)
  {
    return ResourceReconciler.decide(true, evaluation, device, true, local, net, space, retry, true, safe);
  }

  @Test public void downloadConditionsAndExistingMaps() throws Exception
  {
    var all = eval(ResourceIntent.Action.SYNC_ALL);
    assertEquals(DOWNLOAD, decide(all, B, MISSING, true, true, false, false));
    assertEquals(WAIT_NETWORK, decide(all, B, MISSING, false, true, false, false));
    assertEquals(WAIT_SPACE, decide(all, B, MISSING, true, false, false, false));
    for (var state : List.of(INSTALLED, OUTDATED, QUEUED, ACTIVE, APPLYING))
      assertEquals(NONE, decide(all, B, state, true, true, false, false));
    assertEquals(WAIT_RETRY, decide(all, B, FAILED, true, true, false, false));
    assertEquals(RETRY, decide(all, B, FAILED, true, true, true, false));
  }

  @Test public void exclusionsAndSafeRemoval() throws Exception
  {
    var local = eval(ResourceIntent.Action.SYNC_HERE);
    assertEquals(NONE, decide(local, B, MISSING, true, true, false, true));
    assertEquals(DOWNLOAD, decide(local, A, MISSING, true, true, false, true));
    assertEquals(WAIT_SAFE_REMOVAL, decide(local, B, INSTALLED, true, true, false, false));
    assertEquals(DELETE, decide(local, B, INSTALLED, true, true, false, true));
    assertEquals(WAIT_REMOVAL_AUTHORIZATION, ResourceReconciler.decide(true, local, B, true,
        INSTALLED, true, true, false, false, true));
    assertEquals(CANCEL, decide(local, B, ACTIVE, true, true, false, true));
    assertEquals(WAIT_SAFE_REMOVAL, decide(local, B, APPLYING, true, true, false, true));
  }

  @Test public void invalidIncompleteOrConflictingIntentCannotAct() throws Exception
  {
    var all = eval(ResourceIntent.Action.SYNC_ALL);
    assertEquals(BLOCKED_HISTORY, ResourceReconciler.decide(false, all, A, true, INSTALLED, true, true, true, true, true));
    assertEquals(BLOCKED_PROVIDER, ResourceReconciler.decide(true, all, A, false, MISSING, true, true, true, true, true));
    assertEquals(BLOCKED_PROVIDER, decide(all, A, UNKNOWN, true, true, true, true));
    var absent = ResourceIntent.evaluate(KEY, List.of());
    assertEquals(BLOCKED_HISTORY, decide(absent, A, INSTALLED, true, true, true, true));
    var one = ResourceIntent.operation(KEY, ResourceIntent.Action.SYNC_ALL).append(A, List.of());
    var two = ResourceIntent.operation(KEY, ResourceIntent.Action.REMOVE_ALL).append(B, List.of());
    var conflict = ResourceIntent.evaluate(KEY, List.of(one, two));
    assertEquals(BLOCKED_HISTORY, decide(conflict, A, INSTALLED, true, true, true, true));
    assertEquals(KEY, ResourceIntent.keyOf(one));
  }
}
