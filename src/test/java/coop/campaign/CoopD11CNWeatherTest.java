package coop.campaign;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellState;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker;
import coop.net.*;
import coop.testing.*;
import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
/** Native CellStateTracker tests; this does not render OpenGL or assert matching lightning pixels. */
class CoopD11CNWeatherTest {
 static class Grid extends HyperspaceTerrainPlugin {
  Grid(int size){tiles=new int[size][size];activeCells=new CellStateTracker[size][size];auto=new com.fs.starfarer.api.impl.campaign.terrain.HyperspaceAutomaton(size,size,5,10);}
  public int[] getTile(org.lwjgl.util.vector.Vector2f point){return new int[]{1,1};}
  int[][] automatonCells(){return auto.getCells();}
  public float getTileSize(){return 100;}
  public float[] getTileCenter(int i,int j){return new float[]{i*100,j*100};}
  public void forceClearSampleCache(){}
 }
 @AfterEach void clear(){Global.setSector(null);}
 @TestFactory Collection<DynamicTest> eachNativeStormPhaseConvergesDespiteDifferentLocalState(){
  var cases=new ArrayList<DynamicTest>();for(var phase:CellState.values())cases.add(DynamicTest.dynamicTest(phase.name(),()->{
   var h=new Grid(4);var g=new Grid(4);var cell=new CellStateTracker(1,2,9,10);cell.wane(12);cell.state=phase;cell.wait=3;cell.signal=5;cell.wane=6;
   h.getActiveCells()[1][2]=cell;h.getTiles()[1][2]=2;g.getTiles()[1][2]=-1;g.getActiveCells()[1][2]=new CellStateTracker(1,2,99,99);
   CoopHyperspaceWeatherSync.apply(g,CoopHyperspaceWeatherSync.capture(h,1,2));assertEquals(2,g.getTiles()[1][2]);
   if(phase==CellState.OFF)assertNull(g.getActiveCells()[1][2]);else{var copy=g.getActiveCells()[1][2];assertEquals(phase,copy.state);assertEquals(3,copy.wait);assertEquals(5,copy.signal);assertEquals(6,copy.wane);assertEquals(cell.getSignalBrightness(),copy.getSignalBrightness(),.0001);}
  }));return cases;
 }
 @Test void malformedLastCellCannotPartiallyOverwriteEarlierCells() throws Exception {
  var h=new Grid(4);var g=new Grid(4);h.getTiles()[0][0]=2;g.getTiles()[0][0]=7;
  var p=new JSONObject(CoopHyperspaceWeatherSync.capture(h,1,1));var cells=p.getJSONArray("cells");cells.getJSONArray(cells.length()-1).put(0,999);
  assertThrows(IllegalArgumentException.class,()->CoopHyperspaceWeatherSync.apply(g,p.toString()));assertEquals(7,g.getTiles()[0][0]);
 }
 @Test void mismatchedGeometryAndOversizedPacketsDoNotTouchTheGrid(){
  var h=new Grid(4);var g=new Grid(3);assertThrows(IllegalArgumentException.class,()->CoopHyperspaceWeatherSync.apply(g,CoopHyperspaceWeatherSync.capture(h,1,1)));
  assertThrows(IllegalArgumentException.class,()->CoopHyperspaceWeatherSync.apply(g,"x".repeat(CoopHyperspaceWeatherSync.MAX_BYTES+1)));
 }
 @Test void actualReceiveRouteRejectsOutsidersAndOldSequences(){
  var h=new Grid(4);var g=new Grid(4);var terrain=api(CampaignTerrainAPI.class,(n,a)->n.equals("getPlugin")?g:null);
  var hyper=api(LocationAPI.class,(n,a)->n.equals("getTerrainCopy")?List.of(terrain):null);
  var sector=api(SectorAPI.class,(n,a)->n.equals("getHyperspace")?hyper:null);
  var net=new RecordingNetService(CoopConnectionRole.GUEST);var session=TestSessions.activeGuestSession();var sync=new CoopHyperspaceWeatherSync(net,session);
  h.getTiles()[0][0]=2;String payload=CoopHyperspaceWeatherSync.capture(h,1,1);
  var message=new CoopMessages.Message(CoopMessages.Type.HYPERSPACE_WEATHER,"session-a",10,1000,payload).withSenderId("stranger");
  sync.handle(message,sector);assertEquals(0,g.getTiles()[0][0]);sync.handle(new CoopMessages.Message(message.type(),message.sessionId(),message.seq(),message.sentAtMillis(),message.payloadJson(),"host-player"),sector);assertEquals(2,g.getTiles()[0][0]);
  h.getTiles()[0][0]=3;var stale=new CoopMessages.Message(CoopMessages.Type.HYPERSPACE_WEATHER,"session-a",9,1001,CoopHyperspaceWeatherSync.capture(h,1,1)).withSenderId("host-player");sync.handle(stale,sector);assertEquals(2,g.getTiles()[0][0]);
 }
 @Test void largeGridsStillSendAtMost625Cells() throws Exception {var g=new Grid(100);var p=new JSONObject(CoopHyperspaceWeatherSync.capture(g,50,50));assertEquals(625,p.getJSONArray("cells").length());assertTrue(p.toString().length()<CoopHyperspaceWeatherSync.MAX_BYTES);}
 @Test void expiredCountersAndRepeatedStormSnapshotsDoNotRestartTheLightningBurst(){
  var h=new Grid(4);var g=new Grid(4);var cell=new CellStateTracker(1,1,0,1);cell.state=CellState.STORM;cell.signal=-10;
  h.getActiveCells()[1][1]=cell;String packet=CoopHyperspaceWeatherSync.capture(h,1,1);
  CoopHyperspaceWeatherSync.apply(g,packet);var original=g.getActiveCells()[1][1].flicker;assertNotNull(original);
  CoopHyperspaceWeatherSync.apply(g,packet);assertSame(original,g.getActiveCells()[1][1].flicker);assertEquals(-10,g.getActiveCells()[1][1].signal);
 }

 @Test void nativeAutomatonDoesNotImmediatelyUndoTheReceivedStormState(){
  var h=new Grid(4);var g=new Grid(4);h.automatonCells()[1][1]=1;g.automatonCells()[1][1]=0;
  var cell=new CellStateTracker(1,1,0,1);cell.state=CellState.STORM;h.getActiveCells()[1][1]=cell;
  CoopHyperspaceWeatherSync.apply(g,CoopHyperspaceWeatherSync.capture(h,1,1));assertEquals(1,g.automatonCells()[1][1]);assertEquals(CellState.STORM,g.getActiveCells()[1][1].state);
 }
 @Test void activeHostSendsAtMostOncePerSecondAndSkipsBacklog(){
  var grid=new Grid(4);var blocked=new java.util.concurrent.atomic.AtomicBoolean(false);
  var net=new RecordingNetService(CoopConnectionRole.HOST){public boolean outboundBacklogged(){return blocked.get();}};
  var terrain=api(CampaignTerrainAPI.class,(n,a)->n.equals("getPlugin")?grid:null);
  var hyper=api(LocationAPI.class,(n,a)->n.equals("getTerrainCopy")?List.of(terrain):null);
  var player=api(CampaignFleetAPI.class,(n,a)->n.equals("getContainingLocation")?hyper:n.equals("getLocation")?new org.lwjgl.util.vector.Vector2f():null);
  var sector=api(SectorAPI.class,(n,a)->n.equals("getPlayerFleet")?player:n.equals("getHyperspace")?hyper:null);
  var sync=new CoopHyperspaceWeatherSync(net,TestSessions.activeHostSession());sync.tick(sector,1000);sync.tick(sector,1100);assertEquals(1,net.sent.size());
  blocked.set(true);sync.tick(sector,2000);assertEquals(1,net.sent.size());blocked.set(false);sync.tick(sector,3000);assertEquals(2,net.sent.size());
 }

}
