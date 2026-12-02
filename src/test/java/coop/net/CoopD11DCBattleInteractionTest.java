package coop.net;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.*;
import coop.combat.*;
import coop.interaction.*;
import coop.session.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
/** Transport's actual interaction detector, with native dialog types and API-shaped station. */
class CoopD11DCBattleInteractionTest{
 SettingsAPI oldSettings;SectorAPI oldSector;FactoryAPI oldFactory;
 @BeforeEach void init(){oldSettings=Global.getSettings();oldSector=Global.getSector();oldFactory=Global.getFactory();Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null));Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
 @AfterEach void reset(){Global.setSettings(oldSettings);Global.setSector(oldSector);Global.setFactory(oldFactory);}
 static Object field(Object o,String n)throws Exception{var f=o.getClass().getDeclaredField(n);f.setAccessible(true);return f.get(o);}
 static void set(Object o,String n,Object v)throws Exception{var f=o.getClass().getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
 static class Scene{
  final CoopNetPump pump;final CoopBattleBridge bridge;final CoopSessionState session;final SectorAPI sector;final InteractionDialogAPI dialog;final AtomicBoolean closed=new AtomicBoolean();final String targetId;
  Scene(String role,boolean consent,boolean market,boolean cargo,boolean other)throws Exception{
   targetId=market?"coop:market:jangala":"3294";pump=CoopD11CPInteractionNameTest.pump(role);bridge=(CoopBattleBridge)field(pump,"battleBridge");session=(CoopSessionState)field(pump,"sessionState");
   var memory=api(MemoryAPI.class,(m,a)->null);var saved=new HashMap<String,Object>();var fleetData=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of():null);var player=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?fleetData:null);
   var current=new AtomicReference<InteractionDialogAPI>();var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?closed.get()?null:current.get():m.equals("getCurrentCoreTab")&&cargo?CoreUITabId.CARGO:null);
   sector=api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:m.equals("getPersistentData")?saved:m.equals("getCampaignUI")?ui:null);Global.setSector(sector);
   var stationMarket=api(com.fs.starfarer.api.campaign.econ.MarketAPI.class,(m,a)->m.equals("getId")?other?"other":"jangala":null);var stationMemory=api(MemoryAPI.class,(m,a)->m.equals("get")?stationMarket:null);
   SectorEntityToken target=market?api(SectorEntityToken.class,(m,a)->m.equals("getId")?targetId:m.equals("getMarket")?stationMarket:null):api(CampaignFleetAPI.class,(m,a)->m.equals("getId")?targetId:m.equals("isStationMode")?true:m.equals("getMemoryWithoutUpdate")?stationMemory:null);
   InteractionDialogPlugin plugin=market?new RuleBasedInteractionDialogPluginImpl():new FleetInteractionDialogPluginImpl();
   var options=api(OptionPanelAPI.class,(m,a)->m.equals("getSavedOptionList")?List.of():null);
   dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getInteractionTarget")?target:m.equals("getPlugin")?plugin:m.equals("getOptionPanel")?options:m.equals("dismiss")?closed.getAndSet(true):null);current.set(dialog);
   String authority=role.equals("H")?session.localPlayerId():session.remotePlayerId();String id=CoopBattleIdentity.createId(session.sessionId(),authority,1);var transition=new CoopBattleTransition(session.sessionId(),"st1."+id,id,authority,Set.of(role.equals("H")?"A":session.localPlayerId()),1);transition.apply(CoopBattleTransition.Action.OFFER,authority,"",1);
   set(bridge,"sharedBattleTransition",transition);((List<String>)field(bridge,"sharedTransitionNpcFleetIds")).add("station-market:jangala");if(consent)set(bridge,"consentGrantedTransitionId",transition.transitionId());
   CoopD11CPInteractionNameTest.gate(pump).applyAccepted(new CoopInteractionClaim(targetId,"other-visitor","station",1));
  }
  void detect()throws Exception{CoopD11CPInteractionNameTest.call(pump,"detectLocalInteraction",new Class[]{SectorAPI.class},sector);}
 }
 @Test void hostCombatDialogDoesNotClaimOrCloseTheInitiatorsStation()throws Exception{var s=new Scene("H",true,false,false,false);s.detect();s.detect();assertFalse(s.closed.get());assertEquals("other-visitor",CoopD11CPInteractionNameTest.gate(s.pump).holderOf(s.targetId));assertNull(field(s.pump,"localInteractionEntityId"));}
 @Test void acceptedGuestCombatDialogIsNotClosedAsASecondShopper()throws Exception{var s=new Scene("A",true,false,false,false);s.detect();s.detect();assertFalse(s.closed.get());assertNull(field(s.pump,"localInteractionEntityId"));}
 @Test void unrelatedStationStillUsesOrdinaryClaimGate()throws Exception{var s=new Scene("H",true,false,false,true);s.detect();s.detect();assertTrue(s.closed.get());}
 @Test void marketVisitIsNotExemptedByCombatConsent()throws Exception{var s=new Scene("H",true,true,false,false);s.detect();s.detect();assertTrue(s.closed.get());}
 @Test void cargoCoreTabRetainsExclusiveAccessEvenDuringCombatSetup()throws Exception{var s=new Scene("H",true,false,true,false);s.detect();s.detect();assertTrue(s.closed.get());}
 @Test void unacceptedGuestCannotBypassInteractionLock()throws Exception{var s=new Scene("A",false,false,false,false);assertFalse(s.bridge.isSharedEncounterDialog(s.dialog));}
}
