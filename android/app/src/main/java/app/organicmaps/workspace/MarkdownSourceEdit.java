package app.organicmaps.workspace;

/** Source-only formatting commands. Never parse and serialize a note to edit it. */
public final class MarkdownSourceEdit
{
  private MarkdownSourceEdit() {}

  public enum Command
  {
    BOLD("**", false), ITALIC("*", false), STRIKE("~~", false), CODE("\u0060", false),
    HEADING("## ", true), QUOTE("> ", true), BULLET("- ", true), TASK("- [ ] ", true);

    final String marker;
    final boolean line;
    Command(String marker, boolean line) { this.marker = marker; this.line = line; }
  }

  public static final class Edit
  {
    public final int start, end, selectionStart, selectionEnd;
    public final String replacement;
    private Edit(int start, int end, String replacement, int selectionStart, int selectionEnd)
    {
      this.start = start;
      this.end = end;
      this.replacement = replacement;
      this.selectionStart = selectionStart;
      this.selectionEnd = selectionEnd;
    }
  }

  private static boolean boundary(String text, int at)
  {
    return at == 0 || at == text.length() ||
        !(Character.isHighSurrogate(text.charAt(at - 1)) && Character.isLowSurrogate(text.charAt(at))) &&
        !(text.charAt(at - 1) == '\r' && text.charAt(at) == '\n');
  }

  private static boolean newline(char c) { return c == '\r' || c == '\n'; }

  /** Return null for an unsupported or oversized edit; preserve source verbatim otherwise. */
  public static Edit prepare(String text, int a, int b, Command command)
  {
    if (text == null || command == null || a < 0 || b < 0 ||
        a > text.length() || b > text.length() || text.length() > WorkspaceNote.MAX_CHARS)
      return null;
    int start = Math.min(a, b), end = Math.max(a, b);
    if (!boundary(text, start) || !boundary(text, end)) return null;
    String marker = command.marker;
    if (!command.line)
    {
      String selected = text.substring(start, end);
      if (selected.indexOf('\n') >= 0 || selected.indexOf('\r') >= 0 ||
          (command == Command.CODE && selected.indexOf('\u0060') >= 0) ||
          text.length() + 2 * marker.length() > WorkspaceNote.MAX_CHARS) return null;
      return new Edit(start, end, marker + selected + marker,
          start + marker.length(), end + marker.length());
    }

    int first = start;
    while (first > 0 && !newline(text.charAt(first - 1))) first--;
    // A selection ending at the beginning of the next line excludes that line.
    int last = end;
    if (end > start && newline(text.charAt(end - 1)))
    {
      last--;
      if (last > first && text.charAt(last) == '\n' && text.charAt(last - 1) == '\r') last--;
    }
    else
      while (last < text.length() && !newline(text.charAt(last))) last++;

    StringBuilder result = new StringBuilder(marker);
    int added = marker.length();
    for (int i = first; i < last; i++)
    {
      char c = text.charAt(i);
      result.append(c);
      if (c == '\r' && i + 1 < last && text.charAt(i + 1) == '\n')
        result.append(text.charAt(++i));
      if (newline(c))
      {
        added += marker.length();
        if (text.length() + added > WorkspaceNote.MAX_CHARS) return null;
        result.append(marker);
      }
    }
    if (text.length() + added > WorkspaceNote.MAX_CHARS) return null;
    int cursor = start == end ? start + marker.length() : first + result.length();
    return new Edit(first, last, result.toString(),
        start == end ? cursor : first, cursor);
  }
}
