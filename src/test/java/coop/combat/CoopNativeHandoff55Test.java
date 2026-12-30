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
 * victory, transport and engine/campaign are fixtures. */
@org.junit.jupiter.api.parallel.ResourceLock("java.lang.System.properties")
class CoopNativeHandoff55Test {
    private final CoopAcceptedNativeEntry292Test setup=new CoopAcceptedNativeEntry292Test();
    private final String old=System.getProperty("coop.remoteBattlePrepare");
    private CombatEngineAPI engine;
    @BeforeEach void init(){
        engine=Global.getCombatEngine(); Global.setCombatEngine(null);setup.setup();
        System.clearProperty("coop.remoteBattlePrepare");
    }
    @AfterEach void done(){
        Global.setCombatEngine(engine); setup.restore();
        if(old==null) System.clearProperty("coop.remoteBattlePrepare");else System.setProperty("coop.remoteBattlePrepare",old);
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
    static void start(Rig r,NativeUI ui) throws Exception {
        Global.setCombatEngine(null);ui.show();
        var start=events(r.h,ui.local,BattleTransitionAction.START);
        assertEquals(1,start.size());
        var m=start.get(0);
        ui.bridge.handle(m);ui.bridge.handle(m);
        assertEquals(CoopBattleTransition.Phase.STARTING,model(ui).phase());
        ui.wrapper.advance(.01f);ui.wrapper.advance(.01f);
        if(ui.options.containsKey(OptionId.CONTINUE_INTO_BATTLE))ui.wrapper.optionSelected("Continue",OptionId.CONTINUE_INTO_BATTLE);
        assertEquals(1,ui.starts.size());
        assertSame(ui.own,ui.starts.get(0).getPlayerFleet());
        assertSame(ui.enemy,ui.starts.get(0).getOtherFleet());
        assertTrue(events(ui.local,r.h,BattleTransitionAction.SCENE_READY).isEmpty());
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"held","hidden","other","current","ready","commit","receipt","expiredReceipt"})
    void originalDialogCrossesPublicationGap(String mode)throws Exception{
        boolean useD=System.getProperty("coop.test.nexConfig")!=null;
        if(useD) call(setup,"installNexVersion",new Class<?>[]{String.class},"0.12.2d");
        try(var r=new Rig(3);var host=new Host(r,3);var a=new NativeUI(r,r.a,false,null,useD);var b=new NativeUI(r,r.b,false,null,useD)){
            System.out.println("F38 "+mode+" guest FID="+a.nativeDialog.getClass().getName());
            var h=r.h; String sid=h.session.sessionId();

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
            prepare(r,host,a,tx);
            assertEquals(CoopBattleTransition.Phase.STARTING,host.model().phase());
            if (!mode.equals("held")) {
                start(r,b);
                assertTrue(b.wrapper.hasRequestedNativeBattleEntry());
                if(mode.equals("hidden"))b.activeDialog=null;
                if(mode.equals("other"))b.activeDialog=a.dialog;
            } else {
                b.show();
                b.bridge.handle(events(h,r.b,BattleTransitionAction.START).get(0));
                assertEquals(0,b.starts.size());
            }
            if (mode.equals("receipt") || mode.equals("expiredReceipt")) {
                var bEngine=frame(b.bridge,b.starts.get(0),r.now.get());
                start(r,a);
                var aEngine=frame(a.bridge,a.starts.get(0),r.now.get());
                host.use();Global.setCombatEngine(null);
                var stats=api(com.fs.starfarer.api.characters.MutableCharacterStatsAPI.class,(n,x)->n.equals("getStoryPoints")?20:null);
                Global.setSector((SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                        new Class<?>[]{SectorAPI.class},(p,m,x)->m.getName().equals("getPlayerStats")?stats:m.invoke(host.sector,x)));
                stage.wrapper.advance(.01f);
                assertEquals(1,stage.menu.pursuits());
                var he=frame(host.bridge,new BattleCreationContext(host.player,FleetGoal.ATTACK,stage.target,FleetGoal.ESCAPE),r.now.get());
                host.bridge.handle(events(r.a,h,BattleTransitionAction.SCENE_READY).get(0));
                host.bridge.handle(events(r.b,h,BattleTransitionAction.SCENE_READY).get(0));
                assertEquals(CoopBattleTransition.Phase.ACTIVE,host.model().phase());
                assertEquals(1,events(h,r.b,BattleTransitionAction.COMMIT).size());
                var row=read(r.saved,tx.target,tx.parent);
                assertEquals(ENTERED,row.get("phase"));
                a.show();Global.setCombatEngine(aEngine);
                a.bridge.handle(events(h,r.a,BattleTransitionAction.COMMIT).get(0));
                assertEquals(CoopBattleTransition.Phase.ACTIVE,model(a).phase());
                b.show();Global.setCombatEngine(bEngine);
                b.bridge.onCombatFrame(bEngine,r.now.addAndGet(2500));
                var reply=events(r.b,h,BattleTransitionAction.SCENE_READY).get(1);
                host.use();Global.setCombatEngine(aEngine);
                host.bridge.handle(reply);
                assertEquals(1,events(h,r.b,BattleTransitionAction.COMMIT).size());
                Global.setCombatEngine(he);
                boolean expired=mode.equals("expiredReceipt");
                if (expired) {
                    h.net.connected.remove(r.b.id());
                    host.bridge.observeDelegatedDrop(sid,r.b.id(),r.b.session.peerSessionId(),60001);
                    r.now.set(61002);host.bridge.onCombatFrame(he,r.now.get());
                    assertFalse(host.model().isParticipant(r.b.id()));
                    h.net.connected.add(r.b.id());
                }
                host.bridge.handle(reply);host.bridge.handle(reply);
                var sent=events(h,r.b,BattleTransitionAction.COMMIT);
                assertEquals(expired?1:2,sent.size());
                assertEquals(1,events(h,r.a,BattleTransitionAction.COMMIT).size());
                assertEquals(1,events(h,r.b,BattleTransitionAction.START).size());
                assertEquals(1,stage.menu.pursuits());
                assertEquals(row,read(r.saved,tx.target,tx.parent));
                if(!expired) {
                    b.show();Global.setCombatEngine(bEngine);
                    assertEquals(sent.get(0).payloadJson(),sent.get(1).payloadJson());
                    b.bridge.handle(sent.get(1));b.bridge.handle(sent.get(1));
                    assertEquals(CoopBattleTransition.Phase.ACTIVE,model(b).phase());
                }
                return;
            }
            if (mode.equals("ready") || mode.equals("commit")) {
                var engine=frame(b.bridge,b.starts.get(0),r.now.get());
                assertEquals(1,events(r.b,h,BattleTransitionAction.SCENE_READY).size());
                var scene=model(b);
                var commit=CoopMessages.battleTransition(sid,h.net.nextSeq(),r.now.get(),scene.transitionId(),
                        scene.battleId(),BattleTransitionAction.COMMIT,"host frame","Patrol","corvus","npc").withSenderId(h.id());
                Global.setCombatEngine(null);
                if (mode.equals("ready")) {
                    b.bridge.resumePursuitEntry();
                    assertEquals(1,events(r.b,h,BattleTransitionAction.SCENE_READY).size());
                    Global.setCombatEngine(engine);
                    b.bridge.resumePursuitEntry();
                    assertEquals(2,events(r.b,h,BattleTransitionAction.SCENE_READY).size());
                } else {
                    b.bridge.handle(commit);
                    assertEquals(CoopBattleTransition.Phase.SCENE_READY,scene.phase());
                    Global.setCombatEngine(engine);
                    b.bridge.handle(commit);
                    assertEquals(CoopBattleTransition.Phase.ACTIVE,scene.phase());
                }
                assertEquals(1,b.starts.size());return;
            }
            host.use();Global.setCombatEngine(null);
            h.net.connected.remove(r.a.id());
            host.bridge.observeDelegatedDrop(sid,r.a.id(),r.a.session.peerSessionId(),60001);
            r.now.set(61002);call(host.bridge,"expirePendingPreEngageIfNeeded",new Class<?>[]{long.class},r.now.get());
            assertEquals(CoopBattleTransition.Phase.ABORTED,host.model().phase());
            b.show();Global.setCombatEngine(null);
            b.bridge.handle(events(h,r.b,BattleTransitionAction.ABORT).get(0));
            assertEquals(CoopBattleTransition.Phase.ABORTED,model(b).phase());
            if (mode.equals("held")) {
                assertNotEquals("NATIVE_RETURN",b.bridge.saveHold("",""));
                b.wrapper.advance(.01f);assertEquals(0,b.starts.size());return;
            }
            assertEquals("NATIVE_RETURN",b.bridge.saveHold("",""));
            assertSame(b.dialog,get(get(b.bridge,"cancelledDelegatedScene"),"dialog"));
            frame(b.bridge,b.starts.get(0),r.now.get());
            assertEquals("NATIVE_RETURN",b.bridge.saveHold("",""));
            assertTrue(events(r.b,h,BattleTransitionAction.SCENE_READY).isEmpty());
            assertEquals(1,b.starts.size());
        }
    }
}
