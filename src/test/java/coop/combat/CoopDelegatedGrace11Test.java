package coop.combat;

import coop.net.CoopNetStartupConfig;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopMultiplayerLifecycle285Test.renew;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import static org.junit.jupiter.api.Assertions.*;

/** G is measured once per seat, including the time after H settles but before A chooses. */
class CoopDelegatedGrace11Test {
    static final String PROPERTY=CoopNetStartupConfig.RECONNECT_GRACE_PROPERTY;
    String old;
    Rig r;
    String first;
    final AtomicInteger releases=new AtomicInteger();

    @BeforeEach void before() {
        old=System.getProperty(PROPERTY);
        System.setProperty(PROPERTY,"2");
        r=new Rig(3);
        r.h.releaseTargets=ignored->releases.incrementAndGet();
        first=r.invite();
        r.active(first);
        r.h.net.wire.clear();
    }
    @AfterEach void after() {
        try { r.close(); } finally {
            if (old==null) System.clearProperty(PROPERTY);
            else System.setProperty(PROPERTY,old);
        }
    }
    void closeFirst() {
        r.action(first,r.a,RETURN_BEGIN);
        r.loss(first);
        r.action(first,r.b,RETURN_READY);
        r.action(first,r.a,RETURN_COMMIT);
        assertEquals(1,r.h.settled);
        r.a.co.localClosed();
        r.b.co.localClosed();
        r.h.net.wire.clear();
    }
    void tick(long at) {
        r.now.set(at);
        r.h.co.tick(null);
        r.deliver(r.h,r.a);
        r.deliver(r.h,r.b);
    }
    void drop(End actor,boolean reconnecting,long t) {
        r.h.net.connected.remove(actor.id());
        if (reconnecting) r.h.session.peerRegistry().markReconnecting(actor.id());
        else r.h.session.peerRegistry().markDisconnected(actor.id());
        tick(t);
    }
    void choose() {
        assertTrue(r.a.co.requestPursuit());
        r.deliver(r.a,r.h);
        r.deliver(r.h,r.a);
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void replicaWindowStartsBeforePursuitSelection(boolean reconnecting) {
        closeFirst();
        drop(r.b,reconnecting,1001);
        tick(3001);
        renew(r,r.b);
        r.action(first,r.b,RETURN_READY);
        choose();
        tick(4001);
        assertNotEquals(first,r.a.co.binding().battleId());
        assertEquals(Set.of(r.a.id()),r.a.co.binding().players());
        assertEquals(1,r.h.settled);
        System.out.println("GRACE11 closed expired B original="+first+" next="+r.a.co.binding().battleId());
    }
    @Test void freshHandshakeWithoutReturnProofCannotStretchOriginalDeadline() {
        closeFirst();
        drop(r.b,true,1001);
        choose();
        renew(r,r.b);
        tick(2001);
        assertEquals(first,r.a.co.binding().battleId());
        tick(3001);
        assertNotEquals(first,r.a.co.binding().battleId());
        assertEquals(Set.of(r.a.id()),r.a.co.binding().players());
        assertEquals(1,r.h.settled);
    }
    @Test void acknowledgementBeforeDeadlineRestoresOnlyThatSeat() {
        closeFirst();
        drop(r.b,true,1001);
        choose();
        String fresh=renew(r,r.b);
        r.now.set(3000);
        r.action(first,r.b,RETURN_READY);
        tick(3000);
        assertNotEquals(first,r.a.co.binding().battleId());
        assertEquals(Set.of(r.a.id(),r.b.id()),r.a.co.binding().players());
        assertEquals(fresh,r.a.co.binding().leases().get(r.b.id()));
        assertEquals(1,r.h.settled);
    }
    @Test void sameTickLateReturnCannotReinstateExpiredReplica() {
        closeFirst();
        drop(r.b,true,1001);
        choose();
        renew(r,r.b);
        r.now.set(3001);
        r.action(first,r.b,RETURN_READY);
        tick(3001);
        assertNotEquals(first,r.a.co.binding().battleId());
        assertEquals(Set.of(r.a.id()),r.a.co.binding().players());
        assertEquals(1,r.h.settled);
    }
    @Test void zeroGraceAtClockOriginReleasesExactlyOnce() {
        System.setProperty(PROPERTY,"0");
        closeFirst();
        drop(r.a,true,0);
        assertEquals(1,releases.get());
        tick(1000);
        assertEquals(1,releases.get());
        assertEquals(1,r.h.settled);
    }
    @Test void disconnectedRegistryStateStillHasGraceBeforeTheBoundary() {
        drop(r.a,false,1001);
        assertEquals(0,releases.get());
        renew(r,r.a);
        tick(2001);
        assertEquals(0,releases.get());
        assertTrue(r.h.co.engaged(r.a.id()));
        assertFalse(r.b.co.faulted());
        assertEquals(r.a.id(),r.b.co.binding().authority());
        assertEquals(0,r.h.settled);
    }
    @Test void lostSocketAloneCannotReopenUnrotatedAuthorityLease() {
        closeFirst();
        r.h.net.connected.remove(r.a.id());
        tick(1001);
        r.h.net.connected.add(r.a.id());
        tick(2001);
        tick(3001);
        assertEquals(1,releases.get());
        assertEquals(1,r.h.settled);
        assertFalse(r.h.co.engaged(r.a.id()));
    }
    @Test void expiryAfterChoiceBeforeNextCommitNeverPromotesB() {
        closeFirst();
        choose();
        drop(r.a,true,1001);
        assertEquals(0,releases.get());
        renew(r,r.a);
        tick(3001);
        assertEquals(1,releases.get());
        assertEquals(1,r.h.settled);
        assertEquals(first,r.b.co.binding().battleId());
        assertEquals(r.a.id(),r.b.co.binding().authority());
    }

    private Object proof(String field) {
        return ((Map<?,?>) r.saved.get("coop.delegatedBattleJournal.v1")).get(first+":"+field);
    }
    private void edge(End e, long until) {
        r.h.co.observeDrop(r.h.session.sessionId(),e.id(),e.session.peerSessionId(),until);
    }
    @Test void duplicateEdgeBetweenPollsCannotExtendOrReviveB() {
        closeFirst();
        edge(r.b, 2005);
        edge(r.b, 3900);
        renew(r,r.b);
        r.now.set(2005);
        r.action(first,r.b,RETURN_READY);
        choose();
        tick(2006);
        assertEquals(Set.of(r.a.id()),r.a.co.binding().players());
        assertEquals("1",proof("expiredPursuitSeat:"+r.b.id()));
        assertEquals("WIN",proof("outcome"));
        assertNotNull(proof("loss:"+r.b.id()));
        assertEquals(1,r.h.settled);
    }
    @Test void timelyProofBeforeNextPollRearmsOnlyAfterActualRenewal() {
        closeFirst();
        String stale=r.b.session.peerSessionId();
        edge(r.b,2005);
        renew(r,r.b);
        r.now.set(2004);
        r.action(first,r.b,RETURN_READY);
        r.h.co.observeDrop(r.h.session.sessionId(),r.b.id(),stale,2005);
        r.h.co.observeDrop("wrong-session",r.a.id(),r.a.session.peerSessionId(),2005);
        tick(2200);
        choose();
        tick(3201);
        assertEquals(Set.of(r.a.id(),r.b.id()),r.a.co.binding().players());
        assertEquals(1,r.h.settled);
    }
    @Test void missingAuthorityBlocksFinalLossEvenBeforePoll() {
        edge(r.a,2005);
        assertThrows(IllegalArgumentException.class,()->r.loss(first));
        assertNull(proof("loss:"+r.b.id()));
        assertEquals(0,r.h.settled);
    }
    @Test void committedFaultMustReserveTheFleetEvenWhenTheLiveEngineHasBeenReleased() {
        drop(r.a,true,1001);
        tick(3001);
        assertEquals(1,releases.get());
        assertEquals(0,r.h.settled);
        assertTrue(r.h.co.conflictsWithDelegation("npc",Set.of()),
                "N15 H direct re-entry cannot skip an unresolved delegated target");
        assertTrue(r.h.co.conflictsWithDelegation("unrelated",Set.of(r.b.id())));
        assertFalse(r.h.co.conflictsWithDelegation("unrelated",Set.of("not-committed")));
        renew(r,r.a);
        assertTrue(r.h.co.conflictsWithDelegation("npc",Set.of(r.a.id())));
        assertThrows(IllegalArgumentException.class,()->r.loss(first));
        assertEquals(0,r.h.settled);
        assertEquals(1,releases.get());
    }
    @Test void settledFaultFreeRosterMayLeaveForAnotherTarget() {
        closeFirst();
        drop(r.a,true,1001);
        tick(3001);
        assertEquals(1,releases.get());
        assertEquals(1,r.h.settled);
        assertFalse(r.h.co.conflictsWithDelegation("unrelated",Set.of(r.b.id())));
        renew(r,r.a);
        assertTrue(r.h.co.offer("other",r.b.id(),3,"enemy","Corvus"));
    }
    @Test void activeAuthorityExpiryCannotInventAResultOrPromoteReplica() {
        drop(r.a,true,1001);
        assertFalse(r.b.co.faulted());
        tick(3001);
        assertTrue(r.b.co.faulted());
        assertNull(proof("outcome"));
        assertEquals(0,r.h.settled);
        renew(r,r.a);
        assertThrows(IllegalArgumentException.class,()->r.loss(first));
        assertEquals(1,releases.get());
    }
    @Test void submittedChoiceSurvivesExpiryWithoutSecondSettlement() {
        closeFirst();
        choose();
        assertEquals("npc",proof("selectedPursuitTarget"));
        edge(r.a,2005);
        tick(2005);
        assertEquals("AFTER_CHOICE",proof("pursuitClosed"));
        assertEquals("npc",proof("selectedPursuitTarget"));
        assertEquals("READY",proof("settlement"));
        assertEquals("WIN",proof("outcome"));
        assertNull(proof("preparedPursuitRound"));
        assertEquals(1,r.h.settled);
        assertEquals(1,releases.get());
    }
}
