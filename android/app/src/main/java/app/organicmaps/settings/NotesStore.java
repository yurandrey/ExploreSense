package app.organicmaps.settings;

import android.content.Context;
import android.util.AtomicFile;
import androidx.annotation.Nullable;
import app.organicmaps.workspace.MarkdownImportPlan;
import app.organicmaps.workspace.MarkdownAttachmentArchive;
import app.organicmaps.workspace.WorkspaceMarkdownFile;
import app.organicmaps.workspace.WorkspaceNote;
import app.organicmaps.workspace.WorkspaceRevision;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Atomic metadata catalog and verified immutable Markdown bodies. Folder paths remain logical. */
public final class NotesStore
{
  public static final int MAX_CHARS = 262_144;
  public static final int MAX_TITLE = 200;
  public static final int MAX_ARCHIVE_BYTES = 16 * 1024 * 1024;
  private static final int MAX_ENTRIES = 10000;
  // Allow bounded device-local deletion evidence without reducing the portable archive limit.
  private static final int MAX_LOCAL_BYTES = MAX_ARCHIVE_BYTES + 4 * 1024 * 1024;
  private static final Object LOCK = new Object();
  private static int workspaceViews;

  public static void openWorkspaceView()
  {
    synchronized (LOCK) { workspaceViews++; }
  }

  public static void closeWorkspaceView()
  {
    synchronized (LOCK)
    {
      if (workspaceViews > 0) workspaceViews--;
    }
  }

  public static boolean workspaceViewOpen()
  {
    synchronized (LOCK) { return workspaceViews != 0; }
  }
  private final File directory;

  NotesStore(File directory) { this.directory = directory; }

  public static NotesStore open(Context context)
  {
    return new NotesStore(new File(context.getNoBackupFilesDir(),"exploresense-notes"));
  }

  static String newId() { return UUID.randomUUID().toString(); }

  private static boolean validId(String id)
  {
    return id != null && id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
  }

  static String parent(String path)
  {
    int slash = path.lastIndexOf('/');
    return slash < 0 ? "" : path.substring(0,slash);
  }

  static String name(String path)
  {
    return path.substring(path.lastIndexOf('/')+1);
  }

  private static String child(String parent, String name)
  {
    name = name.trim();
    if (name.isEmpty() || name.length() > 120 || ".".equals(name) || "..".equals(name) ||
        name.indexOf('/') >= 0 || name.indexOf('\\') >= 0)
      throw new IllegalArgumentException("Invalid folder name");
    for (int i = 0; i < name.length(); i++)
      if (Character.isISOControl(name.charAt(i))) throw new IllegalArgumentException("Invalid folder name");
    String path = parent.isEmpty() ? name : parent+"/"+name;
    if (path.length() > 2048 || path.split("/",-1).length > 32)
      throw new IllegalArgumentException("Folder nesting limit");
    return path;
  }

  private static boolean validPath(String path)
  {
    if (path == null) return false;
    String built = "";
    try
    {
      if (!path.isEmpty())
        for (String part : path.split("/",-1)) built = child(built,part);
      return built.equals(path);
    }
    catch (IllegalArgumentException ex) { return false; }
  }

  private static final class Note
  {
    final String id, folder, title, text;
    final long modified;
    Note(String id,String folder,String text,long modified) { this(id,folder,"",text,modified); }
    Note(String id,String folder,String title,String text,long modified)
    { this.id=id; this.folder=folder; this.title=title; this.text=text; this.modified=modified; }
    boolean same(Note other) { return other != null && folder.equals(other.folder) &&
        title.equals(other.title) && text.equals(other.text); }
  }

  private static final class Catalog
  {
    boolean markdown;
    final Set<String> folders = new LinkedHashSet<>();
    final LinkedHashMap<String,Note> notes = new LinkedHashMap<>();
    final LinkedHashMap<String,DeletionEvidence> deletions = new LinkedHashMap<>();
    boolean hasFolder(String path) { return "".equals(path) || folders.contains(path); }
  }

  /** Device-local proof of an explicit deletion of exact saved note contents.
   * Not a portable tombstone and not permission to delete a remote note by itself. */
  public static final class DeletionEvidence
  {
    public final UUID noteId, workspaceId, bindingEpoch;
    public final String contentHash;

    private DeletionEvidence(UUID noteId, UUID workspaceId, UUID bindingEpoch, String contentHash)
    {
      this.noteId = java.util.Objects.requireNonNull(noteId);
      this.workspaceId = java.util.Objects.requireNonNull(workspaceId);
      this.bindingEpoch = java.util.Objects.requireNonNull(bindingEpoch);
      if (!WorkspaceRevision.validHash(contentHash)) throw new IllegalArgumentException("Invalid note digest");
      this.contentHash = contentHash;
    }

    /** Evidence must match the active binding and the exact reviewed live revision.
     * A future deletion planner must additionally verify ancestry and current heads. */
    public boolean matches(UUID workspace, UUID epoch, WorkspaceRevision live)
    {
      return workspaceId.equals(workspace) && bindingEpoch.equals(epoch) && live != null &&
          !live.deleted() && WorkspaceNote.KIND.equals(live.kind()) && noteId.equals(live.objectId()) &&
          contentHash.equals(WorkspaceRevision.sha256(live.payload()));
    }

    @Override public boolean equals(Object other)
    {
      return other instanceof DeletionEvidence evidence && noteId.equals(evidence.noteId) &&
          workspaceId.equals(evidence.workspaceId) && bindingEpoch.equals(evidence.bindingEpoch) &&
          contentHash.equals(evidence.contentHash);
    }

    @Override public int hashCode()
    {
      return java.util.Objects.hash(noteId, workspaceId, bindingEpoch, contentHash);
    }
  }

  /** The live notes and the evidence of absent notes must come from the same
   * catalog read. Future deletion planning must not combine separate scans. */
  public static final class WorkspaceSnapshot
  {
    public final List<WorkspaceNote> notes;
    public final List<DeletionEvidence> deletions;
    public final List<String> folders;

    private WorkspaceSnapshot(List<WorkspaceNote> notes, List<DeletionEvidence> deletions,
        List<String> folders)
    {
      this.notes = List.copyOf(notes);
      this.deletions = List.copyOf(deletions);
      this.folders = List.copyOf(folders);
    }
  }

  private AtomicFile catalogFile() { return new AtomicFile(new File(directory,"catalog.json")); }

  @Nullable private static byte[] readRaw(AtomicFile file,int limit) throws IOException
  {
    try (FileInputStream in = file.openRead())
    {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      int n;
      while ((n = in.read(buffer)) != -1)
      {
        if (n > limit-bytes.size()) throw new IOException("Notes size limit");
        bytes.write(buffer,0,n);
      }
      return bytes.toByteArray();
    }
    catch (FileNotFoundException ex)
    {
      if (file.getBaseFile().exists() || new File(file.getBaseFile().getPath()+".bak").exists()) throw ex;
      return null;
    }
  }

  private static String utf8(byte[] bytes) throws IOException
  {
    return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
  }

  private static boolean validTitle(String title)
  {
    if (title == null || title.length() > MAX_TITLE || !title.equals(title.trim()) ||
        !StandardCharsets.UTF_8.newEncoder().canEncode(title)) return false;
    for (int i=0;i<title.length();i++) if (Character.isISOControl(title.charAt(i))) return false;
    return true;
  }

  private static void validate(Catalog data) throws IOException
  {
    if (data.folders.size() > MAX_ENTRIES || data.notes.size() > MAX_ENTRIES)
      throw new IOException("Notes entry limit");
    long characters = 0;
    for (String path : data.folders)
    {
      if (path.isEmpty() || !validPath(path) || !data.hasFolder(parent(path)) ||
          !StandardCharsets.UTF_8.newEncoder().canEncode(path))
        throw new IOException("Invalid folder hierarchy");
      characters += path.length();
    }
    for (Note note : data.notes.values())
    {
      if (!validId(note.id) || !data.hasFolder(note.folder) || note.text.length() > MAX_CHARS ||
          note.modified < 0 || !validTitle(note.title) || !StandardCharsets.UTF_8.newEncoder().canEncode(note.text))
        throw new IOException("Invalid note");
      characters += note.title.length()+note.text.length()+note.folder.length()+note.id.length();
      if (characters > MAX_ARCHIVE_BYTES) throw new IOException("Notes catalog too large");
    }
    if (characters > MAX_ARCHIVE_BYTES) throw new IOException("Notes catalog too large");
  }

  private static byte[] encode(Catalog data) throws IOException
  {
    validate(data);
    try
    {
      JSONObject root = new JSONObject();
      root.put("format","ExploreSense-notes");
      boolean titled = false;
      for (Note note : data.notes.values()) if (!note.title.isEmpty()) { titled=true; break; }
      root.put("version",titled ? 2 : 1);
      JSONArray folders = new JSONArray();
      for (String path : data.folders) folders.put(path);
      root.put("folders",folders);
      JSONArray notes = new JSONArray();
      for (Note note : data.notes.values())
      {
        JSONObject item = new JSONObject();
        item.put("id",note.id);
        item.put("folder",note.folder);
        if (titled) item.put("title",note.title);
        item.put("text",note.text);
        item.put("modified",note.modified);
        notes.put(item);
      }
      root.put("notes",notes);
      byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
      if (bytes.length > MAX_ARCHIVE_BYTES) throw new IOException("Notes archive too large");
      return bytes;
    }
    catch (JSONException ex) { throw new IOException("Invalid notes catalog",ex); }
  }

  private static Catalog decode(byte[] bytes) throws IOException
  {
    if (bytes == null || bytes.length == 0 || bytes.length > MAX_ARCHIVE_BYTES)
      throw new IOException("Invalid notes archive size");
    try
    {
      JSONTokener tokener = new JSONTokener(utf8(bytes));
      Object value = tokener.nextValue();
      if (!(value instanceof JSONObject root) || tokener.nextClean() != 0 || root.length() != 4 ||
          !"ExploreSense-notes".equals(root.get("format")))
        throw new IOException("Unknown notes archive format");
      boolean titled = Integer.valueOf(2).equals(root.get("version"));
      if (!titled && !Integer.valueOf(1).equals(root.get("version")))
        throw new IOException("Unknown notes archive version");
      JSONArray folders = root.getJSONArray("folders"), notes = root.getJSONArray("notes");
      if (folders.length() > MAX_ENTRIES || notes.length() > MAX_ENTRIES)
        throw new IOException("Notes entry limit");
      Catalog result = new Catalog();
      for (int i = 0; i < folders.length(); i++)
      {
        Object path = folders.get(i);
        if (!(path instanceof String text) || !result.folders.add(text))
          throw new IOException("Duplicate/invalid folder");
      }
      for (int i = 0; i < notes.length(); i++)
      {
        JSONObject item = notes.getJSONObject(i);
        if (item.length() != (titled?5:4) || !(item.get("id") instanceof String id) ||
            !(item.get("folder") instanceof String folder) || !(item.get("text") instanceof String text))
          throw new IOException("Invalid note fields");
        Object rawTitle = titled ? item.get("title") : "";
        if (!(rawTitle instanceof String title)) throw new IOException("Invalid note title");
        Object modified = item.get("modified");
        if (!(modified instanceof Integer || modified instanceof Long) ||
            result.notes.put(id,new Note(id,folder,title,text,((Number)modified).longValue())) != null)
          throw new IOException("Duplicate/invalid note");
      }
      validate(result);
      return result;
    }
    catch (JSONException ex) { throw new IOException("Invalid notes archive",ex); }
  }

  /** Private v2 index stores no note text. Portable backups still contain
   * complete notes in v1/v2 format and exclude local deletion evidence. */
  private byte[] encodeLocal(Catalog data) throws IOException
  {
    // Preserve the existing portable archive size limit.
    encode(data);
    if (data.deletions.size() > MAX_ENTRIES) throw new IOException("Note deletion evidence limit");
    try
    {
      JSONObject root = new JSONObject();
      root.put("format", "ExploreSense-notes-local");
      root.put("version", 2);
      JSONObject index = new JSONObject();
      JSONArray folders = new JSONArray();
      for (String folder : data.folders) folders.put(folder);
      index.put("folders", folders);
      JSONArray notes = new JSONArray();
      MarkdownBodyStore bodies = new MarkdownBodyStore(directory);
      for (Note note : data.notes.values())
      {
        JSONObject item = new JSONObject();
        item.put("id", note.id);
        item.put("folder", note.folder);
        item.put("title", note.title);
        item.put("modified", note.modified);
        item.put("body", bodies.stage(UUID.fromString(note.id), note.text));
        notes.put(item);
      }
      index.put("notes", notes);
      root.put("catalog", index);
      JSONArray deletions = new JSONArray();
      for (DeletionEvidence evidence : data.deletions.values())
      {
        if (data.notes.containsKey(evidence.noteId.toString()))
          throw new IOException("Live note has deletion evidence");
        JSONObject item = new JSONObject();
        item.put("id", evidence.noteId.toString());
        item.put("workspace", evidence.workspaceId.toString());
        item.put("epoch", evidence.bindingEpoch.toString());
        item.put("hash", evidence.contentHash);
        deletions.put(item);
      }
      root.put("deletions", deletions);
      byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
      if (bytes.length > MAX_LOCAL_BYTES) throw new IOException("Local notes catalog too large");
      return bytes;
    }
    catch (JSONException ex) { throw new IOException("Invalid local notes catalog", ex); }
  }

  private static UUID evidenceUuid(JSONObject item, String key) throws JSONException, IOException
  {
    Object value = item.get(key);
    if (!(value instanceof String text) || !validId(text))
      throw new IOException("Invalid note deletion identity");
    return UUID.fromString(text);
  }

  private Catalog decodeLocal(byte[] bytes) throws IOException
  {
    if (bytes == null || bytes.length == 0 || bytes.length > MAX_LOCAL_BYTES)
      throw new IOException("Invalid local notes catalog size");
    try
    {
      JSONTokener tokener = new JSONTokener(utf8(bytes));
      Object value = tokener.nextValue();
      if (!(value instanceof JSONObject root) || tokener.nextClean() != 0)
        throw new IOException("Invalid local notes catalog");
      if ("ExploreSense-notes".equals(root.get("format"))) return decode(bytes);
      if (!"ExploreSense-notes-local".equals(root.get("format")) || root.length() != 4)
        throw new IOException("Unknown local notes catalog format");
      Object version = root.get("version");
      Catalog result;
      if (Integer.valueOf(1).equals(version))
        result = decode(root.getJSONObject("catalog").toString().getBytes(StandardCharsets.UTF_8));
      else if (Integer.valueOf(2).equals(version))
        result = decodeMarkdownIndex(root.getJSONObject("catalog"));
      else throw new IOException("Unknown local notes catalog version");
      JSONArray deletions = root.getJSONArray("deletions");
      if (deletions.length() > MAX_ENTRIES) throw new IOException("Note deletion evidence limit");
      for (int i = 0; i < deletions.length(); i++)
      {
        JSONObject item = deletions.getJSONObject(i);
        if (item.length() != 4 || !(item.get("hash") instanceof String hash) ||
            !WorkspaceRevision.validHash(hash))
          throw new IOException("Invalid note deletion evidence");
        UUID id = evidenceUuid(item, "id");
        DeletionEvidence evidence = new DeletionEvidence(id, evidenceUuid(item, "workspace"),
            evidenceUuid(item, "epoch"), hash);
        if (result.notes.containsKey(id.toString()) || result.deletions.put(id.toString(), evidence) != null)
          throw new IOException("Duplicate or live note deletion evidence");
      }
      return result;
    }
    catch (JSONException | IllegalArgumentException ex) { throw new IOException("Invalid local notes catalog", ex); }
  }

  private Catalog decodeMarkdownIndex(JSONObject index) throws IOException, JSONException
  {
    if (index.length() != 2) throw new IOException("Invalid Markdown index");
    JSONArray folders = index.getJSONArray("folders"), notes = index.getJSONArray("notes");
    if (folders.length() > MAX_ENTRIES || notes.length() > MAX_ENTRIES)
      throw new IOException("Notes entry limit");
    Catalog result = new Catalog();
    result.markdown = true;
    for (int i = 0; i < folders.length(); i++)
    {
      if (!(folders.get(i) instanceof String folder) || !result.folders.add(folder))
        throw new IOException("Invalid or duplicate folder");
    }
    MarkdownBodyStore bodies = new MarkdownBodyStore(directory);
    long characters = 0;
    for (int i = 0; i < notes.length(); i++)
    {
      JSONObject item = notes.getJSONObject(i);
      if (item.length() != 5 || !(item.get("id") instanceof String id) || !validId(id) ||
          !(item.get("folder") instanceof String folder) || !(item.get("title") instanceof String title) ||
          !(item.get("body") instanceof String hash) || !WorkspaceRevision.validHash(hash) ||
          result.notes.containsKey(id))
        throw new IOException("Invalid Markdown note fields");
      Object modified = item.get("modified");
      if (!(modified instanceof Integer || modified instanceof Long))
        throw new IOException("Invalid modification time");
      String body = bodies.read(UUID.fromString(id), hash);
      characters += body.length() + folder.length() + title.length() + id.length();
      if (characters > MAX_ARCHIVE_BYTES) throw new IOException("Notes catalog too large");
      result.notes.put(id, new Note(id, folder, title, body, ((Number) modified).longValue()));
    }
    validate(result);
    return result;
  }

  private void commit(Catalog data) throws IOException
  {
    byte[] previous = readRaw(catalogFile(), MAX_LOCAL_BYTES);
    Catalog old = previous == null ? null : decodeLocal(previous);
    byte[] bytes = encodeLocal(data);
    // Validate the complete candidate before making it current.
    decodeLocal(bytes);
    try
    {
      writeIndex(bytes);
      decodeLocal(readRaw(catalogFile(), MAX_LOCAL_BYTES));
    }
    catch (IOException | RuntimeException ex)
    {
      // The old bodies have not been retired. Restore the original index
      // if publication/readback failed; a failed legacy migration retains
      // its original UUID.txt sources as well.
      if (previous != null)
      {
        try { writeIndex(previous); }
        catch (IOException | RuntimeException rollback) { ex.addSuppressed(rollback); }
      }
      throw ex;
    }
    // Retire only old indexed bodies after the replacement is verified.
    // Unknown files and interrupted staging remnants are not deleted here.
    if (old != null && old.markdown)
      for (Note note : old.notes.values())
      {
        Note replacement = data.notes.get(note.id);
        if (replacement != null && replacement.text.equals(note.text)) continue;
        try { new MarkdownBodyStore(directory).retire(UUID.fromString(note.id),
            MarkdownBodyStore.digest(note.text)); }
        catch (IOException ignored) { /* Durable index already committed. Keep remnant. */ }
      }
  }

  private void writeIndex(byte[] bytes) throws IOException
  {
    if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
      throw new IOException("Cannot create notes directory");
    AtomicFile target = catalogFile();
    FileOutputStream out = target.startWrite();
    try { out.write(bytes); target.finishWrite(out); }
    catch (IOException | RuntimeException ex) { target.failWrite(out); throw ex; }
    if (!Arrays.equals(bytes, readRaw(target, MAX_LOCAL_BYTES)))
      throw new IOException("Notes write not verified");
  }

  private Catalog load() throws IOException
  {
    byte[] bytes = readRaw(catalogFile(),MAX_LOCAL_BYTES);
    if (bytes != null)
    {
      Catalog result = decodeLocal(bytes);
      if (!result.markdown) commit(result);
      return result;
    }
    // Migrate the former UUID.txt format into root only after a verified catalog write.
    Catalog result = new Catalog();
    if (!directory.exists())
    {
      // Establish an empty committed index before the first body is staged.
      // An interrupted first edit can then leave only an unreferenced file.
      commit(result);
      return result;
    }
    // Without an index, existing Markdown bodies may belong to a newer catalog.
    // Never resurrect legacy .txt remnants or infer a catalog from orphan bodies.
    if (new File(directory, "markdown").exists()) throw new IOException("Missing Markdown index");
    File[] entries = directory.listFiles();
    if (entries == null) throw new IOException("Cannot list notes");
    Set<String> seen = new LinkedHashSet<>();
    for (File entry : entries)
    {
      String name = entry.getName();
      if (name.endsWith(".txt.bak")) name = name.substring(0,name.length()-4);
      if (!name.endsWith(".txt")) continue;
      String id = name.substring(0,name.length()-4);
      if (!validId(id) || !seen.add(id)) continue;
      AtomicFile old = new AtomicFile(new File(directory,id+".txt"));
      byte[] text = readRaw(old,MAX_CHARS*4);
      if (text == null) continue;
      result.notes.put(id,new Note(id,"",utf8(text),old.getBaseFile().lastModified()));
    }
    if (!result.notes.isEmpty())
    {
      // Commit the complete inline legacy snapshot before staging Markdown bodies.
      // A retry can recover this index even if migration stops midway.
      writeIndex(encode(result));
      commit(result);
      for (String id : result.notes.keySet()) new AtomicFile(new File(directory,id+".txt")).delete();
    }
    else commit(result);
    return result;
  }

  List<String> list() throws IOException { return list(""); }

  List<String> list(String folder) throws IOException
  {
    synchronized (LOCK)
    {
      Catalog data = load();
      ArrayList<Note> notes = new ArrayList<>();
      for (Note note : data.notes.values()) if (folder.equals(note.folder)) notes.add(note);
      notes.sort(Comparator.comparingLong((Note n)->n.modified).reversed().thenComparing(n->n.id));
      ArrayList<String> ids = new ArrayList<>();
      for (Note note : notes) ids.add(note.id);
      return ids;
    }
  }

  LinkedHashMap<String,String> previews(String folder) throws IOException
  {
    synchronized (LOCK)
    {
      ArrayList<Note> notes = new ArrayList<>();
      for (Note note : load().notes.values()) if (folder.equals(note.folder)) notes.add(note);
      notes.sort(Comparator.comparingLong((Note n)->n.modified).reversed().thenComparing(n->n.id));
      LinkedHashMap<String,String> result = new LinkedHashMap<>();
      for (Note note : notes)
      {
        String preview = note.text.trim();
        if (preview.length() > 160) preview=preview.substring(0,160);
        result.put(note.id,note.title.isEmpty() ? preview : note.title+(preview.isEmpty()?"":"\n"+preview));
      }
      return result;
    }
  }

  LinkedHashMap<String,String> attachmentPreviews() throws IOException
  {
    synchronized (LOCK)
    {
      ArrayList<Note> notes = new ArrayList<>(load().notes.values());
      notes.sort(Comparator.comparingLong((Note n)->n.modified).reversed().thenComparing(n->n.id));
      LinkedHashMap<String,String> result = new LinkedHashMap<>();
      for (Note note : notes)
      {
        String preview = note.text.trim();
        if (preview.length() > 120) preview = preview.substring(0,120);
        if (!note.title.isEmpty()) preview=note.title;
        result.put(note.id,note.folder.isEmpty() ? preview : note.folder + " / " + preview);
      }
      return result;
    }
  }

  List<String> folders() throws IOException
  {
    synchronized (LOCK) { ArrayList<String> out = new ArrayList<>(load().folders); out.sort(String.CASE_INSENSITIVE_ORDER); return out; }
  }

  @Nullable public String read(String id) throws IOException
  {
    if (!validId(id)) throw new IllegalArgumentException("Invalid note ID");
    synchronized (LOCK) { Note note = load().notes.get(id); return note == null ? null : note.text; }
  }

  public String titleOf(String id) throws IOException
  {
    synchronized (LOCK)
    {
      Note note=load().notes.get(id);
      if (note == null) throw new IOException("Missing note");
      return note.title;
    }
  }

  String folderOf(String id) throws IOException
  {
    synchronized (LOCK)
    {
      Note note = load().notes.get(id);
      if (note == null) throw new IOException("Missing note");
      return note.folder;
    }
  }

  void write(String id,String value) throws IOException { write(id,"",value); }

  void write(String id,String folder,String value) throws IOException
  { write(id,folder,"",value); }

  void write(String id,String folder,String title,String value) throws IOException
  {
    if (!validId(id) || !validTitle(title) || value.length() > MAX_CHARS) throw new IllegalArgumentException("Invalid note");
    synchronized (LOCK)
    {
      Catalog data = load();
      if (!data.hasFolder(folder)) throw new IOException("Missing folder");
      data.notes.put(id,new Note(id,folder,title,value,System.currentTimeMillis()));
      data.deletions.remove(id);
      commit(data);
    }
  }

  /** New editor drafts must never replace a note or reuse a deletion identity. */
  void createNote(String id,String folder,String title,String value) throws IOException
  {
    if (!validId(id) || !validTitle(title) || value.length()>MAX_CHARS)
      throw new IllegalArgumentException("Invalid note");
    synchronized (LOCK)
    {
      Catalog data=load();
      if (!data.hasFolder(folder) || data.notes.containsKey(id) || data.deletions.containsKey(id))
        throw new IOException("New note identity or destination changed");
      data.notes.put(id,new Note(id,folder,title,value,System.currentTimeMillis()));
      commit(data);
    }
  }

  @Nullable WorkspaceNote readNote(String id) throws IOException
  {
    if (!validId(id)) throw new IllegalArgumentException("Invalid note ID");
    synchronized (LOCK)
    {
      Note note=load().notes.get(id);
      return note==null?null:new WorkspaceNote(UUID.fromString(note.id),note.folder,note.title,note.text);
    }
  }

  /** Update the canonical text without changing its folder or overwriting another editor. */
  void updateText(String id,String expected,String value) throws IOException
  {
    synchronized (LOCK)
    {
      String title=titleOf(id);
      updateNote(id,title,expected,title,value);
    }
  }

  void updateNote(String id,String expectedTitle,String expected,String title,String value) throws IOException
  {
    if (!validId(id) || !validTitle(title) || value.length() > MAX_CHARS) throw new IllegalArgumentException("Invalid note");
    synchronized (LOCK)
    {
      Catalog data = load();
      Note note = data.notes.get(id);
      if (note == null || !note.title.equals(expectedTitle) || !note.text.equals(expected)) throw new IOException("Note changed");
      if (note.title.equals(title) && note.text.equals(value)) return;
      data.notes.put(id,new Note(id,note.folder,title,value,System.currentTimeMillis()));
      commit(data);
    }
  }

  void delete(String id) throws IOException
  {
    if (!validId(id)) throw new IllegalArgumentException("Invalid note ID");
    synchronized (LOCK)
    {
      Catalog data = load();
      if (data.notes.remove(id) != null)
      {
        data.deletions.remove(id);
        commit(data);
      }
    }
  }

  WorkspaceNote deletionCandidate(String id) throws IOException
  {
    if (!validId(id)) throw new IllegalArgumentException("Invalid note ID");
    synchronized (LOCK)
    {
      Note note = load().notes.get(id);
      if (note == null) throw new IOException("Missing note");
      return new WorkspaceNote(UUID.fromString(note.id), note.folder, note.title, note.text);
    }
  }

  /** Called after explicit confirmation and successful UI-thread link detachment.
   * The exact reviewed note removal and local evidence share one AtomicFile commit.
   * A missing note, backup import, or catalog reconciliation is never a delete request. */
  void deleteReviewed(WorkspaceNote expected, @Nullable UUID workspace, @Nullable UUID epoch) throws IOException
  {
    if ((workspace == null) != (epoch == null)) throw new IllegalArgumentException("Incomplete workspace binding");
    synchronized (LOCK)
    {
      Catalog data = load();
      String id = expected.id.toString();
      Note old = data.notes.get(id);
      if (old == null || !old.folder.equals(expected.folder) || !old.title.equals(expected.title) ||
          !old.text.equals(expected.text)) throw new IOException("Reviewed note changed");
      data.notes.remove(id);
      data.deletions.remove(id);
      if (workspace != null)
        data.deletions.put(id, new DeletionEvidence(expected.id, workspace, epoch,
            WorkspaceRevision.sha256(expected.encode())));
      commit(data);
    }
  }

  @FunctionalInterface
  interface CheckedUnlink { void run() throws IOException; }

  /** Materialize a verified incoming tombstone without creating a local
   * deletion command. A failed unlink or stale note retains the note. */
  void removeWorkspaceNote(WorkspaceNote expected, CheckedUnlink unlink) throws IOException
  {
    synchronized (LOCK)
    {
      if (workspaceViews != 0) throw new IOException("Note view is open; synchronization deferred");
      String id = expected.id.toString();
      Catalog data = load();
      Note old = data.notes.get(id);
      if (old == null || !old.folder.equals(expected.folder) || !old.title.equals(expected.title) ||
          !old.text.equals(expected.text)) throw new IOException("Reviewed note changed");
      unlink.run();
      // Native notifications may synchronously re-enter the store.
      // Reload before committing to preserve unrelated changes.
      data = load();
      old = data.notes.get(id);
      if (workspaceViews != 0 || old == null || !old.folder.equals(expected.folder) ||
          !old.title.equals(expected.title) || !old.text.equals(expected.text))
        throw new IOException("Reviewed note changed during unlink");
      data.notes.remove(id);
      data.deletions.remove(id);
      commit(data);
    }
  }

  public static void applyWorkspaceRemoval(Context context, WorkspaceNote expected) throws IOException
  {
    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
      throw new IOException("Note unlink requires main thread");
    open(context).removeWorkspaceNote(expected, () -> {
      try { NoteLinks.detachAll(context, expected.id.toString()); }
      catch (JSONException ex) { throw new IOException("Note unlink failed", ex); }
    });
  }

  /** Remove only the exact reviewed local evidence after a durable
   * tombstone checkpoint. Never remove live notes or newer evidence. */
  void clearAcknowledgedDeletions(List<DeletionEvidence> acknowledged) throws IOException
  {
    if (acknowledged.isEmpty()) return;
    synchronized (LOCK)
    {
      Catalog data = load();
      boolean changed = false;
      for (DeletionEvidence evidence : acknowledged)
      {
        String id = evidence.noteId.toString();
        if (!data.notes.containsKey(id) && evidence.equals(data.deletions.get(id)))
        {
          data.deletions.remove(id);
          changed = true;
        }
      }
      if (changed) commit(data);
    }
  }

  public static void clearAcknowledgedDeletions(Context context, List<DeletionEvidence> acknowledged)
      throws IOException
  {
    open(context).clearAcknowledgedDeletions(acknowledged);
  }

  List<DeletionEvidence> deletionEvidence() throws IOException
  {
    synchronized (LOCK) { return List.copyOf(load().deletions.values()); }
  }

  WorkspaceSnapshot workspaceSnapshot() throws IOException
  {
    synchronized (LOCK)
    {
      Catalog catalog = load();
      List<WorkspaceNote> notes = new ArrayList<>();
      for (Note note : catalog.notes.values())
        notes.add(new WorkspaceNote(UUID.fromString(note.id), note.folder, note.title, note.text));
      return new WorkspaceSnapshot(notes, new ArrayList<>(catalog.deletions.values()),
          new ArrayList<>(catalog.folders));
    }
  }

  public static WorkspaceSnapshot workspaceSnapshot(Context context) throws IOException
  {
    return open(context).workspaceSnapshot();
  }

  /** Add an explicitly reviewed Markdown tree without replacing local notes.
   * The complete local catalog snapshot and all source bytes are revalidated
   * before one atomic metadata commit. Re-importing the same source is idempotent. */
  public static int applyMarkdownImport(Context context, WorkspaceSnapshot expected,
      MarkdownImportPlan plan) throws IOException
  {
    if (expected == null || plan == null) throw new IllegalArgumentException("Missing Markdown import review");
    synchronized (LOCK)
    {
      NotesStore store = open(context);
      Catalog catalog = store.load();
      if (expected.notes.size() != catalog.notes.size() ||
          expected.deletions.size() != catalog.deletions.size() ||
          expected.folders.size() != catalog.folders.size() ||
          !new LinkedHashSet<>(expected.folders).equals(catalog.folders) ||
          !new LinkedHashSet<>(expected.deletions).equals(
              new LinkedHashSet<>(catalog.deletions.values())))
        throw new IOException("Local notes changed during Markdown import");
      Set<String> reviewed = new LinkedHashSet<>();
      for (WorkspaceNote item : expected.notes)
      {
        String id = item.id.toString();
        Note old = catalog.notes.get(id);
        if (!reviewed.add(id) || old == null || !old.folder.equals(item.folder) ||
            !old.title.equals(item.title) || !old.text.equals(item.text))
          throw new IOException("Local notes changed during Markdown import");
      }
      if (!plan.destinationFolder.isEmpty() && !catalog.hasFolder(plan.destinationFolder))
        throw new IOException("Markdown import destination changed");

      java.util.TreeMap<String, String> knownFolders = new java.util.TreeMap<>();
      for (String folder : catalog.folders)
      {
        String previous = knownFolders.putIfAbsent(folder.toLowerCase(java.util.Locale.ROOT), folder);
        if (previous != null && !previous.equals(folder))
          throw new IOException("Existing Markdown folders are case-ambiguous");
      }
      List<String> folders = new ArrayList<>(plan.folders);
      folders.sort(Comparator.comparingInt((String value) -> value.split("/", -1).length)
          .thenComparing(Comparator.naturalOrder()));
      boolean changed = false;
      for (String folder : folders)
      {
        WorkspaceMarkdownFile.requireFolder(folder);
        String key = folder.toLowerCase(java.util.Locale.ROOT);
        String existing = knownFolders.putIfAbsent(key, folder);
        if (existing != null && !existing.equals(folder))
          throw new IOException("Markdown import folder conflicts with local storage");
        if (catalog.folders.contains(folder)) continue;
        String parent = parent(folder);
        if (!catalog.hasFolder(parent))
          throw new IOException("Markdown import folder parent is missing");
        catalog.folders.add(folder);
        changed = true;
      }

      Set<String> imported = new LinkedHashSet<>();
      int added = 0;
      for (WorkspaceNote item : plan.notes)
      {
        String id = item.id.toString();
        if (!imported.add(id)) throw new IOException("Duplicate Markdown import identity");
        if (!catalog.hasFolder(item.folder))
          throw new IOException("Markdown import folder is missing");
        Note incoming = new Note(id, item.folder, item.title, item.text, System.currentTimeMillis());
        Note old = catalog.notes.get(id);
        if (old != null)
        {
          if (old.same(incoming)) continue;
          throw new IOException("Markdown import identity conflicts with an existing note");
        }
        if (catalog.deletions.containsKey(id))
          throw new IOException("Markdown import identity has local deletion evidence");
        catalog.notes.put(id, incoming);
        added++;
        changed = true;
      }
      if (changed) store.commit(catalog);
      return added;
    }
  }

  String createFolder(String parent,String name) throws IOException
  {
    synchronized (LOCK)
    {
      Catalog data = load();
      String path = child(parent,name);
      if (!data.hasFolder(parent) || !data.folders.add(path)) throw new IOException("Folder already exists or missing parent");
      commit(data);
      return path;
    }
  }

  String renameFolder(String path,String newName) throws IOException
  {
    synchronized (LOCK)
    {
      Catalog data = load();
      if (!data.folders.contains(path)) throw new IOException("Missing folder");
      String next = child(parent(path),newName);
      if (next.equals(path)) return path;
      if (data.folders.contains(next)) throw new IOException("Folder already exists");
      Catalog updated = new Catalog();
      updated.deletions.putAll(data.deletions);
      for (String item : data.folders)
        updated.folders.add(item.equals(path) || item.startsWith(path+"/") ? next+item.substring(path.length()) : item);
      for (Note note : data.notes.values())
      {
        String folder = note.folder.equals(path) || note.folder.startsWith(path+"/") ?
            next+note.folder.substring(path.length()) : note.folder;
        updated.notes.put(note.id,new Note(note.id,folder,note.title,note.text,note.modified));
      }
      commit(updated);
      return next;
    }
  }

  boolean deleteEmptyFolder(String path) throws IOException
  {
    synchronized (LOCK)
    {
      Catalog data = load();
      if (!data.folders.contains(path)) return false;
      for (String item : data.folders) if (parent(item).equals(path)) return false;
      for (Note note : data.notes.values()) if (note.folder.equals(path)) return false;
      data.folders.remove(path);
      commit(data);
      return true;
    }
  }

  void move(String id,String folder) throws IOException
  {
    synchronized (LOCK)
    {
      Catalog data = load();
      Note note = data.notes.get(id);
      if (note == null || !data.hasFolder(folder)) throw new IOException("Missing note or folder");
      if (!note.folder.equals(folder))
      {
        data.notes.put(id,new Note(id,folder,note.title,note.text,System.currentTimeMillis()));
        commit(data);
      }
    }
  }

  @Nullable byte[] snapshot() throws IOException
  {
    synchronized (LOCK)
    {
      Catalog data = load();
      return data.folders.isEmpty() && data.notes.isEmpty() ? null : encode(data);
    }
  }

  /** One consistent snapshot; logical paths never become filesystem paths.
   * Keep the existing canonical catalog and its stable note IDs intact. */
  public static List<app.organicmaps.workspace.WorkspaceNote> workspaceNotes(Context context) throws IOException
  {
    return workspaceSnapshot(context).notes;
  }

  /** Compare and apply the reviewed live imports in one atomic catalog write.
   * Do not change empty folders, other notes or note identities. No deletions. */
  public static void applyWorkspaceImports(Context context,
      List<app.organicmaps.workspace.WorkspaceNote> expected,
      List<app.organicmaps.workspace.WorkspaceNote> imports) throws IOException
  {
    synchronized (LOCK)
    {
      if (workspaceViews != 0) throw new IOException("Note view is open; synchronization deferred");
      NotesStore store = open(context);
      Catalog catalog = store.load();
      if (expected.size() != catalog.notes.size()) throw new IOException("Local notes changed");
      Set<String> reviewed = new LinkedHashSet<>();
      for (app.organicmaps.workspace.WorkspaceNote item : expected)
      {
        String id = item.id.toString();
        Note old = catalog.notes.get(id);
        if (!reviewed.add(id) || old == null || !old.folder.equals(item.folder) ||
            !old.title.equals(item.title) || !old.text.equals(item.text))
          throw new IOException("Local notes changed");
      }
      Set<String> seen = new LinkedHashSet<>();
      for (app.organicmaps.workspace.WorkspaceNote item : imports)
      {
        String id = item.id.toString();
        if (!seen.add(id)) throw new IOException("Duplicate note import");
        String path = item.folder;
        while (!path.isEmpty())
        {
          catalog.folders.add(path);
          path = parent(path);
        }
        catalog.notes.put(id, new Note(id, item.folder, item.title, item.text, System.currentTimeMillis()));
        catalog.deletions.remove(id);
      }
      if (!imports.isEmpty()) store.commit(catalog);
    }
  }

  public static void validateArchive(byte[] bytes) throws IOException { decode(bytes); }

  /** Scan the exact portable snapshot that will be written to the ZIP. */
  public static Set<String> archiveImageReferences(byte[] bytes) throws IOException
  {
    if(bytes==null) return Set.of();
    Catalog catalog=decode(bytes);
    List<String> bodies=new ArrayList<>(catalog.notes.size());
    for(Note note:catalog.notes.values()) bodies.add(note.text);
    return MarkdownAttachmentArchive.references(bodies);
  }

  void merge(byte[] bytes) throws IOException
  {
    Catalog incoming = decode(bytes);
    synchronized (LOCK)
    {
      Catalog data = load();
      boolean changed = data.folders.addAll(incoming.folders);
      for (Note note : incoming.notes.values())
      {
        String id = note.id;
        Note old = data.notes.get(id);
        if (note.same(old)) continue;
        if (old != null)
        {
          // Deterministic conflict copy: repeated import is idempotent and never overwrites local edits.
          int counter = 0;
          do
          {
            String seed = note.id+"\n"+note.folder+"\n"+(note.title.isEmpty()?"":note.title+"\n")+note.text+"\n"+counter++;
            id = UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
            old = data.notes.get(id);
          }
          while (old != null && !note.same(old));
          if (note.same(old)) continue;
        }
        data.notes.put(id,new Note(id,note.folder,note.title,note.text,note.modified));
        data.deletions.remove(id);
        changed = true;
      }
      if (changed) commit(data);
    }
  }

  @Nullable public static byte[] snapshot(Context context) throws IOException { return open(context).snapshot(); }
  public static void merge(Context context,byte[] bytes) throws IOException { open(context).merge(bytes); }
}
