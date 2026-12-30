package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.combat.CoopBattleTransition.Action.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopFreshPursuitInvitation297Test.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static coop.combat.CoopCombatLeaseRuntime285Test.deployment;
import static org.junit.jupiter.api.Assertions.*;

class CoopOrderFence53Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    CombatEngineAPI before;
    @BeforeEach void setup(){before=Global.getCombatEngine();settings.setup();}
    @AfterEach void restore(){Global.setCombatEngine(before);settings.reset();}
    static void poll(Host h,long now)throws Exception {
        h.room.now.set(now);
        call(h.bridge,"checkHostedTransfer",new Class<?>[]{long.class},now);
    }
    @ParameterizedTest @CsvSource({"collision,false","collision,true","damaged,false","damaged,true"})
    void lostOrderCannotDetachItsGateOrCloseTheParent(String fault,boolean begun)throws Exception{
        journalCut(fault,begun,false);
    }
    @ParameterizedTest @CsvSource({"collision,false","missing,true","damaged,true"})
    void noDiscardAfterSessionEnd(String fault,boolean begun)throws Exception{
        journalCut(fault,begun,true);
    }
    void journalCut(String fault,boolean begun,boolean detach)throws Exception{
        try(var r=new Rig(3);var h=new Host(r,3)){
            var stage=h.stage("b290");
            var players=Set.of(r.h.id(),r.a.id(),r.b.id());
            h.sealPrior(stage,r.h.id(),players);
            stage.wrapper.optionSelected("pursuit",OptionId.PURSUE);
            assertTrue(stage.wrapper.hasDeferredEngage());
            var tx=(CoopHostedTransfer)get(h.bridge,"hostedTransfer");
            assertNotNull(tx);
            if(begun){
                for(var g:List.of(r.b,r.a))
                    assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,h.model(),ACCEPT,g.id(),"",2));
                assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,h.model(),START,r.h.id(),"",3));
                assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,h.model(),SCENE_READY,r.b.id(),"",4));
            }
            var original=CoopPursuitOrders.orders(r.saved);
            var swapped=new LinkedHashMap<String,Object>();
            assertTrue(CoopPursuitOrders.select(swapped,tx.session,tx.parent,tx.owner,tx.target,tx.child,tx.revision,players,1,"HOSTED"));
            var other=CoopPursuitOrders.orders(swapped);
            if(fault.equals("damaged"))other.replaceAll((k,v)->v.substring(0,v.length()-2));
            if(fault.equals("missing"))other.clear();
            assertNotEquals(original,other);
            r.saved.put(CoopPursuitOrders.KEY,other);
            var copy=Map.copyOf(other);
            var repairs=new AtomicInteger();tx.parentRepairs=repairs::incrementAndGet;
            r.h.net.wire.clear();
            poll(h,10);
            System.out.println("ORDER "+fault+" begun="+begun+" phase="+h.model().phase()+" gated="+(get(h.bridge,"hostedTransfer")==tx));
            assertEquals(CoopBattleTransition.Phase.ABORTED,h.model().phase());
            assertSame(tx,get(h.bridge,"hostedTransfer"));assertFalse(h.bridge.saveHold("","").isBlank());
            assertTrue(r.h.net.wire.stream().anyMatch(w->w.m().type()==coop.net.CoopMessages.Type.BATTLE_TRANSITION
                    &&coop.net.CoopMessages.parseBattleTransition(w.m()).action()==coop.net.CoopMessages.BattleTransitionAction.ABORT));
            poll(h,11);
            assertEquals(copy,other);assertEquals(0,repairs.get());
            assertEquals(0,stage.finishCalls);assertFalse(stage.wrapper.settlementOnly());
            assertTrue(h.model().committedParticipantPlayerIds().isEmpty());
            if(detach){
                r.h.session.onChannelDisconnected();h.bridge.tickCampaign(h.sector,false,12);
                assertTrue(h.bridge.needsOriginalSceneForSave(),"original transfer not yet recovered");
                assertEquals(copy,other);assertEquals(0,repairs.get());
                var clone=new LinkedHashMap<>(r.saved);
                clone.put(CoopPursuitOrders.KEY,new LinkedHashMap<>(original));
                var cold=api(com.fs.starfarer.api.campaign.SectorAPI.class,
                        (name,a)->name.equals("getPersistentData")?clone:null);
                assertFalse(tx.ownsCampaign(cold));
                Global.setSector(cold);
                try { assertFalse(tx.finishRevocation()); }
                finally { h.use(); }
                assertEquals(original,CoopPursuitOrders.orders(clone));assertEquals(0,repairs.get());
            }
            // Return the exact sealed bytes. This is storage recovery, not synthesizing a result.
            r.saved.put(CoopPursuitOrders.KEY,original);
            if(detach){h.bridge.tickCampaign(h.sector,false,1013);h.bridge.tickCampaign(h.sector,false,2014);}
            else {poll(h,12);poll(h,13);}
            assertNull(get(h.bridge,"hostedTransfer"));assertEquals(1,repairs.get());
            var row=CoopPursuitOrders.read(r.saved,tx.target,tx.parent);
            assertTrue(tx.sameOrder(row));assertEquals(CoopPursuitOrders.REVIEW,row.get("phase"));
            assertEquals(0,stage.finishCalls);
            assertEquals(!detach,stage.wrapper.settlementOnly());
            if(detach)assertFalse(h.bridge.needsOriginalSceneForSave());
        }
    }
}
