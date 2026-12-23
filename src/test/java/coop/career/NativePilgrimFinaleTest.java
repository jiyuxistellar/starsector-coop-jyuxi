package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.misc.LuddicShrineIntel;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicPilgrimsPath;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NativePilgrimFinaleTest {
    private FactoryAPI oldFactory;
    private SectorAPI oldSector;
    private Fixture f;

    @BeforeEach
    void bindEngine() {
        oldFactory = Global.getFactory();
        oldSector = Global.getSector();
        Global.setFactory(CareerEngineFixture.factory());
        f = new Fixture();
        Global.setSector(f.sector);
        f.bindMission();
    }

    @AfterEach
    void restoreEngine() {
        Global.setSector(oldSector);
        Global.setFactory(oldFactory);
    }

    @Test
    void theGuestWitnessClosesTheGileadFinaleAndCanDeferJaspisWithoutAHostDialog() {
        f.addShrine();
        f.global.set("$lpp_visitedShrineGilead", true);
        var finale = f.finale();
        finale.rememberGuest("pilgrimage", f.mission, "B", null, NativePilgrimFinale.OPTION);
        assertFalse(finale.permits("pilgrimage", f.mission, "B", "B"));
        finale.rememberGuest("pilgrimage", f.mission, "B", f.market, "lpp_gileadPilgrimageEnd1");
        assertFalse(finale.permits("pilgrimage", f.mission, "B", "B"));
        finale.rememberGuest("pilgrimage", f.mission, "B", f.market, NativePilgrimFinale.OPTION);
        var loaded = f.finale();
        assertFalse(loaded.begin("pilgrimage", f.mission, "B", "C"));
        assertTrue(loaded.begin("pilgrimage", f.mission, "B", "B"));
        assertTrue(loaded.deferJaspis("pilgrimage", "B", "B"));
        assertTrue(f.global.getBoolean("$lpp_playerRejectedJaspisRoute"));
        assertFalse(loaded.deferJaspis("pilgrimage", "B", "B"));
        assertEquals(1, f.entitlements.cards("B").size());
    }

    @Test
    void exactNativeFinishRequiresOwnerAndSixShrinesAndKeepsTheOriginalExperienceFormula() {
        var finale = f.finale();
        assertTrue(CoopCareerIntel.blocksNativeStoryChoice(f.sector, NativePilgrimFinale.OPTION));
        f.option = "lpp_gileadPilgrimageEnd1";
        assertFalse(CoopCareerIntel.blocksNativeStoryChoice(f.sector, f.option));
        finale.remember("pilgrimage", f.mission, "B", f.dialog);
        assertFalse(finale.permits("pilgrimage", f.mission, "B", "B"));

        f.option = NativePilgrimFinale.OPTION;
        f.dialogMarket = proxy(MarketAPI.class, (name, args) -> name.equals("getId") ? "gilead" : null);
        finale.remember("pilgrimage", f.mission, "B", f.dialog);
        assertFalse(finale.permits("pilgrimage", f.mission, "B", "B"));
        f.dialogMarket = f.market;
        finale.remember("pilgrimage", f.mission, "B", f.dialog);
        var reloaded = f.finale();
        for (String actor : new String[]{"host", "A", "C"}) {
            assertFalse(reloaded.begin("pilgrimage", f.mission, "B", actor));
        }
        assertFalse(reloaded.begin("pilgrimage", f.mission, "C", "C"));
        assertFalse(reloaded.begin("pilgrimage", f.mission, "B", "B"));

        f.addShrine();
        var nativeReference = new Mission(f.market);
        nativeReference.callEvent("lppGileadShrineLeave0", f.dialog,
                List.of(new Token("giveLastVisitXP", TokenType.LITERAL)), Map.of());
        assertEquals(70_000, f.xp);
        long originalXP = f.xp;

        assertTrue(reloaded.begin("pilgrimage", f.mission, "B", "B"));
        assertEquals(LuddicPilgrimsPath.Stage.COMPLETED, f.mission.getCurrentStage());
        assertTrue(f.mission.isEnding());
        assertTrue(f.mission.getResult().success);
        assertTrue(f.global.getBoolean("$lpp_missionCompleted"));
        assertFalse(f.global.getBoolean("$lpp_didHookStart"));
        assertFalse(f.global.getBoolean("$lpp_didHesperusFirstShrineAttempt"));
        assertFalse(f.marketMemory.getBoolean("$lpp_finishPilgrimage"));
        assertEquals(3, f.mission.rewardCount());
        assertEquals(originalXP, f.xp);
        assertTrue(f.entitlements.cards("host").isEmpty());
        assertTrue(f.entitlements.cards("A").isEmpty());
        assertTrue(f.entitlements.cards("C").isEmpty());
        var award = f.entitlements.cards("B").get(0);
        f.entitlements.execute("B", award, "CLAIM");
        assertEquals(originalXP, f.transfers.pending("B").stream().filter(effect -> "XP".equals(effect.kind())).findFirst().orElseThrow().quantity());
        assertTrue(f.reputation.isEmpty());
        var standing = guestStanding();
        assertEquals(PersonalStoryStanding.payload(null, Factions.LUDDIC_CHURCH, .1f, RepLevel.FRIENDLY), standing.payload());
        assertTrue(PersonalStoryStanding.valid(standing.id(), standing.item(), standing.payload(), standing.quantity()));
        assertTrue(reloaded.note("pilgrimage").isEmpty());
        f.finale().advance("pilgrimage", f.mission);
        assertEquals(standing, guestStanding());
        assertEquals(2, f.transfers.pending("B").size());
        assertTrue(f.transfers.pending("host").isEmpty());
        assertTrue(f.transfers.pending("C").isEmpty());
        assertNativeGuestStandingOnce(standing);
    }

    @Test
    void savedNativeContinuationRestoresAfterCleanupAndDoesNotRequireTheDialogAgain() {
        f.addShrine();
        var finale = f.finale();
        finale.remember("pilgrimage", f.mission, "B", f.dialog);
        f.mission.interruptCleanup = true;
        assertThrows(IllegalStateException.class, () -> finale.begin("pilgrimage", f.mission, "B", "B"));
        assertEquals(3, f.mission.rewardCount());
        assertEquals(LuddicPilgrimsPath.Stage.RETURN_TO_GILEAD, f.mission.getCurrentStage());
        assertFalse(f.marketMemory.getBoolean("$lpp_finishPilgrimage"));
        assertTrue(f.entitlements.cards("B").isEmpty());

        var controller = new NativeCareerMissions(f.sector, "host", id -> false, () -> 1, () -> 1,
                f.transfers, f.entitlements, (actor, market) -> false);
        controller.scan();
        assertEquals(LuddicPilgrimsPath.Stage.COMPLETED, f.mission.getCurrentStage());
        assertEquals(3, f.mission.rewardCount());
        assertEquals(1, f.entitlements.cards("B").size());
        assertTrue(f.reputation.isEmpty());
        guestStanding();
    }

    @Test
    void ambiguousNativeReputationCallbackKeepsTheAwardAndIsNeverReplayed() {
        f.addShrine();
        var finale = f.finale();
        CareerBoard.table(f.save, "owners").put("pilgrimage", "host");
        finale.remember("pilgrimage", f.mission, "host", f.dialog);
        f.interruptReputation = true;
        assertThrows(IllegalStateException.class, () -> finale.begin("pilgrimage", f.mission, "host", "host"));
        assertEquals(LuddicPilgrimsPath.Stage.COMPLETED, f.mission.getCurrentStage());
        assertEquals(1, f.entitlements.cards("host").size());
        assertEquals(1, f.reputation.size());
        assertEquals(RepActions.CUSTOM, f.reputation.get(0).action);
        var impact = assertInstanceOf(CustomRepImpact.class, f.reputation.get(0).param);
        assertEquals(RepLevel.FRIENDLY, impact.limit);
        assertEquals(.1f, impact.delta, .00001f);
        assertEquals(List.of(Factions.LUDDIC_CHURCH), f.factions);
        var reloaded = f.finale();
        reloaded.advance("pilgrimage", f.mission);
        assertFalse(reloaded.begin("pilgrimage", f.mission, "host", "host"));
        assertTrue(reloaded.note("pilgrimage").contains("声望待核对"));
        assertEquals(1, f.reputation.size());
        assertTrue(f.transfers.pending("host").isEmpty());
    }

    @Test
    void exactFinaleOwnerCanDeferTheNativeRouteAndNeverReopenAnOlderChoice() {
        String identity = "pilgrimage";
        String rejected = "$lpp_playerRejectedJaspisRoute";
        f.addShrine();
        f.global.set("$lpp_visitedShrineGilead", true);
        var finale = f.finale();
        assertFalse(finale.canDeferJaspis(identity, "B", "B"));
        finale.remember(identity, f.mission, "B", f.dialog);
        assertTrue(finale.begin(identity, f.mission, "B", "B"));
        assertFalse(finale.deferJaspis(identity, "B", "C"));
        assertFalse(finale.deferJaspis(identity, "C", "C"));

        f.global.set("$jaspisMadeOffer", true);
        assertFalse(finale.canDeferJaspis(identity, "B", "B"));
        f.global.unset("$jaspisMadeOffer");
        assertTrue(finale.canDeferJaspis(identity, "B", "B"));
        assertTrue(finale.deferJaspis(identity, "B", "B"));
        assertTrue(f.global.getBoolean(rejected));
        assertFalse(f.global.getBoolean("$lpp_playerRejectedFirstJaspisMeeting"));
        assertEquals(1, f.entitlements.cards("B").size());
        assertTrue(f.reputation.isEmpty());
        guestStanding();

        f.global.unset(rejected); // The stock later meeting clears this flag.
        var restored = f.finale();
        restored.reconcileJaspis();
        assertFalse(restored.deferJaspis(identity, "B", "B"));
        assertFalse(f.global.getBoolean(rejected));
    }

    @Test
    void interruptedNativeDeferralRecoversFromItsOriginalReceipt() {
        String identity = "pilgrimage";
        f.addShrine();
        f.global.set("$lpp_visitedShrineGilead", true);
        var completed = f.finale();
        completed.remember(identity, f.mission, "B", f.dialog);
        assertTrue(completed.begin(identity, f.mission, "B", "B"));
        f.interruptJaspis = true;
        assertThrows(IllegalStateException.class, () -> completed.deferJaspis(identity, "B", "B"));
        assertTrue(f.global.getBoolean("$lpp_playerRejectedJaspisRoute"));
        var restored = f.finale();
        restored.reconcileJaspis();
        assertTrue(restored.note(identity).isEmpty());
        assertFalse(restored.deferJaspis(identity, "B", "B"));
        assertTrue(f.reputation.isEmpty());
        guestStanding();
    }

    private CareerTransfers.Effect guestStanding() {
        var personal = f.transfers.pending("B").stream().filter(effect -> PersonalStoryStanding.KIND.equals(effect.kind())).toList();
        assertEquals(1, personal.size());
        return personal.get(0);
    }

    private void assertNativeGuestStandingOnce(CareerTransfers.Effect standing) {
        var localSave = new HashMap<String, Object>();
        var relationship = new MutableValue(0f);
        var player = proxy(FactionAPI.class, (method, args) -> "getRelationship".equals(method) ? relationship.get() : null);
        var church = proxy(FactionAPI.class, (method, args) -> null);
        var local = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getPersistentData" -> localSave;
            case "getPlayerFaction" -> player;
            case "getFaction" -> Factions.LUDDIC_CHURCH.equals(args[0]) ? church : null;
            case "adjustPlayerReputation" -> {
                assertEquals(Factions.LUDDIC_CHURCH, args[1]);
                var impact = (CustomRepImpact) ((RepActionEnvelope) args[0]).param;
                assertEquals(RepLevel.FRIENDLY, impact.limit);
                relationship.add(impact.delta);
                yield new ReputationAdjustmentResult(impact.delta);
            }
            default -> null;
        });
        Global.setSector(local);
        try {
            assertEquals("REFUSED", new CareerTransfers(localSave, "local").apply("C", standing, null));
            assertEquals(0f, relationship.get());
            assertEquals("APPLIED", new CareerTransfers(localSave, "local").apply("B", standing, null));
            assertEquals("APPLIED", new CareerTransfers(localSave, "local").apply("B", standing, null));
            assertEquals(.1f, relationship.get(), .00001f);
        } finally {
            Global.setSector(f.sector);
        }
        assertTrue(f.reputation.isEmpty());
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final Map<String, Object> globalValues = new HashMap<>();
        boolean interruptJaspis;
        final MemoryAPI global = proxy(MemoryAPI.class, (name, args) -> switch (name) {
            case "get" -> globalValues.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(globalValues.get(args[0]));
            case "contains" -> globalValues.containsKey(args[0]);
            case "unset" -> globalValues.remove(args[0]);
            case "set" -> {
                globalValues.put((String) args[0], args[1]);
                if (interruptJaspis && "$lpp_playerRejectedJaspisRoute".equals(args[0])) {
                    interruptJaspis = false;
                    throw new IllegalStateException("interrupted after the original branch flag");
                }
                yield null;
            }
            default -> null;
        });
        final MemoryAPI marketMemory = ApiProxies.memory(new HashMap<>());
        final List<LuddicShrineIntel> shrines = new ArrayList<>();
        final List<RepActionEnvelope> reputation = new ArrayList<>();
        final List<String> factions = new ArrayList<>();
        int xp;
        boolean interruptReputation;
        String option = NativePilgrimFinale.OPTION;
        final MarketAPI market = proxy(MarketAPI.class, (name, args) -> switch (name) {
            case "isInEconomy" -> true;
            case "getId" -> "gilead";
            case "getFactionId" -> Factions.LUDDIC_CHURCH;
            case "hasTag" -> Tags.LUDDIC_SHRINE.equals(args[0]);
            case "getMemoryWithoutUpdate" -> marketMemory;
            default -> null;
        });
        MarketAPI dialogMarket = market;
        final SectorEntityToken target = proxy(SectorEntityToken.class, (name, args) -> name.equals("getMarket") ? dialogMarket : null);
        final EconomyAPI economy = proxy(EconomyAPI.class,
                (name, args) -> name.equals("getMarket") && "gilead".equals(args[0]) ? market : null);
        final OptionPanelAPI options = proxy(OptionPanelAPI.class,
                (name, args) -> name.equals("hasOption") ? option.equals(args[0]) : null);
        final InteractionDialogAPI dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
            case "getInteractionTarget" -> target;
            case "getOptionPanel" -> options;
            default -> null;
        });
        final IntelManagerAPI manager = proxy(IntelManagerAPI.class, (name, args) -> {
            if (!name.equals("getIntel")) return null;
            return args == null || args[0] == LuddicShrineIntel.class ? List.copyOf(shrines) : List.of();
        });
        final MutableCharacterStatsAPI stats = proxy(MutableCharacterStatsAPI.class, (name, args) -> {
            if (name.equals("addXP")) xp += ((Number) args[0]).intValue();
            return null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate" -> global;
            case "getEconomy" -> economy;
            case "getIntelManager" -> manager;
            case "getPlayerStats" -> stats;
            case "adjustPlayerReputation" -> {
                reputation.add((RepActionEnvelope) args[0]);
                factions.add((String) args[1]);
                if (interruptReputation) throw new IllegalStateException("native callback interrupted after mutation");
                yield new ReputationAdjustmentResult(0.1f);
            }
            default -> null;
        });
        final CareerTransfers transfers = new CareerTransfers(save, "fixture");
        final CareerEntitlements entitlements = new CareerEntitlements(save, transfers, null);
        Mission mission;

        void bindMission() {
            mission = new Mission(market);
            global.set("$lpp_ref", mission);
            global.set("$lpp_inProgress", true);
            global.set("$lpp_visitedAllShrines", true);
            global.set("$lpp_didHookStart", true);
            global.set("$lpp_didHesperusFirstShrineAttempt", true);
            marketMemory.set("$lpp_finishPilgrimage", true);
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "host");
            save.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of("pilgrimage", mission)));
            CareerBoard.table(save, "owners").put("pilgrimage", "B");
            for (int i = 0; i < 5; i++) addShrine();
        }

        void addShrine() {
            var memory = ApiProxies.memory(new HashMap<>());
            var shrine = proxy(SectorEntityToken.class, (name, args) -> name.equals("getMemoryWithoutUpdate") ? memory : null);
            LuddicShrineIntel.setVisited(shrine, null);
            shrines.add(new LuddicShrineIntel(shrine));
        }

        NativePilgrimFinale finale() { return new NativePilgrimFinale(sector, "host", transfers, entitlements); }
    }

    private static final class Mission extends LuddicPilgrimsPath {
        boolean interruptCleanup;

        Mission(MarketAPI gilead) {
            this.gilead = gilead;
            currentStage = Stage.RETURN_TO_GILEAD;
            num_rewards_given = 2;
            addSuccessStages(Stage.COMPLETED);
            setStageOnGlobalFlag(Stage.COMPLETED, "$lpp_completed");
            setRepFactionChangesNone();
            setRepPersonChangesNone();
            beginStageTrigger(Stage.COMPLETED);
            triggerSetGlobalMemoryValue("$lpp_missionCompleted", true);
            endTrigger();
        }

        int rewardCount() { return num_rewards_given; }

        @Override
        protected boolean callAction(String action, String rule, InteractionDialogAPI dialog,
                                     List<Token> params, Map<String, MemoryAPI> memory) {
            boolean handled = super.callAction(action, rule, dialog, params, memory);
            if (interruptCleanup && "postMissionCleanup".equals(action)) {
                interruptCleanup = false;
                throw new IllegalStateException("native cleanup interrupted");
            }
            return handled;
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> calls) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            Object result = calls.apply(method.getName(), args);
            return result == null ? ProxyDefaults.defaultValue(method.getReturnType()) : result;
        }));
    }
}
