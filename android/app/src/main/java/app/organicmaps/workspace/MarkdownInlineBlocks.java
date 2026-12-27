package app.organicmaps.workspace;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.node.Image;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.node.Text;

/** Conservative single-line visual spans for top-level images and simple
 * pipe tables. Source offsets are proved by a paired CommonMark parse.
 * No multiline replacement spans and no mutation of the source or AST. */
public final class MarkdownInlineBlocks
{
  private MarkdownInlineBlocks() {}
  private static final int MAX_BLOCKS=24,MAX_ROWS=32,MAX_COLUMNS=12;
  private static final Pattern IMAGE=Pattern.compile("!\\[([^\\[\\]\\\\\\r\\n]{0,256})\\]\\((attachments/[0-9a-f]{64}\\.(?:png|jpg))\\)");
  private static final Pattern SEPARATOR=Pattern.compile(":?-{3,}:?");
  public record Row(int start,int end,List<String> cells,boolean header,boolean separator)
  {
    public Row { cells=List.copyOf(cells); }
  }
  public record Block(int start,int end,String reference,List<Row> rows)
  {
    public Block { rows=List.copyOf(rows); }
    public boolean image() { return reference!=null; }
    public boolean hidden(MarkdownInlineStyles.ActiveLines lines)
    { return end<lines.start || start>lines.end; }
  }
  private record Line(int start,int end,String text) {}
  private record Candidate(Block block,int marker,String token,String alt) {}

  private static List<Line> lines(String source)
  {
    List<Line> result=new ArrayList<>();
    for(int p=0;p<source.length();)
    {
      int end=p;
      while(end<source.length() && source.charAt(end)!='\r' && source.charAt(end)!='\n') end++;
      result.add(new Line(p,end,source.substring(p,end)));
      p=end+1;
      if(end+1<source.length() && source.charAt(end)=='\r' && source.charAt(end+1)=='\n') p++;
    }
    return result;
  }

  private static List<String> cells(String text,boolean separator)
  {
    if(text.length()<2 || text.length()>4096 || !text.startsWith("|") || !text.endsWith("|")) return null;
    String[] raw=text.substring(1,text.length()-1).split("\\|",-1);
    if(raw.length<1 || raw.length>MAX_COLUMNS) return null;
    List<String> result=new ArrayList<>();
    for(String part:raw)
    {
      String cell=part.trim();
      if(cell.length()>256) return null;
      if(separator)
      {
        if(!SEPARATOR.matcher(cell).matches()) return null;
      }
      else if(!(cell.equals("[ ]") || cell.equals("[x]") || cell.equals("[X]")))
      {
        // Only literal text; no markup, escaped pipes, entities or bidi controls.
        if(cell.codePoints().anyMatch(c->Character.isISOControl(c) ||
            Character.getType(c)==Character.FORMAT ||
            Character.getDirectionality(c)==Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
            Character.getDirectionality(c)==Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC || "\\[]*_\u0060~<>!&".indexOf(c)>=0)) return null;
      }
      result.add(cell);
    }
    return result;
  }

  private static boolean blank(List<Line> lines,int i)
  { return i<0 || i>=lines.size() || lines.get(i).text().trim().isEmpty(); }

  public static List<Block> prepare(String source,Function<String,Node> parser)
  {
    if(source==null || source.isEmpty() || source.length()>WorkspaceNote.MAX_CHARS) return List.of();
    String prefix="ESInlineBlockQ";
    while(source.contains(prefix))
    {
      prefix+="Q";
      if(prefix.length()>64) return List.of();
    }
    List<Line> lines=lines(source);
    List<Candidate> candidates=new ArrayList<>();
    for(int i=0;i<lines.size();i++)
    {
      if(!blank(lines,i-1)) continue;
      Line line=lines.get(i);
      var image=IMAGE.matcher(line.text());
      String token=prefix+candidates.size()+"Z";
      if(image.matches() && blank(lines,i+1) && MarkdownImageStore.validReference(image.group(2)))
        candidates.add(new Candidate(new Block(line.start(),line.end(),image.group(2),List.of()),
            line.start()+2,token,image.group(1)));
      else if(i+1<lines.size())
      {
        var header=cells(line.text(),false);
        var separator=cells(lines.get(i+1).text(),true);
        if(header==null || separator==null || header.size()!=separator.size()) continue;
        List<Row> rows=new ArrayList<>();
        rows.add(new Row(line.start(),line.end(),header,true,false));
        Line divider=lines.get(i+1);
        rows.add(new Row(divider.start(),divider.end(),separator,false,true));
        int j=i+2;
        for(;j<lines.size() && !blank(lines,j);j++)
        {
          Line body=lines.get(j);
          var values=cells(body.text(),false);
          if(values==null || values.size()!=header.size() || rows.size()>=MAX_ROWS) break;
          rows.add(new Row(body.start(),body.end(),values,false,false));
        }
        if(!blank(lines,j)) continue;
        // Put the token after leading cell spaces so the parser retains it.
        int marker=line.start()+1;
        while(marker<line.end() && source.charAt(marker)==' ') marker++;
        candidates.add(new Candidate(new Block(line.start(),rows.get(rows.size()-1).end(),null,rows),
            marker,token,null));
        i=j-1;
      }
      if(candidates.size()>=MAX_BLOCKS) break;
    }
    if(candidates.isEmpty()) return List.of();
    StringBuilder tagged=new StringBuilder();
    int last=0;
    for(Candidate c:candidates)
    {
      tagged.append(source,last,c.marker()).append(c.token());
      last=c.marker();
    }
    tagged.append(source,last,source.length());
    Node a=parser.apply(source).getFirstChild(),b=parser.apply(tagged.toString()).getFirstChild();
    List<Block> result=new ArrayList<>();
    while(a!=null && b!=null)
    {
      if(!a.getClass().equals(b.getClass())) return List.of();
      for(Candidate candidate:candidates)
      {
        boolean match=candidate.block().image()?imageMatches(a,b,candidate):tableMatches(a,b,candidate);
        if(match)
        {
          if(result.contains(candidate.block())) return List.of();
          result.add(candidate.block());
        }
      }
      a=a.getNext(); b=b.getNext();
    }
    if(a!=null || b!=null) return List.of();
    result.sort(java.util.Comparator.comparingInt(Block::start));
    return List.copyOf(result);
  }

  private static String text(Node node)
  {
    Node child=node.getFirstChild();
    if(child==null) return "";
    return child instanceof Text t && child.getNext()==null?t.getLiteral():null;
  }

  private static Image onlyImage(Node node)
  {
    if(node instanceof Paragraph && node.getFirstChild() instanceof Image image && image.getNext()==null)
      return image;
    return null;
  }

  private static boolean imageMatches(Node a,Node b,Candidate c)
  {
    Image original=onlyImage(a),tagged=onlyImage(b);
    return original!=null && tagged!=null &&
        c.block().reference().equals(original.getDestination()) &&
        original.getDestination().equals(tagged.getDestination()) &&
        original.getTitle()==null && tagged.getTitle()==null &&
        c.alt().equals(text(original)) && (c.token()+c.alt()).equals(text(tagged));
  }

  private static List<List<String>> table(Node node)
  {
    if(!(node instanceof TableBlock)) return null;
    List<List<String>> result=new ArrayList<>();
    for(Node section=node.getFirstChild();section!=null;section=section.getNext())
      for(Node row=section.getFirstChild();row!=null;row=row.getNext())
      {
        if(!(row instanceof TableRow)) return null;
        List<String> cells=new ArrayList<>();
        for(Node cell=row.getFirstChild();cell!=null;cell=cell.getNext())
        {
          if(!(cell instanceof TableCell)) return null;
          String value=text(cell);
          if(value==null) return null;
          cells.add(value);
        }
        result.add(cells);
      }
    return result;
  }

  private static boolean tableMatches(Node a,Node b,Candidate c)
  {
    var original=table(a);
    var tagged=table(b);
    if(original==null || tagged==null) return false;
    List<List<String>> expected=new ArrayList<>();
    for(Row row:c.block().rows()) if(!row.separator()) expected.add(row.cells());
    if(!expected.equals(original)) return false;
    List<String> header=new ArrayList<>(expected.get(0));
    header.set(0,c.token()+header.get(0));
    expected.set(0,header);
    return expected.equals(tagged);
  }
}
