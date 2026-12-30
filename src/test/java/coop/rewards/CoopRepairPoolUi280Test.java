package coop.rewards;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.campaign.fleet.FleetMemberStatus;
import coop.net.*;
import coop.rewards.CoopRewardJson.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual option data and production service/transport paths; native repair classes execute on each owner. */
class CoopRepairPoolUi280Test {
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(strings={"HIDDEN","WAITING","COPY","PURSUE","AUTORESOLVE_PURSUE","HARRY_PURSUE","LET_THEM_GO"})
 void n16RepairDoesNotSeizeAnUnfinishedDecisionOrAHiddenNativeModal(String page){
  try(var r=new Rig()){
   var ship=new CoopSelectedOwnerRepairTest.Ship("old-parent");
   r.host.ships.add(ship.member);r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"parent-before-402");
   var ui=new CoopD11BUPassDialogTest.Ui(r.host.sector);ui.use();
   if(page.equals("HIDDEN"))ui.hiddenDialog=true;
   else {
    if(page.equals("WAITING"))ui.nativeChoice="coop.awaitInitiator";
    else if(page.equals("COPY")){
     ui.nativeChoice="coop.continuation:fresh:PURSUE";
     coop.compat.CoopRewardUiGuard.copiedChoice(ui.dialog,(String)ui.nativeChoice);
    }else ui.nativeChoice=com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.valueOf(page);
    var menu=api(InteractionDialogPlugin.class,(m,a)->null);
    ui.shown=new coop.compat.CoopFleetInteractionDialogWrapper(menu,null);
   }
   var before=ui.shown;
   for(int i=0;i<3;i++){r.h.tick();assertSame(before,ui.shown);assertEquals(0,ui.opens);assertEquals(0,ship.repairs.get());}
   ui.hiddenDialog=false;ui.shown=null;ui.nativeChoice=null;
   r.h.tick();assertEquals(1,ui.opens);ui.click("selectAll");ui.click("submit");
   int paid=ship.repairs.get();assertTrue(paid>0);ui.click("close");r.h.tick();
   assertEquals(paid,ship.repairs.get());assertNull(ui.shown);
  }
 }

 static ObjectValue pool(World world){return new ObjectValue(((Map<?,?>)world.saved.get(CoopSharedRewardService.ROOT)).values().iterator().next().toString());}
 static String receipt(World world,String key){Object raw=world.saved.get("coop.sharedRewardReceipts.v1");return raw instanceof Map<?,?> map?(String)map.get(key):null;}
 static CoopD11BUPassDialogTest.Ui open(CoopSharedRewardService rewards,World world){var ui=new CoopD11BUPassDialogTest.Ui(world.sector);ui.use();rewards.tick();assertNotNull(ui.shown);return ui;}
 static void cargo(CoopSharedRewardService rewards,Set<String> players){rewards.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},players);}

 @Test void laterRetainsDraftWithoutSubmittingAndNativeRebuildRejectsAllOldCallbacks(){try(var r=new Rig()){
  var now=new AtomicLong(1000);var rewards=new CoopSharedRewardService(r.hn,r.hs,now::get);cargo(rewards,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));
  var ui=open(rewards,r.host);ui.click("cargo-0");var old=ui.shown;var oldKeys=new ArrayList<>(ui.keys.values());ui.click("later");
  assertFalse(pool(r.host).getJSONObject("claims").has(r.hs.localPlayerId()));rewards.tick();assertNull(ui.shown);
  now.addAndGet(30001);rewards.tick();assertTrue(ui.options.get("cargo-0").contains("[已选]"));var current=ui.shown;int dismissed=ui.dismissals;var keys=Map.copyOf(ui.keys);int paragraphs=ui.text.size();
  for(var key:oldKeys){old.optionSelected("late",key);current.optionSelected("foreign token",key);}old.advance(1);old.init(ui.dialog);
  assertSame(current,ui.shown);assertEquals(dismissed,ui.dismissals);assertEquals(keys,ui.keys);assertEquals(paragraphs,ui.text.size());assertFalse(pool(r.host).getJSONObject("claims").has(r.hs.localPlayerId()));
  // A native close does not pass, even before the replacement has been opened.
  old=current;Object submit=ui.keys.get("submit");ui.shown=null;old.optionSelected("late",submit);rewards.tick();assertNotSame(old,ui.shown);assertTrue(ui.options.get("cargo-0").contains("[已选]"));
  ui.shown.optionSelected("forged string","submit");assertFalse(pool(r.host).getJSONObject("claims").has(r.hs.localPlayerId()));ui.click("submit");assertEquals(1,pool(r.host).getJSONObject("claims").getJSONArray(r.hs.localPlayerId()).length());
 }}

 @Test void separatePoolsWithTheSameItemIdDoNotShareDraftsOrActionTokens(){try(var r=new Rig()){
  var now=new AtomicLong(1000);var rewards=new CoopSharedRewardService(r.hn,r.hs,now::get);var players=Set.of(r.hs.localPlayerId(),r.gs.localPlayerId());cargo(rewards,players);cargo(rewards,players);
  var ui=open(rewards,r.host);ui.click("cargo-0");Object firstSubmit=ui.keys.get("submit");ui.click("later");rewards.tick();assertNotNull(ui.shown);assertFalse(ui.options.get("cargo-0").contains("[已选]"));ui.shown.optionSelected("other pool",firstSubmit);
  var saved=(Map<String,String>)r.host.saved.get(CoopSharedRewardService.ROOT);for(String raw:saved.values())assertFalse(new ObjectValue(raw).getJSONObject("claims").has(r.hs.localPlayerId()));ui.click("later");now.addAndGet(30001);rewards.tick();assertTrue(ui.options.get("cargo-0").contains("[已选]"));
 }}

 @TestFactory Collection<DynamicTest> invalidatedVisibleStationOverlayDoesNotResumeOldEncounter(){
  var cases=new ArrayList<DynamicTest>();for(boolean close:List.of(false,true))cases.add(DynamicTest.dynamicTest(close?"service close":"session change",()->{CoopD11CGStationRewardUiTest.initializeNativeColors();try(var r=new Rig()){
   cargo(r.h,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));var ui=new CoopD11BUPassDialogTest.Ui(r.host.sector);ui.use();var calls=new java.util.concurrent.atomic.AtomicInteger();
   var nativeDialog=new com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String t,Object d){calls.incrementAndGet();}};
   var bridge=new coop.combat.CoopBattleBridge(r.hn,r.hs,()->100L,new coop.time.CoopSharedPauseCoordinator());var market=new coop.compat.CoopStationMarketDialog(nativeDialog,bridge,ui.dialog);market.markBattleReturn();ui.shown=market;r.h.tick();assertNotSame(market,ui.shown);var old=ui.shown;Object key=ui.keys.get("later");
   if(close)r.h.closeRecovery();else{r.hs.startHost("other game");r.h.tick();}assertNull(ui.shown);assertEquals(0,calls.get());old.optionSelected("late",key);old.init(ui.dialog);assertNull(ui.shown);assertEquals(0,calls.get());
  }}));return cases;
 }

 @Test void cancelledAbandonConfirmationCannotDiscardAChangedSelection(){try(var r=new Rig()){
  cargo(r.h,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));var ui=open(r.h,r.host);ui.click("cargo-0");ui.click("abandon");Object stale=ui.keys.get("confirmAbandon");
  ui.click("cancelAbandon");ui.click("clearAll");ui.click("selectAll");ui.shown.optionSelected("late confirm",stale);
  assertFalse(pool(r.host).getJSONObject("claims").has(r.hs.localPlayerId()));assertTrue(ui.options.get("cargo-0").contains("[已选]"));
  ui.click("abandon");ui.click("confirmAbandon");assertEquals(0,pool(r.host).getJSONObject("claims").getJSONArray(r.hs.localPlayerId()).length());r.h.tick();assertNull(ui.shown,"sealed abandonment must not reopen as a draft");
 }}

 @Test void sessionChangeClearsOnlyDraftAndCannotExecuteOldVisibleDialog(){try(var r=new Rig()){
  cargo(r.h,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));var ui=open(r.h,r.host);ui.click("cargo-0");var old=ui.shown;Object submit=ui.keys.get("submit");String host=r.hs.localPlayerId();
  r.hs.startHost("same saved player");r.hs.adoptLocalPlayerId(host);r.hs.hostAcceptGuest(new coop.session.CoopPlayerInfo(r.gs.localPlayerId(),"guest"));r.hs.hostAcceptHandshake();
  old.optionSelected("stale session",submit);assertFalse(pool(r.host).getJSONObject("claims").has(host));r.h.tick();assertNotSame(old,ui.shown);assertFalse(ui.options.get("cargo-0").contains("[已选]"));
  var current=ui.shown;Object token=ui.keys.get("submit");r.h.closeRecovery();current.optionSelected("closed service",token);current.init(ui.dialog);r.h.tick();assertNull(ui.shown);assertFalse(pool(r.host).getJSONObject("claims").has(host));
 }}

 @TestFactory Collection<DynamicTest> guestAuthorityOrPlayerChangeInvalidatesUnsubmittedDraft(){
  var tests=new ArrayList<DynamicTest>();for(boolean changeAuthority:List.of(false,true))tests.add(DynamicTest.dynamicTest(changeAuthority?"authority":"player",()->{try(var r=new Rig()){
   cargo(r.h,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));CoopD11BUPassDialogTest.stateToGuest(r);var ui=open(r.g,r.guest);ui.click("cargo-0");var old=ui.shown;Object key=ui.keys.get("submit");String player=r.gs.localPlayerId();
   r.gs.startGuest("new room");if(changeAuthority)r.gs.adoptLocalPlayerId(player);String authority=changeAuthority?"new-authority":r.hs.localPlayerId();r.gs.guestAcceptLobby("next-lobby",new coop.session.CoopPlayerInfo(authority,"host"));r.gs.guestAcceptHandshake("next-session","next-lease");
   int before=r.gn.sent.size();old.optionSelected("late",key);assertEquals(before,r.gn.sent.size());r.g.tick();assertNull(ui.shown);assertFalse(pool(r.guest).getJSONObject("claims").has(player));
  }}));return tests;
 }

 @Test void appliedReceiptRefreshesVisibleResultWithoutAnotherPoolMessage(){try(var r=new Rig()){
  var now=new AtomicLong(1000);var rewards=new CoopSharedRewardService(r.hn,r.hs,now::get);var ship=new CoopSelectedOwnerRepairTest.Ship("retry-original");ship.mode.set(CoopSelectedOwnerRepairTest.RepairMode.NO_OP);r.host.ships.add(ship.member);
  rewards.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"retry-ui");var ui=open(rewards,r.host);ui.click("selectAll");ui.click("submit");String unchanged=pool(r.host).toString();
  assertTrue(ui.options.get("close").contains("1 艘待维修"));assertTrue(ui.text.stream().anyMatch(t->t.contains("已完成 0 艘，待应用 1 艘")));
  ((Map<String,String>)r.host.saved.get("coop.sharedRewardReceipts.v1")).put("unrelated-pool:other-owner","APPLYING");ship.mode.set(CoopSelectedOwnerRepairTest.RepairMode.COMPLETE);now.addAndGet(1001);rewards.tick();ui.shown.advance(.1f);
  assertEquals(unchanged,pool(r.host).toString());assertEquals("确认结算结果",ui.options.get("close"));assertTrue(ui.text.stream().anyMatch(t->t.contains("已完成 1 艘，待应用 0 艘")));assertFalse(ui.text.stream().anyMatch(t->t.contains("到账尚未确认")));
  assertEquals(1f,ship.hull.get());assertEquals(.7f,ship.rawCr.get());assertEquals(2,ship.repairs.get());ui.click("close");rewards.tick();assertNull(ui.shown);
 }}

 @Test void missingOriginalIsPendingAndLaterCanRepairWithoutClosingAndReopeningPool(){try(var r=new Rig()){
  var now=new AtomicLong(1000);var rewards=new CoopSharedRewardService(r.hn,r.hs,now::get);var ship=new CoopSelectedOwnerRepairTest.Ship("temporarily-missing");r.host.ships.add(ship.member);rewards.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"missing-ui");var ui=open(rewards,r.host);ui.click("selectAll");r.host.ships.clear();ui.click("submit");
  assertTrue(ui.options.get("close").contains("待维修"));assertEquals(0,ship.repairs.get());ui.click("close");assertNull(receipt(r.host,"seen:"+pool(r.host).getString("id")),"pending repair must not be presented as a completed receipt");
  r.host.ships.add(ship.member);now.addAndGet(30001);rewards.tick();assertNotNull(ui.shown);assertEquals("确认结算结果",ui.options.get("close"));assertEquals(1,ship.repairs.get());assertEquals(1,r.host.ships.size());
 }}

 @Test void diagnosticLookupFailureCannotSuppressAssetNotificationAfterSuccessfulRepair(){try(var r=new Rig()){
  var ship=new CoopSelectedOwnerRepairTest.Ship("diagnostic-only-failure");r.host.ships.add(ship.member);var failures=new java.util.concurrent.atomic.AtomicInteger();var notified=new java.util.concurrent.atomic.AtomicInteger();
  var data=api(FleetDataAPI.class,(m,a)->{if(m.equals("getMembersListCopy")){Object receipts=r.host.saved.get("coop.sharedRewardReceipts.v1");if(receipts instanceof Map<?,?> map&&map.containsValue("APPLIED")){failures.incrementAndGet();throw new IllegalStateException("native diagnostic read unavailable");}return new ArrayList<>(r.host.ships);}return null;});
  var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getFleetData"->data;case "getCargo"->r.host.cargo;default->null;});Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->fleet;case "getPersistentData"->r.host.saved;default->null;}));
  r.h.setAssetsChanged(notified::incrementAndGet);r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"diagnostic-readback");var state=pool(r.host);String item=state.getJSONArray("items").getJSONObject(0).getString("id");r.h.submitChoice(state.getString("id"),Set.of(item));
  assertEquals(1,failures.get());assertEquals(1,notified.get());assertEquals("APPLIED",receipt(r.host,state.getString("id")+":"+item));assertEquals(1f,ship.hull.get());assertEquals(.7f,ship.rawCr.get());
 }}

 record NativeHull(FleetMemberAPI member,FleetMemberStatus status,RepairTrackerAPI tracker){}
 static NativeHull nativeHull(String id)throws Exception{
  var maker=CoopD11EBRepairCompletionTest.class.getDeclaredMethod("nativeStatus",float[].class);maker.setAccessible(true);var status=(FleetMemberStatus)maker.invoke(null,(Object)new float[]{.23f,0f});status.setDetached(1,true);
  var field=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");field.setAccessible(true);var unsafe=(sun.misc.Unsafe)field.get(null);
  var memberType=Class.forName("com.fs.starfarer.campaign.fleet.FleetMember");
  var sf=memberType.getDeclaredField("stats");
  var statsType=sf.getType();Object stats=unsafe.allocateInstance(statsType);
  for(var f:statsType.getDeclaredFields())if(f.getType()==com.fs.starfarer.api.combat.MutableStat.class){f.setAccessible(true);f.set(stats,new com.fs.starfarer.api.combat.MutableStat(.55f));}
  Object nativeMember=unsafe.allocateInstance(memberType);sf.setAccessible(true);sf.set(nativeMember,stats);
  var trackerType=Class.forName("com.fs.starfarer.campaign.fleet.RepairTracker");var tracker=(RepairTrackerAPI)trackerType.getConstructor(memberType).newInstance(nativeMember);tracker.setCR(.01f);trackerType.getMethod("setCROverride",Float.class).invoke(tracker,.13f);
  var template=ship();var member=(FleetMemberAPI)Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),new Class[]{FleetMemberAPI.class},(p,m,a)->switch(m.getName()){
   case "getId","getShipName"->id;case "getStatus"->status;case "getRepairTracker"->tracker;default->m.invoke(template,a);});
  return new NativeHull(member,status,tracker);
 }

 @TestFactory Collection<DynamicTest> twoThreeFourRealServicesRepairTheirOwnNativeHullOnlyAfterAllUiChoices(){
  var tests=new ArrayList<DynamicTest>();for(int count=2;count<=4;count++){int size=count;tests.add(DynamicTest.dynamicTest(size+" players native repair",()->{try(var game=new CoopD11BKExperienceTest.Game()){
   var now=new AtomicLong(1000);var ends=List.of(game.host,game.a,game.b,game.c).subList(0,size);var players=new LinkedHashSet<String>();var actual=new LinkedHashMap<CoopD11AHRewardAuthorityTest.End,NativeHull>();var mirrorFleet=new World();var owners=new IdentityHashMap<FleetMemberAPI,CoopSharedRewardService.RecoveryOwner>();
   for(var end:ends){players.add(end.id());end.rewards=new CoopSharedRewardService(end.net,end.session,now::get);var hull=nativeHull("original-"+end.id());actual.put(end,hull);end.world.ships.add(hull.member());if(end!=game.host){var mirror=nativeHull("mirror-"+end.id());mirrorFleet.ships.add(mirror.member());owners.put(mirror.member(),new CoopSharedRewardService.RecoveryOwner(end.id(),hull.member().getId()));}}
   game.host.rewards.setRecoveryOwner(owners::get);var battle=api(BattleAPI.class,(m,a)->m.equals("getPlayerSide")?List.of(mirrorFleet.fleet):null);var hostFleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getBattle"->battle;case "getFleetData"->game.host.world.fleetData;case "getCargo"->game.host.world.cargo;default->null;});
   Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->hostFleet;case "getPersistentData"->game.host.world.saved;default->null;}));game.host.rewards.captureDamagedFleetRepairs(players,"native-multi");game.deliverAll();
   for(int i=0;i<size;i++){var end=ends.get(i);var ui=open(end.rewards,end.world);ui.click("selectAll");var old=ui.shown;Object token=ui.keys.get("submit");ui.shown=null;end.rewards.tick();assertNotSame(old,ui.shown);assertTrue(ui.options.values().stream().anyMatch(t->t.startsWith("[已选]")));old.optionSelected("late",token);ui.shown.optionSelected("foreign",token);ui.click("submit");
    if(i<size-1){assertFalse(game.pool().getBoolean("resolved"));assertTrue(ui.options.get("submit").contains("等待其他玩家"));ui.click("later");}
    game.deliverAll();if(i<size-1)for(var hull:actual.values())assertEquals(.23f,hull.status().getHullFraction(0));
   }
   assertTrue(game.pool().getBoolean("resolved"));String id=game.pool().getString("id");
   for(var end:ends){var hull=actual.get(end);assertEquals(1f,hull.status().getHullFraction(0));assertEquals(1f,hull.status().getHullFraction(1));assertFalse(hull.status().isDetached(1));assertEquals(.55f,hull.tracker().getBaseCR());assertEquals(.13f,hull.tracker().getCR());assertEquals(1,end.world.ships.size());assertSame(hull.member(),end.world.ships.get(0));assertEquals("APPLIED",receipt(end.world,id+":repair:"+end.id()+":"+hull.member().getId()));}
   for(var member:mirrorFleet.ships)assertEquals(.23f,member.getStatus().getHullFraction(0),"repair must target each owner's original member, never the authority mirror");
   // A newer injury must not be healed by replay, UI refresh, or a recreated service.
   var state=new ObjectValue().put("action","STATE").put("pool",game.pool());for(var end:ends){var hull=actual.get(end);hull.status().setHullFraction(0,.42f);hull.tracker().setCR(.02f);end.use();if(end!=game.host){var msg=CoopD11BKExperienceTest.message(game.host,state);end.rewards.handle(msg);end.rewards.handle(msg);}end.rewards=new CoopSharedRewardService(end.net,end.session,now::get);end.rewards.tick();assertEquals(.42f,hull.status().getHullFraction(0));assertEquals(.02f,hull.tracker().getBaseCR());assertEquals(1,end.world.ships.size());}
  }}));}return tests;
 }
}
