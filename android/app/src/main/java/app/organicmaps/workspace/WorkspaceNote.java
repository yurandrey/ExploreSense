package app.organicmaps.workspace;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/** Portable note revision: stable UUID in envelope, logical folder/title and
 * exact UTF-8 Markdown source. No local paths, timestamps or rendered HTML. */
public final class WorkspaceNote
{
  public static final String KIND = "note";
  private static final int MAGIC = 0x45534e31;
  public static final int MAX_CHARS = 262144;
  private static final int MAX_PAYLOAD = 4 * (MAX_CHARS + 2048 + 200) + 16;
  public final UUID id;
  public final String folder, title, text;

  public WorkspaceNote(UUID id, String folder, String title, String text)
  {
    this.id = Objects.requireNonNull(id);
    this.folder = Objects.requireNonNull(folder);
    this.title = Objects.requireNonNull(title);
    this.text = Objects.requireNonNull(text);
    if (folder.length() > 2048 || title.length() > 200 || text.length() > MAX_CHARS ||
        !title.equals(title.trim()) || !validUnicode(folder) || !validUnicode(title) ||
        !validUnicode(text) || containsControl(title))
      throw new IllegalArgumentException("Invalid note");
    if (!folder.isEmpty())
    {
      String[] parts = folder.split("/", -1);
      if (parts.length > 32) throw new IllegalArgumentException("Folder depth");
      for (String part : parts)
        if (part.isEmpty() || part.length() > 120 || !part.equals(part.trim()) ||
            part.equals(".") || part.equals("..") || part.indexOf('\\') >= 0 || containsControl(part))
          throw new IllegalArgumentException("Invalid note folder");
    }
  }

  private static boolean validUnicode(String value)
  {
    return StandardCharsets.UTF_8.newEncoder().canEncode(value);
  }

  private static boolean containsControl(String value)
  {
    for (int i = 0; i < value.length(); i++)
      if (Character.isISOControl(value.charAt(i))) return true;
    return false;
  }

  private static void write(DataOutputStream out, String value) throws IOException
  {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    out.writeInt(bytes.length);
    out.write(bytes);
  }

  private static String read(DataInputStream in, int chars) throws IOException
  {
    int length = in.readInt();
    if (length < 0 || length > chars * 4 || length > in.available())
      throw new IOException("Note field size");
    byte[] bytes = new byte[length];
    in.readFully(bytes);
    String value = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    if (value.length() > chars) throw new IOException("Note field length");
    return value;
  }

  public byte[] encode()
  {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (DataOutputStream out = new DataOutputStream(bytes))
    {
      out.writeInt(MAGIC);
      write(out, folder);
      write(out, title);
      write(out, text);
    }
    catch (IOException ex) { throw new IllegalStateException(ex); }
    return bytes.toByteArray();
  }

  public static WorkspaceNote decode(WorkspaceRevision revision) throws IOException
  {
    if (!KIND.equals(revision.kind()) || revision.deleted()) throw new IOException("Not a live note revision");
    byte[] bytes = revision.payload();
    if (bytes.length > MAX_PAYLOAD) throw new IOException("Note payload limit");
    try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes)))
    {
      if (in.readInt() != MAGIC) throw new IOException("Unknown note format");
      WorkspaceNote note = new WorkspaceNote(revision.objectId(), read(in, 2048), read(in, 200),
          read(in, MAX_CHARS));
      if (in.read() != -1 || !Arrays.equals(bytes, note.encode()))
        throw new IOException("Noncanonical note");
      return note;
    }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid note", ex); }
  }
}
