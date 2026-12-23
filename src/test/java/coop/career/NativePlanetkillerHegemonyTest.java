package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RuleAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.HullMods;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddRemoveAnyItem;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddRemoveCommodity;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddStoryPoints;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopExecutorNegotiation;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopRecoveredPlanetkillerTurnIn;
import com.fs.starfarer.api.impl.campaign.rulecmd.HA_CMD;
import com.fs.starfarer.api.impl.campaign.rulecmd.PK_CMD;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.campaign.CoopStoryChainGate;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import static coop.testing.ApiProxies.proxy;

import static org.junit.jupiter.api.Assertions.*;

class NativePlanetkillerHegemonyTest {
    private static final String HEGEMONY_RULE = "coopGuestHegemonyPlanetkillerPaid";
    private static final String TRI_TACHYON_RULE = "coopGuestTriTachyonPlanetkillerPaid";
    private static final String DIKTAT_RULE = "coopGuestDiktatPlanetkillerPaid";
    private static final String EXECUTOR_RULE = "coopGuestDiktatPlanetkillerExecutorReady";
    private static final String PATHER_RULE = "coopGuestPatherPlanetkiller";
    private SectorAPI originalSector;
    private SettingsAPI originalSettings;
    private FactoryAPI originalFactory;

    @BeforeEach void remember() { originalSector = Global.getSector(); originalSettings = Global.getSettings(); originalFactory = Global.getFactory(); }
    @AfterEach void restore() { Global.setSector(originalSector); Global.setSettings(originalSettings); Global.setFactory(originalFactory); }

    @Test void exactGuestOwnerUsesStockCommandsOnceAndReceivesTheNativeAssets() {
        var f = new Fixture();
        assertEquals("APPLIED", f.receive());
        assertEquals(1f, f.cargo.quantity);
        assertFalse(f.selectCurrentOffer());
        f.channel.tick();
        var offer = f.wire("PK_DELIVERY_REQUEST");
        assertEquals("HEGEMONY", offer.get("branch"));
        f.patherMessage("B", "session|lease", "PK_DELIVERY_ALLOWED", offer);
        f.patherMessage("host", "session|other", "PK_DELIVERY_ALLOWED", offer);
        assertFalse(f.selectCurrentOffer());
        assertEquals(0, f.nativeRuns);
        f.patherMessage("host", "session|lease", "PK_DELIVERY_ALLOWED", offer);
        assertTrue(f.selectCurrentOffer());
        assertEquals(501_000f, f.cargo.credits.get());
        assertEquals(0f, f.cargo.quantity);
        assertTrue(f.playerMemory.getBoolean("$turnedInPlanetkiller"));
        assertEquals(1, f.nativeRuns);
        f.cargo.install();
        f.playerMemory.set("$turnedInPlanetkiller", false);
        f.attach("A");
        assertFalse(f.select());
        assertEquals(1, f.nativeRuns);
        assertEquals(501_000f, f.cargo.credits.get());
    }

    @Test void previouslyPresentOrSubstitutedArtifactWrongPlayerAndNoncanonicalContactsCannotTurnIn() {
        var existing = new Fixture();
        existing.cargo.install();
        assertEquals("REFUSED", existing.receive());
        assertFalse(existing.select());
        assertEquals(0, existing.nativeRuns);

        var substituted = new Fixture();
        assertEquals("APPLIED", substituted.receive());
        substituted.cargo.install();
        assertFalse(substituted.select());
        assertEquals(0, substituted.nativeRuns);

        var wrong = new Fixture();
        assertEquals("APPLIED", wrong.receive());
        wrong.attach("B");
        assertFalse(wrong.select());
        wrong.attach("A");
        wrong.post = Ranks.POST_ADMINISTRATOR;
        assertFalse(wrong.select());
        wrong.post = Ranks.POST_BASE_COMMANDER;
        wrong.originalRule = false;
        assertFalse(wrong.select());
        assertEquals(0, wrong.nativeRuns);
        assertEquals(1f, wrong.cargo.quantity);
    }

    @Test void interruptedStockPaymentIsNeverRetriedEvenIfTheArtifactWasNotConsumed() {
        var f = new Fixture();
        assertEquals("APPLIED", f.receive());
        f.failAfterPayment = true;
        assertFalse(f.select());
        assertEquals(501_000f, f.cargo.credits.get());
        assertEquals(1f, f.cargo.quantity);
        assertFalse(f.playerMemory.getBoolean("$turnedInPlanetkiller"));
        f.attach("A");
        f.failAfterPayment = false;
        assertFalse(f.select());
        assertEquals(1, f.nativeRuns);
        assertEquals(501_000f, f.cargo.credits.get());
    }

    @Test void nativeTriTachyonSaleAndHegemonyShareTheOriginalArtifactSeal() {
        var f = new Fixture();
        f.useTriTachyon();
        assertEquals("APPLIED", f.receive());
        assertTrue(f.select());
        assertEquals(501_000f, f.cargo.credits.get());
        assertEquals(0f, f.cargo.quantity);
        assertTrue(f.playerMemory.getBoolean("$turnedInPlanetkiller"));
        assertEquals("pk_ttPaySel", f.executedRule);
        assertEquals(1, f.nativeRuns);

        f.cargo.install();
        f.playerMemory.set("$turnedInPlanetkiller", false);
        f.useHegemony();
        f.attach("A");
        assertFalse(f.select());
        assertEquals(501_000f, f.cargo.credits.get());
        assertEquals(1, f.nativeRuns);
    }

    @Test void noTriTachyonPaymentFromArroyoWrongFactionOrAReplacedStockRule() {
        var f = new Fixture();
        f.useTriTachyon();
        assertEquals("APPLIED", f.receive());
        f.personId = People.ARROYO;
        assertFalse(f.select());
        f.personId = "canonical-officer";
        f.factionId = Factions.HEGEMONY;
        assertFalse(f.select());
        f.useTriTachyon();
        f.originalRule = false;
        assertFalse(f.select());
        assertEquals(0, f.nativeRuns);
        assertEquals(1_000f, f.cargo.credits.get());
        assertEquals(1f, f.cargo.quantity);
        f.originalRule = true;
        assertTrue(f.select());
    }

    @Test void dictatedSaleRejectsNamedStoryContactsAndAnExistingExecutorNegotiation() {
        var f = new Fixture();
        f.useDiktat();
        assertEquals("APPLIED", f.receive());
        for (String excluded : List.of(People.MACARIO, People.HYDER, People.CADEN)) {
            f.personId = excluded;
            assertFalse(f.select());
        }
        f.personId = "canonical-officer";
        f.scopes.get(MemKeys.LOCAL).set("$demandedExecutor", true);
        assertFalse(f.select());
        f.scopes.get(MemKeys.LOCAL).set("$demandedExecutor", false);
        var global = f.scopes.get(MemKeys.GLOBAL);
        global.set("$preparingExecutor", true);
        assertFalse(f.select());
        global.set("$preparingExecutor", false);
        assertEquals(0, f.nativeRuns);
        assertEquals(1_000f, f.cargo.credits.get());

        assertTrue(f.select());
        assertEquals("pk_diktatCreditsSel2", f.executedRule);
        assertEquals(501_000f, f.cargo.credits.get());
        assertEquals(0f, f.cargo.quantity);
        assertTrue(global.getBoolean("$gavePKtoDiktat"));
        assertTrue(global.getBoolean("$soldPKtoDiktat"));
    }

    @Test void diktatPaymentAndConsumptionWithoutNativeCustodyMarkersCannotBeRetried() {
        var f = new Fixture();
        f.useDiktat();
        assertEquals("APPLIED", f.receive());
        f.finishDiktatMarkers = false;
        assertFalse(f.select());
        assertEquals(1, f.nativeRuns);
        assertEquals(501_000f, f.cargo.credits.get());
        assertEquals(0f, f.cargo.quantity);

        f.cargo.install();
        f.playerMemory.set("$turnedInPlanetkiller", false);
        f.useTriTachyon();
        f.attach("A");
        assertFalse(f.select());
        assertEquals(1, f.nativeRuns);
    }

    @Test void reserveAndArroyoBranchesKeepNativePricesAndShareOneArtifactSeal() {
        for (String reserve : List.of("pk_hegFreeSel3", "pk_hegFreeSelCommission3")) {
            var f = new Fixture();
            f.useOffer("coopGuestHegemonyPlanetkillerReserve", reserve, "pk_hegFree3", Factions.HEGEMONY);
            f.payment = 100_000;
            assertEquals("APPLIED", f.receive());
            assertTrue(f.select());
            assertEquals(reserve, f.executedRule);
            assertEquals(101_000f, f.cargo.credits.get());
            f.rearm();
            f.useTriTachyon();
            assertFalse(f.select());
            assertEquals(1, f.nativeRuns);
        }
        for (boolean low : List.of(false, true)) {
            var f = new Fixture();
            f.useOffer(low ? "coopGuestArroyoPlanetkillerLow" : "coopGuestArroyoPlanetkiller",
                    low ? "pkTurnInArroyoSelLow" : "pkTurnInArroyoSel",
                    low ? "pk_turnInArroyo3dealLow" : "pk_turnInArroyo3deal", Factions.TRITACHYON);
            f.payment = low ? 150_000 : 300_000;
            f.post = Ranks.POST_ADMINISTRATOR;
            assertEquals("APPLIED", f.receive());
            assertFalse(f.select());
            f.personId = People.ARROYO;
            f.canonicalContact = false;
            assertFalse(f.select());
            f.canonicalContact = true;
            assertTrue(f.select());
            assertEquals(1000f + f.payment, f.cargo.credits.get());
            assertEquals(0f, f.cargo.quantity);
        }
    }

    @Test void lowDiktatHandoffsSetCustodyWithoutMarkingTheArtifactSold() {
        for (boolean gladly : List.of(false, true)) {
            var f = new Fixture();
            f.useOffer(gladly ? "coopGuestDiktatPlanetkillerGladly" : "coopGuestDiktatPlanetkillerComply",
                    gladly ? "pk_diktatComplyHappySel" : "pk_diktatComplySel",
                    gladly ? "pk_diktatComplyHappy" : "pk_diktatComply", Factions.DIKTAT);
            f.payment = gladly ? 20_000 : 10_000;
            assertEquals("APPLIED", f.receive());
            assertTrue(f.select());
            assertEquals(1_000f + f.payment, f.cargo.credits.get());
            assertEquals(0f, f.cargo.quantity);
            var global = f.scopes.get(MemKeys.GLOBAL);
            assertTrue(global.getBoolean("$gavePKtoDiktat"));
            assertFalse(global.getBoolean("$soldPKtoDiktat"));
        }
    }

    @Test void knightsRequireOakAndHesperusAndProveTheNativeStoryPointAward() {
        var f = new Fixture();
        f.useKnights();
        assertEquals("APPLIED", f.receive());
        assertFalse(f.select());
        f.personId = People.OAK;
        assertFalse(f.select());
        f.marketId = "hesperus";
        assertTrue(f.select());
        assertEquals(5, f.points);
        assertEquals(1_000f, f.cargo.credits.get());
        assertEquals(0f, f.cargo.quantity);
        f.rearm();
        f.playerMemory.set("$turnedInPlanetkillerToKnights", false);
        assertFalse(f.select());
        assertEquals(1, f.nativeRuns);

        var interrupted = new Fixture();
        interrupted.useKnights();
        interrupted.personId = People.OAK;
        interrupted.marketId = "hesperus";
        interrupted.storyAward = 2;
        assertEquals("APPLIED", interrupted.receive());
        assertFalse(interrupted.select());
        assertEquals(4, interrupted.points);
        assertEquals(1, interrupted.nativeRuns);
        interrupted.rearm();
        interrupted.playerMemory.set("$turnedInPlanetkillerToKnights", false);
        interrupted.storyAward = 3;
        assertFalse(interrupted.select());
        assertEquals(1, interrupted.nativeRuns);
    }

    @Test void executorGreetingWaitsForNativeReadinessAndDeliversThePromisedHullOnlyOnce() {
        for (boolean removeMods : List.of(false, true)) {
            var f = new Fixture();
            f.useExecutor(removeMods);
            var global = f.scopes.get(MemKeys.GLOBAL);
            var local = f.scopes.get(MemKeys.LOCAL);
            assertEquals("APPLIED", f.receive());
            global.set("$preparingExecutor", true);
            assertFalse(f.select());
            global.unset("$preparingExecutor");
            local.unset("$demandedExecutor");
            assertFalse(f.select());
            local.set("$demandedExecutor", true);
            f.originalRule = false;
            assertFalse(f.select());
            f.originalRule = true;
            assertEquals(0, f.nativeRuns);
            assertTrue(f.select());
            assertEquals(1, f.nativeRuns);
            assertEquals("PKDiktatExecutorReady", f.executedRule);
            assertEquals(0f, f.cargo.quantity);
            assertEquals(1_000f, f.cargo.credits.get());
            assertTrue(global.getBoolean("$gavePKtoDiktat"));
            assertTrue(global.getBoolean("$soldPKtoDiktatForExecutor"));
            assertFalse(global.getBoolean("$soldPKtoDiktat"));
            assertEquals(1, f.members.size());
            assertEquals("executor", f.members.get(0).getHullSpec().getHullId());
            assertEquals(removeMods, f.members.get(0).getVariant().getSuppressedMods().contains(HullMods.ANDRADA_MODS));

            f.rearm();
            global.unset("$gavePKtoDiktat");
            global.unset("$soldPKtoDiktatForExecutor");
            assertFalse(f.select());
            assertEquals(1, f.members.size());
            assertEquals(1, f.nativeRuns);
        }
    }

    @Test void executorProofRejectsWrongHullEvenAfterNativeConsumptionAndSealsTheAttempt() {
        var f = new Fixture();
        f.useExecutor(true);
        f.shipHull = "pegasus";
        assertEquals("APPLIED", f.receive());
        assertFalse(f.select());
        assertEquals(0f, f.cargo.quantity);
        assertEquals(1, f.members.size());
        assertEquals(1, f.nativeRuns);
        f.rearm();
        var global = f.scopes.get(MemKeys.GLOBAL);
        global.unset("$gavePKtoDiktat");
        global.unset("$soldPKtoDiktatForExecutor");
        f.shipHull = "executor";
        assertFalse(f.select());
        assertEquals(1, f.members.size());
        assertEquals(1, f.nativeRuns);
    }

    @Test void patherStockHandoffRequiresTheCorrectHostLeaseAndResendsItsProofAfterRebinding() {
        var f = new Fixture();
        f.useOffer(PATHER_RULE, "pk_givePKPatherSel", "pk_givePKPather", Factions.LUDDIC_PATH);
        f.payment = 0;
        assertEquals("APPLIED", f.receive());
        assertFalse(f.select());
        assertEquals(0, f.nativeRuns);
        assertEquals(1f, f.cargo.quantity);
        f.channel.tick();
        var request = f.wire("PATHER_PK_REQUEST");
        assertEquals("personal.cache", request.get("effect"));
        assertEquals("canonical-market-target", request.get("target"));
        f.patherMessage("B", "session|lease", "PATHER_PK_ALLOWED", request);
        f.patherMessage("host", "session|other", "PATHER_PK_ALLOWED", request);
        assertFalse(f.select());
        assertEquals(0, f.nativeRuns);
        f.patherMessage("host", "session|lease", "PATHER_PK_ALLOWED", request);
        assertTrue(f.select());
        assertEquals(1, f.nativeRuns);
        assertEquals(0f, f.cargo.quantity);
        assertTrue(f.playerMemory.getBoolean(HA_CMD.PATHER_AGREEMENT_PERMANENT));

        f.attach("A");
        f.sent.clear();
        f.channel.tick();
        var proof = f.wire("PATHER_PK_PROOF");
        assertEquals(request.get("effect"), proof.get("effect"));
        assertEquals(request.get("role"), proof.get("role"));
        assertEquals(request.get("target"), proof.get("target"));
        f.patherMessage("host", "session|lease", "PATHER_PK_APPLIED", proof);
        f.attach("A");
        f.sent.clear();
        f.channel.tick();
        assertNull(f.wire("PATHER_PK_PROOF"));
        var seal=(Map<?,?>)CareerAssetCheckpoint.portable(f.sector,"A").get("planetkiller");
        assertEquals("yes",seal.get("patherApplied"));
        assertEquals(proof.get("target"),CoopJson.parseObject((String)seal.get("pather")).get("target"));
        f.rearm();
        assertFalse(f.select());
        assertEquals(1, f.nativeRuns);
    }

    @Test void cancellingAnUnusedOfferIgnoresOldPermissionsAndResendsTheSameRequestAfterRebinding() {
        var f=new Fixture();
        assertEquals("APPLIED",f.receive());
        assertFalse(f.selectCurrentOffer());
        f.channel.tick();
        var permission=f.wire("PK_DELIVERY_REQUEST");
        assertNotNull(permission);
        f.patherMessage("host","session|lease","PK_DELIVERY_ALLOWED",permission);
        var card=f.channel.cards().stream().filter(row->NativePlanetkillerUse.CANCEL_CARD.equals(row.id())).findFirst().orElseThrow();
        f.channel.request(card,card.choices().get(0));
        f.patherMessage("host","session|lease","PK_DELIVERY_ALLOWED",permission);
        assertFalse(f.selectCurrentOffer());
        assertEquals(0,f.nativeRuns);
        f.channel.tick();
        var first=f.wire("PK_CANCEL_REQUEST");
        assertNotNull(first);
        f.attach("A");
        f.sent.clear();
        f.channel.tick();
        assertEquals(first.get("request"),f.wire("PK_CANCEL_REQUEST").get("request"));
        var result=new LinkedHashMap<>(first);
        result.put("result","CANCELED");
        f.patherMessage("B","session|lease","PK_CANCEL_RESULT",result);
        assertFalse(f.selectCurrentOffer());
        f.patherMessage("host","session|lease","PK_CANCEL_RESULT",result);
        assertTrue(f.select());
        assertEquals(1,f.nativeRuns);
    }

    @Test void executorNegotiationUsesTheOriginalBranchAndRetainsTheExactArtifactUntilFulfillment() {
        for (boolean stripped : List.of(false, true)) {
            var f = new Fixture();
            f.useOffer(stripped ? "coopGuestExecutorNegotiateClean" : "coopGuestExecutorNegotiateStock",
                    stripped ? "pk_executorSpecialSel" : "pk_executorInsistSel2",
                    stripped ? "pk_executorSpecial" : "pk_executorInsist2", Factions.DIKTAT);
            f.executorNegotiation = true;
            f.strippedNegotiation = stripped;
            f.payment = 0;
            assertEquals("APPLIED", f.receive());
            var original = f.cargo.stack;
            assertFalse(f.select());
            f.channel.tick();
            var request = f.wire("EXECUTOR_TRUCE_REQUEST");
            assertEquals(Boolean.toString(stripped), request.get("stripped"));
            f.patherMessage("B", "session|lease", "EXECUTOR_TRUCE_ALLOWED", request);
            assertFalse(f.select());
            f.patherMessage("host", "session|lease", "EXECUTOR_TRUCE_ALLOWED", request);
            assertTrue(f.select());
            assertEquals(1, f.nativeRuns);
            assertSame(original, f.cargo.stack);
            assertEquals(1000f, f.cargo.credits.get());
            assertEquals(7f, f.scopes.get(MemKeys.GLOBAL).getExpire("$preparingExecutor"));
            assertEquals(stripped, f.scopes.get(MemKeys.LOCAL).getBoolean("$removeSpecialModifications"));
            f.attach("A");
            f.channel.tick();
            var proof = f.wire("EXECUTOR_TRUCE_PROOF");
            assertEquals(1234L, ((Number) proof.get("time")).longValue());
            assertEquals(request.get("effect"), proof.get("effect"));
            f.patherMessage("host", "session|lease", "EXECUTOR_TRUCE_RECEIVED", proof);
            var archive=CareerAssetCheckpoint.validate(CareerAssetCheckpoint.portable(f.sector,"A"),"A");
            ((Map<?,?>)archive.get("executor")).keySet().forEach(f.saved::remove);
            CareerAssetCheckpoint.prepareRestore(f.sector,"A",archive).run();
            f.scopes.get(MemKeys.GLOBAL).unset("$preparingExecutor");
            f.scopes.get(MemKeys.LOCAL).unset("$demandedExecutor");
            f.scopes.get(MemKeys.LOCAL).unset("$removeSpecialModifications");
            f.elapsed=2f;
            f.sent.clear();
            f.attach("A");
            f.channel.tick();
            assertNull(f.wire("EXECUTOR_TRUCE_PROOF"));
            assertEquals(5f,f.scopes.get(MemKeys.GLOBAL).getExpire("$preparingExecutor"));
            assertEquals(stripped,f.scopes.get(MemKeys.LOCAL).getBoolean("$removeSpecialModifications"));
            assertSame(original,f.cargo.stack);
        }
    }

    private static final class Fixture {
        final Map<String, Object> saved = new LinkedHashMap<>();
        final Hold cargo = new Hold();
        final CoopRecoveredPlanetkillerTurnIn operation = new CoopRecoveredPlanetkillerTurnIn();
        final CoopExecutorNegotiation truceOperation = new CoopExecutorNegotiation();
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        final CampaignFleetAPI fleet;
        final MemoryAPI playerMemory = memory();
        final Map<String, MemoryAPI> scopes = new LinkedHashMap<>();
        final List<Object> intel = new ArrayList<>();
        final List<CoopMessages.Message> sent = new ArrayList<>();
        final List<FleetMemberAPI> members = new ArrayList<>();
        CareerChannel channel;
        float elapsed;
        String shipHull = "executor";
        String post = Ranks.POST_BASE_COMMANDER;
        String personId = "canonical-officer";
        String marketId = "canonical-market";
        String factionId = Factions.HEGEMONY;
        String rule = HEGEMONY_RULE;
        String stockRule = "pk_hegPaySel3";
        String option = "pk_hegPay3";
        String executedRule;
        boolean originalRule = true, failAfterPayment, canonicalContact = true;
        boolean finishDiktatMarkers = true;
        boolean executorNegotiation, strippedNegotiation;
        int nativeRuns, payment = 500_000, points = 2, storyAward = 3;

        Fixture() {
            saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "test-campaign");
            Global.setSettings(proxy(SettingsAPI.class, (m, a) -> switch (m) {
                case "getColor" -> Color.WHITE;
                case "getFloat" -> 1f;
                case "getInt" -> 1;
                case "getBoolean", "isDevMode" -> false;
                case "getVariant" -> "executor_Hull".equals(a[0]) ? executorVariant() : null;
                default -> null;
            }));
            Global.setFactory(proxy(FactoryAPI.class, (m, a) -> switch (m) {
                case "createCargo" -> new Hold().api;
                case "createFleetMember" -> executor((ShipVariantAPI) a[1]);
                default -> null;
            }));
            var global = memory();
            var local = memory();
            var entityMemory = memory();
            global.set(CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
            local.set("$option", option);
            scopes.put(MemKeys.GLOBAL, global);
            scopes.put(MemKeys.LOCAL, local);
            scopes.put(MemKeys.PLAYER, playerMemory);
            scopes.put(MemKeys.ENTITY, entityMemory);
            var faction = proxy(FactionAPI.class, (m, a) -> m.equals("getId") ? factionId : null);
            var association = new Object[3];
            var person = proxy(PersonAPI.class, (m, a) -> switch (m) {
                case "getId" -> personId;
                case "getMarket" -> association[0];
                case "getFaction" -> faction;
                case "getPostId" -> post;
                case "getMemoryWithoutUpdate" -> local;
                default -> null;
            });
            var people = proxy(ImportantPeopleAPI.class, (m, a) -> m.equals("getPerson")
                    && canonicalContact && personId.equals(a[0]) ? person : null);
            var entry=proxy(CommDirectoryEntryAPI.class,(name,args)->"getEntryData".equals(name)?person:null);
            var directory = proxy(CommDirectoryAPI.class, (m, a) -> switch(m) {
                case "getEntryForPerson" -> entry;
                case "getEntriesCopy" -> List.of(entry);
                default -> null;
            });
            var market = proxy(MarketAPI.class, (m, a) -> switch (m) {
                case "getId" -> marketId;
                case "isInEconomy" -> true;
                case "getCommDirectory" -> directory;
                case "getPrimaryEntity" -> association[1];
                default -> null;
            });
            var target = proxy(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getId" -> "canonical-market-target";
                case "getMarket" -> market;
                case "getActivePerson" -> person;
                case "getMemoryWithoutUpdate" -> entityMemory;
                default -> null;
            });
            association[0] = market;
            association[1] = target;
            var data = proxy(FleetDataAPI.class, (m, a) -> switch (m) {
                case "getMembersListCopy" -> new ArrayList<>(members);
                case "addFleetMember" -> { members.add((FleetMemberAPI) a[0]); yield null; }
                default -> null;
            });
            fleet = proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getCargo" -> cargo.api;
                case "getFleetData" -> data;
                case "isAlive" -> true;
                default -> null;
            });
            var nativePlugin = new RuleBasedInteractionDialogPluginImpl() {
                @Override public Map<String, MemoryAPI> getMemoryMap() { return scopes; }
            };
            var options = proxy(OptionPanelAPI.class, (m, a) -> switch (m) {
                case "hasOption" -> option.equals(a[0]);
                case "optionHasConfirmDelegate" -> false;
                default -> null;
            });
            var text = proxy(TextPanelAPI.class, (m, a) -> null);
            dialog = proxy(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getInteractionTarget" -> target;
                case "getPlugin" -> nativePlugin;
                case "getOptionPanel" -> options;
                case "getTextPanel" -> text;
                default -> null;
            });
            var ui = proxy(CampaignUIAPI.class, (m, a) -> m.equals("getCurrentInteractionDialog") ? dialog : null);
            var economy = proxy(EconomyAPI.class, (m, a) -> m.equals("getMarket") && marketId.equals(a[0]) ? market : null);
            var stats = proxy(MutableCharacterStatsAPI.class, (m, a) -> switch (m) {
                case "getStoryPoints" -> points;
                case "addStoryPoints" -> { points += ((Number) a[0]).intValue(); yield null; }
                default -> null;
            });
            var intelManager = proxy(IntelManagerAPI.class, (m, a) -> switch (m) {
                case "getIntel" -> intel.stream().filter(((Class<?>) a[0])::isInstance).toList();
                case "addIntel" -> { intel.add(a[0]); yield null; }
                default -> null;
            });
            var nativeRule = proxy(RuleAPI.class, (m, a) -> switch (m) {
                case "getId" -> originalRule ? stockRule : "different-paying-rule";
                case "getOptions", "getScriptCopy" -> List.of();
                case "runScript" -> {
                    nativeRuns++;
                    executedRule = stockRule;
                    if (executorNegotiation) {
                        local.set("$demandedExecutor", true);
                        local.set("$removeSpecialModifications", strippedNegotiation);
                        global.set("$preparingExecutor", true, 7f);
                        yield null;
                    }
                    if (payment > 0)
                        new AddRemoveCommodity().execute(stockRule, dialog, Misc.tokenize("credits " + payment + " false"), scopes);
                    if (Factions.KOL.equals(factionId))
                        new AddStoryPoints().execute(stockRule, dialog, Misc.tokenize(Integer.toString(storyAward)), scopes);
                    if (failAfterPayment) throw new IllegalStateException("fixture interruption after native credit");
                    new AddRemoveAnyItem().execute(stockRule, dialog, Misc.tokenize("SPECIAL planetkiller -1"), scopes);
                    playerMemory.set("$turnedInPlanetkiller", true);
                    if (Factions.DIKTAT.equals(factionId) && finishDiktatMarkers) {
                        global.set("$gavePKtoDiktat", true);
                        if (DIKTAT_RULE.equals(rule)) global.set("$soldPKtoDiktat", true);
                    }
                    if (EXECUTOR_RULE.equals(rule)) {
                        new PK_CMD().execute(stockRule, dialog, Misc.tokenize("giveExecutor $removeSpecialModifications"), scopes);
                        global.set("$soldPKtoDiktatForExecutor", true);
                        global.unset("$preparingExecutor");
                    }
                    if (PATHER_RULE.equals(rule)) {
                        playerMemory.set(HA_CMD.PATHER_AGREEMENT, true);
                        playerMemory.set(HA_CMD.PATHER_AGREEMENT_PERMANENT, true);
                    }
                    if (Factions.KOL.equals(factionId)) playerMemory.set("$turnedInPlanetkillerToKnights", true);
                    yield null;
                }
                default -> null;
            });
            var rules = proxy(RulesAPI.class, (m, a) -> {
                if (!m.equals("getBestMatching")) return null;
                assertEquals(EXECUTOR_RULE.equals(rule) ? "PickGreeting" : "DialogOptionSelected", a[1]);
                assertFalse(executorNegotiation
                        ? truceOperation.execute(rule, dialog, Misc.tokenize("enter"), scopes)
                        : operation.execute(rule, dialog, Misc.tokenize("enter"), scopes));
                return nativeRule;
            });
            var clock = proxy(CampaignClockAPI.class, (m, a) -> switch(m) {
                case "getTimestamp" -> 1234L;
                case "getElapsedDaysSince" -> elapsed;
                default -> null;
            });
            sector = proxy(SectorAPI.class, (m, a) -> switch (m) {
                case "getPersistentData" -> saved;
                case "getClock" -> clock;
                case "getPlayerFleet" -> fleet;
                case "getPlayerStats" -> stats;
                case "getImportantPeople" -> people;
                case "getMemoryWithoutUpdate" -> global;
                case "getPlayerMemoryWithoutUpdate" -> playerMemory;
                case "getCampaignUI" -> ui;
                case "getEconomy" -> economy;
                case "getEntityById" -> "canonical-market-target".equals(a[0])?target:null;
                case "getIntelManager" -> intelManager;
                case "getScripts", "getTransientScripts" -> List.of();
                case "getRules" -> rules;
                default -> null;
            });
            Global.setSector(sector);
            attach("A");
        }

        void attach(String id) {
            var session = new CoopSessionState();
            session.startGuest(id);
            session.adoptLocalPlayerId(id);
            session.guestAcceptLobby("lobby", new CoopPlayerInfo("host", "Host"));
            session.guestAcceptHandshake("session", "lease");
            session.recordSeedLock(1L, "seed", "world");
            session.releaseLobby();
            var transport = proxy(CoopMessageTransport.class, (m, a) -> switch (m) {
                case "role" -> CoopConnectionRole.GUEST;
                case "isConnected", "isPeerConnected" -> true;
                case "nextSeq" -> (long) sent.size() + 1L;
                case "sendToPeerIfConnected" -> { sent.add((CoopMessages.Message) a[1]); yield true; }
                default -> null;
            });
            channel = new CareerChannel(transport, session, () -> 1_000L, () -> true, () -> sector);
            CoopCareerIntel.attach(sector, channel);
        }

        Map<String, Object> wire(String kind) {
            return sent.stream().map(CoopMessages.Message::payloadJson).map(CoopJson::parseObject)
                    .filter(body -> kind.equals(body.get("kind"))).findFirst().orElse(null);
        }

        void patherMessage(String sender, String lease, String kind, Map<String, Object> request) {
            var proof = new LinkedHashMap<>(request);
            proof.put("kind", kind);
            proof.put("lease", lease);
            var message = CoopMessages.career("session", 1, 1000L, CoopNexCommandLedger.json(proof)).withSenderId(sender);
            channel.handle(message);
        }

        String receive() {
            var transfer = new CareerTransfers(saved, "test-campaign|host|A");
            return transfer.apply("A", new CareerTransfers.Effect("personal.cache", "A", "SPECIAL", Items.PLANETKILLER, "", 1), fleet);
        }
        boolean select() {
            if (executorNegotiation || PATHER_RULE.equals(rule)) return selectCurrentOffer();
            sent.removeIf(packet -> "PK_DELIVERY_REQUEST".equals(CoopJson.parseObject(packet.payloadJson()).get("kind")));
            if (selectCurrentOffer()) return true;
            channel.tick();
            var request = wire("PK_DELIVERY_REQUEST");
            if (request == null) return false;
            patherMessage("host", "session|lease", "PK_DELIVERY_ALLOWED", request);
            return selectCurrentOffer();
        }

        boolean selectCurrentOffer() {
            return executorNegotiation ? truceOperation.execute(rule, dialog, Misc.tokenize("negotiate"), scopes)
                    : operation.execute(rule, dialog, Misc.tokenize("execute"), scopes);
        }

        void useTriTachyon() {
            useOffer(TRI_TACHYON_RULE, "pk_ttPaySel", "pk_ttPay", Factions.TRITACHYON);
        }

        void useHegemony() {
            useOffer(HEGEMONY_RULE, "pk_hegPaySel3", "pk_hegPay3", Factions.HEGEMONY);
        }

        void useDiktat() {
            useOffer(DIKTAT_RULE, "pk_diktatCreditsSel2", "pk_diktatCredits2", Factions.DIKTAT);
        }

        void useExecutor(boolean removeMods) {
            useOffer(EXECUTOR_RULE, "PKDiktatExecutorReady", "cutCommLink", Factions.DIKTAT);
            payment = 0;
            var local = scopes.get(MemKeys.LOCAL);
            local.set("$demandedExecutor", true);
            local.set("$removeSpecialModifications", removeMods);
        }

        void useKnights() {
            useOffer("coopGuestKnightsPlanetkiller", "pkHandInHesperus6", "pkHandIn_hesp6", Factions.KOL);
            post = Ranks.POST_EXCUBITOR_ORBIS;
            payment = 0;
            playerMemory.set("$metGideonOak", true);
        }

        void rearm() {
            cargo.install();
            playerMemory.set("$turnedInPlanetkiller", false);
            attach("A");
        }

        private void useOffer(String bridge, String stock, String choice, String faction) {
            rule = bridge;
            stockRule = stock;
            option = choice;
            factionId = faction;
            scopes.get(MemKeys.LOCAL).set("$option", option);
        }

        private ShipVariantAPI executorVariant() {
            var suppressed = new LinkedHashSet<String>();
            return proxy(ShipVariantAPI.class, (m, a) -> switch (m) {
                case "clone" -> executorVariant();
                case "getHullVariantId" -> "executor_Hull";
                case "getFullDesignationWithHullNameForShip" -> "Executor";
                case "addSuppressedMod" -> { suppressed.add((String) a[0]); yield null; }
                case "getSuppressedMods" -> new LinkedHashSet<>(suppressed);
                default -> null;
            });
        }

        private FleetMemberAPI executor(ShipVariantAPI variant) {
            String id = "native-executor-" + members.size();
            var hull = proxy(ShipHullSpecAPI.class, (m, a) -> switch (m) {
                case "getHullId" -> shipHull;
                case "getBaseHullId" -> "pegasus";
                default -> null;
            });
            return proxy(FleetMemberAPI.class, (m, a) -> switch (m) {
                case "getId" -> id;
                case "getVariant" -> variant;
                case "getHullSpec" -> hull;
                default -> null;
            });
        }
    }

    private static final class Hold {
        final MutableValue credits = new MutableValue(1_000f);
        final CargoAPI api = proxy(CargoAPI.class, this::invoke);
        CargoStackAPI stack;
        float quantity;

        void install() {
            quantity = 1f;
            stack = proxy(CargoStackAPI.class, (m, a) -> switch (m) {
                case "isSpecialStack" -> true;
                case "getDisplayName" -> "Planetkiller";
                case "getSpecialDataIfSpecial" -> new SpecialItemData(Items.PLANETKILLER, null);
                case "getSize" -> 1f;
                case "getCargo" -> api;
                default -> null;
            });
        }
        private Object invoke(String m, Object[] a) {
            return switch (m) {
                case "getCredits" -> credits;
                case "getQuantity" -> quantity;
                case "getStacksCopy" -> stack == null ? List.of() : List.of(stack);
                case "addSpecial" -> { install(); yield null; }
                case "removeItems" -> { quantity = 0f; stack = null; yield true; }
                default -> null;
            };
        }
    }

    private static MemoryAPI memory() {
        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Float> expiries = new LinkedHashMap<>();
        return proxy(MemoryAPI.class, (m, a) -> switch (m) {
            case "get" -> data.get(a[0]);
            case "getString" -> data.get(a[0]) == null ? null : String.valueOf(data.get(a[0]));
            case "getBoolean" -> Boolean.TRUE.equals(data.get(a[0]));
            case "set" -> {
                data.put((String) a[0], a[1]);
                if (a.length == 3) expiries.put((String) a[0], (Float) a[2]);
                yield null;
            }
            case "getExpire" -> expiries.getOrDefault(a[0], -1f);
            case "contains" -> data.containsKey(a[0]);
            case "unset" -> { data.remove(a[0]); yield null; }
            default -> null;
        });
    }

}
