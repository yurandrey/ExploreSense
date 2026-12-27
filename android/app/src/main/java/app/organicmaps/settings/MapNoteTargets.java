package app.organicmaps.settings;

import app.organicmaps.sdk.bookmarks.data.BookmarkManager;
import app.organicmaps.workspace.MarkdownMapLinks;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** Main-thread native catalog access. Numeric IDs are transient picker data. */
public final class MapNoteTargets
{
  private MapNoteTargets() {}
  public record Item(MarkdownMapLinks.Kind kind,long nativeId,long categoryId,
      String category,String name,String description,String detail) {}

  public static List<Item> list() throws IOException
  {
    if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper())
      throw new IOException("Native object access requires UI thread");
    var manager=BookmarkManager.INSTANCE;
    if(manager.isAsyncBookmarksLoadingInProgress()) throw new IOException("Bookmarks loading");
    var queue=new ArrayDeque<>(manager.getCategories());
    var categories=new HashSet<Long>();
    var bookmarks=new HashSet<Long>();
    var tracks=new HashSet<Long>();
    List<Item> items=new ArrayList<>();
    while(!queue.isEmpty())
    {
      var category=queue.removeFirst();
      if(!categories.add(category.getId())) continue;
      if(categories.size()>10000) throw new IOException("Category limit");
      queue.addAll(manager.getChildrenCategories(category.getId()));
      for(int i=0;i<category.getBookmarksCount();i++)
      {
        long id=manager.getBookmarkIdByPosition(category.getId(),i);
        var info=manager.getBookmarkInfo(id);
        if(info==null || !bookmarks.add(id) || items.size()>=10000)
          throw new IOException("Ambiguous or oversized bookmark inventory");
        items.add(new Item(MarkdownMapLinks.Kind.BOOKMARK,id,category.getId(),
            category.getName(),info.getName(),manager.getBookmarkDescription(id),
            String.format(java.util.Locale.ROOT,"%.7f, %.7f",info.getLat(),info.getLon())));
      }
      for(int i=0;i<category.getTracksCount();i++)
      {
        long id=manager.getTrackIdByPosition(category.getId(),i);
        var track=manager.getTrack(id);
        if(track==null || !tracks.add(id) || items.size()>=10000)
          throw new IOException("Ambiguous or oversized track inventory");
        items.add(new Item(MarkdownMapLinks.Kind.TRACK,id,category.getId(),
            category.getName(),track.getName(),manager.getTrackDescription(id),track.getLength().toString()));
      }
    }
    if(manager.isAsyncBookmarksLoadingInProgress()) throw new IOException("Bookmarks loading");
    for(Item item:items)
      if(MarkdownMapLinks.ambiguousMetadata(item.description()))
        throw new IOException("Ambiguous map object metadata");
    return List.copyOf(items);
  }

  private static List<MarkdownMapLinks.Target> identities(List<Item> items)
  {
    List<MarkdownMapLinks.Target> targets=new ArrayList<>();
    for(Item item:items)
    {
      UUID id=MarkdownMapLinks.objectId(item.description());
      if(id!=null) targets.add(new MarkdownMapLinks.Target(item.kind(),id,item.nativeId()));
    }
    return targets;
  }

  public static MarkdownMapLinks.Target resolve(MarkdownMapLinks.Ref ref) throws IOException
  { return MarkdownMapLinks.resolve(ref,identities(list())); }

  /** Recheck the reviewed native object before an explicitly requested UUID
   * assignment. No automatic repair of duplicated identities. */
  public static MarkdownMapLinks.Ref identify(Item reviewed) throws IOException
  {
    List<Item> fresh=list();
    if(!fresh.contains(reviewed)) throw new IOException("Selected object changed");
    UUID id=MarkdownMapLinks.objectId(reviewed.description());
    if(id==null)
    {
      id=UUID.randomUUID();
      String value=MarkdownMapLinks.withObject(reviewed.description(),id);
      var manager=BookmarkManager.INSTANCE;
      if(reviewed.kind()==MarkdownMapLinks.Kind.BOOKMARK)
      {
        var info=manager.getBookmarkInfo(reviewed.nativeId());
        if(info==null || !java.util.Objects.equals(reviewed.description(),
            manager.getBookmarkDescription(reviewed.nativeId())))
          throw new IOException("Bookmark changed");
        manager.notifyParametersUpdating(info,info.getName(),info.getIcon(),value);
        if(!value.equals(manager.getBookmarkDescription(reviewed.nativeId())))
          throw new IOException("Bookmark identity not verified");
      }
      else if(reviewed.kind()==MarkdownMapLinks.Kind.TRACK)
      {
        var track=manager.getTrack(reviewed.nativeId());
        if(track==null || !java.util.Objects.equals(reviewed.description(),
            manager.getTrackDescription(reviewed.nativeId())))
          throw new IOException("Track changed");
        manager.notifyParametersUpdating(track,track.getName(),track.getColor(),value);
        if(!value.equals(manager.getTrackDescription(reviewed.nativeId())))
          throw new IOException("Track identity not verified");
      }
      else throw new IOException("Unsupported native target");
    }
    var ref=new MarkdownMapLinks.Ref(reviewed.kind(),id);
    var target=resolve(ref);
    if(target==null || target.nativeId()!=reviewed.nativeId())
      throw new IOException("Object identity missing or ambiguous");
    return ref;
  }
}
