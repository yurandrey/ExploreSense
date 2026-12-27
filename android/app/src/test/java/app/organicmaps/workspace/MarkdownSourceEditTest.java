package app.organicmaps.workspace;

import static org.junit.Assert.*;
import static app.organicmaps.workspace.MarkdownSourceEdit.Command.*;
import org.junit.Test;

public final class MarkdownSourceEditTest
{
  private static String apply(String source, MarkdownSourceEdit.Edit edit)
  {
    assertNotNull(edit);
    return source.substring(0, edit.start) + edit.replacement + source.substring(edit.end);
  }

  @Test public void wrapsSelectedTextAndRetainsSelection()
  {
    String source = "a hello z";
    var edit = MarkdownSourceEdit.prepare(source, 7, 2, BOLD);
    assertEquals("a **hello** z", apply(source, edit));
    assertEquals(4, edit.selectionStart);
    assertEquals(9, edit.selectionEnd);
  }

  @Test public void insertsPairedMarkersAtCursor()
  {
    var edit = MarkdownSourceEdit.prepare("ab", 1, 1, ITALIC);
    assertEquals("a**b", apply("ab", edit));
    assertEquals(2, edit.selectionStart);
    assertEquals(2, edit.selectionEnd);
    assertEquals("~~x~~", apply("x", MarkdownSourceEdit.prepare("x", 0, 1, STRIKE)));
    assertEquals("\u0060x\u0060", apply("x", MarkdownSourceEdit.prepare("x", 0, 1, CODE)));
  }

  @Test public void prefixesCurrentLineWithCursorPreserved()
  {
    String text = "one\r\ntwo\r\nthree";
    var edit = MarkdownSourceEdit.prepare(text, 7, 7, HEADING);
    assertEquals("one\r\n## two\r\nthree", apply(text, edit));
    assertEquals(10, edit.selectionStart);
    assertEquals(10, edit.selectionEnd);
  }

  @Test public void multilineSelectionDoesNotModifyFollowingLine()
  {
    String text = "a\r\nb\nc";
    var edit = MarkdownSourceEdit.prepare(text, 0, 5, TASK);
    assertEquals("- [ ] a\r\n- [ ] b\nc", apply(text, edit));
    assertEquals(0, edit.selectionStart);
    assertEquals(16, edit.selectionEnd);
  }

  @Test public void preservesBlankLinesAndMixedLineEndings()
  {
    String source = "a\r\r\nb\n";
    assertEquals("> a\r> \r\n> b\n",
        apply(source, MarkdownSourceEdit.prepare(source, 0, source.length(), QUOTE)));
    assertEquals("- ", apply("", MarkdownSourceEdit.prepare("", 0, 0, BULLET)));
    assertEquals("a\n- ", apply("a\n", MarkdownSourceEdit.prepare("a\n", 2, 2, BULLET)));
  }

  @Test public void rejectsSplitSurrogateAndCrLf()
  {
    assertNull(MarkdownSourceEdit.prepare("a\uD83D\uDE00b", 2, 2, BOLD));
    assertNull(MarkdownSourceEdit.prepare("a\r\nb", 2, 2, HEADING));
    assertEquals("a**\uD83D\uDE00**b", apply("a\uD83D\uDE00b",
        MarkdownSourceEdit.prepare("a\uD83D\uDE00b", 1, 3, BOLD)));
  }

  @Test public void rejectsInvalidSelectionsAndUnsupportedInlineCode()
  {
    assertNull(MarkdownSourceEdit.prepare("a", -1, 0, BOLD));
    assertNull(MarkdownSourceEdit.prepare("a", 0, 2, BOLD));
    assertNull(MarkdownSourceEdit.prepare("a\nb", 0, 3, BOLD));
    assertNull(MarkdownSourceEdit.prepare("a\u0060b", 0, 3, CODE));
  }

  @Test public void respectsMaximumSourceLengthBeforeMutation()
  {
    String max = "x".repeat(WorkspaceNote.MAX_CHARS);
    assertNull(MarkdownSourceEdit.prepare(max, 1, 2, BOLD));
    assertNull(MarkdownSourceEdit.prepare(max, 0, 0, TASK));
    String fits = "x".repeat(WorkspaceNote.MAX_CHARS - 4);
    assertEquals(WorkspaceNote.MAX_CHARS,
        apply(fits, MarkdownSourceEdit.prepare(fits, 0, 1, BOLD)).length());
  }
}
