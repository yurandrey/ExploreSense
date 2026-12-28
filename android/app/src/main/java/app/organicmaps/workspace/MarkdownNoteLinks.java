package app.organicmaps.workspace;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.Text;

/** Local logical-note links only. Never resolves a filesystem path or URL
 * into an external document. Source text is never rewritten by navigation. */
public final class MarkdownNoteLinks
{
  private MarkdownNoteLinks() {}
  private static final int MAX_LINKS = 2048;
  private static final long MAX_SCAN_CHARS = 16L * 1024 * 1024;
  private static final Pattern UUID_TEXT = Pattern.compile(
      "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
  private static final Pattern WIKI = Pattern.compile("(?<![!\\\\])\\[\\[((?:[^\\[\\]\\\\\\r\\n]|\\\\\\|){1,2048})\\]\\]");

  public static final class Ref
  {
    public final String target, label;
    public final boolean wiki;
    private Ref(String target, String label, boolean wiki)
    {
      this.target = target; this.label = label; this.wiki = wiki;
    }
  }

  public static final class Piece
  {
    public final int start, end, sourceStart, sourceEnd;
    public final Ref ref;
    private Piece(int start,int end,int sourceStart,int sourceEnd,Ref ref)
    { this.start=start; this.end=end; this.sourceStart=sourceStart; this.sourceEnd=sourceEnd; this.ref=ref; }
  }

  public static final class Plan
  {
    public final Map<Text,List<Piece>> wiki;
    public final Map<Link,Ref> links;
    private Plan(Map<Text,List<Piece>> wiki, Map<Link,Ref> links)
    {
      this.wiki=Collections.unmodifiableMap(wiki);
      this.links=Collections.unmodifiableMap(links);
    }

    public List<Ref> references()
    {
      List<Ref> result = new ArrayList<>(links.values());
      for (var pieces:wiki.values()) for (Piece piece:pieces) result.add(piece.ref);
      return List.copyOf(result);
    }
  }

  private static UUID uuid(String text)
  {
    return UUID_TEXT.matcher(text).matches() ? UUID.fromString(text) : null;
  }

  private static boolean safe(String value)
  {
    if (value.isEmpty() || value.length()>2048 || !value.equals(value.trim())) return false;
    for (int i=0;i<value.length();i++)
      if (Character.isISOControl(value.charAt(i)) || "\\:#?<>[]|".indexOf(value.charAt(i))>=0)
        return false;
    return true;
  }

  private static Ref wiki(String text)
  {
    int pipe=text.indexOf('|');
    String target=(pipe<0?text:text.substring(0,pipe)).trim();
    String label=pipe<0?target:text.substring(pipe+1).trim();
    if (!safe(target) || label.isEmpty() || label.indexOf('|')>=0 ||
        label.codePoints().anyMatch(Character::isISOControl)) return null;
    return new Ref(target,label,true);
  }

  private static Ref markdown(String destination)
  {
    if (MarkdownMapLinks.parse(destination)!=null) return new Ref(destination,"",false);
    if (destination.startsWith("note:"))
      return uuid(destination.substring(5)) == null ? null : new Ref(destination,"",false);
    try
    {
      URI uri=new URI(destination);
      if (uri.isAbsolute() || uri.getRawAuthority()!=null || uri.getRawQuery()!=null ||
          uri.getRawFragment()!=null) return null;
      String path=uri.getPath();
      if (path==null || path.startsWith("/") || path.indexOf('\uFFFD')>=0 ||
          path.indexOf('%')>=0 || !safe(path) || !WorkspaceMarkdownFile.markdown(path)) return null;
      return new Ref(path,"",false);
    }
    catch (URISyntaxException ex) { return null; }
  }

  private static boolean insideLink(Node node)
  {
    for (Node p=node.getParent();p!=null;p=p.getParent())
      if (p instanceof Link || p instanceof Image) return true;
    return false;
  }

  public static Plan prepare(String source, Node document, Function<String,Node> parser)
  {
    Map<Link,Ref> normal=new IdentityHashMap<>();
    // Iterative traversal avoids stack overflow on a deeply nested input.
    for (Node node=document;node!=null;)
    {
      if (node instanceof Link link && !insideLink(link))
      {
        Ref ref=markdown(link.getDestination());
        if (ref!=null) normal.put(link,ref);
        if (normal.size()>MAX_LINKS) throw new IllegalArgumentException("Note link limit");
      }
      if (node.getFirstChild()!=null) node=node.getFirstChild();
      else
      {
        while (node!=null && node.getNext()==null) node=node.getParent();
        if (node!=null) node=node.getNext();
      }
    }
    List<String> literals=new ArrayList<>();
    List<Ref> refs=new ArrayList<>();
    List<int[]> offsets=new ArrayList<>();
    String prefix="ESWikiSourceTokenQ";
    while (source.contains(prefix))
    {
      prefix+="Q";
      if (prefix.length()>64) return new Plan(Map.of(),normal);
    }
    Matcher matches=WIKI.matcher(source);
    StringBuilder tagged=new StringBuilder();
    int last=0;
    while (matches.find())
    {
      Ref ref=wiki(matches.group(1).replace("\\|","|"));
      if (ref==null) continue;
      if (refs.size()+normal.size()>=MAX_LINKS) throw new IllegalArgumentException("Note link limit");
      tagged.append(source,last,matches.start()).append(prefix).append(refs.size()).append('Z');
      last=matches.end();
      refs.add(ref); literals.add(matches.group().replace("\\|","|"));
      offsets.add(new int[]{matches.start(),matches.end()});
    }
    if (refs.isEmpty()) return new Plan(Map.of(),normal);
    tagged.append(source,last,source.length());
    Map<Text,List<Piece>> verified=new IdentityHashMap<>();
    if (!pair(document,parser.apply(tagged.toString()),literals,refs,
        offsets,Pattern.compile(Pattern.quote(prefix)+"([0-9]+)Z"),verified,0)) verified.clear();
    return new Plan(verified,normal);
  }

  private static boolean pair(Node original, Node tagged, List<String> literals, List<Ref> refs,
      List<int[]> offsets,Pattern tokens, Map<Text,List<Piece>> verified, int depth)
  {
    if (depth>256 || !original.getClass().equals(tagged.getClass())) return false;
    if (original instanceof Text a && tagged instanceof Text b)
    {
      String literal=a.getLiteral(), marked=b.getLiteral();
      Matcher m=tokens.matcher(marked);
      StringBuilder restored=new StringBuilder();
      List<Piece> pieces=new ArrayList<>();
      int last=0;
      while (m.find())
      {
        int i=Integer.parseInt(m.group(1));
        if (i<0 || i>=refs.size()) return false;
        restored.append(marked,last,m.start());
        int start=restored.length();
        restored.append(literals.get(i));
        pieces.add(new Piece(start,restored.length(),offsets.get(i)[0],offsets.get(i)[1],refs.get(i)));
        last=m.end();
      }
      restored.append(marked,last,marked.length());
      if (!literal.contentEquals(restored)) return false;
      if (!pieces.isEmpty() && !insideLink(a)) verified.put(a,List.copyOf(pieces));
    }
    Node a=original.getFirstChild(), b=tagged.getFirstChild();
    while (a!=null && b!=null)
    {
      if (!pair(a,b,literals,refs,offsets,tokens,verified,depth+1)) return false;
      a=a.getNext(); b=b.getNext();
    }
    return a==null && b==null;
  }

  /** Verified source intervals for the live editor. Simple inline links are
   * proven by a paired parse; unsupported labels stay editable as source. */
  public record Inline(int start,int end,String label,Ref ref) {}
  private static final Pattern SIMPLE_LINK=Pattern.compile(
      "(?<![!\\\\])\\[((?:\\\\[^\\r\\n]|[^\\[\\]\\\\\\r\\n]){1,512})\\]\\(([^()\\s\\\\<>]{1,2048})\\)");

  private static String literalLabel(String source)
  {
    StringBuilder label=new StringBuilder();
    for(int i=0;i<source.length();i++)
    {
      char c=source.charAt(i);
      if(c=='\\' && i+1<source.length())
      {
        char next=source.charAt(i+1);
        if(next>=33 && next<=47 || next>=58 && next<=64 ||
            next>=91 && next<=96 || next>=123 && next<=126)
        {
          label.append(next);
          i++;
          continue;
        }
      }
      label.append(c);
    }
    return label.toString();
  }

  public static List<Inline> inline(String source,Function<String,Node> parser)
  {
    if(source==null || source.length()>WorkspaceNote.MAX_CHARS) return List.of();
    Node original=parser.apply(source);
    Plan plan=prepare(source,original,parser);
    List<Inline> result=new ArrayList<>();
    for(var pieces:plan.wiki.values())
      for(var piece:pieces)
        result.add(new Inline(piece.sourceStart,piece.sourceEnd,piece.ref.label,piece.ref));
    String prefix="ESLiveLinkSourceQ";
    while(source.contains(prefix))
    {
      prefix+="Q";
      if(prefix.length()>64) return List.of();
    }
    List<Inline> candidates=new ArrayList<>();
    Matcher matcher=SIMPLE_LINK.matcher(source);
    StringBuilder tagged=new StringBuilder();
    int last=0;
    while(matcher.find())
    {
      Ref ref=markdown(matcher.group(2));
      if(ref==null) continue;
      if(candidates.size()>=MAX_LINKS) return List.of();
      tagged.append(source,last,matcher.start(1)).append(prefix).append(candidates.size()).append('Z');
      last=matcher.start(1);
      candidates.add(new Inline(matcher.start(),matcher.end(),literalLabel(matcher.group(1)),ref));
    }
    if(!candidates.isEmpty())
    {
      tagged.append(source,last,source.length());
      List<Inline> verified=new ArrayList<>();
      if(pairInline(original,parser.apply(tagged.toString()),plan,candidates,
          Pattern.compile(Pattern.quote(prefix)+"([0-9]+)Z"),verified,0))
        result.addAll(verified);
    }
    result.sort(java.util.Comparator.comparingInt(Inline::start));
    for(int i=1;i<result.size();i++)
      if(result.get(i-1).end()>result.get(i).start()) return List.of();
    return List.copyOf(result);
  }

  private static boolean pairInline(Node a,Node b,Plan plan,List<Inline> candidates,
      Pattern tokens,List<Inline> verified,int depth)
  {
    if(depth>256 || !a.getClass().equals(b.getClass())) return false;
    if(a instanceof Text x && b instanceof Text y)
    {
      Matcher m=tokens.matcher(y.getLiteral());
      String restored=m.replaceAll("");
      if(!x.getLiteral().equals(restored)) return false;
      m.reset();
      if(m.find() && m.start()==0 && a.getParent() instanceof Link link &&
          b.getParent() instanceof Link marked && a.getNext()==null && link.getFirstChild()==a)
      {
        int i=Integer.parseInt(m.group(1));
        if(i<0 || i>=candidates.size()) return false;
        Inline candidate=candidates.get(i);
        Ref ref=plan.links.get(link);
        if(!m.find() && ref!=null && ref.target.equals(candidate.ref.target) &&
            link.getDestination().equals(marked.getDestination()) &&
            x.getLiteral().equals(candidate.label))
          verified.add(new Inline(candidate.start,candidate.end,candidate.label,ref));
      }
    }
    Node x=a.getFirstChild(),y=b.getFirstChild();
    while(x!=null && y!=null)
    {
      if(!pairInline(x,y,plan,candidates,tokens,verified,depth+1)) return false;
      x=x.getNext();y=y.getNext();
    }
    return x==null && y==null;
  }

  public enum Status { FOUND, MISSING, AMBIGUOUS }
  public static final class Resolution
  {
    public final Status status;
    public final WorkspaceNote note;
    private Resolution(Status status,WorkspaceNote note) { this.status=status; this.note=note; }
  }

  public static final class Index
  {
    private final Map<UUID,WorkspaceNote> ids=new HashMap<>();
    private final Map<String,List<WorkspaceNote>> names=new HashMap<>(), paths=new HashMap<>(),
        markdownPaths=new HashMap<>();
    private final List<WorkspaceNote> notes;

    public Index(List<WorkspaceNote> notes) throws IOException
    {
      if (notes.size()>10000) throw new IOException("Note link index limit");
      this.notes=List.copyOf(notes);
      for (WorkspaceNote note:notes)
      {
        if (ids.put(note.id,note)!=null) throw new IOException("Duplicate note identity");
        if (!note.title.isEmpty())
        {
          add(names,note.title,note);
          // A title containing a slash is not a folder-qualified path.
          // Such notes remain reachable through their stable UUID.
          if (note.title.indexOf('/')<0)
          {
            add(paths,path(note.folder,note.title),note);
            add(markdownPaths,path(note.folder,note.title+".md"),note);
          }
        }
        try { add(markdownPaths,path(note.folder,WorkspaceMarkdownFile.filename(note)),note); }
        catch (IOException ignored) { /* Not a portable filename; UUID still works. */ }
      }
    }

    private static void add(Map<String,List<WorkspaceNote>> map,String key,WorkspaceNote note)
    {
      List<WorkspaceNote> matches=map.computeIfAbsent(key,k->new ArrayList<>());
      if (!matches.contains(note)) matches.add(note);
    }

    private static Resolution one(List<WorkspaceNote> candidates)
    {
      if (candidates==null || candidates.isEmpty()) return new Resolution(Status.MISSING,null);
      if (candidates.size()!=1) return new Resolution(Status.AMBIGUOUS,null);
      return new Resolution(Status.FOUND,candidates.get(0));
    }

    private Resolution byId(UUID id)
    {
      WorkspaceNote note=ids.get(id);
      return new Resolution(note==null?Status.MISSING:Status.FOUND,note);
    }

    public Resolution resolve(String sourceFolder,Ref ref)
    {
      String target=ref.target;
      if (!ref.wiki)
      {
        if (MarkdownMapLinks.parse(target)!=null) return new Resolution(Status.MISSING,null);
        if (target.startsWith("note:")) return byId(uuid(target.substring(5)));
        return one(markdownPaths.get(normalize(sourceFolder,target)));
      }
      UUID id=uuid(target);
      if (id!=null) return byId(id);
      if (target.startsWith("./") || target.startsWith("../"))
        return one(paths.get(normalize(sourceFolder,target)));
      if (target.indexOf('/')>=0)
        return one(paths.get(normalize("",target.startsWith("/")?target.substring(1):target)));
      Resolution nearby=one(paths.get(path(sourceFolder,target)));
      return nearby.status!=Status.MISSING?nearby:one(names.get(target));
    }

    /** One source per backlink, independent of how often the link occurs.
     * Reject over-limit scans rather than reporting a partial result. */
    public List<WorkspaceNote> backlinks(UUID target,Function<String,Node> parser) throws IOException
    {
      if (!ids.containsKey(target)) return List.of();
      long chars=0;
      List<WorkspaceNote> result=new ArrayList<>();
      for (WorkspaceNote source:notes)
      {
        chars+=source.text.length();
        if (chars>MAX_SCAN_CHARS) throw new IOException("Backlink scan limit");
        if (source.id.equals(target)) continue;
        Plan plan=prepare(source.text,parser.apply(source.text),parser);
        for (Ref ref:plan.references())
        {
          Resolution resolved=resolve(source.folder,ref);
          if (resolved.status==Status.FOUND && resolved.note.id.equals(target))
          {
            result.add(source); break;
          }
        }
      }
      return List.copyOf(result);
    }
  }

  private static String path(String folder,String name)
  {
    return folder.isEmpty()?name:folder+"/"+name;
  }

  private static String normalize(String folder,String relative)
  {
    List<String> parts=new ArrayList<>();
    if (!folder.isEmpty()) Collections.addAll(parts,folder.split("/",-1));
    for (String part:relative.split("/",-1))
    {
      if (part.isEmpty()) return null;
      if (part.equals(".")) continue;
      if (part.equals(".."))
      {
        if (parts.isEmpty()) return null;
        parts.remove(parts.size()-1);
      }
      else parts.add(part);
    }
    return parts.isEmpty()?null:String.join("/",parts);
  }

  /** Stable note link with an escaped literal label. No title is a path. */
  public static String stableLink(UUID id,String label)
  {
    return literalLink(label,"note:"+id);
  }

  static String literalLink(String label,String destination)
  {
    StringBuilder result=new StringBuilder("[");
    for (int i=0;i<label.length();i++)
    {
      char c=label.charAt(i);
      if (Character.isISOControl(c)) throw new IllegalArgumentException("Invalid note link label");
      if ("!\"#$%&'()*+,-./:;<=>?@[\\]^_\u0060{|}~".indexOf(c)>=0) result.append('\\');
      result.append(c);
    }
    return result.append("](").append(destination).append(')').toString();
  }
}
