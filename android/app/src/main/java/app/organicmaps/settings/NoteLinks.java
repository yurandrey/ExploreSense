package app.organicmaps.settings;

import android.content.Context;
import androidx.annotation.Nullable;
import app.organicmaps.R;
import app.organicmaps.routing.MixedRouteLibrary;
import app.organicmaps.sdk.bookmarks.data.BookmarkManager;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;

/** Portable UUID reference in the native description or itinerary, not copied text. */
public final class NoteLinks
{
  private NoteLinks() {}

  @Nullable public static String id(@Nullable String description)
  { return app.organicmaps.workspace.MarkdownMapLinks.noteId(description); }

  public static String description(@Nullable String value)
  { return app.organicmaps.workspace.MarkdownMapLinks.description(value); }

  public static String withLink(@Nullable String value,@Nullable String id)
  { return app.organicmaps.workspace.MarkdownMapLinks.withNote(value,id); }

  public static String withEditedDescription(String original,String edited)
  { return app.organicmaps.workspace.MarkdownMapLinks.withEditedDescription(original,edited); }

  /** Remove links only; retain native objects, descriptions and canonical note until verified. */
  public static void detachAll(Context context,String noteId) throws IOException,JSONException
  {
    // Preflight the complete bounded native inventory and route library before
    // changing any object. Incomplete inventories must not authorize deletion.
    var reviewed=MapNoteTargets.list();
    MixedRouteLibrary.list(context);
    BookmarkManager manager=BookmarkManager.INSTANCE;
    for (var item : reviewed)
    {
      if (!noteId.equals(id(item.description()))) continue;
      if (manager.isAsyncBookmarksLoadingInProgress()) throw new IOException("Bookmarks loading");
      long objectId=item.nativeId();
      String clean=withLink(item.description(),null);
      if (item.kind()==app.organicmaps.workspace.MarkdownMapLinks.Kind.BOOKMARK)
      {
        var info=manager.getBookmarkInfo(objectId);
        if (info==null || !java.util.Objects.equals(item.description(),manager.getBookmarkDescription(objectId)))
          throw new IOException("Reviewed bookmark changed");
        manager.notifyParametersUpdating(info,info.getName(),info.getIcon(),clean);
        if (!clean.equals(manager.getBookmarkDescription(objectId))) throw new IOException("Bookmark unlink failed");
      }
      else if (item.kind()==app.organicmaps.workspace.MarkdownMapLinks.Kind.TRACK)
      {
        var track=manager.getTrack(objectId);
        if (track==null || !java.util.Objects.equals(item.description(),manager.getTrackDescription(objectId)))
          throw new IOException("Reviewed track changed");
        manager.notifyParametersUpdating(track,track.getName(),track.getColor(),clean);
        if (!clean.equals(manager.getTrackDescription(objectId))) throw new IOException("Track unlink failed");
      }
      else throw new IOException("Unsupported map object");
    }
    MixedRouteLibrary.detachNoteReferences(context,noteId);
    if (!assignedObjects(context,noteId).isEmpty()) throw new IOException("Remaining links");
  }

  /** UI-thread native bookmark access. No cached local numeric object identifiers. */
  public static List<String> assignedObjects(Context context,String noteId) throws IOException,JSONException
  {
    ArrayList<String> result = new ArrayList<>();
    for (var item : MapNoteTargets.list())
    {
      if (!noteId.equals(id(item.description()))) continue;
      if (item.kind()==app.organicmaps.workspace.MarkdownMapLinks.Kind.BOOKMARK)
        result.add(context.getString(R.string.es_note_target_bookmark,item.category(),item.name(),item.detail()));
      else if (item.kind()==app.organicmaps.workspace.MarkdownMapLinks.Kind.TRACK)
        result.add(context.getString(R.string.es_note_target_track,item.category(),item.name()));
    }
    for (var entry : MixedRouteLibrary.list(context))
      if (noteId.equals(id(entry.note)))
        result.add(context.getString(R.string.es_note_target_route,entry.name));
    return result;
  }
}
