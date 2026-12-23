package coop.combat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
/** API simulations, not Windows multiplayer acceptance. */
class CoopD11DDStationStateTest {
 com.fs.starfarer.api.SettingsAPI old;
 @BeforeEach void init(){old=com.fs.starfarer.api.Global.getSettings();com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
 @AfterEach void reset(){com.fs.starfarer.api.Global.setSettings(old);}
 static class World {
  float disrupted,cr=1;float[] hull={1,1,1};boolean[] detached=new boolean[3],permanent=new boolean[3];
  final FleetMemberStatusAPI status=api(FleetMemberStatusAPI.class,(m,a)->switch(m){
   case "getNumStatuses"->3;case "getHullFraction"->hull[a==null||a.length==0?0:(int)a[0]];
   case "setHullFraction"->{hull[a.length==1?0:(int)a[0]]=(float)a[a.length-1];yield null;}
   case "isDetached"->detached[(int)a[0]];case "isPermaDetached"->permanent[(int)a[0]];
   case "setDetached"->{detached[(int)a[0]]=(boolean)a[1];yield null;}case "setPermaDetached"->{permanent[(int)a[0]]=(boolean)a[1];yield null;}default->null;});
  final RepairTrackerAPI tracker=api(RepairTrackerAPI.class,(m,a)->{if(m.equals("setCR"))cr=(float)a[0];return m.equals("getCR")?cr:null;});
  final FleetMemberAPI member=api(FleetMemberAPI.class,(m,a)->switch(m){case "getId"->"original-station";case "getHullId"->"station";case "getStatus"->status;case "getRepairTracker"->tracker;default->null;});
  final FleetDataAPI data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(member):null);
  final CampaignFleetAPI fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  final MemoryAPI memory=api(MemoryAPI.class,(m,a)->m.equals("get")?fleet:null);
  final SectorEntityToken token=api(SectorEntityToken.class,(m,a)->m.equals("hasTag")?true:m.equals("getMemoryWithoutUpdate")?memory:null);
  final IndustrySpecAPI spec=api(IndustrySpecAPI.class,(m,a)->m.equals("hasTag")?true:null);
  final Industry industry;final MarketAPI market;final SectorAPI sector;
  World(String kind){industry=api(Industry.class,(m,a)->{if(m.equals("setDisrupted")){assertEquals(false,a[1]);disrupted=(float)a[0];}return m.equals("getSpec")?spec:m.equals("getId")?kind:m.equals("getDisruptedDays")?disrupted:null;});
   market=api(MarketAPI.class,(m,a)->m.equals("getId")?"jangala":m.equals("getIndustries")?List.of(industry):m.equals("getConnectedEntities")?Set.of(token):null);
   var econ=api(EconomyAPI.class,(m,a)->m.equals("getMarketsCopy")?List.of(market):m.equals("getMarket")&&"jangala".equals(a[0])?market:null);
   sector=api(SectorAPI.class,(m,a)->m.equals("getEconomy")?econ:null);
  }
 }
 @TestFactory Stream<DynamicTest> hostStationModulesReachEveryGuest(){return IntStream.range(0,9).mapToObj(i->DynamicTest.dynamicTest("station="+(i/3)+" guest="+(i%3),()->{
  String kind=List.of("orbitalstation","battlestation","starfortress").get(i/3);var h=new World(kind);var g=new World(kind);h.hull=new float[]{.6f,.1f,0};h.cr=.2f;h.disrupted=37;h.detached[2]=true;h.permanent[2]=true;
  String payload=CoopStationCampaignState.capture(h.sector,"jangala");var sync=new CoopStationCampaignState();assertTrue(sync.apply(g.sector,payload,10));assertArrayEquals(h.hull,g.hull);assertArrayEquals(h.detached,g.detached);assertArrayEquals(h.permanent,g.permanent);assertEquals(h.cr,g.cr);assertEquals(37,g.disrupted);assertFalse(sync.apply(g.sector,payload,10));
  g.hull[0]=.3f;assertFalse(sync.apply(g.sector,payload,9));assertEquals(.3f,g.hull[0]);assertTrue(sync.apply(g.sector,payload,11));assertEquals(.6f,g.hull[0]);
 }));}
 @Test void invalidStateDoesNotPartiallyApply(){var h=new World("orbitalstation");var g=new World("orbitalstation");h.disrupted=50;String p=CoopStationCampaignState.capture(h.sector,"jangala").replace("\"cr\":1","\"cr\":2");assertThrows(IllegalArgumentException.class,()->new CoopStationCampaignState().apply(g.sector,p,1));assertEquals(0,g.disrupted);assertEquals(1,g.cr);}
 @Test void unrelatedIndustryIsNotEdited(){var h=new World("starfortress");var g=new World("orbitalstation");h.disrupted=30;assertFalse(new CoopStationCampaignState().apply(g.sector,CoopStationCampaignState.capture(h.sector,"jangala"),1));assertEquals(0,g.disrupted);}
 @Test void guestCannotUpdateHost()throws Exception{try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){var h=new World("orbitalstation");var g=new World("orbitalstation");g.disrupted=50;com.fs.starfarer.api.Global.setSector(h.sector);var b=CoopD11BQPursuitTest.fresh(r.h,r);b.handle(message(r,r.a.id(),CoopStationCampaignState.capture(g.sector,"jangala")));assertEquals(0,h.disrupted);}}
 static coop.net.CoopMessages.Message message(CoopDelegatedBattleCoordinatorTest.Rig r,String sender,String p){return new coop.net.CoopMessages.Message(coop.net.CoopMessages.Type.STATION_STATE,r.a.session.sessionId(),10,1,p,sender);}
 @Test void guestAppliesHostStateOnlyAfterCombat()throws Exception{try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var h=new World("orbitalstation");var g=new World("orbitalstation");h.disrupted=40;com.fs.starfarer.api.Global.setSector(g.sector);var b=CoopD11BQPursuitTest.fresh(r.a,r);CoopDelegatedBattleCoordinatorTest.set(b,"localBattleActive",true);b.handle(message(r,r.h.id(),CoopStationCampaignState.capture(h.sector,"jangala")));
  var tick=CoopBattleBridge.class.getDeclaredMethod("tickStationState",SectorAPI.class,long.class);tick.setAccessible(true);tick.invoke(b,g.sector,1000L);assertEquals(0,g.disrupted);CoopDelegatedBattleCoordinatorTest.set(b,"localBattleActive",false);tick.invoke(b,g.sector,1100L);assertEquals(40,g.disrupted);
 }}
 @Test void anotherGuestCannotForgeHostState()throws Exception{try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var h=new World("orbitalstation");var g=new World("orbitalstation");h.disrupted=40;com.fs.starfarer.api.Global.setSector(g.sector);var b=CoopD11BQPursuitTest.fresh(r.a,r);b.handle(message(r,r.b.id(),CoopStationCampaignState.capture(h.sector,"jangala")));assertTrue(((Map<?,?>)CoopDelegatedBattleCoordinatorTest.get(b,"pendingStationStates")).isEmpty());assertEquals(0,g.disrupted);
 }}
 @Test void resultResolvesCanonicalStationId(){var w=new World("orbitalstation");var f=new CoopBattleResultReconciler.EngineFleets(()->w.sector,()->{},id->{});assertTrue(f.exists("station-market:jangala"));assertFalse(f.exists("station-market:missing"));}
 @Test void scalarGuestResultKeepsCanonicalStationHullAndModules(){
  for(boolean exact:List.of(false,true)){
   var world=new World("orbitalstation");
   world.hull=new float[]{.8f,.1f,.3f};
   var fleets=new CoopBattleResultReconciler.EngineFleets(()->world.sector,()->{},id->{});
   var survivor=new coop.fleet.CoopFleetSnapshot.Member("original-station","station","","","",.4f,.2f);
   var result=new CoopBattleResult.SurvivingFleet("station-market:jangala",List.of(survivor),exact);
   assertTrue(fleets.applySurvivingRoster(result));
   assertEquals(.4f,world.cr);
   assertArrayEquals(new float[]{.8f,.1f,.3f},world.hull);
  }
 }
}
