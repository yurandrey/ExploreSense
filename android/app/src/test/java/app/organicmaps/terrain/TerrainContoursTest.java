package app.organicmaps.terrain;

import java.io.InterruptedIOException;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class TerrainContoursTest
{
  private static TerrainGrid grid(int rows,int cols,short... heights)
  { return new TerrainGrid(60,30,61,31,rows,cols,TerrainGrid.Datum.EGM96,heights); }

  private static TerrainContours.Result contours(TerrainGrid g,int interval) throws Exception
  {
    return TerrainContours.extract(g,0,g.rows()-1,0,g.columns()-1,interval,1000,()->false);
  }

  @Test public void risingEastProducesMeridianAndWestwardMarks() throws Exception
  {
    var g=grid(2,2,(short)0,(short)100,(short)0,(short)100);
    var result=contours(g,50);
    assertEquals(TerrainGrid.Datum.EGM96,result.datum());
    assertEquals(1,result.validCells());
    assertEquals(0,result.missingCells());
    var middle=result.segments().stream().filter(s->s.elevationMeters()==50).toList();
    assertEquals(2,middle.size());
    for(var s:middle)
    {
      assertEquals(30.5,s.from().longitude(),1e-12);
      assertEquals(30.5,s.to().longitude(),1e-12);
      assertTrue(s.from().latitude()>s.to().latitude());
      var mark=TerrainContours.hachure(s,20).orElseThrow();
      assertEquals(mark.from().latitude(),mark.to().latitude(),1e-12);
      assertTrue(mark.to().longitude()<mark.from().longitude());
      assertEquals(20,TerrainGeometry.distance(
          new TerrainGeometry.Point(mark.from().latitude(),mark.from().longitude()),
          new TerrainGeometry.Point(mark.to().latitude(),mark.to().longitude())),.15);
    }
    assertEquals(middle.get(0).to(),middle.get(1).from());
  }

  @Test public void risingNorthProducesSouthwardMarks() throws Exception
  {
    var result=contours(grid(2,2,(short)100,(short)100,(short)0,(short)0),50);
    for(var s:result.segments())
      if(s.elevationMeters()==50)
      {
        assertEquals(60.5,s.from().latitude(),1e-12);
        assertEquals(60.5,s.to().latitude(),1e-12);
        var mark=TerrainContours.hachure(s,30).orElseThrow();
        assertTrue(mark.to().latitude()<mark.from().latitude());
        assertEquals(mark.from().longitude(),mark.to().longitude(),1e-12);
      }
  }

  @Test public void negativeLevelsAndFlatPlateaus() throws Exception
  {
    var r=contours(grid(2,2,(short)-105,(short)5,(short)-105,(short)5),50);
    assertEquals(java.util.Set.of(-100,-50,0),
        new HashSet<>(r.segments().stream().map(TerrainContours.Segment::elevationMeters).toList()));
    assertTrue(contours(grid(2,2,(short)50,(short)50,(short)50,(short)50),10).segments().isEmpty());
  }

  @Test public void exactRidgeDrawnOnceWithoutAmbiguousMark() throws Exception
  {
    var r=contours(grid(2,3,(short)0,(short)50,(short)0,(short)0,(short)50,(short)0),50);
    assertEquals(1,r.segments().size());
    var s=r.segments().get(0);
    assertEquals(30.5,s.from().longitude(),0);
    assertEquals(30.5,s.to().longitude(),0);
    assertFalse(s.hachureEligible());
    assertTrue(TerrainContours.hachure(s,10).isEmpty());
  }

  @Test public void missingCornerSuppressesEntireCell() throws Exception
  {
    var r=contours(grid(2,3,(short)0,(short)100,(short)200,
        TerrainGrid.NO_DATA,(short)100,(short)200),50);
    assertEquals(1,r.validCells());
    assertEquals(1,r.missingCells());
    assertFalse(r.segments().isEmpty());
    for(var s:r.segments())
      assertTrue(s.from().longitude()>=30.5 && s.to().longitude()>=30.5);
  }

  @Test public void saddleIsDeterministicAndWindowSeamsAgree() throws Exception
  {
    var g=grid(2,3,(short)100,(short)0,(short)100,(short)0,(short)100,(short)0);
    var all=contours(g,50);
    assertEquals(all,contours(g,50));
    var left=TerrainContours.extract(g,0,1,0,1,50,100,()->false);
    var right=TerrainContours.extract(g,0,1,1,2,50,100,()->false);
    var shared=new TerrainContours.Point(60.5,30.5);
    assertTrue(left.segments().stream().anyMatch(s->s.elevationMeters()==50 &&
        (s.from().equals(shared)||s.to().equals(shared))));
    assertTrue(right.segments().stream().anyMatch(s->s.elevationMeters()==50 &&
        (s.from().equals(shared)||s.to().equals(shared))));
  }

  @Test public void preservesPositiveDatelineAndRejectsWrappingHachure() throws Exception
  {
    var g=new TerrainGrid(0,179,1,180,2,2,TerrainGrid.Datum.EGM96,
        new short[]{100,100,0,0});
    assertEquals(180,g.longitudeAt(1),0);
    assertTrue(contours(g,50).segments().stream().anyMatch(s->
        s.from().longitude()==180 || s.to().longitude()==180));
    var segment=new TerrainContours.Segment(50,new TerrainContours.Point(0,179.99999),
        new TerrainContours.Point(1,179.99999),true);
    assertTrue(TerrainContours.hachure(segment,100).isEmpty());
  }

  @Test public void limitsAndCancellationDoNotReturnPartialGeometry() throws Exception
  {
    var g=grid(2,2,(short)0,(short)100,(short)0,(short)100);
    assertThrows(IllegalArgumentException.class,()->TerrainContours.extract(g,0,1,0,1,1,1,()->false));
    assertThrows(IllegalArgumentException.class,()->TerrainContours.extract(g,0,2,0,1,1,100,()->false));
    assertThrows(IllegalArgumentException.class,()->TerrainContours.extract(g,0,1,0,1,0,100,()->false));
    AtomicInteger checks=new AtomicInteger();
    assertThrows(InterruptedIOException.class,()->TerrainContours.extract(g,0,1,0,1,1,1000,
        ()->checks.incrementAndGet()>4));
    assertThrows(UnsupportedOperationException.class,()->contours(g,50).segments().clear());
    assertThrows(IndexOutOfBoundsException.class,()->g.sampleAt(0,2));
    assertThrows(IndexOutOfBoundsException.class,()->g.latitudeAt(-1));
  }
}
