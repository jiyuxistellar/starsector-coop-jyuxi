package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import coop.campaign.CoopExplorationDefenders;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
/** Off-map survey defense API/state-machine simulation, not Windows multiplayer. */
class CoopD11CTDefendersTest {
 static final String ID="defender-entity:planet";
 static MemoryAPI memory(Map<String,Object> map){return api(MemoryAPI.class,(m,a)->switch(m){case "get","getFleet"->map.get(a[0]);case "set"->{map.put((String)a[0],a[1]);yield null;}case "unset"->{map.remove(a[0]);yield null;}case "contains"->map.containsKey(a[0]);default->null;});}
 static class World {
  final CoopD11AORegressionTest.World move=new CoopD11AORegressionTest.World();final Map<String,Object> planetData=new HashMap<>(),fleetData=new HashMap<>();final MemoryAPI planetMemory=memory(planetData),fleetMemory=memory(fleetData);
  int despawns,scriptRemoves;boolean busy,invalidPosition;
  final List<com.fs.starfarer.api.fleet.FleetMemberAPI> members=new ArrayList<>();
  final FleetDataAPI roster=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?members:m.equals("getNumMembers")?members.size():null);
  final CampaignFleetAPI defender=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->"native-local-defense";case "getMemoryWithoutUpdate"->fleetMemory;case "getFleetData"->roster;case "getLocation"->new org.lwjgl.util.vector.Vector2f();case "getBattle"->busy?api(BattleAPI.class,(n,b)->null):null;case "despawn"->{despawns++;yield null;}default->null;});
  final SectorEntityToken planet=api(SectorEntityToken.class,(m,a)->switch(m){case "getId"->"planet";case "getMemoryWithoutUpdate"->planetMemory;case "getContainingLocation"->move.remote;case "getLocation"->invalidPosition?new org.lwjgl.util.vector.Vector2f(Float.NaN,0):move.enemyAt;case "removeScriptsOfClass"->{scriptRemoves++;yield null;}default->null;});
  final SectorAPI sector=api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->move.player;case "getEntityById"->"planet".equals(a[0])?planet:null;case "getAllLocations"->List.of(move.remote);default->null;});
  World(){planetData.put("$defenderFleet",defender);planetData.put("$hasDefenders",true);Global.setSector(sector);CoopExplorationDefenders.resolve(sector,ID);}
 }
 @AfterEach void clear(){Global.setSector(null);}
 @TestFactory Stream<DynamicTest> allThreeSupportingPlayersCanStageAtOffMapDefenders(){return IntStream.range(0,3).mapToObj(i->DynamicTest.dynamicTest("support "+i,()->{
  var w=new World();var anchor=CoopRemoteBattleStaging.stage(w.sector,w.move.player,w.defender,true);assertSame(w.move.remote,w.move.current[0]);assertEquals(1100,w.move.at.x);assertEquals("",CoopBattleBridge.engagementContextBlockReason(w.sector,w.move.player,w.defender));assertNull(w.defender.getContainingLocation());anchor.restore();assertSame(w.move.original,w.move.current[0]);assertEquals(0,w.move.movedTarget);
 }));}
 @Test void directResolutionStampsIdentityBeforePeriodicScan(){var w=new World();assertEquals(ID,CoopExplorationDefenders.id(w.defender));assertSame(w.planet,CoopExplorationDefenders.origin(w.sector,w.defender));}
 @Test void missingDefenderOrConsentCannotMoveTheSupportingPlayer(){var w=new World();assertThrows(IllegalStateException.class,()->CoopRemoteBattleStaging.stage(w.sector,w.move.player,w.defender,false));w.planetData.remove("$defenderFleet");assertThrows(IllegalStateException.class,()->CoopRemoteBattleStaging.stage(w.sector,w.move.player,w.defender,true));assertSame(w.move.original,w.move.current[0]);}
 @Test void busyDefenderCannotStartAnotherBattle(){var w=new World();w.busy=true;assertThrows(IllegalStateException.class,()->CoopRemoteBattleStaging.stage(w.sector,w.move.player,w.defender,true));assertSame(w.move.original,w.move.current[0]);}
 @Test void invalidPlanetCoordinatesDoNotMovePlayer(){var w=new World();w.invalidPosition=true;assertThrows(IllegalStateException.class,()->CoopRemoteBattleStaging.stage(w.sector,w.move.player,w.defender,true));assertSame(w.move.original,w.move.current[0]);}
 @Test void resultReconcilerFindsAndCompletesMemoryHeldDefense(){var w=new World();var engine=new CoopBattleResultReconciler.EngineFleets(()->w.sector,()->{},id->{});assertTrue(engine.exists(ID));assertTrue(engine.despawn(ID));assertEquals(1,w.despawns);assertEquals(true,w.planetData.get("$defenderFleetDefeated"));assertFalse(w.planetData.containsKey("$hasDefenders"));assertFalse(w.planetData.containsKey("$defenderFleet"));assertNull(CoopExplorationDefenders.resolve(w.sector,ID));assertTrue(engine.despawn(ID));assertEquals(1,w.despawns);assertEquals(1,w.scriptRemoves);}
 @Test void completionCannotDeleteANewlyReplacedDefender(){var w=new World();var replacement=api(CampaignFleetAPI.class,(m,a)->null);w.planetData.put("$defenderFleet",replacement);assertFalse(CoopExplorationDefenders.markDefeated(w.sector,w.defender));assertSame(replacement,w.planetData.get("$defenderFleet"));assertFalse(w.planetData.containsKey("$defenderFleetDefeated"));}
 @Test void memoryHeldSurvivorsAreNotDeclaredDeadFromNativeOffMapLiveness()throws Exception{
  var w=new World();w.members.add(api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(m,a)->null));
  var bridge=new CoopBattleBridge(new coop.testing.RecordingNetService(coop.net.CoopConnectionRole.HOST),coop.testing.TestSessions.activeHostSession(),()->1000,new coop.time.CoopSharedPauseCoordinator());
  var c=Class.forName("coop.combat.CoopBattleBridge$PendingResult");var ctor=c.getDeclaredConstructors()[0];ctor.setAccessible(true);Object pending=ctor.newInstance("battle","WIN",List.of(ID),1L);var method=CoopBattleBridge.class.getDeclaredMethod("buildResult",SectorAPI.class,c);method.setAccessible(true);var result=(CoopBattleResult)method.invoke(bridge,w.sector,pending);assertTrue(result.destroyedFleetIds().isEmpty());assertTrue(w.planetData.containsKey("$defenderFleet"));
 }
}
