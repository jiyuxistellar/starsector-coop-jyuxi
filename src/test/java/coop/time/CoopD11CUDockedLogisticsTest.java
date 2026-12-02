package coop.time;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
/** API/lifecycle simulation with an injected native-consumption backend, not a Windows session. */
class CoopD11CUDockedLogisticsTest {
 com.fs.starfarer.api.SettingsAPI previousSettings;
 @BeforeEach void settings(){previousSettings=Global.getSettings();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}

 static class World implements CoopDockedFleetLogistics.Installer {
  boolean active=true,docked=true,battle,failed,listenerFailure;int installs,closes,listenerAdds,listenerRemoves,cargoReads;
  com.fs.starfarer.api.fleet.FleetLogisticsAPI module;double supplies=100,fuel=100,days;BooleanSupplier hold=()->false;CampaignFleetAPI current;
  final MutableStat repair=new MutableStat(4),recovery=new MutableStat(3);
  final MutableShipStatsAPI stats=api(MutableShipStatsAPI.class,(m,a)->m.equals("getRepairRatePercentPerDay")?repair:m.equals("getBaseCRRecoveryRatePercentPerDay")?recovery:null);
  final List<FleetMemberAPI> members=new ArrayList<>(List.of(api(FleetMemberAPI.class,(m,a)->m.equals("getStats")?stats:null)));
  final FleetDataAPI data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?members:null);
  final CampaignFleetAPI fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getFleetData"->data;case "getLogistics"->module;case "getBattle"->battle?api(BattleAPI.class,(n,b)->null):null;case "getCargo"->{cargoReads++;yield null;}default->null;});
  final SectorEntityToken market=api(SectorEntityToken.class,(m,a)->m.equals("getMarket")?api(MarketAPI.class,(n,b)->null):null);
  final RuleBasedInteractionDialogPluginImpl plugin=new RuleBasedInteractionDialogPluginImpl();
  final InteractionDialogAPI dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?plugin:m.equals("getInteractionTarget")?market:null);
  final CampaignUIAPI ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")&&docked?dialog:null);
  final com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI listeners=api(com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI.class,(m,a)->{if(m.equals("addListener"))listenerAdds++;if(m.equals("removeListener"))listenerRemoves++;return null;});
  final SectorAPI sector=api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?current:m.equals("getCampaignUI")?ui:m.equals("getListenerManager")?manager():null);
  final CoopDockedFleetLogistics controller;
  com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI manager(){if(listenerFailure)throw new IllegalStateException("listener manager unavailable");return listeners;}
  World(){current=fleet;controller=new CoopDockedFleetLogistics(()->active,this);}
  public AutoCloseable install(CampaignFleetAPI f,BooleanSupplier predicate){installs++;if(failed)throw new IllegalStateException("unsupported native backend");hold=predicate;return ()->{closes++;hold=()->false;};}
  void step(double elapsed){days+=elapsed;if(!hold.getAsBoolean()){supplies-=7*elapsed;fuel-=2*elapsed;}}
 }
 @AfterEach void clear(){Global.setSector(null);Global.setSettings(previousSettings);}
 @TestFactory Collection<DynamicTest> allFourRolesHoldOnlyTheirOwnDockedFleet(){var tests=new ArrayList<DynamicTest>();for(int role=0;role<4;role++){int player=role;tests.add(DynamicTest.dynamicTest("player-"+player,()->{
  var own=new World();var other=new World();other.docked=false;own.controller.sync(own.sector,true);other.controller.sync(other.sector,true);own.step(3);other.step(3);assertEquals(100,own.supplies);assertEquals(100,own.fuel);assertEquals(79,other.supplies);assertEquals(94,other.fuel);assertEquals(3,other.days);assertEquals(0,own.repair.getModifiedValue());assertEquals(0,own.recovery.getModifiedValue());assertEquals(0,own.cargoReads);
 }));}return tests;}
 @Test void closingTradeRestoresConsumptionWithoutCatchup(){var w=new World();w.controller.sync(w.sector,true);w.step(10);w.docked=false;w.controller.sync(w.sector,true);assertEquals(4,w.repair.getModifiedValue());assertEquals(3,w.recovery.getModifiedValue());w.step(1);assertEquals(93,w.supplies);assertEquals(98,w.fuel);assertEquals(1,w.closes);}
 @Test void purchaseSaleAndTransfersAreNeverReplacedByAnEarlierCargoSnapshot(){var w=new World();w.controller.sync(w.sector,true);w.supplies+=40;w.step(5);w.supplies-=25;w.fuel+=60;w.step(3);assertEquals(115,w.supplies);assertEquals(160,w.fuel);assertEquals(0,w.cargoReads);w.docked=false;w.controller.sync(w.sector,true);assertEquals(115,w.supplies);}
 @Test void bothPlayersShoppingStillAllowWorldTimeToAdvance(){var a=new World();var b=new World();a.controller.sync(a.sector,true);b.controller.sync(b.sector,true);a.step(5);b.step(5);assertEquals(5,a.days);assertEquals(5,b.days);assertEquals(100,a.supplies);assertEquals(100,b.supplies);}
 @Test void savingReleasesNativeWrapperAndModifiersThenResumesHold(){var w=new World();w.controller.sync(w.sector,true);w.controller.beforeSave();assertEquals(1,w.closes);assertFalse(w.hold.getAsBoolean());assertEquals(4,w.repair.getModifiedValue());w.controller.sync(w.sector,true);assertEquals(1,w.installs);w.controller.afterSave(w.sector);assertEquals(2,w.installs);assertTrue(w.hold.getAsBoolean());}
 @Test void disconnectRemovesListenersAndAllOwnedState(){var w=new World();w.controller.sync(w.sector,true);w.active=false;assertFalse(w.hold.getAsBoolean());w.controller.sync(w.sector,false);assertEquals(1,w.listenerRemoves);assertEquals(1,w.closes);assertEquals(4,w.repair.getModifiedValue());}
 @Test void unsupportedBackendFailsWithoutCrashingOrPartialRepairHold(){var w=new World();w.failed=true;assertDoesNotThrow(()->w.controller.sync(w.sector,true));assertEquals(4,w.repair.getModifiedValue());w.controller.sync(w.sector,true);assertEquals(1,w.installs);w.step(1);assertEquals(93,w.supplies);}
 @Test void battleEntryImmediatelyInvalidatesTheHold(){var w=new World();w.controller.sync(w.sector,true);w.battle=true;assertFalse(w.hold.getAsBoolean());w.controller.tick(w.sector);assertEquals(4,w.repair.getModifiedValue());assertEquals(1,w.closes);}
 @Test void anotherModsRepairModifierSurvivesRelease(){var w=new World();w.repair.modifyMult("other",.5f);w.controller.sync(w.sector,true);w.docked=false;w.controller.tick(w.sector);assertEquals(2,w.repair.getModifiedValue());assertNotNull(w.repair.getMultStatMod("other"));}
 @Test void shipsPurchasedAndSoldDuringTradeDoNotLeakModifiers(){var w=new World();w.controller.sync(w.sector,true);var stat=new MutableStat(6);var member=api(FleetMemberAPI.class,(m,a)->m.equals("getStats")?api(MutableShipStatsAPI.class,(n,b)->stat):null);w.members.add(member);w.controller.tick(w.sector);assertEquals(0,stat.getModifiedValue());w.members.remove(member);w.controller.tick(w.sector);assertEquals(6,stat.getModifiedValue());w.controller.release();assertEquals(4,w.repair.getModifiedValue());}
 @Test void inputCallbacksResumeBeforeAClosedDialogCanLeaveAStaleHold(){var w=new World();Global.setSector(w.sector);w.controller.sync(w.sector,true);w.docked=false;w.controller.processCampaignInputPreCore(List.of());assertEquals(1,w.closes);assertEquals(4,w.repair.getModifiedValue());}
 @Test void playerFleetReplacementRestoresTheOldFleet(){var w=new World();w.controller.sync(w.sector,true);w.current=api(CampaignFleetAPI.class,(m,a)->null);assertFalse(w.hold.getAsBoolean());w.controller.tick(w.sector);assertEquals(1,w.closes);assertEquals(4,w.repair.getModifiedValue());}
 @Test void nativeModuleReplacementDuringRefitIsDetectedAndReattached(){var w=new World();w.controller.sync(w.sector,true);w.module=api(com.fs.starfarer.api.fleet.FleetLogisticsAPI.class,(m,a)->null);w.controller.tick(w.sector);assertEquals(2,w.installs);assertEquals(1,w.closes);w.step(1);assertEquals(100,w.supplies);w.docked=false;w.controller.tick(w.sector);assertEquals(2,w.closes);assertEquals(4,w.repair.getModifiedValue());}
 @Test void listenerRegistrationFailureCannotBreakTheRestOfCampaignInput(){var w=new World();w.listenerFailure=true;assertDoesNotThrow(()->w.controller.sync(w.sector,true));assertTrue(w.hold.getAsBoolean());w.docked=false;assertDoesNotThrow(()->w.controller.sync(w.sector,true));assertEquals(4,w.repair.getModifiedValue());assertFalse(w.hold.getAsBoolean());}
}
