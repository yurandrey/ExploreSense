package app.organicmaps.workspace;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/** Immutable, read-only plan for an explicit import of an ordinary Markdown tree.
 * Managed filenames retain their UUIDs. Ordinary files receive a stable local
 * identity derived from the selected tree and relative path. */
public final class MarkdownImportPlan
{
  public static final int MAX_FILES = 10000;
  public static final int MAX_ENTRIES = 30000;
  public static final long MAX_TOTAL_BYTES = 16L * 1024 * 1024;

  public static final class SourceFile
  {
    public final String folder, name, documentId;
    private final byte[] data;

    public SourceFile(String folder, String name, String documentId, byte[] data)
    {
      this.folder = folder;
      this.name = name;
      this.documentId = documentId;
      this.data = data == null ? null : data.clone();
    }

    public byte[] data() { return data == null ? null : data.clone(); }
  }

  public final String sourceRoot, destinationFolder, sourceFingerprint;
  public final List<WorkspaceNote> notes;
  public final List<String> folders, paths;
  public final long totalBytes;

  private MarkdownImportPlan(String sourceRoot, String destinationFolder, String fingerprint,
      List<WorkspaceNote> notes, List<String> folders, List<String> paths, long totalBytes)
  {
    this.sourceRoot = sourceRoot;
    this.destinationFolder = destinationFolder;
    sourceFingerprint = fingerprint;
    this.notes = List.copyOf(notes);
    this.folders = List.copyOf(folders);
    this.paths = List.copyOf(paths);
    this.totalBytes = totalBytes;
  }

  private static void writeString(DataOutputStream out, String value) throws IOException
  {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    out.writeInt(bytes.length);
    out.write(bytes);
  }

  private static UUID generatedId(String root, String path) throws IOException
  {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (DataOutputStream out = new DataOutputStream(bytes))
    {
      writeString(out, "ExploreSense-Markdown-import-v1");
      writeString(out, root);
      writeString(out, path);
    }
    return UUID.nameUUIDFromBytes(bytes.toByteArray());
  }

  private static String targetFolder(String destination, String relative) throws IOException
  {
    WorkspaceMarkdownFile.requireFolder(destination);
    WorkspaceMarkdownFile.requireFolder(relative);
    String result = destination.isEmpty() ? relative :
        relative.isEmpty() ? destination : destination + "/" + relative;
    WorkspaceMarkdownFile.requireFolder(result);
    return result;
  }

  private static void addFolder(TreeMap<String, String> paths, String folder) throws IOException
  {
    if (folder.isEmpty()) return;
    WorkspaceMarkdownFile.requireFolder(folder);
    String key = folder.toLowerCase(Locale.ROOT);
    String previous = paths.putIfAbsent(key, folder);
    if (previous != null && !previous.equals(folder))
      throw new IOException("Case-ambiguous Markdown import folder");
  }

  public static MarkdownImportPlan prepare(String sourceRoot, String destinationFolder,
      List<String> sourceFolders, List<SourceFile> sourceFiles) throws IOException
  {
    if (sourceRoot == null || sourceRoot.trim().isEmpty() || sourceRoot.length() > 8192 ||
        sourceFolders == null || sourceFiles == null ||
        sourceFolders.size() + sourceFiles.size() > MAX_ENTRIES ||
        sourceFiles.size() > MAX_FILES)
      throw new IOException("Markdown import limits");

    for (String folder : sourceFolders)
      if (folder == null) throw new IOException("Invalid imported folder");
    for (SourceFile file : sourceFiles)
      if (file == null || file.folder == null || file.name == null ||
          file.documentId == null || file.documentId.isEmpty() || file.documentId.length() > 4096 ||
          file.data == null)
        throw new IOException("Invalid Markdown import file");

    WorkspaceMarkdownFile.requireFolder(destinationFolder);
    TreeMap<String, String> folderPaths = new TreeMap<>();
    TreeMap<String, String> sourcePathKeys = new TreeMap<>();
    TreeSet<String> targetFolders = new TreeSet<>();
    if (!destinationFolder.isEmpty())
    {
      String current = destinationFolder;
      while (!current.isEmpty())
      {
        addFolder(folderPaths, current);
        targetFolders.add(current);
        int slash = current.lastIndexOf('/');
        current = slash < 0 ? "" : current.substring(0, slash);
      }
    }

    List<String> orderedFolders = new ArrayList<>(sourceFolders);
    orderedFolders.sort(Comparator.naturalOrder());
    Set<String> seenFolders = new HashSet<>();
    for (String relative : orderedFolders)
    {
      WorkspaceMarkdownFile.requireFolder(relative);
      if (relative.isEmpty() || !seenFolders.add(relative.toLowerCase(Locale.ROOT)))
        throw new IOException("Duplicate or invalid imported folder");
      String target = targetFolder(destinationFolder, relative);
      addFolder(folderPaths, target);
      targetFolders.add(target);
      String current = target;
      while (!current.isEmpty())
      {
        int slash = current.lastIndexOf('/');
        current = slash < 0 ? "" : current.substring(0, slash);
        if (!current.isEmpty())
        {
          addFolder(folderPaths, current);
          targetFolders.add(current);
        }
      }
    }

    List<SourceFile> orderedFiles = new ArrayList<>(sourceFiles);
    orderedFiles.sort(Comparator.comparing((SourceFile file) -> file.folder)
        .thenComparing(file -> file.name));
    List<WorkspaceNote> notes = new ArrayList<>();
    List<String> paths = new ArrayList<>();
    Set<UUID> identities = new HashSet<>();
    Set<String> documentIds = new HashSet<>();
    long total = 0;
    for (SourceFile file : orderedFiles)
    {
      if (file == null || file.folder == null || file.name == null ||
          file.documentId == null || file.documentId.isEmpty() || file.documentId.length() > 4096 ||
          file.data == null)
        throw new IOException("Invalid Markdown import file");
      if (!documentIds.add(file.documentId)) throw new IOException("Duplicate Markdown document identity");
      WorkspaceMarkdownFile.requireFolder(file.folder);
      WorkspaceMarkdownFile.requireComponent(file.name);
      if (!WorkspaceMarkdownFile.markdown(file.name))
        throw new IOException("Unsupported Markdown import file");
      String relativePath = file.folder.isEmpty() ? file.name : file.folder + "/" + file.name;
      String pathKey = relativePath.toLowerCase(Locale.ROOT);
      if (sourcePathKeys.putIfAbsent(pathKey, relativePath) != null)
        throw new IOException("Duplicate Markdown import path");
      if (file.data.length > WorkspaceMarkdownFile.MAX_BYTES ||
          file.data.length > MAX_TOTAL_BYTES - total)
        throw new IOException("Markdown import size limit");
      total += file.data.length;
      String target = targetFolder(destinationFolder, file.folder);
      addFolder(folderPaths, target);
      if (!target.isEmpty()) targetFolders.add(target);
      String current = target;
      while (!current.isEmpty())
      {
        int slash = current.lastIndexOf('/');
        current = slash < 0 ? "" : current.substring(0, slash);
        if (!current.isEmpty())
        {
          addFolder(folderPaths, current);
          targetFolders.add(current);
        }
      }

      UUID managedId = WorkspaceMarkdownFile.identity(file.name);
      WorkspaceNote note;
      try
      {
        if (managedId != null)
          note = WorkspaceMarkdownFile.decode(target, file.name, file.data);
        else
        {
          String title = file.name.substring(0, file.name.length() - 3);
          note = new WorkspaceNote(generatedId(sourceRoot, relativePath), target, title,
              WorkspaceMarkdownFile.decodeBody(file.data));
        }
      }
      catch (IllegalArgumentException ex) { throw new IOException("Invalid imported note",ex); }
      if (!identities.add(note.id)) throw new IOException("Duplicate Markdown note identity");
      notes.add(note);
      paths.add(relativePath);
    }

    ByteArrayOutputStream fingerprintBytes = new ByteArrayOutputStream();
    try (DataOutputStream out = new DataOutputStream(fingerprintBytes))
    {
      writeString(out, sourceRoot);
      writeString(out, destinationFolder);
      out.writeInt(orderedFolders.size());
      for (String folder : orderedFolders) writeString(out, folder);
      out.writeInt(orderedFiles.size());
      for (SourceFile file : orderedFiles)
      {
        writeString(out, file.folder);
        writeString(out, file.name);
        writeString(out, file.documentId);
        writeString(out, WorkspaceRevision.sha256(file.data));
      }
    }
    String fingerprint = WorkspaceRevision.sha256(fingerprintBytes.toByteArray());
    return new MarkdownImportPlan(sourceRoot, destinationFolder, fingerprint, notes,
        new ArrayList<>(targetFolders), paths, total);
  }

  public boolean sameSource(MarkdownImportPlan other)
  {
    return other != null && sourceRoot.equals(other.sourceRoot) &&
        destinationFolder.equals(other.destinationFolder) &&
        sourceFingerprint.equals(other.sourceFingerprint);
  }
}
