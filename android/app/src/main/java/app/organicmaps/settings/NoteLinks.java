package app.organicmaps.settings;

import android.content.Context;
import androidx.annotation.Nullable;
import app.organicmaps.R;
import app.organicmaps.routing.MixedRouteLibrary;
import app.organicmaps.sdk.bookmarks.data.BookmarkManager;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONException;

/** Portable UUID reference in the native description or itinerary, not copied text. */
public final class NoteLinks
{
  private static final String PREFIX = "[ExploreSense-note:";
  private static final String UUID = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
  private static final Pattern MARKER = Pattern.compile("(?:^|\\n)\\[ExploreSense-note:("+UUID+")\\]\\z");

  private NoteLinks() {}

  @Nullable public static String id(@Nullable String description)
  {
    if (description == null) return null;
    var match = MARKER.matcher(description);
    return match.find() ? match.group(1) : null;
  }

  public static String description(@Nullable String value)
  {
    if (value == null) return "";
    var match = MARKER.matcher(value);
    return match.find() ? value.substring(0,match.start()) : value;
  }

  public static String withLink(@Nullable String value,@Nullable String id)
  {
    String body = description(value);
    if (id == null) return body;
    if (!id.matches(UUID)) throw new IllegalArgumentException("Invalid note reference");
    return (body.isEmpty() ? "" : body+"\n")+PREFIX+id+"]";
  }

  /** Remove links only; retain native objects, descriptions and canonical note until verified. */
  public static void detachAll(Context context,String noteId) throws IOException,JSONException
  {
    BookmarkManager manager=BookmarkManager.INSTANCE;
    if (manager.isAsyncBookmarksLoadingInProgress()) throw new IOException("Bookmarks loading");
    var categories=new java.util.ArrayDeque<>(manager.getCategories());
    var visited=new java.util.HashSet<Long>();
    while (!categories.isEmpty())
    {
      var category=categories.removeFirst();
      if (!visited.add(category.getId())) continue;
      categories.addAll(manager.getChildrenCategories(category.getId()));
      for (int i=0;i<category.getBookmarksCount();i++)
      {
        long objectId=manager.getBookmarkIdByPosition(category.getId(),i);
        String old=manager.getBookmarkDescription(objectId);
        if (!noteId.equals(id(old))) continue;
        var info=manager.getBookmarkInfo(objectId);
        if (info == null) throw new IOException("Missing bookmark");
        String clean=description(old);
        manager.notifyParametersUpdating(info,info.getName(),info.getIcon(),clean);
        if (!clean.equals(manager.getBookmarkDescription(objectId))) throw new IOException("Bookmark unlink failed");
      }
      for (int i=0;i<category.getTracksCount();i++)
      {
        long objectId=manager.getTrackIdByPosition(category.getId(),i);
        String old=manager.getTrackDescription(objectId);
        if (!noteId.equals(id(old))) continue;
        var track=manager.getTrack(objectId);
        String clean=description(old);
        manager.notifyParametersUpdating(track,track.getName(),track.getColor(),clean);
        if (!clean.equals(manager.getTrackDescription(objectId))) throw new IOException("Track unlink failed");
      }
    }
    MixedRouteLibrary.detachNoteReferences(context,noteId);
    if (!assignedObjects(context,noteId).isEmpty()) throw new IOException("Remaining links");
  }

  /** UI-thread native bookmark access. No cached local numeric object identifiers. */
  public static List<String> assignedObjects(Context context,String noteId) throws IOException,JSONException
  {
    ArrayList<String> result = new ArrayList<>();
    BookmarkManager manager = BookmarkManager.INSTANCE;
    if (manager.isAsyncBookmarksLoadingInProgress()) throw new IOException("Bookmarks loading");
    var categories = new java.util.ArrayDeque<>(manager.getCategories());
    var visited = new java.util.HashSet<Long>();
    while (!categories.isEmpty())
    {
      var category = categories.removeFirst();
      if (!visited.add(category.getId())) continue;
      categories.addAll(manager.getChildrenCategories(category.getId()));
      for (int i = 0; i < category.getBookmarksCount(); ++i)
      {
        long id = manager.getBookmarkIdByPosition(category.getId(),i);
        if (!noteId.equals(id(manager.getBookmarkDescription(id)))) continue;
        var info = manager.getBookmarkInfo(id);
        if (info == null) throw new IOException("Missing bookmark");
        result.add(context.getString(R.string.es_note_target_bookmark,category.getName(),info.getName(),
            String.format(Locale.ROOT,"%.6f, %.6f",info.getLat(),info.getLon())));
      }
      for (int i = 0; i < category.getTracksCount(); ++i)
      {
        long id = manager.getTrackIdByPosition(category.getId(),i);
        if (noteId.equals(id(manager.getTrackDescription(id))))
          result.add(context.getString(R.string.es_note_target_track,category.getName(),manager.getTrack(id).getName()));
      }
    }
    for (var entry : MixedRouteLibrary.list(context))
      if (noteId.equals(id(entry.note)))
        result.add(context.getString(R.string.es_note_target_route,entry.name));
    return result;
  }
}
