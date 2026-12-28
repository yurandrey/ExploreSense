package app.organicmaps.workspace;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.commonmark.ext.gfm.strikethrough.Strikethrough;
import org.commonmark.node.Code;
import org.commonmark.node.Emphasis;
import org.commonmark.node.Heading;
import org.commonmark.node.Node;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;

/** Conservative source-position styling for the inline editor. CommonMark
 * 0.13 lacks source spans: a second tagged parse proves candidate ranges.
 * No source characters are changed or serialized. Unsupported
 * and ambiguous constructs stay plain and editable. */
public final class MarkdownInlineStyles
{
  private MarkdownInlineStyles() {}
  private static final int MAX_RANGES = 1024;
  public enum Kind { BOLD, ITALIC, STRIKE, CODE, HEADING }

  public static final class Range
  {
    public final Kind kind;
    public final int start, end, level, opening, closing;
    private Range(Kind kind, int start, int end, int level, int opening, int closing)
    {
      this.kind = kind; this.start = start; this.end = end; this.level = level;
      this.opening = opening; this.closing = closing;
    }
  }

  // Bounded simple literals only. Full Markdown rendering belongs to the
  // reader. The AST proof rejects code blocks, escapes and other contexts.
  private static final String PLAIN = "[^\\r\\n*_\u0060~\\[\\]<>\\\\#]";
  private static final Pattern INLINE = Pattern.compile(
      "(?<![*_\u0060~\\\\])(\\*\\*|__|\\*|_|~~|\u0060)(" + PLAIN + "{1,512})\\1(?![*_\u0060~])");
  private static final Pattern HEAD = Pattern.compile(
      "(?m)^ {0,3}(#{1,6})[ \\t]+(" + PLAIN + "{1,512})(?=\\r?$)");

  public static List<Range> prepare(String source, Function<String, Node> parser)
  {
    if (source == null || source.isEmpty() || source.length() > WorkspaceNote.MAX_CHARS)
      return List.of();
    List<Range> candidates = new ArrayList<>();
    Matcher inline = INLINE.matcher(source);
    while (inline.find())
    {
      String literal = inline.group(2);
      if (Character.isWhitespace(literal.charAt(0)) ||
          Character.isWhitespace(literal.charAt(literal.length()-1))) continue;
      Kind kind = switch (inline.group(1))
      {
        case "**", "__" -> Kind.BOLD;
        case "*", "_" -> Kind.ITALIC;
        case "~~" -> Kind.STRIKE;
        default -> Kind.CODE;
      };
      if (candidates.size() == MAX_RANGES) return List.of();
      candidates.add(new Range(kind,inline.start(2),inline.end(2),0,inline.start(),inline.end()));
    }
    Matcher headings = HEAD.matcher(source);
    while (headings.find())
    {
      if (candidates.size() == MAX_RANGES) return List.of();
      candidates.add(new Range(Kind.HEADING,headings.start(2),headings.end(2),headings.group(1).length(),
          headings.start(1),headings.end(2)));
    }
    if (candidates.isEmpty()) return List.of();
    candidates.sort(Comparator.comparingInt(r -> r.start));
    String prefix = "ESInlineStyleSourceQ";
    while (source.contains(prefix))
    {
      prefix += "Q";
      if (prefix.length() > 64) return List.of();
    }

    StringBuilder tagged = new StringBuilder();
    int last = 0;
    for (int i = 0; i < candidates.size(); i++)
    {
      Range range = candidates.get(i);
      if (range.start < last) return List.of();
      tagged.append(source,last,range.start).append(prefix).append(i).append('Z');
      last = range.start;
    }
    tagged.append(source,last,source.length());

    List<Range> result = new ArrayList<>();
    if (!pair(parser.apply(source),parser.apply(tagged.toString()),source,candidates,
        Pattern.compile(Pattern.quote(prefix)+"([0-9]+)Z"),result,0)) return List.of();
    result.sort(Comparator.comparingInt(r -> r.start));
    return List.copyOf(result);
  }

  public static final class ActiveLines
  {
    public final int start, end;
    private ActiveLines(int start, int end) { this.start = start; this.end = end; }

    /** Reveal every delimiter on a source line intersecting the selection.
     * Inclusive boundaries also reveal a marker touched by the cursor. */
    public boolean hides(Range range)
    {
      return range.closing < start || range.opening > end;
    }
  }

  /** Unfocused live document: no active source line; reveal on first caret placement. */
  public static ActiveLines inactiveLines() { return new ActiveLines(Integer.MAX_VALUE,-1); }

  private static boolean newline(char c) { return c == '\r' || c == '\n'; }

  public static ActiveLines activeLines(String source, int a, int b, boolean focused)
  {
    int length = source.length();
    // With no valid caret, reveal all syntax; never trap an invisible selection.
    if (!focused || a < 0 || b < 0 || a > length || b > length)
      return new ActiveLines(0,length);
    int start = Math.min(a,b), end = Math.max(a,b);
    // A caret between CR and LF is treated as touching both adjacent lines.
    if (start > 0 && start < length && source.charAt(start-1)=='\r' &&
        source.charAt(start)=='\n') start--;
    if (end > 0 && end < length && source.charAt(end-1)=='\r' &&
        source.charAt(end)=='\n') end++;
    while (start > 0 && !newline(source.charAt(start-1))) start--;
    while (end < length && !newline(source.charAt(end))) end++;
    return new ActiveLines(start,end);
  }

  private static String literal(Node node)
  {
    if (node instanceof Text t) return t.getLiteral();
    if (node instanceof Code c) return c.getLiteral();
    return null;
  }

  private static boolean nodeMatches(Node node, Range range)
  {
    if (range.kind == Kind.CODE) return node instanceof Code;
    if (!(node instanceof Text)) return false;
    Node parent = node.getParent();
    if (parent == null || parent.getFirstChild() != node || node.getNext() != null) return false;
    return switch (range.kind)
    {
      case BOLD -> parent instanceof StrongEmphasis;
      case ITALIC -> parent instanceof Emphasis;
      case STRIKE -> parent instanceof Strikethrough;
      case HEADING -> parent instanceof Heading heading && heading.getLevel() == range.level;
      default -> false;
    };
  }

  private static boolean pair(Node original, Node tagged, String source, List<Range> candidates,
      Pattern tokens, List<Range> result, int depth)
  {
    if (depth > 256 || !original.getClass().equals(tagged.getClass())) return false;
    String a = literal(original), b = literal(tagged);
    if (a != null)
    {
      if (b == null) return false;
      Matcher m = tokens.matcher(b);
      StringBuilder restored = new StringBuilder();
      int last = 0;
      Range candidate = null;
      int count = 0;
      boolean atStart = false;
      while (m.find())
      {
        int i = Integer.parseInt(m.group(1));
        if (i < 0 || i >= candidates.size()) return false;
        candidate = candidates.get(i);
        count++;
        atStart = m.start() == 0;
        restored.append(b,last,m.start());
        last = m.end();
      }
      restored.append(b,last,b.length());
      if (!a.contentEquals(restored)) return false;
      if (count == 1 && atStart && candidate != null && nodeMatches(original,candidate) &&
          a.equals(source.substring(candidate.start,candidate.end)))
        result.add(candidate);
    }
    Node x = original.getFirstChild(), y = tagged.getFirstChild();
    while (x != null && y != null)
    {
      if (!pair(x,y,source,candidates,tokens,result,depth+1)) return false;
      x=x.getNext(); y=y.getNext();
    }
    return x == null && y == null;
  }
}
