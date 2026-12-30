package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import coop.net.CoopMessages;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static coop.combat.CoopBattleTransition.Action.*;
import static org.junit.jupiter.api.Assertions.*;

import static coop.combat.CoopFreshPursuitInvitation297Test.*;
import static coop.combat.CoopPursuitOrders.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import static coop.net.CoopMessages.BattleTransitionAction;
import coop.combat.CoopAcceptedNativeEntry292Test.NativeUI;

/** H/A/B have independent bridges and wire queues. Only the previously returned
 * victory, negotiated connection, transport and engine/campaign are fixtures. */
@org.junit.jupiter.api.parallel.ResourceLock("java.lang.System.properties")
class CoopRemotePursuit55Test {
    private final CoopAcceptedNativeEntry292Test setup=new CoopAcceptedNativeEntry292Test();
    private final String old=System.getProperty("coop.remoteBattlePrepare");
    private CombatEngineAPI engine;
    @BeforeEach void init(){
        engine=Global.getCombatEngine(); Global.setCombatEngine(null);setup.setup();
        System.setProperty("coop.remoteBattlePrepare","true");
    }
    @AfterEach void done(){
        Global.setCombatEngine(engine); setup.restore();
        if(old==null) System.clearProperty("coop.remoteBattlePrepare");else System.setProperty("coop.remoteBattlePrepare",old);
    }
    static class Link extends Net {
        boolean failed,unavailable;
        int attempts;
        Link(End host){super(coop.net.CoopConnectionRole.HOST,host.id());connected.addAll(host.net.connected);}
        public long peerConnectionGeneration(String id){return isPeerConnected(id)?19:0;}
        public boolean isPeerConnectionProven(long n,String id){return !unavailable && n==19 && isPeerConnected(id);}
        public boolean sendToConnection(long n,String id,CoopMessages.Message m){
            assertTrue(isPeerConnectionProven(n,id));
            if(m.type()==CoopMessages.Type.BATTLE_TRANSITION && CoopMessages.parseBattleTransition(m).action()==BattleTransitionAction.START){
                attempts++;
                if(failed){failed=false;return false;}
            }
            return sendToPeerIfConnected(id,m);
        }
    }
    static class Room extends Rig {
        final Link link;
        Room(){super(3);h.net=link=new Link(h);}
    }
    static void enable(Rig room, End seat){
        String sid=room.h.session.sessionId(),lease=seat.session.peerSessionId();
        assertTrue(room.h.session.confirmRemoteBattleCapability(seat.id(),sid,lease));
        assertTrue(seat.session.confirmRemoteBattleCapability(room.h.id(),sid,lease));
        assertTrue(seat.session.reversibleRemoteBattleAgreed(room.h.id()));
        assertTrue(room.h.session.reversibleRemoteBattleAgreed(seat.id()));
    }
    static List<CoopMessages.Message> events(End from,End to,BattleTransitionAction action) {
        return from.net.wire.stream().filter(w->w.to().isBlank()||w.to().equals(to.id()))
                .map(Wire::m).filter(m->m.type()==CoopMessages.Type.BATTLE_TRANSITION
                        && CoopMessages.parseBattleTransition(m).action()==action).toList();
    }
    static CoopMessages.Message last(End from,End to,CoopMessages.Type type){
        return from.net.wire.stream().filter(w->w.to().isEmpty()||w.to().equals(to.id()))
                .map(Wire::m).filter(m->m.type()==type).reduce((a,b)->b).orElseThrow();
    }
    static CoopBattleTransition model(NativeUI ui)throws Exception{
        return (CoopBattleTransition)get(ui.bridge,"sharedBattleTransition");
    }
    static coop.fleet.CoopNpcFleetSnapshot roster(String id) {
        return coop.fleet.CoopNpcFleetSnapshot.create(id,"pirates","Patrol","corvus",500,600,0,0,true,null,"",
                List.of(new coop.fleet.CoopFleetSnapshot.Member(id+"-ship","lasher","lasher_Standard","Ship","",.7f,1f)));
    }
    static void prepare(Rig r,Host host,NativeUI ui,CoopHostedTransfer tx)throws Exception{
        var seat=ui.local; var sid=r.h.session.sessionId();
        ui.bridge.setBattleEntryFleetSync(f->null,(set,at)->set.equals(coop.fleet.CoopNpcFleetSetSnapshot.create(List.of(roster("npc")))),()->100);
        var parent=new CoopBattleTransition(sid,"st1."+tx.parent,tx.parent,r.h.id(),seat.id(),1);
        for(var action:List.of(OFFER,ACCEPT,START,SCENE_READY,COMMIT,RETURN_BEGIN,RETURN_READY,RETURN_COMMIT))
            assertTrue(parent.apply(action,action==ACCEPT||action==SCENE_READY||action==RETURN_READY?seat.id():r.h.id(),
                    action==RETURN_BEGIN?"WIN":"",1));
        assertTrue(parent.returnedVictory());
        set(ui.bridge,"sharedBattleTransition",parent);
        ((List<String>)get(ui.bridge,"sharedTransitionNpcFleetIds")).add("npc");
        ui.show();
        var original=host.offered(seat);
        ui.bridge.handle(new CoopMessages.Message(original.type(),original.sessionId(),original.seq(),original.sentAtMillis(),
                original.payloadJson().replace("pursuitScopeV1","unrelated"),original.senderId()));
        assertSame(parent,model(ui));
        assertTrue(model(ui).returnedVictory(),"an incomplete scoped offer must not supersede the returned parent");
        ui.bridge.handle(original);
        assertEquals(CoopBattleTransition.Phase.ACCEPTED,model(ui).phase());
        assertTrue(ui.bridge.dispatchInheritedPursuitEntry(ui.dialog));
        assertTrue(ui.wrapper.hasDeferredEngage());
        host.use();host.bridge.handle(events(seat,r.h,BattleTransitionAction.ACCEPT).get(0));
        ui.show();ui.bridge.handle(last(r.h,seat,CoopMessages.Type.BATTLE_ENTRY));
        call(ui.bridge,"driveBattleEntryReady",new Class<?>[]{SectorAPI.class,long.class},Global.getSector(),r.now.get());
        assertEquals("READY",CoopMessages.payload(last(seat,r.h,CoopMessages.Type.BATTLE_ENTRY)).requiredString("action"));
        host.use();host.bridge.handle(last(seat,r.h,CoopMessages.Type.BATTLE_ENTRY));
    }
    static CombatEngineAPI frame(CoopBattleBridge bridge,BattleCreationContext context,long now) {
        var ui=api(CombatUIAPI.class,(m,a)->m.equals("isShowingDeploymentDialog")?true:null);
        var engine=api(CombatEngineAPI.class,(m,a)->switch(m){
            case "getContext"->context;case "isInCampaign"->true;case "getCombatUI"->ui;
            case "getShips"->List.of(); default->null;});
        Global.setCombatEngine(engine);
        bridge.prepareCombatScene(engine);
        bridge.onCombatFrame(engine,now);
        return engine;
    }
    static CombatEngineAPI enter(Rig r,NativeUI ui)throws Exception{
        start(r,ui);
        var current=frame(ui.bridge,ui.starts.get(0),r.now.get());
        assertEquals(CoopBattleTransition.Phase.SCENE_READY,model(ui).phase());
        return current;
    }
    static void start(Rig r,NativeUI ui) throws Exception {
        Global.setCombatEngine(null);ui.show();
        var start=events(r.h,ui.local,BattleTransitionAction.START);
        assertEquals(1,start.size());
        var m=start.get(0);
        ui.bridge.handle(new CoopMessages.Message(m.type(),m.sessionId(),m.seq(),m.sentAtMillis(),
                m.payloadJson().replace("nativeReleaseV1","unrelated"),m.senderId()));
        assertEquals(CoopBattleTransition.Phase.ACCEPTED,model(ui).phase());
        ui.bridge.handle(m);ui.bridge.handle(m);
        assertEquals(CoopBattleTransition.Phase.STARTING,model(ui).phase());
        ui.wrapper.advance(.01f);ui.wrapper.advance(.01f);
        if(ui.options.containsKey(OptionId.CONTINUE_INTO_BATTLE))ui.wrapper.optionSelected("Continue",OptionId.CONTINUE_INTO_BATTLE);
        assertEquals(1,ui.starts.size());
        assertSame(ui.own,ui.starts.get(0).getPlayerFleet());
        assertSame(ui.enemy,ui.starts.get(0).getOtherFleet());
        assertTrue(events(ui.local,r.h,BattleTransitionAction.SCENE_READY).isEmpty());
    }
    @Test void unconfirmedSupportCannotSpendOrReserveTheOriginalDecision()throws Exception{
        try(var r=new Room();var host=new Host(r,3)){
            var stage=host.stage("npc");var h=r.h;
            enable(r,r.a);
            host.sealPrior(stage,h.id(),Set.of(h.id(),r.a.id(),r.b.id()));
            var prior=host.model();var guests=Set.of(r.a.id(),r.b.id());
            var observer=host.bridge.observeForceChoice(stage.dialog);
            assertNotNull(observer);assertFalse(observer.allowed());assertEquals("",observer.before());
            assertThrows(IllegalStateException.class,()->new CoopHostedTransfer(h.session,prior,"next","npc",
                    h.id(),guests,"manual",1,60000));
            assertTrue(read(r.saved,"npc",prior.battleId()).isEmpty());
            assertTrue(h.net.wire.isEmpty());assertTrue(stage.menu.selected.isEmpty());
            enable(r,r.b);
            assertTrue(observer.allowed());
            var tx=new CoopHostedTransfer(h.session,prior,"next","npc",h.id(),guests,"manual",1,60000);
            var child=new CoopBattleTransition(h.session.sessionId(),"next","next",h.id(),guests,1);
            for(var action:List.of(OFFER,ACCEPT,ACCEPT))
                assertTrue(tx.apply(h.session,h.net::isPeerConnected,child,action,
                        action==OFFER?h.id():child.acceptedParticipantPlayerIds().isEmpty()?r.a.id():r.b.id(),"",2));
            CoopMultiplayerLifecycle285Test.renew(r,r.b);
            assertFalse(tx.apply(h.session,h.net::isPeerConnected,child,START,h.id(),"",3));
            assertEquals(CoopBattleTransition.Phase.ACCEPTED,child.phase());
            enable(r,r.b);
            assertTrue(tx.apply(h.session,h.net::isPeerConnected,child,START,h.id(),"",4));
            assertFalse(read(r.saved,"npc",prior.battleId()).containsKey("nativeDispatch"));
        }
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"commit","ownerLost","ackLost","badProof","ioRetry","newLease","oldCommit","missCommit","renewCommit","staleReady","gap","lateLoss","unavailable"})
    void realContinuationAndHeldNativeEntry(String mode)throws Exception{
        boolean useD=System.getProperty("coop.test.nexConfig")!=null;
        if(useD) call(setup,"installNexVersion",new Class<?>[]{String.class},"0.12.2d");
        try(var r=new Room();var host=new Host(r,3);var a=new NativeUI(r,r.a,false,null,useD);var b=new NativeUI(r,r.b,false,null,useD)){
            System.out.println("F38 "+mode+" guest FID="+a.nativeDialog.getClass().getName());
            var h=r.h; String sid=h.session.sessionId();
            enable(r,r.a);enable(r,r.b);
            var stage=host.stage("npc"); var roster=Set.of(h.id(),r.a.id(),r.b.id());
            host.sealPrior(stage,r.a.id(),roster);
            host.bridge.setBattleEntryFleetSync(f->roster(f.getId()),(set,time)->false,()->100);
            var prior=host.model();
            coop.career.CoopEncounterRounds.seal(r.saved,prior.battleId(),"",r.a.id(),h.id(),
                    prior.committedRound().rewardPlayers(),List.of("npc"));
            var source=(CoopEncounterContinuation)call(host.bridge,"continuation",new Class<?>[0]);
            var client=(CoopEncounterContinuation)call(a.bridge,"continuation",new Class<?>[0]);
            assertTrue(source.offerCopy(stage.dialog,r.a.id()));
            a.show();a.bridge.handle(last(h,r.a,CoopMessages.Type.ENCOUNTER_CONTINUATION));
            call(client,"queueSelection",new Class<?>[]{OptionId.class},OptionId.PURSUE);client.tick(null);
            host.use();host.bridge.handle(last(r.a,h,CoopMessages.Type.ENCOUNTER_CONTINUATION));
            var tx=(CoopHostedTransfer)get(host.bridge,"hostedTransfer");assertNotNull(tx);
            assertEquals(r.a.id(),tx.owner);
            prepare(r,host,b,tx);
            r.link.failed=mode.equals("ioRetry");
            r.link.unavailable=mode.equals("unavailable");
            prepare(r,host,a,tx);
            if(mode.equals("ioRetry")||mode.equals("unavailable")){
                assertTrue(events(h,r.a,BattleTransitionAction.START).isEmpty());
                r.link.unavailable=false;
                stage.wrapper.advance(.01f);stage.wrapper.advance(.01f);
                assertEquals(mode.equals("ioRetry")?2:1,r.link.attempts);
            }
            assertEquals(CoopBattleTransition.Phase.STARTING,host.model().phase());
            assertEquals(1,events(h,r.a,BattleTransitionAction.START).size());
            host.bridge.replayConfirmedReturn(r.b.id());
            assertTrue(events(h,r.b,BattleTransitionAction.START).isEmpty(),"support must have no native release");
            host.bridge.runNativeEncounterCall(stage.dialog,false,()->assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING,
                    host.bridge.nativeEngageGateState(stage.dialog)));
            stage.wrapper.advance(.01f);assertEquals(0,stage.menu.pursuits());
            b.show();b.wrapper.advance(.01f);
            assertEquals(CoopBattleTransition.Phase.ACCEPTED,model(b).phase());assertTrue(b.starts.isEmpty());
            CombatEngineAPI ae=null;
            if(!mode.equals("ownerLost")){
                ae=enter(r,a);
                if (mode.equals("staleReady")) {
                    Global.setCombatEngine(null);
                    a.bridge.resumePursuitEntry();
                    assertEquals(1,events(r.a,h,BattleTransitionAction.SCENE_READY).size());
                    Global.setCombatEngine(ae);
                    a.bridge.resumePursuitEntry();
                    assertEquals(2,events(r.a,h,BattleTransitionAction.SCENE_READY).size());
                }
                var proof=events(r.a,h,BattleTransitionAction.SCENE_READY).get(0);
                Global.setCombatEngine(null);host.use();
                if(mode.equals("badProof")){
                    host.bridge.handle(new CoopMessages.Message(proof.type(),proof.sessionId(),proof.seq(),
                            proof.sentAtMillis(),proof.payloadJson().replace("nativeReleaseV1","unrelated"),proof.senderId()));
                    assertTrue(host.model().waitingForScene().contains(r.a.id()));
                }
                if (mode.equals("newLease")) {
                    host.bridge.handle(proof);
                    for(var seat:List.of(r.a,r.b)){
                        h.net.connected.remove(seat.id());
                        host.bridge.observeDelegatedDrop(sid,seat.id(),seat.session.peerSessionId(),60001);
                    }
                    for(var seat:List.of(r.a,r.b)) {
                        CoopMultiplayerLifecycle285Test.renew(r,seat);enable(r,seat);
                        host.bridge.replayConfirmedReturn(seat.id());
                    }
                    stage.wrapper.advance(.01f);stage.wrapper.advance(.01f);
                    assertTrue(events(h,r.b,BattleTransitionAction.START).isEmpty());
                    host.bridge.handle(proof);
                    assertTrue(host.model().waitingForScene().contains(r.a.id()));
                    assertEquals(2,events(h,r.a,BattleTransitionAction.START).size());
                    a.show();Global.setCombatEngine(ae);
                    a.bridge.handle(events(h,r.a,BattleTransitionAction.START).get(1));
                    a.bridge.onCombatFrame(ae,r.now.incrementAndGet());
                    host.use();Global.setCombatEngine(null);
                    var replies=events(r.a,h,BattleTransitionAction.SCENE_READY);
                    assertEquals(2,replies.size());
                    proof=replies.get(1);
                }
                if(!mode.equals("ackLost")){host.bridge.handle(proof);host.bridge.handle(proof);}
            }
            host.use();Global.setCombatEngine(null);
            assertTrue(events(h,r.b,BattleTransitionAction.START).isEmpty());
            if(mode.endsWith("Lost")){
                h.net.connected.remove(r.a.id());
                host.bridge.observeDelegatedDrop(sid,r.a.id(),r.a.session.peerSessionId(),60001L);
                r.now.set(61002);
                call(host.bridge,"expirePendingPreEngageIfNeeded",new Class<?>[]{long.class},r.now.get());
                assertEquals(CoopBattleTransition.Phase.ABORTED,host.model().phase());
                assertTrue(events(h,r.b,BattleTransitionAction.START).isEmpty());
                b.show();var abort=events(h,r.b,BattleTransitionAction.ABORT).get(0);
                b.bridge.handle(abort);b.bridge.handle(abort);b.wrapper.advance(.02f);
                assertFalse(b.wrapper.hasDeferredEngage());
                assertEquals(CoopBattleTransition.Phase.ABORTED,model(b).phase());
                assertEquals(0,b.starts.size()); assertEquals(0,stage.menu.pursuits());
                assertFalse(b.bridge.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",r.now.get()));
                assertFalse(b.bridge.needsOriginalSceneForSave());
                var row=read(r.saved,tx.target,tx.parent);
                assertEquals(REVIEW,row.get("phase"));assertEquals(tx.operation,row.get("operation"));
                assertTrue(prior.returnedVictory());assertTrue(host.model().committedParticipantPlayerIds().isEmpty());
                System.out.println("F38 "+mode+" A native="+a.starts.size()+" B START=0 native=0 H native=0 ABORT, parent=WIN child=REVIEW");
                return;
            }
            assertEquals(Set.of(r.b.id()),host.model().waitingForScene());
            var stats=api(com.fs.starfarer.api.characters.MutableCharacterStatsAPI.class,(n,x)->n.equals("getStoryPoints")?20:null);
            Global.setSector((SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                    new Class<?>[]{SectorAPI.class},(p,m,x)->m.getName().equals("getPlayerStats")?stats:m.invoke(host.sector,x)));
            stage.wrapper.advance(.01f);
            assertEquals(1,stage.menu.pursuits(),()->"native order "+read(r.saved,tx.target,tx.parent).get("reason"));
            assertTrue(events(h,r.b,BattleTransitionAction.START).isEmpty(),"H menu is not a native frame");
            var he=frame(host.bridge,new BattleCreationContext(host.player,FleetGoal.ATTACK,stage.target,FleetGoal.ESCAPE),r.now.get());
            assertEquals(1,events(h,r.b,BattleTransitionAction.START).size());
            assertTrue(events(h,r.a,BattleTransitionAction.COMMIT).isEmpty());
            if (mode.equals("gap")) {
                start(r,b);
                assertTrue(b.wrapper.hasRequestedNativeBattleEntry());
                b.activeDialog=null;
                host.use();Global.setCombatEngine(he);
                h.net.connected.remove(r.a.id());
                host.bridge.observeDelegatedDrop(sid,r.a.id(),r.a.session.peerSessionId(),60001);
                r.now.set(61002);host.bridge.onCombatFrame(he,r.now.get());
                assertEquals(CoopBattleTransition.Phase.ABORTED,host.model().phase());
                b.show();Global.setCombatEngine(null);
                b.bridge.handle(events(h,r.b,BattleTransitionAction.ABORT).get(0));
                assertEquals(CoopBattleTransition.Phase.ABORTED,model(b).phase());
                assertEquals("NATIVE_RETURN",b.bridge.saveHold("",""));
                frame(b.bridge,b.starts.get(0),r.now.get());
                assertEquals("NATIVE_RETURN",b.bridge.saveHold("",""));
                assertTrue(events(r.b,h,BattleTransitionAction.SCENE_READY).isEmpty());
                assertEquals(1,b.starts.size());
                return;
            }
            var be=enter(r,b);
            host.use();Global.setCombatEngine(he);
            var ready=events(r.b,h,BattleTransitionAction.SCENE_READY).get(0);
            if (mode.equals("lateLoss")) {
                h.net.connected.remove(r.a.id());
                host.bridge.observeDelegatedDrop(sid,r.a.id(),r.a.session.peerSessionId(),60001);
                host.bridge.handle(ready);
                r.now.set(61002);host.bridge.onCombatFrame(he,r.now.get());
                assertEquals(CoopBattleTransition.Phase.ABORTED,host.model().phase());
                assertTrue(events(h,r.b,BattleTransitionAction.COMMIT).isEmpty());
                b.show();Global.setCombatEngine(be);b.bridge.handle(events(h,r.b,BattleTransitionAction.ABORT).get(0));
                b.bridge.onCombatFrame(be,r.now.get());
                assertEquals(CoopBattleTransition.Phase.ABORTED,model(b).phase());
                assertEquals("NATIVE_RETURN",b.bridge.saveHold("",""));
                assertEquals(REVIEW,read(r.saved,tx.target,tx.parent).get("phase"));
                System.out.println("F38 lateLoss B native=1 revoke=yes original panel still open; NATIVE_RETURN remains, NOT proof of automatic return");
                return;
            }
            host.bridge.handle(ready);host.bridge.handle(ready);
            assertEquals(CoopBattleTransition.Phase.ACTIVE,host.model().phase());
            assertEquals(Set.of(r.a.id(),r.b.id()),host.model().committedParticipantPlayerIds());
            assertEquals(roster,host.model().committedRound().rewardPlayers());
            var row=read(r.saved,tx.target,tx.parent);
            assertEquals(ENTERED,row.get("phase"));assertEquals(tx.operation,row.get("operation"));
            for(var replica:List.of(a,b)){
                replica.show(); Global.setCombatEngine(replica==a?ae:be);
                var commits=events(h,replica.local,BattleTransitionAction.COMMIT);
                assertEquals(1,commits.size());
                if (replica==b && (mode.equals("missCommit") || mode.equals("renewCommit"))) {
                    // Only B has missed the COMMIT. A has already received it.
                    if (mode.equals("renewCommit")) {
                        host.use();Global.setCombatEngine(he);
                        h.net.connected.remove(r.b.id());
                        host.bridge.observeDelegatedDrop(sid,r.b.id(),r.b.session.peerSessionId(),60001);
                        CoopMultiplayerLifecycle285Test.renew(r,r.b);enable(r,r.b);
                        host.bridge.onCombatFrame(he,r.now.incrementAndGet());
                        host.bridge.handle(ready); // old lease
                        assertEquals(1,events(h,r.b,BattleTransitionAction.COMMIT).size());
                        b.show();Global.setCombatEngine(be);
                        b.bridge.handle(commits.get(0));
                        assertEquals(CoopBattleTransition.Phase.SCENE_READY,model(b).phase());
                    }
                    b.bridge.onCombatFrame(be,r.now.addAndGet(2500));
                    var replies=events(r.b,h,BattleTransitionAction.SCENE_READY);
                    assertEquals(2,replies.size());
                    host.use();Global.setCombatEngine(ae);
                    host.bridge.handle(replies.get(1));
                    assertEquals(1,events(h,r.b,BattleTransitionAction.COMMIT).size());
                    Global.setCombatEngine(he);
                    host.bridge.handle(replies.get(1));host.bridge.handle(replies.get(1));
                    commits=events(h,r.b,BattleTransitionAction.COMMIT);
                    assertEquals(2,commits.size());
                    assertEquals(1,events(h,r.a,BattleTransitionAction.COMMIT).size());
                    assertEquals(1,events(h,r.b,BattleTransitionAction.START).size());
                    assertEquals(1,stage.menu.pursuits());
                    assertEquals(row,read(r.saved,tx.target,tx.parent));
                    b.show();Global.setCombatEngine(be);
                }
                if (mode.equals("oldCommit")) {
                    Global.setCombatEngine(replica==a?be:ae);replica.bridge.handle(commits.get(0));
                    assertEquals(CoopBattleTransition.Phase.SCENE_READY,model(replica).phase());
                    Global.setCombatEngine(replica==a?ae:be);
                }
                replica.bridge.handle(commits.get(commits.size()-1));replica.bridge.handle(commits.get(commits.size()-1));
                assertEquals(CoopBattleTransition.Phase.ACTIVE,model(replica).phase());
                assertEquals(1,replica.starts.size());
            }
            assertTrue(prior.returnedVictory());
            System.out.println("F38 "+mode+" H menu -> A+B READY(menu) -> A START+frame -> H dispatch+frame -> B START+frame -> one effective COMMIT each; original operation ENTERED");
        }
    }
}
