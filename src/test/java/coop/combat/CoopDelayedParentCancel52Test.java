package coop.combat;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.*;
import coop.net.CoopMessages;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopFreshPursuitInvitation297Test.*;
import static coop.combat.CoopBattleTransition.Action.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static org.junit.jupiter.api.Assertions.*;

class CoopDelayedParentCancel52Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    @BeforeEach void setup(){settings.setup();}
    @AfterEach void reset(){settings.reset();}
    @ParameterizedTest @ValueSource(ints={2,3})
    void delayedParentWireAfterRenewedCommitCannotReachTheChild(int count)throws Exception{
        try(var r=new Rig(count);var host=new Host(r,count);var guest=CoopD11BQPursuitTest.fresh(r.a,r)){
            var stage=host.stage("b290");
            String sid=r.h.session.sessionId(),a=r.a.id(),b=r.b.id(),h=r.h.id();
            var seats=count==2?Set.of(a):Set.of(a,b);
            host.sealPrior(stage,a,count==2?Set.of(h,a):Set.of(h,a,b));
            var prior=host.model();String first=prior.battleId();
            coop.career.CoopEncounterRounds.seal(r.saved,first,"",a,h,prior.committedRound().rewardPlayers(),List.of("b290"));
            var continuation=(CoopEncounterContinuation)call(host.bridge,"continuation",new Class<?>[0]);
            var client=(CoopEncounterContinuation)call(guest,"continuation",new Class<?>[0]);
            assertTrue(continuation.offerCopy(stage.dialog,a));
            var firstOffer=r.h.net.wire.get(0).m();
            guest.handle(firstOffer);
            call(client,"queueSelection",new Class<?>[]{OptionId.class},OptionId.PURSUE);
            client.tick(null);
            var choice=r.a.net.wire.get(0).m();
            assertEquals("SELECT",CoopMessages.payload(choice).requiredString("action"));
            host.bridge.handle(choice);
            var cancellation=r.h.net.wire.stream().map(Wire::m)
                    .filter(m->m.type()==CoopMessages.Type.ENCOUNTER_CONTINUATION
                        &&"CANCEL".equals(CoopMessages.payload(m).requiredString("action"))).findFirst().orElseThrow();
            assertEquals("DISPATCHED",CoopMessages.payload(cancellation).requiredString("choices"));
            assertEquals(CoopMessages.payload(firstOffer).requiredString("token"),CoopMessages.payload(cancellation).requiredString("token"));
            var tx=(CoopHostedTransfer)get(host.bridge,"hostedTransfer");assertNotNull(tx);
            var model=host.model();
            var old=CoopD11BQPursuitTest.round(sid,first,h,a,true);
            set(guest,"sharedBattleTransition",old);
            ((List<String>)get(guest,"sharedTransitionNpcFleetIds")).add("b290");
            guest.handle(host.offered(r.a));
            var local=(CoopBattleTransition)get(guest,"sharedBattleTransition");
            assertNotSame(old,local);assertEquals(tx.child,local.battleId());
            for(var id:seats)assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,model,ACCEPT,id,"",2));
            assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,model,START,h,"",3));
            assertTrue(local.apply(START,h,"",3));
            for(var id:seats)assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,model,SCENE_READY,id,"",4));
            assertTrue(local.apply(SCENE_READY,a,"",4));
            var before=CoopPursuitOrders.read(r.saved,"b290",first);
            var lease=r.a.session.peerSessionId();
            tx.drop(sid,a,lease,60005);r.h.net.connected.remove(a);
            assertFalse(tx.apply(r.h.session,r.h.net::isPeerConnected,model,COMMIT,h,"",5));
            r.now.set(4715L);
            assertNotEquals(lease,CoopMultiplayerLifecycle285Test.renew(r,r.a));
            assertFalse(tx.apply(r.h.session,r.h.net::isPeerConnected,model,COMMIT,h,"",4715));
            assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,model,SCENE_READY,a,"",4716));
            assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,model,COMMIT,h,"",4717));
            assertTrue(local.apply(COMMIT,h,"",4717));
            var entered=CoopPursuitOrders.read(r.saved,"b290",first);
            assertEquals(CoopPursuitOrders.ENTERED,entered.get("phase"));
            assertEquals(before.get("operation"),entered.get("operation"));
            r.now.set(4800);var current=r.a.session.peerSessionId();
            assertNotEquals(current,CoopMultiplayerLifecycle285Test.renew(r,r.a));
            for(int i=0;i<2;i++){
                guest.handle(cancellation);
                guest.handle(CoopInvitationLifecycle293Test.message(r,prior,r.h,CoopMessages.BattleTransitionAction.ABORT,"retired parent"));
                host.bridge.handle(choice);
                assertSame(local,get(guest,"sharedBattleTransition"));
                assertEquals(CoopBattleTransition.Phase.ACTIVE,local.phase());
                assertEquals(CoopBattleTransition.Phase.ACTIVE,model.phase());
                assertEquals(seats,model.committedParticipantPlayerIds());
                assertEquals(entered,CoopPursuitOrders.read(r.saved,"b290",first));assertTrue(CoopPursuitOrders.blocked(r.saved,"b290"));
            }
            assertFalse(client.needsOriginalMenu());assertTrue(prior.returnedVictory());
            System.out.println("B1 CANCEL count="+count+" actualWire=DISPATCHED duplicate=2 current=ACTIVE prior=WIN");
        }
    }
}
