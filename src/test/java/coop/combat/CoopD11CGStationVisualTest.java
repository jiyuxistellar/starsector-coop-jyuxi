package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CGStationVisualTest {
 static final String ROOT=new CoopBattleEntityId("host","fleet-member:station-host").wireKey();
 static final String PART=new CoopBattleEntityId("host","engine-part:host-turret").wireKey();
 static CoopCombatAuthorityFrame.EntityState state(String id,String hull){return new CoopCombatAuthorityFrame.EntityState(id,"",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.HOSTILE,hull,"",0,0,0,0,0,0,1,0,false,false,CoopShieldType.NONE,0,0,0,true,"","","");}
 static ShipAPI ship(String hull,ShipAPI parent,float x,boolean root){
  var spec=api(com.fs.starfarer.api.combat.ShipHullSpecAPI.class,(m,a)->m.equals("getHullId")?hull:null);
  return api(ShipAPI.class,(m,a)->switch(m){case "getOwner"->1;case "getHullSpec"->spec;case "isStation"->root;case "isStationModule"->parent!=null;case "getParentStation"->parent;case "getLocation"->new Vector2f(x,0);case "getFacing"->0f;case "isAlive"->true;default->null;});
 }
 static CoopCombatNativeRuntime.State attached(String parent,float x){return new CoopCombatNativeRuntime.State(0,false,"",0,0,0,0,0,List.of(),List.of(),CoopCombatNativeRuntime.NORMAL,CoopCombatNativeRuntime.NO_TARGET,CoopCombatNativeRuntime.NO_LIMITS,new CoopCombatNativeRuntime.Attachment(parent,x,0,0));}
 @Test void stationRootsUseUniqueHullInsteadOfProcessLocalMemberId(){
  for(String hull:List.of("station_lowtech1","station_midline1","station_hightech1","station_level3_lowtech","remnant_station")){
   var root=ship(hull,null,0,true);assertSame(root,CoopCombatStationBinding.find(state(ROOT,hull),null,Map.of(),List.of(root),s->true));
   assertNull(CoopCombatStationBinding.find(state(ROOT,hull),null,Map.of(),List.of(root,ship(hull,null,0,true)),s->true));
  }
 }
 @Test void repeatedModuleHullsResolveByTheirOwnParentAndMountRatherThanFleetMemberId(){
  var parent=ship("station",null,0,true);var foreign=ship("station",null,0,true);
  var left=ship("turret",parent,-100,false);var right=ship("turret",parent,100,false);var unrelated=ship("turret",foreign,100,false);
  assertSame(right,CoopCombatStationBinding.find(state(PART,"turret"),attached(ROOT,100),Map.of(ROOT,parent),List.of(left,unrelated,right),s->true));
  assertSame(left,CoopCombatStationBinding.find(state(PART,"turret"),attached(ROOT,-100),Map.of(ROOT,parent),List.of(left,right),s->true));
  assertNull(CoopCombatStationBinding.find(state(PART,"turret"),attached(ROOT,100),Map.of(),List.of(right),s->true));
  assertNull(CoopCombatStationBinding.find(state(PART,"turret"),attached(ROOT,100),Map.of(ROOT,parent),List.of(right),s->false));
 }
 @Test void actualReplicaBindsTheNativeStationTreeWithoutSpawningStandaloneModules(){
  var old=com.fs.starfarer.api.Global.getSector();try{
   com.fs.starfarer.api.Global.setSector(null);
   var root=ship("station",null,0,true);var part=ship("turret",root,100,false);
   var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getShips"->List.of(root,part);case "isEntityInPlay"->true;case "createFXDrone"->throw new AssertionError("must bind native module");default->null;});
   var replica=new CoopCombatEngineReplica(engine,"guest",v->{});
   replica.nativeStates(Map.of(PART,attached(ROOT,100)));
   assertSame(root,replica.find(state(ROOT,"station")));
   assertSame(part,replica.find(state(PART,"turret")));
   assertEquals(PART,replica.entityId(part));
  }finally{com.fs.starfarer.api.Global.setSector(old);}
 }
 @Test void deploymentWithoutFlagshipKeepsEffectsAgingForSecondThirdAndFourthPlayer(){
  for(int players:List.of(2,3,4))for(int player=1;player<players;player++){
   var paused=new AtomicBoolean(true);var ui=api(CombatUIAPI.class,(m,a)->m.equals("isShowingDeploymentDialog")?true:null);
   var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "isPaused"->paused.get();case "setPaused"->{paused.set((boolean)a[0]);yield null;}case "getCombatUI"->ui;default->null;});
   for(int frame=0;frame<120;frame++){paused.set(true);assertTrue(CoopCombatReplicaUiClock.release(engine));assertFalse(paused.get());}
  }
 }
 @Test void ordinaryModalOrNoPanelDoesNotReleaseAPause(){
  var writes=new AtomicInteger();var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "isPaused","isUIShowingDialog"->true;case "setPaused"->{writes.incrementAndGet();yield null;}case "getCombatUI"->api(CombatUIAPI.class,(n,b)->null);default->null;});
  assertFalse(CoopCombatReplicaUiClock.release(engine));assertEquals(0,writes.get());
 }
}
