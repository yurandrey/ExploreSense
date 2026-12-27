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
  public record Ref(Kind kind,UUID id,String fingerprint)
  {
    public Ref
    {
      java.util.Objects.requireNonNull(kind);
      java.util.Objects.requireNonNull(id);
      if(kind==Kind.ROUTE ? fingerprint==null || !HASH.matcher(fingerprint).matches() :
          fingerprint!=null) throw new IllegalArgumentException("Invalid route fingerprint");
    }
    public Ref(Kind kind,UUID id) { this(kind,id,null); }
  }
  private static final String UUID_TEXT="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
  private static final Pattern HASH=Pattern.compile("[0-9a-f]{64}");
  private static final Pattern LINK=Pattern.compile("es-map:(bookmark|track|route):("+UUID_TEXT+")(?::([0-9a-f]{64}))?");
  private static final Pattern NOTE=Pattern.compile("(?:^|\\n)\\[ExploreSense-note:("+UUID_TEXT+")\\]\\z");
  private static final Pattern OBJECT=Pattern.compile("(?:^|\\n)\\[ExploreSense-object:("+UUID_TEXT+")\\]\\z");

  public static Ref parse(String destination)
  {
    if(destination==null || destination.length()>150) return null;
    var m=LINK.matcher(destination);
    if(!m.matches()) return null;
    Kind kind=switch(m.group(1))
    {
      case "bookmark" -> Kind.BOOKMARK;
      case "track" -> Kind.TRACK;
      default -> Kind.ROUTE;
    };
    if((kind==Kind.ROUTE)!=(m.group(3)!=null)) return null;
    return new Ref(kind,UUID.fromString(m.group(2)),m.group(3));
  }

  public static String destination(Ref ref)
  {
    return "es-map:"+ref.kind().name().toLowerCase(java.util.Locale.ROOT)+":"+ref.id()+
        (ref.fingerprint()==null?"":":"+ref.fingerprint());
  }

  /** Route identity is additionally tied to exact saved coordinates and modes.
   * Renaming or editing the attached note does not alter this fingerprint. */
  public static String routeFingerprint(double[] coordinates,String[] modes)
  {
    if(coordinates.length<4 || coordinates.length%2!=0 || modes.length!=coordinates.length/2-1)
      throw new IllegalArgumentException("Invalid route geometry");
    StringBuilder canonical=new StringBuilder("ES-route-link-1\n");
    for(double value:coordinates)
    {
      if(!Double.isFinite(value)) throw new IllegalArgumentException("Invalid route coordinate");
      canonical.append(Double.toHexString(value==0?0:value)).append('\n');
    }
    canonical.append("--\n");
    for(String mode:modes)
    {
      if(mode==null || !mode.matches("[A-Z_0-9]+")) throw new IllegalArgumentException("Invalid route mode");
      canonical.append(mode).append('\n');
    }
    return WorkspaceRevision.sha256(canonical.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
  }

  /** Stable identity for an imported conflicting itinerary. Distinct original
   * UUIDs must remain distinct even if their contents happen to match.
   * Length-prefixed UTF-16 fields prevent concatenation ambiguity. */
  public static UUID routeConflictId(UUID original,String fingerprint,String name,String note)
  {
    java.util.Objects.requireNonNull(original);
    java.util.Objects.requireNonNull(name);
    java.util.Objects.requireNonNull(note);
    if(fingerprint==null || !HASH.matcher(fingerprint).matches())
      throw new IllegalArgumentException("Invalid route fingerprint");
    String key="ES-route-conflict-1:"+original+":"+fingerprint+":"+
        name.length()+":"+name+":"+note.length()+":"+note;
    byte[] data=new byte[key.length()*2];
    for(int i=0;i<key.length();i++)
    {
      char unit=key.charAt(i);
      data[2*i]=(byte)(unit>>>8);
      data[2*i+1]=(byte)unit;
    }
    String hash=WorkspaceRevision.sha256(data);
    // RFC 9562 custom UUID version 8, RFC variant.
    long msb=Long.parseUnsignedLong(hash.substring(0,16),16);
    long lsb=Long.parseUnsignedLong(hash.substring(16,32),16);
    return new UUID((msb&0xffffffffffff0fffL)|0x8000L,
        (lsb&0x3fffffffffffffffL)|0x8000000000000000L);
  }

  public static boolean matchesRoute(Ref ref,UUID id,String fingerprint)
  {
    return ref.kind()==Kind.ROUTE && ref.id().equals(id) && ref.fingerprint().equals(fingerprint);
  }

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

  /** Native XML readers may trim trailing whitespace. Reserve these exact
   * terminal lines even before that normalization takes place. */
  public static boolean reservedDescriptionSuffix(String value)
  {
    String text=raw(value).trim();
    return NOTE.matcher(text).find() || OBJECT.matcher(text).find();
  }

  /** Only a single object marker followed by at most one note marker is
   * canonical. A second terminal marker must not silently acquire authority
   * when a link is removed or an exported description is trimmed. */
  public static boolean ambiguousMetadata(String value)
  {
    return reservedDescriptionSuffix(description(value));
  }

  /** Preserve existing object identity and association when editing user text. */
  public static String withEditedDescription(String original,String edited)
  {
    if(ambiguousMetadata(original) || reservedDescriptionSuffix(edited))
      throw new IllegalArgumentException("Ambiguous or reserved description metadata");
    String result=raw(edited);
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
    if(ref.kind()==Kind.ROUTE) return null;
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
