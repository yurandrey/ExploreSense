// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class ArchiveRegionSelectionTest
{
  @Test public void overlappingGroupsAndSnapshots()
  {
    var selection=new ArchiveRegionSelection();
    selection.set(List.of("B","A"),true);
    selection.set(List.of("C","B"),true);
    assertArrayEquals(new String[]{"A","B","C"},selection.snapshot());
    var old=selection.snapshot();
    selection.set(List.of("B","missing"),false);
    assertArrayEquals(new String[]{"A","C"},selection.snapshot());
    old[0]="changed";
    assertTrue(selection.contains("A"));
    selection.clear();
    assertEquals(0,selection.size());
  }

  @Test public void invalidBatchDoesNotChangeSelection()
  {
    var selection=new ArchiveRegionSelection();
    selection.set(List.of("A"),true);
    assertThrows(IllegalArgumentException.class,()->selection.set(List.of("B","World"),true));
    assertThrows(IllegalArgumentException.class,()->selection.set(List.of("A",""),false));
    assertThrows(IllegalArgumentException.class,()->selection.set(List.of(),true));
    assertArrayEquals(new String[]{"A"},selection.snapshot());
  }
}
