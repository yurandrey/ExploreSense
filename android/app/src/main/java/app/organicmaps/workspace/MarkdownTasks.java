package app.organicmaps.workspace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.node.Text;

/** Map visible checkbox markers to exact UTF-16 source offsets, without
 * serializing the AST. CommonMark 0.13 does not expose source spans.
 * A second, uniquely tagged parse supplies positions; only matching
 * original text nodes in actual list items/table cells can be edited. */
public final class MarkdownTasks
{
  private MarkdownTasks() {}
  private static final int MAX_MARKERS = 2048;

  public static final class Task
  {
    public final int offset, textOffset;
    public final boolean checked, table;
    private Task(int offset, int textOffset, boolean checked, boolean table)
    {
      this.offset = offset; this.textOffset = textOffset;
      this.checked = checked; this.table = table;
    }
  }

  public static final class Plan
  {
    public final Node document;
    public final Map<Text, Task> tasks;
    private Plan(Node document, Map<Text, Task> tasks)
    {
      this.document = document;
      this.tasks = Collections.unmodifiableMap(tasks);
    }
  }

  private static boolean marker(String source, int p)
  {
    return p >= 0 && p <= source.length()-3 && source.charAt(p) == '[' &&
        source.charAt(p + 2) == ']' &&
        (source.charAt(p + 1) == ' ' || source.charAt(p + 1) == 'x' || source.charAt(p + 1) == 'X');
  }

  private static boolean spaceAfter(String text, int p)
  {
    return p == text.length() || text.charAt(p) == ' ' || text.charAt(p) == '\t';
  }

  private static boolean tableCell(Text text)
  {
    return text.getParent() instanceof TableCell && text.getParent().getFirstChild() == text;
  }

  private static boolean listItem(Text text)
  {
    Node paragraph = text.getParent();
    return paragraph instanceof Paragraph && paragraph.getFirstChild() == text &&
        paragraph.getParent() instanceof ListItem && paragraph.getParent().getFirstChild() == paragraph;
  }

  public static Plan prepare(String source, Function<String, Node> parser)
  {
    Node original = parser.apply(source);
    Map<Text, Task> empty = Collections.emptyMap();
    if (source.length() > WorkspaceNote.MAX_CHARS) return new Plan(original, empty);
    List<Integer> positions = new ArrayList<>();
    for (int p = 0; p + 2 < source.length(); p++)
      if (marker(source,p) && (p == 0 || source.charAt(p-1) != '\\') &&
          (p+3 == source.length() || source.charAt(p+3) != ':'))
      {
        if (positions.size() >= MAX_MARKERS) return new Plan(original, empty);
        positions.add(p);
        p += 2;
      }
    if (positions.isEmpty()) return new Plan(original, empty);
    String prefix = "ESCheckboxSourceTokenQ";
    while (source.contains(prefix))
    {
      prefix += "Q";
      if (prefix.length() > 64) return new Plan(original, empty);
    }
    StringBuilder tagged = new StringBuilder();
    int last = 0;
    for (int i = 0; i < positions.size(); i++)
    {
      int p = positions.get(i);
      tagged.append(source,last,p).append(prefix).append(i).append('Z');
      last = p + 3;
    }
    tagged.append(source,last,source.length());

    Node mapped = parser.apply(tagged.toString());
    var pattern = Pattern.compile(Pattern.quote(prefix) + "([0-9]+)Z");
    Map<Text, Task> result = new IdentityHashMap<>();
    // Walk the two trees in lockstep. A reference link or other construct
    // whose parse changes makes the whole mapping ambiguous; leave it inert.
    if (!pair(original,mapped,source,positions,pattern,result,0))
      return new Plan(original,empty);
    return new Plan(original,result);
  }

  private static boolean pair(Node original, Node tagged, String source, List<Integer> positions,
      Pattern tokens, Map<Text, Task> tasks, int depth)
  {
    if (depth > 256 || !original.getClass().equals(tagged.getClass())) return false;
    if (original instanceof Text a && tagged instanceof Text b)
    {
      String literal = a.getLiteral(), marked = b.getLiteral();
      Matcher m = tokens.matcher(marked);
      StringBuilder restored = new StringBuilder();
      int last = 0, firstSource = -1, firstOffset = -1;
      while (m.find())
      {
        int i = Integer.parseInt(m.group(1));
        if (i < 0 || i >= positions.size()) return false;
        int p = positions.get(i);
        restored.append(marked,last,m.start());
        if (firstSource < 0)
        {
          firstSource = p;
          firstOffset = restored.length();
        }
        restored.append(source,p,p+3);
        last = m.end();
      }
      restored.append(marked,last,marked.length());
      if (!literal.contentEquals(restored)) return false;
      boolean table = tableCell(a);
      boolean list = listItem(a);
      int expected = table && literal.startsWith("- ") ? 2 : 0;
      if ((table || list) && firstSource >= 0 && firstOffset == expected &&
          marker(literal,expected) && spaceAfter(literal,expected+3) &&
          // A backslash before '[' is not a task marker in the source.
          (firstSource == 0 || source.charAt(firstSource-1) != '\\'))
      {
        tasks.put(a,new Task(firstSource+1,expected,source.charAt(firstSource+1) != ' ',table));
      }
    }
    Node a = original.getFirstChild(), b = tagged.getFirstChild();
    while (a != null && b != null)
    {
      if (!pair(a,b,source,positions,tokens,tasks,depth+1)) return false;
      a = a.getNext(); b = b.getNext();
    }
    return a == null && b == null;
  }

  /** Refuse a stale render even if the offset still contains a checkbox. */
  public static String toggle(String current, String reviewed, int offset)
  {
    if (current == null || !current.equals(reviewed) || !marker(current,offset-1)) return null;
    char replacement = current.charAt(offset) == ' ' ? 'x' : ' ';
    return current.substring(0,offset) + replacement + current.substring(offset+1);
  }
}
