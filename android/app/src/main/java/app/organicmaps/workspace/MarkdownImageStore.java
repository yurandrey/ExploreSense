package app.organicmaps.workspace;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** Private immutable image bytes. References are relative Markdown paths,
 * resolved only against this attachment store, never arbitrary file paths. */
public final class MarkdownImageStore
{
  public static final int MAX_BYTES = 12 * 1024 * 1024;
  private static final long MAX_TOTAL = 128L * 1024 * 1024;
  private static final int MAX_FILES = 1024;
  private static final Object LOCK = new Object();
  private final File root;

  public MarkdownImageStore(File notesDirectory) throws IOException
  {
    root = new File(notesDirectory.getCanonicalFile(), "attachments");
    if (!root.equals(root.getCanonicalFile())) throw new IOException("Invalid attachment directory");
  }

  public static boolean validReference(String path)
  {
    return path != null && path.matches("attachments/[0-9a-f]{64}\\.(png|jpg)");
  }

  private static String extension(byte[] bytes) throws IOException
  {
    if (bytes == null || bytes.length < 8 || bytes.length > MAX_BYTES)
      throw new IOException("Image size limit");
    if (bytes[0] == (byte) 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G' &&
        bytes[4] == 13 && bytes[5] == 10 && bytes[6] == 26 && bytes[7] == 10) return "png";
    if (bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8 && bytes[2] == (byte) 0xff)
      return "jpg";
    throw new IOException("Unsupported image format");
  }

  /** Canonical content identity, also used to verify portable backup members. */
  public static String reference(byte[] data) throws IOException
  {
    String suffix=extension(data);
    return "attachments/" + WorkspaceRevision.sha256(data) + "." + suffix;
  }

  private File file(String reference) throws IOException
  {
    if (!validReference(reference)) throw new IOException("Invalid attachment reference");
    File target = new File(root, reference.substring("attachments/".length()));
    if (!root.equals(root.getCanonicalFile()) || !target.equals(target.getCanonicalFile()))
      throw new IOException("Invalid attachment path");
    return target;
  }

  private static byte[] readBytes(File target) throws IOException
  {
    if (!target.isFile() || target.length() > MAX_BYTES) throw new IOException("Missing image");
    try (FileInputStream in = new FileInputStream(target))
    {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int n;
      while ((n = in.read(buffer)) != -1)
      {
        if (n > MAX_BYTES - out.size()) throw new IOException("Image size limit");
        out.write(buffer,0,n);
      }
      return out.toByteArray();
    }
  }

  public byte[] read(String reference) throws IOException
  {
    synchronized (LOCK)
    {
      byte[] data = readBytes(file(reference));
      if (!reference.equals(reference(data)))
        throw new IOException("Attachment digest mismatch");
      return data;
    }
  }

  /** Distinguish absent data from a corrupt or unexpected existing file. */
  public byte[] readIfPresent(String reference) throws IOException
  {
    synchronized(LOCK)
    {
      File target=file(reference);
      return target.exists()?read(reference):null;
    }
  }

  /** Caller validates the actual image with the platform decoder first. */
  public String put(byte[] input) throws IOException
  {
    if (input == null || input.length > MAX_BYTES) throw new IOException("Image size limit");
    byte[] data = input.clone();
    String reference = reference(data);
    synchronized (LOCK)
    {
      File target = file(reference);
      if (target.exists())
      {
        if (!Arrays.equals(data,read(reference))) throw new IOException("Attachment collision");
        return reference;
      }
      if (!root.isDirectory() && !root.mkdirs() && !root.isDirectory())
        throw new IOException("Cannot create attachments directory");
      File[] entries = root.listFiles();
      if (entries == null || entries.length >= MAX_FILES) throw new IOException("Attachment count limit");
      long total = data.length;
      for (File entry : entries)
      {
        if (!entry.isFile() || !entry.equals(entry.getCanonicalFile()) ||
            entry.length() > MAX_TOTAL - total) throw new IOException("Attachment capacity limit");
        total += entry.length();
      }
      File stage = File.createTempFile("image-", ".part", root);
      try
      {
        try (FileOutputStream out = new FileOutputStream(stage))
        {
          out.write(data); out.getFD().sync();
        }
        if (!Arrays.equals(data,readBytes(stage)) || target.exists() || !stage.renameTo(target))
          throw new IOException("Attachment staging failed");
        if (!Arrays.equals(data,read(reference))) throw new IOException("Attachment verification failed");
        return reference;
      }
      finally { if (stage.exists()) stage.delete(); }
    }
  }
}
