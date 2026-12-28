package app.organicmaps.workspace;

import static org.junit.Assert.*;
import static app.organicmaps.workspace.MarkdownQuickInsert.Kind.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;
import org.junit.Test;

public final class MarkdownTasksTest
{
  private static MarkdownTasks.Plan prepare(String source)
  {
    var parser = Parser.builder().extensions(List.of(TablesExtension.create())).build();
    return MarkdownTasks.prepare(source,parser::parse);
  }

  private static List<MarkdownTasks.Task> tasks(String source)
  {
    var result = new ArrayList<>(prepare(source).tasks.values());
    result.sort(Comparator.comparingInt(t -> t.offset));
    return result;
  }

  @Test public void identicalListLabelsHaveIndependentExactSourceOffsets()
  {
    String source = "- [ ] Same\r\n- [x] Same\r\n- [X] Same\r\n";
    var result = tasks(source);
    assertEquals(3,result.size());
    assertEquals(3,result.get(0).offset);
    assertFalse(result.get(0).checked);
    assertTrue(result.get(1).checked);
    assertTrue(result.get(2).checked);
    assertEquals("- [ ] Same\r\n- [ ] Same\r\n- [X] Same\r\n",
        MarkdownTasks.toggle(source,source,result.get(1).offset));
  }

  @Test public void nestedAndOrderedTasksRemainSeparate()
  {
    String source = "- [ ] Outer\n  - [x] Inner\n\n1. [ ] First\n2. [x] Next";
    var result = tasks(source);
    assertEquals(4,result.size());
    assertEquals(source.indexOf("[x]")+1,result.get(1).offset);
    assertFalse(result.get(2).checked);
    assertFalse(result.get(3).table);
  }

  @Test public void tableCellsMapIndependentlyIncludingHeaderAndDashSpelling()
  {
    String source = "| [ ] | Status |\n| --- | --- |\n| [x] | [ ] |\n| - [ ] | [X] |\n";
    var result = tasks(source);
    assertEquals(5,result.size());
    for (var task : result) assertTrue(task.table);
    assertEquals(2,result.get(3).textOffset);
    String changed = MarkdownTasks.toggle(source,source,result.get(2).offset);
    assertEquals("| [ ] | Status |\n| --- | --- |\n| [x] | [x] |\n| - [ ] | [X] |\n",changed);
  }

  @Test public void sourceMarkersInCodeAndOrdinaryTextAreNotInteractive()
  {
    String source = "Ordinary [ ] marker.\n\n"+
        "\u0060\u0060\u0060md\n- [ ] literal\n| [x] | code |\n\u0060\u0060\u0060\n\n"+
        "- [ ] Real\n- \u0060[ ]\u0060 literal\n\n| Text | State |\n| --- | --- |\n| \u0060[x]\u0060 | [ ] |\n";
    var result = tasks(source);
    assertEquals(2,result.size());
    assertEquals(source.indexOf("[ ] Real")+1,result.get(0).offset);
    assertEquals(source.lastIndexOf("[ ]")+1,result.get(1).offset);
  }

  @Test public void escapedAndEntityMarkersAreNotToggled()
  {
    String source = "- \\[ ] escaped\n- &#91; &#93; entity\n- [ ] actual\n";
    var result = tasks(source);
    assertEquals(1,result.size());
    assertEquals(source.indexOf("[ ] actual")+1,result.get(0).offset);
  }

  @Test public void staleReviewAndInvalidOffsetsCannotChangeTheSource()
  {
    String source = "- [ ] A\n- [ ] B";
    var result = tasks(source);
    assertEquals(2,result.size());
    assertNull(MarkdownTasks.toggle(source+"!",source,result.get(0).offset));
    assertNull(MarkdownTasks.toggle(source,source,-1));
    assertNull(MarkdownTasks.toggle(source,source,Integer.MIN_VALUE));
    assertNull(MarkdownTasks.toggle(source,source,source.length()));
    assertEquals("- [x] A\n- [ ] B",MarkdownTasks.toggle(source,source,result.get(0).offset));
  }

  @Test public void markerLimitFailsClosedWithoutPartialMapping()
  {
    String source = "- [ ] A\n".repeat(2049);
    assertTrue(tasks(source).isEmpty());
  }

  @Test public void tableGeneratorAndInlineCheckboxProduceActualTableTasks()
  {
    var edit = MarkdownQuickInsert.prepare("",0,0,TASK_TABLE,3,2,null);
    assertNotNull(edit);
    assertEquals("|   |   |   |\n| --- | --- | --- |\n|   |   | [ ] |\n|   |   | [ ] |",
        edit.replacement);
    assertEquals(2,tasks(edit.replacement).size());
    assertTrue(tasks(edit.replacement).get(0).table);
    String source = "| A | B |\n| --- | --- |\n| Value | Status |";
    int at = source.indexOf("Status");
    var checkbox = MarkdownQuickInsert.prepare(source,at,at+6,CHECKBOX,0,0,null);
    assertNotNull(checkbox);
    assertEquals(at,checkbox.start);
    assertEquals(at,checkbox.end);
    String changed = source.substring(0,at)+checkbox.replacement+source.substring(at);
    assertEquals(1,tasks(changed).size());
    assertEquals(at+1,tasks(changed).get(0).offset);
  }

  @Test public void dedicatedListCheckboxCommandCreatesInteractiveTasksOutsideTables()
  {
    String source="First\r\nSecond";
    var edit=MarkdownSourceEdit.prepare(source,0,source.length(),MarkdownSourceEdit.Command.TASK);
    assertNotNull(edit);
    String changed=source.substring(0,edit.start)+edit.replacement+source.substring(edit.end);
    assertEquals("- [ ] First\r\n- [ ] Second",changed);
    var result=tasks(changed);
    assertEquals(2,result.size());
    assertFalse(result.get(0).table);
    assertFalse(result.get(1).table);
    assertEquals("- [ ] First\r\n- [x] Second",MarkdownTasks.toggle(changed,changed,result.get(1).offset));
  }

}
