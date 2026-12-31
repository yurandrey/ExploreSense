// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.sdk.measurements;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ProfileDisplayScaleTest
{
  @Test public void scalesPlotNotAxisDecorations()
  {
    assertEquals(170,ProfileDisplayScale.COMPACT.chartHeight(220,20));
    assertEquals(220,ProfileDisplayScale.NORMAL.chartHeight(220,20));
    assertEquals(320,ProfileDisplayScale.ENLARGED.chartHeight(220,20));
    assertEquals(420,ProfileDisplayScale.DOUBLE.chartHeight(220,20));
    assertEquals(620,ProfileDisplayScale.TRIPLE.chartHeight(220,20));
    assertEquals(620,ProfileDisplayScale.TRIPLE.chartHeight(220,20));
    assertEquals(220,ProfileDisplayScale.NORMAL.chartHeight(220,20));
  }

  @Test public void roundsBoundedPlotAndRejectsBadDimensions()
  {
    assertEquals(12,ProfileDisplayScale.ENLARGED.chartHeight(11,10));
    assertEquals(11,ProfileDisplayScale.COMPACT.chartHeight(11,10));
    assertEquals(100,ProfileDisplayScale.NORMAL.percent());
    assertThrows(IllegalArgumentException.class,()->ProfileDisplayScale.NORMAL.chartHeight(0,0));
    assertThrows(IllegalArgumentException.class,()->ProfileDisplayScale.NORMAL.chartHeight(20,20));
    assertThrows(IllegalArgumentException.class,()->ProfileDisplayScale.NORMAL.chartHeight(20,-1));
    assertThrows(IllegalArgumentException.class,
        ()->ProfileDisplayScale.TRIPLE.chartHeight(Integer.MAX_VALUE,0));
  }
}
