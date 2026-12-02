package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotAPI;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.VisualPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RuleAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.enc.StrandedGiveTJScript;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddAbility;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopStrandedJump;
import com.fs.starfarer.api.loading.AbilitySpecAPI;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopStrandedJumpReceiptTest {
    private static final String OPTION = "strandedInDeepSpace3c";
    private static final String PENALTY = "$makeTranverseJumpCostMoreCROnce";
    private SectorAPI previousSector;
    private SettingsAPI previousSettings;

    @BeforeEach void setup() {
        previousSector = Global.getSector();
        previousSettings = Global.getSettings();
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getColor" -> Color.WHITE;
            case "getAbilitySpec" -> proxy(AbilitySpecAPI.class, (method, ignored) -> method.equals("getName") ? "Transverse Jump" : null);
            default -> null;
        }));
    }

    @AfterEach void tearDown() {
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
    }

    @Test void actualStrandedScriptAndAddAbilityAwardTheLocalActorAndPreserveTheStockPenalty() {
        var host = new World(new HashMap<>(), new HashSet<>(), "host");
        var guest = new World(new HashMap<>(), new HashSet<>(), "guest");
        Global.setSector(guest.sector);
        guest.hasExit = true;
        assertFalse(guest.openThroughStockTimer());
        assertNull(guest.receipt());
        guest.hasExit = false;
        assertTrue(guest.openThroughStockTimer());
        assertEquals("PENDING", guest.receipt().get("state"));
        guest.hasExit = true;
        guest.plugin.optionSelected(null, OPTION);
        assertEquals(0, guest.nativeAwards, "a newly available exit invalidates a previously open option");
        guest.hasExit = false;
        guest.plugin.optionSelected(null, OPTION);
        assertTrue(guest.abilities.contains(Abilities.TRANSVERSE_JUMP));
        assertEquals(Abilities.TRANSVERSE_JUMP, guest.slotted);
        assertTrue(guest.fleetMemory.getBoolean(PENALTY));
        assertEquals("APPLIED", guest.receipt().get("state"));
        assertEquals("guest", guest.receipt().get("owner"));
        assertTrue(CoopStrandedJumpReceipt.earned(guest.sector,"guest"));
        assertFalse(CoopStrandedJumpReceipt.earned(guest.sector,"host"));
        assertTrue(host.abilities.isEmpty());
        assertFalse(host.fleetMemory.getBoolean(PENALTY));
        guest.fleetMemory.unset(PENALTY);
        guest.plugin.optionSelected(null, OPTION);
        assertEquals(1, guest.nativeAwards);
        assertFalse(guest.fleetMemory.getBoolean(PENALTY), "replay must not charge the one-use penalty again");
    }

    @Test void reopenedStockDialogueIsRecoverableButStaleCallbacksAndAnotherOwnerCannotLearnTheAbility() {
        var before = new World(new HashMap<>(), new HashSet<>(), "owner-A");
        Global.setSector(before.sector);
        assertTrue(before.openThroughStockTimer());
        var stale = before.plugin;
        before.dialog = null;
        stale.optionSelected(null, OPTION);
        assertTrue(before.abilities.isEmpty());
        var wrong = new World(before.save, before.abilities, "player-B");
        Global.setSector(wrong.sector);
        assertTrue(wrong.openThroughStockTimer());
        stale.optionSelected(null, OPTION);
        wrong.plugin.optionSelected(null, OPTION);
        assertEquals("owner-A", wrong.receipt().get("owner"));
        assertTrue(wrong.abilities.isEmpty());
        var after = new World(before.save, before.abilities, "owner-A");
        Global.setSector(after.sector);
        assertTrue(after.openThroughStockTimer());
        after.plugin.optionSelected(null, OPTION);
        assertEquals("APPLIED", after.receipt().get("state"));
        assertEquals(1, after.nativeAwards);
    }

    private static final class World {
        final Map<String, Object> save;
        final Set<String> abilities;
        final StrandedGiveTJScript stock = new StrandedGiveTJScript();
        boolean hasExit;
        int nativeAwards;
        String slotted;
        InteractionDialogAPI dialog;
        RuleBasedInteractionDialogPluginImpl plugin;
        final MemoryAPI global = memory(new HashMap<>());
        final MemoryAPI player = memory(new HashMap<>());
        final MemoryAPI fleetMemory = memory(new HashMap<>());
        final FactionAPI faction = proxy(FactionAPI.class, (name, args) -> "getMemory".equals(name) ? global : null);
        final CharacterDataAPI character = proxy(CharacterDataAPI.class, (name, args) -> switch (name) {
            case "getAbilities" -> getAbilities();
            case "addAbility" -> { learn(args[0]); yield null; }
            case "getMemory", "getMemoryWithoutUpdate" -> player;
            default -> null;
        });
        final JumpPointAPI jump = proxy(JumpPointAPI.class, (name, args) -> name.equals("getDestinations") ? List.of("exit") : null);
        final StarSystemAPI system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
            case "getId" -> "original-deep-space";
            case "getJumpPoints" -> hasExit ? List.of(jump) : List.of();
            default -> null;
        });
        final CampaignFleetAPI playerFleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "isAlive" -> true;
            case "hasAbility" -> getAbilities().contains(args[0]);
            case "getMemory", "getMemoryWithoutUpdate" -> fleetMemory;
            case "getFaction" -> faction;
            case "getContainingLocation" -> system;
            default -> null;
        });
        final AbilitySlotAPI slot = proxy(AbilitySlotAPI.class, (name, args) -> switch (name) {
            case "getAbilityId" -> slotted;
            case "setAbilityId" -> { slotted = (String) args[0]; yield null; }
            default -> null;
        });
        final AbilitySlotsAPI slots = proxy(AbilitySlotsAPI.class,
                (name, args) -> name.equals("getCurrSlotsCopy") ? Collections.nCopies(10, slot) : null);
        final PersistentUIDataAPI data = proxy(PersistentUIDataAPI.class, (name, args) -> name.equals("getAbilitySlotsAPI") ? slots : null);
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class, (name, args) -> switch (name) {
            case "getCurrentInteractionDialog" -> dialog;
            case "isShowingDialog" -> dialog != null;
            case "showInteractionDialog" -> {
                assertSame(playerFleet, args[1]);
                plugin = (RuleBasedInteractionDialogPluginImpl) args[0];
                var initialized = plugin;
                dialog = proxy(InteractionDialogAPI.class, (method, ignored) -> switch (method) {
                    case "getInteractionTarget" -> playerFleet;
                    case "getPlugin" -> initialized;
                    case "getTextPanel" -> proxy(TextPanelAPI.class, (m, a) -> null);
                    case "getVisualPanel" -> proxy(VisualPanelAPI.class, (m, a) -> null);
                    case "getOptionPanel" -> proxy(OptionPanelAPI.class, (m, a) -> m.equals("hasOptions") ? true : null);
                    default -> null;
                });
                plugin.init(dialog);
                yield true;
            }
            default -> null;
        });
        final RulesAPI rules = proxy(RulesAPI.class, (name, args) -> name.equals("getBestMatching") ? best(args) : null);
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPersistentData" -> persistent();
            case "getMemory", "getMemoryWithoutUpdate" -> global;
            case "getPlayerMemoryWithoutUpdate" -> player;
            case "getPlayerFleet" -> playerFleet;
            case "getCharacterData" -> character;
            case "getCampaignUI" -> ui;
            case "getUIData" -> data;
            case "getRules" -> rules;
            case "getCurrentLocation" -> system;
            case "hasScript" -> args[0] == StrandedGiveTJScript.class;
            default -> null;
        });

        World(Map<String, Object> save, Set<String> abilities, String owner) {
            this.save = save;
            this.abilities = abilities;
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, owner);
        }

        private Map<String, Object> persistent() { return save; }
        private Set<String> getAbilities() { return abilities; }
        private void learn(Object id) { abilities.add((String) id); nativeAwards++; }

        boolean openThroughStockTimer() {
            for (int i = 0; i < 20 && dialog == null; i++) stock.advance(12f);
            return dialog != null;
        }

        Map<String, Object> receipt() {
            String raw = CareerBoard.table(save, "strandedJumpReceipt").get(Abilities.TRANSVERSE_JUMP);
            return raw == null ? null : CoopJson.parseObject(raw);
        }

        @SuppressWarnings("unchecked")
        private RuleAPI best(Object[] args) {
            var trigger = (String) args[1];
            var dialog = (InteractionDialogAPI) args[2];
            var scopes = (Map<String, MemoryAPI>) args[3];
            if (trigger.equals("StrandedInDeepSpace")) {
                if (command("initial", dialog, scopes)) return rule("coopStrandedJumpOpening", (d, s) -> command("open", d, s));
                return rule("StrandedInDeepSpaceStart", (d, s) -> {});
            }
            if (!trigger.equals("DialogOptionSelected") || !OPTION.equals(scopes.get(MemKeys.LOCAL).getString("$option"))) return null;
            if (command("terminal", dialog, scopes)) return rule("coopStrandedJumpReceipt", (d, s) -> command("finish", d, s));
            return rule("StrandedInDeepSpace3c", (d, s) -> {
                assertTrue(new AddAbility().execute("StrandedInDeepSpace3c", d, Misc.tokenize(Abilities.TRANSVERSE_JUMP), s));
                s.get(MemKeys.LOCAL).set(PENALTY, true);
            });
        }
    }

    private static boolean command(String action, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        return new CoopStrandedJump().execute(null, dialog, Misc.tokenize(action), scopes);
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
            case "unset" -> { data.remove(args[0]); yield null; }
            case "get", "getString" -> data.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(data.get(args[0]));
            case "contains" -> data.containsKey(args[0]);
            default -> null;
        });
    }
}
