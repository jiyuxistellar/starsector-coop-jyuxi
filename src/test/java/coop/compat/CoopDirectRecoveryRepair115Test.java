package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.EngagementOutcome;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.Status;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.MutableValue;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Exercises the stock dialog option through both shared recovery adapters, using campaign API doubles. */
class CoopDirectRecoveryRepair115Test {
    @BeforeAll static void initialize() throws Exception {
        CoopD11BDRecoveryTest.initialize();
    }

    @Test void boundRecoveryContinueKeepsRepairAlongsideEnemySalvageCreditsAndMaterials() throws JSONException {
        verifyDirectContinuation(true);
    }

    @Test void lateWrappedRecoveryContinueKeepsRepairAlongsideEnemySalvageCreditsAndMaterials() throws JSONException {
        verifyDirectContinuation(false);
    }

    private static void verifyDirectContinuation(boolean boundDialog) throws JSONException {
        try (var world = new CoopD11BDRecoveryTest.World()) {
            var rawReadiness = new MutableValue(.2f);
            var healthy = ship("healthy", 1f, new MutableValue(.7f));
            var own = ship("damaged", 1f, rawReadiness);
            var destroyed = ship("destroyed", 0f, new MutableValue(.2f));
            world.owned.addAll(List.of(healthy, own, destroyed));

            var credits = new MutableValue(0);
            var lootCredits = new MutableValue(0);
            var loot = new ArrayList<CargoStackAPI>();
            var cargo = api(CargoAPI.class, (name, args) -> name.equals("getCredits") ? credits : null);
            var material = api(CargoStackAPI.class, (name, args) -> switch (name) {
                case "getSize" -> 20f;
                case "getData", "getDisplayName" -> "supplies";
                case "getType" -> CargoAPI.CargoItemType.RESOURCES;
                default -> null;
            });
            var lootCargo = api(CargoAPI.class, (name, args) -> switch (name) {
                case "getCredits" -> lootCredits;
                case "getStacksCopy" -> new ArrayList<>(loot);
                case "clear" -> { loot.clear(); yield null; }
                default -> null;
            });
            var localFleet = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isPlayerFleet" -> true;
                case "getStats" -> world.stats;
                case "getFleetData" -> world.data;
                case "getCargo" -> cargo;
                default -> null;
            });
            Global.setSector(api(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> localFleet;
                case "getPersistentData" -> world.saved;
                default -> null;
            }));
            var generatedCredits = new AtomicInteger();
            var nativeExit = new AtomicInteger();
            var context = new FleetEncounterContext() {
                @Override public EngagementOutcome getLastEngagementOutcome() { return EngagementOutcome.BATTLE_PLAYER_WIN; }
                @Override public boolean didPlayerWinLastEngagement() { return true; }
                @Override public DataForEncounterSide getWinnerData() { return world.side; }
                @Override public DataForEncounterSide getLoserData() { return world.loser; }
                @Override public DataForEncounterSide getDataFor(CampaignFleetAPI fleet) {
                    return fleet == world.enemy ? world.loser : world.side;
                }
                @Override public CargoAPI getLoot() { return lootCargo; }
                @Override public int getCreditsLooted() { return generatedCredits.get(); }
            };
            context.setBattle(world.battle);
            var menu = new CoopD11BDRecoveryTest.Menu(context, localFleet, world.enemy) {
                @Override public void optionSelected(String text, Object option) {
                    if (option == OptionId.CONTINUE_LEAVE) nativeExit.incrementAndGet();
                }
            };
            var enemy = world.ship("enemy", false, false);
            world.side.addEnemy(enemy, Status.DISABLED);
            world.loser.addOwn(enemy, Status.DISABLED);
            var players = world.players();
            var dialog = api(InteractionDialogAPI.class, (name, args) -> null);
            var binding = boundDialog ? CoopNativeRewardHooks.bind(menu, dialog) : dialog;
            var nativeContinuation = new AtomicInteger();
            CoopNativeRewardHooks.run(menu, dialog, world.rewards, players, OptionId.RECOVERY_CONTINUE, "", () -> {
                nativeContinuation.incrementAndGet();
                generatedCredits.set(150);
                credits.add(150);
                loot.add(material);
                // Damage data can be reset by the native transition. Capture it while the roster is live.
                rawReadiness.set(.7f);
            });

            assertEquals(1, nativeContinuation.get());
            assertEquals(1, nativeExit.get());
            assertEquals(0, credits.get());
            assertTrue(loot.isEmpty());
            var pools = pools(world.saved);
            assertEquals(4, pools.size(), "repair, defeated hull, credits and materials");
            var repair = pools.stream().filter(pool -> pool.has("repairEncounter")).findFirst().orElseThrow();
            var choices = repair.getJSONArray("items");
            assertEquals(1, choices.length(), "healthy and destroyed hulls do not enter the surviving repair pool");
            var row = choices.getJSONObject(0);
            assertEquals("REPAIR", row.getString("kind"));
            assertEquals("damaged", row.getString("memberId"));
            assertEquals(world.session.localPlayerId(), row.getString("fixedOwner"));
            assertTrue(row.getBoolean("recoveryChoice"));
            assertFalse(repair.getBoolean("resolved"), "only the owner can choose whether to repair");
            assertSame(own, world.owned.get(1), "offering a repair must not move or replace the ship");

            CoopNativeRewardHooks.run(menu, dialog, world.rewards, players, OptionId.CONTINUE_LOOT, "",
                    () -> fail("already escrowed loot must not be regenerated"));
            assertEquals(4, pools(world.saved).size(), "a later loot event must not duplicate the repair offer");
            assertEquals(1, nativeExit.get());
            java.lang.ref.Reference.reachabilityFence(binding);
        }
    }

    @Test void soloRecoveryContinueStillRunsOnlyTheNativeRecoveryChoice() throws JSONException {
        try (var world = new CoopD11BDRecoveryTest.World()) {
            var own = ship("solo", 1f, new MutableValue(.2f));
            world.owned.add(own);
            var context = new FleetEncounterContext() {
                @Override public EngagementOutcome getLastEngagementOutcome() { return EngagementOutcome.BATTLE_PLAYER_WIN; }
            };
            context.setBattle(world.battle);
            var menu = new CoopD11BDRecoveryTest.Menu(context, world.player, world.enemy);
            var dialog = api(InteractionDialogAPI.class, (name, args) -> null);
            var nativeCalls = new AtomicInteger();
            CoopNativeRewardHooks.run(menu, dialog, world.rewards, Set.of(world.session.localPlayerId()),
                    OptionId.RECOVERY_CONTINUE, "", nativeCalls::incrementAndGet);
            assertEquals(1, nativeCalls.get());
            assertTrue(pools(world.saved).isEmpty());
            assertSame(own, world.owned.get(0));
        }
    }

    private static List<JSONObject> pools(Map<String,Object> data) throws JSONException {
        var stored = (Map<?,?>) data.getOrDefault("coop.sharedRewardPools.v1", Map.of());
        var pools = new ArrayList<JSONObject>();
        for (Object storedPool : stored.values()) pools.add(new JSONObject(storedPool.toString()));
        return pools;
    }

    private static FleetMemberAPI ship(String id, float hull, MutableValue rawReadiness) {
        var status = api(FleetMemberStatusAPI.class, (name, args) -> name.equals("getHullFraction") ? hull : null);
        var repair = api(RepairTrackerAPI.class, (name, args) -> switch (name) {
            case "getBaseCR", "getCR" -> rawReadiness.get();
            case "getMaxCR" -> .7f;
            default -> null;
        });
        return api(FleetMemberAPI.class, (name, args) -> switch (name) {
            case "getId", "getShipName" -> id;
            case "getStatus" -> status;
            case "getRepairTracker" -> repair;
            default -> null;
        });
    }
}
