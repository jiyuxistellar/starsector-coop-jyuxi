package coop.compat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.*;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.*;
import coop.net.*;
import coop.session.*;
import coop.rewards.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;
/** Real native recovery code with mocked campaign APIs; not a live multiplayer battle. */
class CoopD11BDRecoveryTest {
 @BeforeAll static void initialize()throws Exception{CoopD11AMLateRewardTest.initialize();}
 static class Menu extends FleetInteractionDialogPluginImpl {
  final List<Object> options=new ArrayList<>();
  Menu(FleetEncounterContext c,CampaignFleetAPI p,CampaignFleetAPI e){context=c;playerFleet=p;otherFleet=e;didRecoveryCheck=true;}
  boolean nativeCleanExit(){return canDisengageCleanly(playerFleet);}
  @Override public void optionSelected(String text,Object option){options.add(option);}
 }
 static class World implements AutoCloseable {
  boolean won=true;
  final SectorAPI old=Global.getSector();final FactoryAPI factory=Global.getFactory();final SettingsAPI settings=Global.getSettings();
  final List<FleetMemberAPI> owned=new ArrayList<>();final Map<String,Object> saved=new HashMap<>();
  final DynamicStatsAPI dynamic=api(DynamicStatsAPI.class,(m,a)->null);
  final MutableFleetStatsAPI stats=api(MutableFleetStatsAPI.class,(m,a)->m.equals("getDynamic")?dynamic:null);
  final CargoAPI cargo=api(CargoAPI.class,(m,a)->m.equals("getCredits")?new MutableValue(0):null);
  final FleetDataAPI data=api(FleetDataAPI.class,(m,a)->switch(m){case "getSnapshot"->new ArrayList<FleetMemberAPI>();case "getMembersListCopy"->new ArrayList<>(owned);case "addFleetMember"->{if(!owned.contains(a[0]))owned.add((FleetMemberAPI)a[0]);yield null;}case "removeFleetMember"->{owned.remove(a[0]);yield null;}default->null;});
  final CampaignFleetAPI player=api(CampaignFleetAPI.class,(m,a)->switch(m){case "isPlayerFleet"->true;case "getStats"->stats;case "getFleetData"->data;case "getCargo"->cargo;default->null;});
  final CampaignFleetAPI enemy=api(CampaignFleetAPI.class,(m,a)->null);
  final BattleAPI battle=api(BattleAPI.class,(m,a)->null); // terminal encounter already uncombined
  final DataForEncounterSide side,loser;
  final FleetEncounterContext context;final Menu menu;
  final CoopSessionState session=new CoopSessionState();final CoopSharedRewardService rewards;
  World(){
   Global.setSettings(coop.testing.ApiProxies.whiteSettings());
   Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createPerson")?api(PersonAPI.class,(n,b)->null):null));
   Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->player;case "getPersistentData"->saved;default->null;}));
   side=new DataForEncounterSide(player);loser=new DataForEncounterSide(enemy);
   context=new FleetEncounterContext(){@Override public boolean didPlayerWinLastEngagement(){return won;}@Override public DataForEncounterSide getWinnerData(){return side;}@Override public DataForEncounterSide getLoserData(){return loser;}@Override public DataForEncounterSide getDataFor(CampaignFleetAPI f){return f==player?side:loser;}};
   context.setBattle(battle);menu=new Menu(context,player,enemy);
   session.startHost("H");session.hostAcceptGuest(new CoopPlayerInfo("g","G"));session.hostAcceptHandshake();
   rewards=new CoopSharedRewardService(new CoopNetService(){public CoopConnectionRole role(){return CoopConnectionRole.HOST;}},session);
  }
  Set<String> players(){return Set.of(session.localPlayerId(),"g");}
  FleetMemberAPI ship(String id,boolean fighter,boolean station){
   var original=CoopD11AMLateRewardTest.ship();var stat=api(MutableShipStatsAPI.class,(m,a)->m.equals("getDynamic")?dynamic:null);
   PersonAPI[] captain={null};return api(FleetMemberAPI.class,(m,a)->switch(m){
    case "getId"->id;case "isFighterWing"->fighter;case "isStation"->station;case "getStats"->stat;
    case "getShipName"->id;case "getHullSpec"->original.getHullSpec();case "getVariant"->original.getVariant();
    case "getStatus"->original.getStatus();case "getRepairTracker"->original.getRepairTracker();
    case "setCaptain"->{captain[0]=(PersonAPI)a[0];yield null;}case "getCaptain"->captain[0];default->null;});
  }
  int pools(){return saved.get("coop.sharedRewardPools.v1")==null?0:((Map<?,?>)saved.get("coop.sharedRewardPools.v1")).size();}
  public void close(){Global.setSector(old);Global.setFactory(factory);Global.setSettings(settings);}
 }
 @Test void allDefeatedEnemyShipsReachEscrowEvenWhenNativeLotteryReturnedNone(){try(var w=new World()){
  for(int i=0;i<35;i++)w.side.addEnemy(w.ship("enemy"+i,false,false),i%2==0?Status.DESTROYED:Status.DISABLED);
  w.side.addEnemy(w.ship("escaped",false,false),Status.NORMAL);w.side.addEnemy(w.ship("fighter",true,false),Status.DESTROYED);w.side.addEnemy(w.ship("station",false,true),Status.DESTROYED);
  assertTrue(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.RECOVERY_CONTINUE));
  assertEquals(1,w.pools());assertTrue(w.owned.isEmpty());assertEquals(35,w.side.getEnemyCasualties().stream().filter(x->x.getStatus()==Status.REPAIRED).count());
  assertFalse(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));assertEquals(1,w.pools());
  var encoded=((Map<?,?>)w.saved.get("coop.sharedRewardPools.v1")).values().iterator().next().toString();assertTrue(encoded.contains("ship-enemy34"));assertFalse(encoded.contains("ship-escaped"));
 }}
 @Test void lateRecoveryContinueCapturesShipsBeforeAdvancingTheNativeMenu(){try(var w=new World()){
  w.side.addEnemy(w.ship("enemy",false,false),Status.DISABLED);
  CoopNativeRewardHooks.run(w.menu,api(InteractionDialogAPI.class,(n,a)->null),w.rewards,w.players(),OptionId.RECOVERY_CONTINUE,"",()->{assertEquals(1,w.pools());w.menu.optionSelected("继续",OptionId.RECOVERY_CONTINUE);});
  assertEquals(List.of(OptionId.RECOVERY_CONTINUE),w.menu.options);assertEquals(1,w.pools());
 }}
 @Test void repeatedEnemyCasualtyIsNotCountedTwice(){try(var w=new World()){
  var m=w.ship("same",false,false);w.side.addEnemy(m,Status.DISABLED);w.side.addEnemy(m,Status.DISABLED);
  assertEquals(List.of(m),CoopFullShipRecovery.candidates(w.side));
  assertFalse(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.ENGAGE));assertEquals(0,w.pools());
 }}
 @Test void losingPlayerCannotCaptureTheWinnersEnemyCasualties(){try(var w=new World()){
  w.won=false;w.side.addEnemy(w.ship("loss",false,false),Status.DESTROYED);
  assertFalse(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));assertEquals(0,w.pools());
 }}
 @Test void ownLossesRemainInTheNativeRecoveryFlow(){try(var w=new World()){
  w.side.addOwn(w.ship("own",false,false),Status.DISABLED);assertTrue(CoopFullShipRecovery.candidates(w.side).isEmpty());
 }}
 @Test void escapeUsesNativeDisengagementAndLeavesSinglePlayerUntouched(){try(var w=new World()){
  CoopGuaranteedEscape.dispatch(w.menu,"逃离",OptionId.ATTEMPT_TO_DISENGAGE,false);
  assertFalse(w.side.isDidEnoughToDisengage());assertEquals(OptionId.ATTEMPT_TO_DISENGAGE,w.menu.options.get(0));
  CoopGuaranteedEscape.dispatch(w.menu,"逃离",OptionId.ATTEMPT_TO_DISENGAGE,true);
  assertTrue(w.side.isDidEnoughToDisengage());assertTrue(w.menu.nativeCleanExit());assertEquals(OptionId.DISENGAGE,w.menu.options.get(1));assertEquals(0,w.pools());
 }}
}
