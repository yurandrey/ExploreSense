package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/** Immutable identity marker. A folder path or display name is not an identity. */
public final class WorkspaceManifest
{
  private static final String PREFIX = "workspace-";
  private static final String SUFFIX = ".esworkspace";
  private final UUID id;

  public WorkspaceManifest(UUID id) { this.id = Objects.requireNonNull(id); }
  public UUID id() { return id; }
  public String filename() { return PREFIX + id + SUFFIX; }
  public byte[] encode()
  {
    return ("ExploreSense-workspace-v1\n" + id + "\n").getBytes(StandardCharsets.US_ASCII);
  }

  public static boolean looksLikeMarker(String name)
  {
    return name != null && name.startsWith(PREFIX) && name.contains(SUFFIX);
  }

  public static WorkspaceManifest decode(String name, byte[] bytes) throws IOException
  {
    if (!looksLikeMarker(name) || !name.endsWith(SUFFIX) || bytes == null || bytes.length > 128)
      throw new IOException("Invalid workspace marker");
    try
    {
      WorkspaceManifest marker = new WorkspaceManifest(UUID.fromString(
          name.substring(PREFIX.length(), name.length() - SUFFIX.length())));
      if (!name.equals(marker.filename()) || !Arrays.equals(bytes, marker.encode()))
        throw new IOException("Workspace identity or format mismatch");
      return marker;
    }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid workspace identity", ex); }
  }
}
