package app.organicmaps.workspace;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;

/** Local, bounded search over saved notes. No persistent index, network,
 * source mutation or interpretation of YAML metadata. */
public final class MarkdownNoteSearch
{
  private MarkdownNoteSearch() {}
  private static final long MAX_SOURCE=16L*1024*1024;
  private static final int MAX_TAGS=4096, MAX_TERMS=24;
  public static final int MAX_QUERY=512, MAX_RESULTS=100;
  private static final Pattern TAG=Pattern.compile(
      "(?<![\\p{L}\\p{M}\\p{N}_/#\\\\])#([\\p{L}\\p{M}\\p{N}_-]+(?:/[\\p{L}\\p{M}\\p{N}_-]+)*)(?![\\p{L}\\p{M}\\p{N}_/#-])");
  public record Hit(WorkspaceNote note,String preview,int rank) {}
  public record Result(List<Hit> hits,int total,List<String> tags)
  {
    public Result { hits=List.copyOf(hits); tags=List.copyOf(tags); }
  }
  private record Entry(WorkspaceNote note,String title,String folder,String body,Set<String> tags) {}

  private static String fold(String value)
  {
    return Normalizer.normalize(value,Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
  }

  private static Node next(Node node,boolean descend)
  {
    if(descend && node.getFirstChild()!=null) return node.getFirstChild();
    while(node!=null && node.getNext()==null) node=node.getParent();
    return node==null?null:node.getNext();
  }

  private static boolean excluded(Node node)
  {
    return node instanceof Code || node instanceof FencedCodeBlock || node instanceof IndentedCodeBlock ||
        node instanceof HtmlBlock || node instanceof HtmlInline || node instanceof Link || node instanceof Image;
  }

  private static Set<String> tags(String source,Parser parser) throws IOException
  {
    // CommonMark 0.13 lacks offsets. Tag only source occurrences that survive
    // a paired parse as literal text outside excluded nodes. Escapes and
    // entity-generated hashes cannot become tags.
    String prefix="ESNoteTagSourceQ";
    while(source.contains(prefix))
    {
      prefix+="Q";
      if(prefix.length()>64) return Set.of();
    }
    var matcher=TAG.matcher(source);
    List<String> literals=new ArrayList<>();
    StringBuilder tagged=new StringBuilder();
    int last=0;
    while(matcher.find())
    {
      if(matcher.group(1).length()>128) continue;
      if(literals.size()>=MAX_TAGS) throw new IOException("Note tag limit");
      tagged.append(source,last,matcher.start()).append(prefix).append(literals.size()).append('Z');
      literals.add(matcher.group());
      last=matcher.end();
    }
    if(literals.isEmpty()) return Set.of();
    tagged.append(source,last,source.length());
    Set<String> result=new TreeSet<>();
    if(!pair(parser.parse(source),parser.parse(tagged.toString()),
        Pattern.compile(Pattern.quote(prefix)+"([0-9]+)Z"),literals,result,false,0)) return Set.of();
    return Set.copyOf(result);
  }

  private static boolean pair(Node a,Node b,Pattern tokens,List<String> literals,
      Set<String> result,boolean skip,int depth)
  {
    if(depth>256 || !a.getClass().equals(b.getClass())) return false;
    skip|=excluded(a);
    if(a instanceof Text text && b instanceof Text marked)
    {
      String value=marked.getLiteral();
      var m=tokens.matcher(value);
      StringBuilder restored=new StringBuilder();
      int last=0;
      List<String> local=new ArrayList<>();
      while(m.find())
      {
        int i=Integer.parseInt(m.group(1));
        if(i<0 || i>=literals.size()) return false;
        restored.append(value,last,m.start()).append(literals.get(i));
        local.add(fold(literals.get(i).substring(1)));
        last=m.end();
      }
      restored.append(value,last,value.length());
      if(!text.getLiteral().contentEquals(restored)) return false;
      if(!skip) result.addAll(local);
    }
    Node x=a.getFirstChild(),y=b.getFirstChild();
    while(x!=null && y!=null)
    {
      if(!pair(x,y,tokens,literals,result,skip,depth+1)) return false;
      x=x.getNext(); y=y.getNext();
    }
    return x==null && y==null;
  }

  public static final class Index
  {
    private final List<Entry> entries;
    private final List<String> tags;

    public Index(List<WorkspaceNote> notes) throws IOException
    {
      if(notes.size()>10000) throw new IOException("Search note limit");
      var parser=Parser.builder().extensions(
          List.of(TablesExtension.create(),StrikethroughExtension.create())).build();
      List<Entry> built=new ArrayList<>();
      Set<String> all=new TreeSet<>();
      Set<UUID> ids=new HashSet<>();
      long chars=0;
      try
      {
        for(var note:notes)
        {
          if(!ids.add(note.id)) throw new IOException("Duplicate search note");
          chars+=(long)note.text.length()+note.title.length()+note.folder.length();
          if(chars>MAX_SOURCE) throw new IOException("Search source limit");
          Set<String> found=tags(note.text,parser);
          all.addAll(found);
          if(all.size()>MAX_TAGS) throw new IOException("Search tag limit");
          built.add(new Entry(note,fold(note.title),fold(note.folder),fold(note.text),found));
        }
      }
      catch(RuntimeException | StackOverflowError ex) { throw new IOException("Cannot index notes",ex); }
      entries=List.copyOf(built); tags=List.copyOf(all);
    }

    /** Whitespace-separated AND terms; #tag is an exact tag filter.
     * Plain terms match title, folder or raw Markdown body. */
    public Result search(String query) throws IOException
    {
      if(query==null || query.length()>MAX_QUERY) throw new IOException("Search query limit");
      String normalized=fold(query).trim();
      String[] terms=normalized.isEmpty()?new String[0]:normalized.split("\\s+");
      if(terms.length>MAX_TERMS) throw new IOException("Search term limit");
      List<Hit> hits=new ArrayList<>();
      for(Entry entry:entries)
      {
        int rank=0;
        boolean match=true;
        for(String term:terms)
        {
          if(term.startsWith("#"))
          {
            if(!entry.tags.contains(term.substring(1))) { match=false; break; }
            rank+=2;
          }
          else if(entry.title.contains(term)) rank+=8;
          else if(entry.folder.contains(term)) rank+=4;
          else if(entry.body.contains(term)) rank++;
          else { match=false; break; }
        }
        if(match)
          hits.add(new Hit(entry.note,preview(entry.note.text),rank));
      }
      hits.sort(Comparator.comparingInt(Hit::rank).reversed()
          .thenComparing(h->fold(h.note.title)).thenComparing(h->fold(h.note.folder))
          .thenComparing(h->h.note.id.toString()));
      return new Result(hits.subList(0,Math.min(MAX_RESULTS,hits.size())),hits.size(),tags);
    }
  }

  private static String preview(String text)
  {
    // Limit before whitespace normalization to avoid copying large bodies.
    int end=Math.min(text.length(),512);
    if(end<text.length() && end>0 && Character.isHighSurrogate(text.charAt(end-1))) end--;
    String result=text.substring(0,end).replaceAll("\\s+"," ").trim();
    int limit=Math.min(result.length(),120);
    if(limit<result.length() && limit>0 && Character.isHighSurrogate(result.charAt(limit-1))) limit--;
    return result.substring(0,limit)+(limit<result.length() || end<text.length()?"…":"");
  }
}
