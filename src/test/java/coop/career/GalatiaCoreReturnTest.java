package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel;
import com.fs.starfarer.api.util.MutableValue;
import coop.fleet.CoopGuestMirrorHandle;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class GalatiaCoreReturnTest {
    private static final String CORE = Commodities.GAMMA_CORE;
    private static final String PROBE = "galatia_probe";
    private static final String HOST = "H", FIRST = "A", SALVAGER = "B";
    private final com.fs.starfarer.api.SettingsAPI previousSettings = Global.getSettings();
    private final FactoryAPI previousFactory = Global.getFactory();
    private final SectorAPI previousSector = Global.getSector();

    @BeforeEach void prepare() {
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        Global.setFactory(proxy(FactoryAPI.class, (name, args) -> {
            if (!"createFleetMember".equals(name)) return null;
            assertEquals("mudskipper_Standard", args[1]);
            return tug();
        }));
        CoopGuestSnapshotStore.clear();
        CoopGuestMirrorHandle.clear();
    }

    @AfterEach void clear() {
        CoopGuestSnapshotStore.clear();
        CoopGuestMirrorHandle.clear();
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
        Global.setFactory(previousFactory);
    }

    @Test void originalProbeClaimAndTurnInCanReachRecoveryWithTwoDifferentGuestActors() throws Exception {
        var authority = new SharedGalatiaTutorialTest.World();
        authority.localFleet = new Inventory().fleet;
        var first = new SharedGalatiaTutorialTest.World();
        var second = new SharedGalatiaTutorialTest.World();
        var inventory = new Inventory();
        second.localFleet = inventory.fleet;
        var roomAssets = new CareerTransfers(authority.save, HOST);
        var guestAssets = new CareerTransfers(second.save, SALVAGER);
        var tutorial = new SharedGalatiaTutorial(authority.sector, HOST, roomAssets);
        CoopGuestMirrorHandle.publish(FIRST, authority.fleet(0));
        CoopGuestMirrorHandle.publish(SALVAGER, authority.fleet(0));
        Global.setSector(authority.sector);

        choose(tutorial, FIRST, "BRIEFING");
        assertStage(authority, "GO_GET_DATA");
        choose(tutorial, SALVAGER, "DATA");
        assertStage(authority, "GOT_DATA");
        choose(tutorial, FIRST, "PROBE_ORDER");
        assertStage(authority, "GO_GET_AI_CORE");

        assertEquals(PROBE, SharedWreckSalvage.key(authority.sector, authority.sites.get(PROBE)));
        var fake = proxy(SectorEntityToken.class, (name, args) -> "getId".equals(name) ? PROBE : null);
        assertNull(SharedWreckSalvage.key(authority.sector, fake));
        var dismantle = new SharedWreckSalvage.Attempt(PROBE, UUID.randomUUID().toString(), "salDemolishConfirm");
        assertEquals("DENIED", SharedWreckSalvage.arbitrate(authority.sector, FIRST, authority.fleet(0), dismantle, "CLAIM", 1));
        var salvage = new SharedWreckSalvage.Attempt(PROBE, UUID.randomUUID().toString(), "salPerform");
        assertEquals("GRANTED", SharedWreckSalvage.arbitrate(authority.sector, SALVAGER, authority.fleet(0), salvage, "CLAIM", 2));
        assertEquals("DENIED", SharedWreckSalvage.arbitrate(authority.sector, FIRST, authority.fleet(0),
                new SharedWreckSalvage.Attempt(PROBE, UUID.randomUUID().toString(), "salPerform"), "CLAIM", 3));
        assertEquals("AUTHORIZED", SharedWreckSalvage.arbitrate(authority.sector, SALVAGER, authority.fleet(0), salvage, "BEGIN", 4));
        assertEquals("DONE", SharedWreckSalvage.arbitrate(authority.sector, SALVAGER, authority.fleet(0), salvage, "DONE", 5));

        Global.setSector(second.sector);
        assertTrue(WreckLootReceipts.capture(second.sector, SALVAGER, salvage, originalProbeLoot()));
        publish(FIRST, 1f, Map.of());
        publish(SALVAGER, 1f, WreckLootReceipts.portable(second.sector, SALVAGER));
        Global.setSector(authority.sector);
        assertTrue(tutorial.card(FIRST).choices().isEmpty());
        assertTrue(tutorial.card(SALVAGER).choices().isEmpty());

        Global.setSector(second.sector);
        var loot = WreckLootReceipts.cards(second.sector, guestAssets, SALVAGER).get(0);
        assertEquals("打捞物资已入舱", WreckLootReceipts.claim(second.sector, guestAssets, SALVAGER, loot, "CLAIM"));
        WreckLootReceipts.claim(second.sector, guestAssets, SALVAGER, loot, "CLAIM");
        assertEquals(1f, inventory.cores);
        publish(SALVAGER, inventory.cores, WreckLootReceipts.portable(second.sector, SALVAGER));
        Global.setSector(authority.sector);
        choose(tutorial, SALVAGER, "CORE");
        assertStage(authority, "GOT_AI_CORE");
        assertTrue(tutorial.card(FIRST).choices().isEmpty());
        var commander = proxy(SectorEntityToken.class, (name, args) ->
                "getActivePerson".equals(name) ? authority.mission.getMainContact() : null);
        assertTrue(tutorial.blocksAuthorityGreeting(commander));

        choose(tutorial, SALVAGER, "RECOVERY_ORDER");
        assertTrue(roomAssets.pending(FIRST).isEmpty());
        assertEquals(1, roomAssets.pending(SALVAGER).size());
        var debit = roomAssets.pending(SALVAGER).get(0);
        String ticket = (String) roomAssets.transport(debit).get("assetAuthority");
        assertEquals(-1, debit.quantity());

        Global.setSector(second.sector);
        inventory.failAfterRemove = true;
        assertEquals("REVIEW", guestAssets.applyHosted(SALVAGER, debit, ticket, inventory.fleet));
        assertEquals(1f, inventory.cores, "interrupted native debit rolls back");
        assertEquals("REVIEW", guestAssets.applyHosted(FIRST, debit, ticket, inventory.fleet));
        assertEquals(1f, inventory.cores);
        Global.setSector(authority.sector);
        roomAssets.acknowledge(SALVAGER, debit.id(), "REVIEW");
        choose(tutorial, SALVAGER, "RECHECK_CORE");
        assertEquals(ticket, roomAssets.transport(debit).get("assetAuthority"));
        Global.setSector(second.sector);
        assertEquals("APPLIED", guestAssets.applyHosted(SALVAGER, debit, ticket, inventory.fleet));
        assertEquals(0f, inventory.cores);
        assertEquals("APPLIED", new CareerTransfers(second.save, SALVAGER).applyHosted(SALVAGER, debit, ticket, inventory.fleet));
        assertEquals(0f, inventory.cores);
        var checkpoint = CareerAssetCheckpoint.portableLedger(second.sector, SALVAGER);

        Global.setSector(authority.sector);
        tutorial = new SharedGalatiaTutorial(authority.sector, HOST, new CareerTransfers(authority.save, HOST));
        tutorial.advance();
        assertStage(authority, "GOT_AI_CORE");
        var reconnected = new CareerTransfers(authority.save, HOST);
        assertEquals(0, reconnected.acceptCheckpoint(FIRST, checkpoint));
        assertEquals(1, reconnected.acceptCheckpoint(SALVAGER, checkpoint));
        tutorial.advance();
        assertStage(authority, "GO_RECOVER_SHIPS");
        var payout = reconnected.pending(SALVAGER);
        assertEquals(3, payout.size());
        assertEquals(1, payout.stream().filter(item -> "SHIP".equals(item.kind()) && "tutorial-tug".equals(item.item())).count());
        assertTrue(reconnected.pending(FIRST).isEmpty());
        assertFalse(tutorial.blocksAuthorityGreeting(commander));
        tutorial.advance();
        assertEquals(payout, reconnected.pending(SALVAGER));

        Global.setSector(second.sector);
        for (var effect : payout) if (!"SHIP".equals(effect.kind())) {
            assertEquals("APPLIED", guestAssets.apply(SALVAGER, effect, inventory.fleet));
            assertEquals("APPLIED", guestAssets.apply(SALVAGER, effect, inventory.fleet));
        }
        assertEquals(9_500f, inventory.cash.get());
        assertEquals(.03f, second.standings.get(Factions.HEGEMONY));
        assertEquals(.06f, second.standings.get(second.mission.getMainContact().getId()));
        assertTrue(first.standings.isEmpty());
        assertTrue(authority.standings.isEmpty());
    }

    @Test void anOlderNativeSaveWithCoreAlreadyFoundStillSupportsGuestTurnIn() throws Exception {
        var world = new SharedGalatiaTutorialTest.World();
        world.localFleet = new Inventory().fleet;
        world.phase(TutorialMissionIntel.TutorialMissionStage.GOT_AI_CORE);
        CoopGuestMirrorHandle.publish(SALVAGER, world.fleet(0));
        publish(SALVAGER, 1f, Map.of());
        var journal = new CareerTransfers(world.save, HOST);
        var tutorial = new SharedGalatiaTutorial(world.sector, HOST, journal);
        choose(tutorial, SALVAGER, "RECOVERY_ORDER");
        assertEquals(1, journal.pending(SALVAGER).size());
        assertEquals(CORE, journal.pending(SALVAGER).get(0).item());
        assertTrue(journal.pending(FIRST).isEmpty());
    }

    private static void choose(SharedGalatiaTutorial tutorial, String actor, String id) {
        var card = tutorial.card(actor);
        assertTrue(card.choices().stream().anyMatch(choice -> id.equals(choice.id())),
                () -> id + " unavailable to " + actor + " in " + card);
        assertEquals("已提交本人完成的教程步骤", tutorial.execute(actor, card, id));
    }

    private static void assertStage(SharedGalatiaTutorialTest.World scene, String name) {
        assertEquals(name, scene.flags.get(TutorialMissionIntel.TUT_STAGE));
    }

    // Re-encode the real loot receipt inside a minimal offline fleet image.
    private static void publish(String actor, float quantity, Map<String, Object> receipt) throws Exception {
        var body = json(Map.of("wreckSalvage", receipt));
        var compressed = new ByteArrayOutputStream();
        try (var stream = new GZIPOutputStream(compressed)) {
            stream.write(body.getBytes(StandardCharsets.UTF_8));
        }
        var snapshot = new CoopGuestSnapshot();
        snapshot.setPlayerId(actor);
        snapshot.setSessionId("room");
        snapshot.setFleetImage(Base64.getEncoder().encodeToString(compressed.toByteArray()));
        snapshot.setCargo(List.of(new CoopGuestSnapshot.CargoStack("RESOURCES", CORE, quantity)));
        CoopGuestSnapshotStore.publish(actor, CoopGuestSnapshot.decodeBody(snapshot.encodeBody()));
    }

    private static CargoAPI originalProbeLoot() {
        var stack = proxy(CargoStackAPI.class, (name, args) -> switch (name) {
            case "getType" -> CargoAPI.CargoItemType.RESOURCES;
            case "getData", "getCommodityId" -> CORE;
            case "getSize" -> 1f;
            default -> null;
        });
        return proxy(CargoAPI.class, (name, args) -> "getStacksCopy".equals(name) ? List.of(stack) : null);
    }

    private static FleetMemberAPI tug() {
        var hull = proxy(ShipHullSpecAPI.class, (name, args) -> switch (name) {
            case "getHullId", "getHullName" -> "mudskipper";
            default -> null;
        });
        var variant = proxy(ShipVariantAPI.class,
                (name, args) -> "getSMods".equals(name) ? new java.util.LinkedHashSet<String>() : null);
        var status = proxy(FleetMemberStatusAPI.class, (name, args) -> "getHullFraction".equals(name) ? 1f : null);
        var repair = proxy(RepairTrackerAPI.class, (name, args) -> null);
        return proxy(FleetMemberAPI.class, (name, args) -> switch (name) {
            case "getId", "getShipName" -> "tutorial-tug";
            case "getHullSpec" -> hull;
            case "getVariant" -> variant;
            case "getStatus" -> status;
            case "getRepairTracker" -> repair;
            default -> null;
        });
    }

    private static final class Inventory {
        float cores;
        boolean failAfterRemove;
        final MutableValue cash = new MutableValue(1500f);
        final CargoAPI cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
            case "getCommodityQuantity" -> CORE.equals(args[0]) ? cores : 0f;
            case "getCredits" -> cash;
            case "addCommodity" -> { cores += (float) args[1]; yield null; }
            case "removeCommodity" -> {
                cores -= (float) args[1];
                if (failAfterRemove) {
                    failAfterRemove = false;
                    throw new IllegalStateException("stock inventory writer interrupted");
                }
                yield null;
            }
            default -> null;
        });
        final FleetDataAPI fleetData = proxy(FleetDataAPI.class, (name, args) -> null);
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getCargo" -> cargo;
            case "getFleetData" -> fleetData;
            case "isAlive" -> true;
            default -> null;
        });
    }
}
