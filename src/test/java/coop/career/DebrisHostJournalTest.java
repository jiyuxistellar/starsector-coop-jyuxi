package coop.career;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.util.Misc;
import coop.career.DebrisHostJournal.Ticket;
import coop.career.SharedDebrisSalvageTest.Hold;
import coop.career.SharedDebrisSalvageTest.World;
import coop.net.CoopJson;
import coop.save.*;
import coop.save.CoopDebrisArchive.Materials;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.LongStream;

import static coop.career.DebrisHostJournal.Step.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.*;
import static org.junit.jupiter.api.Assertions.*;

class DebrisHostJournalTest {
    private final SettingsAPI oldSettings = Global.getSettings();
    private final SectorAPI oldSector = Global.getSector();
    private final FactoryAPI oldFactory = Global.getFactory();
    World world;
    Guest a, b;
    Ticket ticket;
    DebrisHostJournal journal;
    Map<String,Object> host;
    final AtomicInteger rolls = new AtomicInteger();


    static <T> T with(Class<T> type,T original,Map<String,Object> overrides) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},
                (o,m,args) -> overrides.containsKey(m.getName()) ? overrides.get(m.getName()) : m.invoke(original,args)));
    }

    final class Guest {
        final String id;
        final Hold hold = new Hold();
        final SectorAPI sector;
        final CampaignFleetAPI actor;
        final CareerTransfers transfers;
        Guest(String id,boolean loaded) {
            this.id = id;
            if (loaded) {
                hold.goods.put(Commodities.CREW,500f);
                hold.goods.put(Commodities.HEAVY_MACHINERY,500f);
            }
            var fixture = new CareerAssetCheckpointTest.Assets(id,0);
            actor = SharedDebrisSalvageTest.nativeSector(fixture.save,world.location,hold).getPlayerFleet();
            var fleet = with(CampaignFleetAPI.class,fixture.fleet,Map.of("getCargo",hold.cargo));
            var flags=memory(new HashMap<>());
            var manager=coop.career.fixtures.CareerEngineFixture.sector(fixture.save,new ArrayList<>()).getIntelManager();
            sector = with(SectorAPI.class,fixture.sector,Map.of("getPlayerFleet",fleet,
                    "getMemory",flags,"getMemoryWithoutUpdate",flags,"getIntelManager",manager));
            transfers = fixture.transfers;
        }
        CoopGuestSnapshot capture(long time) throws Exception {
            var image = CampaignGapRepairTest.archive(sector,id,time);
            return CoopGuestSnapshot.decodeBody(image.encodeBody());
        }
        void restore(CoopGuestSnapshot image) throws Exception {
            assertEquals(id,image.getPlayerId());
            CoopGuestFleetImage.restore(sector,CoopGuestSnapshot.decodeBody(image.encodeBody()));
        }
        List<CareerBoard.Card> cards() { return WreckLootReceipts.cards(sector,transfers,id); }
        String claim(CareerBoard.Card card) { return WreckLootReceipts.claim(sector,transfers,id,card,"CLAIM"); }
    }

    Ticket newTicket(String who,String field) {
        return new Ticket("campaign","branch-1",who,"system",field,UUID.randomUUID().toString());
    }

    private void engine() throws Exception {
        Global.setSettings(whiteSettings());
        long seed = LongStream.range(1,10_000)
            .filter(value -> Misc.getRandom(value,175).nextFloat() < .4f).findFirst().orElseThrow();
        world = new World(2);
        for (var field : world.fields) field.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED,seed);
        host = world.sector.getPersistentData();
        var h = new Hold();
        h.goods.put(Commodities.CREW,870f);
        Global.setSector(SharedDebrisSalvageTest.nativeSector(host,world.location,h));
        CareerAssetCheckpointTest.installArchiveEngine();
        var spec = new SalvageEntityGenDataSpec(new JSONObject().put("id",Entities.DEBRIS_FIELD_SHARED)
                .put("stationRole","").put("xpSalvage",0f));
        Global.setSettings(with(SettingsAPI.class,Global.getSettings(),Map.of("getColor",java.awt.Color.WHITE,"getSpec",spec)));
        var factory = Global.getFactory();
        Global.setFactory(proxy(FactoryAPI.class,(method,args) -> switch (method) {
            case "createCargo" -> new Hold().cargo;
            case "createFleetMember" -> CareerAssetCheckpointTest.flagship("temporary-ship");
            case "createPerson" -> factory.createPerson();
            default -> null;
        }));
    }

    @BeforeEach void setUp() throws Exception {
        engine();
        a = new Guest("A",true);
        b = new Guest("B",true);
        assertTrue(CoopGuestSnapshotStore.rememberComplete(host,a.capture(100)));
        assertTrue(CoopGuestSnapshotStore.rememberComplete(host,b.capture(100)));
        journal = new DebrisHostJournal(host,"campaign","branch-1");
        ticket = newTicket("A","debris");
    }
    @AfterEach void cleanUp() {
        Global.setSettings(oldSettings);
        Global.setSector(oldSector);
        Global.setFactory(oldFactory);
    }

    SectorEntityToken target(int index,boolean populated) {
        var flags = memory(new HashMap<>(Map.of(MemFlags.SALVAGE_DEBRIS_FIELD,world.fields.get(index))));
        var data = new SalvageEntityGenDataSpec.DropData();
        data.chances = 4;
        data.maxChances = 7;
        data.addCommodity(Commodities.METALS,1f);
        if (populated) {
            var extra = new Hold();
            extra.goods.put(Commodities.FUEL,.1f);
            extra.goods.put(Commodities.SUPPLIES,2.75f);
            BaseSalvageSpecial.addExtraSalvage(extra.cargo,flags,-1f);
        }
        return proxy(SectorEntityToken.class,(name,args) -> switch (name) {
            case "getMemoryWithoutUpdate" -> flags;
            case "getCustomEntityType" -> Entities.DEBRIS_FIELD_SHARED;
            case "getDropRandom" -> { rolls.incrementAndGet(); yield populated ? List.of(data) : List.of(); }
            case "getDropValue" -> List.of();
            default -> null;
        });
    }

    CoopGuestSnapshot archived(String who) { return CoopGuestSnapshotStore.lastComplete(host,who); }
    Map<String,String> proofs() { return CareerBoard.table(host,"debrisNativeResults"); }
    void stage() {
        journal.reserve(ticket,a.actor,world.field);
        assertEquals(BEFORE,journal.inspect(ticket));
        journal.calculate(ticket,a.actor,target(0,true));
        assertEquals(SEALED,journal.inspect(ticket));
        assertEquals(1000f,a.hold.resources());
        assertEquals(870,Global.getSector().getPlayerFleet().getCargo().getCrew());
        assertFalse(world.field.isScavenged());
    }

    @Test void nativeRollIsDetachedAndRecordedBeforePosting() throws Exception {
        stage();
        System.out.println("B16 native record="+proofs().get(ticket.id()));
        assertEquals(DEBIT,journal.advance(ticket));
        assertEquals(new Materials(497,489),CoopDebrisArchive.materials(archived("A")));
        assertTrue(CoopGuestFleetImage.portableSalvage(archived("A")).isEmpty());
        assertEquals(MANIFEST,journal.advance(ticket));
        assertEquals(COMMITTED,journal.advance(ticket));
        var blank = new Guest("A",false);
        blank.restore(archived("A"));
        assertEquals(3,blank.cards().size());
        assertEquals(986f,blank.hold.resources());
        assertTrue(world.field.isScavenged());
        assertEquals(1,rolls.get());
    }

    /** Round-trip strings and fleet images into fresh objects. No guest data, renderer, or engine save. */
    @SuppressWarnings("unchecked")
    void coldRead() {
        var fresh = new World(2);
        var copy = fresh.sector.getPersistentData();
        if (host.containsKey("coop.career.debrisBranch.v1"))
            copy.put("coop.career.debrisBranch.v1",host.get("coop.career.debrisBranch.v1"));
        for (String table : List.of("debrisOperations","debrisNativeResults","debrisResultCopies","debrisRejectedResults")) {
            var raw = json(CareerBoard.table(host,table));
            CoopJson.parseObject(raw).forEach((k,v) -> CareerBoard.table(copy,table).put(k,(String)v));
        }
        for (String key : List.of("coop.guestSnapshots.debrisConfirmed.v1","coop.guestSnapshots.debrisUploads.v1"))
            if (host.containsKey(key)) copy.put(key,CoopJson.parseObject(json(host.get(key))));
        var full = new LinkedHashMap<String,CoopGuestSnapshot>();
        for (String who : List.of("A","B"))
            full.put(who,CoopGuestSnapshot.decodeBody(archived(who).encodeBody()));
        copy.put("coop.guestSnapshots.lastComplete.v1",full);
        var pinned = new LinkedHashMap<String,Object>();
        for (int i=0;i<2;i++) {
            var old = world.fields.get(i);
            var next = fresh.fields.get(i);
            SharedDebrisSalvage.applyCursor(next,SharedDebrisSalvage.cursor(old,false),false);
            ((Map<String,Object>)host.get("coop.career.debrisJournalPins.v1")).forEach((key,ref) -> {
                if (old == ref) pinned.put(key,next);
            });
        }
        copy.put("coop.career.debrisJournalPins.v1",pinned);
        host = copy;
        world = fresh;
        Global.setSector(SharedDebrisSalvageTest.nativeSector(host,world.location,new Hold()));
        journal = new DebrisHostJournal(host,"campaign","branch-1");
        System.out.println("B16 H-only reload id="+ticket.id()+" step="+journal.inspect(ticket)
                +" A="+CoopDebrisArchive.materials(archived("A"))+" B="+CoopDebrisArchive.materials(archived("B"))
                +" field="+SharedDebrisSalvage.cursor(world.field,false).wire()+" nativeCalls="+rolls.get());
    }

    void finish(Ticket t) {
        assertEquals(MANIFEST,journal.advance(t));
        assertEquals(MANIFEST,journal.cancel(t));
        assertEquals(COMMITTED,journal.advance(t));
        assertEquals(COMMITTED,journal.advance(t));
        assertEquals(COMMITTED,journal.cancel(t));
    }

    private void verifyClaims(Guest returning,Ticket t,long time) throws Exception {
        String owner = returning.id;
        returning.restore(archived(owner));
        var initial = returning.cards();
        assertEquals(3,initial.size());
        for (var card : initial) assertEquals(owner,card.owner());
        assertEquals("打捞物资已入舱",returning.claim(initial.get(0)));
        assertEquals(2,returning.cards().size());
        var once = Map.copyOf(returning.hold.goods);
        returning.claim(initial.get(0));
        assertEquals(once,returning.hold.goods);
        var first = returning.capture(time);
        var original = archived(owner);
        assertTrue(CoopGuestSnapshotStore.rememberComplete(host,first));
        assertFalse(CoopGuestSnapshotStore.rememberComplete(host,original));
        coldRead();
        var second = new Guest(owner,false);
        second.restore(archived(owner));
        assertEquals(2,second.cards().size());
        for (var card : initial) second.claim(card);
        assertTrue(second.cards().isEmpty());
        var expected = Map.of("crew",497f,"heavy_machinery",489f,"metals",5f,"fuel",.1f,"supplies",2.75f);
        assertEquals(expected,second.hold.goods);
        assertTrue(CoopGuestSnapshotStore.rememberComplete(host,second.capture(time+1)));
        coldRead();
        var last = new Guest(owner,false);
        last.restore(archived(owner));
        assertTrue(last.cards().isEmpty());
        initial.forEach(last::claim);
        assertEquals(expected,last.hold.goods);
        assertEquals(COMMITTED,journal.inspect(t));
        System.out.println("B16 settled id="+t.id()+" owner="+owner+" debits=crew:3,machinery:11 refund=0"
                +" remainingCards=3,2,0,0 final="+new TreeMap<>(last.hold.goods));
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void debitLossAndLateOwnerOnOriginalOrBlankDevice(boolean blank) throws Exception {
        stage();
        assertEquals(DEBIT,journal.advance(ticket));
        assertEquals(DEBIT,journal.cancel(ticket));
        if (blank) a = null;
        coldRead();
        assertEquals(DEBIT,journal.inspect(ticket));
        var late = newTicket("B","debris");
        var visitor = new Guest("B",true);
        assertThrows(IllegalStateException.class,() -> journal.reserve(late,visitor.actor,world.field));
        finish(ticket);
        coldRead();
        verifyClaims(blank ? new Guest("A",false) : a,ticket,300);
        assertEquals(1,rolls.get());
        assertEquals(new Materials(500,500),CoopDebrisArchive.materials(archived("B")));
    }

    @Test void afterManifestNoAckColdReadNeverReissues() throws Exception {
        stage();
        journal.advance(ticket);
        assertEquals(MANIFEST,journal.advance(ticket));
        String posted = archived("A").encodeBody();
        coldRead();
        assertEquals(MANIFEST,journal.inspect(ticket));
        assertEquals(COMMITTED,journal.advance(ticket));
        assertEquals(posted,archived("A").encodeBody());
        journal.calculate(ticket,null,null);
        assertEquals(1,rolls.get());
        verifyClaims(new Guest("A",false),ticket,200);
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void missingProofQuarantinesOneFieldOtherOwnerCanSettleIndependentField(boolean corrupt) throws Exception {
        stage();
        journal.advance(ticket);
        String proof = proofs().remove(ticket.id());
        if (corrupt) proofs().put(ticket.id(),proof.replace("metals","fuel"));
        coldRead();
        assertEquals(RECONCILING,journal.cancel(ticket));
        assertEquals(RECONCILING,journal.advance(ticket));
        assertFalse(journal.restoreEvidence(ticket,proof+" "));
        assertFalse(journal.restoreEvidence(ticket,proof.replace("metals","fuel")));
        assertFalse(world.field.isScavenged());
        assertEquals(new Materials(497,489),CoopDebrisArchive.materials(archived("A")));
        var other = new Guest("B",true);
        assertThrows(IllegalStateException.class,() -> journal.reserve(newTicket("B","debris"),other.actor,world.field));
        var next = newTicket("B","debris-1");
        journal.reserve(next,other.actor,world.fields.get(1));
        journal.calculate(next,other.actor,target(1,true));
        assertEquals(DEBIT,journal.advance(next));
        finish(next);
        assertTrue(world.fields.get(1).isScavenged());
        assertFalse(world.field.isScavenged());
        assertFalse(journal.restoreEvidence(ticket,proofs().get(next.id())));
        coldRead();
        assertEquals(RECONCILING,journal.inspect(ticket));
        assertTrue(journal.restoreEvidence(ticket,proof));
        assertTrue(journal.restoreEvidence(ticket,proof));
        assertEquals(DEBIT,journal.inspect(ticket));
        finish(ticket);
        coldRead();
        verifyClaims(new Guest("A",false),ticket,300);
        verifyClaims(new Guest("B",false),next,400);
        assertEquals(2,rolls.get());
    }

    @Test void noAccidentAndVerifiedEmptyDropHaveARealReceipt() throws Exception {
        var flags = world.field.getEntity().getMemoryWithoutUpdate();
        long clean = LongStream.range(1,10_000).filter(n->Misc.getRandom(n,175).nextFloat() > .5f).findFirst().orElseThrow();
        flags.set(MemFlags.SALVAGE_SEED,clean);
        journal.reserve(ticket,a.actor,world.field);
        journal.calculate(ticket,a.actor,target(0,false));
        String original = archived("A").encodeBody();
        assertEquals(DEBIT,journal.advance(ticket));
        assertNotEquals(original,archived("A").encodeBody());
        assertEquals(new Materials(500,500),CoopDebrisArchive.materials(archived("A")));
        finish(ticket);
        coldRead();
        var blank = new Guest("A",false);
        blank.restore(archived("A"));
        assertTrue(blank.cards().isEmpty());
        assertTrue(WreckLootReceipts.captured(blank.sector,"A",ticket.site(),ticket.id()));
        assertEquals(1000f,blank.hold.resources());
        assertEquals(1,rolls.get());
        System.out.println("B16 no accident, explicit empty manifest "+proofs().get(ticket.id()));
    }

    @Test void failureInsideDetachedNativeCallCanAbortWithNoCompensation() {
        journal.reserve(ticket,a.actor,world.field);
        String before = archived("A").encodeBody();
        var real = Global.getFactory();
        try {
            Global.setFactory(proxy(FactoryAPI.class,(name,args) -> {
                assertEquals("createCargo",name);
                var row = CareerBoard.table(host,"debrisOperations").get(ticket.id());
                assertTrue(row.contains("CALCULATING_DETACHED"));
                throw new IllegalStateException("fault inside RC8 checkAccidents before loss write");
            }));
            var failure = assertThrows(IllegalStateException.class,() -> journal.calculate(ticket,a.actor,target(0,false)));
            assertTrue(failure.getMessage().contains("inside RC8"));
        } finally { Global.setFactory(real); }
        coldRead();
        assertEquals(BEFORE,journal.inspect(ticket));
        assertEquals(ABORTED,journal.cancel(ticket));
        assertEquals(ABORTED,journal.advance(ticket));
        assertEquals(before,archived("A").encodeBody());
        assertFalse(world.field.isScavenged());
        var peer = new Guest("B",true);
        var next = newTicket("B","debris");
        journal.reserve(next,peer.actor,world.field);
        journal.calculate(next,peer.actor,target(0,true));
        journal.advance(next);
        finish(next);
        assertEquals(1,rolls.get());
        assertEquals(ABORTED,journal.cancel(ticket));
        assertEquals(before,archived("A").encodeBody());
    }

    @Test void operationConflictAndWrongWorldCannotWriteOrReadResults() {
        stage();
        for (var other : List.of(new Ticket("other","branch-1","A","system","debris",ticket.id()),
                new Ticket("campaign","branch-2","A","system","debris",ticket.id()),
                new Ticket("campaign","branch-1","B","system","debris",ticket.id()),
                new Ticket("campaign","branch-1","A","system","debris-1",ticket.id()))) {
            assertThrows(IllegalStateException.class,() -> journal.reserve(other,b.actor,world.field));
            assertEquals(RECONCILING,journal.advance(other));
            assertThrows(IllegalStateException.class,() -> journal.restoreEvidence(other,proofs().get(ticket.id())));
        }
        assertThrows(IllegalStateException.class,() -> journal.reserve(newTicket("A","debris-1"),a.actor,world.fields.get(1)));
        journal.calculate(ticket,null,null);
        assertEquals(1,rolls.get());
        assertEquals(SEALED,journal.cancel(ticket));
        assertEquals(SEALED,journal.inspect(ticket));
    }

    @Test void unclaimedManifestCannotBeReplacedOrLostEvenWithANewerTimestamp() throws Exception {
        stage();
        journal.advance(ticket);
        var charged = archived("A");
        finish(ticket);
        var committed = archived("A");
        var stripped = CoopGuestSnapshot.decodeBody(charged.encodeBody());
        stripped.setCapturedAtMillis(500);
        assertFalse(CoopGuestSnapshotStore.rememberComplete(host,stripped));
        var substituted = CoopDebrisArchive.manifest(charged,ticket.id(),json(Map.of("site",ticket.site(),"assets",List.of())));
        substituted.setCapturedAtMillis(501);
        assertFalse(CoopGuestSnapshotStore.rememberComplete(host,substituted));
        assertTrue(CoopGuestSnapshotStore.conflictsWithLatestAssets(host,substituted));
        assertEquals(committed.encodeBody(),archived("A").encodeBody());
        var additional = CoopDebrisArchive.manifest(committed,UUID.randomUUID().toString(),
                json(Map.of("site","other","assets",List.of())));
        assertTrue(CoopGuestSnapshotStore.rememberComplete(host,additional));
    }

    @ParameterizedTest @ValueSource(ints={0,1,2,5,7,10,12,17})
    void matchesStockAccidentStacksDropsAndEndSeed(int sample) {
        long seed = LongStream.range(1,10_000).filter(n -> Misc.getRandom(n,175).nextFloat()<.4f)
                .skip(sample).findFirst().orElseThrow();
        world.field.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED,seed);
        stage();
        var expected = CoopJson.parseObject(proofs().get(ticket.id()));
        var rawTarget = target(0,true);
        var flags = rawTarget.getMemoryWithoutUpdate();
        flags.set(MemFlags.SALVAGE_SEED,seed);
        var text = proxy(TextPanelAPI.class,(name,args) -> null);
        var options = proxy(OptionPanelAPI.class,(name,args) -> null);
        var loot = new ArrayList<String>();
        var visual = proxy(VisualPanelAPI.class,(name,args) -> {
            if ("showLoot".equals(name)) {
                var effects = SalvageAssets.manifest((CargoAPI)args[1],"wreck-loot:"+ticket.id()+":","A");
                loot.add(json(Map.of("site",ticket.site(),"assets",effects.stream().map(CareerTransfers.Effect::wire).toList())));
            }
            return null;
        });
        var dialog = proxy(InteractionDialogAPI.class,(name,args) -> switch (name) {
            case "getInteractionTarget" -> rawTarget;
            case "getOptionPanel" -> options;
            case "getTextPanel" -> text;
            case "getVisualPanel" -> visual;
            default -> null;
        });
        var scopes = Map.of(com.fs.starfarer.api.campaign.rules.MemKeys.ENTITY,flags);
        var oldSound = Global.getSoundPlayer();
        try {
            Global.setSector(SharedDebrisSalvageTest.nativeSector(new HashMap<>(),world.location,a.hold));
            Global.setSoundPlayer(proxy(SoundPlayerAPI.class,(name,args)->null));
            for (String step : List.of("checkAccidents","performSalvage")) {
                var command = new com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageEntity();
                assertTrue(command.execute("b16Stock",dialog,Misc.tokenize(step),scopes));
            }
        } finally { Global.setSoundPlayer(oldSound); }
        assertEquals(List.of(expected.get("batch")),loot);
        assertEquals(expected.get("end"),SharedDebrisSalvage.cursor(world.field,false).wire());
        assertEquals(new Materials(500,500).minus(Materials.read(expected.get("debit"))),NativeDebrisRoll.held(a.actor));
        System.out.println("B16 stock parity RC8 seed="+seed+" after="+a.hold.goods+" cursor="+expected.get("end")
                +" manifest="+loot.get(0));
    }

    private static final class Interrupted extends RuntimeException {}

    @ParameterizedTest @ValueSource(booleans={false,true})
    void evidenceStoreInterruptionCanReadOriginalSealedResult(boolean after) {
        host.put("coop.career.debrisNativeResults.v1",new LinkedHashMap<String,String>() {
            @Override public String putIfAbsent(String id,String proof) {
                if (after) super.putIfAbsent(id,proof);
                throw new Interrupted();
            }
        });
        journal = new DebrisHostJournal(host,"campaign","branch-1");
        journal.reserve(ticket,a.actor,world.field);
        assertThrows(Interrupted.class,()->journal.calculate(ticket,a.actor,target(0,true)));
        coldRead();
        assertEquals(SEALED,journal.inspect(ticket));
        assertEquals(DEBIT,journal.advance(ticket));
        finish(ticket);
        assertEquals(1,rolls.get());
        assertEquals(new Materials(497,489),CoopDebrisArchive.materials(archived("A")));
    }

    @ParameterizedTest @ValueSource(ints={0,1,2,3})
    void interruptedCompleteImagePublishBeforeAndAfterEachPut(int where) {
        stage();
        boolean after = (where & 1) != 0;
        boolean posted = where >= 2;
        if (posted) journal.advance(ticket);
        host = new LinkedHashMap<>(host) {
            @Override public Object put(String key,Object value) {
                if (!key.equals("coop.guestSnapshots.lastComplete.v1")) return super.put(key,value);
                if (after) super.put(key,value);
                throw new Interrupted();
            }
        };
        journal = new DebrisHostJournal(host,"campaign","branch-1");
        assertThrows(Interrupted.class,() -> journal.advance(ticket));
        coldRead();
        var expected = posted ? (after ? MANIFEST : DEBIT) : (after ? DEBIT : SEALED);
        assertEquals(expected,journal.inspect(ticket));
        assertEquals(expected,journal.cancel(ticket));
        for (int i=0;i<4;i++) journal.advance(ticket);
        assertEquals(COMMITTED,journal.inspect(ticket));
        assertEquals(1,rolls.get());
        assertEquals(new Materials(497,489),CoopDebrisArchive.materials(archived("A")));
        System.out.println("B16 H archive interruption publish="+(posted?"manifest":"debit")+" afterPut="+after
                +" readback="+expected+" final=COMMITTED");
    }

    @Test void unrelatedAssetRevisionCannotBeUsedAsProofOfTheDebit() {
        stage();
        var unrelated = CoopDebrisArchive.debit(archived("A"),new Materials(3,11),UUID.randomUUID().toString());
        assertFalse(CoopGuestSnapshotStore.rememberComplete(host,unrelated));
        // Simulate out-of-band damage in a saved archive, bypassing the guarded upload API.
        host.put("coop.guestSnapshots.lastComplete.v1",Map.of("A",unrelated,"B",archived("B")));
        coldRead();
        assertEquals(RECONCILING,journal.advance(ticket));
        assertEquals(RECONCILING,journal.cancel(ticket));
        assertEquals(unrelated.encodeBody(),archived("A").encodeBody());
        assertFalse(world.field.isScavenged());
    }

    @Test void changedTerrainOrLegacyClaimCannotBeSettledFromANewResult() {
        var legacy = CareerBoard.table(host,"sharedDebris");
        legacy.put(ticket.site(),"{\"state\":\"RECONCILING\"}");
        assertThrows(IllegalStateException.class,() -> journal.reserve(ticket,a.actor,world.field));
        legacy.clear();
        stage();
        journal.advance(ticket);
        journal.advance(ticket);
        world.field.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED,992L);
        assertEquals(RECONCILING,journal.advance(ticket));
        assertFalse(world.field.isScavenged());
        assertEquals(992L,SharedDebrisSalvage.cursor(world.field,false).seed());
    }
    @Test void pendingClaimIsNotDroppedOrReplaced() {
        String id="wreck-loot:"+ticket.id()+":0";
        var pending = Map.of("claims",Map.of(id,json(Map.of("state","APPLYING","hash","a","after","7.0"))));
        var changed = Map.of("claims",Map.of(id,json(Map.of("state","APPLYING","hash","a","after","8.0"))));
        var settled = Map.of("claims",Map.of(id,json(Map.of("state","APPLIED","hash","a"))));
        var wrong = Map.of("claims",Map.of(id,json(Map.of("state","APPLIED","hash","b"))));
        assertFalse(WreckLootReceipts.hasLaterClaims(pending,pending));
        assertTrue(WreckLootReceipts.hasLaterClaims(pending,Map.of()));
        assertTrue(WreckLootReceipts.hasLaterClaims(pending,changed));
        assertTrue(WreckLootReceipts.hasLaterClaims(pending,wrong));
        assertFalse(WreckLootReceipts.hasLaterClaims(pending,settled));
        assertTrue(WreckLootReceipts.hasLaterClaims(settled,pending));
    }

    @Test void partialTerrainWriteCompletesAgainstPostedImageOnly() throws Exception {
        stage();
        journal.advance(ticket);
        journal.advance(ticket);
        String posted = archived("A").encodeBody();
        var before = SharedDebrisSalvage.cursor(world.field,false);
        world.failAfterScavenged();
        var fault = assertThrows(IllegalStateException.class,() -> journal.advance(ticket));
        assertEquals("cut after setting scavenged",fault.getMessage());
        assertEquals(before.seed(),SharedDebrisSalvage.cursor(world.field,false).seed());
        assertTrue(world.field.isScavenged());
        coldRead();
        assertEquals(MANIFEST,journal.inspect(ticket));
        assertEquals(COMMITTED,journal.advance(ticket));
        assertEquals(posted,archived("A").encodeBody());
        assertNotEquals(before.seed(),SharedDebrisSalvage.cursor(world.field,false).seed());
        assertEquals(1,rolls.get());
        verifyClaims(new Guest("A",false),ticket,200);
    }

    // The external replay harness starts a different VM for each step. Persist only H records.
    String exportHost() {
        return json(Map.of("branch",host.get("coop.career.debrisBranch.v1"),"ticket",ticket.binding(),"cursor",SharedDebrisSalvage.cursor(world.field,false).wire(),
                "pins",new ArrayList<>(((Map<?,?>)host.get("coop.career.debrisJournalPins.v1")).keySet()),
                "operations",CareerBoard.table(host,"debrisOperations"),"native",proofs(),
                "confirmed",host.getOrDefault("coop.guestSnapshots.debrisConfirmed.v1",Map.of()),
                "copies",host.getOrDefault("coop.career.debrisResultCopies.v1",Map.of()),
                "uploads",host.getOrDefault("coop.guestSnapshots.debrisUploads.v1",Map.of()),
                "snapshot",archived("A").encodeBody()));
    }

    void importHost(String saved) throws Exception {
        engine();
        assertNull(a);
        assertNull(b);
        var file = CoopJson.parseObject(saved);
        if (file.containsKey("branch")) host.put("coop.career.debrisBranch.v1",file.get("branch"));
        var binding = (List<?>)CoopJson.parse((String)file.get("ticket"));
        ticket = new Ticket("campaign","branch-1","A","system","debris",(String)binding.get(6));
        assertEquals(ticket.binding(),file.get("ticket"));
        var cursor = SharedDebrisSalvage.Cursor.read((String)file.get("cursor"));
        SharedDebrisSalvage.applyCursor(world.field,cursor,false);
        var pins = new LinkedHashMap<String,Object>();
        for (Object key : (List<?>)file.get("pins")) pins.put((String)key,world.field);
        host.put("coop.career.debrisJournalPins.v1",pins);
        CareerBoard.table(host,"debrisOperations").putAll(WreckLootReceipts.strings(file.get("operations")));
        proofs().putAll(WreckLootReceipts.strings(file.get("native")));
        host.put("coop.guestSnapshots.debrisConfirmed.v1",file.getOrDefault("confirmed",Map.of()));
        CareerBoard.table(host,"debrisResultCopies").putAll(WreckLootReceipts.strings(file.getOrDefault("copies",Map.of())));
        host.put("coop.guestSnapshots.debrisUploads.v1",file.getOrDefault("uploads",Map.of()));
        var image = CoopGuestSnapshot.decodeBody((String)file.get("snapshot"));
        host.put("coop.guestSnapshots.lastComplete.v1",Map.of("A",image));
        journal = new DebrisHostJournal(host,"campaign","branch-1");
    }

    void restartStep(String mode) throws Exception {
        if ("charge".equals(mode)) {
            stage();
            assertEquals(DEBIT,journal.advance(ticket));
            assertEquals(1,rolls.get());
            assertTrue(CoopGuestFleetImage.portableSalvage(archived("A")).isEmpty());
        } else {
            var blank = new Guest("A",false);
            if ("resume".equals(mode)) {
                assertEquals(DEBIT,journal.inspect(ticket));
                finish(ticket);
                blank.restore(archived("A"));
                assertEquals(3,blank.cards().size());
                var card = blank.cards().get(0);
                blank.claim(card);
                blank.claim(card);
                assertEquals(2,blank.cards().size());
                assertEquals(5f,blank.hold.goods.get("metals"));
                assertTrue(CoopGuestSnapshotStore.rememberComplete(host,blank.capture(200)));
            } else {
                assertEquals("finish",mode);
                assertEquals(COMMITTED,journal.advance(ticket));
                assertEquals(COMMITTED,journal.cancel(ticket));
                blank.restore(archived("A"));
                assertEquals(2,blank.cards().size());
                for (var card : blank.cards()) { blank.claim(card); blank.claim(card); }
                assertTrue(blank.cards().isEmpty());
                assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"metals",5f,"fuel",.1f,"supplies",2.75f),
                        blank.hold.goods);
                assertTrue(CoopGuestSnapshotStore.rememberComplete(host,blank.capture(300)));
                System.out.println("B16 final resources="+new TreeMap<>(blank.hold.goods));
            }
            assertEquals(0,rolls.get());
            assertTrue(world.field.isScavenged());
        }
        assertEquals(new Materials(497,489),CoopDebrisArchive.materials(archived("A")));
        System.out.println("B16 isolated VM pid="+ProcessHandle.current().pid()+" mode="+mode
                +" ticket="+ticket.id()+" state="+journal.inspect(ticket)+" rolls="+rolls.get()
                +" cursor="+SharedDebrisSalvage.cursor(world.field,false).wire());
    }
}
