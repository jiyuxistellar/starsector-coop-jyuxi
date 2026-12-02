package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.StoryPointActionDelegate;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat.Stage;
import com.fs.starfarer.api.impl.campaign.rulecmd.SetStoryOption;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class CoopZigguratBlackmailTest {
    private FactoryAPI oldFactory;
    private SectorAPI oldSector;
    private SettingsAPI oldSettings;
    private Fixture f;

    @BeforeEach
    void bind() {
        oldFactory = Global.getFactory();
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getColor" -> Color.WHITE;
            case "getBonusXP" -> "gaPZSellFakes3".equals(args[0]) ? 1f : 0f;
            default -> null;
        }));
        f = new Fixture();
        Global.setSector(f.sector);
        f.bindMission();
    }

    @AfterEach
    void restore() {
        Global.setFactory(oldFactory);
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
    }

    @Test
    void exactNativePirateOfferUsesTheRngPriceAndOnlyPaysTheConfirmedBuyerAfterStageAdvance() {
        assertEquals(1, f.confirmation.getRequiredStoryPoints());
        assertEquals(1f, f.confirmation.getBonusXPFraction());
        f.mission.seededNativePrice(53_000, f);
        var quote = f.quote();
        assertEquals(new CoopZigguratBlackmail.Offer("don", "officer", 53_000), quote);
        f.mission.seededNativePrice(55_000, f);
        assertFalse(f.begin(quote));
        var current = f.quote();
        assertEquals(55_000, current.price());
        assertTrue(f.begin(current));
        assertFalse(f.begin(current));
        assertTrue(f.disablePaid);
        assertTrue(f.blockNative());
        var fee = f.transfers.pending("A").get(0);
        assertEquals(-1, fee.quantity());
        assertEquals(CoopZigguratBlackmail.KIND, fee.kind());
        for (String player : List.of("host", "B", "C")) {
            f.transfers.acknowledge(player, fee.id(), "APPLIED");
            assertTrue(f.transfers.pending(player).isEmpty());
        }
        CoopZigguratBlackmail.advance(f.sector, f.mission, "mission", f.transfers);
        assertEquals(Stage.SELL_BLACKMAIL_MATERIAL, f.mission.getCurrentStage());
        assertFalse(f.global.getBoolean("$gaPZ_soldBlackmail"));
        f.transfers.acknowledge("A", fee.id(), "APPLIED");
        var restored = new CareerTransfers(f.save, "room");
        CoopZigguratBlackmail.advance(f.sector, f.mission, "mission", restored);
        CoopZigguratBlackmail.advance(f.sector, f.mission, "mission", restored);
        assertEquals(Stage.SOLD_BLACKMAIL_MATERIAL, f.mission.getCurrentStage());
        assertTrue(f.global.getBoolean("$gaPZ_soldBlackmail"));
        assertEquals(1, restored.pending("A").size());
        assertEquals(55_000, restored.pending("A").get(0).quantity());
        assertFalse(f.blockNative());
        assertTrue(restored.pending("host").isEmpty());
        assertEquals(3, f.stats.getStoryPoints());
        assertEquals(10L, f.stats.getBonusXp());
        assertEquals(20L, f.stats.getDeferredBonusXp());
        assertEquals(2_000f, f.hostWallet.get());
    }

    @Test
    void refusesStalePaneWrongPiratePostHiddenContactAndRefundFreePathWithoutAward() {
        f.mission.seededNativePrice(46_000, f);
        var legal = f.quote();
        assertNotNull(legal);
        f.currentDialog = null;
        assertNull(f.quote());
        f.currentDialog = f.dialog;
        f.post = "bountyHunter";
        assertNull(f.quote());
        f.post = Ranks.POST_BASE_COMMANDER;
        f.hidden = true;
        assertNull(f.quote());
        f.hidden = false;
        f.confirming = true;
        assertNull(f.quote());
        f.confirming = false;
        assertTrue(f.begin(legal));
        var fee = f.transfers.pending("A").get(0);
        f.transfers.acknowledge("A", fee.id(), "REFUSED");
        CoopZigguratBlackmail.advance(f.sector, f.mission, "mission", f.transfers);
        assertFalse(f.blockNative());
        assertFalse(CoopZigguratBlackmail.pending(f.sector, "mission"));
        assertEquals(Stage.SELL_BLACKMAIL_MATERIAL, f.mission.getCurrentStage());
        assertTrue(f.transfers.pending("A").isEmpty());
        assertFalse(f.global.getBoolean("$gaPZ_soldBlackmail"));
    }

    @Test
    void partialOrUnprovablePrivateChangeNeverAdvancesTheSharedNativeSale() {
        f.mission.seededNativePrice(46_000, f);
        assertTrue(f.begin(f.quote()));
        var fee = f.transfers.pending("A").get(0);
        f.transfers.acknowledge("A", fee.id(), "REVIEW");
        CoopZigguratBlackmail.advance(f.sector, f.mission, "mission", f.transfers);
        assertEquals(Stage.SELL_BLACKMAIL_MATERIAL, f.mission.getCurrentStage());
        assertFalse(f.global.getBoolean("$gaPZ_soldBlackmail"));
        assertFalse(f.blockNative());
        assertTrue(CoopZigguratBlackmail.pending(f.sector, "mission"));
        assertTrue(f.transfers.pending("A").isEmpty());
        assertNull(f.quote());
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final MemoryAPI local = ApiProxies.memory(new HashMap<>());
        final LocationAPI location = proxy(LocationAPI.class, (name, args) -> null);
        final CampaignFleetAPI actor = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(60f, 0f);
            case "isAlive" -> true;
            default -> null;
        });
        final FactionAPI pirates = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? Factions.PIRATES : null);
        String post = Ranks.POST_PORTMASTER;
        boolean hidden;
        boolean confirming;
        boolean disablePaid;
        final PersonAPI pirate = proxy(PersonAPI.class, (name, args) -> switch (name) {
            case "getId" -> "officer";
            case "getPostId" -> post;
            case "getFaction" -> pirates;
            case "getMarket" -> market();
            default -> null;
        });
        final CommDirectoryEntryAPI entry = proxy(CommDirectoryEntryAPI.class, (name, args) -> name.equals("isHidden") && hidden);
        final CommDirectoryAPI directory = proxy(CommDirectoryAPI.class,
                (name, args) -> name.equals("getEntryForPerson") && args[0] == pirate ? entry : null);
        final SectorEntityToken target = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f();
            case "getActivePerson" -> pirate;
            case "getMarket" -> market();
            default -> null;
        });
        final MarketAPI market = proxy(MarketAPI.class, (name, args) -> switch (name) {
            case "getId" -> "don";
            case "getPrimaryEntity" -> target;
            case "isInEconomy" -> true;
            case "getCommDirectory" -> directory;
            default -> null;
        });
        private MarketAPI market() { return market; }
        final EconomyAPI economy = proxy(EconomyAPI.class,
                (name, args) -> name.equals("getMarket") && "don".equals(args[0]) ? market : null);
        final Map<String, MemoryAPI> ruleMemory = Map.of(MemKeys.LOCAL, local, MemKeys.ENTITY, local);
        StoryPointActionDelegate confirmation;
        final OptionPanelAPI panel = proxy(OptionPanelAPI.class, (name, args) -> switch (name) {
            case "hasOption" -> List.of("gaPZSellFakes2", "gaPZSellFakes3").contains(args[0]);
            case "addOptionConfirmation" -> { confirmation = (StoryPointActionDelegate) args[1]; yield null; }
            case "optionHasConfirmDelegate" -> confirmation != null && "gaPZSellFakes3".equals(args[0]);
            case "getOptionDataBeingConfirmed" -> confirming ? "gaPZSellFakes3" : null;
            case "setEnabled" -> { disablePaid = !(Boolean) args[1]; yield null; }
            default -> null;
        });
        final InteractionDialogPlugin plugin = (InteractionDialogPlugin) Proxy.newProxyInstance(
                InteractionDialogPlugin.class.getClassLoader(), new Class<?>[]{InteractionDialogPlugin.class, RuleBasedDialog.class},
                (instance, method, args) -> method.getName().equals("getMemoryMap") ? ruleMemory : null);
        final InteractionDialogAPI dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
            case "getInteractionTarget" -> target;
            case "getOptionPanel" -> panel;
            case "getPlugin" -> plugin;
            default -> null;
        });
        InteractionDialogAPI currentDialog = dialog;
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class, (name, args) -> name.equals("getCurrentInteractionDialog") ? currentDialog : null);
        final RulesAPI rules = proxy(RulesAPI.class, (name, args) -> name.equals("performTokenReplacement") ? args[1] : null);
        int story = 3;
        long bonus = 10;
        long deferred = 20;
        final MutableCharacterStatsAPI stats = proxy(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
            case "getStoryPoints" -> story;
            case "getBonusXp" -> bonus;
            case "getDeferredBonusXp" -> deferred;
            case "spendStoryPoints" -> { story -= (Integer) args[0]; yield null; }
            case "setBonusXp" -> { bonus = (Long) args[0]; yield null; }
            case "setDeferredBonusXp" -> { deferred = (Long) args[0]; yield null; }
            default -> null;
        });
        final MutableValue hostWallet = new MutableValue(2_000f);
        final CargoAPI hostCargo = proxy(CargoAPI.class, (name, args) -> name.equals("getCredits") ? hostWallet : null);
        final CampaignFleetAPI hostFleet = proxy(CampaignFleetAPI.class, (name, args) -> name.equals("getCargo") ? hostCargo : null);
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate" -> global;
            case "getEconomy" -> economy;
            case "getCampaignUI" -> ui;
            case "getRules" -> rules;
            case "getPlayerStats" -> stats;
            case "getPlayerFleet" -> hostFleet;
            default -> null;
        });
        final CareerTransfers transfers = new CareerTransfers(save, "room");
        Mission mission;

        void bindMission() {
            mission = new Mission();
            save.put(NativeCareerMissions.REFERENCES, Map.of("mission", mission));
            global.set("$gaPZ_ref", mission);
            global.set("$gaPZ_inProgress", true);
            assertTrue(SetStoryOption.set("GAPZSellFakesOpts3", dialog, ruleMemory,
                    "gaPZSellFakes3 general \"Negotiated payment for Arroyo's fake blackmail material\""));
        }

        CoopZigguratBlackmail.Offer quote() {
            return CoopZigguratBlackmail.available(sector, mission, "mission", actor, dialog);
        }

        boolean begin(CoopZigguratBlackmail.Offer offer) {
            return CoopZigguratBlackmail.begin(sector, mission, "mission", "A", offer.choice(), actor, dialog, transfers);
        }

        boolean blockNative() {
            return new CoopZigguratBlackmail().execute("guard", dialog, List.of(), ruleMemory);
        }
    }

    private static final class Mission extends GAProjectZiggurat {
        Mission() {
            relaySystem = proxy(StarSystemAPI.class, (name, args) -> name.equals("getNameWithNoType") ? "fixture" : null);
            connectWithGlobalFlag(Stage.SELL_BLACKMAIL_MATERIAL, Stage.SOLD_BLACKMAIL_MATERIAL, "$gaPZ_soldBlackmail");
            setCurrentStage(Stage.SELL_BLACKMAIL_MATERIAL, null, null);
        }

        void seededNativePrice(int credits, Fixture fixture) {
            paymentForCommFakesHigh = credits;
            updateInteractionData(fixture.dialog, fixture.ruleMemory);
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            var result = values.apply(method.getName(), args);
            return result == null ? ProxyDefaults.defaultValue(method.getReturnType()) : result;
        }));
    }
}
