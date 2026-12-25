package app.organicmaps.settings;

import android.util.AtomicFile;
import androidx.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Local text notes, one atomic UTF-8 file per note. No network or external storage. */
final class NotesStore
{
  static final int MAX_CHARS = 32_768;
  private static final int MAX_BYTES = MAX_CHARS * 4;
  private final File directory;

  NotesStore(File directory) { this.directory = directory; }

  static String newId() { return UUID.randomUUID().toString(); }

  private static boolean validId(String id)
  {
    return id != null && id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
  }

  private AtomicFile file(String id)
  {
    if (!validId(id)) throw new IllegalArgumentException("Invalid note ID");
    return new AtomicFile(new File(directory,id+".txt"));
  }

  List<String> list() throws IOException
  {
    List<String> ids = new ArrayList<>();
    if (!directory.exists()) return ids;
    File[] files = directory.listFiles();
    if (files == null) throw new IOException("Cannot list notes");
    Set<String> seen = new HashSet<>();
    for (File entry : files)
    {
      String name = entry.getName();
      if (name.endsWith(".txt.bak")) name = name.substring(0,name.length()-4);
      if (!name.endsWith(".txt")) continue;
      String id = name.substring(0,name.length()-4);
      if (validId(id) && seen.add(id)) ids.add(id);
    }
    ids.sort(Comparator.comparingLong((String id) -> {
      File base = file(id).getBaseFile();
      return Math.max(base.lastModified(),new File(base.getPath()+".bak").lastModified());
    }).reversed().thenComparing(Comparator.naturalOrder()));
    return ids;
  }

  @Nullable String read(String id) throws IOException
  {
    AtomicFile target = file(id);
    try (FileInputStream in = target.openRead())
    {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      int n;
      while ((n = in.read(buffer)) != -1)
      {
        if (bytes.size()+n > MAX_BYTES) throw new IOException("Note too large");
        bytes.write(buffer,0,n);
      }
      String value = new String(bytes.toByteArray(),StandardCharsets.UTF_8);
      if (value.length() > MAX_CHARS) throw new IOException("Note too long");
      return value;
    }
    catch (FileNotFoundException ex)
    {
      if (target.getBaseFile().exists() || new File(target.getBaseFile().getPath()+".bak").exists()) throw ex;
      return null;
    }
  }

  void write(String id, String value) throws IOException
  {
    AtomicFile target = file(id);
    if (value.length() > MAX_CHARS) throw new IllegalArgumentException("Note too long");
    if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
      throw new IOException("Cannot create notes directory");
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    FileOutputStream out = target.startWrite();
    try { out.write(bytes); target.finishWrite(out); }
    catch (IOException | RuntimeException ex) { target.failWrite(out); throw ex; }
    String actual = read(id);
    if (actual == null || !Arrays.equals(bytes,actual.getBytes(StandardCharsets.UTF_8)))
      throw new IOException("Note write not verified");
  }

  void delete(String id) throws IOException
  {
    file(id).delete();
    if (read(id) != null) throw new IOException("Note deletion failed");
  }
}
