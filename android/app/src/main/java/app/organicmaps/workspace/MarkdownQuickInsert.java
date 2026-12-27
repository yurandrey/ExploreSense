package app.organicmaps.workspace;

/** Bounded, non-destructive source templates. No Markdown reserialization. */
public final class MarkdownQuickInsert
{
  private MarkdownQuickInsert() {}
  public enum Kind { TABLE, TASK_TABLE, CODE_BLOCK, LINK, WIKI_LINK, NUMBERED_LIST, RULE, CALLOUT, IMAGE, CHECKBOX }

  public static final class Edit
  {
    public final int start, end, selectionStart, selectionEnd;
    public final String replacement;
    private Edit(int start, int end, String replacement, int selectionStart, int selectionEnd)
    {
      this.start = start; this.end = end; this.replacement = replacement;
      this.selectionStart = selectionStart; this.selectionEnd = selectionEnd;
    }
  }

  private static boolean boundary(String s, int p)
  {
    return p == 0 || p == s.length() ||
        !(Character.isHighSurrogate(s.charAt(p - 1)) && Character.isLowSurrogate(s.charAt(p))) &&
        !(s.charAt(p - 1) == '\r' && s.charAt(p) == '\n');
  }

  private static String newline(String s)
  {
    for (int i = 0; i < s.length(); i++)
      if (s.charAt(i) == '\n') return "\n";
      else if (s.charAt(i) == '\r')
        return i + 1 < s.length() && s.charAt(i + 1) == '\n' ? "\r\n" : "\r";
    return "\n";
  }

  public static Edit prepare(String source, int a, int b, Kind kind, int columns, int rows, String imagePath)
  {
    return prepare(source,a,b,kind,columns,rows,imagePath,MarkdownCallouts.Kind.NOTE,MarkdownCallouts.Fold.NONE);
  }

  public static Edit prepareCallout(String source,int a,int b,MarkdownCallouts.Kind type)
  {
    return prepareCallout(source,a,b,type,MarkdownCallouts.Fold.NONE);
  }

  public static Edit prepareCallout(String source,int a,int b,MarkdownCallouts.Kind type,MarkdownCallouts.Fold fold)
  {
    if(type==null || fold==null) return null;
    return prepare(source,a,b,Kind.CALLOUT,0,0,null,type,fold);
  }

  private static Edit prepare(String source,int a,int b,Kind kind,int columns,int rows,
      String imagePath,MarkdownCallouts.Kind callout,MarkdownCallouts.Fold fold)
  {
    if (source == null || kind == null || a < 0 || b < 0 || a > source.length() ||
        b > source.length() || source.length() > WorkspaceNote.MAX_CHARS) return null;
    int start = Math.min(a,b), end = Math.max(a,b);
    if (!boundary(source,start) || !boundary(source,end)) return null;
    String selected = source.substring(start,end), nl = newline(source);
    String body;
    int cursor, selectionLength = 0;
    boolean block = true;
    switch (kind)
    {
      case TABLE, TASK_TABLE -> {
        if (columns < 1 || columns > 12 || rows < 1 || rows > 30) return null;
        StringBuilder table = new StringBuilder("|");
        for (int i = 0; i < columns; i++) table.append("   |");
        table.append(nl).append("|");
        for (int i = 0; i < columns; i++) table.append(" --- |");
        for (int r = 0; r < rows; r++)
        {
          table.append(nl).append("|");
          for (int c = 0; c < columns; c++)
            table.append(kind == Kind.TASK_TABLE && c == columns-1 ? " [ ] |" : "   |");
        }
        body = table.toString(); cursor = 2; start = end;
      }
      case CODE_BLOCK -> {
        int longest = 0, run = 0;
        for (int i = 0; i < selected.length(); i++)
        {
          run = selected.charAt(i) == '\u0060' ? run + 1 : 0;
          longest = Math.max(longest, run);
        }
        if (longest >= 64) return null;
        StringBuilder fence = new StringBuilder();
        for (int i = 0; i < Math.max(3, longest + 1); i++) fence.append('\u0060');
        body = fence + nl + selected + nl + fence;
        cursor = fence.length() + nl.length(); selectionLength = selected.length();
      }
      case LINK, WIKI_LINK -> {
        block = false;
        if (selected.indexOf('\n') >= 0 || selected.indexOf('\r') >= 0 ||
            selected.indexOf('[') >= 0 || selected.indexOf(']') >= 0 ||
            selected.indexOf('\\') >= 0) return null;
        if (kind == Kind.LINK)
        {
          body = "[" + selected + "]()";
          cursor = selected.isEmpty() ? 1 : body.length() - 1;
        }
        else { body = "[[" + selected + "]]"; cursor = 2; selectionLength = selected.length(); }
      }
      case NUMBERED_LIST -> { body = "1. "; cursor = body.length(); start = end; }
      case RULE -> { body = "---"; cursor = body.length(); start = end; }
      case CALLOUT -> {
        String suffix=switch(fold)
        {
          case NONE -> "";
          case EXPANDED -> "+";
          case COLLAPSED -> "-";
        };
        body = "> [!" + callout.name() + "]" + suffix + nl + "> ";
        cursor = body.length(); start = end;
      }
      case CHECKBOX -> {
        // Insert at the start of the selection without discarding it.
        body = "[ ] "; cursor = body.length(); end = start; block = false;
      }
      case IMAGE -> {
        if (!MarkdownImageStore.validReference(imagePath)) return null;
        body = "![](" + imagePath + ")"; cursor = 2; start = end; block = false;
      }
      default -> { return null; }
    }
    // Insert templates between blank lines; never discard a selection except
    // when it is explicitly wrapped inside code or link markup.
    String before = "", after = "";
    if (block)
    {
      if (start > 0) before = nl + nl;
      if (end < source.length()) after = nl + nl;
    }
    if (source.length() - (end - start) + before.length() + body.length() + after.length() >
        WorkspaceNote.MAX_CHARS) return null;
    int selection = start + before.length() + cursor;
    return new Edit(start,end,before + body + after,selection,selection + selectionLength);
  }
}
