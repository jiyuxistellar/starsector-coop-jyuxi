package coop.career;

import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.save.CoopGuestSnapshotStore.*;
import static org.junit.jupiter.api.Assertions.*;

class DebrisCargoFenceTest {
    private final DebrisHostJournalTest f = new DebrisHostJournalTest();

    @BeforeEach void open() throws Exception {
        clear();
        f.setUp();
        var save = f.a.sector.getPersistentData();
        save.put("coop.localPlayerId","A");
        save.put("coop.campaignId","campaign");
        save.put("coop.seedString","seed");
    }

    @AfterEach void close() {
        clear();
        f.cleanUp();
    }

    @Test void latePacketDuringCalculationMustNotReplaceTheInput() throws Exception {
        f.stage();
        var delayed = f.a.capture(500);
        assertFalse(rememberComplete(f.host, delayed));
        assertEquals(SEALED, f.journal.inspect(f.ticket));
    }

    @Test void autosaveDuringDebitSkipsAAndPersistsB() throws Exception {
        f.stage();
        assertEquals(DEBIT, f.journal.advance(f.ticket));
        var other = f.b.capture(400);
        publish("B",other);
        publish("A",f.a.capture(500));
        assertTrue(writeInto(f.host));
        assertEquals(other,archived(f.host,"B",false));
        assertNull(archived(f.host,"A",false));
        assertNotEquals("A",((CoopGuestSnapshot)f.host.get(PERSISTENT_KEY)).getPlayerId());
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
    }

    @Test void latePacketAfterCommitCannotRepopulateLegacyOrActiveSlot() throws Exception {
        var old = f.a.capture(600);
        f.stage();
        assertEquals(DEBIT,f.journal.advance(f.ticket));
        f.finish(f.ticket);
        publish("A",old);
        assertFalse(writeInto(f.host));
        assertEquals(f.archived("A"),archived(f.host,"A",false));
        assertEquals(f.archived("A"),f.host.get(PERSISTENT_KEY));
        assertTrue(conflictsWithLatestAssets(f.host,old));
    }

    private void hold() {
        f.journal.reserve(f.ticket,f.a.actor,f.world.field);
        f.journal.holdGuest(f.ticket,f.a.sector,"A");
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
    }

    private void commit() {
        f.stage();
        assertFalse(sync());
        assertEquals(DEBIT,f.journal.advance(f.ticket));
        assertFalse(sync());
        f.finish(f.ticket);
    }

    private boolean sync() { return f.journal.syncGuest(f.ticket,f.a.sector,"A"); }

    @Test void f07OriginalReceiptCardThroughHostPullAndGuestAckAfterColdRead() throws Exception {
        hold(); commit(); f.coldRead();
        f.host.put("coop.campaignId","campaign");
        var host=new CareerFleetRecovery(f.world.sector,"campaign","host",()->1000);
        var guest=new CareerFleetRecovery(f.a.sector,"campaign","A",()->1000);
        var save=f.a.sector.getPersistentData();
        save.remove("coop.guestSnapshots.debrisHold.v1");
        var card=host.hostCards("A","seed").stream().filter(c->DebrisReturnTransfer.SLOT.equals(c.id()))
                .findFirst().orElseThrow();
        assertEquals(f.ticket.id(),card.target());
        assertTrue(host.hostCards("B","seed").stream().noneMatch(c->card.target().equals(c.target())));
        String choice=card.choices().get(0).id();
        var asks=new ArrayDeque<Map<String,Object>>();
        var answers=new ArrayDeque<Map<String,Object>>();
        assertNull(guest.select("B","seed",card,choice,asks::add));
        String notice=guest.select("A","seed",card,choice,asks::add);
        assertNotNull(notice);
        assertNull(guest.select("A","seed",card,choice,asks::add));
        String applied=null;
        for (int i=0;i<1024 && !asks.isEmpty();i++){
            var query=asks.remove();
            host.serve("A","seed",query,answers::add,()->true);
            var reply=answers.remove();
            assertNull(guest.accept("A","seed",reply,asks::add,()->false));
            applied=guest.accept("A","seed",reply,asks::add,()->true);
            assertNull(guest.accept("A","seed",reply,asks::add,()->true));
        }
        assertNotNull(applied);
        assertTrue(applied.contains("已按"),applied);
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f),f.a.hold.goods);
        assertEquals(3,f.a.cards().size());
        for (var line:f.a.cards()){f.a.claim(line);f.a.claim(line);}
        assertTrue(f.a.cards().isEmpty());
        assertTrue(notice.contains("货舱"),notice);
    }

    // V2-j2. A restarted from its exact previous save, H saved between debit and manifest.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"prior","interrupt","drift","purchase","fork","unrelated","stale","double",
            "observed","observedInterrupted","foreignHead","otherParent","walletConflict","twoSteps","changedOwner"})
    void oneSupplyLegBeforeNativeReservation(String mode) throws Exception {
        var save=f.a.sector.getPersistentData();
        String key="coop.recovery.cargoRevision."+coop.handshake.CoopChecksum.sha256Text("A");
        String item=mode.equals("unrelated")?"fuel":"supplies";
        var stock=f.a.hold.goods;
        stock.put(item,115f);
        assertTrue(rememberComplete(f.host,f.a.capture(110)));
        Object prior=save.get(key); assertNotNull(prior);
        if(mode.equals("double")){stock.put(item,114.5f);assertTrue(rememberComplete(f.host,f.a.capture(115)));}
        stock.put(item,mode.equals("purchase")?116f:114f);
        assertTrue(rememberComplete(f.host,f.a.capture(120)));
        hold();commit();f.coldRead();
        f.host.put("coop.campaignId","campaign");
        var offer=DebrisReturnTransfer.offer(f.host,"campaign","seed","A",f.ticket.id());
        assertNotNull(offer);
        save.remove("coop.guestSnapshots.debrisHold.v1");
        stock.put(item,115f);
        if(mode.equals("fork"))f.a.capture(200);else save.put(key,prior);
        if(mode.equals("drift"))stock.put("ore",1f);
        f.a.hold.interruptAfterLoss=mode.equals("interrupt");
        if (List.of("observed","observedInterrupted","foreignHead","otherParent","walletConflict","twoSteps","changedOwner").contains(mode)) {
            if(mode.equals("otherParent")){
                stock.put("fuel",1f);f.a.capture(186);stock.remove("fuel");f.a.capture(187);
            }
            if(mode.equals("twoSteps")){stock.put(item,114.5f);f.a.capture(199);}
            stock.put(item,114f);
            f.a.capture(201);
            if(mode.equals("foreignHead")){
                var row=(Map<?,?>)save.get(key);
                var path=new ArrayList<Object>((List<?>)row.get("path"));
                path.set(path.size()-1,UUID.randomUUID().toString());
                save.put(key,Map.of("path",path,"inventory",row.get("inventory")));
            }
            if(mode.equals("walletConflict"))f.a.hold.credits.set(15f);
            if(mode.equals("changedOwner"))save.put("coop.localPlayerId","B");
            if(mode.equals("observedInterrupted"))f.a.hold.interruptAfterLoss=true;
        }
        var old=Map.copyOf(stock);
        var answer=DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),offer.wire(),()->!mode.equals("stale"),DebrisNativeResume::restorePosted);
        if(!List.of("prior","interrupt","observed","observedInterrupted").contains(mode)){
            assertTrue(answer.contains("仍需"));assertEquals(old,stock);assertFalse(CoopDebrisCargo.localHold(save));return;
        }
        if(mode.equals("interrupt") || mode.equals("observedInterrupted")){
            assertTrue(answer.contains("仍需"));assertEquals(114f,stock.get(item));
            assertTrue(CoopDebrisCargo.localHold(save));
            answer=DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),offer.wire(),()->true);
        }
        assertTrue(answer.contains("已按"),answer);
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"supplies",114f),stock);
        assertFalse(CoopDebrisCargo.localHold(save));assertEquals(3,f.a.cards().size());
        var once=Map.copyOf(stock);
        assertTrue(DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),offer.wire(),()->true,DebrisNativeResume::restorePosted).contains("仍需"));
        assertEquals(once,stock);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"one","many","interruption","fuelSwap","roundTrip","headSwap","credits","noProof"})
    void lateOriginalAfterAnotherSeatVisitedDoesNotRestoreSpentSupplies(String mode) throws Exception {
        var save=f.a.sector.getPersistentData();
        String key="coop.recovery.cargoRevision."+coop.handshake.CoopChecksum.sha256Text("A");
        var stock=f.a.hold.goods;
        stock.put("supplies",52f);assertTrue(rememberComplete(f.host,f.a.capture(110)));
        Object prior=save.get(key);
        stock.put("supplies",51f);assertTrue(rememberComplete(f.host,f.a.capture(120)));
        hold();commit();f.coldRead();f.host.put("coop.campaignId","campaign");
        var offer=DebrisReturnTransfer.offer(f.host,"campaign","seed","A",f.ticket.id());
        save.remove("coop.guestSnapshots.debrisHold.v1");
        save.put(key,prior);stock.put("supplies",52f);
        if(mode.equals("fuelSwap")){stock.put("fuel",1f);f.a.capture(180);stock.remove("fuel");f.a.capture(181);}
        if(mode.equals("roundTrip")){stock.put("supplies",53f);f.a.capture(180);stock.put("supplies",52f);f.a.capture(181);}
        if(!mode.equals("one")){stock.put("supplies",51f);f.a.capture(200);}
        stock.put("supplies",50f);f.a.capture(201);
        if(mode.equals("credits"))f.a.hold.credits.set(19);
        if(mode.equals("headSwap") || mode.equals("noProof")){
            var row=(Map<?,?>)save.get(key);
            var path=new ArrayList<Object>((List<?>)row.get("path"));
            path.set(mode.equals("headSwap")?path.size()-1:0,UUID.randomUUID().toString());
            save.put(key,Map.of("path",path,"inventory",row.get("inventory")));
        }
        var old=Map.copyOf(stock);
        f.a.hold.interruptAfterLoss=mode.equals("interruption");
        String answer=DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),offer.wire(),()->true,DebrisNativeResume::restorePosted);
        if(!Set.of("one","many","interruption").contains(mode)){
            assertTrue(answer.contains("仍需"));assertEquals(old,stock);assertFalse(CoopDebrisCargo.localHold(save));return;
        }
        if(mode.equals("interruption")){
            assertTrue(CoopDebrisCargo.localHold(save));
            answer=DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),offer.wire(),()->true);
        }
        assertTrue(answer.contains("已按"),answer);
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"supplies",50f),stock);
        assertEquals(3,f.a.cards().size());
        var once=Map.copyOf(stock);
        assertTrue(DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),offer.wire(),()->true,DebrisNativeResume::restorePosted).contains("仍需"));
        assertEquals(once,stock);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"multi","interrupt","empty","fuel","fraction","increased","lease","credits","single"})
    void d17e1ProvenSupplyTransitionsThroughArchiveAndDoubleClaim(String mode) throws Exception {
        var save=f.a.sector.getPersistentData();
        String key="coop.recovery.cargoRevision."+coop.handshake.CoopChecksum.sha256Text("A");
        var stock=f.a.hold.goods;
        stock.put("supplies",52f);assertTrue(rememberComplete(f.host,f.a.capture(110)));
        Object parent=save.get(key);
        stock.put("supplies",51f);assertTrue(rememberComplete(f.host,f.a.capture(120)));
        hold();commit();f.coldRead();f.host.put("coop.campaignId","campaign");
        var offer=DebrisReturnTransfer.offer(f.host,"campaign","seed","A",f.ticket.id());
        save.remove("coop.guestSnapshots.debrisHold.v1");
        save.put(key,parent);stock.put("supplies",52f);
        if(!Set.of("single","credits","lease").contains(mode)){
            stock.put("supplies",switch(mode){case "increased"->43f;case "fraction"->49.5f;default->49f;});
            if(mode.equals("fuel"))stock.put("fuel",1f);
            f.a.capture(201);stock.remove("fuel");
            stock.put("supplies",46f);f.a.capture(202);
        }
        float last=mode.equals("empty")?0f:45f;
        if(last==0)stock.remove("supplies");else stock.put("supplies",last);
        f.a.capture(203);
        var original=Map.copyOf(stock);
        f.a.hold.interruptAfterLoss=mode.equals("interrupt");
        String answer=DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),offer.wire(),()->true,
                (sector,posted,op,loss,active)->DebrisNativeResume.restorePosted(sector,posted,op,loss,()->{
                    if(mode.equals("credits"))f.a.hold.credits.set(23);
                    return !mode.equals("lease") && active.getAsBoolean();
                }));
        if(Set.of("fuel","fraction","increased","lease","credits").contains(mode)){
            assertTrue(answer.contains("仍需"),answer);assertEquals(original,stock);
            assertFalse(CoopDebrisCargo.localHold(save));assertTrue(f.a.cards().isEmpty());return;
        }
        if(mode.equals("interrupt")){
            assertTrue(CoopDebrisCargo.localHold(save));
            answer=DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),offer.wire(),()->true);
        }
        assertTrue(answer.contains("已按"),answer);assertEquals(3,f.a.cards().size());
        assertEquals(last,stock.getOrDefault("supplies",0f));assertEquals(489f,stock.get("heavy_machinery"));
        assertTrue(rememberComplete(f.host,f.a.capture(501)));
        for (var card : f.a.cards()) { f.a.claim(card); f.a.claim(card); }
        assertEquals(last+2.75f,stock.get("supplies"));assertEquals(489f,stock.get("heavy_machinery"));
        assertTrue(rememberComplete(f.host,f.a.capture(502)));
        var once=Map.copyOf(stock);
        for(int i=0;i<2;i++){
            f.coldRead();f.host.put("coop.campaignId","campaign");
            assertNotNull(f.archived("A"));
            assertTrue(DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),offer.wire(),()->true,DebrisNativeResume::restorePosted).contains("仍需"));
            assertEquals(once,stock);assertEquals(1,f.rolls.get());
        }
    }

    @Test void originalPairedArchiveRequiresExactCargoAndDoesNotChargeTwice() throws Exception {
        hold();commit();f.coldRead();
        f.host.put("coop.campaignId","campaign");
        var offer=DebrisReturnTransfer.offer(f.host,"campaign","seed","A",f.ticket.id());
        assertNotNull(offer);
        var save=f.a.sector.getPersistentData();
        save.remove("coop.guestSnapshots.debrisHold.v1");
        assertFalse(CoopDebrisCargo.localHold(save));
        f.a.hold.goods.put("ore",2f);
        assertTrue(DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),offer.wire(),()->true,DebrisNativeResume::restorePosted).contains("仍需"));
        assertFalse(CoopDebrisCargo.localHold(save));
        f.a.hold.goods.remove("ore");
        assertTrue(DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),offer.wire(),()->true,DebrisNativeResume::restorePosted).contains("已按"));
        assertTrue(DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),offer.wire(),()->true,DebrisNativeResume::restorePosted).contains("仍需"));
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f),f.a.hold.goods);
        assertEquals(3,f.a.cards().size());
    }

    @Test void originalDeviceOnlyProjectsLossOnceThenClaimsTheSameBatches() throws Exception {
        hold();
        f.journal.holdGuest(f.ticket,f.a.sector,"A");
        commit();
        f.coldRead();
        assertTrue(sync());
        assertFalse(sync());
        assertFalse(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f),f.a.hold.goods);
        assertEquals(3,f.a.cards().size());
        var after = f.a.capture(501);
        assertTrue(rememberComplete(f.host,after));
        for (var card : f.a.cards()) { f.a.claim(card); f.a.claim(card); }
        assertTrue(rememberComplete(f.host,f.a.capture(502)));
        assertFalse(rememberComplete(f.host,after));
        assertTrue(f.a.cards().isEmpty());
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"metals",5f,"fuel",.1f,"supplies",2.75f),f.a.hold.goods);
        System.out.println("B16 guest double claim + stale receipt rejected "+new TreeMap<>(f.a.hold.goods));
    }

    @Test void guestInterruptedAfterFirstPhysicalWriteRestartsWithoutSecondCrewLoss() throws Exception {
        hold();
        commit();
        f.a.hold.interruptAfterLoss = true;
        var error = assertThrows(IllegalStateException.class,this::sync);
        assertTrue(error.getMessage().contains("interruption"));
        assertEquals(Map.of("crew",497f,"heavy_machinery",500f),f.a.hold.goods);
        assertTrue(f.a.cards().isEmpty());
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        var old = f.a;
        var resumed = f.new Guest("A",false);
        resumed.sector.getPersistentData().putAll(old.sector.getPersistentData());
        resumed.hold.goods.putAll(old.hold.goods);
        f.a = resumed;
        f.coldRead();
        CoopGuestFleetImage.recordCargoChange(f.a.sector,"A");
        assertTrue(sync());
        assertFalse(sync());
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f),f.a.hold.goods);
        assertEquals(3,f.a.cards().size());
        assertTrue(rememberComplete(f.host,f.a.capture(555)));
    }

    @Test void originalGuestRejectsAnotherActorSaveOrSeed() {
        f.journal.reserve(f.ticket,f.a.actor,f.world.field);
        assertThrows(IllegalStateException.class,() -> f.journal.holdGuest(f.ticket,f.a.sector,"B"));
        var data = f.a.sector.getPersistentData();
        for (String key : List.of("coop.seedString","coop.campaignId","coop.localPlayerId")) {
            Object old = data.put(key,"wrong");
            assertThrows(IllegalStateException.class,() -> f.journal.holdGuest(f.ticket,f.a.sector,"A"));
            data.put(key,old);
        }
        hold();
        commit();
        assertFalse(f.journal.syncGuest(f.ticket,f.a.sector,"B"));
        assertThrows(IllegalStateException.class,() ->
                new DebrisHostJournal(f.host,"campaign","branch-2").syncGuest(f.ticket,f.a.sector,"A"));
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(sync());
    }

    @Test void abortReleasesExactlyTheOriginalGuestWithNoRefund() {
        hold();
        assertFalse(sync());
        assertTrue(conflictsWithLatestAssets(f.host,f.archived("A")));
        assertFalse(conflictsWithLatestAssets(f.host,f.archived("B")));
        assertEquals(ABORTED,f.journal.cancel(f.ticket));
        assertTrue(sync());
        assertFalse(sync());
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(f.a.cards().isEmpty());
    }

    @Test void pendingMarketOrAnotherItemPreventsGuestAdmission() {
        f.journal.reserve(f.ticket,f.a.actor,f.world.field);
        var data = f.a.sector.getPersistentData();
        data.put("coop.marketCommodityCheckouts.local.v1",Map.of("pending","SUBMIT"));
        assertThrows(IllegalStateException.class,() -> f.journal.holdGuest(f.ticket,f.a.sector,"A"));
        data.remove("coop.marketCommodityCheckouts.local.v1");
        f.a.hold.goods.put("ore",1f);
        assertThrows(IllegalStateException.class,() -> f.journal.holdGuest(f.ticket,f.a.sector,"A"));
        assertFalse(CoopDebrisCargo.localHold(data));
        assertEquals(BEFORE,f.journal.inspect(f.ticket));
    }

    @Test void f08HeldSupplySpentNeverReappearsEvenAfterPhysicalInterruption() throws Exception {
        f.a.hold.goods.put("supplies",125f);
        CoopGuestFleetImage.recordCargoChange(f.a.sector,"A");
        assertTrue(rememberComplete(f.host,f.a.capture(102)));
        f.ticket=f.newTicket("A","debris");
        hold();commit();f.coldRead();
        f.a.hold.goods.put("supplies",126f);
        assertThrows(IllegalStateException.class,this::sync);
        f.a.hold.goods.put("supplies",124f);
        f.a.hold.interruptAfterLoss=true;
        var ex=assertThrows(IllegalStateException.class,this::sync);
        assertTrue(ex.getMessage().contains("interruption"),ex.getMessage());
        f.coldRead();assertTrue(sync());assertFalse(sync());
        assertEquals(124f,f.a.hold.goods.get("supplies"));assertEquals(489f,f.a.hold.goods.get("heavy_machinery"));
        assertEquals(497f,f.a.hold.goods.get("crew"));
        assertTrue(rememberComplete(f.host,f.a.capture(503)));
        for (var card:f.a.cards()){f.a.claim(card);f.a.claim(card);}
        assertTrue(rememberComplete(f.host,f.a.capture(504)));
        assertEquals(126.75f,f.a.hold.goods.get("supplies"));
    }

    @Test void unrelatedDriftOrCoincidentPartialDebitBeforeIntentIsNeverOverwritten() {
        hold();
        commit();
        f.a.hold.goods.put("ore",1f);
        assertThrows(IllegalStateException.class,this::sync);
        assertEquals(1f,f.a.hold.goods.remove("ore"));
        f.a.hold.goods.put("crew",497f);
        assertThrows(IllegalStateException.class,this::sync);
        assertEquals(500f,f.a.hold.goods.get("heavy_machinery"));
        assertTrue(f.a.cards().isEmpty());
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
    }

    @Test void changeThenRestoreSameAmountsBeforeHoldStillHasWrongAncestry() {
        f.a.hold.goods.put("ore",1f);
        CoopGuestFleetImage.recordCargoChange(f.a.sector,"A");
        f.a.hold.goods.remove("ore");
        CoopGuestFleetImage.recordCargoChange(f.a.sector,"A");
        f.journal.reserve(f.ticket,f.a.actor,f.world.field);
        assertThrows(IllegalStateException.class,() -> f.journal.holdGuest(f.ticket,f.a.sector,"A"));
        assertEquals(1000f,f.a.hold.resources());
    }

    @Test void corruptedResultOrLocalRecordCannotDebitOrUnlock() {
        hold();
        commit();
        var raw = f.proofs().remove(f.ticket.id());
        assertFalse(sync());
        assertTrue(f.journal.restoreEvidence(f.ticket,raw));
        var save = f.a.sector.getPersistentData();
        var key = "coop.guestSnapshots.debrisHold.v1";
        save.put(key,((String)save.get(key)).replace("HELD","CREW"));
        assertThrows(IllegalStateException.class,this::sync);
        assertTrue(CoopDebrisCargo.localHold(save));
        assertEquals(1000f,f.a.hold.resources());
    }

    @Test void pendingTransferAndRecoveryRemainLocalToOwner() throws Exception {
        hold();
        var effect = new CareerTransfers.Effect("reward","A","CREDITS","","",100);
        var receipts = new LinkedHashMap<String,String>();
        assertEquals("PENDING",f.a.transfers.apply("A",effect,f.a.sector.getPlayerFleet(),receipts));
        assertTrue(receipts.isEmpty());
        assertFalse(CoopSaveCheckpoint.engineTarget(f.a.sector).canAutosaveNow());
        assertThrows(IllegalStateException.class,() -> f.a.restore(f.archived("A")));
        assertTrue(rememberComplete(f.host,f.b.capture(400)));
        assertFalse(CoopDebrisCargo.localHold(f.host));
        assertEquals(ABORTED,f.journal.cancel(f.ticket));
        assertTrue(sync());
        assertEquals("APPLIED",f.a.transfers.apply("A",effect,f.a.sector.getPlayerFleet(),receipts));
        assertEquals(100f,f.a.hold.credits.get());
    }

    @Test void pendingNewerImageCannotBeDiscardedToAcquireLock() throws Exception {
        var live = f.a.capture(200);
        publish("A",live);
        assertThrows(IllegalStateException.class,() -> f.journal.reserve(f.ticket,f.a.actor,f.world.field));
        assertSame(live,latest("A"));
        assertTrue(writeInto(f.host));
        hold();
        assertNull(latest("A"));
    }

    @Test void unsealedOrOutOfOrderArchiveIsRefused() {
        hold();
        var source = f.archived("A");
        String from = CoopDebrisArchive.fingerprint(source);
        assertFalse(postDebris(f.host,f.ticket.id(),f.ticket.binding(),from,source,false));
        f.stage();
        assertFalse(postDebris(f.host,f.ticket.id(),f.ticket.binding(),from,source,false));
        assertFalse(postDebris(f.host,f.ticket.id(),f.ticket.binding(),from,source,true));
        assertEquals(SEALED,f.journal.inspect(f.ticket));
    }

    @Test void checkpointReportsDeferredThenSavedOnceAfterResumingDebit() throws Exception {
        var cp = new CoopSaveCheckpoint();
        var reports = new ArrayList<String>();
        cp.setResultReporter((id,outcome,wait) -> { reports.add(outcome); return true; });
        cp.onCheckpointReceived(1L,CoopSaveCheckpoint.REASON_HOST_SAVE,1000L);
        var stale = f.a.capture(503);
        hold();
        f.stage();
        assertEquals(DEBIT,f.journal.advance(f.ticket));
        assertFalse(cp.tick(CoopSaveCheckpoint.engineTarget(f.a.sector),7000L));
        assertEquals(List.of(coop.net.CoopMessages.CHECKPOINT_RESULT_DEFERRED),reports);
        publish("A",stale);
        publish("B",f.b.capture(301));
        assertTrue(writeInto(f.host));
        f.coldRead();
        f.finish(f.ticket);
        assertTrue(sync());
        var calls = new ArrayList<Long>();
        var target = new CoopSaveCheckpoint.AutosaveTarget() {
            public boolean canAutosaveNow() { return !CoopDebrisCargo.localHold(f.a.sector.getPersistentData()); }
            public void autosave() { calls.add(1L); }
        };
        assertTrue(cp.tick(target,7100L));
        assertFalse(cp.tick(target,7200L));
        assertEquals(List.of(1L),calls);
        assertEquals(List.of(coop.net.CoopMessages.CHECKPOINT_RESULT_DEFERRED,
                coop.net.CoopMessages.CHECKPOINT_RESULT_SAVED),reports);
    }

    @Test void pairedOwnerIsBusyUntilHostAcceptsCompleteGuestUpload() throws Exception {
        var old = f.a.capture(900);
        hold();
        commit();
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertFalse(CoopDebrisFence.busy(f.host,"B"));
        assertFalse(rememberComplete(f.host,old));
        assertFalse(freezeDebris(f.host,f.archived("A")));
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        f.coldRead();
        assertTrue(sync());
        var fresh = f.a.capture(901);
        publish("A",fresh);
        assertTrue(writeInto(f.host));
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertTrue(rememberComplete(f.host,fresh));
        f.coldRead();
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
        String missing = f.proofs().remove(f.ticket.id());
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertFalse(rememberComplete(f.host,fresh));
        assertFalse(CoopDebrisFence.busy(f.host,"B"));
        f.proofs().put(f.ticket.id(),missing);
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
    }

    @Test void secondLossCanAlsoBeInterruptedWithoutLosingBothAmountsAgain() throws Exception {
        hold();
        commit();
        for (int i = 0; i < 2; i++) {
            f.a.hold.interruptAfterLoss = true;
            var failure = assertThrows(IllegalStateException.class,this::sync);
            assertTrue(failure.getMessage().contains("interruption"));
            assertTrue(f.a.cards().isEmpty());
            assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
            assertEquals(497f,f.a.hold.goods.get("crew"));
            assertEquals(i == 0 ? 500f : 489f,f.a.hold.goods.get("heavy_machinery"));
            f.coldRead();
        }
        assertTrue(sync());
        assertTrue(rememberComplete(f.host,f.a.capture(700)));
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f),f.a.hold.goods);
        assertEquals(3,f.a.cards().size());
        assertEquals(1,f.rolls.get());
    }

    @Test void zeroDebitAndEmptyManifestStillRequireTheirOwnVersion() throws Exception {
        var flags = f.world.field.getEntity().getMemoryWithoutUpdate();
        long seed = java.util.stream.LongStream.range(1,10_000)
                .filter(n -> com.fs.starfarer.api.util.Misc.getRandom(n,175).nextFloat() > .5f).findFirst().orElseThrow();
        flags.set(com.fs.starfarer.api.impl.campaign.ids.MemFlags.SALVAGE_SEED,seed);
        var original = f.a.capture(500);
        hold();
        f.journal.calculate(f.ticket,f.a.actor,f.target(0,false));
        assertEquals(DEBIT,f.journal.advance(f.ticket));
        f.finish(f.ticket);
        assertFalse(rememberComplete(f.host,original));
        assertTrue(sync());
        assertFalse(sync());
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(f.a.cards().isEmpty());
        assertTrue(WreckLootReceipts.captured(f.a.sector,"A",f.ticket.site(),f.ticket.id()));
        assertTrue(rememberComplete(f.host,f.a.capture(800)));
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
    }

    @Test void blankGuestCanConfirmWithTheSameIdentityWithoutOldGuestCache() throws Exception {
        var old = f.a.capture(900);
        hold();
        commit();
        f.coldRead();
        var blank = f.new Guest("A",false);
        blank.restore(f.archived("A"));
        assertEquals(3,blank.cards().size());
        assertFalse(rememberComplete(f.host,old));
        assertTrue(rememberComplete(f.host,blank.capture(901)));
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
        for (var card : blank.cards()) blank.claim(card);
        assertTrue(rememberComplete(f.host,blank.capture(902)));
        assertFalse(sync());
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        assertFalse(rememberComplete(f.host,old));
        assertEquals(1,f.rolls.get());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"CREW","MACHINERY","MANIFEST","RELEASE","OK"})
    void b16UnrecordedStageCannotAdvanceOrReportSuccess(String stop) throws Exception {
        hold();commit();f.coldRead();f.host.put("coop.campaignId","campaign");
        var offer=DebrisReturnTransfer.offer(f.host,"campaign","seed","A",f.ticket.id());
        assertNotNull(offer);
        String k="coop.guestSnapshots.debrisHold.v1";
        var copy=new LinkedHashMap<String,Object>(f.a.sector.getPersistentData()) {
            boolean blocked;
            @Override public Object put(String name,Object value) {
                if(!blocked && k.equals(name) && stop.equals(CoopDebrisFence.checked((String)value).get("phase"))) {
                    blocked=true;return get(name);
                }
                return super.put(name,value);
            }
            @Override public Object remove(Object name) {
                if(!blocked && k.equals(name) && stop.equals("RELEASE")){blocked=true;return get(name);}
                return super.remove(name);
            }
        };
        var sector=DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.SectorAPI.class,
                f.a.sector,Map.of("getPersistentData",copy));
        java.util.function.Supplier<String> apply=()->DebrisReturnTransfer.apply(sector,"campaign","seed","A",
                f.ticket.id(),offer.wire(),()->true);
        String status=apply.get();
        if(!stop.equals("OK")){
            assertTrue(copy.blocked);
            assertTrue(status.contains("仍需"),status);
            assertTrue(copy.containsKey(k));
            var cargo=f.a.hold.goods;
            if(stop.equals("CREW"))assertEquals(500f,cargo.get("crew"));
            if(stop.equals("CREW")||stop.equals("MACHINERY"))assertEquals(500f,cargo.get("heavy_machinery"));
            status=apply.get();
        }
        assertTrue(status.contains("已按"),status);assertFalse(copy.containsKey(k));
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f),f.a.hold.goods);
        assertTrue(apply.get().contains("仍需"));
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f),f.a.hold.goods);
        assertEquals(1,f.rolls.get());
    }
}
