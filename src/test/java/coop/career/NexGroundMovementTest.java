package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.GenericPluginManagerAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.intel.groundbattle.GroundBattleIntel;
import exerelin.campaign.intel.groundbattle.GBDataManager;
import exerelin.campaign.intel.groundbattle.GroundUnit;
import exerelin.campaign.intel.groundbattle.GroundUnitDef;
import exerelin.campaign.intel.groundbattle.IndustryForBattle;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.listenerManager;
import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexGroundMovementTest {
    @Test void aGuestWithdrawalNeedsItsOwnFleetAtTheNativeMoveAndReturnsOnlyItsOwnSurvivors() {
        var originalSector = Global.getSector();
        var originalSettings = Global.getSettings();
        var definitions = new JSONObject(Map.of("industries", new JSONObject(), "conditions", new JSONObject(),
                "abilities", new JSONObject(), "unitTypes", new JSONObject(), "plugins", new JSONObject(),
                "natoAlphabet", new JSONArray(), "builtInFactions", new JSONArray()));
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getMergedJSONForMod" -> definitions;
            case "getMergedSpreadsheetDataForMod" -> new JSONArray();
            case "getScriptClassLoader" -> NexGroundMovementTest.class.getClassLoader();
            case "getString" -> args[args.length - 1];
            case "getFloat" -> 3f;
            default -> null;
        }));
        String kind = "coop-withdrawal-fixture";
        var originalAlphabet = List.copyOf(GBDataManager.NATO_ALPHABET);
        try {
            if (GBDataManager.NATO_ALPHABET.size() < 2) GBDataManager.NATO_ALPHABET.addAll(List.of("Alpha", "Bravo"));
            var save = new HashMap<String, Object>();
            var host = new java.util.concurrent.atomic.AtomicReference<CampaignFleetAPI>();
            var listeners = listenerManager(new ArrayList<>());
            var flags = memory(new HashMap<>());
            var sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> flags;
                case "getPlayerFleet" -> host.get();
                case "getListenerManager" -> listeners;
                case "getGenericPlugins" -> proxy(GenericPluginManagerAPI.class, (name, values) -> null);
                default -> null;
            });
            Global.setSector(sector);
            var center = proxy(SectorEntityToken.class, (name, args) -> name.equals("getId") ? "market-center" : null);
            var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getName", "getId" -> "market";
                case "getPrimaryEntity" -> center;
                default -> null;
            });
            var attackers = faction(Factions.PLAYER);
            var battle = new Battle(market, attackers, faction("defender"));
            host.set(fleet("H"));
            var site = battle.addSite("spaceport");
            battle.getSide(true).getMovementPointsPerTurn().modifyFlat("test", 100);
            var definition = new GroundUnitDef(kind, "Retreating infantry", GroundUnit.ForceType.MARINE);
            definition.pluginClass = exerelin.campaign.intel.groundbattle.plugins.GroundUnitPlugin.class.getName();
            definition.personnel = new GroundUnitDef.GroundUnitCommodity(Commodities.MARINES, null, 1);
            definition.dropCostMult = 1;
            GroundUnitDef.addUnitDef(definition);
            var a = fleet("a-original");
            var b = fleet("b-original");
            var c = fleet("c-observer");
            CoopGuestMirrorHandle.publish("A", a);
            CoopGuestMirrorHandle.publish("B", b);
            CoopGuestMirrorHandle.publish("C", c);
            var unitA = registerWithdrawalUnit(save, battle, site, attackers, kind, a, "A", 43);
            var unitB = registerWithdrawalUnit(save, battle, site, attackers, kind, b, "B", 38);
            var ledger = new CareerTransfers(save, "H");
            var deployment = new NexGroundDeployment(sector, "H", ledger, () -> true);
            var card = deployment.cards("A", Map.of()).stream()
                    .filter(row -> row.choices().stream().anyMatch(choice -> "WITHDRAW".equals(choice.id())))
                    .findFirst().orElseThrow();
            for (String other : List.of("H", "B", "C")) {
                assertEquals("此人无法操作", deployment.execute(other, card, "WITHDRAW", Map.of()));
            }
            assertEquals("已下令撤回，回合确认后返还幸存者", deployment.execute("A", card, "WITHDRAW", Map.of()));
            unitB.orderWithdrawal();
            deployment.observeTurn(battle, 1, true);
            assertFalse(unitB.isWithdrawing(), "Native AI must not withdraw a guest's paid units");
            CoopGuestMirrorHandle.clearIfSame("A", a);
            unitA.executeMove(false);
            assertSame(site, unitA.getLocation());
            deployment.observeTurn(battle, 1, false);
            battle.turn(2);
            deployment.advance();
            assertTrue(ledger.pending("A").isEmpty());

            deployment.release();
            var marineInventory = new java.util.concurrent.atomic.AtomicInteger(30);
            var withNewFleet = fleet("a-reconnected", proxy(CargoAPI.class, (name, args) -> switch (name) {
                case "getCommodityQuantity" -> Commodities.MARINES.equals(args[0]) ? (float) marineInventory.get() : 0f;
                case "addCommodity" -> { if (Commodities.MARINES.equals(args[0])) marineInventory.addAndGet(((Number) args[1]).intValue()); yield null; }
                default -> null;
            }));
            CoopGuestMirrorHandle.publish("A", withNewFleet);
            var restored = new NexGroundDeployment(sector, "H", new CareerTransfers(save, "H"), () -> true);
            restored.cards("A", Map.of());
            restored.observeTurn(battle, 2, true);
            assertSame(withNewFleet, unitA.getFleet());
            unitA.executeMove(false);
            assertNull(unitA.getLocation());
            restored.observeTurn(battle, 2, false);
            battle.turn(3);
            restored.advance();
            var result = ledger.pending("A");
            assertEquals(1, result.size());
            assertEquals(43, result.get(0).quantity());
            assertEquals(Commodities.MARINES, result.get(0).item());
            ledger.acknowledge("B", result.get(0).id(), "APPLIED");
            restored.advance();
            assertEquals(result, ledger.pending("A"));
            assertEquals(38, unitB.getMarines());
            assertSame(site, unitB.getLocation());
            for (String other : List.of("H", "B", "C")) assertTrue(ledger.pending(other).isEmpty());

            var receipt = result.get(0);
            var local = new CareerTransfers(new HashMap<>(), "reconnected-A");
            assertEquals("REFUSED", local.apply("C", receipt, withNewFleet));
            assertEquals("APPLIED", local.apply("A", receipt, withNewFleet));
            assertEquals("APPLIED", local.apply("A", receipt, withNewFleet));
            assertEquals(73, marineInventory.get());
            ledger.acknowledge("A", receipt.id(), "APPLIED");
            restored.advance();
            restored.advance();
            assertTrue(ledger.pending("A").isEmpty());
            assertTrue(restored.cards("A", Map.of()).stream().anyMatch(row -> row.detail().contains("累计阵亡 7")));
        } finally {
            GBDataManager.NATO_ALPHABET.clear();
            GBDataManager.NATO_ALPHABET.addAll(originalAlphabet);
            GroundUnitDef.getUNIT_DEFS().removeIf(def -> kind.equals(def.id));
            GroundUnitDef.getUNIT_DEFS_BY_ID().remove(kind);
            CoopGuestMirrorHandle.clear();
            Global.setSector(originalSector);
            Global.setSettings(originalSettings);
        }
    }

    private static GroundUnit registerWithdrawalUnit(Map<String, Object> save, Battle battle, IndustryForBattle site,
                                                    FactionAPI faction, String kind, CampaignFleetAPI fleet, String actor, int count) {
        String order = "withdrawal-" + actor;
        var unit = NexOwnedGroundUnit.create(battle, kind, faction, true, count, fleet, order, actor);
        unit.setLocation(site);
        unit.data.put("coop.ground.nativeSource.v1", CoopNexCommandLedger.json(List.of(actor, fleet.getId())));
        save.put("coop.career.nexGroundBattleRefs.v1", new HashMap<String, IntelInfoPlugin>(Map.of("battle", battle)));
        CareerBoard.table(save, "nexGroundDeployment").put(order, CoopNexCommandLedger.json(Map.ofEntries(
                Map.entry("id", order), Map.entry("actor", actor), Map.entry("battle", "battle"), Map.entry("industry", "spaceport"),
                Map.entry("quote", "original"), Map.entry("marines", 50), Map.entry("supplies", 1), Map.entry("state", "DEPLOYED"),
                Map.entry("unit", unit.id), Map.entry("withdrawalTurn", 0), Map.entry("refundedMarines", 0), Map.entry("formed", 1))));
        return unit;
    }

    @Test void onlyThePaidOwnersCommandSurvivesReloadAndConsumesNativeMovementPoints() {
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        var definitions = new JSONObject(Map.of("industries", new JSONObject(), "conditions", new JSONObject(),
                "abilities", new JSONObject(), "unitTypes", new JSONObject(), "plugins", new JSONObject(),
                "natoAlphabet", new JSONArray(), "builtInFactions", new JSONArray()));
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getMergedJSONForMod" -> definitions;
            case "getMergedSpreadsheetDataForMod" -> new JSONArray();
            case "getScriptClassLoader" -> NexGroundMovementTest.class.getClassLoader();
            case "getColor" -> java.awt.Color.WHITE;
            case "getFloat" -> 3f;
            default -> null;
        }));
        String testType = "coop-movement-fixture";
        try {
            var save = new HashMap<String,Object>();
            var listener = listenerManager(new ArrayList<>());
            var attacker = faction(Factions.PLAYER);
            var defender = faction("defender");
            var hostFleet = fleet("h");
            var publishedHost = new java.util.concurrent.atomic.AtomicReference<CampaignFleetAPI>();
            var sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> memory(new HashMap<>());
                case "getListenerManager" -> listener;
                case "getGenericPlugins" -> proxy(GenericPluginManagerAPI.class, (method, values) -> null);
                case "getPlayerFleet" -> publishedHost.get();
                case "getFaction" -> attacker;
                default -> null;
            });
            Global.setSector(sector);
            var center = proxy(SectorEntityToken.class, (name, args) -> name.equals("getId") ? "market-center" : null);
            var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getName", "getId" -> "market";
                case "getPrimaryEntity" -> center;
                default -> null;
            });
            var battle = new Battle(market, attacker, defender);
            publishedHost.set(hostFleet);
            var from = battle.addSite("ports");
            var to = battle.addSite("barracks");
            battle.getSide(true).getMovementPointsPerTurn().modifyFlat("fixture", 20);
            var a = fleet("a-origin");
            var b = fleet("b-own");
            var c = fleet("c-own");
            CoopGuestMirrorHandle.publish("A", a);
            CoopGuestMirrorHandle.publish("B", b);
            CoopGuestMirrorHandle.publish("C", c);
            var definition = new GroundUnitDef(testType, "fixture", GroundUnit.ForceType.MARINE);
            definition.pluginClass = exerelin.campaign.intel.groundbattle.plugins.GroundUnitPlugin.class.getName();
            GroundUnitDef.addUnitDef(definition);
            var unit = new Unit(battle, testType);
            unit.setAttacker(true);
            unit.setFleet(a);
            unit.setLocation(from);
            unit.data.put("coop.ground.nativeSource.v1", CoopNexCommandLedger.json(List.of("A", a.getId())));
            battle.getSide(true).getUnits().add(unit);
            save.put("coop.career.nexGroundBattleRefs.v1", new HashMap<String,IntelInfoPlugin>(Map.of("battle", battle)));
            CareerBoard.table(save,"nexGroundDeployment").put("order", CoopNexCommandLedger.json(Map.ofEntries(
                    Map.entry("id","order"),Map.entry("actor","A"),Map.entry("battle","battle"),Map.entry("industry","ports"),
                    Map.entry("quote","original"),Map.entry("marines",50),Map.entry("supplies",1), Map.entry("state","DEPLOYED"),
                    Map.entry("unit",unit.id),Map.entry("withdrawalTurn",0),Map.entry("refundedMarines",0),Map.entry("formed",1))));

            var deployment = new NexGroundDeployment(sector, "H", new CareerTransfers(save,"H"), () -> true);
            String move = "MOVE." + CareerBoard.hash("barracks");
            var offered = card(deployment, move);
            assertEquals("此人无法操作", deployment.execute("H", offered, move, Map.of()));
            assertEquals("此人无法操作", deployment.execute("B", offered, move, Map.of()));
            assertEquals("此人无法操作", deployment.execute("C", offered, move, Map.of()));
            assertEquals("已登记本人部队的原生调动", deployment.execute("A", offered, move, Map.of()));
            assertSame(to, unit.getDestination());
            assertEquals(15, battle.getSide(true).getMovementPointsRemaining());
            assertFalse(deployment.execute("A", offered, move, Map.of()).contains("已登记"));
            assertEquals("已撤销本回合调动", deployment.execute("A", card(deployment, "CANCEL_MOVE"), "CANCEL_MOVE", Map.of()));
            assertEquals(20, battle.getSide(true).getMovementPointsRemaining());
            assertEquals("已登记本人部队的原生调动", deployment.execute("A", card(deployment, move), move, Map.of()));

            var restored = new NexGroundDeployment(sector, "H", new CareerTransfers(save,"H"), () -> true);
            var aReloaded = fleet("a-restored");
            CoopGuestMirrorHandle.publish("A", aReloaded);
            restored.observeTurn(battle, 1, true);
            assertSame(aReloaded, unit.getFleet());
            assertSame(to, unit.getDestination());
            unit.executeMove(true);
            restored.observeTurn(battle, 1, false);
            assertSame(to, unit.getLocation());
            assertTrue(restored.cards("A", Map.of()).stream().anyMatch(row -> row.target().equals("barracks")));
            assertTrue(restored.cards("B", Map.of()).isEmpty());
        } finally {
            GroundUnitDef.getUNIT_DEFS().removeIf(def -> testType.equals(def.id));
            GroundUnitDef.getUNIT_DEFS_BY_ID().remove(testType);
            CoopGuestMirrorHandle.clear();
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }

    private static CareerBoard.Card card(NexGroundDeployment deployment, String action) {
        return deployment.cards("A", Map.of()).stream()
                .filter(row -> row.choices().stream().anyMatch(choice -> action.equals(choice.id()))).findFirst().orElseThrow();
    }

    private static FactionAPI faction(String id) {
        return proxy(FactionAPI.class, (name, args) -> name.equals("getId") || name.startsWith("getDisplayName") ? id : null);
    }

    private static CampaignFleetAPI fleet(String id) {
        return fleet(id, proxy(CargoAPI.class, (method, values) -> null));
    }

    private static CampaignFleetAPI fleet(String id, CargoAPI cargo) {
        var location = proxy(LocationAPI.class, (name, args) -> null);
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getId" -> id;
            case "getContainingLocation" -> location;
            case "getCargo" -> cargo;
            case "getFleetData" -> proxy(FleetDataAPI.class, (method, values) -> null);
            case "isAlive" -> true;
            default -> null;
        });
    }

    public static final class Battle extends GroundBattleIntel {
        Battle(MarketAPI market, FactionAPI attack, FactionAPI defense) { super(market, attack, defense); turnNum = 1; }
        @Override public boolean isFleetInRange(CampaignFleetAPI fleet) { return fleet != null; }
        @Override public boolean isPlayerInRange() { return false; }
        void turn(int number) { turnNum = number; }
        IndustryForBattle addSite(String id) {
            var industry = proxy(Industry.class, (name, args) -> name.equals("getId") || name.equals("getCurrentName") ? id : null);
            var site = new IndustryForBattle(this, industry);
            getIndustries().add(site);
            return site;
        }
    }

    public static final class Unit extends GroundUnit {
        Unit(GroundBattleIntel battle, String definition) {
            super(battle, definition, 0, 1);
            getPersonnelMap().put(Commodities.MARINES, 50);
        }
        @Override public String generateName() { return "Guest infantry"; }
        @Override public int getSize() { return getMarines(); }
        @Override public int getDeployCost() { return 5; }
    }
}
