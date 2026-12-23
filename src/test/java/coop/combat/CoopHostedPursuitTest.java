package coop.combat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.CoopMessages;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopD11BFContinuationTest.choice;
import static org.junit.jupiter.api.Assertions.*;

class CoopHostedPursuitTest {
    CoopDelegatedBattleCoordinatorTest.Rig r;
    CoopD11BFContinuationTest.UI ui;
    CoopEncounterContinuation c;
    String owner,lease,token;
    String round="round-A-1";

    @BeforeEach void start() {
        r=new CoopDelegatedBattleCoordinatorTest.Rig(3);
        ui=new CoopD11BFContinuationTest.UI();
        ui.wrapper.attachExisting(ui.dialog);
        c=new CoopEncounterContinuation(r.h.net,r.h.session);
        c.settlementRound(d->round);
        owner=r.a.id();
        lease=currentLease();
    }
    @AfterEach void close(){ r.close(); }
    String currentLease(){return r.h.session.peerRegistry().find(owner).orElseThrow().peerSessionId();}
    String next(){
        var reply=r.h.net.wire.remove(0).m();
        var payload=CoopMessages.payload(reply);
        assertEquals("OFFER",payload.requiredString("action"));
        return payload.requiredString("token");
    }
    void offer(long grace) {
        c.hostClock(r.now::get,grace);
        assertTrue(c.offerCopy(ui.dialog,owner));
        token=next();
    }
    void drop(boolean reconnecting) {
        r.h.net.connected.remove(owner);
        if (reconnecting) r.h.session.peerRegistry().markReconnecting(owner);
        else r.h.session.peerRegistry().markDisconnected(owner);
        c.tick(null);
    }
    void recover() {
        CoopMultiplayerLifecycle285Test.renew(r,r.a);
        assertNotEquals(lease,currentLease());
    }
    void select(String id) {c.handle(choice(r,owner,id,"PURSUE"));}
    Map<?,?> journal(){return (Map<?,?>)r.saved.getOrDefault(CoopHostPursuitWindow.KEY,Map.of());}
    void expiredOnce() {
        assertEquals(0,ui.menu.calls);
        assertTrue(journal().get(round).toString().contains("REVIEW"));
        var prior=Map.copyOf(journal());
        c.tick(null);
        select(token);
        assertEquals(prior,journal());
        assertEquals(0,ui.menu.calls);
        assertFalse(c.offerCopy(ui.dialog,owner));
        assertTrue(c.blocks(ui.dialog));
        assertTrue(r.h.net.wire.stream().noneMatch(m->"OFFER".equals(CoopMessages.payload(m.m()).requiredString("action"))));
        System.out.println("HOST_GRACE round="+round+" at="+r.now.get()+" closed=1 native=0 replay=0 review=true");
    }
    @Test void expiredBeforeMenuCannotGainAnotherWindowOnRenewedLease() {
        c.hostClock(r.now::get,100);
        r.now.set(1);
        c.observeDrop(r.h.session.sessionId(),owner,lease,101);
        drop(true);
        r.now.set(101);
        c.retireDecision(round,owner);
        recover();
        assertTrue(c.offerCopy(ui.dialog,owner));
        assertTrue(r.h.net.wire.isEmpty(),"a renewed socket must not revive a lapsed decision");
        token="retired";
        c.tick(null);
        expiredOnce();
    }
    @Test void anotherOwnersOrRoundsRetirementDoesNotEraseLiveChoice() {
        c.retireDecision("previous",owner);
        c.retireDecision(round,r.b.id());
        offer(100);
        select(token);select(token);
        assertEquals(1,ui.menu.calls);
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void disconnectedAndReconnectingUseSameFirstEdge(boolean reconnecting) {
        offer(2000);
        r.now.set(100);
        drop(reconnecting);
        assertTrue(c.blocks(ui.dialog));
        r.now.set(2099);
        c.tick(null);
        assertTrue(journal().isEmpty());
        assertTrue(r.h.net.wire.isEmpty());
        r.now.set(2100);
        recover();
        select(token);
        expiredOnce();
    }
    @ParameterizedTest @ValueSource(longs={0,1,60000,3600000})
    void exactBoundary(long grace) {
        offer(grace);
        r.now.set(10);
        drop(true);
        r.now.set(10+grace);
        c.tick(null);
        expiredOnce();
    }
    @Test void firstMenuPrecedesReturnCommitAndRotatedOwnerCanReclaimOnce(){
        round="";offer(60000);drop(true);r.now.addAndGet(4000);
        round="round-A-1";recover();c.tick(null);
        String current=next();assertNotEquals(token,current);select(token);
        assertEquals(0,ui.menu.calls);select(current);select(current);assertEquals(1,ui.menu.calls);
    }

    @Test void endingSessionMustNotUncoverPursueOnTheSameDialog(){
        offer(60000);drop(true);c.clear();
        assertFalse(ui.dialog.getOptionPanel().hasOption(OptionId.PURSUE));
        ui.wrapper.optionSelected("old",OptionId.PURSUE);assertEquals(0,ui.menu.calls);
    }

    @Test void rejectedPreparationAfterShortDropDoesNotAcknowledgeOrBurnNativeMenu() {
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        ui.wrapper=new coop.compat.CoopFleetInteractionDialogWrapper(ui.menu,(dialog,text,option,type)->{
            if(calls.getAndIncrement()==0)throw new IllegalStateException("pursuit already decided or quarantined");
            return false;
        });
        ui.wrapper.attachExisting(ui.dialog);
        offer(60000);
        drop(true);r.now.addAndGet(25000);recover();c.tick(null);
        String rotated=next();
        select(rotated);
        assertEquals(0,ui.menu.calls);
        assertEquals(1,calls.get());
        select(rotated);
        assertEquals(1,calls.get(),"old request must be fenced");
        assertTrue(r.h.net.wire.stream().noneMatch(x->"DISPATCHED".equals(
                CoopMessages.payload(x.m()).optionalString("choices",""))),"refusal is not an ACK");
        r.h.net.wire.clear();
        assertTrue(c.offerCopy(ui.dialog,owner),"same intact menu must permit a fresh choice");
        String retry=next();
        assertNotEquals(rotated,retry);
        select(retry);select(retry);
        assertEquals(1,ui.menu.calls);
        assertEquals(2,calls.get());
    }
    @Test void earlyNewLeaseOnlyAfterCurrentRoundCheck() {
        offer(2000);
        drop(false);
        r.now.set(2000);
        recover();
        c.tick(null);
        String fresh=next();
        assertNotEquals(token,fresh);
        select(token);
        assertEquals(0,ui.menu.calls);
        select(fresh);
        select(fresh);
        assertEquals(1,ui.menu.calls);
        assertTrue(journal().isEmpty());
    }
    @Test void unrotatedLeaseCannotRegainDecision() {
        offer(100);
        r.h.net.connected.remove(owner);
        c.tick(null);
        r.h.net.connected.add(owner);
        select(token);
        assertEquals(0,ui.menu.calls);
        r.now.set(101);
        select(token);
        expiredOnce();
    }
    @Test void onlyOriginalOwnerSessionAndLeaseCanSetEarlierDeadline() {
        offer(500);
        String sid=r.h.session.sessionId();
        c.observeDrop(sid,r.b.id(),lease,1);
        c.observeDrop("old",owner,lease,1);
        c.observeDrop(sid,owner,"old",1);
        c.observeDrop(sid,owner,lease,300);
        c.observeDrop(sid,owner,lease,5000);
        r.now.set(299);
        c.tick(null);
        assertTrue(journal().isEmpty());
        r.now.set(300);
        select(token);
        expiredOnce();
    }
    @Test void rotatedLeaseDoesNotRestoreAnotherRound() {
        offer(100);
        drop(true);
        round="different-round";
        recover();
        c.tick(null);
        assertTrue(r.h.net.wire.isEmpty());
        assertEquals(0,ui.menu.calls);
        r.now.set(101);
        c.tick(null);
        assertTrue(journal().containsKey("round-A-1"));
        assertFalse(journal().containsKey(round));
    }
    @Test void secondGenuineLossHasOwnGraceWithoutReplayingTheFirst() {
        offer(100);
        drop(false);
        r.now.set(100);
        recover();
        c.tick(null);
        String fresh=next();
        c.observeDrop(r.h.session.sessionId(),owner,lease,100);
        r.now.set(120);
        drop(true);
        r.now.set(219);
        assertTrue(journal().isEmpty());
        recover();
        c.tick(null);
        String last=next();
        select(fresh);
        assertEquals(0,ui.menu.calls);
        select(last);
        assertEquals(1,ui.menu.calls);
    }
    @Test void onlyVisibleFreeExitMayBeConsideredAndEndWinsOverRelease() {
        var choices=Map.<OptionId,Object>of(OptionId.CONTINUE_LEAVE,OptionId.CONTINUE_LEAVE,
                OptionId.LET_THEM_GO,OptionId.LET_THEM_GO,OptionId.PURSUE,OptionId.PURSUE);
        assertEquals(OptionId.LET_THEM_GO,CoopHostPursuitWindow.freeExit(ui.panel,choices));
        ui.options.add(OptionId.CONTINUE_LEAVE);
        assertEquals(OptionId.CONTINUE_LEAVE,CoopHostPursuitWindow.freeExit(ui.panel,choices));
        var charged=api(OptionPanelAPI.class,(m,a)->switch(m) {
            case "hasOption","optionHasConfirmDelegate" -> true;
            default -> null;
        });
        assertNull(CoopHostPursuitWindow.freeExit(charged,choices));
        ui.options.clear();
        ui.options.add(OptionId.PURSUE);
        assertNull(CoopHostPursuitWindow.freeExit(ui.panel,choices));
    }
    @Test void disconnectBeforeNativeMenuDoesNotRestartGrace() {
        c.hostClock(r.now::get,1000);
        c.observeDrop(r.h.session.sessionId(),owner,lease,80);
        c.observeDrop(r.h.session.sessionId(),owner,lease,900);
        r.now.set(79);
        drop(true);
        assertTrue(c.offerCopy(ui.dialog,owner));
        assertTrue(r.h.net.wire.isEmpty());
        r.now.set(80);
        c.tick(null);
        assertTrue(journal().containsKey(round));
        assertEquals(0,ui.menu.calls);
    }
    @Test void paidConfirmationAddedDuringWaitPreventsDispatchAndRetiresOldToken() {
        var charged=new java.util.concurrent.atomic.AtomicBoolean();
        var base=ui.panel;
        ui.panel=(OptionPanelAPI)java.lang.reflect.Proxy.newProxyInstance(OptionPanelAPI.class.getClassLoader(),
                new Class<?>[]{OptionPanelAPI.class},(p,m,args)->m.getName().equals("optionHasConfirmDelegate")
                        ? charged.get():m.invoke(base,args));
        offer(100);
        charged.set(true);
        select(token);
        assertEquals(0,ui.menu.calls);
        charged.set(false);
        select(token);
        assertEquals(0,ui.menu.calls);
        assertTrue(r.h.net.wire.stream().anyMatch(m->"CANCEL".equals(CoopMessages.payload(m.m()).requiredString("action"))));
    }
    @Test void aColdReceiptCannotReopenTheExpiredMenu() {
        offer(0);
        drop(true);
        recover();
        var fresh=new CoopEncounterContinuation(r.h.net,r.h.session);
        fresh.settlementRound(d->round);
        ui.options.clear();
        ui.options.add(OptionId.PURSUE);
        ui.options.add(OptionId.LET_THEM_GO);
        assertFalse(fresh.offerCopy(ui.dialog,owner));
        assertEquals(0,ui.menu.calls);
    }
}
