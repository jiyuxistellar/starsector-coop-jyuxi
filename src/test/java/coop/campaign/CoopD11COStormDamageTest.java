package coop.campaign;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.*;
import coop.testing.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
/** Executes the supplied game's applyStormStrikes bytecode against API fixtures; no live clients. */
class CoopD11COStormDamageTest {
 static class Grid extends CoopD11CNWeatherTest.Grid {
  final SectorEntityToken origin=api(SectorEntityToken.class,(m,a)->m.equals("getLocation")?new Vector2f():null);
  Grid(){super(4);}
  public SectorEntityToken getEntity(){return origin;}
  void strike(CellStateTracker cell,CampaignFleetAPI fleet){applyStormStrikes(cell,fleet,.01f);}
 }
 @Test void ownerRollsNativeDamageOnceWhileAllThreePlayerMirrorsAreProtected(){
  var oldSettings=Global.getSettings();var oldSector=Global.getSector();
  try {
   Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){case "getFloat","getSpeedPerBurnLevel"->20f;default->null;}));
   var grid=new Grid();var terrain=api(CampaignTerrainAPI.class,(m,a)->m.equals("getPlugin")?grid:null);
   var hyper=api(LocationAPI.class,(m,a)->m.equals("getTerrainCopy")?List.of(terrain):null);
   var dynamic=api(DynamicStatsAPI.class,(m,a)->m.equals("getValue")?1f:null);
   var fleetStats=api(MutableFleetStatsAPI.class,(m,a)->m.equals("getDynamic")?dynamic:null);
   var stat=api(MutableShipStatsAPI.class,(m,a)->switch(m){case "getSuppliesToRecover"->new MutableStat(10);case "getArmorBonus"->new StatBonus();case "getDynamic"->dynamic;default->null;});
   var spec=api(ShipHullSpecAPI.class,(m,a)->m.equals("getArmorRating")?100f:null);
   var crChanges=new ArrayList<Float>();var hullChanges=new ArrayList<Float>();
   var repair=api(RepairTrackerAPI.class,(m,a)->switch(m){case "getCR","getBaseCR"->.7f;case "applyCREvent"->{crChanges.add((float)a[0]);yield null;}default->null;});
   var status=api(FleetMemberStatusAPI.class,(m,a)->{if(m.equals("applyDamage"))hullChanges.add((float)a[0]);return m.equals("getHullFraction")?1f:null;});
   var member=api(FleetMemberAPI.class,(m,a)->switch(m){case "getStats"->stat;case "getRepairTracker"->repair;case "getHullSpec"->spec;case "getStatus"->status;case "getDeployCost"->.1f;default->null;});
   var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(member):null);
   var memories=new ArrayList<Map<String,Object>>();var scripts=new ArrayList<List<EveryFrameScript>>();var fleets=new ArrayList<CampaignFleetAPI>();
   for(int i=0;i<4;i++){
    var values=new HashMap<String,Object>();memories.add(values);var activeScripts=new ArrayList<EveryFrameScript>();scripts.add(activeScripts);
    var memory=api(MemoryAPI.class,(m,a)->switch(m){case "contains"->values.containsKey(a[0]);case "get"->values.get(a[0]);case "set"->{values.put((String)a[0],a[1]);yield null;}case "unset"->{values.remove(a[0]);yield null;}default->null;});
    fleets.add(api(CampaignFleetAPI.class,(m,a)->switch(m){case "getContainingLocation"->hyper;case "getLocation","getLocationInHyperspace","getVelocity"->new Vector2f();case "getStats"->fleetStats;case "getMemoryWithoutUpdate"->memory;case "getFleetData"->data;case "isAlive"->true;case "addScript"->{activeScripts.add((EveryFrameScript)a[0]);yield null;}case "removeScriptsOfClass"->{activeScripts.removeIf(((Class<?>)a[0])::isInstance);yield null;}default->null;}));
   }
   var sector=api(SectorAPI.class,(m,a)->switch(m){case "getHyperspace"->hyper;case "getPlayerFleet"->fleets.get(0);default->null;});Global.setSector(sector);
   for(int i=1;i<4;i++)CoopGuestMirrorHandle.publish("guest-"+i,fleets.get(i));
   var net=new RecordingNetService(CoopConnectionRole.HOST);var sync=new CoopHyperspaceWeatherSync(net,TestSessions.activeHostSession());sync.tick(sector,1000);
   var cell=new HyperspaceTerrainPlugin.CellStateTracker(1,1,0,0);cell.state=HyperspaceTerrainPlugin.CellState.STORM;
   cell.flicker=new com.fs.starfarer.api.util.FlickerUtilV2(){public boolean isPeakFrame(){return true;}public float getWait(){return 0;}};
   grid.strike(cell,fleets.get(0));assertEquals(1,crChanges.size());assertEquals(1,hullChanges.size());assertTrue(crChanges.get(0)<0);assertTrue(hullChanges.get(0)>0);
   for(int i=1;i<4;i++)grid.strike(cell,fleets.get(i));
   assertEquals(1,crChanges.size(),"mirrors cannot apply a second CR loss");assertEquals(1,hullChanges.size(),"mirrors cannot roll a second hull loss");
   grid.strike(cell,fleets.get(0));assertEquals(1,crChanges.size(),"native timeout deduplicates repeat fleet calls");
   sync.tick(sector,1016);for(int i=1;i<4;i++)assertTrue(scripts.get(i).isEmpty(),"mirrors cannot keep their own storm acceleration script");
   sync.reset();for(int i=1;i<4;i++)assertFalse(memories.get(i).containsKey(HyperspaceTerrainPlugin.STORM_STRIKE_TIMEOUT_KEY));
   assertTrue(memories.get(0).containsKey(HyperspaceTerrainPlugin.STORM_STRIKE_TIMEOUT_KEY),"owner's native timeout is preserved");
  } finally {CoopHyperspaceWeatherSync.restoreNativePulses();CoopGuestMirrorHandle.clear();Global.setSector(oldSector);Global.setSettings(oldSettings);}
 }
}
