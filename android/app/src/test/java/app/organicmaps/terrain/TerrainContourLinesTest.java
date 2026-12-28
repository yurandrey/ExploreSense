package app.organicmaps.terrain;

import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class TerrainContourLinesTest
{
  private static TerrainContours.Point p(double lat,double lon)
  { return new TerrainContours.Point(lat,lon); }

  private static TerrainContours.Segment s(int level,TerrainContours.Point a,TerrainContours.Point b)
  { return new TerrainContours.Segment(level,a,b,true); }

  private static List<TerrainContourLines.Path> stitch(TerrainContours.Segment... segments) throws Exception
  { return TerrainContourLines.stitch(List.of(segments),()->false); }

  @Test public void adjacentWindowsFormOneDeterministicPath() throws Exception
  {
    var grid=new TerrainGrid(60,30,61,31,3,3,TerrainGrid.Datum.EGM96,
        new short[]{0,50,100,0,50,100,0,50,100});
    var top=TerrainContours.extract(grid,0,1,0,2,25,100,()->false);
    var bottom=TerrainContours.extract(grid,1,2,0,2,25,100,()->false);
    List<TerrainContours.Segment> segments=new ArrayList<>(top.segments());
    segments.addAll(bottom.segments());
    var paths=TerrainContourLines.stitch(segments,()->false);
    var middle=paths.stream().filter(x->x.elevationMeters()==25).toList();
    assertEquals(1,middle.size());
    var line=middle.get(0);
    assertFalse(line.closed());
    assertEquals(4,line.steps().size());
    assertEquals(p(60,30.25),line.steps().get(0).from());
    assertEquals(p(61,30.25),line.steps().get(3).to());
    Collections.reverse(segments);
    assertEquals(paths,TerrainContourLines.stitch(segments,()->false));
  }

  @Test public void closedRingAndDifferentLevelsRemainSeparate() throws Exception
  {
    var a=p(0,0);var b=p(0,.01);var c=p(.01,.01);var d=p(.01,0);
    var paths=stitch(s(50,a,b),s(50,b,c),s(50,c,d),s(50,d,a),s(100,a,b));
    assertEquals(2,paths.size());
    var ring=paths.stream().filter(x->x.elevationMeters()==50).findFirst().orElseThrow();
    assertTrue(ring.closed());
    assertEquals(4,ring.steps().size());
    assertEquals(ring.steps().get(0).from(),ring.steps().get(3).to());
    assertEquals(1,paths.stream().filter(x->x.elevationMeters()==100).findFirst().orElseThrow().steps().size());
  }

  @Test public void branchAndGapNeverGuessConnections() throws Exception
  {
    var a=p(0,0);var b=p(0,.01);var c=p(0,.02);var d=p(.01,.01);
    var paths=stitch(s(50,a,b),s(50,b,c),s(50,b,d),s(50,p(0,.0200001),p(0,.03)));
    assertEquals(4,paths.size());
    assertTrue(paths.stream().allMatch(x->x.steps().size()==1 && !x.closed()));
  }

  @Test public void duplicateEdgesWithDisputedDownhillDirectionAreNotMarked() throws Exception
  {
    var a=p(0,0);var b=p(0,.01);
    var same=stitch(s(50,a,b),s(50,a,b));
    assertEquals(1,same.get(0).steps().size());
    assertTrue(same.get(0).steps().get(0).segment().hachureEligible());
    var opposite=stitch(s(50,a,b),s(50,b,a));
    assertEquals(1,opposite.get(0).steps().size());
    assertFalse(opposite.get(0).steps().get(0).segment().hachureEligible());
    var marks=TerrainContourLines.place(opposite,50,500,500,10,20,()->false);
    assertEquals(2,marks.labels().size());
    assertTrue(marks.hachures().isEmpty());
  }

  @Test public void reversedPathPreservesOriginalDownhillSide() throws Exception
  {
    var paths=stitch(s(50,p(0,.01),p(0,0)));
    assertFalse(paths.get(0).steps().get(0).forward());
    var marks=TerrainContourLines.place(paths,50,500,300,10,20,()->false);
    assertEquals(2,marks.labels().size());
    assertEquals(3,marks.hachures().size());
    for(var h:marks.hachures())
    {
      assertTrue(h.to().latitude()>h.from().latitude());
      assertEquals(h.from().longitude(),h.to().longitude(),1e-12);
    }
    assertEquals(90,marks.labels().get(0).tangentDegrees(),1e-10);
    assertTrue(TerrainContourLines.place(paths,100,500,300,10,20,()->false).labels().isEmpty());
  }

  @Test public void spacingIsIndependentOfSegmentSubdivision() throws Exception
  {
    var a=p(0,0);var b=p(0,.004);var c=p(0,.01);
    var whole=TerrainContourLines.place(stitch(s(50,a,c)),50,500,300,10,20,()->false);
    var split=TerrainContourLines.place(stitch(s(50,a,b),s(50,b,c)),50,500,300,10,20,()->false);
    assertEquals(whole.labels().size(),split.labels().size());
    assertEquals(whole.hachures().size(),split.hachures().size());
    for(int i=0;i<whole.hachures().size();i++)
      assertEquals(whole.hachures().get(i).from().longitude(),
          split.hachures().get(i).from().longitude(),1e-12);
  }

  @Test public void dateLineEndpointsStaySeparateAndDoNotCreateWorldSpanningLines() throws Exception
  {
    var paths=stitch(s(50,p(0,179.9),p(0,180)),s(50,p(0,-180),p(0,-179.9)));
    assertEquals(2,paths.size());
    assertThrows(IllegalArgumentException.class,()->stitch(s(50,p(0,179.9),p(0,-179.9))));
  }

  @Test public void candidateBudgetAndCancellationRejectWholeResult() throws Exception
  {
    var segments=List.of(s(50,p(0,0),p(0,.01)),s(50,p(0,.01),p(0,.02)));
    AtomicInteger checks=new AtomicInteger();
    assertThrows(InterruptedIOException.class,()->TerrainContourLines.stitch(segments,
        ()->checks.incrementAndGet()>2));
    var paths=TerrainContourLines.stitch(segments,()->false);
    assertThrows(IllegalArgumentException.class,()->TerrainContourLines.place(paths,50,1,1,10,2,()->false));
    assertThrows(IllegalArgumentException.class,()->TerrainContourLines.place(paths,50,0,10,10,20,()->false));
    assertThrows(InterruptedIOException.class,()->TerrainContourLines.place(paths,50,500,300,10,20,()->true));
    assertThrows(UnsupportedOperationException.class,()->paths.get(0).steps().clear());
  }
}
