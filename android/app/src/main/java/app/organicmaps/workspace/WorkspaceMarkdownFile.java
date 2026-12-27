package app.organicmaps.workspace;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Editable vault filename convention. Identity is independent of the title
 * and directory; ordinary untagged Markdown files are not implicitly adopted. */
public final class WorkspaceMarkdownFile
{
  public static final int MAX_BYTES = WorkspaceNote.MAX_CHARS * 4;
  private static final Pattern MANAGED = Pattern.compile(
      "(?:(?s:(.+)) -- )?([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})\\.(?i:md)");

  private WorkspaceMarkdownFile() {}

  /** A portable path component, not a document ID or an absolute path. */
  public static void requireComponent(String value) throws IOException
  {
    if (value == null || value.isEmpty() || value.equals(".") || value.equals("..") ||
        !value.equals(value.trim()) || value.endsWith(".") ||
        !StandardCharsets.UTF_8.newEncoder().canEncode(value) ||
        value.getBytes(StandardCharsets.UTF_8).length > 255)
      throw new IOException("Invalid vault path component");
    for (int i = 0; i < value.length(); i++)
      if (Character.isISOControl(value.charAt(i)) || "/\\:*?\"<>|".indexOf(value.charAt(i)) >= 0)
        throw new IOException("Invalid vault path component");
  }

  public static String filename(WorkspaceNote note) throws IOException
  {
    String name = (note.title.isEmpty() ? "" : note.title + " -- ") + note.id + ".md";
    requireComponent(name);
    requireFolder(note.folder);
    return name;
  }

  public static boolean editorDirectory(String name)
  {
    return ".obsidian".equalsIgnoreCase(name) || ".git".equalsIgnoreCase(name) ||
        ".trash".equalsIgnoreCase(name);
  }

  public static void requireFolder(String folder) throws IOException
  {
    if (folder == null || folder.length() > 2048) throw new IOException("Invalid Markdown folder");
    if (folder.isEmpty()) return;
    String[] parts = folder.split("/", -1);
    if (parts.length > 32) throw new IOException("Markdown folder depth");
    for (String part : parts)
    {
      requireComponent(part);
      if (part.length() > 120 || editorDirectory(part))
        throw new IOException("Unsupported Markdown folder");
    }
  }

  public static boolean markdown(String name)
  {
    return name != null && name.toLowerCase(java.util.Locale.ROOT).endsWith(".md");
  }

  /** Return null for an ordinary unmanaged Markdown filename. A matching
   * managed suffix must be preserved during external rename/move. */
  public static UUID identity(String name) throws IOException
  {
    requireComponent(name);
    Matcher match = MANAGED.matcher(name);
    return match.matches() ? UUID.fromString(match.group(2)) : null;
  }

  public static String decodeBody(byte[] data) throws IOException
  {
    if (data == null || data.length > MAX_BYTES) throw new IOException("Markdown size limit");
    String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
    if (text.length() > WorkspaceNote.MAX_CHARS) throw new IOException("Markdown character limit");
    return text;
  }

  public static WorkspaceNote decode(String folder, String name, byte[] data) throws IOException
  {
    requireComponent(name);
    requireFolder(folder);
    Matcher match = MANAGED.matcher(name);
    if (!match.matches()) throw new IOException("Unmanaged Markdown filename");
    try
    {
      return new WorkspaceNote(UUID.fromString(match.group(2)), folder,
          match.group(1) == null ? "" : match.group(1), decodeBody(data));
    }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid managed Markdown note", ex); }
  }
}
