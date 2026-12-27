package app.organicmaps.workspace;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Private, immutable emergency editor drafts. Independent of the note
 * catalog, backups and workspace publication. A verified newer draft must
 * exist before its predecessor can be retired. */
public final class MarkdownDraftStore
{
  private static final int MAGIC=0x45534431;
  private static final int MAX_BYTES=2*(WorkspaceNote.MAX_CHARS+2048+200+64)+128;
  private static final int MAX_ENTRIES=64;
  private static final Object LOCK=new Object();
  private final File root;

  public record Draft(UUID note,String base,String folder,String title,String text)
  {
    public Draft
    {
      Objects.requireNonNull(note);
      Objects.requireNonNull(base);
      Objects.requireNonNull(folder);
      Objects.requireNonNull(title);
      Objects.requireNonNull(text);
      if(!base.equals("new") && !base.equals("unknown") && !WorkspaceRevision.validHash(base) ||
          folder.length()>2048 || title.length()>200 || text.length()>WorkspaceNote.MAX_CHARS)
        throw new IllegalArgumentException("Invalid emergency draft");
    }

    /** Only an exact saved baseline may be resumed under its original UUID.
     * Deletion evidence is checked separately by the catalog caller. */
    public boolean matches(WorkspaceNote current)
    {
      return current==null?base.equals("new"):
          note.equals(current.id) && base.equals(WorkspaceRevision.sha256(current.encode()));
    }

    public boolean alreadySaved(WorkspaceNote current)
    {
      return current!=null && note.equals(current.id) && folder.equals(current.folder) &&
          title.trim().equals(current.title) && text.equals(current.text);
    }
  }

  public record Saved(UUID token,Draft draft)
  {
    public Saved { Objects.requireNonNull(token); Objects.requireNonNull(draft); }
  }
  public record Inventory(List<Saved> drafts,int unreadable)
  {
    public Inventory { drafts=List.copyOf(drafts); }
  }

  public MarkdownDraftStore(File notesDirectory) throws IOException
  {
    root=new File(notesDirectory.getCanonicalFile(),"drafts");
    verifyRoot();
  }

  private void verifyRoot() throws IOException
  {
    if(!root.equals(root.getCanonicalFile()) || root.exists() && !root.isDirectory())
      throw new IOException("Invalid draft directory");
  }

  private File file(UUID token) throws IOException
  {
    Objects.requireNonNull(token);
    verifyRoot();
    File target=new File(root,token+".draft");
    if(!target.equals(target.getCanonicalFile())) throw new IOException("Invalid draft path");
    return target;
  }

  private static void uuid(DataOutputStream out,UUID id) throws IOException
  { out.writeLong(id.getMostSignificantBits()); out.writeLong(id.getLeastSignificantBits()); }

  private static UUID uuid(DataInputStream in) throws IOException
  { return new UUID(in.readLong(),in.readLong()); }

  // Preserve even a temporarily invalid UTF-16 editor draft. Canonical note
  // validation still applies when the user eventually saves it.
  private static void string(DataOutputStream out,String value) throws IOException
  { out.writeInt(value.length()); out.writeChars(value); }

  private static String string(DataInputStream in,int max) throws IOException
  {
    int length=in.readInt();
    if(length<0 || length>max || length>in.available()/2) throw new IOException("Invalid draft length");
    char[] chars=new char[length];
    for(int i=0;i<length;i++) chars[i]=in.readChar();
    return new String(chars);
  }

  private static byte[] encode(Saved saved) throws IOException
  {
    ByteArrayOutputStream bytes=new ByteArrayOutputStream();
    try(DataOutputStream out=new DataOutputStream(bytes))
    {
      out.writeInt(MAGIC);
      uuid(out,saved.token());
      Draft draft=saved.draft();
      uuid(out,draft.note());
      string(out,draft.base());
      string(out,draft.folder());
      string(out,draft.title());
      string(out,draft.text());
    }
    byte[] payload=bytes.toByteArray();
    bytes.write(WorkspaceRevision.sha256(payload).getBytes(StandardCharsets.US_ASCII));
    if(bytes.size()>MAX_BYTES) throw new IOException("Draft size limit");
    return bytes.toByteArray();
  }

  private static Saved decode(byte[] bytes) throws IOException
  {
    if(bytes.length<104 || bytes.length>MAX_BYTES) throw new IOException("Invalid draft size");
    int end=bytes.length-64;
    byte[] payload=Arrays.copyOf(bytes,end);
    if(!WorkspaceRevision.sha256(payload).equals(new String(bytes,end,64,StandardCharsets.US_ASCII)))
      throw new IOException("Draft checksum mismatch");
    try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(payload)))
    {
      if(in.readInt()!=MAGIC) throw new IOException("Unknown draft format");
      UUID token=uuid(in),note=uuid(in);
      Draft draft=new Draft(note,string(in,64),string(in,2048),string(in,200),string(in,WorkspaceNote.MAX_CHARS));
      if(in.read()!=-1) throw new IOException("Trailing draft data");
      return new Saved(token,draft);
    }
    catch(IllegalArgumentException ex) { throw new IOException("Invalid emergency draft",ex); }
  }

  private static byte[] readBytes(File file) throws IOException
  {
    if(!file.isFile() || file.length()>MAX_BYTES) throw new IOException("Missing or oversized draft");
    try(FileInputStream in=new FileInputStream(file))
    {
      ByteArrayOutputStream out=new ByteArrayOutputStream();
      byte[] buffer=new byte[8192];
      int n;
      while((n=in.read(buffer))!=-1)
      {
        if(n>MAX_BYTES-out.size()) throw new IOException("Draft size limit");
        out.write(buffer,0,n);
      }
      return out.toByteArray();
    }
  }

  public Saved read(UUID token) throws IOException
  {
    synchronized(LOCK)
    {
      Saved saved=decode(readBytes(file(token)));
      if(!token.equals(saved.token())) throw new IOException("Draft identity mismatch");
      return saved;
    }
  }

  private File[] entries() throws IOException
  {
    verifyRoot();
    if(!root.exists()) return new File[0];
    File[] entries=root.listFiles();
    if(entries==null || entries.length>MAX_ENTRIES+1) throw new IOException("Draft inventory limit");
    return entries;
  }

  public Inventory list() throws IOException
  {
    synchronized(LOCK)
    {
      List<Saved> result=new ArrayList<>();
      int unreadable=0;
      for(File entry:entries())
      {
        String name=entry.getName();
        if(!name.endsWith(".draft")) continue;
        try
        {
          UUID token=UUID.fromString(name.substring(0,name.length()-6));
          if(!name.equals(token+".draft")) throw new IOException("Noncanonical draft name");
          result.add(read(token));
        }
        catch(IOException | IllegalArgumentException ex) { unreadable++; }
      }
      result.sort(Comparator.comparing(s->s.token().toString()));
      return new Inventory(result,unreadable);
    }
  }

  /** No existing draft is overwritten, even if it belongs to the same note. */
  public Saved save(Draft draft) throws IOException
  {
    synchronized(LOCK)
    {
      if(entries().length>=MAX_ENTRIES) throw new IOException("Draft capacity limit");
      if(!root.isDirectory() && !root.mkdirs() && !root.isDirectory())
        throw new IOException("Cannot create draft directory");
      Saved saved=new Saved(UUID.randomUUID(),draft);
      File target=file(saved.token());
      byte[] data=encode(saved);
      File stage=File.createTempFile("draft-",".part",root);
      try
      {
        try(FileOutputStream out=new FileOutputStream(stage))
        { out.write(data); out.getFD().sync(); }
        if(!Arrays.equals(data,readBytes(stage)) || !saved.equals(decode(data)) ||
            target.exists() || !stage.renameTo(target))
          throw new IOException("Draft publication failed");
        if(!saved.equals(read(saved.token()))) throw new IOException("Draft readback failed");
        return saved;
      }
      finally { if(stage.exists()) stage.delete(); }
    }
  }

  /** Retire only the reviewed immutable record, not another editor's draft.
   * Corrupt records are preserved for explicit external recovery. */
  public void remove(Saved reviewed) throws IOException
  {
    synchronized(LOCK)
    {
      File target=file(reviewed.token());
      if(!target.exists()) return;
      if(!reviewed.equals(read(reviewed.token())) || !target.delete())
        throw new IOException("Draft removal not verified");
    }
  }
}
