package app.organicmaps.workspace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.node.Text;

/** Recognize verified Obsidian-style callout markers without mutating the AST. */
public final class MarkdownCallouts
{
  private MarkdownCallouts() {}
  public enum Kind { NOTE, TIP, INFO, IMPORTANT, WARNING, CAUTION, SUCCESS, QUESTION, EXAMPLE, QUOTE }
  public enum Fold { NONE, EXPANDED, COLLAPSED }
  private static final Pattern MARKER=Pattern.compile("(?<![\\\\])\\[!([A-Za-z]{1,24})\\]([+-])?");
  private static final int MAX=512;

  public static final class Callout
  {
    public final Kind kind;
    public final int markerLength,offset;
    public final Fold fold;
    /** Exact first-line inline nodes; never includes the body. */
    public final List<Node> title;
    private Callout(Kind kind,int markerLength,int offset,Fold fold,List<Node> title)
    {
      this.kind=kind; this.markerLength=markerLength; this.offset=offset;
      this.fold=fold; this.title=List.copyOf(title);
    }

    public boolean collapsed(Map<Integer,Boolean> overrides)
    {
      return fold!=Fold.NONE && overrides.getOrDefault(offset,fold==Fold.COLLAPSED);
    }
  }

  /** UI-thread, view-local state. Offsets are meaningful only for exact source.
   * Do not persist overrides or infer identity across text edits. */
  public static final class FoldState
  {
    private String source;
    private final Map<Integer,Boolean> overrides=new java.util.HashMap<>();

    public void select(String current)
    {
      if(!java.util.Objects.equals(source,current))
      {
        source=current;
        overrides.clear();
      }
    }

    public Map<Integer,Boolean> snapshot() { return Map.copyOf(overrides); }

    public boolean toggle(String reviewed,Callout callout)
    {
      if(source==null || !source.equals(reviewed) || callout.fold==Fold.NONE ||
          callout.offset<0 || callout.offset>=source.length()) return false;
      overrides.put(callout.offset,!callout.collapsed(overrides));
      return true;
    }
  }

  public static final class Plan
  {
    public final Map<Text,Callout> headers;
    public final Map<BlockQuote,Callout> blocks;
    private Plan(Map<Text,Callout> headers,Map<BlockQuote,Callout> blocks)
    {
      this.headers=Collections.unmodifiableMap(headers);
      this.blocks=Collections.unmodifiableMap(blocks);
    }
  }

  private static Kind kind(String name)
  {
    return switch(name.toUpperCase(Locale.ROOT))
    {
      case "NOTE","ABSTRACT","SUMMARY","TLDR" -> Kind.NOTE;
      case "TIP","HINT" -> Kind.TIP;
      case "INFO","TODO" -> Kind.INFO;
      case "IMPORTANT" -> Kind.IMPORTANT;
      case "WARNING","ATTENTION" -> Kind.WARNING;
      case "CAUTION","DANGER","ERROR","BUG","FAILURE","FAIL","MISSING" -> Kind.CAUTION;
      case "SUCCESS","CHECK","DONE" -> Kind.SUCCESS;
      case "QUESTION","HELP","FAQ" -> Kind.QUESTION;
      case "EXAMPLE" -> Kind.EXAMPLE;
      case "QUOTE","CITE" -> Kind.QUOTE;
      default -> null;
    };
  }

  public static Plan prepare(String source,Node document,Function<String,Node> parser)
  {
    Plan empty=new Plan(Map.of(),Map.of());
    if (source.length()>WorkspaceNote.MAX_CHARS) return empty;
    String prefix="ESCalloutSourceQ";
    while(source.contains(prefix))
    {
      prefix+="Q";
      if(prefix.length()>64) return empty;
    }
    List<String> literals=new ArrayList<>();
    List<Callout> candidates=new ArrayList<>();
    StringBuilder tagged=new StringBuilder();
    Matcher m=MARKER.matcher(source);
    int last=0;
    while(m.find())
    {
      Kind type=kind(m.group(1));
      if(type==null || (m.end()<source.length() && !Character.isWhitespace(source.charAt(m.end())))) continue;
      if(candidates.size()>=MAX) return empty;
      tagged.append(source,last,m.start()).append(prefix).append(candidates.size()).append('Z');
      last=m.end();
      Fold fold=switch(m.group(2)==null?"":m.group(2))
      {
        case "+" -> Fold.EXPANDED;
        case "-" -> Fold.COLLAPSED;
        default -> Fold.NONE;
      };
      candidates.add(new Callout(type,m.group().length(),m.start(),fold,List.of()));
      literals.add(m.group());
    }
    if(candidates.isEmpty()) return empty;
    tagged.append(source,last,source.length());
    Map<Text,Callout> headers=new IdentityHashMap<>();
    Map<BlockQuote,Callout> blocks=new IdentityHashMap<>();
    if(!pair(document,parser.apply(tagged.toString()),Pattern.compile(Pattern.quote(prefix)+"([0-9]+)Z"),
        literals,candidates,headers,blocks,0)) return empty;
    return new Plan(headers,blocks);
  }

  private static boolean pair(Node a,Node b,Pattern tokens,List<String> literals,List<Callout> candidates,
      Map<Text,Callout> headers,Map<BlockQuote,Callout> blocks,int depth)
  {
    if(depth>256 || !a.getClass().equals(b.getClass())) return false;
    if(a instanceof Text text && b instanceof Text marked)
    {
      String literal=text.getLiteral(), value=marked.getLiteral();
      Matcher m=tokens.matcher(value);
      StringBuilder restored=new StringBuilder();
      int last=0, first=-1;
      while(m.find())
      {
        int i=Integer.parseInt(m.group(1));
        if(i<0 || i>=literals.size()) return false;
        if(m.start()==0) first=i;
        restored.append(value,last,m.start()).append(literals.get(i));
        last=m.end();
      }
      restored.append(value,last,value.length());
      if(!literal.contentEquals(restored)) return false;
      if(first>=0 && text.getParent() instanceof Paragraph p && p.getFirstChild()==text &&
          p.getParent() instanceof BlockQuote q && q.getFirstChild()==p)
      {
        Callout callout=candidates.get(first);
        int end=callout.markerLength;
        if(literal.length()==end || Character.isWhitespace(literal.charAt(end)))
        {
          List<Node> title=callout.fold==Fold.NONE?List.of():title(p);
          // If the header/body boundary is not represented unambiguously,
          // keep ordinary Markdown rather than hiding potentially useful text.
          if(title!=null)
          {
            callout=new Callout(callout.kind,callout.markerLength,callout.offset,callout.fold,title);
            headers.put(text,callout);
            blocks.put(q,callout);
          }
        }
      }
    }
    Node x=a.getFirstChild(),y=b.getFirstChild();
    while(x!=null && y!=null)
    {
      if(!pair(x,y,tokens,literals,candidates,headers,blocks,depth+1)) return false;
      x=x.getNext(); y=y.getNext();
    }
    return x==null && y==null;
  }
  private static boolean lineBreak(Node node)
  {
    return node instanceof org.commonmark.node.SoftLineBreak ||
        node instanceof org.commonmark.node.HardLineBreak;
  }

  private static boolean singleLine(Node node,int depth)
  {
    if(depth>256 || lineBreak(node)) return false;
    if(node instanceof Text text &&
        (text.getLiteral().indexOf('\n')>=0 || text.getLiteral().indexOf('\r')>=0)) return false;
    if(node instanceof org.commonmark.node.HtmlInline html &&
        (html.getLiteral().indexOf('\n')>=0 || html.getLiteral().indexOf('\r')>=0)) return false;
    for(Node child=node.getFirstChild();child!=null;child=child.getNext())
      if(!singleLine(child,depth+1)) return false;
    return true;
  }

  /** The first paragraph can contain both title and body. Stop at its
   * first direct line break; reject a title spanning a nested line break. */
  private static List<Node> title(Paragraph paragraph)
  {
    List<Node> result=new ArrayList<>();
    for(Node child=paragraph.getFirstChild();child!=null;child=child.getNext())
    {
      if(lineBreak(child)) break;
      if(!singleLine(child,0)) return null;
      result.add(child);
    }
    return result;
  }

}
