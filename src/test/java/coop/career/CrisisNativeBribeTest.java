package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PEOrganizeStage;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionManager;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

import static com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel.PunExOutcome.AVERTED;
import static com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel.RaidStageStatus.FAILURE;
import static com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel.RaidStageStatus.ONGOING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrisisNativeBribeTest {
    private static final String EVENT = "one-native-expedition";
    private static final String GUEST = "payer";
    private static final String ANOTHER = "different-guest";
    private static final String PREFIX = "crisis." + EVENT + ".";
    private static final int QUOTE = 20_000;

    private SectorAPI oldSector;
    private SettingsAPI oldSettings;

    @BeforeEach
    void rememberGlobals() {
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
    }

    @AfterEach
    void restoreGlobals() {
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
    }

    @Test
    void realRaidAbortsOnceAndOnlyOriginalGuestIsCharged() throws Exception {
        var f = new Fixture();
        f.request();
        assertEquals("该远征已有决定", f.actions.request(ANOTHER, EVENT, f.expedition));
        f.advance();
        assertEquals(Set.of("credits", "point"), f.pending());
        assertTrue(f.transfers.pending(ANOTHER).isEmpty());
        f.transfers.acknowledge(ANOTHER, PREFIX + "point", "APPLIED");
        f.ack("credits", "APPLIED");
        f.reload();
        f.advance();
        assertNull(f.expedition.getOutcome());
        assertEquals(ONGOING, f.expedition.getOrganizeStage().getStatus());

        f.ack("point", "APPLIED");
        assertEquals("PAY", f.state());
        f.advance();
        f.reload();
        f.advance();
        assertEquals("AVERTED", f.state());
        assertEquals(AVERTED, f.expedition.getOutcome());
        assertEquals(FAILURE, f.expedition.getOrganizeStage().getStatus());
        assertTrue(f.expedition.isFailed());
        assertTrue(f.expedition.isEnding());
        assertEquals(1, f.endingCalls);
        assertEquals(1, f.updateCalls);
        assertTrue(f.pending().isEmpty());
        assertEquals(2, CareerBoard.table(f.save, "effects").size());
    }

    @Test
    void reloadAfterNativeEndingCallbackFailsDoesNotReplayNativeMutation() throws Exception {
        var f = new Fixture();
        f.request();
        f.advance();
        f.ack("credits", "APPLIED");
        f.ack("point", "APPLIED");
        f.failEnding = true;

        assertThrows(IllegalStateException.class, f::advance);
        assertEquals("AVERTING", f.state());
        assertEquals(AVERTED, f.expedition.getOutcome());
        assertEquals(FAILURE, f.expedition.getOrganizeStage().getStatus());
        assertTrue(f.expedition.isFailed());
        assertTrue(f.expedition.isEnding());
        assertEquals(1, f.endingCalls);
        assertEquals(0, f.updateCalls);

        f.reload();
        f.advance();
        f.advance();
        assertEquals("AVERTED", f.state());
        assertEquals(1, f.endingCalls);
        assertEquals(1, f.updateCalls);
        assertEquals(2, CareerBoard.table(f.save, "effects").size());
    }

    @Test
    void notificationFailureAfterDeliveryCannotReopenOrReplayBribe() throws Exception {
        var f = new Fixture();
        f.request();
        f.advance();
        f.ack("credits", "APPLIED");
        f.ack("point", "APPLIED");
        f.failUpdate = true;

        assertThrows(IllegalStateException.class, f::advance);
        assertEquals("AVERTED", f.state());
        assertNull(f.expedition.getListInfoParam());
        f.reload();
        f.advance();
        assertEquals(1, f.endingCalls);
        assertEquals(1, f.updateCalls);
        assertEquals(2, CareerBoard.table(f.save, "effects").size());
        assertTrue(f.pending().isEmpty());
    }

    @Test
    void uncertainStoryDebitRefundsKnownCreditDebitWithoutMutatingTheRaid() throws Exception {
        var f = new Fixture();
        f.request();
        f.advance();
        f.ack("credits", "APPLIED");
        f.ack("point", "REVIEW");
        f.advance();
        assertEquals("REFUND", f.state());
        var refund = f.transfers.pending(GUEST).get(0);
        assertEquals(PREFIX + "refundCredits", refund.id());
        assertEquals(QUOTE, refund.quantity());
        f.ack("refundCredits", "APPLIED");
        f.reload();
        f.advance();
        assertEquals("REVIEW", f.state());
        assertNull(f.expedition.getOutcome());
        assertEquals(0, f.endingCalls);
        assertEquals(0, f.updateCalls);
        assertTrue(f.pending().isEmpty());
    }

    @Test
    void reloadAfterRecordedNativeOutcomeCompletesOnlyMissingOrganizerAndEndingSteps() throws Exception {
        var f = new Fixture();
        f.request();
        f.advance();
        f.ack("credits", "APPLIED");
        f.ack("point", "APPLIED");
        f.expedition.setOutcome(AVERTED);
        f.setState("AVERTING", f.expedition.getRouteSourceId());
        f.reload();
        assertEquals(ONGOING, f.expedition.getOrganizeStage().getStatus());

        f.advance();
        f.advance();
        assertEquals("AVERTED", f.state());
        assertEquals(FAILURE, f.expedition.getOrganizeStage().getStatus());
        assertEquals(1, f.endingCalls);
        assertEquals(1, f.updateCalls);
        assertEquals(2, CareerBoard.table(f.save, "effects").size());
    }

    @Test
    void legacyApplyingCanResumeOpenNativeRaidButDoesNotAttributeExternalResult() throws Exception {
        var f = new Fixture();
        f.request();
        f.advance();
        f.ack("credits", "APPLIED");
        f.ack("point", "APPLIED");
        f.legacyApplying();
        f.reload();
        f.advance();
        assertEquals("AVERTED", f.state());
        assertEquals(1, f.endingCalls);
        assertEquals(1, f.updateCalls);

        f.legacyApplying();
        f.reload();
        f.advance();
        assertEquals("REVIEW", f.state());
        assertEquals(1, f.endingCalls);
        assertEquals(1, f.updateCalls);
        assertTrue(f.pending().isEmpty());
    }

    @Test
    void aReplacementNativeRouteCannotSpendOrFinalizeTheOriginalRequest() throws Exception {
        var f = new Fixture();
        f.request();
        f.advance();
        f.ack("credits", "APPLIED");
        field(RaidIntel.class, f.expedition, "sid", "different-route");

        f.advance();
        assertEquals("REFUND", f.state());
        assertNull(f.expedition.getOutcome());
        assertEquals(Set.of("point", "refundCredits"), f.pending());
        f.ack("point", "REFUSED");
        f.ack("refundCredits", "APPLIED");
        f.reload();
        f.advance();
        assertEquals("REFUNDED", f.state());
        assertFalse(f.expedition.isEnding());
        assertEquals(0, f.endingCalls);
        assertEquals(0, f.updateCalls);
    }

    private static final class Fixture {
        final Map<String, Object> save = new LinkedHashMap<>();
        final PunitiveExpeditionIntel expedition;
        final SectorAPI sector;
        CareerTransfers transfers;
        CrisisActions actions;
        int endingCalls, updateCalls;
        boolean failEnding, failUpdate;

        Fixture() throws Exception {
            var values = new LinkedHashMap<String, Object>();
            var memory = proxy(MemoryAPI.class, (method, args) -> switch (method) {
                case "get" -> values.get(args[0]);
                case "set" -> { values.put((String) args[0], args[1]); yield null; }
                case "getBoolean" -> Boolean.TRUE.equals(values.get(args[0]));
                default -> throw new AssertionError(method);
            });
            var notifications = proxy(IntelManagerAPI.class, (method, args) -> {
                assertEquals("addIntelToTextPanel", method);
                assertEquals(PunitiveExpeditionIntel.OUTCOME_UPDATE, ((PunitiveExpeditionIntel) args[0]).getListInfoParam());
                updateCalls++;
                if (failUpdate) throw new IllegalStateException("injected exception after notification");
                return null;
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> memory;
                case "getIntelManager" -> notifications;
                default -> throw new AssertionError(method);
            });
            Global.setSector(sector);
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch ((String) args[0]) {
                case "punExMaxConcurrent" -> 2;
                case "punExMinColonySizeForNonTerritorial" -> 4;
                case "punExProbTimeoutPerExpedition" -> 0.95f;
                case "punExTimeoutDays" -> (Integer) args[1] == 0 ? 365f : 1095f;
                default -> throw new AssertionError(method);
            }));
            new PunitiveExpeditionManager();

            var source = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> memory;
                default -> throw new AssertionError(method);
            });
            var faction = proxy(FactionAPI.class, (method, args) -> {
                throw new AssertionError(method);
            });
            // Build actual RC8 objects without starting a campaign or generating markets and fleets.
            var access = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            access.setAccessible(true);
            var allocator = (sun.misc.Unsafe) access.get(null);
            expedition = (PunitiveExpeditionIntel) allocator.allocateInstance(PunitiveExpeditionIntel.class);
            field(RaidIntel.class, expedition, "failStage", -1);
            field(RaidIntel.class, expedition, "stages", new ArrayList<RaidIntel.RaidStage>());
            field(RaidIntel.class, expedition, "faction", faction);
            field(RaidIntel.class, expedition, "sid", "raid_test_bribe");
            expedition.addStage(new PEOrganizeStage(expedition, source, 30f));
            RaidIntel.RaidDelegate delegate = (raid, status) -> {
                endingCalls++;
                expedition.notifyRaidEnded(raid, status);
                if (failEnding) throw new IllegalStateException("injected exception after ending callback");
            };
            field(RaidIntel.class, expedition, "delegate", delegate);
            reload();
        }

        void reload() {
            transfers = new CareerTransfers(save, "native-bribe");
            actions = new CrisisActions(sector, transfers);
        }

        void request() {
            actions.request(GUEST, EVENT, expedition);
            assertEquals("PAY", state());
        }

        void advance() {
            actions.advance(Map.of(EVENT, expedition));
        }

        void ack(String suffix, String status) {
            transfers.acknowledge(GUEST, PREFIX + suffix, status);
        }

        String state() {
            return (String) CoopJson.parseObject(CareerBoard.table(save, "crisis").get(EVENT)).get("state");
        }

        void legacyApplying() {
            setState("APPLYING", null);
        }

        void setState(String state, String route) {
            var row = new LinkedHashMap<String, Object>(Map.of("owner", GUEST, "cost", QUOTE, "state", state));
            if (route != null) row.put("route", route);
            CareerBoard.table(save, "crisis").put(EVENT, CoopNexCommandLedger.json(row));
        }

        Set<String> pending() {
            return transfers.pending(GUEST).stream().map(effect -> effect.id().substring(PREFIX.length()))
                    .collect(Collectors.toUnmodifiableSet());
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> implementation) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (instance, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(instance);
                    case "equals" -> instance == args[0];
                    default -> implementation.apply(method.getName(), args);
                }));
    }

    private static void field(Class<?> type, Object object, String name, Object value) throws Exception {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }
}
