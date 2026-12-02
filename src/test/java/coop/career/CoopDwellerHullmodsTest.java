package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.CoreUITabId;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.SpecialItemPlugin.RightClickActionHelper;
import com.fs.starfarer.api.campaign.SpecialItemSpecAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.VisualPanelAPI;
import com.fs.starfarer.api.campaign.impl.items.ShroudedHullmodItemPlugin;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RuleAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopDwellerHullmod;
import com.fs.starfarer.api.impl.campaign.rulecmd.DwellerCMD;
import com.fs.starfarer.api.impl.campaign.rulecmd.FireAll;
import com.fs.starfarer.api.loading.HullModSpecAPI;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopDwellerHullmodsTest {
    private record StockBranch(String id, String option, String rule) {}

    private static final List<StockBranch> BRANCHES = List.of(
            new StockBranch("shrouded_mantle", "ShroudedHMM_talk6", "ShroudedHullmodItemRCMantle6"),
            new StockBranch("shrouded_thunderhead", "ShroudedHMTH_talk4", "ShroudedHullmodItemRCTH4"),
            new StockBranch("shrouded_lens", "ShroudedHML_talk5", "ShroudedHullmodItemRCL5"));

    private SectorAPI previousSector;
    private SettingsAPI previousSettings;
    private SoundPlayerAPI previousSound;
    private final List<String> sounds = new ArrayList<>();

    @BeforeEach void setup() {
        previousSector = Global.getSector();
        previousSettings = Global.getSettings();
        previousSound = Global.getSoundPlayer();
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getColor" -> Color.WHITE;
            case "getSpecialItemSpec" -> proxy(SpecialItemSpecAPI.class, (method, ignored) -> switch (method) {
                case "getParams", "getName" -> args[0];
                case "getSoundId" -> "stock_item_sound";
                default -> null;
            });
            case "getHullModSpec" -> proxy(HullModSpecAPI.class, (method, ignored) -> method.equals("getDisplayName") ? args[0] : null);
            default -> null;
        }));
        Global.setSoundPlayer(proxy(SoundPlayerAPI.class, (name, args) -> {
            if (name.equals("playUISound")) sounds.add((String) args[0]);
            return null;
        }));
    }

    @AfterEach void tearDown() {
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
        Global.setSoundPlayer(previousSound);
    }

    @Test void eachOriginalCargoAnalysisEarnsExactlyOnePersonalUnlock() {
        var host = new World(new HashMap<>(), new HashSet<>(), "host");
        var guest = new World(new HashMap<>(), new HashSet<>(), "guest");
        for (var branch : BRANCHES) {
            Global.setSector(guest.sector);
            var item = guest.open(branch);
            assertEquals("PENDING", guest.state(branch));
            assertTrue(item.hasRightClickAction());
            assertFalse(item.shouldRemoveOnRightClickAction());
            guest.plugin.optionSelected(null, BRANCHES.stream().filter(other -> !other.equals(branch)).findFirst().orElseThrow().option());
            assertEquals("PENDING", guest.state(branch));
            guest.plugin.optionSelected(null, branch.option());
            assertEquals("APPLIED", guest.state(branch));
            assertEquals("guest", guest.receipt(branch).get("owner"));
            assertFalse(item.hasRightClickAction());
            guest.plugin.optionSelected(null, branch.option());
            assertEquals(1, guest.quantity(branch));
            assertFalse(host.known.contains(branch.id()));
        }
        assertEquals(3, guest.nativeUnlocks);
        assertEquals(3, sounds.stream().filter("ui_acquired_hullmod"::equals).count());
        assertEquals(0, guest.specimensRemoved);
    }

    @Test void stockCargoPopupFinishesFromTheCurrentNestedDialogAndRejectsAnOlderPopup() {
        var world = new World(new HashMap<>(),new HashSet<>(),"guest");
        Global.setSector(world.sector);
        world.nestedCargo = true;
        world.tab = CoreUITabId.CARGO;
        var branch = BRANCHES.get(2);
        world.open(branch);
        var replaced = world.plugin;
        world.open(branch);
        replaced.optionSelected(null,branch.option());
        assertEquals("PENDING",world.state(branch));
        assertTrue(world.known.isEmpty());
        world.tab = CoreUITabId.FLEET;
        world.plugin.optionSelected(null,branch.option());
        assertTrue(world.known.isEmpty());
        world.tab = CoreUITabId.CARGO;
        world.player.unset(ShroudedHullmodItemPlugin.SHROUDED_HULLMOD_ID);
        world.plugin.optionSelected(null,branch.option());
        assertTrue(world.known.contains(branch.id()));
        assertEquals(1,world.nativeUnlocks);
        assertNull(world.player.getString(ShroudedHullmodItemPlugin.SHROUDED_HULLMOD_ID));
        assertEquals("APPLIED",world.state(branch));
    }

    @Test void realAnalysisOnAGuestSharesThreeBlueprintsAndNeverHandsOutSpecimens() {
        var original = new World(new HashMap<>(),new HashSet<>(),"a");
        original.save.put(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"sector");
        Global.setSector(original.sector);
        for (var branch : BRANCHES) {
            original.open(branch);
            original.plugin.optionSelected(null,branch.option());
        }
        assertTrue(CoopDwellerHullmods.analyzed(original.sector,"b").isEmpty());
        var learned=RoomStoryUnlocks.localFindings(original.sector,"a");
        assertEquals(3,learned.size());
        var room=new HashMap<String,Object>();
        room.put(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"sector");
        RoomStoryUnlocks.acceptFindings(room,"a",Map.of("researchCampaign","sector","researcher","a","findings",learned));
        for (String id : List.of("host","b","c")) {
            var peer=new World(new HashMap<>(),new HashSet<>(),id);
            peer.save.put(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"sector");
            Global.setSector(peer.sector);
            RoomStoryUnlocks.apply(peer.sector,RoomStoryUnlocks.earned(room));
            RoomStoryUnlocks.apply(peer.sector,RoomStoryUnlocks.earned(room));
            assertEquals(Set.copyOf(learned),peer.known);
            assertEquals(3,peer.nativeUnlocks);
            assertTrue(peer.specimens.isEmpty());
            assertEquals(0,peer.specimensRemoved);
            assertTrue(CoopDwellerHullmods.analyzed(peer.sector,id).isEmpty());
        }
    }

    @Test void pendingViewNeverCommitsAnAlreadyKnownAnalysis() {
        var branch = BRANCHES.get(0);
        var world = new World(new HashMap<>(), new HashSet<>(), "owner-A");
        Global.setSector(world.sector);
        world.open(branch);
        CareerBoard.table(world.save, "dwellerHullmodReceipts").put(branch.id(),
                coop.compat.CoopNexCommandLedger.json(Map.of("owner", "owner-A", "state", "APPLYING")));
        world.known.add(branch.id());
        assertTrue(CoopDwellerHullmods.pending(world.sector).isEmpty());
        assertTrue(CoopDwellerHullmods.pending(world.sector).isEmpty());
        assertEquals("APPLYING", world.state(branch));
        CoopDwellerHullmods.reconcilePending(world.sector);
        assertEquals("APPLIED", world.state(branch));
        assertEquals(0, world.nativeUnlocks);
        assertEquals(0, world.specimensRemoved);
    }

    @Test void reconnectKeepsTheOriginalOwnerAndUsesTheActualSpecimenAgain() {
        var branch = BRANCHES.get(1);
        var before = new World(new HashMap<>(), new HashSet<>(), "owner-A");
        Global.setSector(before.sector);
        before.open(branch);
        var stale = before.plugin;
        assertEquals("PENDING", before.state(branch));
        assertEquals(List.of(new CoopDwellerHullmods.Pending(branch.id(), branch.id())), CoopDwellerHullmods.pending(before.sector));
        var wrong = new World(before.save, before.known, "player-B");
        Global.setSector(wrong.sector);
        wrong.open(branch);
        stale.optionSelected(null, branch.option());
        assertTrue(CoopDwellerHullmods.pending(wrong.sector).isEmpty());
        assertFalse(CoopDwellerHullmods.openCargo(wrong.sector, branch.id()));
        wrong.plugin.optionSelected(null, branch.option());
        assertEquals("owner-A", wrong.receipt(branch).get("owner"));
        assertFalse(wrong.known.contains(branch.id()));
        var after = new World(before.save, before.known, "owner-A");
        Global.setSector(after.sector);
        after.open(branch);
        var other = BRANCHES.get(0);
        after.specimens.add(other.id());
        after.player.set(ShroudedHullmodItemPlugin.SHROUDED_HULLMOD_ID, other.id());
        after.plugin.optionSelected(null, other.option());
        assertFalse(after.known.contains(other.id()));
        after.player.set(ShroudedHullmodItemPlugin.SHROUDED_HULLMOD_ID, branch.id());
        assertTrue(CoopDwellerHullmods.openCargo(after.sector, branch.id()));
        assertEquals(CoreUITabId.CARGO, after.tab);
        after.specimens.clear();
        assertTrue(CoopDwellerHullmods.pending(after.sector).isEmpty());
        after.plugin.optionSelected(null, branch.option());
        assertEquals("PENDING", after.state(branch));
        assertEquals(0, after.nativeUnlocks);
        after.open(branch);
        after.plugin.optionSelected(null, branch.option());
        assertEquals("APPLIED", after.state(branch));
        assertEquals(1, after.nativeUnlocks);
    }

    private static final class World {
        final Map<String, Object> save;
        final Set<String> known;
        final Set<String> specimens = new HashSet<>();
        int nativeUnlocks, specimensRemoved;
        CoreUITabId tab;
        boolean nestedCargo;
        final java.util.List<com.fs.starfarer.api.EveryFrameScript> scripts = new java.util.ArrayList<>();
        InteractionDialogAPI dialog;
        RuleBasedInteractionDialogPluginImpl plugin;
        final MemoryAPI global = memory(new HashMap<>());
        final MemoryAPI player = memory(new HashMap<>());
        final MemoryAPI fleetMemory = memory(new HashMap<>());
        final TextPanelAPI text = proxy(TextPanelAPI.class, (name, args) -> null);
        final OptionPanelAPI options = proxy(OptionPanelAPI.class, (name, args) -> null);
        final VisualPanelAPI visual = proxy(VisualPanelAPI.class, (name, args) -> null);
        final CargoAPI cargo = proxy(CargoAPI.class, (name, args) -> name.equals("getQuantity") ? quantity(args[1]) : null);
        final RightClickActionHelper helper = proxy(RightClickActionHelper.class, (name, args) -> {
            if (name.startsWith("remove")) specimensRemoved++;
            return name.equals("getNumItems") ? quantity(args[1]) : null;
        });
        final FactionAPI faction = proxy(FactionAPI.class, (name, args) -> switch (name) {
            case "getMemory", "getMemoryWithoutUpdate" -> global;
            case "knowsHullMod" -> knows(args[0]);
            case "addKnownHullMod" -> { learn(args[0]); yield null; }
            default -> null;
        });
        final CharacterDataAPI character = proxy(CharacterDataAPI.class, (name, args) -> switch (name) {
            case "getAbilities" -> java.util.Set.of();
            case "knowsHullMod" -> knows(args[0]);
            case "getMemory", "getMemoryWithoutUpdate" -> player;
            default -> null;
        });
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getId" -> "own-fleet";
            case "getMemory", "getMemoryWithoutUpdate" -> fleetMemory;
            case "getCargo" -> cargo;
            case "getFaction" -> faction;
            default -> null;
        });
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class, (name, args) -> switch (name) {
            case "getCurrentInteractionDialog" -> nestedCargo ? null : dialog;
            case "getCurrentCoreTab" -> tab;
            case "isShowingDialog" -> !nestedCargo && dialog != null;
            case "showCoreUITab" -> { tab = (CoreUITabId) args[0]; yield null; }
            case "showInteractionDialogFromCargo" -> {
                assertSame(fleet, args[1]);
                plugin = (RuleBasedInteractionDialogPluginImpl) args[0];
                dialog = proxy(InteractionDialogAPI.class, (method, ignored) -> switch (method) {
                    case "getInteractionTarget" -> fleet;
                    case "getTextPanel" -> text;
                    case "getOptionPanel" -> options;
                    case "getVisualPanel" -> visual;
                    case "getPlugin" -> plugin;
                    default -> null;
                });
                plugin.init(dialog);
                yield true;
            }
            default -> null;
        });
        final RulesAPI rules = proxy(RulesAPI.class, (name, args) -> switch (name) {
            case "getAllMatching" -> "MostLuddicEthosRefresh".equals(args[1])
                    ? List.of(rule("coopDwellerHullmodAnalysis", (d, s) -> command("begin", d, s))) : List.of();
            case "getBestMatching" -> best(args);
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPersistentData" -> persistent();
            case "getTransientScripts" -> scripts;
            case "removeTransientScriptsOfClass" -> { scripts.removeIf(((Class<?>) args[0])::isInstance); yield null; }
            case "addTransientScript" -> { scripts.add((com.fs.starfarer.api.EveryFrameScript) args[0]); yield null; }
            case "getMemory", "getMemoryWithoutUpdate" -> global;
            case "getPlayerMemoryWithoutUpdate" -> player;
            case "getPlayerFleet" -> fleet;
            case "getPlayerFaction" -> faction;
            case "getCharacterData" -> character;
            case "getCampaignUI" -> ui;
            case "getRules" -> rules;
            default -> null;
        });

        World(Map<String, Object> save, Set<String> known, String owner) {
            this.save = save;
            this.known = known;
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, owner);
        }

        private Map<String, Object> persistent() { return save; }
        private boolean knows(Object id) { return known.contains(id); }
        private void learn(Object id) { known.add((String) id); nativeUnlocks++; }
        private float quantity(Object item) { return item instanceof SpecialItemData data && specimens.contains(data.getId()) ? 1f : 0f; }
        private float quantity(StockBranch branch) { return quantity(new SpecialItemData(branch.id(), null)); }

        ShroudedHullmodItemPlugin open(StockBranch branch) {
            specimens.add(branch.id());
            var item = new ShroudedHullmodItemPlugin();
            item.setId(branch.id());
            item.performRightClickAction(helper);
            return item;
        }

        Map<String, Object> receipt(StockBranch branch) {
            return CoopJson.parseObject(CareerBoard.table(save, "dwellerHullmodReceipts").get(branch.id()));
        }

        String state(StockBranch branch) { return (String) receipt(branch).get("state"); }

        @SuppressWarnings("unchecked")
        private RuleAPI best(Object[] args) {
            var trigger = (String) args[1];
            var dialog = (InteractionDialogAPI) args[2];
            var scopes = (Map<String, MemoryAPI>) args[3];
            if (trigger.equals("ShroudedHullmodItemRC")) {
                return rule("originalCargoEntry", (d, s) -> FireAll.fire(null, d, s, "MostLuddicEthosRefresh"));
            }
            if (!trigger.equals("DialogOptionSelected")) return null;
            if (command("terminal", dialog, scopes)) return rule("coopDwellerHullmodReceipt", (d, s) -> command("finish", d, s));
            var option = scopes.get(MemKeys.LOCAL).getString("$option");
            return BRANCHES.stream().filter(branch -> branch.option().equals(option)).findFirst().map(branch -> rule(branch.rule(),
                    (d, s) -> assertTrue(new DwellerCMD().execute(branch.rule(), d, Misc.tokenize("unlockHullmod"), s)))).orElse(null);
        }
    }

    private static boolean command(String action, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        return new CoopDwellerHullmod().execute(null, dialog, Misc.tokenize(action), scopes);
    }

    @SuppressWarnings("unchecked")
    private static RuleAPI rule(String id, BiConsumer<InteractionDialogAPI, Map<String, MemoryAPI>> script) {
        return proxy(RuleAPI.class, (method, args) -> switch (method) {
            case "getId" -> id;
            case "getOptions", "getScriptCopy" -> List.of();
            case "runScript" -> { script.accept((InteractionDialogAPI) args[0], (Map<String, MemoryAPI>) args[1]); yield null; }
            default -> null;
        });
    }

    private static MemoryAPI memory(Map<String, Object> data) {
        return proxy(MemoryAPI.class, (name, args) -> switch (name) {
            case "set" -> { data.put((String) args[0], args[1]); yield null; }
            case "unset" -> { data.remove((String) args[0]); yield null; }
            case "get", "getString" -> data.get(args[0]);
            case "getLong" -> 17L;
            case "contains" -> data.containsKey(args[0]);
            default -> null;
        });
    }
}
