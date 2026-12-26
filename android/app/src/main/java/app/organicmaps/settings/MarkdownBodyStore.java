package app.organicmaps.settings;

import app.organicmaps.workspace.WorkspaceRevision;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/** App-private immutable UTF-8 Markdown bodies. The atomic metadata index
 * chooses the current body; staging a replacement cannot overwrite it.
 * Not a mutable shared-folder or attachment backend. */
final class MarkdownBodyStore
{
  private static final int MAX_CHARS = 262_144;
  private static final int MAX_BYTES = MAX_CHARS * 4;
  private final File root;

  MarkdownBodyStore(File directory) throws IOException
  {
    root = new File(directory.getCanonicalFile(), "markdown");
    if (!root.getCanonicalFile().equals(root)) throw new IOException("Invalid Markdown directory");
  }

  private File file(UUID id, String hash) throws IOException
  {
    if (id == null || !WorkspaceRevision.validHash(hash))
      throw new IOException("Invalid Markdown identity");
    File file = new File(root, id + "-" + hash + ".md");
    if (!root.getCanonicalFile().equals(root) || !file.getCanonicalFile().equals(file))
      throw new IOException("Invalid Markdown path");
    return file;
  }

  static String digest(String text) throws IOException
  {
    return WorkspaceRevision.sha256(bytes(text));
  }

  private static byte[] bytes(String text) throws IOException
  {
    if (text == null || text.length() > MAX_CHARS || !StandardCharsets.UTF_8.newEncoder().canEncode(text))
      throw new IOException("Invalid Markdown body");
    return text.getBytes(StandardCharsets.UTF_8);
  }

  String read(UUID id, String hash) throws IOException
  {
    byte[] data = readBytes(file(id, hash));
    if (!hash.equals(WorkspaceRevision.sha256(data))) throw new IOException("Markdown body changed");
    String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
    if (text.length() > MAX_CHARS) throw new IOException("Markdown body limit");
    return text;
  }

  private static byte[] readBytes(File source) throws IOException
  {
    if (!source.isFile() || source.length() > MAX_BYTES)
      throw new IOException("Missing or oversized Markdown body");
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (FileInputStream in = new FileInputStream(source))
    {
      byte[] buffer = new byte[8192];
      int n;
      while ((n = in.read(buffer)) != -1)
      {
        if (n > MAX_BYTES - out.size()) throw new IOException("Markdown body limit");
        out.write(buffer, 0, n);
      }
    }
    return out.toByteArray();
  }

  /** Caller serializes all operations through NotesStore.LOCK. */
  String stage(UUID id, String text) throws IOException
  {
    byte[] data = bytes(text);
    String hash = WorkspaceRevision.sha256(data);
    File target = file(id, hash);
    if (target.exists())
    {
      if (!text.equals(read(id, hash))) throw new IOException("Markdown identity collision");
      return hash;
    }
    if (!root.isDirectory() && !root.mkdirs() && !root.isDirectory())
      throw new IOException("Cannot create Markdown directory");
    File temp = File.createTempFile("body-", ".part", root);
    try
    {
      try (FileOutputStream out = new FileOutputStream(temp))
      {
        out.write(data);
        out.getFD().sync();
      }
      if (!Arrays.equals(data, readBytes(temp)))
        throw new IOException("Markdown staging verification failed");
      if (target.exists() || !temp.renameTo(target))
        throw new IOException("Cannot publish Markdown body");
      if (!text.equals(read(id, hash))) throw new IOException("Markdown publication not verified");
      return hash;
    }
    finally { if (temp.exists()) temp.delete(); }
  }

  /** Only a formerly indexed and byte-verified body may be retired, after
   * the replacement index is durable. Never erase changed or unknown files. */
  void retire(UUID id, String hash) throws IOException
  {
    File target = file(id, hash);
    if (!target.exists()) return;
    read(id, hash);
    if (!target.delete()) throw new IOException("Cannot retire Markdown body");
  }
}
