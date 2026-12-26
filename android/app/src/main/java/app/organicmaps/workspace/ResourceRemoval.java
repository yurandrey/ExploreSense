package app.organicmaps.workspace;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** An explicit resource-removal request, independent of physical execution. */
public final class ResourceRemoval
{
  public enum Mode { HERE, ALL, SELECTED }
  private ResourceRemoval() {}

  public static ResourceIntent operation(ResourceIntent.Key key, Mode mode, Set<UUID> selected,
                                         Set<UUID> registered) throws IOException
  {
    if (mode == null || selected == null || registered == null)
      throw new IOException("Invalid removal selection");
    if (mode != Mode.SELECTED && !selected.isEmpty())
      throw new IOException("Unexpected device selection");
    switch (mode)
    {
      case HERE: return ResourceIntent.operation(key, ResourceIntent.Action.REMOVE_HERE);
      case ALL: return ResourceIntent.operation(key, ResourceIntent.Action.REMOVE_ALL);
      case SELECTED:
        if (!new HashSet<>(registered).containsAll(selected))
          throw new IOException("Unknown selected device");
        return selected.isEmpty() ? ResourceIntent.operation(key, ResourceIntent.Action.REMOVE_ALL) :
            ResourceIntent.retain(key, selected);
      default: throw new IOException("Unknown removal mode");
    }
  }
}
