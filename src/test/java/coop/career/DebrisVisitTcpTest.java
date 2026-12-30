package coop.career;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.ids.Stats;
import coop.net.*;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static coop.career.DebrisTcpHarness.*;
import static coop.career.DebrisHostJournal.Step.*;
import static org.junit.jupiter.api.Assertions.*;

/** Normal production channel. No pre-created tickets, guest holds or snapshots. */
class DebrisVisitTcpTest {
    final DebrisFirstVisitTest x=new DebrisFirstVisitTest();
    final DebrisNativeTcpTest t=x.t;
    final DebrisHostJournalTest f=t.f;
    @BeforeEach void open() throws Exception { x.open(); }
    @AfterEach void close() throws Exception { x.close(); }
    MissionTcpRoom312.End start(int seats) throws Exception {
        return x.connect(seats);
    }
    DebrisHostJournal.Ticket offer(MissionTcpRoom312.End a) throws Exception {
        var reply=x.request(a);
        assertEquals("OFFERED",reply.get("state"),x.lines.toString());
        var row=x.visit(a.id());
        String branch=(String)f.host.get(DebrisHostRecovery.BRANCH);
        var ticket=new DebrisHostJournal.Ticket("campaign",branch,a.id(),f.ticket.location(),f.ticket.field(),(String)row.get("id"));
        f.journal=new DebrisHostJournal(f.host,"campaign",branch);
        assertEquals(BEFORE,f.journal.inspect(ticket));
        assertEquals(reply.get("id"),ticket.id());
        assertFalse(CoopDebrisCargo.localHold(t.worlds.get(a).getPersistentData()));
        assertTrue(CoopDebrisFence.busy(f.host,a.id()));
        var offers=DebrisNativeTcpTest.offers(a);
        assertFalse(offers.isEmpty());
        var message=CoopJson.parseObject(offers.get(offers.size()-1).payloadJson());
        var reservation=(Map<?,?>)message.get("reservation");
        assertEquals(Set.of("ticket","before","challenge","revision","effects","cursorHash"),reservation.keySet());
        assertFalse(offers.get(offers.size()-1).payloadJson().contains((String)row.get("start")));
        return ticket;
    }
    void confirm(MissionTcpRoom312.End a,String option) throws Exception {
        int n=parts(a).size();
        String msg=x.click(a,option);
        assertTrue(msg.contains("本人原预约"),msg);
        t.waitFor(()->parts(a).size()>n);
    }
    @Test void ownerDisconnectedAfterDebitCannotReceiveOrPublishAManifestOnTheSamePump() throws Exception {
        var a=start(2);
        var op=offer(a);
        assertTrue(x.click(a,"coopDebrisRetry").contains("本人原预约"));
        var drain=CoopNetPump.class.getDeclaredMethod("drainInbound");
        drain.setAccessible(true);
        // Only the authority is allowed to run. The caller cannot answer yet.
        for (int i=0;i<200 && f.journal.inspect(op)==BEFORE;i++) {
            t.room.io();
            Global.setSector(t.worlds.get(t.room.host));
            drain.invoke(t.room.host.pump);
            Thread.sleep(3);
        }
        assertEquals(DEBIT,f.journal.inspect(op));
        var proof=f.proofs().get(op.id());
        assertNotNull(proof);
        assertEquals(new CoopDebrisArchive.Materials(497,489),CoopDebrisArchive.materials(f.archived("A")));
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertTrue(parts(a).isEmpty());
        assertTrue(f.a.cards().isEmpty());
        var pulls=x.frames(t.room.host,CareerFleetRecovery.PULL);
        var first=new LinkedHashMap<>(pulls.get(pulls.size()-1));
        // Replayed confirmation and a wrong answer must both stay behind the same debit.
        for (int attempt=0;attempt<2;attempt++) {
            if (attempt==1) first.put("debitEcho",UUID.randomUUID().toString());
            int seen=x.frames(t.room.host,CareerFleetRecovery.PULL).size();
            assertTrue(a.net.sendToPeerIfConnected(t.room.host.id(),CoopMessages.career(a.session.sessionId(),
                    a.net.nextSeq(),t.room.now.get(),coop.compat.CoopNexCommandLedger.json(first))));
            for (int i=0;i<200 && x.frames(t.room.host,CareerFleetRecovery.PULL).size()==seen;i++) {
                t.room.io();
                Global.setSector(t.worlds.get(t.room.host));
                drain.invoke(t.room.host.pump);
                Thread.sleep(3);
            }
            assertEquals(seen+1,x.frames(t.room.host,CareerFleetRecovery.PULL).size());
            assertEquals(DEBIT,f.journal.inspect(op));
            assertEquals(proof,f.proofs().get(op.id()));
        }
        // Resume the normal authenticated channel. Never make a second native roll.
        t.waitFor(()->!parts(a).isEmpty());
        assertEquals(COMMITTED,f.journal.inspect(op));
        assertEquals(proof,f.proofs().get(op.id()));
        receive(a,f.a,1);
        assertEquals(5f,f.a.hold.goods.get("metals"));
        assertEquals(986f,f.a.hold.resources());
    }

    void upload(MissionTcpRoom312.End e) throws Exception {
        Global.setSector(t.worlds.get(e));
        t.room.now.addAndGet(2500L);
        var send=CoopNetPump.class.getDeclaredMethod("maybeSendGuestSnapshot");
        send.setAccessible(true);
        send.invoke(e.pump);
        t.waitFor(()->CoopDebrisFence.confirmedImage(f.host,f.archived(e.id())));
    }
    void receive(MissionTcpRoom312.End e,DebrisHostJournalTest.Guest owner,int count) throws Exception {
        Global.setSector(t.worlds.get(e));
        assertFalse(CoopDebrisCargo.localHold(t.worlds.get(e).getPersistentData()),channel(e).notice());
        assertTrue(CoopDebrisFence.busy(f.host,e.id()));
        // Use the same campaign object as the inbound pump. The fixture also wraps an
        // older view over the same data, with a separate per-SectorAPI presentation cache.
        var sector=t.worlds.get(e);
        var cards=WreckLootReceipts.cards(sector,owner.transfers,owner.id);
        assertEquals(count,cards.size());
        for (var card:cards) {
            assertEquals(owner.id,card.owner());
            assertEquals("打捞物资已入舱",WreckLootReceipts.claim(sector,owner.transfers,owner.id,card,"CLAIM"));
            var once=Map.copyOf(owner.hold.goods);
            WreckLootReceipts.claim(sector,owner.transfers,owner.id,card,"CLAIM");
            assertEquals(once,owner.hold.goods);
        }
        upload(e);
        assertFalse(CoopDebrisFence.busy(f.host,e.id()));
        assertTrue(WreckLootReceipts.cards(sector,owner.transfers,owner.id).isEmpty());
    }
    @ParameterizedTest @ValueSource(ints={2,3})
    void naturalOfferConfirmReturnClaimAndUpload(int seats) throws Exception {
        var a=start(seats);
        var op=offer(a);
        confirm(a,"coopDebrisRetry");
        assertEquals(COMMITTED,f.journal.inspect(op),channel(a).notice());
        assertEquals(new CoopDebrisArchive.Materials(497,489),CoopDebrisArchive.materials(f.archived("A")));
        receive(a,f.a,1);
        assertEquals(5f,f.a.hold.goods.get("metals"));
        assertEquals(986f,f.a.hold.resources());
        assertEquals(Map.of("crew",12f),x.setup.a.simulation.goods);
        assertEquals(870,t.worlds.get(t.room.host).getPlayerFleet().getCargo().getCrew());
        assertEquals(1000f,f.b.hold.resources());
        assertEquals(1,f.proofs().size());
        assertTrue(f.world.field.isScavenged());
        var blank=f.new Guest("A",false);
        blank.restore(f.archived("A"));
        assertEquals(f.a.hold.goods,blank.hold.goods);
        assertTrue(blank.cards().isEmpty());
        System.out.println("B16 VISIT productionChannel=true seats="+seats+" op="+op.id()+" H=870 mirror=12 A="+
                f.a.hold.goods+" hash="+CoopDebrisArchive.fingerprint(f.archived("A"))+" emptyCardsAfterRestore=true");
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3})
    void abortOnlyUnansweredOffers(int mode) throws Exception {
        var a=start(3);
        var op=offer(a);
        if (mode==0) x.click(a,"coopDebrisCancel");
        if (mode==1) t.room.now.addAndGet(15001L);
        if (mode==2) t.room.now.addAndGet(-1);
        if (mode==3) {
            var b=t.room.ends.get(2);
            var message=coop.compat.CoopNexCommandLedger.json(Map.of("nonce",x.visit("A").get("nonce"),
                    "kind",DebrisFirstVisit.LEAVE,"lease",b.session.sessionId()+"|"+b.session.peerSessionId()));
            assertTrue(b.net.sendToPeerIfConnected(t.room.host.id(),CoopMessages.career(b.session.sessionId(),
                    b.net.nextSeq(),t.room.now.get(),message)));
            t.waitFor(()->!x.frames(t.room.host,DebrisFirstVisit.LEAVE).isEmpty());
            assertEquals(BEFORE,f.journal.inspect(op));
            x.click(a,"coopDebrisCancel");
        }
        t.sync(a,a.session.peerSessionId());
        t.waitFor(()->f.journal.inspect(op)==ABORTED);
        assertTrue(f.proofs().isEmpty());
        assertFalse(f.world.field.isScavenged());
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
        assertEquals(1000f,f.a.hold.resources());
        assertEquals(new CoopDebrisArchive.Materials(500,500),CoopDebrisArchive.materials(f.archived("A")));
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3,4})
    void changedInputsBetweenFirstClickAndConfirm(int mode) throws Exception {
        var a=start(2);
        var op=offer(a);
        switch(mode) {
            case 0 -> f.a.hold.goods.put("crew",499f);
            case 1 -> x.setup.a.map.field.setScavenged(true);
            case 2 -> x.setup.a.overrides.put(Stats.NON_COMBAT_CREW_LOSS_MULT,.5f);
            case 3 -> x.setup.a.ids.clear();
            case 4 -> f.world.field.getEntity().getMemoryWithoutUpdate().set(
                    com.fs.starfarer.api.impl.campaign.ids.MemFlags.SALVAGE_SPECIAL_DATA,"quest");
        }
        if (mode<2) {
            assertFalse(x.click(a,"coopDebrisRetry").contains("本人原预约"));
            assertFalse(CoopDebrisCargo.localHold(t.worlds.get(a).getPersistentData()));
        } else {
            confirm(a,"coopDebrisRetry");
            assertFalse(CoopDebrisCargo.localHold(t.worlds.get(a).getPersistentData()),channel(a).notice());
            assertFalse(CoopDebrisFence.busy(f.host,"A"));
        }
        assertEquals(mode<2?BEFORE:ABORTED,f.journal.inspect(op));
        if(mode==4)assertEquals("quest",f.world.field.getEntity().getMemoryWithoutUpdate()
                .get(com.fs.starfarer.api.impl.campaign.ids.MemFlags.SALVAGE_SPECIAL_DATA));
        assertTrue(f.proofs().isEmpty());
        assertEquals(new CoopDebrisArchive.Materials(500,500),CoopDebrisArchive.materials(f.archived("A")));
    }
    @Test void holderConfirmationCrossingHostExpiryIsReleasedWithoutCharging() throws Exception {
        var a=start(2);
        var op=offer(a);
        assertTrue(x.click(a,"coopDebrisRetry").contains("本人原预约"));
        assertTrue(CoopDebrisCargo.localHold(t.worlds.get(a).getPersistentData()));
        t.room.now.addAndGet(15001L);
        t.waitFor(()->!parts(a).isEmpty());
        assertEquals(ABORTED,f.journal.inspect(op));
        assertFalse(CoopDebrisCargo.localHold(t.worlds.get(a).getPersistentData()),channel(a).notice());
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(f.a.cards().isEmpty());
        assertTrue(f.proofs().isEmpty());
    }
    int cuts;
    void cut(int stage) {
        f.host.put("coop.career.debrisOperations.v1",new LinkedHashMap<String,String>() {
            @Override public String put(String id,String raw) {
                var old=super.put(id,raw);
                var row=CoopDebrisFence.checked(raw);
                if (cuts==0 && "A".equals(row.get("owner")) && switch(stage) {
                    case 0 -> "SEALED".equals(row.get("native")) && !row.containsKey("inline");
                    case 1 -> row.containsKey("emptyAfterDebit");
                    case 2 -> row.containsKey("writingField");
                    case 3 -> "COMMITTED".equals(row.get("state"));
                    default -> false;
                }) {
                    cuts++;
                    throw new IllegalStateException("B16_TEST_CUT_"+stage);
                }
                return old;
            }
        });
    }
    @Test void heldRollIsNotAnIndependentRemainderAndResyncCannotMakeItOne() throws Exception {
        var a=start(3);
        cut(1);
        var first=offer(a);
        confirm(a,"coopDebrisRetry");
        assertEquals(DEBIT,f.journal.inspect(first));
        var owner=f.archived("A").encodeBody();
        var b=t.room.ends.get(2);
        for(int attempt=0;attempt<2;attempt++){
            var rejection=x.request(b);
            assertEquals("REFUSED",rejection.get("state"));
            String reason=String.valueOf(rejection.get("reason"));
            assertTrue(reason.contains("独立余量") && !reason.contains("同步后重试"),reason);
            assertTrue(x.lines.get("B").stream().anyMatch(line->line.contains(reason) && line.contains("未扣料")
                    && !line.contains("未能核实")),x.lines.toString());
            assertEquals(owner,f.archived("A").encodeBody());
            assertEquals(Set.of(first.id()),CareerBoard.table(f.host,"debrisOperations").keySet());
            assertFalse(CoopDebrisCargo.localHold(t.worlds.get(b).getPersistentData()));
            assertFalse(f.world.field.isScavenged());
        }
        confirm(a,"salSalvage");
        assertEquals(COMMITTED,f.journal.inspect(first));
        receive(a,f.a,1);
        assertEquals(5f,f.a.hold.goods.get("metals"));
        assertEquals(1,f.proofs().size());
    }

    @Test void hostReservationWithoutDebitDoesNotMeanEmptyOrDesynced() throws Exception {
        var a=start(3);
        var first=offer(a);
        var b=t.room.ends.get(2);
        var reply=x.request(b);
        assertEquals("REFUSED",reply.get("state"));
        assertTrue(String.valueOf(reply.get("reason")).contains("预留"),reply.toString());
        assertEquals(BEFORE,f.journal.inspect(first));
        assertTrue(f.proofs().isEmpty());
    }

    @Test void newAInterruptedThenFreshBTakesOnlyIndependentRemainder() throws Exception {
        takeIndependentRemainder(false);
    }

    @Test void timedExtraRefusedThenVerifiedFixedCargoCanStillBeTaken() throws Exception {
        takeIndependentRemainder(true);
    }

    private void takeIndependentRemainder(boolean timedFirst) throws Exception {
        var a=start(3);
        cut(1);
        var first=offer(a);
        confirm(a,"coopDebrisRetry");
        assertEquals(1,cuts);
        assertEquals(DEBIT,f.journal.inspect(first));
        var proof=f.proofs().get(first.id());
        var before=f.archived("A").encodeBody();
        var b=t.room.ends.get(2);
        assertEquals("REFUSED",x.request(b).get("state"));
        Global.setSector(t.worlds.get(t.room.host));
        if (timedFirst) {
            var mem=f.world.field.getEntity().getMemoryWithoutUpdate();
            var transientHold=new SharedDebrisSalvageTest.Hold();
            transientHold.goods.put("supplies",99f);
            BaseSalvageSpecial.addExtraSalvage(transientHold.cargo,mem,0f);
            var reply=x.request(b);
            assertEquals("REFUSED",reply.get("state"));
            assertTrue(String.valueOf(reply.get("reason")).contains("临时"),reply.toString());
            assertEquals(before,f.archived("A").encodeBody());
            assertEquals(proof,f.proofs().get(first.id()));
            assertEquals(99f,BaseSalvageSpecial.getExtraSalvage(mem).cargo.getCommodityQuantity("supplies"));
            assertEquals(Set.of(first.id()),CareerBoard.table(f.host,"debrisOperations").keySet());
            assertFalse(CoopDebrisCargo.localHold(t.worlds.get(b).getPersistentData()));
            Global.setSector(t.worlds.get(t.room.host));
            mem.unset(BaseSalvageSpecial.EXTRA_SALVAGE);
        }
        t.same.addStock();
        var second=offer(b);
        confirm(b,"coopDebrisRetry");
        assertEquals(COMMITTED,f.journal.inspect(second),channel(b).notice());
        assertEquals(before,f.archived("A").encodeBody());
        assertFalse(f.world.field.isScavenged());
        receive(b,f.b,2);
        assertEquals(Map.of("crew",500f,"heavy_machinery",500f,"supplies",7f,"metals",2f),f.b.hold.goods);
        confirm(a,"salSalvage");
        assertEquals(COMMITTED,f.journal.inspect(first));
        receive(a,f.a,1);
        assertEquals(5f,f.a.hold.goods.get("metals"));
        assertEquals(proof,f.proofs().get(first.id()));
        assertEquals(2,f.proofs().size());
        assertTrue(f.world.field.isScavenged());
        System.out.println("B16 VISIT HANDOFF A="+first.id()+" B="+second.id()+" A="+f.a.hold.goods+" B="+f.b.hold.goods+
                " originalProofUnchanged=true");
    }

    @Test void expiredConfirmationNeedsVerifiedAbortThenSeparateNewConsent() throws Exception {
        var a=start(2);
        var old=offer(a);
        t.room.now.addAndGet(15001L);
        t.sync(a,a.session.peerSessionId());
        t.waitFor(()->f.journal.inspect(old)==ABORTED);
        assertTrue(x.click(a,"coopDebrisRetry").contains("原预约已超时"));
        t.waitFor(()->x.frames(a,DebrisFirstVisit.REPLY).size()==2);
        var reply=x.frames(a,DebrisFirstVisit.REPLY).get(1);
        assertEquals("OFFERED",reply.get("state"),x.lines.toString());
        String id=(String)reply.get("id");
        assertNotEquals(old.id(),id);
        assertEquals(ABORTED,f.journal.inspect(old));
        assertFalse(CoopDebrisCargo.localHold(t.worlds.get(a).getPersistentData()));
        assertTrue(f.proofs().isEmpty());
        assertEquals(new CoopDebrisArchive.Materials(500,500),CoopDebrisArchive.materials(f.archived("A")));
        confirm(a,"coopDebrisRetry");
        var renewed=new DebrisHostJournal.Ticket("campaign",(String)f.host.get(DebrisHostRecovery.BRANCH),
                a.id(),f.ticket.location(),f.ticket.field(),id);
        assertEquals(COMMITTED,f.journal.inspect(renewed));
        assertEquals(ABORTED,f.journal.inspect(old));
        assertEquals(new CoopDebrisArchive.Materials(497,489),CoopDebrisArchive.materials(f.archived("A")));
    }
    @ParameterizedTest @ValueSource(ints={0,1,2})
    void missingOrContradictoryProofMayNotStartAReplacement(int mode) throws Exception {
        var a=start(2);
        var old=offer(a);
        t.room.now.addAndGet(15001L);
        t.sync(a,a.session.peerSessionId());
        t.waitFor(()->f.journal.inspect(old)==ABORTED);
        if(mode==0)CareerBoard.table(f.host,"debrisOperations").remove(old.id());
        else CareerBoard.table(f.host,mode==1?"debrisNativeResults":"debrisResultCopies").put(old.id(),"conflict");
        assertTrue(x.click(a,"coopDebrisRetry").contains("原预约已超时"));
        t.waitFor(()->x.frames(a,DebrisFirstVisit.REPLY).size()==2);
        assertEquals("REFUSED",x.frames(a,DebrisFirstVisit.REPLY).get(1).get("state"));
        assertEquals(mode==1?1:0,f.proofs().size());
        assertEquals(new CoopDebrisArchive.Materials(500,500),CoopDebrisArchive.materials(f.archived("A")));
    }

    @Test void replayAfterExpiryCannotOfferTwiceOrConsumeNewReceipt() throws Exception {
        var a=start(2);
        var original=offer(a);
        var body=new LinkedHashMap<>(x.frames(t.room.host,DebrisFirstVisit.ASK).get(0));
        t.room.now.addAndGet(15001L);
        t.sync(a,a.session.peerSessionId());
        t.waitFor(()->f.journal.inspect(original)==ABORTED);
        var h=t.worlds.get(t.room.host);
        Global.setSector(h);
        var visitor=new DebrisFirstVisit();
        long now=t.room.now.get();
        var image=f.archived("A");
        CoopGuestSnapshotStore.bindSession(image.getSessionId());
        CoopGuestSnapshotStore.publish("A",image);
        visitor.accepted(image,a.session.peerSessionId(),now);
        String lease=(String)body.get("lease");
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        java.util.function.Supplier<Map<String,Object>> submit=()->visitor.register(h,"A",image.getSeedString(),
                image.getSessionId(),lease,body,now,()->calls.incrementAndGet()!=3);
        assertEquals("REGISTERED",submit.get().get("state"));
        assertEquals(1,calls.get());
        body.put("expired",original.id());
        body.put("nonce",UUID.randomUUID().toString());
        calls.set(0);
        var detached=submit.get();
        assertEquals("REGISTERED",detached.get("state"));
        assertNotEquals(original.id(),detached.get("id"));
        assertEquals("REFUSED",submit.get().get("state"));
        visitor.accepted(image,a.session.peerSessionId(),now);
        assertEquals(detached,submit.get());
        assertEquals(ABORTED,f.journal.inspect(original));
        assertEquals(Set.of(original.id()),CareerBoard.table(f.host,"debrisOperations").keySet());
        assertTrue(f.proofs().isEmpty());
        assertEquals(1000f,f.a.hold.resources());
    }

    @Test void pairedSaveRejectsConflictBetweenInlineAndOriginal() throws Exception {
        var a=start(2);
        cut(0);
        var ticket=offer(a);
        confirm(a,"coopDebrisRetry");
        var image=f.archived("A");
        f.host.put("coop.seedString",image.getSeedString());
        f.host.put("coop.campaignId",image.getCampaignId());
        var receipt=CoopDebrisCargo.saveReceipt(t.worlds.get(a),image);
        assertTrue(DebrisSaveProof.matches(f.host,image,receipt));
        var ops=CareerBoard.table(f.host,"debrisOperations");
        var row=new LinkedHashMap<>(CoopDebrisFence.checked(ops.get(ticket.id())));
        String result=f.proofs().get(ticket.id());
        assertNotNull(result);
        row.put("inline",result);
        String hash=coop.handshake.CoopChecksum.sha256Text(coop.compat.CoopNexCommandLedger.json(row));
        ops.put(ticket.id(),coop.compat.CoopNexCommandLedger.json(Map.of("data",row,"hash",hash)));
        assertTrue(DebrisSaveProof.matches(f.host,image,receipt));
        f.proofs().put(ticket.id(),"conflicting");
        assertFalse(DebrisSaveProof.matches(f.host,image,receipt));
        assertEquals("conflicting",f.proofs().get(ticket.id()));
        f.proofs().put(ticket.id(),result);
        assertTrue(DebrisSaveProof.matches(f.host,image,receipt));
    }
}
