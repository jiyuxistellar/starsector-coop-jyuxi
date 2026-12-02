package coop.campaign;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import coop.net.*;
import coop.session.*;
import coop.testing.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
/** Simulated native callbacks and multiple inventory replicas; no Windows game is launched. */
class CoopD11CMInventoryTest {
 @AfterEach void clear(){Global.setSector(null);Global.setFactory(null);}
 static void access(CoopCampaignReplicator r,java.util.function.Predicate<MarketAPI> allow){
  try{CoopCampaignReplicator.class.getMethod("setMarketAccessCheck",java.util.function.Predicate.class).invoke(r,allow);}
  catch(NoSuchMethodException beforeFix){}catch(Exception ex){throw new RuntimeException(ex);}
 }
 static final class Shelf {
  int qty;final List<FleetMemberAPI> ships=new ArrayList<>();final CargoAPI cargo;final SubmarketAPI sub;final MarketAPI market;final SectorAPI sector;
  Shelf(String subId,String kind,int quantity){
   qty=quantity;
   var roster=api(FleetDataAPI.class,(n,a)->switch(n){case "getMembersListCopy"->new ArrayList<>(ships);case "removeFleetMember"->{ships.remove(a[0]);yield null;}case "addFleetMember"->{ships.add((FleetMemberAPI)a[0]);yield null;}default->null;});
   cargo=api(CargoAPI.class,(n,a)->switch(n){
    case "getMothballedShips"->roster;case "getStacksCopy"->List.of(stack(kind,qty));
    case "getNumWeapons"->qty;case "getCommodityQuantity"->(float)qty;
    case "removeWeapons","removeCommodity"->{qty-=((Number)a[1]).intValue();yield null;}
    case "addWeapons","addCommodity"->{qty+=((Number)a[1]).intValue();yield null;}
    default->null;
   });
   sub=api(SubmarketAPI.class,(n,a)->switch(n){case "getSpecId"->subId;case "getCargo","getCargoNullOk"->cargo;default->null;});
   market=api(MarketAPI.class,(n,a)->switch(n){case "getId"->"jangala";case "getSubmarket"->sub;case "hasSubmarket"->subId.equals(a[0]);case "getMemoryWithoutUpdate"->ApiProxies.memory(new HashMap<>());default->null;});
   var economy=api(EconomyAPI.class,(n,a)->n.equals("getMarket")?market:null);
   sector=api(SectorAPI.class,(n,a)->n.equals("getEconomy")?economy:n.equals("getPersistentData")?new HashMap<>():null);
  }
 }
 static CargoStackAPI stack(String kind,int qty){return api(CargoStackAPI.class,(n,a)->switch(n){
  case "isWeaponStack"->kind.equals("WEAPON");case "isCommodityStack"->kind.equals("COMMODITY");
  case "getWeaponSpecIfWeapon"->api(com.fs.starfarer.api.loading.WeaponSpecAPI.class,(n2,a2)->n2.equals("getWeaponId")?"fuel":null);
  case "getWeaponId","getCommodityId"->"fuel";case "getSize"->(float)qty;default->null;
 });}
 static PlayerMarketTransaction txn(Shelf shelf,String kind,int qty){
  Global.setFactory(api(FactoryAPI.class,(n,a)->null));
  var t=new PlayerMarketTransaction(shelf.market,shelf.sub,CampaignUIAPI.CoreUITradeMode.OPEN);
  t.setBought(api(CargoAPI.class,(n,a)->n.equals("getStacksCopy")?List.of(stack(kind,qty)):null));return t;
 }
 @TestFactory Collection<DynamicTest> hostPurchasesAndStorageWithdrawalsReachAllGuestsOnce(){
  var cases=new ArrayList<DynamicTest>();
  for(String sub:List.of(Submarkets.SUBMARKET_OPEN,Submarkets.SUBMARKET_BLACK,Submarkets.SUBMARKET_STORAGE))for(String kind:List.of("COMMODITY","WEAPON")){
   cases.add(DynamicTest.dynamicTest(sub+" "+kind,()->{
    var host=new Shelf(sub,kind,7);Global.setSector(host.sector);var net=new RecordingNetService(CoopConnectionRole.HOST);
    var r=new CoopCampaignReplicator(net,TestSessions.activeHostSession(),()->1000);
    r.onPlayerMarketTransaction(txn(host,kind,3));
    var messages=net.sent.stream().filter(m->m.type()==CoopMessages.Type.MARKET_TXN).toList();assertEquals(1,messages.size());assertEquals(7,host.qty,"host native transaction must not debit twice");
    for(int i=0;i<3;i++){
     var guest=new Shelf(sub,kind,10);Global.setSector(guest.sector);var gn=new RecordingNetService(CoopConnectionRole.GUEST);
     var receiver=new CoopCampaignReplicator(gn,TestSessions.activeGuestSession(),()->1000);
     var m=messages.get(0).withSenderId("host-player");receiver.handle(m);receiver.handle(m);
     assertEquals(7,guest.qty);assertTrue(gn.sent.isEmpty(),"applying authority stock must not echo a new transaction");
    }
   }));
  }return cases;
 }
 @TestFactory Collection<DynamicTest> hostCarrierWithdrawalRemovesDepositorsOriginalLocalShip(){
  var cases=new ArrayList<DynamicTest>();for(int i=1;i<=3;i++){int guest=i;
   cases.add(DynamicTest.dynamicTest("stored carrier owner G"+guest,()->{
    var shelf=new Shelf(Submarkets.SUBMARKET_STORAGE,"COMMODITY",0);Global.setSector(shelf.sector);
    shelf.ships.add(api(FleetMemberAPI.class,(n,a)->n.equals("getId")?"8f9a":null));
    var session=new CoopSessionState(TestSessions.sequencedIds("G"+guest));session.startGuest("Guest");session.guestAcceptLobby("lobby-a",new CoopPlayerInfo("host-player","Host"));session.guestAcceptHandshake("session-a");session.recordSeedLock(123,"seed-a","fp");
    var r=new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.GUEST),session,()->1000);
    var m=CoopMessages.marketTxn("session-a",77,1000,"jangala",Submarkets.SUBMARKET_STORAGE,"SHIP",CoopMemberIds.wireId("G"+guest,"8f9a"),1,0,"host-player","").withSenderId("host-player");
    r.handle(m);r.handle(m);assertTrue(shelf.ships.isEmpty());
   }));
  }return cases;
 }
 @Test void fourPlayersRelayToOtherGuestsAndNeverEchoToBuyer(){
  var host=TestSessions.activeHostSession();var net=new RecordingNetService(CoopConnectionRole.HOST,3);
  for(String id:List.of("B","C")){host.hostAcceptGuest(new CoopPlayerInfo(id,id),3);host.hostAcceptHandshakeForPeer(id);host.peerRegistry().recordSeedLock(id,123,"seed-a","fp");net.connectedPeerIds.add(id);}
  net.connectedPeerIds.add("guest-player");var shelf=new Shelf(Submarkets.SUBMARKET_BLACK,"COMMODITY",10);Global.setSector(shelf.sector);
  var r=new CoopCampaignReplicator(net,host,()->1000);var m=CoopMessages.marketTxn("session-a",99,1000,"jangala",Submarkets.SUBMARKET_BLACK,"COMMODITY","fuel",3,0,"guest-player").withSenderId("guest-player");
  r.handle(m);r.handle(m);assertEquals(7,shelf.qty);assertEquals(Set.of("B","C"),net.strictRoutes.keySet());
  for(var messages:net.strictRoutes.values())assertEquals(1,messages.size());
 }
 static void dialog(Shelf s,AtomicBoolean enabled){
  var options=api(OptionPanelAPI.class,(n,a)->{if(n.equals("hasOption"))return "marketOpenCoreUI".equals(a[0]);if(n.equals("setEnabled")&&"marketOpenCoreUI".equals(a[0]))enabled.set((Boolean)a[1]);return null;});
  var target=api(SectorEntityToken.class,(n,a)->n.equals("getMarket")?s.market:null);
  var d=api(InteractionDialogAPI.class,(n,a)->n.equals("getInteractionTarget")?target:n.equals("getOptionPanel")?options:null);
  var ui=api(CampaignUIAPI.class,(n,a)->n.equals("getCurrentInteractionDialog")?d:null);
  Global.setSector(api(SectorAPI.class,(n,a)->n.equals("getCampaignUI")?ui:null));
 }
 @Test void stockReplyCannotReleaseAnUnacceptedMarketClaim(){
  var enabled=new AtomicBoolean(true);var allow=new AtomicBoolean(false);dialog(new Shelf(Submarkets.SUBMARKET_OPEN,"COMMODITY",10),enabled);
  var r=new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.GUEST),TestSessions.activeGuestSession(),()->1000);
  access(r,m->allow.get());r.tickMarketSyncGate();assertFalse(enabled.get());allow.set(true);r.tickMarketSyncGate();assertTrue(enabled.get());
 }
 @Test void lateStockReplyKeepsLiveTradeClosed(){
  var enabled=new AtomicBoolean(true);dialog(new Shelf(Submarkets.SUBMARKET_OPEN,"COMMODITY",10),enabled);
  var r=new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.GUEST),TestSessions.activeGuestSession(),()->6000);
  access(r,m->true);r.marketSyncGate().onOpenRequested("jangala",0);r.tickMarketSyncGate();assertFalse(enabled.get());
 }
 @TestFactory Collection<DynamicTest> hostShipPurchasesSalesAndDepositsCarryExactlyThreeStableIds(){
  var cases=new ArrayList<DynamicTest>();for(String sub:List.of(Submarkets.SUBMARKET_OPEN,Submarkets.SUBMARKET_STORAGE))for(boolean selling:List.of(false,true)){
   cases.add(DynamicTest.dynamicTest(sub+" selling="+selling,()->{
    var shelf=new Shelf(sub,"COMMODITY",0);Global.setSector(shelf.sector);Global.setFactory(api(FactoryAPI.class,(n,a)->null));
    var t=new PlayerMarketTransaction(shelf.market,shelf.sub,CampaignUIAPI.CoreUITradeMode.OPEN);
    var v=api(com.fs.starfarer.api.combat.ShipVariantAPI.class,(n,a)->n.equals("getHullVariantId")?"heron_Balanced":null);
    for(int i=0;i<3;i++){String id="original-"+i;
     var member=api(FleetMemberAPI.class,(n,a)->n.equals("getId")?id:n.equals("getVariant")?v:n.equals("getShipName")?"航母":null);
     (selling?t.getShipsSold():t.getShipsBought()).add(new PlayerMarketTransaction.ShipSaleInfo(member,100));
    }
    var net=new RecordingNetService(CoopConnectionRole.HOST);var r=new CoopCampaignReplicator(net,TestSessions.activeHostSession(),()->1000);r.onPlayerMarketTransaction(t);
    var txns=net.sent.stream().filter(m->m.type()==CoopMessages.Type.MARKET_TXN).toList();assertEquals(3,txns.size());var ids=new HashSet<String>();
    for(var msg:txns){var p=CoopMessages.payload(msg);ids.add(p.requiredString("itemId"));assertEquals(selling?-1:1,p.requiredLong("qty"));
     if(selling)assertEquals(p.requiredString("itemId"),CoopShipDetail.decode(p.requiredString("detail")).memberId());}
    assertEquals(3,ids.size());
   }));
  }return cases;
 }
 @Test void rejectedHostDockCannotReplaceAnActiveGuestsTradeInventory(){
  var shelf=new Shelf(Submarkets.SUBMARKET_OPEN,"COMMODITY",10);Global.setSector(shelf.sector);
  var net=new RecordingNetService(CoopConnectionRole.HOST);var r=new CoopCampaignReplicator(net,TestSessions.activeHostSession(),()->1000);
  access(r,m->false);r.onPlayerOpenedMarket(shelf.market,true);assertTrue(net.sent.stream().noneMatch(m->m.type()==CoopMessages.Type.MARKET_SNAPSHOT));
 }
}
