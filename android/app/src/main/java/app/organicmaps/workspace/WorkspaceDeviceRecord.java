package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Device registration metadata is a normal revision history, authored only
 * by that device identity. No hardware identifiers or device-local paths. */
public final class WorkspaceDeviceRecord
{
  public static final String KIND = "device";
  private WorkspaceDeviceRecord() {}

  static String checkedName(String name)
  {
    if (name == null || name.isEmpty() || name.length() > 120 || !name.equals(name.trim()) ||
        !StandardCharsets.UTF_8.newEncoder().canEncode(name))
      throw new IllegalArgumentException("Invalid device name");
    for (int i = 0; i < name.length(); i++)
      if (Character.isISOControl(name.charAt(i))) throw new IllegalArgumentException("Invalid device name");
    return name;
  }

  public static String name(WorkspaceRevision revision) throws IOException
  {
    if (!KIND.equals(revision.kind()) || revision.deleted() || !revision.objectId().equals(revision.authorId()))
      throw new IOException("Invalid device registration");
    byte[] bytes = revision.payload();
    if (bytes.length > 480) throw new IOException("Device name limit");
    try
    {
      return checkedName(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString());
    }
    catch (CharacterCodingException | IllegalArgumentException ex)
    {
      throw new IOException("Invalid device name", ex);
    }
  }

  /** No automatic revival or rename of a conflicted identity. */
  public static WorkspaceRevision registration(WorkspaceReplica.Snapshot snapshot, UUID device, String name)
      throws IOException
  {
    checkedName(name);
    if (!snapshot.sharedComplete()) throw new IOException("Workspace inventory incomplete");
    for (WorkspaceRevision revision : snapshot.revisionsFor(device, KIND)) name(revision);
    WorkspaceHistory history = snapshot.history(device, KIND);
    if (history.state() != WorkspaceHistory.State.EMPTY && history.state() != WorkspaceHistory.State.LIVE)
      throw new IOException("Device registration needs resolution");
    if (history.state() == WorkspaceHistory.State.LIVE && name.equals(name(history.heads().get(0))))
      return null;
    return history.edit(device, false, name.getBytes(StandardCharsets.UTF_8));
  }

  public static final class Entry
  {
    public final UUID id;
    public final List<String> names;
    public final WorkspaceHistory.State state;
    private Entry(UUID id, List<String> names, WorkspaceHistory.State state)
    {
      this.id = id;
      this.names = java.util.Collections.unmodifiableList(new ArrayList<>(names));
      this.state = state;
    }
  }

  /** Preserve conflicting names and stable IDs; never merge distinct devices
   * just because their display names match. */
  public static List<Entry> entries(WorkspaceReplica.Snapshot snapshot) throws IOException
  {
    List<Entry> result = new ArrayList<>();
    for (UUID id : snapshot.objectIds(KIND))
    {
      for (WorkspaceRevision revision : snapshot.revisionsFor(id, KIND)) name(revision);
      WorkspaceHistory history = snapshot.history(id, KIND);
      List<String> names = new ArrayList<>();
      for (WorkspaceRevision head : history.heads())
        if (!head.deleted()) names.add(name(head));
      result.add(new Entry(id, names, history.state()));
    }
    return java.util.Collections.unmodifiableList(result);
  }
}
