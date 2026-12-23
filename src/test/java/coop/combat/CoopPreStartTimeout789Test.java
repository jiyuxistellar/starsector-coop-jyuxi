package coop.combat;

import com.fs.starfarer.api.*;
import coop.net.CoopMessages;
import org.junit.jupiter.api.*;
import static coop.combat.CoopBattleTransition.Action.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static org.junit.jupiter.api.Assertions.*;

/** Reproduce N12 with the real bridge hook. B never received START and has no native scene to return from. */
class CoopPreStartTimeout789Test {
    private final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();
    @BeforeEach void init() { settings.setup(); }
    @AfterEach void cleanup() { settings.reset(); }
    @Test void acceptedOnlyTimeoutBeforeHostCancellationRecoversOnCurrentLease() throws Exception {
        exercise(false,false);
    }
    @Test void cannotInferReturnForStartThatMayStillLaunchAnEngine() throws Exception {
        exercise(true,false);
    }
    @Test void missingCampaignEvidenceCannotCertifyReturn() throws Exception {
        exercise(false,true);
    }
    private void exercise(boolean released,boolean missing) throws Exception {
        try(var room=new Rig(3);var view=new CoopInvitationLifecycle293Test.View(room.b,room)) {
            var id=room.invite();
            room.action(id,room.b,CoopMessages.BattleTransitionAction.ACCEPT);
            room.action(id,room.a,CoopMessages.BattleTransitionAction.START);
            room.b.net.wire.clear();
            room.h.net.wire.clear(); // B did not see the forwarded START
            var bridge=view.bridge;
            view.show();view.showing.set(false);
            var hooks=get(call(bridge,"delegation",new Class<?>[0]),"hooks");
            set(room.b.co,"hooks",hooks);
            set(bridge,"delegated",room.b.co);
            var session=room.h.session.sessionId();
            var transition=new CoopBattleTransition(session,"st1."+id,id,room.a.id(),room.b.id(),1);
            assertTrue(transition.apply(OFFER,room.a.id(),"",1));
            assertTrue(transition.apply(ACCEPT,room.b.id(),"",2));
            if(released) assertTrue(transition.apply(START,room.a.id(),"",3));
            set(bridge,"sharedBattleTransition",transition);
            Global.setSettings(coop.testing.ApiProxies.proxy(SettingsAPI.class,(name,args)->name.equals("getCurrentState")?GameState.CAMPAIGN:null));
            room.h.net.connected.remove(room.a.id());
            room.now.set(2000);room.h.co.tick(null);
            room.now.set(62_100);
            call(bridge,"abortSharedTransition",new Class<?>[]{String.class},"timed out without a native entry");
            assertEquals(CoopBattleTransition.Phase.ABORTED,transition.phase());
            assertEquals("",room.h.co.saveProof(room.b.id(),"cut"));
            room.b.net.wire.clear();
            room.now.set(63_000);room.h.co.tick(null);
            room.now.set(64_000);room.h.co.tick(null);
            if(missing) Global.setSector(null);
            room.deliver(room.h,room.b);
            room.deliver(room.b,room.h);
            if(missing) view.show();
            String proof=room.h.co.saveProof(room.b.id(),"cut");
            if(missing||released){
                assertEquals("",proof);assertTrue(room.h.acknowledgedExits.isEmpty());
                room.now.addAndGet(3000);room.h.co.tick(null);room.deliver(room.h,room.b);room.deliver(room.b,room.h);
                String retry=room.h.co.saveProof(room.b.id(),"retry");
                if(released) assertEquals("",retry,"START remains unsafe on retransmission");
                else assertFalse(room.b.co.needsOriginalScene("retry",retry),"fresh campaign observation after an unavailable UI");
            }else{
                assertEquals(128,proof.length(),"returned before START must still answer the later host challenge");
                assertFalse(room.b.co.needsOriginalScene("cut",proof));
                assertTrue(room.b.co.needsOriginalScene("another",proof));
                CoopMultiplayerLifecycle285Test.renew(room,room.b);
                assertTrue(room.b.co.needsOriginalScene("cut",proof));
                assertEquals("",room.h.co.saveProof(room.b.id(),"new"));
                room.now.addAndGet(3000);room.h.co.tick(null);room.deliver(room.h,room.b);room.deliver(room.b,room.h);
                assertFalse(room.b.co.needsOriginalScene("new",room.h.co.saveProof(room.b.id(),"new")));
            }
            assertEquals(0,room.h.settled);
            assertFalse(room.saved.containsKey("coop.sharedRewardPools.v1"));
        }
    }
}
