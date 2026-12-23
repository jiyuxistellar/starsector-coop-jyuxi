package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CoreUITabId;
import com.fs.starfarer.api.campaign.CustomProductionPickerDelegate;
import com.fs.starfarer.api.campaign.FactionProductionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemPlugin.RightClickActionHelper;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.impl.items.ShroudedSubstratePlugin;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RuleAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.fs.starfarer.api.campaign.CargoAPI.CargoItemType.SPECIAL;
import static com.fs.starfarer.api.campaign.FactionProductionAPI.ProductionItemType.WEAPON;
import static com.fs.starfarer.api.impl.campaign.ids.Tags.DWELLER;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopSubstrateAssemblyTest {
    private final SettingsAPI settings = Global.getSettings();
    private final SectorAPI sector = Global.getSector();
    private final SoundPlayerAPI sound = Global.getSoundPlayer();
    private static final String KNOWS = ShroudedSubstratePlugin.PLAYER_CAN_MAKE_WEAPONS;
    private static final String STOCK = ShroudedSubstratePlugin.SHROUDED_SUBSTRATE_AVAILABLE;

    @BeforeEach void setup() {
        var specs = Map.of("ray", weapon("ray", 2), "spike", weapon("spike", 3), "foreign", weapon("foreign", 0));
        Global.setSettings(proxy(SettingsAPI.class, (m, p) -> switch (m) {
            case "getColor" -> Color.WHITE;
            case "getAllWeaponSpecs" -> List.copyOf(specs.values());
            case "getWeaponSpec" -> specs.get(p[0]);
            default -> null;
        }));
        Global.setSoundPlayer(proxy(SoundPlayerAPI.class, (m, p) -> null));
    }

    @AfterEach void restore() {
        Global.setSettings(settings);
        Global.setSector(sector);
        Global.setSoundPlayer(sound);
    }

    @Test void fourSeatsUseOnlyTheirOwnNativeCargoAndAnalysisStaysWithTheResearcher() {
        var worlds = List.of(new World("host"), new World("a"), new World("b"), new World("c"));
        var researcher = worlds.get(2);
        researcher.open();
        assertFalse(researcher.select("analyze"));
        researcher.local.set("$saidWeaponized", true);
        assertTrue(researcher.select("analyze"));
        assertEquals(7f, researcher.grid.substrate);
        var selected = researcher.picker();
        assertEquals(Set.of("ray", "spike"), selected.getAvailableWeapons());
        var order = order(4, item("ray", 2));
        selected.notifyProductionSelected(order);
        selected.notifyProductionSelected(order);
        assertEquals(3f, researcher.grid.substrate);
        assertEquals(2f, researcher.grid.weapons.get("ray"));
        assertEquals(3, researcher.player.getInt(STOCK));
        for (var other : worlds) {
            if (other == researcher) continue;
            other.open();
            assertFalse(other.select("picker"));
            assertFalse(other.player.getBoolean(KNOWS));
            assertTrue(other.grid.weapons.isEmpty());
            assertEquals(7f, other.grid.substrate);
        }
    }

    @Test void theCallerMustRetainTheSameCargoWindowSeatAndCurrentIngredients() {
        var buyer = new World("a");
        buyer.open();
        buyer.player.set(KNOWS, true);
        var first = buyer.picker();
        buyer.open();
        first.notifyProductionSelected(order(2, item("ray", 1)));
        assertEquals(7f, buyer.grid.substrate);
        var second = buyer.picker();
        buyer.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "c");
        second.notifyProductionSelected(order(2, item("ray", 1)));
        assertEquals(7f, buyer.grid.substrate);
        buyer.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "a");
        buyer.open();
        var third = buyer.picker();
        buyer.grid.substrate = 1;
        third.notifyProductionSelected(order(2, item("ray", 1)));
        assertEquals(1f, buyer.grid.substrate);
        assertTrue(buyer.grid.weapons.isEmpty());
        buyer.grid.substrate = 7;
        var closed = buyer.picker();
        assertTrue(buyer.select("close"));
        closed.notifyProductionSelected(order(2, item("ray", 1)));
        assertEquals(7f, buyer.grid.substrate);
    }

    @Test void storageAssemblyRollsBackAnIncompleteDeliveryAndAllowsAProperNewConfirmation() {
        var world = new World("b");
        world.docked = proxy(InteractionDialogAPI.class, (m, p) -> null);
        world.tab = null;
        world.open();
        world.player.set(KNOWS, true);
        var badCost = world.picker();
        badCost.notifyProductionSelected(order(1, item("ray", 1)));
        assertEquals(7f, world.grid.substrate);
        var badRecipe = world.picker();
        badRecipe.notifyProductionSelected(order(2, item("foreign", 1)));
        assertEquals(7f, world.grid.substrate);
        world.grid.failWeapon = "spike";
        var valid = order(5, item("ray", 1), item("spike", 1));
        world.picker().notifyProductionSelected(valid);
        assertEquals(7f, world.grid.substrate);
        assertEquals(0f, world.grid.weapons.get("ray"));
        world.grid.failWeapon = null;
        world.picker().notifyProductionSelected(valid);
        assertEquals(2f, world.grid.substrate);
        assertEquals(1f, world.grid.weapons.get("ray"));
        assertEquals(1f, world.grid.weapons.get("spike"));
    }

    private static FactionProductionAPI order(int cost, FactionProductionAPI.ItemInProductionAPI... rows) {
        return proxy(FactionProductionAPI.class, (m, p) -> switch (m) {
            case "getCurrent" -> List.of(rows);
            case "getTotalCurrentCost" -> cost;
            default -> null;
        });
    }

    private static FactionProductionAPI.ItemInProductionAPI item(String id, int count) {
        return proxy(FactionProductionAPI.ItemInProductionAPI.class, (m, p) -> switch (m) {
            case "getType" -> WEAPON;
            case "getSpecId" -> id;
            case "getQuantity" -> count;
            default -> null;
        });
    }

    private static WeaponSpecAPI weapon(String name, int cost) {
        return proxy(WeaponSpecAPI.class, (m, p) -> switch (m) {
            case "getTags" -> Set.of(DWELLER, "substrate_" + cost);
            case "hasTag" -> cost > 0 && DWELLER.equals(p[0]);
            case "getWeaponId", "getWeaponName" -> name;
            default -> null;
        });
    }

    private static final class Grid {
        float substrate = 7f;
        String failWeapon;
        final Map<String, Float> weapons = new HashMap<>();
        final RightClickActionHelper helper = proxy(RightClickActionHelper.class, (m, p) -> switch (m) {
            case "getNumItems" -> p[0] == SPECIAL ? substrate : weapons.getOrDefault((String) p[1], 0f);
            case "removeFromClickedStackFirst" -> { substrate -= (int) p[0]; yield null; }
            case "removeFromAnyStack" -> { weapons.merge((String) p[1], -(float) (int) p[2], Float::sum); yield null; }
            case "addItems" -> {
                if (p[0] == SPECIAL) substrate += (float) p[2];
                else if (p[1].equals(failWeapon)) throw new IllegalStateException("inventory grid rejected delivery");
                else weapons.merge((String) p[1], (float) p[2], Float::sum);
                yield null;
            }
            default -> null;
        });
    }

    private static final class World {
        final Map<String, Object> save = new HashMap<>();
        final MemoryAPI player = memory();
        final MemoryAPI local = memory();
        final Grid grid = new Grid();
        final List<Object> scripts = new ArrayList<>();
        CoreUITabId tab = CoreUITabId.CARGO;
        InteractionDialogAPI docked, dialog;
        CustomProductionPickerDelegate picker;
        RuleBasedInteractionDialogPluginImpl plugin;
        final Map<String, MemoryAPI> scopes = Map.of(MemKeys.PLAYER, player, MemKeys.LOCAL, local);
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (m, p) -> null);
        final OptionPanelAPI options = proxy(OptionPanelAPI.class, (m, p) -> null);
        final TextPanelAPI text = proxy(TextPanelAPI.class, (m, p) -> null);
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class, (m, p) -> switch (m) {
            case "getCurrentCoreTab" -> tab;
            case "getCurrentInteractionDialog" -> docked;
            default -> null;
        });
        final RulesAPI rules = proxy(RulesAPI.class, (m, p) -> {
            if (!m.equals("getBestMatching")) return null;
            String id = switch ((String) p[1]) {
                case "ShroudedSubstrateRightClick" -> player.getBoolean(KNOWS)
                        ? "shroudedSubstrateWasAnalyzed" : "shroudedSubstrateBegin";
                case "DialogOptionSelected" -> local.getString("$option");
                default -> (String) p[1];
            };
            return proxy(RuleAPI.class, (method, ignored) -> switch (method) {
                case "getId" -> id;
                case "getOptions", "getScriptCopy" -> List.of();
                case "runScript" -> {
                    if (id.equals("shroudedSubstrateOptSelF")) player.set(KNOWS, true);
                    yield null;
                }
                default -> null;
            });
        });
        final SectorAPI sector = proxy(SectorAPI.class, (m, p) -> switch (m) {
            case "getPersistentData" -> save;
            case "getCampaignUI" -> ui;
            case "getPlayerFleet" -> fleet;
            case "getPlayerMemoryWithoutUpdate" -> player;
            case "getTransientScripts" -> scripts;
            case "addTransientScript" -> { scripts.add(p[0]); yield null; }
            case "removeTransientScriptsOfClass" -> { scripts.removeIf(((Class<?>) p[0])::isInstance); yield null; }
            case "getRules" -> rules;
            default -> null;
        });

        World(String playerId) { save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, playerId); }

        void open() {
            Global.setSector(sector);
            var source = new RuleBasedInteractionDialogPluginImpl("ShroudedSubstrateRightClick") {
                @Override public Map<String, MemoryAPI> getMemoryMap() { return scopes; }
            };
            plugin = source;
            plugin.setCustom1(grid.helper);
            dialog = proxy(InteractionDialogAPI.class, (m, p) -> switch (m) {
                case "getPlugin" -> source;
                case "getTextPanel" -> text;
                case "getOptionPanel" -> options;
                case "getInteractionTarget" -> fleet;
                case "showCustomProductionPicker" -> { picker = (CustomProductionPickerDelegate) p[0]; yield null; }
                default -> null;
            });
            assertTrue(CoopSubstrateAssembly.rule("open", dialog, scopes));
        }

        boolean select(String action) {
            local.set("$option", action.equals("close") ? "defaultLeave" : "shroudedSubstrateOptSelF");
            return CoopSubstrateAssembly.rule(action, dialog, scopes);
        }

        CustomProductionPickerDelegate picker() {
            assertTrue(select("picker"));
            return picker;
        }
    }

    private static MemoryAPI memory() {
        var values = new HashMap<Object, Object>();
        return proxy(MemoryAPI.class, (m, p) -> switch (m) {
            case "set" -> { values.put(p[0], p[1]); yield null; }
            case "getString" -> values.get(p[0]);
            case "getBoolean" -> Boolean.TRUE.equals(values.get(p[0]));
            case "getInt" -> values.getOrDefault(p[0], 0);
            default -> null;
        });
    }
}
