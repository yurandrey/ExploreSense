package app.organicmaps.backup;

import android.content.Context;
import android.net.Uri;
import app.organicmaps.routing.MixedRouteLibrary;
import app.organicmaps.settings.NotesStore;
import app.organicmaps.workspace.MarkdownAttachmentArchive;
import app.organicmaps.workspace.MarkdownImageStore;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.json.JSONException;

/** Portable v1/v2/v3/v4 backup: settings JSON, optional KMZ, named mixed itineraries and notes.
 * All I/O is on the storage worker. No arbitrary extraction paths. */
public final class UserDataArchive
{
  private static final long MIB = 1024L * 1024L;
  private static final long MAX_ARCHIVE = 256 * MIB;
  private static final long MAX_KML_TOTAL = 512 * MIB;
  private static final long MAX_KML_ENTRY = 128 * MIB;
  private static final int MAX_KML_ENTRIES = 2048;
  private static final byte[] FORMAT = "ExploreSense-user-data-v1\n".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] FORMAT_V2 = "ExploreSense-user-data-v2\n".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] FORMAT_V3 = "ExploreSense-user-data-v3\n".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] FORMAT_V4 = "ExploreSense-user-data-v4\n".getBytes(StandardCharsets.US_ASCII);
  private UserDataArchive() {}

  private static MarkdownImageStore images(Context context) throws IOException
  {
    return new MarkdownImageStore(new File(context.getNoBackupFilesDir(),"exploresense-notes"));
  }

  private static long transfer(InputStream input, OutputStream output, long limit, CRC32 crc)
      throws IOException
  {
    if (input == null || limit < 0) throw new IOException("Missing input or size limit");
    byte[] buffer = new byte[32768];
    long total = 0;
    int count;
    while ((count = input.read(buffer)) != -1)
    {
      if (count > limit - total) throw new IOException("Archive size limit");
      output.write(buffer, 0, count);
      if (crc != null) crc.update(buffer, 0, count);
      total += count;
    }
    return total;
  }

  private static long copyEntry(ZipFile zip, ZipEntry entry, OutputStream output, long limit)
      throws IOException
  {
    if (entry.isDirectory() || entry.getSize() < 0 || entry.getSize() > limit || entry.getCrc() < 0)
      throw new IOException("Invalid ZIP entry");
    CRC32 crc = new CRC32();
    try (InputStream input = zip.getInputStream(entry))
    {
      long count = transfer(input, output, limit, crc);
      if (count != entry.getSize() || crc.getValue() != entry.getCrc())
        throw new IOException("ZIP checksum mismatch");
      return count;
    }
  }

  private static byte[] readEntry(ZipFile zip, ZipEntry entry, long max) throws IOException
  {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    copyEntry(zip, entry, out, max);
    return out.toByteArray();
  }

  private static void writeEntry(ZipOutputStream zip, String name, byte[] data) throws IOException
  {
    zip.putNextEntry(new ZipEntry(name));
    zip.write(data);
    zip.closeEntry();
  }

  /** Repack only bounded KML entries into fixed names; native code never sees
   * the original ZIP paths, extra fields or ambiguous central directory. */
  static void normalizeKmz(File source, File target) throws IOException
  {
    try (ZipFile input = new ZipFile(source);
         ZipOutputStream output = new ZipOutputStream(new FileOutputStream(target)))
    {
      Enumeration<? extends ZipEntry> entries = input.entries();
      Set<String> names = new HashSet<>();
      long total = 0;
      int count = 0;
      while (entries.hasMoreElements())
      {
        ZipEntry entry = entries.nextElement();
        String name = entry.getName();
        if (!names.add(name) || names.size() > MAX_KML_ENTRIES ||
            name.isEmpty() || name.length() > 512 || name.startsWith("/") ||
            name.indexOf('\\') >= 0 || name.indexOf(':') >= 0)
          throw new IOException("Invalid KMZ member");
        String path = entry.isDirectory() && name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
        for (String part : path.split("/", -1))
          if (part.isEmpty() || "..".equals(part) || ".".equals(part))
            throw new IOException("Invalid KMZ path");
        if (entry.isDirectory())
        {
          if (!"files/".equals(name)) throw new IOException("Unknown directory");
          continue;
        }
        if (!name.toLowerCase(Locale.ROOT).endsWith(".kml"))
          throw new IOException("Unsupported KMZ payload");
        // Preserve the internal document name, not the untrusted file name.
        output.putNextEntry(new ZipEntry("category_" + (++count) + ".kml"));
        total += copyEntry(input, entry, output, Math.min(MAX_KML_ENTRY, MAX_KML_TOTAL - total));
        output.closeEntry();
      }
      if (count == 0) throw new IOException("Empty KMZ");
    }
    if (target.length() <= 0 || target.length() > MAX_ARCHIVE)
      throw new IOException("Normalized archive exceeds limit");
  }

  /** Build the complete archive before the document picker can create a destination. */
  public static File prepareExport(Context context, byte[] settings, File kmz)
      throws IOException, JSONException
  {
    SettingsArchive.validateBytes(settings);
    byte[] routes = MixedRouteLibrary.snapshot(context);
    byte[] notes = NotesStore.snapshot(context);
    Set<String> attachments=NotesStore.archiveImageReferences(notes);
    File normalized = null;
    File staged = File.createTempFile("es-export-", ".zip", context.getCacheDir());
    boolean success = false;
    try
    {
      if (kmz != null)
      {
        File canonical = kmz.getCanonicalFile();
        if (!canonical.isFile() ||
            !canonical.getPath().startsWith(context.getCacheDir().getCanonicalPath() + File.separator) ||
            canonical.length() <= 0 || canonical.length() > MAX_ARCHIVE)
          throw new IOException("Invalid native export");
        normalized = File.createTempFile("es-normalized-", ".kmz", context.getCacheDir());
        normalizeKmz(canonical, normalized);
      }
      try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(staged)))
      {
        writeEntry(zip, "format.txt", !attachments.isEmpty() ? FORMAT_V4 :
            notes != null ? FORMAT_V3 : routes == null ? FORMAT : FORMAT_V2);
        writeEntry(zip, "settings.json", settings);
        if (routes != null) writeEntry(zip, "mixed_routes.json", routes);
        if (notes != null) writeEntry(zip, "notes.json", notes);
        if (!attachments.isEmpty()) MarkdownAttachmentArchive.write(zip,images(context),attachments);
        if (normalized != null)
        {
          zip.putNextEntry(new ZipEntry("bookmarks.kmz"));
          try (InputStream in = new FileInputStream(normalized))
          {
            transfer(in, zip, MAX_ARCHIVE, null);
          }
          zip.closeEntry();
        }
      }
      if (staged.length() <= 0 || staged.length() > MAX_ARCHIVE)
        throw new IOException("Invalid archive size");
      success = true;
      return staged;
    }
    finally
    {
      if (!success) staged.delete();
      if (normalized != null) normalized.delete();
    }
  }

  public static final class RestoreResult
  {
    public final File kmz;
    public final boolean routesIncluded, notesIncluded;
    private RestoreResult(File kmz, boolean routesIncluded, boolean notesIncluded)
    {
      this.kmz = kmz;
      this.routesIncluded = routesIncluded;
      this.notesIncluded = notesIncluded;
    }
  }

  /** Settings have been staged but an additive merge failed. No KMZ import was submitted. */
  public static final class PartialRestoreException extends IOException
  {
    public PartialRestoreException(Exception cause) { super("Data restore incomplete", cause); }
  }

  /** Verify all payloads before applying anything. Existing data is not deleted.
   * The settings stage, itinerary atomic write and native KMZ import are separate transactions. */
  public static RestoreResult prepareRestore(Context context, Uri source) throws IOException, JSONException
  {
    if (!SettingsArchive.isLocalDocument(source)) throw new IOException("Not local storage");
    File staged = File.createTempFile("es-restore-", ".zip", context.getCacheDir());
    try
    {
      try (InputStream in = context.getContentResolver().openInputStream(source);
           OutputStream out = new FileOutputStream(staged))
      {
        transfer(in, out, MAX_ARCHIVE, null);
      }
      return restoreStaged(context,staged);
    }
    finally { staged.delete(); }
  }

  /** Internal restore from an already staged archive, shared with integration tests. */
  static RestoreResult restoreStaged(Context context, File staged) throws IOException, JSONException
  {
    if (!staged.isFile() || staged.length() <= 0 || staged.length() > MAX_ARCHIVE)
      throw new IOException("Invalid archive size");
    File nested = null;
    File result = null;
    boolean success = false;
    try
    {
      byte[] settings;
      byte[] routes = null, notes = null;
      try (ZipFile zip = new ZipFile(staged))
      {
        Set<String> names = new HashSet<>();
        boolean hasAttachments=false;
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements())
        {
          ZipEntry entry = entries.nextElement();
          String name = entry.getName();
          boolean attachment=MarkdownImageStore.validReference(name);
          hasAttachments|=attachment;
          if (entry.isDirectory() || !names.add(name) || names.size()>1029 ||
              !(attachment || "format.txt".equals(name) || "settings.json".equals(name) || "bookmarks.kmz".equals(name) ||
                "mixed_routes.json".equals(name) || "notes.json".equals(name)))
            throw new IOException("Unknown or duplicate archive entry");
        }
        if (!names.contains("format.txt") || !names.contains("settings.json"))
          throw new IOException("Missing archive metadata");
        byte[] version = readEntry(zip, zip.getEntry("format.txt"), 128);
        boolean hasRoutes = names.contains("mixed_routes.json"), hasNotes = names.contains("notes.json");
        boolean v4=Arrays.equals(FORMAT_V4,version);
        if (!(Arrays.equals(FORMAT, version) && !hasRoutes && !hasNotes && !hasAttachments) &&
            !(Arrays.equals(FORMAT_V2, version) && hasRoutes && !hasNotes && !hasAttachments) &&
            !(Arrays.equals(FORMAT_V3, version) && hasNotes && !hasAttachments) &&
            !(v4 && hasNotes && hasAttachments))
          throw new IOException("Unsupported archive version");
        if (hasNotes)
        {
          notes = readEntry(zip,zip.getEntry("notes.json"),NotesStore.MAX_ARCHIVE_BYTES);
          NotesStore.validateArchive(notes);
        }
        Set<String> refs=v4?NotesStore.archiveImageReferences(notes):Set.of();
        if(v4) MarkdownAttachmentArchive.verify(zip,refs);
        if (hasRoutes)
        {
          routes = readEntry(zip, zip.getEntry("mixed_routes.json"), MixedRouteLibrary.MAX_BYTES);
          MixedRouteLibrary.decode(routes);
        }
        settings = readEntry(zip, zip.getEntry("settings.json"), 64 * 1024);
        SettingsArchive.validateBytes(settings);
        if (names.contains("bookmarks.kmz"))
        {
          nested = File.createTempFile("es-nested-", ".kmz", context.getCacheDir());
          try (OutputStream out = new FileOutputStream(nested))
          {
            copyEntry(zip, zip.getEntry("bookmarks.kmz"), out, MAX_ARCHIVE);
          }
          result = File.createTempFile("es-import-", ".kmz", context.getCacheDir());
          normalizeKmz(nested, result);
        }
        // All archive payloads validated. Publish immutable image bytes before
        // any settings or note merge can expose restored references.
        if(v4) MarkdownAttachmentArchive.install(zip,images(context),refs);
      }
      SettingsArchive.stageBytes(context, settings);
      if (routes != null)
      {
        try { MixedRouteLibrary.merge(context, routes); }
        catch (IOException | JSONException | RuntimeException ex) { throw new PartialRestoreException(ex); }
      }
      if (notes != null)
      {
        try { NotesStore.merge(context,notes); }
        catch (IOException | RuntimeException ex) { throw new PartialRestoreException(ex); }
      }
      success = true;
      return new RestoreResult(result, routes != null, notes != null);
    }
    finally
    {
      if (nested != null) nested.delete();
      if (!success && result != null) result.delete();
    }
  }
}
