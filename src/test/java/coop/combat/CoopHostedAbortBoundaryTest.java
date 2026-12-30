package coop.combat;

import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.CoopMessages;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopFreshPursuitInvitation297Test.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import static org.junit.jupiter.api.Assertions.*;

/** The real wrapper and inbox with simulated RC8 native state. A cancelled child cannot finish
 * a returned parent or spend its unsubmitted option. No pre-commit authority after expiry. */
class CoopHostedAbortBoundaryTest {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    @BeforeEach void setup(){settings.setup();}
    @AfterEach void restore(){settings.reset();}
    private static void send(Host h,End sender,CoopMessages.BattleTransitionAction action) throws Exception {
        var model=h.model();
        h.bridge.handle(CoopMessages.battleTransition(model.sessionId(),sender.net.nextSeq(),h.room.now.get(),
                model.transitionId(),model.battleId(),action,"","enemy","Corvus","b290").withSenderId(sender.id()));
    }
    private static CoopHostedTransfer prepare(Host h,Stage s) throws Exception {
        var r=h.room;
        h.sealPrior(s,r.h.id(),Set.of(r.a.id(),r.b.id(),r.h.id()));
        s.wrapper.optionSelected("追击",OptionId.PURSUE);
        assertTrue(s.wrapper.hasDeferredEngage());
        var tx=(CoopHostedTransfer)get(h.bridge,"hostedTransfer");
        assertNotNull(tx);
        send(h,r.b,ACCEPT);
        return tx;
    }
    @ParameterizedTest @ValueSource(strings={"offer","start","decline","unrelated"})
    void abortOnlyTheUnenteredChild(String cut) throws Exception {
        try(var r=new Rig(3);var h=new Host(r,3)){
            var s=h.stage("b290");var tx=prepare(h,s);
            var before=CoopPursuitOrders.read(r.saved,tx.target,tx.parent);
            if(cut.equals("start"))send(h,r.a,ACCEPT);
            assertEquals(cut.equals("start")?CoopBattleTransition.Phase.STARTING:CoopBattleTransition.Phase.OFFERED,h.model().phase());
            var other=cut.equals("unrelated") ? h.stage("different") : null;
            if(cut.equals("decline"))send(h,r.a,ABORT);
            else {
                r.now.addAndGet(61001);
                call(h.bridge,"expirePendingPreEngageIfNeeded",new Class<?>[]{long.class},r.now.get());
            }
            assertEquals(CoopBattleTransition.Phase.ABORTED,h.model().phase());
            send(h,r.b,SCENE_READY);send(h,r.a,ABORT);
            if(other!=null){
                assertSame(other.dialog,h.current.get());
                assertEquals(0,other.finishCalls);
                assertFalse(other.wrapper.settlementOnly());
                assertTrue(s.wrapper.hasDeferredEngage(),"detached wrapper cannot own the other menu");
                h.current.set(s.dialog);h.currentBattle.set(s.battle);
            }
            s.wrapper.advance(.01f);
            var after=CoopPursuitOrders.read(r.saved,tx.target,tx.parent);
            System.out.println("F38 HOST cut="+cut+" finish="+s.finishCalls+" activeMenu="+(h.current.get()==s.dialog)
                    +" dispatch="+s.menu.pursuits()+" child="+after.get("phase"));
            assertEquals(0,s.finishCalls,"must not neutral-finish the completed parent");
            assertSame(s.dialog,h.current.get());
            s.wrapper.optionSelected("旧追击",OptionId.PURSUE);
            s.wrapper.advance(.01f);
            assertEquals(2,h.offers().size(),"no duplicate child through the old option");
            assertEquals(0,s.menu.pursuits());
            if(other==null){
                assertTrue(s.wrapper.settlementOnly());
                s.wrapper.optionSelected("改作放行",OptionId.LET_THEM_GO);
                s.wrapper.optionSelected("付费切换",OptionId.FORCE_ENGAGE);
                s.wrapper.optionSelected("战后离开",OptionId.LEAVE);
                assertEquals(List.of(OptionId.LEAVE),s.menu.selected,"real native leave remains reachable");
            }
            assertFalse(s.wrapper.hasDeferredEngage());
            assertEquals(CoopPursuitOrders.REVIEW,after.get("phase"));
            for(var key:List.of("owner","operation","parent","result","fees","holder"))
                assertEquals(before.get(key),after.get(key),key);
            assertTrue(CoopPursuitOrders.blocked(r.saved,tx.target));
            assertFalse(h.bridge.needsOriginalSceneForSave());
            assertEquals(Set.of(r.h.id(),r.a.id(),r.b.id()),h.bridge.rewardPlayers(s.dialog));
        }
    }
    @ParameterizedTest @ValueSource(longs={44999,45000,45001})
    void sceneBeforeOrAfterTheDeadlineOnSamePump(long delta)throws Exception{
        try(var r=new Rig(3);var h=new Host(r,3)){
            var s=h.stage("b290");var tx=prepare(h,s);
            send(h,r.a,ACCEPT);
            assertEquals(CoopBattleTransition.Phase.STARTING,h.model().phase());
            r.now.addAndGet(delta);
            assertEquals(delta>=45000,h.model().isTimedOut(r.now.get()));
            send(h,r.a,SCENE_READY);send(h,r.b,SCENE_READY);
            call(h.bridge,"driveSharedTransitionInCombat",new Class<?>[]{long.class},r.now.get());
            System.out.println("F38 HOST delta="+delta+" phase="+h.model().phase());
            assertEquals(delta>=45000?CoopBattleTransition.Phase.ABORTED:CoopBattleTransition.Phase.SCENE_READY,h.model().phase());
            assertFalse(h.model().acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT));
            assertEquals(tx.parent,CoopPursuitOrders.read(r.saved,tx.target,tx.parent).get("holder"));
        }
    }

    @Test void expiredNativeGateCannotOpenWhileTheCampaignPollIsQueued()throws Exception{
        try(var r=new Rig(3);var h=new Host(r,3)){
            var s=h.stage("b290");var tx=prepare(h,s);
            send(h,r.a,ACCEPT);
            r.now.addAndGet(CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS);
            assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED,
                    h.bridge.hostNativeEngageGateState(s.dialog));
            assertEquals(CoopBattleTransition.Phase.ABORTED,h.model().phase());
            s.wrapper.advance(.016f);
            assertEquals(0,s.finishCalls);
            assertEquals(0,s.menu.pursuits());
            assertEquals(CoopPursuitOrders.REVIEW,CoopPursuitOrders.read(r.saved,tx.target,tx.parent).get("phase"));
        }
    }

    @ParameterizedTest @ValueSource(strings={"current","earlyScenes","offer","option","scene","other","paid","paidEarly","paidOther","paidHidden","paidExpired"})
    void inheritedCallbackMustStillIdentifyTheOriginalNativeMenu(String path)throws Exception{
        try(var r=new Rig(3);var h=new Host(r,3)){
            var s=h.stage("b290");
            if(path.equals("offer")){
                h.sealPrior(s,r.h.id(),Set.of(r.a.id(),r.b.id(),r.h.id()));
                s.page.show(OptionId.LEAVE);
                s.wrapper.optionSelected("旧追击",OptionId.PURSUE);
                System.out.println("PARENT CALLBACK stale offers="+h.offers().size()+" calls="+s.menu.pursuits());
                assertTrue(h.offers().isEmpty());
                assertNull(get(h.bridge,"hostedTransfer"));
                assertEquals(0,s.menu.pursuits());
                assertFalse(s.wrapper.hasDeferredEngage());
                return;
            }
            var tx=prepare(h,s);
            send(h,r.a,ACCEPT);
            assertEquals(CoopBattleTransition.Phase.STARTING,h.model().phase());
            if(path.equals("earlyScenes") || path.equals("paidEarly")){
                send(h,r.b,SCENE_READY);send(h,r.a,SCENE_READY);
                assertEquals(CoopBattleTransition.Phase.SCENE_READY,h.model().phase());
            }
            if(path.equals("option"))s.page.show(OptionId.LEAVE);
            Stage changed=null;
            if(path.equals("scene")||path.equals("other")||path.equals("paidOther")||path.equals("paidHidden")){
                changed=new Stage(h,s.targetId,false);
                if(path.equals("scene")){
                    h.current.set(s.dialog);s.context.set(new ReturnedContext(changed.battle));
                }
            }
            var type=com.fs.starfarer.api.campaign.SectorAPI.class;
            com.fs.starfarer.api.Global.setSector(type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),
                    new Class<?>[]{type},(p,m,a)->m.getName().equals("getPlayerStats")
                            ?CoopCombatEngineReplicaTest.api(m.getReturnType(),(n,x)->n.equals("getStoryPoints")?20:null):m.invoke(h.sector,a))));
            if(path.startsWith("paid")){
                var after=new HashMap<>(Map.of("storyPoints","20","credits","0x0.0p0","supplies","0x0.0p0"));
                var before=new HashMap<>(after);before.put("storyPoints","21");
                var op=CoopPursuitOrders.beforeForce(r.saved,tx,r.h.id(),r.now.get(),before);
                assertEquals(tx.operation,op);
                assertTrue(CoopPursuitOrders.afterForce(r.saved,tx,r.h.id(),op,after));
                var calls=new java.util.concurrent.atomic.AtomicInteger();
                var dialog=path.equals("paidOther")?changed.dialog:s.dialog;
                if(path.equals("paidExpired"))r.now.addAndGet(CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS);
                boolean expected=changed==null && !path.equals("paidExpired");
                boolean sent=h.bridge.dispatchForce(dialog,calls::incrementAndGet);
                var row=CoopPursuitOrders.read(r.saved,tx.target,tx.parent);
                System.out.println("PARENT CALLBACK cut="+path+" dispatch="+calls.get()+" phase="+h.model().phase()
                        +" journal="+row.get("phase")+" receipt="+row.get("nativeDispatch"));
                assertEquals(expected,sent);
                assertEquals(expected?1:0,calls.get());
                assertFalse(h.bridge.dispatchForce(dialog,calls::incrementAndGet));
                assertEquals(expected?1:0,calls.get());
                assertEquals(expected?"CONFIRMED_PAID":null,row.get("nativeDispatch"));
                assertEquals(before,row.get("storyBefore"));assertEquals(after,row.get("storyAfter"));
                return;
            }
            s.wrapper.advance(.016f);
            if(path.equals("other")){
                assertEquals(0,s.menu.pursuits());
                assertTrue(s.wrapper.hasDeferredEngage());
                r.now.addAndGet(61001);
                call(h.bridge,"expirePendingPreEngageIfNeeded",new Class<?>[]{long.class},r.now.get());
            }
            var row=CoopPursuitOrders.read(r.saved,tx.target,tx.parent);
            System.out.println("PARENT CALLBACK cut="+path+" dispatch="+s.menu.pursuits()+" phase="+h.model().phase()
                    +" journal="+row.get("phase")+" receipt="+row.get("nativeDispatch"));
            if(changed!=null)assertEquals(0,changed.finishCalls,"cancel cannot finish a replacement battle");
            boolean expected=path.equals("current")||path.equals("earlyScenes");
            assertEquals(expected?1:0,s.menu.pursuits());
            if(expected) {
                assertEquals("CONFIRMED_FREE",row.get("nativeDispatch"));
                assertEquals(path.equals("current")?CoopBattleTransition.Phase.STARTING:CoopBattleTransition.Phase.SCENE_READY,h.model().phase());
                s.wrapper.advance(.016f);
                assertEquals(1,s.menu.pursuits());
            }else{
                assertFalse(row.containsKey("nativeDispatch"));
                assertEquals(CoopPursuitOrders.REVIEW,row.get("phase"));
                assertEquals(CoopBattleTransition.Phase.ABORTED,h.model().phase());
                assertEquals(0,s.finishCalls);
                assertEquals(tx.parent,row.get("holder"));
            }
        }
    }

    @Test void optionRemovedWhileTheOriginalParticipantResumesDoesNotOpenAChild() throws Exception{
        try(var r=new Rig(3);var h=new Host(r,3)){
            var s=h.stage("b290");
            h.sealPrior(s,r.h.id(),Set.of(r.a.id(),r.b.id(),r.h.id()));
            r.h.net.connected.remove(r.b.id());r.h.session.peerRegistry().markReconnecting(r.b.id());
            s.wrapper.optionSelected("追击",OptionId.PURSUE);
            assertTrue(h.offers().isEmpty());
            var tx=(CoopHostedTransfer)get(h.bridge,"hostedTransfer");
            assertNotNull(tx);assertTrue(s.wrapper.hasDeferredEngage());
            s.page.show(OptionId.LEAVE);
            CoopMultiplayerLifecycle285Test.renew(r,r.b);
            s.wrapper.advance(.016f);
            var row=CoopPursuitOrders.read(r.saved,tx.target,tx.parent);
            System.out.println("PARENT CALLBACK resumed menu offers="+h.offers().size()+" parent="+tx.parent+" journal="+row.get("phase"));
            assertTrue(h.offers().isEmpty());
            assertFalse(s.wrapper.hasDeferredEngage());
            assertEquals(0,s.menu.pursuits());assertEquals(0,s.finishCalls);
            assertEquals(tx.parent,h.model().battleId());assertEquals(tx.parent,row.get("holder"));
            assertEquals(CoopPursuitOrders.REVIEW,row.get("phase"));
            assertFalse(row.containsKey("nativeDispatch"));
        }
    }
}
