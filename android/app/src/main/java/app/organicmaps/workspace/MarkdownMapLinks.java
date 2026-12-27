package app.organicmaps.workspace;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/** Typed map references and portable native-description metadata.
 * Numeric native IDs are never serialized in Markdown. */
public final class MarkdownMapLinks
{
  private MarkdownMapLinks() {}
  public enum Kind { BOOKMARK, TRACK, ROUTE }
  public record Ref(Kind kind,UUID id) {}
  private static final String UUID_TEXT="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
  private static final Pattern LINK=Pattern.compile("es-map:(bookmark|track|route):("+UUID_TEXT+")");
  private static final Pattern NOTE=Pattern.compile("(?:^|\\n)\\[ExploreSense-note:("+UUID_TEXT+")\\]\\z");
  private static final Pattern OBJECT=Pattern.compile("(?:^|\\n)\\[ExploreSense-object:("+UUID_TEXT+")\\]\\z");

  public static Ref parse(String destination)
  {
    if(destination==null || destination.length()>80) return null;
    var m=LINK.matcher(destination);
    if(!m.matches()) return null;
    Kind kind=switch(m.group(1))
    {
      case "bookmark" -> Kind.BOOKMARK;
      case "track" -> Kind.TRACK;
      default -> Kind.ROUTE;
    };
    return new Ref(kind,UUID.fromString(m.group(2)));
  }

  public static String destination(Ref ref)
  { return "es-map:"+ref.kind().name().toLowerCase(java.util.Locale.ROOT)+":"+ref.id(); }

  public static String link(Ref ref,String label)
  {
    return MarkdownNoteLinks.literalLink(label,destination(ref));
  }

  private static String raw(String value) { return value==null?"":value; }

  public static String noteId(String value)
  {
    var m=NOTE.matcher(raw(value));
    return m.find()?m.group(1):null;
  }

  private static String withoutNote(String value)
  {
    String text=raw(value);
    var m=NOTE.matcher(text);
    return m.find()?text.substring(0,m.start()):text;
  }

  public static UUID objectId(String value)
  {
    var m=OBJECT.matcher(withoutNote(value));
    return m.find()?UUID.fromString(m.group(1)):null;
  }

  public static String description(String value)
  {
    String body=withoutNote(value);
    var m=OBJECT.matcher(body);
    return m.find()?body.substring(0,m.start()):body;
  }

  private static String append(String body,String kind,String id)
  { return (body.isEmpty()?"":body+"\n")+"[ExploreSense-"+kind+":"+id+"]"; }

  public static String withNote(String value,String noteId)
  {
    String body=withoutNote(value);
    if(noteId==null) return body;
    if(!noteId.matches(UUID_TEXT)) throw new IllegalArgumentException("Invalid note reference");
    return append(body,"note",noteId);
  }

  /** Preserve existing object identity and association when editing user text. */
  public static String withEditedDescription(String original,String edited)
  {
    String result=description(edited);
    UUID id=objectId(original);
    if(id!=null) result=append(result,"object",id.toString());
    return withNote(result,noteId(original));
  }

  /** An identity is assigned only on explicit request; never replaced. */
  public static String withObject(String value,UUID id)
  {
    java.util.Objects.requireNonNull(id);
    UUID existing=objectId(value);
    if(existing!=null)
    {
      if(!existing.equals(id)) throw new IllegalArgumentException("Object identity already assigned");
      return raw(value);
    }
    return withNote(append(withoutNote(value),"object",id.toString()),noteId(value));
  }

  public record Target(Kind kind,UUID id,long nativeId) {}

  /** Duplicate UUIDs, including across object types, are not guessed.
   * Routes have an independent existing UUID namespace. */
  public static Target resolve(Ref ref,List<Target> targets)
  {
    Target result=null;
    for(Target target:targets)
    {
      if(!ref.id().equals(target.id())) continue;
      if((ref.kind()==Kind.ROUTE)!=(target.kind()==Kind.ROUTE)) continue;
      if(result!=null) return null;
      result=target;
    }
    return result!=null && result.kind()==ref.kind()?result:null;
  }
}
