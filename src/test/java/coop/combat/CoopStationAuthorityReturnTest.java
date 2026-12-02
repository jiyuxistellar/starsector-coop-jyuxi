package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.BaseIndustry;
import com.fs.starfarer.api.impl.campaign.econ.impl.OrbitalStation;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import coop.career.CoopEncounterRounds;
import coop.fleet.CoopFleetSnapshot;
import coop.net.CoopMessages;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Array;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.get;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.set;
import static org.junit.jupiter.api.Assertions.*;

class CoopStationAuthorityReturnTest {
    private static final String TARGET = "station-market:jangala";
    private SettingsAPI previousSettings;

    @BeforeEach void installSettings() {
        previousSettings = Global.getSettings();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }

    @AfterEach void restoreSettings() {
        Global.setSettings(previousSettings);
    }

    @Test
    void fourPlayerDelegatedReturnCommitsOriginalStockStationAndRejectsOtherLeasesAndStaleWorld() throws Exception {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hostWorld = new NativeStation(room.saved);
            var guestWorld = new NativeStation(Map.of());
            hostWorld.status.setHullFraction(0, .82f);
            hostWorld.status.setHullFraction(1, .73f);
            hostWorld.status.setDetached(2, true);
            hostWorld.status.setPermaDetached(2, true);
            hostWorld.status.setHullFraction(2, 0);
            var original = hostWorld.anchor();
            room.h.stationBaseline = original;

            String round = room.invite(TARGET);
            assertEquals(original.state(), room.a.co.localStationBaseline());
            assertNull(room.b.co.localStationBaseline());
            assertNull(room.c.co.localStationBaseline());
            var guest = CoopDelegatedBattleCoordinatorTest.bridge(room.a, room.now);
            var host = new CoopBattleBridge(room.h.net, room.h.session, room.now::get, new CoopSharedPauseCoordinator());
            set(host, "delegated", room.h.co);
            var holds = (CoopEncounterTargetHolds) get(host, "encounterTargetHolds");
            assertTrue(holds.hold(hostWorld.sector, round, TARGET, hostWorld.fleet));
            assertTrue(holds.suspendStationRepairs(hostWorld.sector, round, original));
            assertTrue(hostWorld.repairsSuspended);
            room.h.releaseTargets = encounter -> holds.release(encounter, room.now.get());
            CoopEncounterRounds.seal(room.saved, round, "", room.a.id(), room.a.id(),
                    Set.of(room.a.id(), room.b.id()), Set.of(TARGET));
            room.active(round);

            Global.setSector(guestWorld.sector);
            assertTrue(guest.prepareNativeStation(guestWorld.dialog));
            assertEquals(original.state(), guestWorld.anchor().state());
            assertFalse(guestWorld.repairsSuspended, "only the canonical host stock station is held");
            guestWorld.status.setHullFraction(0, .51f);
            guestWorld.status.setHullFraction(1, .16f);
            guestWorld.status.setDetached(1, true);
            guestWorld.cr = .43f;
            var actualPostCombat = guestWorld.anchor().state();
            var resultObject = api(EngagementResultAPI.class, (name, args) -> null);
            var witness = CoopBattleBridge.class.getDeclaredMethod("witnessNativeStationReturn",
                    InteractionDialogAPI.class, EngagementResultAPI.class);
            witness.setAccessible(true);
            witness.invoke(guest, guestWorld.dialog, resultObject);
            guest.reportNativeStationReadback(guestWorld.dialog, resultObject);

            // Later mirror updates cannot rewrite the already captured native result.
            guestWorld.status.setHullFraction(1, .73f);
            var battle = battle(round, room.a.id());
            String raw = guest.stationResultReceipt(battle);
            var receipt = CoopStationAuthorityState.Receipt.parse(raw);
            assertEquals(actualPostCombat, receipt.after());
            var envelope = CoopMessages.battleResult(room.h.session.sessionId(), 1, 1,
                    round, room.a.id(), "WIN", 3, battle.encodeBody(), raw);
            assertEquals(raw, CoopMessages.payload(envelope).requiredString("stationReceiptV1"));

            Global.setSector(hostWorld.sector);
            assertThrows(IllegalArgumentException.class, () -> host.prepareStationResult(battle, raw));
            room.action(round, room.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            room.loss(round);
            room.action(round, room.b, CoopMessages.BattleTransitionAction.RETURN_READY);
            room.action(round, room.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
            assertThrows(IllegalArgumentException.class, () -> host.prepareStationResult(battle, ""));
            assertThrows(IllegalArgumentException.class, () -> host.prepareStationResult(battle(round, room.b.id()), raw));
            assertThrows(IllegalArgumentException.class, () -> host.prepareStationResult(battle,
                    new CoopStationAuthorityState.Receipt(round, "old-lease", receipt.baseline(), receipt.after()).wire()));
            hostWorld.status.setHullFraction(1, .9f);
            assertThrows(IllegalArgumentException.class, () -> host.prepareStationResult(battle, raw));
            assertEquals(.9f, hostWorld.status.getHullFraction(1));
            hostWorld.status.setHullFraction(1, .73f);

            var fleets = new CoopBattleResultReconciler.EngineFleets(() -> hostWorld.sector, () -> {}, id -> {});
            var reconciler = new CoopBattleResultReconciler(fleets);
            var prepared = host.prepareStationResult(battle, raw);
            assertEquals(original.state(), hostWorld.anchor().state());
            assertTrue(reconciler.apply(battle, prepared));
            assertEquals(actualPostCombat, hostWorld.anchor().state());
            assertEquals(.51f, hostWorld.status.getHullFraction(0));
            assertEquals(.16f, hostWorld.status.getHullFraction(1));
            assertTrue(hostWorld.status.isDetached(1));
            assertTrue(hostWorld.status.isPermaDetached(2));
            assertEquals(.43f, hostWorld.cr);
            assertFalse(reconciler.apply(battle, prepared));
            assertEquals(actualPostCombat, hostWorld.anchor().state());
            host.encounterResultApplied(round);
            assertFalse(holds.blocked(hostWorld.fleet));
            assertFalse(hostWorld.repairsSuspended);
            assertEquals(actualPostCombat, hostWorld.anchor().state());

            hostWorld.status.setHullFraction(0, .6f);
            var nextBaseline = hostWorld.anchor();
            assertTrue(holds.hold(hostWorld.sector, "next-round", TARGET, hostWorld.fleet));
            assertTrue(holds.suspendStationRepairs(hostWorld.sector, "next-round", nextBaseline));
            assertEquals(.6f, nextBaseline.state().modules().get(0).hull());
            holds.release("next-round", room.now.get());
            assertFalse(hostWorld.repairsSuspended);
        }
    }

    @Test
    void loadCleanupRestoresTheNativeRepairFlagFromThePersistedHold() throws Exception {
        for (boolean original : List.of(false, true)) {
            var data = new java.util.LinkedHashMap<String, Object>();
            var world = new NativeStation(data);
            world.repairsSuspended = original;
            var holds = new CoopEncounterTargetHolds();
            assertTrue(holds.hold(world.sector, "station-round", TARGET, world.fleet));
            assertFalse(holds.suspendStationRepairs(world.sector, "foreign-round", world.anchor()));
            assertEquals(original, world.repairsSuspended);
            assertTrue(holds.suspendStationRepairs(world.sector, "station-round", world.anchor()));
            assertTrue(world.repairsSuspended);

            CoopEncounterTargetHolds.clearSavedHolds(world.sector, 20L);
            assertEquals(original, world.repairsSuspended);
            assertFalse(data.containsKey("coop.encounterTargetHolds.v1"));
            CoopEncounterTargetHolds.clearSavedHolds(world.sector, 30L);
            assertEquals(original, world.repairsSuspended);
        }
    }

    @Test
    void receiptCannotHealChangeSlotVariantsOrAlterPermanentIndustryConfiguration() throws Exception {
        var original = new NativeStation(Map.of()).anchor().state();
        var root = original.modules().get(0);
        var hardpoint = original.modules().get(1);
        var bulk = original.modules().get(2);
        assertEquals(original, CoopStationAuthorityState.State.parse(original.wire()));
        assertFalse(original.acceptsDamage(new CoopStationAuthorityState.State(TARGET, original.industry(),
                original.hull(), original.cr(), List.of(root, bulk, hardpoint))));
        var changedModule = new CoopStationAuthorityState.Module(hardpoint.slot(), "substitute",
                .3f, false, false);
        assertFalse(original.acceptsDamage(new CoopStationAuthorityState.State(TARGET, original.industry(),
                original.hull(), original.cr(), List.of(root, changedModule, bulk))));
        var permanent = new CoopStationAuthorityState.Module(hardpoint.slot(), hardpoint.variant(),
                0, true, true);
        assertFalse(original.acceptsDamage(new CoopStationAuthorityState.State(TARGET, original.industry(),
                original.hull(), original.cr(), List.of(root, permanent, bulk))));
        var damaged = new CoopStationAuthorityState.Module(hardpoint.slot(), hardpoint.variant(),
                .3f, true, false);
        var before = new CoopStationAuthorityState.State(TARGET, original.industry(), original.hull(),
                original.cr(), List.of(root, damaged, bulk));
        assertFalse(before.acceptsDamage(original));
        assertThrows(IllegalArgumentException.class, () -> new CoopStationAuthorityState.Module(
                hardpoint.slot(), hardpoint.variant(), Float.NaN, true, false));
    }

    @Test
    void completeStockStationDestructionStillUsesTheLegacyResultRoute() throws Exception {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            room.h.stationBaseline = new NativeStation(room.saved).anchor();
            String round = room.invite(TARGET);
            var host = new CoopBattleBridge(room.h.net, room.h.session, room.now::get, new CoopSharedPauseCoordinator());
            set(host, "delegated", room.h.co);
            var result = new CoopBattleResult(round, room.a.id(), "WIN", 3, List.of(TARGET), List.of());
            assertNull(host.prepareStationResult(result, ""));
        }
    }

    private static CoopBattleResult battle(String round, String actor) {
        var member = new CoopFleetSnapshot.Member("guest-local-root", "station", "stock_root", "", "", 0, .02f);
        return new CoopBattleResult(round, actor, "WIN", 3, List.of(), List.of(
                new CoopBattleResult.SurvivingFleet(TARGET, List.of(member))));
    }

    /** Use engine implementations for OrbitalStation and FleetMemberStatus, with just the world wiring mocked. */
    private static final class NativeStation {
        final FleetMemberStatusAPI status = nativeStatus();
        final OrbitalStation industry = new OrbitalStation();
        float cr = .7f;
        boolean repairsSuspended;
        final MarketAPI market;
        final FleetMemberAPI member;
        final CampaignFleetAPI fleet;
        final SectorAPI sector;
        final InteractionDialogAPI dialog;

        NativeStation(Map<String, Object> data) throws Exception {
            var spec = api(IndustrySpecAPI.class, (name, args) -> "hasTag".equals(name) ? true : null);
            var specField = BaseIndustry.class.getDeclaredField("spec");
            var idField = BaseIndustry.class.getDeclaredField("id");
            specField.setAccessible(true);
            specField.set(industry, spec);
            idField.setAccessible(true);
            idField.set(industry, "orbitalstation");
            var wing = api(ShipVariantAPI.class, (name, args) -> "getHullVariantId".equals(name) ? "stock_wing" : null);
            var bulk = api(ShipVariantAPI.class, (name, args) -> "getHullVariantId".equals(name) ? "stock_bulk" : null);
            var variant = api(ShipVariantAPI.class, (name, args) -> switch (name) {
                case "getHullVariantId" -> "stock_root";
                case "getModuleSlots" -> List.of("left", "core");
                case "getModuleVariant" -> "left".equals(args[0]) ? wing : bulk;
                default -> null;
            });
            var tracker = api(RepairTrackerAPI.class, (name, args) -> switch (name) {
                case "setCR" -> { cr = (float) args[0]; yield null; }
                case "getCR" -> cr;
                case "setSuspendRepairs" -> { repairsSuspended = (boolean) args[0]; yield null; }
                case "isSuspendRepairs" -> repairsSuspended;
                default -> null;
            });
            member = api(FleetMemberAPI.class, (name, args) -> switch (name) {
                case "isStation" -> true;
                case "getId" -> "original-stock-station";
                case "getHullId" -> "station";
                case "getStatus" -> status;
                case "getVariant" -> variant;
                case "getRepairTracker" -> tracker;
                default -> null;
            });
            var fleetData = api(FleetDataAPI.class, (name, args) -> "getMembersListCopy".equals(name)
                    ? List.of(member) : null);
            var fleetMemory = api(MemoryAPI.class, (name, args) -> "get".equals(name) ? market() : null);
            fleet = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "original-station-fleet";
                case "getFleetData" -> fleetData;
                case "isAlive", "isStationMode" -> true;
                case "getMemoryWithoutUpdate" -> fleetMemory;
                default -> null;
            });
            var tokenMemory = api(MemoryAPI.class, (name, args) -> "get".equals(name) ? fleet : null);
            var token = api(SectorEntityToken.class, (name, args) -> switch (name) {
                case "hasTag" -> true;
                case "getMemoryWithoutUpdate" -> tokenMemory;
                default -> null;
            });
            market = api(MarketAPI.class, (name, args) -> switch (name) {
                case "getId" -> "jangala";
                case "getIndustries" -> List.of(industry);
                case "getConnectedEntities" -> Set.of(token);
                default -> null;
            });
            var economy = api(EconomyAPI.class, (name, args) -> "getMarket".equals(name) ? market : null);
            var player = api(CampaignFleetAPI.class, (name, args) -> "isPlayerFleet".equals(name) ? true : null);
            sector = api(SectorAPI.class, (name, args) -> switch (name) {
                case "getEconomy" -> economy;
                case "getPersistentData" -> data;
                case "getPlayerFleet" -> player;
                default -> null;
            });
            var nativeBattle = api(BattleAPI.class, (name, args) -> switch (name) {
                case "getNonPlayerSide" -> List.of(fleet);
                case "getPlayerSide" -> List.of(player);
                default -> null;
            });
            var context = api(FleetEncounterContextPlugin.class, (name, args) -> "getBattle".equals(name) ? nativeBattle : null);
            var plugin = api(InteractionDialogPlugin.class, (name, args) -> "getContext".equals(name) ? context : null);
            dialog = api(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> fleet;
                case "getPlugin" -> plugin;
                default -> null;
            });
        }

        private MarketAPI market() { return market; }

        CoopStationAuthorityState.Anchor anchor() {
            return CoopStationAuthorityState.read(sector, TARGET);
        }
    }

    private static FleetMemberStatusAPI nativeStatus() {
        try {
            var type = Class.forName("com.fs.starfarer.campaign.fleet.FleetMemberStatus");
            var row = Class.forName(type.getName() + "$ShipStatus");
            var unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            var nativeStatus = (FleetMemberStatusAPI) ((sun.misc.Unsafe) unsafeField.get(null)).allocateInstance(type);
            var rowFactory = row.getDeclaredConstructor(type);
            rowFactory.setAccessible(true);
            var statuses = Array.newInstance(row, 3);
            for (int i = 0; i < 3; i++) Array.set(statuses, i, rowFactory.newInstance(nativeStatus));
            var statusField = type.getDeclaredField("status");
            statusField.setAccessible(true);
            statusField.set(nativeStatus, statuses);
            return nativeStatus;
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }
}
