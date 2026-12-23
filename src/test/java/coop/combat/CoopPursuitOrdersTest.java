package coop.combat;

import com.fs.starfarer.api.Global;
import coop.career.CoopEncounterRounds;
import coop.net.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static coop.combat.CoopPursuitOrders.*;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopPursuitOrdersTest {
    final CoopDelegatedGrace11Test fixture=new CoopDelegatedGrace11Test();
    CoopDelegatedBattleCoordinatorTest.Rig r;
    String parent,sid;
    @BeforeEach void open() {
        fixture.before(); r=fixture.r; parent=fixture.first; sid=r.h.session.sessionId();
        fixture.closeFirst();
    }
    @AfterEach void close(){ fixture.after(); }
    Map<String,Object> current(){return read(r.saved,"npc",parent);}
    String prepare() {
        fixture.choose();
        var row=current();
        assertEquals(PENDING,row.get("phase"));
        assertEquals(r.a.id(),row.get("owner"));
        assertEquals(parent,row.get("holder"));
        assertEquals("WIN",row.get("result"));
        assertEquals("PURSUE",row.get("choice"));
        assertEquals(Map.of("credits","NOT_REQUIRED","storyPoints","NOT_REQUIRED","supplies","NOT_REQUIRED"),row.get("fees"));
        String next=(String)row.get("next");
        assertNotEquals(next,parent);
        assertTrue(CoopEncounterTargetHolds.restored(Global.getSector(),"npc",null));
        r.h.co.campaignResultApplied(parent);
        assertEquals(0,fixture.releases.get());
        fixture.tick(1001);
        assertEquals(next,r.a.binding.battleId());
        assertEquals(row,current());
        return next;
    }
    @Test void childOwnsExactlyOneLockAndRosterAfterCommit() {
        String next=prepare();
        var op=current().get("operation");
        r.active(next);
        assertEquals(ENTERED,current().get("phase"));
        assertEquals("true",current().get("parentClosed"));
        assertEquals(next,current().get("holder"));
        assertEquals(Set.of(r.a.id(),r.b.id()),new HashSet<>((List<?>)current().get("occupied")));
        assertEquals(op,current().get("operation"));
        r.action(next,r.a,COMMIT);
        isolate(r.saved,sid,parent,"npc","LATE_CANCEL");
        r.h.co.campaignResultApplied(parent);
        assertEquals(ENTERED,current().get("phase"));
        assertEquals(0,fixture.releases.get());
        r.action(next,r.a,RETURN_BEGIN); r.loss(next);
        r.action(next,r.b,RETURN_READY); r.action(next,r.a,RETURN_COMMIT);
        assertEquals(2,r.h.settled);
        r.h.co.campaignResultApplied(next);
        r.h.co.campaignResultApplied(next);
        assertEquals(1,fixture.releases.get());
        assertFalse(blocked(r.saved,"npc"));
        assertEquals(END,current().get("phase"));
        assertEquals(op,current().get("operation"));
        System.out.println("Pursuit commit "+parent+" -> "+next+" op="+op+" previousCancelIgnored=true releases=1 settlements=2");
    }
    @ParameterizedTest @ValueSource(ints={0,1,2})
    void interruptedChildKeepsOriginalReceiptsAndIsolatesOnlyThatTarget(int mode) {
        String child=prepare();
        var prior=current();
        if (mode==0) {
            r.h.co.observeDrop(sid,r.a.id(),r.a.session.peerSessionId(),3001);
            fixture.tick(3001);
        } else if (mode==1) fixture.tick(60001);
        else r.action(child,r.a,ABORT);
        if (mode==2) fixture.tick(2002);
        assertEquals(REVIEW,current().get("phase"));
        assertEquals(prior.get("operation"),current().get("operation"));
        assertEquals(prior.get("fees"),current().get("fees"));
        assertEquals(List.of(),current().get("occupied"));
        assertEquals(1,r.h.settled);
        assertEquals(1,fixture.releases.get());
        assertTrue(blocked(r.saved,"npc"));
        assertFalse(blocked(r.saved,"other"));
        assertFalse(r.h.co.offer("npc",r.a.id(),7,"enemy","Corvus"));
        assertTrue(r.h.co.offer("other",r.a.id(),8,"else","Corvus"));
        assertFalse(ready(r.saved,sid,parent,"npc",child,r.a.id(),Set.of(r.a.id()),100));
        assertNull(CoopEncounterRounds.get(r.saved,child));
    }
    @Test void coldReadTwiceAndOnlyExactWorldFactCanRelease() {
        String next=prepare();
        var xml=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
        var copy=xml.fromXML(xml.toXML(orders(r.saved)));
        r.saved.put(KEY,copy);
        loaded(Global.getSector());
        assertEquals(REVIEW,current().get("phase"));
        var old=current();
        loaded(Global.getSector());
        assertEquals(old,current());
        assertTrue(blocked(r.saved,"npc"));
        settled(r.saved,"stale","npc",parent,next);
        assertEquals(old,current());
        CoopEncounterRounds.seal(r.saved,parent,"",r.a.id(),r.a.id(),Set.of(r.a.id(),r.b.id()),Set.of("npc"));
        CoopEncounterRounds.confirmDefeat(r.saved,parent,r.a.id(),"npc",900);
        CoopEncounterRounds.settleDefeatReturn(r.saved,parent,"foreign","npc");
        loaded(Global.getSector());
        assertEquals(REVIEW,current().get("phase"));
        CoopEncounterRounds.settleDefeatReturn(r.saved,parent,r.a.id(),"npc");
        loaded(Global.getSector());
        assertEquals(END,current().get("phase"));
        assertFalse(blocked(r.saved,"npc"));
        assertTrue(chosen(r.saved,parent));
    }
    @Test void newLeaseCannotReplayPriorSelectionPacket() {
        assertTrue(r.a.co.requestPursuit());
        var frame=r.a.net.wire.stream().map(CoopDelegatedBattleCoordinatorTest.Wire::m)
                .filter(m->m.type()==CoopMessages.Type.DELEGATED_BATTLE &&
                        "PURSUIT".equals(CoopMessages.payload(m).requiredString("action"))).findFirst().orElseThrow();
        String old=CoopMessages.payload(frame).requiredString("lease");
        CoopMultiplayerLifecycle285Test.renew(r,r.a);
        assertNotEquals(old,r.a.session.peerSessionId());
        r.h.co.handle(frame);
        assertTrue(current().isEmpty());
        assertEquals(1,r.h.settled);
    }
    @Test void damagedReceiptCannotOpenThisTargetOrPoisonAnother() {
        prepare();
        orders(r.saved).replaceAll((k,v)->v+"x");
        loaded(Global.getSector());
        assertTrue(blocked(r.saved,"npc"));
        assertFalse(blocked(r.saved,"other"));
    }
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"COMMITTED","UNKNOWN"})
    void historicalChargeIsRetainedButNeverRetriedOrRefundedOnTimeout(String state) {
        String next=prepare();
        var copy=new LinkedHashMap<>(current());
        var receipt=Map.of("credits",state,"reference","receipt-147","amount","125","payer",r.a.id(),
                "operation",String.valueOf(copy.get("operation")));
        copy.put("fees",receipt);
        var body=coop.compat.CoopNexCommandLedger.json(copy);
        var table=orders(r.saved);
        table.replaceAll((k,v)->coop.handshake.CoopChecksum.sha256Text(body)+body);
        assertFalse(ready(r.saved,sid,parent,"npc",next,r.a.id(),Set.of(r.a.id()),1));
        assertThrows(IllegalStateException.class,()->enter(r.saved,sid,parent,"npc",next,r.a.id(),Set.of(r.a.id()),1));
        isolate(r.saved,sid,parent,"npc","UNSUPPORTED_CHARGE");
        var xml=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
        for (int i=0;i<2;i++) {
            r.saved.put(KEY,xml.fromXML(xml.toXML(orders(r.saved))));
            loaded(Global.getSector());
            assertEquals(receipt,current().get("fees"));
            assertFalse(select(r.saved,sid,parent,r.a.id(),"npc","otherRound","v2",Set.of(r.a.id()),2,"delegated"));
            assertFalse(ready(r.saved,sid,parent,"npc",next,r.a.id(),Set.of(r.a.id()),1));
        }
        System.out.println("PURSUIT_CHARGE fixture=true status="+state+" original=125 attemptRejected=true coldReads=2 retained=true");
        assertEquals(receipt,current().get("fees"));
        assertEquals(REVIEW,current().get("phase"));
        assertTrue(blocked(r.saved,"npc"));
        assertFalse(blocked(r.saved,"other"));
        assertTrue(chosen(r.saved,parent));
    }
}
