package coop.career;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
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
import com.fs.starfarer.api.impl.campaign.intel.AnalyzeEntityMissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel;
import com.fs.starfarer.api.ui.IntelUIAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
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
            assertEquals("已登记原生委托操作", authority.execute(task, id, "host", original.fleet, "SENSOR_OFFER_HANDOFF"));
            assertEquals("已登记原生委托操作", authority.execute(task, id, "guest-a", original.fleet, "SENSOR_TAKE_HANDOFF"));
            assertTrue(authority.choices(task, id, "guest-b", original.fleet).isEmpty());
            assertEquals("委托归属、期限或目标条件已变化",
                    authority.execute(task, id, "guest-b", original.fleet, "SENSOR_TAKE_HANDOFF"));
            assertEquals("guest-a", authority.observe(task, id));
            assertTrue(NativeSensorTask.blocksStock(original.sector, original.site));

            var restored = new NativeSensorTask(original.sector, "host", hostTransfers);
            task.setElapsedDays(task.getDuration());
            assertEquals("委托归属、期限或目标条件已变化",
                    restored.execute(task, id, "guest-a", original.fleet, "SENSOR_RUN_PACKAGE"));
            task.setElapsedDays(task.getDuration() - 0.25f);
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
            case "getEntityById" -> "native-target".equals(args[0]) ? site : null;
            case "getIntelManager" -> manager;
            case "getPlayerFleet" -> fleet;
            case "adjustPlayerReputation" -> { reputationAwards++; yield new ReputationAdjustmentResult(0.1f); }
            default -> null;
        });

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
