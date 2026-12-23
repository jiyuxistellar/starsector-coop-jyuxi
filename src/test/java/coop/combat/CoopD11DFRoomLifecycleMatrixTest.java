package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.*;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.*;
import java.nio.file.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit finite protocol matrix; scene completion uses API doubles, never real game clients. */
class CoopD11DFRoomLifecycleMatrixTest {
 enum Choice {DECLINE,JOIN,SHOP,UNANSWERED}
 record Case(int count,int origin,boolean station,List<Choice> choices){
  String label(){return count+"p/"+(station?"station":"fleet")+"/"+"HABC".charAt(origin)+"/"+choices;}
 }
 static final List<String> rows=new ArrayList<>();
 final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();SectorAPI prior;
 @BeforeEach void setup(){prior=Global.getSector();settings.setup();}
 @AfterEach void reset(){settings.reset();Global.setSector(prior);}
 @AfterAll static void report()throws Exception{var p=Path.of("reports/D11DF/lifecycle-matrix.csv");Files.createDirectories(p.getParent());Files.writeString(p,"players,kind,initiator,choices,participants,result\n"+String.join("\n",rows)+"\n");}
 static List<Case> cases(){var out=new ArrayList<Case>();for(int count:new int[]{3,4})for(boolean station:List.of(false,true))for(int origin=0;origin<count;origin++){
  int limit=1<<(2*(count-1));for(int bits=0;bits<limit;bits++){int v=bits;var c=new ArrayList<Choice>();for(int i=0;i<count;i++){if(i==origin)c.add(Choice.JOIN);else{c.add(Choice.values()[v&3]);v>>=2;}}out.add(new Case(count,origin,station,List.copyOf(c)));}
 }return out;}
 @TestFactory Stream<DynamicTest> allInitialPursuitReturnAndRewardMembershipCases(){return cases().stream().map(c->DynamicTest.dynamicTest(c.label(),()->run(c)));}
 void neutral(Rig r){Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?r.saved:null));}
 void shopping(Rig r,End e)throws Exception{var shop=new CoopD11CSStationInitialTest.UI(e,r,"shop");var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?shop.dialog:null);Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null));assertTrue(coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation());}
 static CoopMessages.Message transition(Rig r,CoopBattleTransition t,End actor,CoopMessages.BattleTransitionAction a,String target){return CoopMessages.battleTransition(r.h.session.sessionId(),100,r.now.get(),t.transitionId(),t.battleId(),a,a==CoopMessages.BattleTransitionAction.RETURN_BEGIN?"WIN":"matrix","enemy","Corvus",target).withSenderId(actor.id());}
 static CoopMessages.Message offer(End h,End to,CoopBattleTransition t){return h.net.wire.stream().filter(w->(w.to().equals(to.id()) || (w.to().isEmpty() && h.session.peerRegistry().snapshot().size()==1 && h.session.remotePlayerId().equals(to.id())))&&w.m().type()==CoopMessages.Type.BATTLE_TRANSITION&&CoopMessages.parseBattleTransition(w.m()).transitionId().equals(t.transitionId())&&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.OFFER).map(Wire::m).reduce((a,b)->b).orElseThrow();}
 void run(Case c)throws Exception{try(var r=new Rig()){
  var all=new ArrayList<>(List.of(r.h,r.a,r.b,r.c));if(c.count==3){r.h.session.removePeer(r.c.id());r.h.net.connected.remove(r.c.id());all.remove(3);}
  r.h.session.recordSeedLock(123,"seed","fp");var expected=new LinkedHashSet<String>();int mask=0;for(int i=0;i<c.count;i++)if(c.choices.get(i)==Choice.JOIN){expected.add(all.get(i).id());mask|=1<<i;}
  if(c.choices.get(0)==Choice.JOIN)standard(r,all,c,expected);else delegated(r,all,c,expected);
  // A cancelled initial invitation has no battle or rewards to settle. Other cases retain
  // the actual pool/asset/XP handlers in separate in-memory campaign worlds.
  boolean cancelled=c.choices.contains(Choice.UNANSWERED);
  if(!cancelled){var reward=Class.forName("coop.rewards.CoopD11BSFourPlayerRewardsMatrixTest").getDeclaredMethod("run",int.class,int.class);reward.setAccessible(true);reward.invoke(null,mask,c.origin);}
  rows.add(c.count+","+(c.station?"station":"fleet")+","+"HABC".charAt(c.origin)+",\""+c.choices+"\",\""+(cancelled?Set.of():expected)+"\",PASS");
 }}
 static final class View {
  CoopBattleBridge bridge;CoopFleetInteractionDialogWrapper wrapper;InteractionDialogAPI dialog;Set<Object> options;java.util.function.IntSupplier calls;BattleAPI battle;SectorAPI sector;
 }
 View ordinary(End e,Rig r,String targetId)throws Exception{
  View v=new View();v.bridge=CoopD11BQPursuitTest.fresh(e,r);v.options=new LinkedHashSet<>(List.of(OptionId.ENGAGE,OptionId.LEAVE));
  v.battle=api(BattleAPI.class,(m,a)->m.equals("isInvolved")?true:null);
  var credits=new com.fs.starfarer.api.util.MutableValue(1000);
  var cargo=api(CargoAPI.class,(m,a)->m.equals("getCredits")?credits:m.equals("getSupplies")?42f:null);
  var stats=api(com.fs.starfarer.api.characters.MutableCharacterStatsAPI.class,(m,a)->m.equals("getStoryPoints")?3:null);
  var player=api(CampaignFleetAPI.class,(m,a)->m.equals("getBattle")?v.battle:m.equals("isHostileTo")?true:m.equals("getCargo")?cargo:null);
  var memory=api(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(m,a)->m.equals("contains")?"$coopNpcFleetId".equals(a[0]):m.equals("get")?targetId:null);
  var target=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->targetId;case "getBattle"->v.battle;case "getMemoryWithoutUpdate"->memory;case "isHostileTo"->true;default->null;});
  var context=api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?v.battle:null);
  var menu=new CoopD11BFContinuationTest.Menu(context);v.calls=()->menu.calls;
  var panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "hasOption"->v.options.contains(a[0]);case "getSavedOptionList"->new ArrayList<>(v.options);case "clearOptions"->{v.options.clear();yield null;}case "addOption"->{v.options.add(a[1]);yield null;}case "restoreSavedOptions"->{v.options.addAll((List<?>)a[0]);yield null;}default->null;});
  var plugin=new AtomicReference<InteractionDialogPlugin>();v.dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->plugin.get();case "setPlugin"->{plugin.set((InteractionDialogPlugin)a[0]);yield null;}case "getInteractionTarget"->target;case "getOptionPanel"->panel;default->null;});
  v.wrapper=CoopFleetInteractionCampaignPlugin.wrap(v.bridge,menu);plugin.set(v.wrapper);v.wrapper.attachExisting(v.dialog);
  var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?v.dialog:null);v.sector=api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:m.equals("getPlayerStats")?stats:m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null);return v;
 }
 View station(End e,Rig r)throws Exception{var s=new CoopD11CSStationInitialTest.UI(e,r,"local-station");var v=new View();v.bridge=s.bridge;v.wrapper=s.wrapper.continuationGate();v.dialog=s.dialog;v.options=s.options;v.calls=()->s.nativeCalls.size();var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?v.dialog:null);v.sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null);return v;}
 void standard(Rig r,List<End> all,Case c,Set<String> expected)throws Exception{
  neutral(r);String target=c.station?"station-market:jangala":"npc";View v=c.station?station(r.h,r):ordinary(r.h,r,target);Global.setSector(v.sector);
  if(c.origin==0)v.dialog.getPlugin().optionSelected("交战",c.station?"mktEngage":OptionId.ENGAGE);
  else{set(v.bridge,"initialInitiatorTarget",target);set(v.bridge,"pendingEncounterInitiator",all.get(c.origin).id());set(v.bridge,"acceptedHostEntryDialog",v.dialog);set(v.bridge,"acceptedHostEntryTarget",target);set(v.bridge,"acceptedHostEntryOwner",all.get(c.origin).id());set(v.bridge,"acceptedHostEntryDeadline",Long.MAX_VALUE);v.bridge.refreshEncounterContinuation(v.dialog);}
  var t=(CoopBattleTransition)get(v.bridge,"sharedBattleTransition");assertNotNull(t);assertEquals(0,v.calls.getAsInt());
  for(int i=1;i<all.size();i++){
   End e=all.get(i);neutral(r);var b=CoopD11BQPursuitTest.fresh(e,r);if(i==c.origin)set(b,"requestedGuestFleetId",target);if(c.choices.get(i)==Choice.SHOP)shopping(r,e);
   b.handle(offer(r.h,e,t));
   if(i!=c.origin&&c.choices.get(i)==Choice.JOIN)assertTrue(b.acceptBattleInvitation(t.transitionId()));
   if(i!=c.origin&&c.choices.get(i)==Choice.DECLINE)assertTrue(b.declineBattleInvitation(t.transitionId()));
   if(c.choices.get(i)==Choice.UNANSWERED)assertTrue(e.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION));
   Global.setSector(v.sector);for(var w:new ArrayList<>(e.net.wire))if(w.m().type()==CoopMessages.Type.BATTLE_TRANSITION)v.bridge.handle(w.m());e.net.wire.clear();
  }
  if(c.choices.contains(Choice.UNANSWERED)){r.now.addAndGet(60002);var resolve=CoopBattleBridge.class.getDeclaredMethod("resolveUnansweredBattleInvitations",long.class);resolve.setAccessible(true);Global.setSector(v.sector);resolve.invoke(v.bridge,r.now.get());v.wrapper.advance(.016f);assertEquals(CoopBattleTransition.Phase.ABORTED,t.phase());assertEquals(0,v.calls.getAsInt(),"silence cannot release the native Engage callback");assertEquals("",get(v.bridge,"hostSoloDeclinedBattleId"));assertTrue(r.h.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION&&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.START));return;}
  if(expected.size()==1){v.wrapper.advance(.016f);assertEquals(CoopBattleTransition.Phase.ABORTED,t.phase());assertEquals(1,v.calls.getAsInt());return;}
  if(c.origin!=0){assertEquals(CoopBattleTransition.Phase.ACCEPTED,t.phase());var token=r.h.net.wire.stream().filter(w->w.to().equals(all.get(c.origin).id())&&w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&CoopMessages.payload(w.m()).requiredString("action").equals("OFFER")).map(w->CoopMessages.payload(w.m()).requiredString("token")).reduce((a,b)->b).orElseThrow();
   assertTrue(v.bridge.blockSharedGuestSettlementOption(v.dialog,OptionId.ENGAGE));v.bridge.handle(CoopD11BFContinuationTest.choice(r,all.get(c.origin).id(),token,"ENGAGE"));}
  Global.setSector(v.sector);v.wrapper.advance(.016f);assertEquals(CoopBattleTransition.Phase.STARTING,t.phase());assertEquals(1,v.calls.getAsInt());
  var guests=new LinkedHashSet<>(expected);guests.remove(r.h.id());assertEquals(guests,t.participantPlayerIds());
  closeStandard(t,r,guests);pursueStandard(r,all,c,expected,v.bridge,t);
 }
 void closeStandard(CoopBattleTransition t,Rig r,Set<String> guests){
  for(var id:guests)t.apply(CoopBattleTransition.Action.SCENE_READY,id,"API scene complete",r.now.get());t.apply(CoopBattleTransition.Action.COMMIT,r.h.id(),"",r.now.get());t.apply(CoopBattleTransition.Action.RETURN_BEGIN,r.h.id(),"WIN",r.now.get());
  var order=new ArrayList<>(guests);Collections.reverse(order);for(var id:order)t.apply(CoopBattleTransition.Action.RETURN_READY,id,"API campaign return",r.now.get());t.apply(CoopBattleTransition.Action.RETURN_COMMIT,r.h.id(),"",r.now.get());assertEquals(CoopBattleTransition.Phase.CLOSED,t.phase());
 }
 void pursueStandard(Rig r,List<End> all,Case c,Set<String> expected,CoopBattleBridge bridge,CoopBattleTransition prior)throws Exception{
  var post=ordinary(r.h,r,c.station?"guard":"npc");post.bridge=bridge;post.wrapper=CoopFleetInteractionCampaignPlugin.wrap(bridge,post.wrapper.nativeDelegate());post.wrapper.attachExisting(post.dialog);
  // Rebind API dialog to its actual bridge wrapper rather than use an unrelated launch menu.
  post.dialog.setPlugin(post.wrapper);post.options.clear();post.options.addAll(List.of(OptionId.PURSUE,OptionId.LET_THEM_GO));
  Global.setSector(post.sector);((Map<InteractionDialogAPI,String>)get(bridge,"encounterDialogInitiators")).put(post.dialog,all.get(c.origin).id());((Map<InteractionDialogAPI,Set<String>>)get(bridge,"encounterDialogPlayers")).put(post.dialog,expected);
  // This post-battle dialog is a new API object. Supply the binding made by the native return callback.
  ((Map<BattleAPI,String>)get(bridge,"encounterInitiators")).put(post.battle,all.get(c.origin).id());
  set(bridge,"witnessedNativeReturnDialog",post.dialog);set(bridge,"witnessedNativeReturnScene",prior.battleId());
  set(bridge,"sharedEncounterInitiator",all.get(c.origin).id());
  if(c.origin==0)post.wrapper.optionSelected("追击",OptionId.PURSUE);
  else{bridge.refreshEncounterContinuation(post.dialog);assertTrue(bridge.blockSharedGuestSettlementOption(post.dialog,OptionId.PURSUE));var token=r.h.net.wire.stream().filter(w->w.to().equals(all.get(c.origin).id())&&w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&CoopCombatEngineReplica.unpack(CoopMessages.payload(w.m()).requiredString("choices")).contains("PURSUE")).map(w->CoopMessages.payload(w.m()).requiredString("token")).reduce((a,b)->b).orElseThrow();bridge.handle(CoopD11BFContinuationTest.choice(r,all.get(c.origin).id(),token,"PURSUE"));}
  var next=(CoopBattleTransition)get(bridge,"sharedBattleTransition");assertNotSame(prior,next);assertEquals(0,post.calls.getAsInt(),"native pursuit must wait for inherited ACCEPT/START");
  var guests=new LinkedHashSet<>(expected);guests.remove(r.h.id());assertEquals(guests,next.participantPlayerIds());
  assertTrue(r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION&&CoopMessages.parseBattleTransition(w.m()).transitionId().equals(next.transitionId())).allMatch(w->guests.contains(w.to()) || (c.count==2 && w.to().isEmpty() && guests.equals(Set.of(r.h.session.remotePlayerId())))),"pursuit cannot reinvite a prior refusal/shopper/non-responder");
  for(var e:all)if(guests.contains(e.id())){
   var b=CoopD11BQPursuitTest.fresh(e,r);set(b,"sharedBattleTransition",copyClosed(r,prior,r.h.id(),guests));((List<String>)get(b,"sharedTransitionNpcFleetIds")).add(c.station?"guard":"npc");
   neutral(r);b.handle(offer(r.h,e,next));assertEquals("",get(b,"consentTransitionId"));assertEquals(next.transitionId(),get(b,"consentGrantedTransitionId"));
   Global.setSector(post.sector);for(var w:e.net.wire)if(w.m().type()==CoopMessages.Type.BATTLE_TRANSITION)bridge.handle(w.m());
  }
  Global.setSector(post.sector);post.wrapper.advance(.016f);assertEquals(1,post.calls.getAsInt());assertEquals(all.get(c.origin).id(),get(bridge,"sharedEncounterInitiator"));if(c.count>3)closeStandard(next,r,guests);
  else {
   var hook=CoopBattleBridge.class.getDeclaredMethod("applyTransitionAction",CoopBattleTransition.Action.class,String.class,String.class,long.class,String.class);
   hook.setAccessible(true);
   for (String id:guests)assertEquals(true,hook.invoke(bridge,CoopBattleTransition.Action.SCENE_READY,id,"",r.now.get(),"scene"));
   assertEquals(true,hook.invoke(bridge,CoopBattleTransition.Action.COMMIT,r.h.id(),"",r.now.get(),"entry"));
   var order=CoopPursuitOrders.read(r.saved,c.station?"guard":"npc",prior.battleId());
   assertEquals(CoopPursuitOrders.ENTERED,order.get("phase"));
   assertEquals("CONFIRMED_FREE",order.get("nativeDispatch"));
   assertEquals(order.get("nativeBefore"),order.get("nativeAfter"));
   assertEquals(next.battleId(),order.get("holder"));
   assertEquals(expected,new HashSet<>((List<?>)order.get("occupied")));
   assertEquals(false,hook.invoke(bridge,CoopBattleTransition.Action.COMMIT,r.h.id(),"",r.now.get(),"retry"));
   next.apply(CoopBattleTransition.Action.RETURN_BEGIN,r.h.id(),"WIN",r.now.get());
   for(var id:guests)next.apply(CoopBattleTransition.Action.RETURN_READY,id,"API campaign return",r.now.get());
   next.apply(CoopBattleTransition.Action.RETURN_COMMIT,r.h.id(),"",r.now.get());
   assertEquals(CoopBattleTransition.Phase.CLOSED,next.phase());
  }
 }
 CoopBattleTransition copyClosed(Rig r,CoopBattleTransition source,String authority,Set<String> guests){var t=new CoopBattleTransition(r.h.session.sessionId(),source.transitionId(),source.battleId(),authority,guests,1);t.apply(CoopBattleTransition.Action.OFFER,authority,"",1);for(var id:guests)t.apply(CoopBattleTransition.Action.ACCEPT,id,"",1);t.apply(CoopBattleTransition.Action.START,authority,"",1);for(var id:guests)t.apply(CoopBattleTransition.Action.SCENE_READY,id,"",1);t.apply(CoopBattleTransition.Action.COMMIT,authority,"",1);t.apply(CoopBattleTransition.Action.RETURN_BEGIN,authority,"WIN",1);for(var id:guests)t.apply(CoopBattleTransition.Action.RETURN_READY,id,"",1);t.apply(CoopBattleTransition.Action.RETURN_COMMIT,authority,"",1);return t;}
 void delegated(Rig r,List<End> all,Case c,Set<String> expected)throws Exception{
  neutral(r);End origin=all.get(c.origin);String target=c.station?"station-market:jangala":"npc";
  // Only an explicit refusal/shop decision delegates; host silence cancels the initial request.
  var host=CoopD11BQPursuitTest.fresh(r.h,r);set(host,"delegated",r.h.co);if(c.choices.get(0)==Choice.SHOP)shopping(r,r.h);
  host.handle(CoopMessages.battleInvite(r.h.session.sessionId(),1,1,false,target,1).withSenderId(origin.id()));
  if(c.choices.get(0)==Choice.UNANSWERED){r.now.addAndGet(60002);var tick=CoopBattleBridge.class.getDeclaredMethod("driveHostJoinConsent",SectorAPI.class);tick.setAccessible(true);tick.invoke(host,Global.getSector());}
  else if(c.choices.get(0)!=Choice.SHOP){var decline=CoopBattleBridge.class.getDeclaredMethod("declineHostInvitation",boolean.class);decline.setAccessible(true);decline.invoke(host,true);}
  if(c.choices.get(0)==Choice.UNANSWERED){assertTrue(r.h.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.DELEGATED_BATTLE),"host non-response cannot authorize a delegated/solo encounter");var reply=r.h.net.wire.stream().filter(w->w.to().equals(origin.id())&&w.m().type()==CoopMessages.Type.BATTLE_INVITE_DECLINE).map(Wire::m).reduce((a,b)->b).orElseThrow();assertEquals(0,CoopMessages.payload(reply).optionalLong("allowSolo",0));assertNull(origin.co.binding());assertEquals(0,r.h.solo);return;}
  assertTrue(r.h.net.wire.stream().anyMatch(w->w.m().type()==CoopMessages.Type.DELEGATED_BATTLE),"explicit host refusal delegates to the guest initiator");
  neutral(r);for(var e:all)if(e!=r.h)r.deliver(r.h,e);
  for(int i=1;i<all.size();i++)if(i!=c.origin){var e=all.get(i);neutral(r);if(c.choices.get(i)==Choice.SHOP)shopping(r,e);if(c.choices.get(i)==Choice.SHOP)e.co.tick(Global.getSector());else if(c.choices.get(i)!=Choice.UNANSWERED)e.co.decide(r.invited(e),c.choices.get(i)==Choice.JOIN);r.deliver(e,r.h);}
  neutral(r);if(IntStream.range(1,all.size()).anyMatch(i->i!=c.origin&&c.choices.get(i)==Choice.UNANSWERED)){r.now.addAndGet(60002);r.h.co.tick(null);}for(var e:all)if(e!=r.h)r.deliver(r.h,e);
  assertNull(r.h.binding);assertFalse((boolean)get(host,"localBattleActive"));assertNull(get(host,"pendingEngage"));
  if(c.choices.contains(Choice.UNANSWERED)){assertEquals(0,r.h.solo);assertNull(r.h.rewardPlayers);for(var e:all)assertNull(e.co.binding(),"an unanswered invitation cancels the entire initial roster");assertTrue(((Map<?,?>)r.saved.get("coop.delegatedBattleJournal.v1")).keySet().stream().anyMatch(k->k.toString().endsWith(":fault")));return;}
  if(expected.size()==1){assertEquals(1,r.h.solo);assertNull(origin.binding);return;}
  assertNotNull(origin.binding);assertEquals(expected,origin.binding.players());assertEquals(expected,r.h.rewardPlayers);String battle=origin.binding.battleId();var replicas=all.stream().filter(e->expected.contains(e.id())&&e!=origin).toList();
  for(var e:all)if(!expected.contains(e.id()))assertNull(e.binding);
  activeDelegated(r,origin,replicas,battle);finishDelegated(r,origin,replicas,battle);
  r.h.net.wire.removeIf(w->w.m().type()!=CoopMessages.Type.DELEGATED_BATTLE);
  origin.co.localClosed();for(var e:replicas)e.co.localClosed();assertTrue(origin.co.requestPursuit());r.deliver(origin,r.h);r.now.addAndGet(1001);r.h.co.tick(null);for(var e:all)if(e!=r.h)r.deliver(r.h,e);
  String next=origin.binding.battleId();assertNotEquals(battle,next);assertEquals(expected,origin.binding.players());assertNull(r.h.binding);
  for(var e:all)if(!expected.contains(e.id()))assertNull(e.binding);
  activeDelegated(r,origin,replicas,next);finishDelegated(r,origin,replicas,next);assertEquals(2,r.h.settled);
 }
 void activeDelegated(Rig r,End origin,List<End> replicas,String id){for(var e:replicas)r.action(id,e,CoopMessages.BattleTransitionAction.ACCEPT);r.action(id,origin,CoopMessages.BattleTransitionAction.START);for(var e:replicas)r.action(id,e,CoopMessages.BattleTransitionAction.SCENE_READY);r.action(id,origin,CoopMessages.BattleTransitionAction.COMMIT);}
 void finishDelegated(Rig r,End origin,List<End> replicas,String id){int before=r.h.settled;r.action(id,origin,CoopMessages.BattleTransitionAction.RETURN_BEGIN);for(var e:replicas)assertTrue(r.h.co.relayControl(CoopMessages.allyBattleResult(r.h.session.sessionId(),1,r.now.get(),"shared:"+id+":"+e.id(),origin.id(),new CoopAllyBattleOutcome(e.id(),List.of(),List.of())).withSenderId(origin.id())));for(var e:replicas){assertEquals(before,r.h.settled);r.action(id,e,CoopMessages.BattleTransitionAction.RETURN_READY);}assertEquals(before,r.h.settled);r.action(id,origin,CoopMessages.BattleTransitionAction.RETURN_COMMIT);assertEquals(before+1,r.h.settled);r.action(id,origin,CoopMessages.BattleTransitionAction.RETURN_COMMIT);assertEquals(before+1,r.h.settled);}
}
