package coop.campaign;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.campaign.CoopD11ASBountyTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BGBountyNavigationTest {
 @Test void courseUsesPublishedClueRatherThanAnEntityWithTheSameIdElsewhere(){var old=Global.getSector();try{
  var right=api(StarSystemAPI.class,(m,a)->m.equals("getId")?"right":null);var wrong=api(StarSystemAPI.class,(m,a)->m.equals("getId")?"wrong":null);
  var clue=api(SectorEntityToken.class,(m,a)->m.equals("getContainingLocation")?right:null);var impostor=api(SectorEntityToken.class,(m,a)->m.equals("getContainingLocation")?wrong:null);
  var system=api(StarSystemAPI.class,(m,a)->switch(m){case "getId"->"right";case "getEntityById"->clue;case "getFleets"->List.of();default->null;});SectorEntityToken[] course={null};
  Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getEntityById"->impostor;case "getAllLocations","getStarSystems"->List.of(system);case "layInCourseFor"->{course[0]=(SectorEntityToken)a[0];yield null;}default->null;}));
  var mirror=new CoopHostBountySync.Mirror(new CoopHostBountySync.Row("bounty:t","联合赏金","t","right","clue",8000,10));
  assertSame(clue,mirror.getMapLocation(null));mirror.buttonPressConfirmed(CoopHostBountySync.Mirror.NAVIGATE,null);assertSame(clue,course[0]);
 }finally{Global.setSector(old);CoopLocationsReset();}}
 private void CoopLocationsReset(){coop.fleet.CoopLocations.invalidate();}
 @Test void missingClueNavigatesToKnownSystemAndMissingEverythingDoesNotInventFleet(){var old=Global.getSector();try{
  var anchor=api(SectorEntityToken.class,(m,a)->null);var system=api(StarSystemAPI.class,(m,a)->m.equals("getId")?"sys":m.equals("getCenter")?anchor:m.equals("getFleets")?List.of():null);SectorEntityToken[] course={null};
  Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getAllLocations","getStarSystems"->List.of(system);case "layInCourseFor"->{course[0]=(SectorEntityToken)a[0];yield null;}default->null;}));
  var mirror=new CoopHostBountySync.Mirror(new CoopHostBountySync.Row("bounty:t","赏金","t","sys","missing",8000,10));mirror.buttonPressConfirmed(CoopHostBountySync.Mirror.NAVIGATE,null);assertSame(anchor,course[0]);
  var absent=new CoopHostBountySync.Mirror(new CoopHostBountySync.Row("bounty:x","赏金","x","absent","",8000,10));assertNull(absent.getMapLocation(null));
 }finally{Global.setSector(old);CoopLocationsReset();}}
}
