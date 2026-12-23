package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.GenericPluginManagerAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import coop.compat.CoopNexPublicAccess;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotStore;
import exerelin.campaign.intel.groundbattle.GroundBattleIntel;
import exerelin.campaign.intel.groundbattle.GroundBattleSide;
import exerelin.campaign.intel.groundbattle.plugins.AbilityPlugin;
import exerelin.campaign.intel.groundbattle.plugins.FireSupportAbilityPlugin;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.listenerManager;
import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexGroundOrbitalSupportTest {
    @Test void aCommissionedNeutralInvasionAppearsInTheSameGroundBattleRegistry() throws Exception {
        var registered = Class.forName(NexAuthorizedInvasion.GROUND_BATTLE_TYPE, false, getClass().getClassLoader());
        assertTrue(GroundBattleIntel.class.isAssignableFrom(registered));
        assertEquals(NativeCareerMissions.group(GroundBattleIntel.class.getName()), NativeCareerMissions.group(registered.getName()));
        assertTrue(CoopNexPublicAccess.has(registered, false, "getOutcome"));
        assertTrue(CoopNexPublicAccess.has(registered, false, "getSide", boolean.class));
        assertTrue(CoopNexPublicAccess.has(registered, false, "getMarket"));
        assertTrue(CoopNexPublicAccess.has(registered, false, "getIndustries"));
    }

    @Test void onlyAnEligibleOrbitingSeatCanCommitItsFuelWithoutLandingATroop() throws Exception {
        var previous = Global.getSettings();
        var previousSector = Global.getSector();
        var definitions = new JSONObject(Map.of("industries", new JSONObject(), "conditions", new JSONObject(),
                "abilities", new JSONObject(), "unitTypes", new JSONObject(), "plugins", new JSONObject(),
                "natoAlphabet", new JSONArray(), "builtInFactions", new JSONArray()));
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getMergedJSONForMod" -> definitions;
            case "getMergedSpreadsheetDataForMod" -> new JSONArray();
            case "getFloat" -> 3f;
            default -> null;
        }));
        try {
            for (String seat : List.of("A", "B", "C")) {
                CoopGuestSnapshotStore.bindSession("siege-" + seat);
                var save = new HashMap<String, Object>();
                var flags = memory(new HashMap<>());
                var listeners = listenerManager(new ArrayList<>());
                var plugins = proxy(GenericPluginManagerAPI.class, (name, args) -> null);
                var sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                    case "getPersistentData" -> save;
                    case "getMemoryWithoutUpdate" -> flags;
                    case "getListenerManager" -> listeners;
                    case "getGenericPlugins" -> plugins;
                    default -> null;
                });
                Global.setSector(sector);
                var battle = new SiegeBattle();
                var cargo = proxy(CargoAPI.class, (name, args) -> "getMaxFuel".equals(name) ? 100f : null);
                var fleet = proxy(CampaignFleetAPI.class, (name, args) -> "getCargo".equals(name) ? cargo : null);
                String key = NexGroundFireSupport.BATTLE_KEY + "market";
                var position = new NexGroundFireSupport.Position(battle, null, fleet, true, "market");
                var defender = new NexGroundFireSupport.Position(battle, null, fleet, false, "market");
                NexGroundFireSupport.Access access = (actor, deployment) -> !key.equals(deployment) ? null : seat.equals(actor) ? position : defender;
                var ledger = new CareerTransfers(save, "H");
                var support = new NexGroundFireSupport(sector, ledger, access);

                for (String player : List.of("H", "A", "B", "C")) fuel(player, "siege-" + seat, player.equals(seat) ? 39 : 100);
                assertTrue(support.siegeControls(seat, key, position).isEmpty());
                fuel(seat, "siege-" + seat, 40);
                assertEquals(List.of("ORBITAL.SIEGE_ON"), support.siegeControls(seat, key, position).stream().map(CareerBoard.Choice::id).toList());
                for (String player : List.of("H", "A", "B", "C")) if (!seat.equals(player)) {
                    assertTrue(support.siegeControls(player, key, defender).isEmpty());
                    assertNotEquals("已开启本人围攻轰炸模式", support.request(player, key, "ORBITAL.SIEGE_ON"));
                }
                assertEquals("已开启本人围攻轰炸模式", support.request(seat, key, "ORBITAL.SIEGE_ON"));
                var restored = new NexGroundFireSupport(sector, ledger, access);
                assertEquals(List.of("ORBITAL.SIEGE_OFF"), restored.siegeControls(seat, key, position).stream().map(CareerBoard.Choice::id).toList());
                assertEquals("已关闭本人围攻轰炸模式", restored.request(seat, key, "ORBITAL.SIEGE_OFF"));
                assertTrue(ledger.pending("H").isEmpty());
            }
        } finally {
            CoopGuestSnapshotStore.clear();
            Global.setSettings(previous);
            Global.setSector(previousSector);
        }
    }

    private static void fuel(String player, String room, int fuel) {
        var snapshot = new CoopGuestSnapshot();
        snapshot.setPlayerId(player);
        snapshot.setSessionId(room);
        snapshot.setCargo(List.of(new CoopGuestSnapshot.CargoStack("RESOURCES", Commodities.FUEL, fuel)));
        CoopGuestSnapshotStore.publish(player, snapshot);
    }

    public static final class SiegeBattle extends GroundBattleIntel {
        private final GroundBattleSide support = new SiegeSide(this);

        SiegeBattle() { super(proxy(MarketAPI.class, (name, args) -> null), null, null); }

        @Override public GroundBattleSide getSide(boolean attacker) { return attacker ? support : super.getSide(false); }
    }

    public static final class SiegeSide extends GroundBattleSide {
        SiegeSide(GroundBattleIntel battle) { super(battle, true); }

        @Override public AbilityPlugin getAbilityById(String id) { return new SiegeFuelCost(); }
    }

    public static final class SiegeFuelCost extends FireSupportAbilityPlugin {
        @Override public int getFuelCost(CampaignFleetAPI fleet) { return 40; }
    }
}
