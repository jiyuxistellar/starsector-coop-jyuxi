package coop.combat;
import coop.net.*;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
/** API/state-machine simulation: consent must also schedule the actual local encounter. */
class CoopD11BXPursuitEntryTest {
 @TestFactory Stream<DynamicTest> everyPreviousGuestQueuesExactlyOnePursuitEntry(){
  return IntStream.range(0,3).mapToObj(index->DynamicTest.dynamicTest("guest-"+index,()->{try(var r=new Rig()){
   var e=List.of(r.a,r.b,r.c).get(index);var bridge=CoopD11BQPursuitTest.fresh(e,r);
   String prior=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1),next=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),2);
   set(bridge,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),prior,r.h.id(),e.id(),true));
   ((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add("npc");
   var offer=CoopD11BQPursuitTest.offer(r,next,"pursuit:"+prior,"npc");bridge.handle(offer);
   var pending=get(bridge,"pendingEngage");assertNotNull(pending,"automatic ACCEPT without a scene-entry task strands the guest in campaign");
   assertEquals(1,e.net.wire.size());assertEquals(CoopMessages.BattleTransitionAction.ACCEPT,CoopMessages.parseBattleTransition(e.net.wire.get(0).m()).action());
   bridge.handle(offer);assertSame(pending,get(bridge,"pendingEngage"));assertEquals(1,e.net.wire.size());
  }}));
 }
 @TestFactory Stream<DynamicTest> inheritedPursuitUsesOneNativeEngageAndStillWaitsForStart(){
  return IntStream.range(0,3).mapToObj(index->DynamicTest.dynamicTest("auto-entry-"+index,()->{try(var r=new Rig()){
   var e=List.of(r.a,r.b,r.c).get(index);var bridge=CoopD11BQPursuitTest.fresh(e,r);
   String prior=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1),next=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),2);
   set(bridge,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),prior,r.h.id(),e.id(),true));
   ((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add("npc");bridge.handle(CoopD11BQPursuitTest.offer(r,next,"pursuit:"+prior,"npc"));
   int[] calls={0};
   var nativePlugin=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.campaign.InteractionDialogPlugin.class,(m,a)->{if(m.equals("optionSelected"))calls[0]++;return null;});
   var wrapper=new coop.compat.CoopFleetInteractionDialogWrapper(nativePlugin,new coop.compat.CoopFleetInteractionDialogWrapper.EngageOptionListener(){
    public boolean onEngage(com.fs.starfarer.api.campaign.InteractionDialogAPI d,String t,Object o,String c){return true;}
    public boolean shouldDeferNativeEngage(com.fs.starfarer.api.campaign.InteractionDialogAPI d,String t,Object o,String c){return true;}
    public coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(com.fs.starfarer.api.campaign.InteractionDialogAPI d,String t,Object o,String c){return ((CoopBattleTransition)unchecked(bridge,"sharedBattleTransition")).phase()==CoopBattleTransition.Phase.STARTING?coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY:coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;}
   });
   var dialog=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.campaign.InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?wrapper:null);wrapper.attachExisting(dialog);
   var dispatch=CoopBattleBridge.class.getDeclaredMethod("dispatchInheritedPursuitEntry",com.fs.starfarer.api.campaign.InteractionDialogAPI.class);dispatch.setAccessible(true);
   assertEquals(true,dispatch.invoke(bridge,dialog));assertEquals(false,dispatch.invoke(bridge,dialog));wrapper.advance(.1f);assertEquals(0,calls[0]);
   bridge.handle(CoopMessages.battleTransition(r.h.session.sessionId(),21,2,"st1."+next,next,CoopMessages.BattleTransitionAction.START,"start","enemy","Corvus","npc").withSenderId(r.h.id()));
   wrapper.advance(.1f);assertEquals(1,calls[0]);
  }}));
 }
 private static Object unchecked(Object target,String name){try{return get(target,name);}catch(Exception e){throw new RuntimeException(e);}}

}
