package app.organicmaps.workspace;

import java.util.Objects;
import java.util.UUID;

/** Pure decision model. A provider must validate IDs against its own catalogue,
 * recheck status and safety immediately before any side effect. */
public final class ResourceReconciler
{
  public enum LocalState { MISSING, INSTALLED, OUTDATED, QUEUED, ACTIVE, APPLYING, FAILED, UNKNOWN }
  public enum Action { NONE, BLOCKED_HISTORY, BLOCKED_PROVIDER, WAIT_NETWORK, WAIT_SPACE,
                       WAIT_RETRY, WAIT_REMOVAL_AUTHORIZATION, WAIT_SAFE_REMOVAL, DOWNLOAD, RETRY, CANCEL, DELETE }

  private ResourceReconciler() {}

  public static Action decide(boolean complete, ResourceIntent.Evaluation evaluation, UUID device,
                              boolean supported, LocalState local, boolean network, boolean space,
                              boolean retryAllowed, boolean removalAuthorized, boolean safeRemoval)
  {
    Objects.requireNonNull(device);
    Objects.requireNonNull(local);
    if (!complete || evaluation.state() != ResourceIntent.State.READY || evaluation.heads().isEmpty())
      return Action.BLOCKED_HISTORY;
    if (!supported || local == LocalState.UNKNOWN) return Action.BLOCKED_PROVIDER;
    if (evaluation.scope().wants(device))
    {
      switch (local)
      {
        case INSTALLED: case OUTDATED: case QUEUED: case ACTIVE: case APPLYING: return Action.NONE;
        case FAILED:
          if (!retryAllowed) return Action.WAIT_RETRY;
          if (!network) return Action.WAIT_NETWORK;
          return space ? Action.RETRY : Action.WAIT_SPACE;
        case MISSING:
          if (!network) return Action.WAIT_NETWORK;
          return space ? Action.DOWNLOAD : Action.WAIT_SPACE;
        default: return Action.BLOCKED_PROVIDER;
      }
    }
    // An absent membership is not permission to remove an existing local map.
    if (local != LocalState.MISSING && !removalAuthorized)
      return Action.WAIT_REMOVAL_AUTHORIZATION;
    switch (local)
    {
      case MISSING: return Action.NONE;
      case APPLYING: return Action.WAIT_SAFE_REMOVAL;
      case QUEUED: case ACTIVE: case FAILED:
        return safeRemoval ? Action.CANCEL : Action.WAIT_SAFE_REMOVAL;
      case INSTALLED: case OUTDATED:
        return safeRemoval ? Action.DELETE : Action.WAIT_SAFE_REMOVAL;
      default: return Action.BLOCKED_PROVIDER;
    }
  }
}
