package app.organicmaps.settings;

import android.content.Context;
import android.net.Uri;
import app.organicmaps.backup.LocalBackupDocuments;
import app.organicmaps.workspace.MarkdownImageStore;
import app.organicmaps.workspace.MarkdownPortableZip;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Explicit local SAF package I/O. Only private temporary ZIPs are deleted. */
final class MarkdownPortableDocuments
{
  private MarkdownPortableDocuments() {}

  private static MarkdownImageStore images(Context context) throws IOException
  {
    return new MarkdownImageStore(new File(context.getNoBackupFilesDir(),"exploresense-notes"));
  }

  private static void requireLocal(Uri uri) throws IOException
  {
    if(!LocalBackupDocuments.isLocal(uri)) throw new IOException("Local document required");
  }

  private static File stage(Context context,Uri source) throws IOException
  {
    requireLocal(source);
    File file=File.createTempFile("markdown-import-",".zip",context.getCacheDir());
    boolean success=false;
    try
    {
      try(InputStream in=context.getContentResolver().openInputStream(source);
          FileOutputStream out=new FileOutputStream(file))
      {
        if(in==null) throw new IOException("Cannot read Markdown package");
        byte[] buffer=new byte[32768];
        long total=0;
        int n;
        while((n=in.read(buffer))!=-1)
        {
          if(n>MarkdownPortableZip.MAX_ARCHIVE-total) throw new IOException("Markdown package size limit");
          out.write(buffer,0,n);
          total+=n;
        }
        out.getFD().sync();
      }
      success=true;
      return file;
    }
    finally { if(!success) file.delete(); }
  }

  static void exportAll(Context context,Uri destination) throws IOException
  {
    requireLocal(destination);
    var snapshot=NotesStore.workspaceSnapshot(context);
    File file=File.createTempFile("markdown-export-",".zip",context.getCacheDir());
    try
    {
      try(FileOutputStream stream=new FileOutputStream(file);
          ZipOutputStream zip=new ZipOutputStream(stream))
      {
        MarkdownPortableZip.write(zip,snapshot.notes,snapshot.folders,images(context));
        zip.finish();
        stream.getFD().sync();
      }
      if(file.length()>MarkdownPortableZip.MAX_ARCHIVE) throw new IOException("Markdown package size limit");
      try(ZipFile zip=new ZipFile(file))
      { MarkdownPortableZip.inspect(zip,""); }
      // Only a completed and independently verified private package is copied.
      LocalBackupDocuments.writeVerified(context,destination,file);
    }
    finally { file.delete(); }
  }

  static MarkdownPortableZip.Plan preview(Context context,Uri source,String destination) throws IOException
  {
    File file=stage(context,source);
    try(ZipFile zip=new ZipFile(file))
    { return MarkdownPortableZip.inspect(zip,destination); }
    finally { file.delete(); }
  }

  static int commit(Context context,Uri source,MarkdownPortableZip.Plan reviewed,
      NotesStore.WorkspaceSnapshot expected) throws IOException
  {
    File file=stage(context,source);
    try(ZipFile zip=new ZipFile(file))
    {
      // Re-read and verify the source after the user confirms the preview.
      // No note becomes visible before all its package images are installed.
      MarkdownPortableZip.install(zip,reviewed,images(context));
      return NotesStore.applyMarkdownImport(context,expected,reviewed.notes());
    }
    finally { file.delete(); }
  }
}
