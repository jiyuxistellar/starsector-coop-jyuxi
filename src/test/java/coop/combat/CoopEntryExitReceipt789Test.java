package coop.combat;

import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import static org.junit.jupiter.api.Assertions.*;

/** N12/F12. Only the original replica, back on the map, may certify its own cancelled entry. */
class CoopEntryExitReceipt789Test {
    private static String enter(Rig r) {
        var id=r.invite();
        r.action(id,r.b,ACCEPT);
        r.action(id,r.a,START);
        r.deliver(r.h,r.b);
        return id;
    }
    private static void expire(Rig r) {
        r.h.net.connected.remove(r.a.id());
        r.now.set(2000); r.h.co.tick(null);
        r.now.set(61999); r.h.co.tick(null);
        assertTrue(cancellations(r).isEmpty());
        assertEquals("",r.h.co.saveProof(r.b.id(),"first"));
        r.now.set(63000); r.h.co.tick(null);
        r.now.set(64000); r.h.co.tick(null);
        r.deliver(r.h,r.b);
        assertTrue(r.b.co.faulted());
        r.b.co.localClosed(); // transition stopped; dialog callback not yet received
    }
    @Test void noReceiptForLiveEntryWrongOwnerOrMissingNativeReturn() {
        try (var r=new Rig()) {
            String battle=enter(r);
            r.b.co.cancelledSceneReturned(battle); r.deliver(r.b,r.h);
            assertTrue(r.h.acknowledgedExits.isEmpty());
            expire(r);
            r.b.co.cancelledSceneReturned(battle+".old"); r.deliver(r.b,r.h);
            r.a.co.cancelledSceneReturned(battle); r.deliver(r.a,r.h);
            assertTrue(r.h.acknowledgedExits.isEmpty());
            assertEquals("",r.h.co.saveProof(r.b.id(),"first"));
            assertTrue(r.b.co.needsOriginalScene("first",""));
            assertEquals(0,r.h.settled);
        }
    }
    @Test void localSceneEndCanSealOnlyThisUncommittedReplicaAndCut() {
        try (var r=new Rig()) {
            var battle=enter(r); expire(r);
            r.b.co.cancelledSceneReturned(battle);r.deliver(r.b,r.h);
            var proof=r.h.co.saveProof(r.b.id(),"first");
            assertEquals(128,proof.length(),"host must receive the actual scene exit");
            assertTrue(r.b.co.needsOriginalScene("other-cut",proof));
            assertFalse(r.b.co.needsOriginalScene("first",proof));
            assertEquals("",r.h.co.saveProof(r.a.id(),"first"));
            assertEquals("",r.h.co.saveProof(r.c.id(),"first"));
            assertEquals(0,r.h.settled);
            assertTrue(r.b.co.faulted());
        }
    }
    @Test void lostExitAckAndRotatedLeaseRequireAnotherCurrentReceipt() {
        try (var r=new Rig()) {
            var battle=enter(r); expire(r);
            r.b.co.cancelledSceneReturned(battle);
            var old=r.b.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.DELEGATED_BATTLE
                    && "WITHDRAW_ACK".equals(CoopMessages.payload(w.m()).requiredString("action"))).findFirst().orElseThrow();
            r.b.net.wire.clear();
            r.now.addAndGet(2100); r.h.co.tick(null);
            assertEquals(1,cancellations(r).size(),"lost before reconnect");
            r.deliver(r.h,r.b);
            var fresh=CoopMultiplayerLifecycle285Test.renew(r,r.b);
            r.h.co.handle(old.m());
            assertTrue(r.h.acknowledgedExits.isEmpty());
            assertEquals("",r.h.co.saveProof(r.b.id(),"new"));
            r.now.addAndGet(1001); r.h.co.tick(null);
            assertEquals(1,cancellations(r).size());
            assertEquals(fresh,CoopMessages.payload(cancellations(r).get(0).m()).requiredString("lease"));
            r.deliver(r.h,r.b);
            r.b.co.cancelledSceneReturned(battle);r.b.co.cancelledSceneReturned(battle);
            r.deliver(r.b,r.h);
            r.h.co.handle(old.m());
            assertEquals(1,r.h.acknowledgedExits.size());
            String proof=r.h.co.saveProof(r.b.id(),"new");
            assertFalse(r.b.co.needsOriginalScene("new",proof));
            r.now.addAndGet(3000);r.h.co.tick(null);
            assertTrue(cancellations(r).isEmpty());assertEquals(0,r.h.settled);
            CoopMultiplayerLifecycle285Test.renew(r,r.b);
            assertEquals("",r.h.co.saveProof(r.b.id(),"new"));
            assertTrue(r.b.co.needsOriginalScene("new",proof));
        }
    }
    @Test void acceptedOnlyAlsoWaitsForNativeExitOnTheNewLease() {
        try (var r=new Rig()) {
            var battle=r.invite();
            r.action(battle,r.b,ACCEPT);
            expire(r);
            CoopMultiplayerLifecycle285Test.renew(r,r.b);
            r.b.co.cancelledSceneReturned(battle);r.deliver(r.b,r.h);
            assertTrue(r.h.acknowledgedExits.isEmpty(),"no cancellation issued for this lease yet");
            assertEquals("",r.h.co.saveProof(r.b.id(),"test"));
            r.now.addAndGet(1100);r.h.co.tick(null);r.deliver(r.h,r.b);
            r.b.co.cancelledSceneReturned(battle);r.deliver(r.b,r.h);
            var proof=r.h.co.saveProof(r.b.id(),"test");
            assertEquals(128,proof.length());
            assertFalse(r.b.co.needsOriginalScene("test",proof));
            assertTrue(r.b.co.needsOriginalScene("test",proof.substring(64)));
            assertEquals(0,r.h.settled);
        }
    }
    @Test void noNeutralProofAfterReturnStartedOrForAuthority() {
        try (var r=new Rig()) {
            var id=r.invite(); r.active(id);
            r.action(id,r.a,RETURN_BEGIN);
            r.h.net.connected.remove(r.a.id());
            r.now.set(2000);r.h.co.tick(null);r.now.set(63_000);r.h.co.tick(null);
            r.b.co.localClosed();r.b.co.cancelledSceneReturned(id);r.deliver(r.b,r.h);
            assertTrue(r.h.acknowledgedExits.isEmpty());
            assertEquals("",r.h.co.saveProof(r.b.id(),"cut"));
            assertEquals("",r.h.co.saveProof(r.a.id(),"cut"));
            assertTrue(r.b.co.needsOriginalScene("cut",""));
        }
    }

    @Test void exhaustedExitRetriesRequireFreshConfirmationAndRemainBounded() throws Exception {
        try(var r=new Rig();var host=CoopD11BQPursuitTest.fresh(r.h,r)) {
            var id=enter(r); expire(r);
            set(host,"delegated",r.h.co);
            r.b.co.cancelledSceneReturned(id);r.b.net.wire.clear(); // first ACK lost
            int sent=0;
            for(int i=0;i<40;i++){
                r.now.addAndGet(2100);r.h.co.tick(null);
                sent+=cancellations(r).size();
                r.deliver(r.h,r.b);
                r.b.co.cancelledSceneReturned(id);r.b.net.wire.clear();
            }
            assertTrue(sent>0&&sent<=32);
            r.now.addAndGet(3100);r.h.co.tick(null);
            assertTrue(cancellations(r).isEmpty(),"background retransmission remains bounded");
            assertEquals("",r.h.co.saveProof(r.b.id(),"one"));
            host.verifyHostedSave(r.saved,r.now.get());
            host.verifyHostedSave(r.saved,r.now.get());
            assertEquals(1,cancellations(r).size(),"one new challenge on explicit save, no flood");
            assertEquals("",r.h.co.saveProof(r.b.id(),"two"),"a challenge is not an ACK");
            r.deliver(r.h,r.b);
            r.b.co.cancelledSceneReturned(id);r.deliver(r.b,r.h);
            String proof=r.h.co.saveProof(r.b.id(),"two");
            assertEquals(128,proof.length());
            assertFalse(r.b.co.needsOriginalScene("two",proof));
            assertTrue(r.b.co.needsOriginalScene("one",proof));
            assertEquals(0,r.h.settled);
            r.now.addAndGet(3000);host.verifyHostedSave(r.saved,r.now.get());
            assertTrue(cancellations(r).isEmpty());
        }
    }
}
