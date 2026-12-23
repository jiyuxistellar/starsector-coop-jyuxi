package coop.career;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.MissionCompletionRep;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.intel.AnalyzeEntityMissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel;
import com.fs.starfarer.api.ui.IntelUIAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class NativeSensorTaskTest {
    @Test
    void acceptanceAndLaterNativeAbandonKeepOnlyTheActualCampaignOwner() {
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        try {
            var f = new NativePosting();
            Global.setSector(f.sector);
            Global.setSettings(ApiProxies.whiteSettings());
            var task = new AnalyzeEntityMissionIntel(f.site);
            var career = f.career();
            career.scan();
            assertTrue(career.cards("host").isEmpty(), "The original Intel is still queued");
            task.setPlayerVisibleTimestamp(1000L);
            career.scan();
            var posted = career.cards("host").get(0);
            assertEquals("可接取", posted.state());
            assertEquals("", posted.owner());
            assertEquals(List.of(NativeSensorTask.ACCEPT), posted.choices().stream().map(CareerBoard.Choice::id).toList());
            assertTrue(career.cards("guest").get(0).choices().isEmpty());

            CareerBoard.table(f.save, "owners").put(posted.id(), "old-generic-claim");
            var board = new CareerBoard(f.save, new CareerBoard.Actions() {
                @Override public List<CareerBoard.Card> view(String player) { return career.cards(player); }
                @Override public String execute(String player, CareerBoard.Card card, String choice) {
                    return career.execute(player, card, choice);
                }
            });
            assertEquals("可用操作已变化，请刷新",
                    board.apply("guest", "forge", posted.id(), posted.revision(), NativeSensorTask.ACCEPT));
            assertTrue(task.isPosted());
            f.clickable = false;
            assertEquals("原生传感器分析委托不可接取", career.execute("host", posted, NativeSensorTask.ACCEPT));
            assertTrue(task.isPosted());
            f.clickable = true;
            assertEquals("原生传感器分析委托已接取",
                    board.apply("host", "accept", posted.id(), posted.revision(), NativeSensorTask.ACCEPT));
            assertTrue(task.isAccepted());
            assertTrue(task.isImportant());
            assertSame(task, f.targetMemory.get("$aem_eventRef"));
            assertTrue(f.targetMemory.getBoolean("$aem_target"));

            career.scan();
            assertEquals("host", career.cards("guest").get(0).owner());
            assertEquals("进行中", career.cards("guest").get(0).state());
            assertEquals(List.of("SENSOR_OFFER_HANDOFF"), career.cards("host").get(0).choices().stream()
                    .map(CareerBoard.Choice::id).toList());
            assertEquals("可用操作已变化，请刷新",
                    board.apply("host", "stale", posted.id(), posted.revision(), NativeSensorTask.ACCEPT));

            task.buttonPressConfirmed(BaseMissionIntel.BUTTON_ABANDON, proxy(IntelUIAPI.class, (method, args) -> null));
            assertTrue(task.isAbandoned());
            assertFalse(f.targetMemory.contains("$aem_eventRef"));
            var afterLoad = f.career();
            afterLoad.scan();
            assertEquals("已取消", afterLoad.cards("guest").get(0).state());
            assertEquals("host", afterLoad.cards("guest").get(0).owner());
            assertTrue(afterLoad.cards("guest").get(0).choices().isEmpty());
        } finally {
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }

    @Test
    void nativeCompletionRetainsItsRealPaymentAndOwner() {
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        try {
            var f = new NativePosting();
            Global.setSector(f.sector);
            Global.setSettings(ApiProxies.whiteSettings());
            var task = new AnalyzeEntityMissionIntel(f.site);
            task.setPlayerVisibleTimestamp(1000L);
            task.buttonPressConfirmed(BaseMissionIntel.BUTTON_ACCEPT, proxy(IntelUIAPI.class, (method, args) -> null));
            var career = f.career();
            career.scan();
            assertEquals("host", career.cards("guest").get(0).owner());
            var text = proxy(TextPanelAPI.class, (method, args) -> null);
            var nativeDialog = proxy(InteractionDialogAPI.class, (method, args) ->
                    method.equals("getTextPanel") ? text : null);
            assertTrue(task.callEvent("aem_runSensorPackageOptionSel", nativeDialog, Misc.tokenize("runPackage"), Map.of()));
            assertEquals(20000f, f.credits.get());
            assertFalse(f.targetMemory.contains("$aem_eventRef"));
            career.scan();
            assertEquals("完成", career.cards("guest").get(0).state());
            assertEquals("host", career.cards("guest").get(0).owner());
            assertTrue(career.cards("guest").get(0).choices().isEmpty());
        } finally {
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }

    @Test
    void oneGuestTakesTheSameContractAndReceivesStockPaymentAcrossIndependentSaves() {
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        try {
            var original = new NativePosting();
            Global.setSector(original.sector);
            Global.setSettings(ApiProxies.whiteSettings());
            var task = new AnalyzeEntityMissionIntel(original.site);
            task.setPlayerVisibleTimestamp(1000L);
            task.buttonPressConfirmed(BaseMissionIntel.BUTTON_ACCEPT, proxy(IntelUIAPI.class, (name, args) -> null));
            var career = original.career();
            career.scan();
            String id = career.cards("host").get(0).id();
            var hostTransfers = new CareerTransfers(original.save, "host");
            var authority = new NativeSensorTask(original.sector, "host", hostTransfers);
            assertEquals("host", authority.observe(task, id));
            float deadline = task.getDuration();
            assertEquals("已登记原生委托操作", authority.execute(task, id, "host", original.fleet, "SENSOR_OFFER_HANDOFF"));
            assertEquals("已登记原生委托操作", authority.execute(task, id, "guest-a", original.fleet, "SENSOR_TAKE_HANDOFF"));
            assertTrue(authority.choices(task, id, "guest-b", original.fleet).isEmpty());
            assertEquals("委托归属、期限或目标条件已变化",
                    authority.execute(task, id, "guest-b", original.fleet, "SENSOR_TAKE_HANDOFF"));
            assertEquals("guest-a", authority.observe(task, id));
            assertTrue(NativeSensorTask.blocksStock(original.sector, original.site));

            var restored = new NativeSensorTask(original.sector, "host", hostTransfers);
            task.setElapsedDays(deadline);
            assertEquals("委托归属、期限或目标条件已变化",
                    restored.execute(task, id, "guest-a", original.fleet, "SENSOR_RUN_PACKAGE"));
            task.setElapsedDays(deadline - 0.25f);
            original.interruptTargetCleanup = true;
            assertThrows(IllegalStateException.class,
                    () -> restored.execute(task, id, "guest-a", original.fleet, "SENSOR_RUN_PACKAGE"));
            assertTrue(task.isCompleted());
            assertSame(task, original.targetMemory.get("$aem_eventRef"));
            assertTrue(hostTransfers.pending("guest-a").isEmpty());
            assertTrue(NativeSensorTask.routedPayout(original.sector, task));
            new NativeSensorTask(original.sector, "host", hostTransfers).advance(task, id);
            assertTrue(task.isCompleted() && task.isEnding());
            assertEquals(20000, task.getMissionResult().payment);
            assertFalse(original.targetMemory.contains("$aem_eventRef"));
            assertEquals(0f, original.credits.get());
            assertEquals(0, original.reputationAwards);
            assertTrue(NativeSensorTask.routedPayout(original.sector, task));
            assertEquals(2, hostTransfers.pending("guest-a").size());
            assertTrue(hostTransfers.pending("host").isEmpty());
            assertTrue(hostTransfers.pending("guest-b").isEmpty());

            var recipient = new NativePosting();
            Global.setSector(recipient.sector);
            for (var effect : hostTransfers.pending("guest-a")) {
                assertEquals("REFUSED", new CareerTransfers(recipient.save, "guest").apply("guest-b", effect, recipient.fleet));
                assertEquals("APPLIED", new CareerTransfers(recipient.save, "guest").apply("guest-a", effect, recipient.fleet));
                assertEquals("APPLIED", new CareerTransfers(recipient.save, "guest").apply("guest-a", effect, recipient.fleet));
                hostTransfers.acknowledge("guest-a", effect.id(), "APPLIED");
            }
            assertEquals(20000f, recipient.credits.get());
            assertEquals(1, recipient.reputationAwards);
            assertTrue(hostTransfers.pending("guest-a").isEmpty());
            Global.setSector(original.sector);
            var rejoined = original.career();
            rejoined.scan();
            var archived = rejoined.cards("guest-a").get(0);
            assertEquals(id, archived.id());
            assertEquals("guest-a", archived.owner());
            assertEquals("完成", archived.state());
            assertTrue(archived.detail().contains("报酬已经到账"));
            original.save.remove(NativeCareerMissions.REFERENCES);
            assertTrue(NativeSensorTask.routedPayout(original.sector, task));
        } finally {
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }

    @Test void aGuestAcceptsTheOriginalPostingAndCanOnlyCompleteItsOwnExactTarget() {
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        try {
            var host = new NativePosting();
            Global.setSector(host.sector);
            Global.setSettings(ApiProxies.whiteSettings());
            var first = new AnalyzeEntityMissionIntel(host.site);
            var other = new AnalyzeEntityMissionIntel(host.otherSite);
            first.setPlayerVisibleTimestamp(1000L);
            other.setPlayerVisibleTimestamp(1000L);
            CoopGuestMirrorHandle.publish("A", host.fleetAt(host.otherSite));
            CoopGuestMirrorHandle.publish("B", host.fleetAt(host.site));
            var original = host.career();
            original.scan();
            String id = NativeCareerMissions.savedIdentity(host.sector, first);
            String otherId = NativeCareerMissions.savedIdentity(host.sector, other);
            assertNotEquals(id, otherId);
            var board = board(host, original);
            var a = card(original, "A", id);
            var b = card(original, "B", id);
            assertEquals(List.of(NativeSensorTask.ACCEPT), a.choices().stream().map(CareerBoard.Choice::id).toList());
            assertEquals("原生传感器分析委托已接取", board.apply("A", "a-accept", id, a.revision(), NativeSensorTask.ACCEPT));
            assertTrue(board.apply("B", "b-stale", id, b.revision(), NativeSensorTask.ACCEPT).contains("变化"));
            assertTrue(first.isAccepted());
            assertSame(first, host.targetMemory.get("$aem_eventRef"));
            assertTrue(NativeSensorTask.blocksStock(host.sector, host.site));
            assertFalse(NativeSensorTask.blocksStock(host.sector, host.otherSite));
            assertTrue(card(original, "A", id).choices().isEmpty());
            assertTrue(card(original, "B", id).choices().isEmpty());

            var oldFleet = CoopGuestMirrorHandle.current("A");
            CoopGuestMirrorHandle.clearIfSame("A", oldFleet);
            var recovered = host.career();
            recovered.scan();
            assertEquals("A", card(recovered, "A", id).owner());
            assertTrue(card(recovered, "A", id).choices().isEmpty());
            CoopGuestMirrorHandle.publish("A", host.fleetAt(host.site));
            var scan = card(recovered, "A", id);
            var reopened = board(host, recovered);
            assertEquals("已登记原生委托操作", reopened.apply("A", "a-run", id, scan.revision(), "SENSOR_RUN_PACKAGE"));
            assertEquals("已登记原生委托操作", reopened.apply("A", "a-run", id, scan.revision(), "SENSOR_RUN_PACKAGE"));
            assertTrue(first.isCompleted());
            assertTrue(other.isPosted());
            assertFalse(host.targetMemory.contains("$aem_eventRef"));
            assertEquals(0f, host.credits.get());
            assertEquals(0, host.reputationAwards);

            var transfers = new CareerTransfers(host.save, "host");
            assertEquals(2, transfers.pending("A").size());
            assertTrue(transfers.pending("B").isEmpty());
            var guestSave = new NativePosting();
            Global.setSector(guestSave.sector);
            for (var effect : transfers.pending("A")) {
                assertEquals("REFUSED", new CareerTransfers(guestSave.save, "guest").apply("B", effect, guestSave.fleet));
                assertEquals("APPLIED", new CareerTransfers(guestSave.save, "guest").apply("A", effect, guestSave.fleet));
                assertEquals("APPLIED", new CareerTransfers(guestSave.save, "guest").apply("A", effect, guestSave.fleet));
                transfers.acknowledge("A", effect.id(), "APPLIED");
            }
            assertEquals(first.getMissionResult().payment, guestSave.credits.get());
            assertEquals(RepRewards.HIGH, guestSave.standing, .00001f);
            assertEquals(1, guestSave.reputationAwards);
            assertEquals(0, host.reputationAwards);

            Global.setSector(host.sector);
            recovered.scan();
            CoopGuestMirrorHandle.publish("B", host.fleetAt(host.otherSite));
            var expiry = card(recovered, "B", otherId);
            float deadline = other.getDuration();
            assertEquals("原生传感器分析委托已接取", reopened.apply("B", "b-accept", otherId, expiry.revision(), NativeSensorTask.ACCEPT));
            var staleScan = card(recovered, "B", otherId);
            other.setElapsedDays(deadline);
            other.advanceImpl(0f);
            assertTrue(other.isAccepted());
            recovered.scan();
            assertTrue(other.isFailed());
            assertTrue(reopened.apply("B", "b-expired", otherId, staleScan.revision(), "SENSOR_RUN_PACKAGE").contains("变化"));
            assertEquals(0, host.reputationAwards);
            assertEquals(1, transfers.pending("B").size());
            var penalty = transfers.pending("B").get(0);
            assertEquals(NativeSensorTask.REPUTATION, penalty.kind());
            assertTrue(penalty.id().endsWith(".timeout"));
            var expiredSave = new NativePosting();
            Global.setSector(expiredSave.sector);
            assertEquals("REFUSED", new CareerTransfers(expiredSave.save, "guest").apply("A", penalty, expiredSave.fleet));
            assertEquals("APPLIED", new CareerTransfers(expiredSave.save, "guest").apply("B", penalty, expiredSave.fleet));
            assertEquals("APPLIED", new CareerTransfers(expiredSave.save, "guest").apply("B", penalty, expiredSave.fleet));
            assertEquals(-RepRewards.TINY, expiredSave.standing, .00001f);
            assertEquals(1, expiredSave.reputationAwards);
            assertEquals(0f, expiredSave.credits.get());
            Global.setSector(host.sector);
            assertEquals("B", card(recovered, "B", otherId).owner());
            assertEquals("完成", card(recovered, "A", id).state());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }

    private static CareerBoard.Card card(NativeCareerMissions career, String actor, String id) {
        return career.cards(actor).stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
    }

    private static CareerBoard board(NativePosting host, NativeCareerMissions career) {
        return new CareerBoard(host.save, new CareerBoard.Actions() {
            @Override public List<CareerBoard.Card> view(String player) { return career.cards(player); }
            @Override public String execute(String player, CareerBoard.Card card, String choice) {
                return career.execute(player, card, choice);
            }
        });
    }

    private static final class NativePosting {
        final Map<String, Object> save = new HashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI global = ApiProxies.memory(new HashMap<>());
        boolean interruptTargetCleanup;
        final com.fs.starfarer.api.campaign.rules.MemoryAPI targetMemory = ApiProxies.memory(new HashMap<>() {
            @Override public Object remove(Object key) {
                if (interruptTargetCleanup && "$aem_eventRef".equals(key)) {
                    interruptTargetCleanup = false;
                    throw new IllegalStateException("Interrupted before native target cleanup");
                }
                return super.remove(key);
            }
        });
        final MutableValue credits = new MutableValue(0f);
        final LocationAPI location = proxy(LocationAPI.class, (name, args) ->
                name.equals("getFleets") ? List.of() : null);
        final FleetDataAPI fleetData = proxy(FleetDataAPI.class, (name, args) -> null);
        final CargoAPI cargo = proxy(CargoAPI.class, (method, args) -> method.equals("getCredits") ? credits : null);
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getCargo" -> cargo;
            case "getFleetData" -> fleetData;
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(1000f, 500f);
            case "isAlive" -> true;
            default -> null;
        });
        int reputationAwards;
        float standing;
        boolean clickable = true;
        final SectorEntityToken site = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
            case "getName" -> "Survey array";
            case "getId" -> "native-target";
            case "getLocationInHyperspace" -> new Vector2f(1000f, 500f);
            case "getLocation" -> new Vector2f(1000f, 500f);
            case "getContainingLocation" -> location;
            case "getMemoryWithoutUpdate" -> targetMemory;
            case "isAlive" -> true;
            case "hasTag" -> !clickable && Tags.NON_CLICKABLE.equals(args[0]);
            default -> null;
        });
        final com.fs.starfarer.api.campaign.rules.MemoryAPI otherMemory = ApiProxies.memory(new HashMap<>());
        final SectorEntityToken otherSite = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
            case "getName" -> "Survey array";
            case "getId" -> "other-native-target";
            case "getLocation", "getLocationInHyperspace" -> new Vector2f(5000f, 500f);
            case "getContainingLocation" -> location;
            case "getMemoryWithoutUpdate" -> otherMemory;
            case "isAlive" -> true;
            default -> null;
        });
        final FactionAPI player = proxy(FactionAPI.class, (name, args) -> "getRelationship".equals(name) ? standing : null);
        final FactionAPI faction = proxy(FactionAPI.class, (method, args) -> switch (method) {
            case "getId", "getDisplayName" -> "independent";
            default -> null;
        });
        final MarketAPI market = proxy(MarketAPI.class, (method, args) -> switch (method) {
            case "getFaction" -> faction;
            case "getName" -> "Native contractor";
            case "getSize" -> 4;
            case "getPrimaryEntity" -> site;
            default -> null;
        });
        final EconomyAPI economy = proxy(EconomyAPI.class, (method, args) ->
                method.equals("getMarketsCopy") ? List.of(market) : null);
        final IntelManagerAPI manager = proxy(IntelManagerAPI.class, (method, args) -> switch (method) {
            case "queueIntel" -> {
                intel.add((IntelInfoPlugin) args[0]);
                yield null;
            }
            case "getIntel" -> List.copyOf(intel);
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate" -> global;
            case "getEconomy" -> economy;
            case "getFaction" -> faction;
            case "getPlayerFaction" -> player;
            case "getEntityById" -> "native-target".equals(args[0]) ? site : "other-native-target".equals(args[0]) ? otherSite : null;
            case "getIntelManager" -> manager;
            case "getPlayerFleet" -> fleet;
            case "getClock" -> proxy(CampaignClockAPI.class, (access, input) -> "convertToDays".equals(access) ? input[0] : null);
            case "adjustPlayerReputation" -> {
                var reason = ((RepActionEnvelope) args[0]).param;
                float adjustment = reason instanceof CustomRepImpact custom ? custom.delta : ((MissionCompletionRep) reason).successDelta;
                standing += adjustment;
                reputationAwards++;
                yield new ReputationAdjustmentResult(adjustment);
            }
            default -> null;
        });

        CampaignFleetAPI fleetAt(SectorEntityToken target) {
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "isAlive" -> true;
                case "getLocation" -> target.getLocation();
                case "getContainingLocation" -> location;
                default -> null;
            });
        }

        NativeCareerMissions career() {
            var transfers = new CareerTransfers(save, "host");
            var personal = new CareerEntitlements(save, transfers, new NativeJanusConclusion(sector));
            return new NativeCareerMissions(sector, "host", player -> true, () -> 1000L, () -> 1000L,
                    transfers, personal, (player, place) -> false);
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            Object value = values.apply(method.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}
