package coop.career;

import coop.save.*;
import coop.net.*;
import coop.testing.RecordingNetService;
import coop.career.fixtures.CareerEngineFixture;
import com.fs.starfarer.api.Global;
import coop.session.*;
import static coop.career.DebrisHostJournal.ReturnStatus.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.save.CoopGuestSnapshotStore.*;
import static org.junit.jupiter.api.Assertions.*;

class DebrisDeviceReturnTest {
    final DebrisHostJournalTest f = new DebrisHostJournalTest();
    static final Map<String,Float> FINAL = Map.of("crew",497f,"heavy_machinery",489f,"metals",5f,"fuel",.1f,"supplies",2.75f);

    @BeforeEach void setup() throws Exception {
        clear();
        f.setUp();
        var save = f.a.sector.getPersistentData();
        save.put("coop.localPlayerId","A");
        save.put("coop.campaignId","campaign");
        save.put("coop.seedString","seed");
        f.journal.reserve(f.ticket,f.a.actor,f.world.field);
        f.journal.holdGuest(f.ticket,f.a.sector,"A");
        f.stage();
        assertEquals(DEBIT,f.journal.advance(f.ticket));
        f.coldRead();
        f.finish(f.ticket);
    }
    @AfterEach void close() { clear(); f.cleanUp(); }

    DebrisHostJournalTest.Guest moved(int count) throws Exception {
        var blank = f.new Guest("A",false);
        blank.restore(f.archived("A"));
        for (var card : blank.cards().subList(0,count)) blank.claim(card);
        assertTrue(rememberComplete(f.host,blank.capture(901)));
        f.coldRead();
        return blank;
    }
    void interrupt() {
        f.a.hold.interruptAfterLoss = true;
        assertThrows(IllegalStateException.class,() -> f.journal.syncGuest(f.ticket,f.a.sector,"A"));
        assertEquals(Map.of("crew",497f,"heavy_machinery",500f),f.a.hold.goods);
    }
    final CoopPeerSessionRegistry peers = new CoopPeerSessionRegistry();
    DebrisHostJournal.Link current() {
        peers.register(new CoopPlayerInfo("A","guest"));
        peers.markHandshakeValidated("A","after-load");
        peers.recordSeedLock("A",1L,"seed","world");
        return new DebrisHostJournal.Link(peers,"A","after-load",peers.peerSessionId("A"),() -> true);
    }
    DebrisHostJournal.ReturnStatus attempt(DebrisHostJournal.Link link) {
        return f.journal.returnGuest(f.ticket,f.a.sector,link);
    }
    boolean resume() {
        var result = attempt(current());
        System.out.println("B16 reconnect "+result+" "+f.a.hold.goods);
        return result == RESTORED;
    }
    @Test void originalReturnsAfterAllClaims() throws Exception {
        assertEquals(FINAL,moved(3).hold.goods);
        assertTrue(resume(),"old device still held after H confirmed full claims");
        assertEquals(FINAL,f.a.hold.goods);
        assertTrue(f.a.cards().isEmpty());
    }
    @Test void partialDebitThenOtherDeviceClaimsOne() throws Exception {
        interrupt();
        var blank = moved(1);
        assertTrue(resume(),"old device still held after H confirmed partial claim");
        assertEquals(blank.hold.goods,f.a.hold.goods);
        var cards = f.a.cards();
        assertEquals(2,cards.size());
        assertEquals(blank.cards(),cards);
        for (var item : cards) { f.a.claim(item); f.a.claim(item); }
        assertEquals(FINAL,f.a.hold.goods);
        assertTrue(rememberComplete(f.host,f.a.capture(1002)));
        assertFalse(rememberComplete(f.host,blank.capture(3000)));
        f.coldRead();
        var finalDevice = f.new Guest("A",false);
        finalDevice.restore(f.archived("A"));
        assertTrue(finalDevice.cards().isEmpty());
        assertEquals(FINAL,finalDevice.hold.goods);
        assertEquals(1,f.rolls.get());
    }

    @Test void acceptedWithoutClaimsAlsoRequiresAProvenDevice() throws Exception {
        moved(0);
        assertFalse(f.journal.syncGuest(f.ticket,f.a.sector,"A"));
        assertEquals(RESTORED,attempt(current()));
        assertEquals(3,f.a.cards().size());
        assertEquals(986f,f.a.hold.resources());
        assertEquals(NO_HOLD,attempt(current()));
    }

    @Test void previouslyAcceptedLeaseCannotBeReplayed() throws Exception {
        moved(3);
        var old = current();
        var link = current();
        assertEquals(UNPROVEN,attempt(old));
        assertEquals(UNPROVEN,attempt(new DebrisHostJournal.Link(peers,"B",link.session(),link.lease(),() -> true)));
        assertEquals(UNPROVEN,attempt(new DebrisHostJournal.Link(peers,"A","older-session",link.lease(),() -> true)));
        assertEquals(UNPROVEN,attempt(new DebrisHostJournal.Link(peers,"A",link.session(),link.lease(),() -> false)));
        assertTrue(peers.markReconnecting("A"));
        assertEquals(UNPROVEN,attempt(link));
        var unlocked = current();
        peers.recordSeedLockOffer("A",2L,"seed","different");
        assertEquals(UNPROVEN,attempt(unlocked));
        peers.recordSeedLock("A",1L,"wrong","world");
        assertEquals(UNPROVEN,attempt(unlocked));
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(f.a.cards().isEmpty());
        assertEquals(RESTORED,attempt(current()));
    }

    @Test void failedLivenessCheckBeforeSecondWriteCanResumeWithFreshIdentity() throws Exception {
        moved(3);
        var first = current();
        var guest = f.a;
        var drop = new DebrisHostJournal.Link(peers,"A",first.session(),first.lease(),
                () -> guest.hold.goods.get("crew") == 500f);
        assertEquals(CONFLICT,attempt(drop));
        assertEquals(Map.of("crew",497f,"heavy_machinery",500f),f.a.hold.goods);
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        assertEquals(RESTORED,attempt(current()));
        assertEquals(FINAL,f.a.hold.goods);
    }

    @Test void saveOnlyReplacementIsNotAConfirmedGuestEvenAfterAnEarlierAck() throws Exception {
        var blank = moved(0);
        for (var c : blank.cards()) blank.claim(c);
        var fresh = blank.capture(902);
        publish("A",fresh);
        assertEquals(WAIT_UPLOAD,attempt(current()));
        assertTrue(writeInto(f.host));
        f.coldRead();
        assertEquals(WAIT_UPLOAD,attempt(current()));
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(rememberComplete(f.host,fresh));
        f.coldRead();
        assertEquals(RESTORED,attempt(current()));
        assertEquals(FINAL,f.a.hold.goods);
    }

    @Test void pendingMarketChangedWalletAndLocalDriftCannotBeOverwritten() throws Exception {
        moved(3);
        var save = f.a.sector.getPersistentData();
        String hold = "coop.guestSnapshots.debrisHold.v1";
        var before = save.get(hold);
        save.put("coop.marketCommodityCheckouts.local.v1",Map.of("T","PENDING"));
        assertEquals(CONFLICT,attempt(current()));
        save.remove("coop.marketCommodityCheckouts.local.v1");
        f.a.hold.credits.set(55f);
        assertEquals(CONFLICT,attempt(current()));
        assertEquals(55f,f.a.hold.credits.get());
        f.a.hold.credits.set(0f);
        f.a.hold.goods.put("ore",12f);
        assertEquals(CONFLICT,attempt(current()));
        assertEquals(before,save.get(hold));
        assertEquals(12f,f.a.hold.goods.remove("ore"));
        f.a.hold.goods.put("crew",497f);
        assertEquals(CONFLICT,attempt(current()));
        assertEquals(before,save.get(hold));
        f.a.hold.goods.put("crew",500f);
        assertEquals(RESTORED,attempt(current()));
    }

    @Test void newDeviceMarketDeltaDoesNotBecomeASecondReward() throws Exception {
        var blank = moved(3);
        blank.hold.goods.put("supplies",3.75f);
        assertTrue(rememberComplete(f.host,blank.capture(905)));
        f.coldRead();
        assertEquals(CONFLICT,attempt(current()));
        assertEquals(Map.of("crew",500f,"heavy_machinery",500f),f.a.hold.goods);
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        assertFalse(CoopDebrisFence.busy(f.host,"B"));
        assertTrue(rememberComplete(f.host,f.b.capture(950)));
    }

    @Test void everyLossAndDepositCanBeInterruptedThenColdRead() throws Exception {
        var newDevice = moved(3);
        var old = f.archived("A");
        for (int i=0;i<5;i++) {
            f.a.hold.interruptAfterLoss = i<2;
            f.a.hold.interruptAfterDeposit = i>=2;
            assertEquals(CONFLICT,attempt(current()));
            assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
            assertEquals(497f,f.a.hold.goods.get("crew"));
            assertEquals(i==0 ? 500f : 489f,f.a.hold.goods.get("heavy_machinery"));
            assertEquals(2+Math.max(0,i-1),f.a.hold.goods.size());
            assertEquals(old.encodeBody(),f.archived("A").encodeBody());
            var device = f.new Guest("A",false);
            device.sector.getPersistentData().putAll(f.a.sector.getPersistentData());
            device.hold.goods.putAll(f.a.hold.goods);
            f.a = device;
            f.coldRead();
        }
        assertEquals(RESTORED,attempt(current()));
        assertEquals(NO_HOLD,attempt(current()));
        assertEquals(FINAL,f.a.hold.goods);
        assertEquals(CareerAssetCheckpoint.portable(newDevice.sector,"A"),CareerAssetCheckpoint.portable(f.a.sector,"A"));
        assertEquals(WreckLootReceipts.portable(newDevice.sector,"A"),WreckLootReceipts.portable(f.a.sector,"A"));
        assertEquals(1,f.rolls.get());
    }

    @Test void repeatedReturnRejectsExtraItemsButCanExtendConfirmedReceipts() throws Exception {
        var blank = moved(1);
        f.a.hold.interruptAfterDeposit = true;
        assertEquals(CONFLICT,attempt(current()));
        f.a.hold.goods.put("ore",1f);
        assertEquals(CONFLICT,attempt(current()));
        assertEquals(1f,f.a.hold.goods.remove("ore"));
        for (var card : blank.cards()) blank.claim(card);
        assertTrue(rememberComplete(f.host,blank.capture(999)));
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"metals",5f),f.a.hold.goods);
        assertEquals(RESTORED,attempt(current()));
        assertEquals(FINAL,f.a.hold.goods);
        assertTrue(f.a.cards().isEmpty());
    }

    @Test void reuploadedIdenticalAssetsAtNewTimestampCanFinishInterruptedReturn() throws Exception {
        var blank = moved(3);
        f.a.hold.interruptAfterDeposit = true;
        assertEquals(CONFLICT,attempt(current()));
        assertTrue(rememberComplete(f.host,blank.capture(999)));
        assertEquals(RESTORED,attempt(current()));
        assertEquals(FINAL,f.a.hold.goods);
        assertEquals(1,f.rolls.get());
    }

    @Test void newerClaimsBeforeInterruptedManifestPositionDoNotChangeItsMeaning() throws Exception {
        var blank = moved(0);
        blank.claim(blank.cards().get(2));
        assertTrue(rememberComplete(f.host,blank.capture(904)));
        f.a.hold.interruptAfterDeposit = true;
        assertEquals(CONFLICT,attempt(current()));
        assertEquals(2.75f,f.a.hold.goods.get("supplies"));
        for (var card : blank.cards()) blank.claim(card);
        assertTrue(rememberComplete(f.host,blank.capture(905)));
        f.coldRead();
        assertEquals(RESTORED,attempt(current()));
        assertEquals(FINAL,f.a.hold.goods);
        assertTrue(f.a.cards().isEmpty());
    }

    static CoopSessionState session() {
        var ids = new ArrayDeque<>(List.of("lobby","H","session"));
        var session = new CoopSessionState(ids::remove);
        session.startHost("Host");
        session.hostAcceptGuest(new CoopPlayerInfo("A","Pilot A"));
        session.hostAcceptHandshake();
        session.recordSeedLock(1L,"seed","world");
        session.releaseLobby();
        return session;
    }

    static RecordingNetService wire() {
        var net = new RecordingNetService(CoopConnectionRole.HOST);
        net.remoteSenderId = "A";
        net.connectedPeerIds.add("A");
        net.connectionGeneration = 17L;
        return net;
    }

    @Test void oldGenerationCannotUploadOrBorrowTheCurrentPeersLease() throws Exception {
        var blank = f.new Guest("A",false);
        blank.restore(f.archived("A"));
        for (var card : blank.cards()) blank.claim(card);
        f.host.put("coop.campaignId","campaign");
        var session = session();
        var net = wire();
        assertSame(f.host,Global.getSector().getPersistentData());
        var before = f.archived("A").encodeBody();
        var latest = blank.capture(901);
        var message = CoopMessages.guestSnapshot("session",7L,1000L,latest.encodeBody()).withSenderId("A");
        try (var pump = new CoopNetPump(net,session,() -> 1000L)) {
            var dispatch = CoopNetPump.class.getDeclaredMethod("dispatchOneInbound",CoopMessages.Message.class,long.class);
            dispatch.setAccessible(true);
            dispatch.invoke(pump,message,16L);
            assertEquals(before,f.archived("A").encodeBody());
            assertNull(latest("A"));
            assertEquals(UNPROVEN,attempt(DebrisHostJournal.Link.from(session,net,"A",16L)));
            dispatch.invoke(pump,message,17L);
            assertEquals(latest.encodeBody(),latest("A").encodeBody());
            assertEquals(latest.encodeBody(),f.archived("A").encodeBody());
            var link = DebrisHostJournal.Link.from(session,net,"A",17L);
            net.connectionGeneration++;
            assertEquals(UNPROVEN,attempt(link));
            assertEquals(RESTORED,attempt(DebrisHostJournal.Link.from(session,net,"A",18L)));
            assertEquals(FINAL,f.a.hold.goods);
        }
    }

    @Test void firstFragmentFromRetiredSocketCannotCompleteOnANewOne() throws Exception {
        f.host.put("coop.campaignId","campaign");
        var net = wire();
        var blank = f.new Guest("A",false);
        blank.restore(f.archived("A"));
        var snapshot = blank.capture(906);
        snapshot.setPlayerName("X".repeat(490000));
        var parts = new ArrayList<CoopMessages.Message>();
        var seq = new java.util.concurrent.atomic.AtomicLong(101);
        CoopReliableTextParts.send(CoopMessages.guestSnapshot("session",101,1000L,snapshot.encodeBody())
                .withSenderId("A"),seq::incrementAndGet,parts::add);
        assertEquals(2,parts.size());
        try (var pump = new CoopNetPump(net,session(),() -> 1000L)) {
            var dispatch = CoopNetPump.class.getDeclaredMethod("dispatchOneInbound",CoopMessages.Message.class,long.class);
            dispatch.setAccessible(true);
            dispatch.invoke(pump,parts.get(0),16L);
            dispatch.invoke(pump,parts.get(1),17L);
            assertNull(latest("A"));
            assertTrue(CoopDebrisFence.busy(f.host,"A"));
            for (var part : parts) dispatch.invoke(pump,part,17L);
            assertEquals(snapshot.encodeBody(),latest("A").encodeBody());
            assertFalse(CoopDebrisFence.busy(f.host,"A"));
        }
    }

    @Test void hostCardRepairsOnlyTheOriginalProofThenSettlesAcrossColdRead() throws Exception {
        moved(3);
        String id = f.ticket.id();
        String raw = f.proofs().put(id,"damaged");
        assertEquals(RECONCILING,f.journal.inspect(f.ticket));
        f.coldRead();
        assertEquals(MISSING_RESULT,attempt(current()));
        assertFalse(CoopDebrisFence.busy(f.host,"B"));
        var guestCard = DebrisEvidence.cards(f.a.sector.getPersistentData(),"A",false).get(0);
        assertTrue(guestCard.detail().contains(id));
        assertEquals(List.of(DebrisReturnTransfer.RECOVER),guestCard.choices());
        f.host.put("coop.campaignId","campaign");
        var sector = CareerEngineFixture.sector(f.host,new ArrayList<>());
        var channel = new CareerChannel(wire(),session(),() -> 1000L,() -> true,() -> sector);
        channel.accepted(null);
        var card = channel.cards().stream().filter(c -> c.id().equals(DebrisEvidence.PREFIX+id)).findFirst().orElseThrow();
        assertTrue(card.detail().contains(id));
        var action = card.choices().get(0);
        DebrisEvidence.request(f.host,"A",false,card,action);
        assertEquals("damaged",f.proofs().get(id));
        channel.request(card,action);
        assertTrue(channel.notice().contains("已补回"),channel.notice());
        assertEquals(raw,f.proofs().get(id));
        assertTrue(CareerBoard.table(f.host,"debrisRejectedResults").containsValue("damaged"));
        assertTrue(channel.cards().stream().noneMatch(c -> c.id().equals(card.id())));
        channel.request(card,action);
        assertTrue(channel.notice().contains("已变化"));
        assertEquals(1000f,f.a.hold.resources());
        f.coldRead();
        assertEquals(RESTORED,attempt(current()));
        assertTrue(DebrisEvidence.cards(f.a.sector.getPersistentData(),"A",false).isEmpty());
        assertEquals(FINAL,f.a.hold.goods);
        assertTrue(rememberComplete(f.host,f.a.capture(1005)));
        f.coldRead();
        assertEquals(COMMITTED,f.journal.inspect(f.ticket));
        assertEquals(1,f.rolls.get());
        assertEquals(1,CareerBoard.table(f.host,"debrisRejectedResults").size());
    }

    @Test void missingWrongOrReplacedBackupNeverUnlocksAnOrder() throws Exception {
        moved(1);
        f.host.put("coop.campaignId","campaign");
        String id = f.ticket.id();
        var raw = f.proofs().remove(id);
        var backup = CareerBoard.table(f.host,"debrisResultCopies");
        var card = DebrisEvidence.cards(f.host,"H",true).get(0);
        assertEquals(1,card.choices().size());
        backup.put(id,raw.replace("metals","ore"));
        assertTrue(DebrisEvidence.cards(f.host,"H",true).get(0).choices().isEmpty());
        DebrisEvidence.request(f.host,"H",true,card,card.choices().get(0));
        assertFalse(f.proofs().containsKey(id));
        backup.remove(id);
        assertTrue(DebrisEvidence.cards(f.host,"H",true).get(0).choices().isEmpty());
        assertEquals(MISSING_RESULT,attempt(current()));
        backup.put(id,raw);
        f.host.put("coop.campaignId","wrong");
        assertTrue(DebrisEvidence.cards(f.host,"H",true).get(0).choices().isEmpty());
        assertEquals(1000f,f.a.hold.resources());
    }

    @Test void firstUploadCannotRestoreSpentMaterialsWithAnUnrelatedRevision() throws Exception {
        var blank = f.new Guest("A",false);
        var posted = f.archived("A");
        blank.restore(posted);
        for (var card : blank.cards()) blank.claim(card);
        blank.hold.goods.put("crew",500f);
        var altered = blank.capture(950);
        assertFalse(rememberComplete(f.host,altered));
        publish("A",altered);
        assertFalse(writeInto(f.host));
        assertEquals(posted.encodeBody(),f.archived("A").encodeBody());
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertFalse(CoopDebrisFence.busy(f.host,"B"));
        blank.hold.goods.put("crew",497f);
        var correct = blank.capture(951);
        publish("A",correct);
        assertTrue(rememberComplete(f.host,correct));
        assertEquals(RESTORED,attempt(current()));
        assertEquals(FINAL,f.a.hold.goods);
    }

    @Test void missingClaimInPersonalBookNeverBecomesAPaidAward() throws Exception {
        var blank = f.new Guest("A",false);
        var posted = f.archived("A");
        blank.restore(posted);
        blank.claim(blank.cards().get(0));
        blank.sector.getPersistentData().remove("coop.career.assetCheckpoint.v2."+CareerBoard.hash("A"));
        assertFalse(rememberComplete(f.host,blank.capture(905)));
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertEquals(posted.encodeBody(),f.archived("A").encodeBody());
        assertEquals(WAIT_UPLOAD,attempt(current()));
    }

    @Test void duringDownloadNewClaimOrDamageDiscardsTheOldExport() throws Exception {
        var blank = moved(1);
        f.host.put("coop.campaignId","campaign");
        var large = blank.capture(914);
        large.setPlayerName("Z".repeat(320000));
        assertTrue(rememberComplete(f.host,large));
        var server = new CareerFleetRecovery(Global.getSector(),"campaign","H",() -> 1000L);
        var client = new CareerFleetRecovery(f.a.sector,"campaign","A",() -> 1000L);
        var card = DebrisEvidence.cards(f.a.sector.getPersistentData(),"A",false).get(0);
        var request = new ArrayDeque<Map<String,Object>>();
        var reply = new ArrayDeque<Map<String,Object>>();
        assertNotNull(client.select("A","seed",card,card.choices().get(0).id(),request::add));
        server.serve("A","seed",request.remove(),reply::add);
        var first = reply.remove();
        assertNull(client.accept("A","seed",first,request::add,() -> false));
        assertTrue(request.isEmpty());
        assertNull(client.accept("A","seed",first,request::add,() -> true));
        var next = request.remove();
        blank.claim(blank.cards().get(0));
        assertTrue(rememberComplete(f.host,blank.capture(915)));
        server.serve("A","seed",next,reply::add);
        var error = reply.remove();
        assertTrue(error.containsKey("error"));
        assertNotNull(client.accept("A","seed",error,request::add,() -> true));
        assertNull(client.accept("A","seed",first,request::add,() -> true));
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(request.isEmpty());
        assertNotNull(client.select("A","seed",card,card.choices().get(0).id(),request::add));
        server.serve("A","seed",request.remove(),reply::add);
        var last = reply.remove();
        var changed = new LinkedHashMap<>(last);
        changed.put("hash","0".repeat(64));
        assertEquals("归档校验失败",client.accept("A","seed",changed,request::add,() -> true));
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        client.select("A","seed",card,card.choices().get(0).id(),request::add);
        server.serve("A","seed",request.remove(),reply::add);
        var valid = reply.remove();
        assertTrue(client.accept("A","seed",valid,request::add,() -> true).contains("已按房主原单"));
        assertNull(client.accept("A","seed",valid,request::add,() -> true));
        assertEquals(blank.hold.goods,f.a.hold.goods);
        assertEquals(1,f.a.cards().size());
    }
}
