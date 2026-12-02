package coop.rewards;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.listeners.ExtraSalvageShownListener;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import coop.career.CoopEncounterRounds;
import coop.combat.CoopBattleIdentity;
import coop.combat.CoopBattleResult;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.rewards.CoopSharedRewardServiceTest.api;
import static coop.rewards.CoopSharedRewardServiceTest.loot;
import static coop.rewards.CoopSharedRewardServiceTest.stack;
import static coop.rewards.CoopD11AHRewardAuthorityTest.body;
import static org.junit.jupiter.api.Assertions.*;

class CoopFixedNpcSalvageTest {
    @Test
    void stockSourcesAreConsumedOnceAfterNativeObservationAndSealedWinningReturn() {
        try (var fixture = new Fixture()) {
            fixture.scope();
            fixture.report("observer");
            fixture.sealRound();
            fixture.host.tick();
            assertEquals(0, fixture.callbacks.get());
            assertTrue(fixture.memory.contains(BaseSalvageSpecial.EXTRA_SALVAGE));
            assertTrue(fixture.party.host.world.cargoItems.isEmpty());

            fixture.report(fixture.party.a.id());
            fixture.host = new CoopSharedRewardService(fixture.transport, fixture.party.host.session);
            fixture.report(fixture.party.a.id());

            assertFalse(fixture.memory.contains(BaseSalvageSpecial.EXTRA_SALVAGE));
            assertFalse(fixture.memory.contains(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE));
            assertEquals(1, fixture.callbacks.get());
            var rows = (Map<?, ?>) fixture.save.get(CoopSharedRewardService.ROOT);
            assertEquals(1, rows.size());
            var pool = new CoopRewardJson.ObjectValue((String) rows.values().iterator().next());
            assertEquals("READY", pool.getString("escrow"));
            assertEquals(Set.of(fixture.party.a.id(), fixture.party.b.id()),
                    CoopRewardCampaignLedger.strings(pool.getJSONArray("players")));
            assertEquals(2, pool.getJSONArray("items").length());
            for (int i = 0; i < 2; i++) {
                var item = pool.getJSONArray("items").getJSONObject(i);
                assertEquals(Map.of("beta_core", 1, "supplies", 17).get(item.getString("data")).intValue(), item.getInt("quantity"));
            }
            assertTrue(fixture.party.host.world.cargoItems.isEmpty());
        }
    }

    @Test
    void changedCanonicalCargoOrUnsettledReturnNeverClearsTheOriginal() {
        try (var fixture = new Fixture()) {
            fixture.scope();
            fixture.report(fixture.party.a.id());
            assertTrue(fixture.memory.contains(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE));
            assertNull(fixture.save.get(CoopSharedRewardService.ROOT));

            var replacement = new BaseSalvageSpecial.ExtraSalvage(loot(List.of(stack("supplies", 17))));
            fixture.memory.set(BaseSalvageSpecial.EXTRA_SALVAGE, replacement);
            fixture.sealRound();
            fixture.report(fixture.party.a.id());
            assertSame(replacement, fixture.memory.get(BaseSalvageSpecial.EXTRA_SALVAGE));
            assertTrue(fixture.memory.contains(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE));
            assertNull(fixture.save.get(CoopSharedRewardService.ROOT));
            assertEquals(0, fixture.callbacks.get());
        }
    }

    @Test
    void namedAndGeneratedDropTablesAreReadByTheOriginalWinningCallbackBeforeHostConsumption() {
        try (var fixture = new Fixture()) {
            var drop = new DropData();
            drop.group = "basic";
            drop.chances = 2;
            drop.maxChances = 4;
            drop.valueMult = 0.5f;
            fixture.random.add(drop);
            var generated = new DropData();
            generated.value = 1200;
            generated.addCommodity("supplies", 2.5f);
            generated.addNothing(0.75f);
            fixture.value.add(generated);
            fixture.scope();
            fixture.sealRound();
            var latestPermit = fixture.transport.sent.stream().filter(m -> "PERMIT".equals(body(m).getString("action")))
                    .reduce((first, last) -> last).orElseThrow();
            assertTrue(body(latestPermit).getJSONObject("permit").has("stockDropInput"));
            var player = fixture.party.a;
            player.use();
            player.rewards.handle(latestPermit);

            var random = new ArrayList<DropData>();
            var value = new ArrayList<DropData>();
            var mirrored = ApiProxies.memory(new HashMap<>(Map.of(CoopMirrorTags.NPC_MIRROR_TAG, "original-npc")));
            var fleet = api(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getDropRandom" -> random;
                case "getDropValue" -> value;
                case "getMemoryWithoutUpdate" -> mirrored;
                default -> null;
            });
            var nativeBattle = api(BattleAPI.class, (method, args) -> method.equals("getNonPlayerSideSnapshot") ? List.of(fleet) : null);
            var stockStacks = new ArrayList<>(List.of(stack("fuel", 3)));
            var stockLoot = loot(stockStacks);
            var context = new FleetEncounterContext() {
                @Override public BattleAPI getBattle() { return nativeBattle; }
                @Override public CargoAPI getLoot() { return stockLoot; }
                @Override public EngagementOutcome getLastEngagementOutcome() { return EngagementOutcome.BATTLE_PLAYER_WIN; }
                @Override public boolean didPlayerWinLastEngagement() { return true; }
            };
            Set<String> participants = Set.of(player.id(), fixture.party.b.id());
            player.rewards.bindRecoveryEncounter(nativeBattle, "round", participants, fixture.permit);
            player.rewards.inNativeEncounter(nativeBattle, fixture.permit, () -> {
                var prepared = player.rewards.installNativeStockDropTables(context, fleet);
                assertEquals(1, random.size());
                assertNotSame(drop, random.get(0));
                assertEquals("basic", random.get(0).group);
                assertEquals(4, random.get(0).maxChances);
                assertEquals(0.5f, random.get(0).valueMult);
                assertEquals(1, value.size());
                assertNotSame(generated, value.get(0));
                assertEquals(1200, value.get(0).value);
                var generatedRows = value.get(0).getCustom();
                assertEquals(List.of("supplies", "nothing"), generatedRows.getItems().stream()
                        .map(com.fs.starfarer.api.impl.campaign.procgen.DropGroupRow::getCommodity).toList());
                assertEquals(2.5f, generatedRows.getWeight(0));
                assertEquals(0.75f, generatedRows.getWeight(1));
                prepared.accept(true);
                assertTrue(random.isEmpty());
                assertTrue(value.isEmpty());
                assertTrue(player.net.sent.stream().noneMatch(m -> "NPC_EXTRA_SALVAGE_REPORT".equals(body(m).getString("action"))));
                prepared = player.rewards.installNativeStockDropTables(context, fleet);
                assertEquals(1, random.size());
                // The stock FleetEncounterContext drains these native lists before the loot callback.
                random.clear();
                value.clear();
                player.rewards.observeNativeFixedFleetSalvage(context, fleet, stockLoot);
                player.rewards.captureCargo(stockLoot, () -> {}, participants);
                prepared.accept(true);
            });
            assertTrue(stockStacks.isEmpty());
            var report = player.net.sent.stream().filter(m -> "NPC_EXTRA_SALVAGE_REPORT".equals(body(m).getString("action")))
                    .findFirst().orElseThrow();
            var offer = player.net.sent.stream().filter(m -> "OFFER".equals(body(m).getString("action"))).findFirst().orElseThrow();
            assertEquals(fixture.permit, body(offer).getJSONObject("pool").getString("stockDropRead"));
            Global.setSector(fixture.sector);
            fixture.host.handle(offer);
            assertNull(fixture.save.get(CoopSharedRewardService.ROOT));
            assertEquals(List.of(drop), fixture.random);
            assertEquals(List.of(generated), fixture.value);
            fixture.host.handle(report);
            assertTrue(fixture.random.isEmpty());
            assertTrue(fixture.value.isEmpty());
            fixture.host.handle(offer);
            fixture.host.handle(offer);
            var pools = (Map<?, ?>) fixture.save.get(CoopSharedRewardService.ROOT);
            assertEquals(2, pools.size());
            assertEquals(1, fixture.callbacks.get());
        }
    }

    @Test
    void combinedLootWaitsForEachOriginalSourceIncludingAnUnharmedWing() {
        try (var f = new Fixture()) {
            var primary = new DropData();
            primary.group = "basic";
            primary.chances = 2;
            f.random.add(primary);
            var wingDrop = new DropData();
            wingDrop.group = "weapons";
            wingDrop.value = 700;
            var originalWing = new ArrayList<>(List.of(wingDrop));
            var originalOutside = new ArrayList<>(List.of(wingDrop));
            f.fleets.put("wing-npc", fleet("wing-npc", ApiProxies.memory(new HashMap<>()), new ArrayList<>(), originalWing));
            f.fleets.put("outside", fleet("outside", ApiProxies.memory(new HashMap<>()), new ArrayList<>(), originalOutside));
            f.scope();
            f.sealRound(Set.of("original-npc", "wing-npc"));
            f.host.authorizeStockRewardWings(f.permit, Set.of("outside"));
            f.host.authorizeStockRewardWings(f.permit, Set.of("wing-npc"));
            f.host.commitBattleSettlement(f.permit);

            var guest = f.party.a;
            guest.use();
            for (var frame : f.transport.queue)
                if (guest.id().equals(frame.to())) guest.rewards.handle(frame.message());
            assertTrue(guest.rewards.ownsRewardPermit(f.permit));
            var approval = new CoopRewardJson.ObjectValue((String) ((Map<?, ?>)
                    guest.world.saved.get(CoopRewardCampaignLedger.PERMITS)).get(f.permit));
            assertTrue(approval.has("stockWingInputs"), approval.toString());
            assertTrue(approval.has("stockDropInput"), approval.toString());
            assertEquals(List.of("wing-npc"), f.transport.sent.stream().map(CoopD11AHRewardAuthorityTest::body)
                    .filter(b -> "NPC_EXTRA_SALVAGE_SOURCE".equals(b.getString("action"))).map(b -> b.getString("target")).toList());
            var primaryInput = new ArrayList<DropData>();
            var wingInput = new ArrayList<DropData>();
            var otherInput = new ArrayList<DropData>();
            var target = mirror("original-npc", primaryInput, new ArrayList<>());
            var wing = mirror("wing-npc", new ArrayList<>(), wingInput);
            var outside = mirror("outside", otherInput, new ArrayList<>());
            var nativeBattle = api(BattleAPI.class, (m, a) -> m.equals("getNonPlayerSideSnapshot") ? List.of(target, wing, outside) : null);
            var cargo = loot(new ArrayList<>(List.of(stack("supplies", 5))));
            var encounter = new FleetEncounterContext() {
                @Override public BattleAPI getBattle() { return nativeBattle; }
                @Override public CargoAPI getLoot() { return cargo; }
                @Override public EngagementOutcome getLastEngagementOutcome() { return EngagementOutcome.BATTLE_PLAYER_WIN; }
                @Override public boolean didPlayerWinLastEngagement() { return true; }
            };
            Set<String> players = Set.of(guest.id(), f.party.b.id());
            guest.rewards.bindRecoveryEncounter(nativeBattle, "round", players, f.permit);
            guest.rewards.inNativeEncounter(nativeBattle, f.permit, () -> {
                var finish = guest.rewards.installNativeStockDropTables(encounter, target);
                assertEquals("basic", primaryInput.get(0).group);
                assertEquals(700, wingInput.get(0).value);
                assertTrue(otherInput.isEmpty());
                primaryInput.clear();
                wingInput.clear();
                guest.rewards.observeNativeFixedFleetSalvage(encounter, target, cargo);
                guest.rewards.captureCargo(cargo, () -> {}, players);
                finish.accept(true);
            });
            var reports = guest.net.sent.stream().filter(m -> "NPC_EXTRA_SALVAGE_REPORT".equals(body(m).getString("action"))).toList();
            var offer = guest.net.sent.stream().filter(m -> "OFFER".equals(body(m).getString("action"))).findFirst().orElseThrow();
            var generated = body(offer).getJSONObject("pool");
            assertEquals(Set.of("original-npc", "wing-npc"), CoopRewardCampaignLedger.strings(generated.getJSONArray("stockDropTargets")));
            assertEquals(2, reports.size());
            Global.setSector(f.sector);
            f.host.handle(reports.get(0));
            f.host.handle(offer);
            assertFalse(((Map<?, ?>) f.save.getOrDefault(CoopSharedRewardService.ROOT, Map.of())).containsKey(generated.getString("id")));
            f.host.handle(reports.get(1));
            f.host = new CoopSharedRewardService(f.transport, f.party.host.session);
            f.host.handle(offer);
            f.host.handle(offer);
            assertTrue(((Map<?, ?>) f.save.get(CoopSharedRewardService.ROOT)).containsKey(generated.getString("id")));
            assertTrue(f.random.isEmpty());
            assertTrue(originalWing.isEmpty());
            assertEquals(List.of(wingDrop), originalOutside);
            assertEquals(1, f.callbacks.get());
        }
    }

    @Test
    void soloKeepsNativeLootAndCreditsTheAuthenticExtraOnlyToTheGuestAfterReturn() {
        assertSingleRecipient(false, false, false);
    }

    @Test
    void aSingleGuestFinishingInheritedPursuitAlsoKeepsNativeLoot() {
        assertSingleRecipient(true, false, false);
    }

    @Test
    void soloBattleConsumesEachAuthorizedStockWingAndRefusesUnrelatedFleets() {
        assertSingleRecipient(false, true, false);
    }

    @Test
    void soloWingIsEligibleEvenWhenThePrimaryHasNoExtraCargo() {
        assertSingleRecipient(false, true, true);
    }

    private static void assertSingleRecipient(boolean inherited, boolean wing, boolean emptyPrimary) {
        try (var f = new Fixture()) {
            var guest = f.party.a;
            var custom = new DropData();
            custom.chances = 2;
            custom.addCommodity("fuel", 1f);
            if (!emptyPrimary) f.random.add(custom);
            else BaseSalvageSpecial.clearExtraSalvage(f.memory);
            var originalWing = new ArrayList<DropData>();
            var outside = new ArrayList<DropData>();
            if (wing) {
                var wingDrop = new DropData();
                wingDrop.chances = 1;
                wingDrop.addCommodity("fuel", 1f);
                originalWing.add(wingDrop);
                outside.add(wingDrop);
                f.fleets.put("wing-npc", fleet("wing-npc", ApiProxies.memory(new HashMap<>()), originalWing, new ArrayList<>()));
                f.fleets.put("outside", fleet("outside", ApiProxies.memory(new HashMap<>()), outside, new ArrayList<>()));
            }
            var targets = wing ? Set.of("original-npc", "wing-npc") : Set.of("original-npc");
            var releases = new ArrayList<String>();
            f.host.setSoloStockFleetHolds((id, target) -> f.fleets.containsKey(target), (id, target) -> releases.add(target), () -> 100);
            var players = Set.of(guest.id());
            String round = inherited ? "round" : CoopBattleIdentity.createId(f.party.host.session.sessionId(), guest.id(), 56);
            if (inherited) {
                f.permit = f.host.authorizeSharedBattle("original-npc", guest.id(), players, round);
                f.host.sealBattleParticipants(f.permit, players);
            } else {
                f.permit = f.host.authorizeBattle("original-npc", guest.id(), players);
                if (wing) {
                    var reported = Set.of("original-npc", "wing-npc", "outside");
                    f.host.startedSoloStockRound(f.permit, f.party.b.id(), round, reported, (primary, id) -> true, 101);
                    assertEquals("", f.host.soloStockSourcePermit(guest.id(), round, "wing-npc"));
                    f.host.startedSoloStockRound(f.permit, guest.id(), round, reported, (primary, id) -> id.equals("wing-npc"), 101);
                    assertEquals(f.permit, f.host.soloStockSourcePermit(guest.id(), round, "wing-npc"));
                    assertEquals("", f.host.soloStockSourcePermit(guest.id(), round, "outside"));
                    assertFalse(f.host.canReconcileSoloStock(new CoopBattleResult(
                            round, guest.id(), "WIN", 1, List.of("original-npc"), List.of())));
                } else {
                    f.host.startedSoloStockRound(guest.id(), round, targets, 101);
                }
                f.host.signalSoloStockRound(guest.id(), round, "WIN", 110);
            }

            var stats = api(DynamicStatsAPI.class, (m, a) -> m.equals("getValue") ? 1f : null);
            var fleetStats = api(MutableFleetStatsAPI.class, (m, a) -> m.equals("getDynamic") ? stats : null);
            var soloPlayer = api(CampaignFleetAPI.class, (m, a) -> m.equals("getStats") ? fleetStats : null);
            var soloSector = api(SectorAPI.class, (m, a) -> switch (m) {
                case "getPlayerFleet" -> soloPlayer;
                case "getPersistentData" -> guest.world.saved;
                default -> null;
            });
            Global.setSector(soloSector);
            for (var frame : f.transport.queue)
                if (guest.id().equals(frame.to())) guest.rewards.handle(frame.message());
            var mirror = mirror("original-npc", new ArrayList<>(), new ArrayList<>());
            var wingMirror = mirror("wing-npc", new ArrayList<>(), new ArrayList<>());
            var otherMirror = mirror("outside", new ArrayList<>(), new ArrayList<>());
            var nativeOpponents = wing ? List.of(mirror, wingMirror, otherMirror) : List.of(mirror);
            var nativeBattle = api(BattleAPI.class, (m, a) -> m.equals("getNonPlayerSideSnapshot") ? nativeOpponents : null);
            var ordinary = new ArrayList<>(List.of(stack("ore", 3)));
            var nativeLoot = loot(ordinary);
            var encounter = new FleetEncounterContext() {
                @Override public BattleAPI getBattle() { return nativeBattle; }
                @Override public CargoAPI getLoot() { return nativeLoot; }
                @Override public float getSalvageValueModPlayerShips() { return .25f; }
                @Override public EngagementOutcome getLastEngagementOutcome() { return EngagementOutcome.BATTLE_PLAYER_WIN; }
                @Override public boolean didPlayerWinLastEngagement() { return true; }
            };
            if (inherited) guest.rewards.bindRecoveryEncounter(nativeBattle, round, players, f.permit);
            else guest.rewards.bindNativeSoloStockEncounter(nativeBattle, round, f.permit);
            guest.rewards.inNativeEncounter(nativeBattle, f.permit, () -> {
                var end = guest.rewards.installNativeStockDropTables(encounter, mirror);
                assertTrue(mirror.getDropRandom().isEmpty());
                assertEquals(!emptyPrimary, mirror.getMemoryWithoutUpdate().contains(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE));
                assertEquals(wing, wingMirror.getMemoryWithoutUpdate().contains(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE));
                assertFalse(otherMirror.getMemoryWithoutUpdate().contains(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE));
                BaseSalvageSpecial.clearExtraSalvage(mirror.getMemoryWithoutUpdate());
                if (wing) BaseSalvageSpecial.clearExtraSalvage(wingMirror.getMemoryWithoutUpdate());
                end.accept(true);
            });
            assertEquals(1, ordinary.size());
            assertEquals("ore", ordinary.get(0).getData());
            var reports = guest.net.sent.stream().filter(m -> "NPC_EXTRA_SALVAGE_REPORT".equals(body(m).getString("action"))).toList();
            assertEquals(wing && !emptyPrimary ? 2 : 1, reports.size());
            var report = reports.get(0);
            Global.setSector(f.sector);
            f.host.handle(new CoopMessages.Message(report.type(), report.sessionId(), report.seq(), report.sentAtMillis(),
                    report.payloadJson(), f.party.b.id()));
            reports.forEach(f.host::handle);
            assertEquals(emptyPrimary ? List.of() : List.of(custom), f.random);
            assertEquals(0, f.callbacks.get());
            if (inherited) {
                f.sealRound(Set.of("original-npc"), players);
                f.host.handle(report);
                f.host.handle(report);
                assertTrue(releases.isEmpty());
            } else {
                var result = new CoopBattleResult(round, guest.id(), "WIN", 1, List.copyOf(targets), List.of());
                assertTrue(f.host.canReconcileSoloStock(result));
                f.host.reconciledSoloStock(result);
                assertEquals(emptyPrimary ? List.of() : List.of(custom), f.random);
                if (wing) assertEquals(1, originalWing.size());
                assertTrue(releases.isEmpty());
                Global.setSector(soloSector);
                guest.rewards.sealSoloStockReturn(round, targets);
                var finalProofs = guest.net.sent.stream().filter(m -> "NPC_EXTRA_SALVAGE_REPORT".equals(body(m).getString("action"))
                        && body(m).getBoolean("returned")).toList();
                assertEquals(reports.size(), finalProofs.size());
                Global.setSector(f.sector);
                finalProofs.forEach(f.host::handle);
                f.host.reconciledSoloStock(result);
                finalProofs.forEach(f.host::handle);
                assertEquals(emptyPrimary ? Set.of("wing-npc") : targets, Set.copyOf(releases));
                assertEquals(reports.size(), releases.size());
            }
            assertTrue(f.random.isEmpty());
            assertTrue(originalWing.isEmpty());
            if (wing) assertEquals(1, outside.size());
            assertEquals(emptyPrimary ? 0 : 1, f.callbacks.get());
            guest.use();
            for (var frame : f.transport.queue)
                if (guest.id().equals(frame.to())) guest.rewards.handle(frame.message());
            assertEquals(emptyPrimary ? Map.of("fuel", 1f)
                    : Map.of("supplies", 17f, "beta_core", 1f, "fuel", wing ? 3f : 2f), guest.world.cargoItems);
            assertTrue(f.party.host.world.cargoItems.isEmpty());
            assertTrue(f.party.b.world.cargoItems.isEmpty());
        }
    }

    @Test
    void abandonedSoloPermitReleasesOriginalCargoWithoutMintingAnAward() {
        try (var f = new Fixture()) {
            var released = new ArrayList<String>();
            f.host.setSoloStockSourceHold((id, target) -> true, released::add, () -> 0);
            f.permit = f.host.authorizeBattle("original-npc", f.party.a.id(), Set.of(f.party.a.id()));
            f.host.tick();
            assertEquals(List.of(f.permit), released);
            assertTrue(f.memory.contains(BaseSalvageSpecial.EXTRA_SALVAGE));
            assertTrue(((Map<?, ?>) f.save.getOrDefault(CoopSharedRewardService.ROOT, Map.of())).isEmpty());
            assertEquals(0, f.callbacks.get());
        }
    }

    private static CampaignFleetAPI mirror(String target, List<DropData> random, List<DropData> value) {
        return fleet("local-" + target, ApiProxies.memory(new HashMap<>(Map.of(CoopMirrorTags.NPC_MIRROR_TAG, target))), random, value);
    }

    private static CampaignFleetAPI fleet(String id, com.fs.starfarer.api.campaign.rules.MemoryAPI memory,
                                           List<DropData> random, List<DropData> value) {
        var location = api(LocationAPI.class, (m, a) -> null);
        return api(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getId" -> id;
            case "getDropRandom" -> random;
            case "getDropValue" -> value;
            case "getMemoryWithoutUpdate" -> memory;
            case "getContainingLocation" -> location;
            default -> null;
        });
    }

    private static final class Fixture implements AutoCloseable {
        final FactoryAPI priorFactory = Global.getFactory();
        final com.fs.starfarer.api.SettingsAPI priorSettings = Global.getSettings();
        final CoopD11AHRewardAuthorityTest.Party party = new CoopD11AHRewardAuthorityTest.Party();
        final Map<String, Object> save = party.host.world.saved;
        final AtomicInteger callbacks = new AtomicInteger();
        final Map<String, CampaignFleetAPI> fleets = new HashMap<>();
        final List<DropData> random = new ArrayList<>();
        final List<DropData> value = new ArrayList<>();
        final CoopD11AHRewardAuthorityTest.Transport transport;
        final com.fs.starfarer.api.campaign.rules.MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        final CampaignFleetAPI canonical;
        final SectorAPI sector;
        CoopSharedRewardService host;
        String permit;

        Fixture() {
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(api(FactoryAPI.class, (method, args) -> method.equals("createCargo") ? combined() : null));
            BaseSalvageSpecial.addExtraSalvage(loot(List.of(stack("supplies", 17))), memory, -1);
            memory.set(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE,
                    new BaseSalvageSpecial.ExtraSalvage(loot(List.of(stack("beta_core", 1)))));
            canonical = fleet("original-npc", memory, random, value);
            fleets.put("original-npc", canonical);
            ExtraSalvageShownListener listener = entity -> {
                assertSame(canonical, entity);
                callbacks.incrementAndGet();
            };
            var manager = api(ListenerManagerAPI.class, (method, args) ->
                    method.equals("getListeners") && args[0] == ExtraSalvageShownListener.class ? List.of(listener) : List.of());
            var spec = api(CommoditySpecAPI.class, (method, args) -> method.equals("getBasePrice") ? 10f : null);
            var economy = api(EconomyAPI.class, (method, args) -> method.equals("getCommoditySpec") ? spec : null);
            sector = api(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getEntityById" -> fleets.get(args[0]);
                case "getListenerManager" -> manager;
                case "getPlayerFleet" -> party.host.world.fleet;
                case "getEconomy" -> economy;
                default -> null;
            });
            Global.setSector(sector);
            for (var guest : List.of(party.a, party.b, party.c))
                party.host.session.peerRegistry().recordSeedLock(guest.id(), 1, "seed", "world");
            transport = new CoopD11AHRewardAuthorityTest.Transport(CoopConnectionRole.HOST, party.host.id()) {
                @Override public boolean isPeerConnected(String id) { return true; }
            };
            host = new CoopSharedRewardService(transport, party.host.session);
        }

        void scope() {
            var players = Set.of(party.a.id(), party.b.id());
            permit = host.authorizeSharedBattle("original-npc", party.a.id(), players, "round");
            host.sealBattleParticipants(permit, players);
        }

        void sealRound() {
            sealRound(Set.of("original-npc"));
        }

        void sealRound(Set<String> targets) {
            sealRound(targets, Set.of(party.a.id(), party.b.id()));
        }

        void sealRound(Set<String> targets, Set<String> players) {
            CoopEncounterRounds.seal(save, "round", "", party.a.id(), party.a.id(),
                    players, targets);
            CoopEncounterRounds.confirmCasualties(save, "round", party.a.id(), "original-npc", 10, Set.of("flagship"));
            CoopEncounterRounds.settleCasualtyReturn(save, "round", party.a.id(), "original-npc");
            save.put("coop.delegatedBattleJournal.v1", Map.of("round:phase", "CLOSED", "round:settlement", "READY", "round:outcome", "WIN"));
            host.commitBattleSettlement(permit);
        }

        void report(String player) {
            var body = new CoopRewardJson.ObjectValue().put("action", "NPC_EXTRA_SALVAGE_REPORT")
                    .put("permit", permit).put("round", "round").put("target", "original-npc");
            host.handle(new CoopMessages.Message(CoopMessages.Type.REWARD_POOL, party.host.session.sessionId(), 1, 1,
                    new CoopRewardJson.ObjectValue().put("body", body.toString()).toString(), player));
        }

        @Override public void close() {
            Global.setFactory(priorFactory);
            Global.setSettings(priorSettings);
            party.close();
        }
    }

    private static CargoAPI combined() {
        var stacks = new ArrayList<CargoStackAPI>();
        var credits = new MutableValue(0);
        return api(CargoAPI.class, (method, args) -> switch (method) {
            case "getCredits" -> credits;
            case "getStacksCopy" -> List.copyOf(stacks);
            case "addAll" -> { stacks.addAll(((CargoAPI) args[0]).getStacksCopy()); yield null; }
            case "addCommodity" -> { stacks.add(stack((String) args[0], (float) args[1])); yield null; }
            default -> null;
        });
    }
}
