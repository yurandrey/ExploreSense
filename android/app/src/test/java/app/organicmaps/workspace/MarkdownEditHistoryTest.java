package app.organicmaps.workspace;

import static org.junit.Assert.*;
import static app.organicmaps.workspace.MarkdownEditHistory.Field.*;
import static app.organicmaps.workspace.MarkdownEditHistory.Kind.*;
import org.junit.Test;

public final class MarkdownEditHistoryTest
{
  private static MarkdownEditHistory.State body(String value, int cursor)
  {
    return new MarkdownEditHistory.State("Title",value,BODY,cursor,cursor);
  }

  private static MarkdownEditHistory.State move(MarkdownEditHistory history,
      MarkdownEditHistory.State current, boolean backwards)
  {
    var result = history.preview(current,backwards);
    assertNotNull(result);
    assertTrue(history.accept(result,result.target));
    return result.target;
  }

  @Test public void groupedTypingRestoresExactSourceAndCursor()
  {
    var history = new MarkdownEditHistory();
    var a = body("a\r\n",3);
    var b = body("a\r\nb",4);
    var c = body("a\r\nbc",5);
    history.record(a,b,INSERT,100);
    history.record(b,c,INSERT,200);
    var undone = move(history,c,true);
    assertEquals(a.body,undone.body);
    assertEquals(3,undone.start);
    assertFalse(history.canUndo(undone));
    var redone = move(history,undone,false);
    assertEquals(c.body,redone.body);
    assertEquals(5,redone.end);
  }

  @Test public void quickInsertAndTitleEditAreIndependentHistorySteps()
  {
    var history = new MarkdownEditHistory();
    var a = body("x",1);
    var b = body("**x**",3);
    var c = new MarkdownEditHistory.State("New title",b.body,TITLE,2,5);
    history.record(a,b,SEPARATE,100);
    history.record(b,c,SEPARATE,101);
    var undone = move(history,c,true);
    assertEquals("Title",undone.title);
    assertEquals(b.body,undone.body);
    assertEquals(a.body,move(history,undone,true).body);
    var redone = move(history,a,false);
    redone = move(history,redone,false);
    assertEquals("New title",redone.title);
    assertEquals(TITLE,redone.field);
    assertEquals(2,redone.start);
    assertEquals(5,redone.end);
  }

  @Test public void checkboxUndoRedoAndRejectedSaveDoNotConsumeHistory()
  {
    var history = new MarkdownEditHistory();
    var a = body("| Task | [ ] |",4);
    var b = body("| Task | [x] |",4);
    history.record(a,b,SEPARATE,100);
    var rejected = history.preview(b,true);
    assertNotNull(rejected);
    assertFalse(history.accept(rejected,b));
    assertTrue(history.canUndo(b));
    assertFalse(history.canRedo(b));
    assertEquals(a.body,move(history,b,true).body);
    assertEquals(b.body,move(history,a,false).body);
  }

  @Test public void newEditAfterUndoDiscardsOnlyRedoBranch()
  {
    var history = new MarkdownEditHistory();
    var a = body("a",1);
    var b = body("ab",2);
    var c = body("abc",3);
    var d = body("ab!",3);
    history.record(a,b,SEPARATE,100);
    history.record(b,c,SEPARATE,200);
    move(history,c,true);
    history.record(b,d,SEPARATE,300);
    assertFalse(history.canRedo(d));
    assertEquals(b.body,move(history,d,true).body);
    assertEquals(a.body,move(history,b,true).body);
  }

  @Test public void staleMovesAndUnreviewedSourceCannotBeApplied()
  {
    var history = new MarkdownEditHistory();
    var a = body("a",1);
    var b = body("ab",2);
    var c = body("abc",3);
    history.record(a,b,INSERT,100);
    var pending = history.preview(b,true);
    assertNull(history.preview(c,true));
    history.record(b,c,INSERT,200);
    assertFalse(history.accept(pending,a));
    assertTrue(history.canUndo(c));
    history.clear();
    assertFalse(history.canUndo(c));
    assertFalse(history.canRedo(a));
  }

  @Test public void groupingStopsOnTimeoutSelectionMoveAndExplicitBoundary()
  {
    var history = new MarkdownEditHistory();
    var a = body("",0);
    var b = body("a",1);
    var c = body("ab",2);
    var d = body("xab",1);
    var e = body("xyab",2);
    history.record(a,b,INSERT,0);
    history.record(b,c,INSERT,751);
    history.record(body("ab",0),d,INSERT,752);
    history.breakGroup();
    history.record(d,e,INSERT,753);
    assertEquals(d.body,move(history,e,true).body);
    assertEquals(c.body,move(history,d,true).body);
    assertEquals(b.body,move(history,c,true).body);
    assertEquals(a.body,move(history,b,true).body);
  }

  @Test public void groupedBackspacePreservesUnicodeAndCrLfOutsideEdit()
  {
    var history = new MarkdownEditHistory();
    var a = body("\uD83D\uDE00\r\nabc",7);
    var b = body("\uD83D\uDE00\r\nab",6);
    var c = body("\uD83D\uDE00\r\na",5);
    history.record(a,b,DELETE,10);
    history.record(b,c,DELETE,20);
    assertEquals(a.body,move(history,c,true).body);
    assertFalse(history.canUndo(a));
  }

  @Test public void historyIsBoundedByStepsAndLargeSourceBudget()
  {
    var history = new MarkdownEditHistory();
    var last = body("",0);
    for (int i=0;i<100;i++)
    {
      var next = body("x".repeat(i+1),i+1);
      history.record(last,next,SEPARATE,i);
      last = next;
    }
    int steps=0;
    while (history.canUndo(last)) { last=move(history,last,true); steps++; }
    assertEquals(MarkdownEditHistory.MAX_STEPS,steps);
    history.clear();
    String base = "x".repeat(WorkspaceNote.MAX_CHARS-1);
    last = body(base+"a",base.length()+1);
    for (int i=0;i<12;i++)
    {
      var next=body(base+(char)('b'+i),base.length()+1);
      history.record(last,next,SEPARATE,i);
      last=next;
    }
    steps=0;
    while (history.canUndo(last)) { last=move(history,last,true); steps++; }
    assertTrue(steps>0 && steps<=4);
  }
}
