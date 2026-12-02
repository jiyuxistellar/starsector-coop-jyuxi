package coop.campaign;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import coop.testing.*;
import coop.fleet.CoopGuestMirrorHandle;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11COWeatherTest {
 @AfterEach void clear(){CoopHyperspaceWeatherSync.restoreNativePulses();CoopGuestMirrorHandle.clear();Global.setSector(null);}
 @Test void hostIncludesRemoteGuestRegionEvenWhenHostIsInsideAStarSystem() throws Exception {
  var grid=new CoopD11CNWeatherTest.Grid(80){public int[] getTile(Vector2f p){return new int[]{(int)p.x,(int)p.y};}};
  var terrain=api(CampaignTerrainAPI.class,(m,a)->m.equals("getPlugin")?grid:null);
  var hyper=api(LocationAPI.class,(m,a)->m.equals("getTerrainCopy")?List.of(terrain):null);
  var system=api(LocationAPI.class,(m,a)->null);
  var clock=api(CampaignClockAPI.class,(m,a)->m.equals("getTimestamp")?1000L:null);
  var host=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getContainingLocation"->system;case "getLocation","getLocationInHyperspace"->new Vector2f(1,1);default->null;});
  var guest=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getContainingLocation"->hyper;case "getLocation","getLocationInHyperspace"->new Vector2f(60,60);case "isAlive"->true;default->null;});
  CoopGuestMirrorHandle.publish("guest-player",guest);
  var sector=api(SectorAPI.class,(m,a)->switch(m){case "getHyperspace"->hyper;case "getPlayerFleet"->host;case "getClock"->clock;default->null;});Global.setSector(sector);
  var net=new RecordingNetService(CoopConnectionRole.HOST);var sync=new CoopHyperspaceWeatherSync(net,TestSessions.activeHostSession());
  sync.tick(sector,1000);assertEquals(1,net.sent.size());var rows=new JSONObject(net.sent.get(0).payloadJson()).getJSONArray("cells");boolean found=false;
  for(int i=0;i<rows.length();i++)if(rows.getJSONArray(i).getInt(0)==60&&rows.getJSONArray(i).getInt(1)==60)found=true;
  assertTrue(found,"host-only weather patches leave distant guests unsynchronized");sync.reset();
 }

 @Test void fourDistantAreasAreBoundedAndOverlapsAreDeduplicated() throws Exception {
  var grid=new CoopD11CNWeatherTest.Grid(200);var centers=List.of(new int[]{20,20},new int[]{60,60},new int[]{100,100},new int[]{140,140});
  assertEquals(2500,CoopHyperspaceWeatherSync.region(grid,centers).size());
  assertEquals(625,CoopHyperspaceWeatherSync.region(grid,List.of(centers.get(0),centers.get(0))).size());
  assertEquals(2500,new JSONObject(CoopHyperspaceWeatherSync.captureRegions(grid,centers,10,123)).getJSONArray("cells").length());
 }
 @Test void remoteNativeCellsAdvanceOnceAndNativeHostAreaIsLeftToTheEngine(){
  var grid=new CoopD11CNWeatherTest.Grid(100){public float getTileSize(){return 1000;}};
  var remote=new com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker(60,60,2,2);
  var near=new com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker(10,10,2,2);
  grid.getActiveCells()[60][60]=remote;grid.getActiveCells()[10][10]=near;
  var keys=CoopHyperspaceWeatherSync.region(grid,List.of(new int[]{60,60},new int[]{10,10}));
  CoopHyperspaceWeatherSync.advanceRemote(grid,keys,new int[]{10,10},.1f,123);
  assertEquals(1.9f,remote.wait,.0001);assertEquals(2,near.wait);assertEquals(0,CoopHyperspaceWeatherSync.region(grid,List.of()).size());
 }
 @Test void pausedCampaignDoesNotAdvanceRemoteWeather(){
  var grid=new CoopD11CNWeatherTest.Grid(100);var cell=new com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker(60,60,2,2);grid.getActiveCells()[60][60]=cell;
  CoopHyperspaceWeatherSync.advanceRemote(grid,CoopHyperspaceWeatherSync.region(grid,List.of(new int[]{60,60})),null,0,1);assertEquals(2,cell.wait);
 }
 @Test void sharedClockGivesIdenticalLightningForDifferentFrameCadences(){
  var a=new CoopStormPulse(0,123);var b=new CoopStormPulse(0,123);
  for(int i=0;i<1000;i++){double t=i*.01;a.sample(t);if(i%2==0)b.sample(t-.005);b.sample(t);assertEquals(a.getBrightness(),b.getBrightness());assertEquals(a.getAngle(),b.getAngle());}
 }
 @Test void duplicateSnapshotsAndClockRollbackCannotReplayALightningHit(){
  var p=new CoopStormPulse(0,0);p.sample(0);p.sample(1.51);assertTrue(p.isPeakFrame());p.sample(1.51);assertTrue(p.isPeakFrame(),"same frame may test several fleets");p.sample(1.52);assertFalse(p.isPeakFrame());p.sample(1.49);assertFalse(p.isPeakFrame());p.sample(1.51);assertFalse(p.isPeakFrame(),"time correction must not replay a strike");
 }
 @Test void receivedPulseSurvivesRepeatedPatchesAndIsRemovedBeforeSave(){
  var h=new CoopD11CNWeatherTest.Grid(4);var g=new CoopD11CNWeatherTest.Grid(4);var c=new com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker(1,1,0,0);c.state=com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellState.STORM;h.getActiveCells()[1][1]=c;
  var packet=CoopHyperspaceWeatherSync.captureRegions(h,List.of(new int[]{1,1}),10,123);CoopHyperspaceWeatherSync.apply(g,packet);var original=g.getActiveCells()[1][1].flicker;
  assertInstanceOf(CoopStormPulse.class,original);CoopHyperspaceWeatherSync.apply(g,packet);assertSame(original,g.getActiveCells()[1][1].flicker);
  CoopHyperspaceWeatherSync.restoreNativePulses();assertFalse(g.getActiveCells()[1][1].flicker instanceof CoopStormPulse);
 }

 @Test void pausedNativeFlickerAdvanceCannotKeepReapplyingAPeak(){
  var pulse=new CoopStormPulse(0,0);pulse.sample(0);pulse.sample(1.51);assertTrue(pulse.isPeakFrame());pulse.advance(0);assertFalse(pulse.isPeakFrame());
 }
 @Test void abandonedRegionsDoNotLeaveUnboundedSessionAdapters(){
  var h=new CoopD11CNWeatherTest.Grid(80);var g=new CoopD11CNWeatherTest.Grid(80);
  for(int[] center:List.of(new int[]{15,15},new int[]{60,60})){
   var c=new com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker(center[0],center[1],0,0);c.state=com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellState.STORM;h.getActiveCells()[center[0]][center[1]]=c;
   CoopHyperspaceWeatherSync.apply(g,CoopHyperspaceWeatherSync.captureRegions(h,List.of(center),10,123));
  }
  assertFalse(g.getActiveCells()[15][15].flicker instanceof CoopStormPulse);assertInstanceOf(CoopStormPulse.class,g.getActiveCells()[60][60].flicker);
 }

 @Test void nativeBoundaryClearingDoesNotRestartTheRemoteStormEveryFrame(){
  var grid=new CoopD11CNWeatherTest.Grid(80){public float getTileSize(){return 1000;}};
  var cell=new com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker(23,10,2,2);grid.getActiveCells()[23][10]=cell;
  var keys=CoopHyperspaceWeatherSync.region(grid,List.of(new int[]{23,10}));var retained=new HashMap<Long,com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker>();
  CoopHyperspaceWeatherSync.advanceRemote(grid,keys,new int[]{10,10},.1f,123,retained);grid.getActiveCells()[23][10]=null;
  CoopHyperspaceWeatherSync.advanceRemote(grid,keys,new int[]{10,10},.1f,123,retained);assertSame(cell,grid.getActiveCells()[23][10]);assertEquals(1.8f,cell.wait,.0001);
 }
}
