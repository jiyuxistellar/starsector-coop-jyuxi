package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.GenericMissionManager;
import com.fs.starfarer.api.impl.campaign.intel.ProcurementMissionIntel;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerLegacyProcurementTest {
    enum Delivery { NORMAL, DEADLINE_BEFORE_DEBIT, DEADLINE_AFTER_DEBIT, REPLACED_MARKET, REMOVED_BUYER }

    private final SectorAPI previousSector = Global.getSector();
    private final SettingsAPI previousSettings = Global.getSettings();
    private final FactoryAPI previousFactory = Global.getFactory();

    @BeforeEach void configure() {
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(ApiProxies.whiteSettings());
    }

    @AfterEach void restore() {
        CoopGuestMirrorHandle.clearIfSame("A", CoopGuestMirrorHandle.current("A"));
        Global.setSector(previousSector);
        Global.setFactory(previousFactory);
        Global.setSettings(previousSettings);
    }

    @ParameterizedTest @EnumSource(Delivery.class)
    void originalRelayContractHonorsItsDeadlineAndRefundsCargoIfTheDeliveryCannotCommit(Delivery outcome) throws Exception {
        var room = new Room();
        CoopGuestMirrorHandle.publish("A", room.fleet);
        var controller = room.adapter();
        var offer = controller.cards("A").get(0);
        var competingOffer = controller.cards("B").get(0);
        assertEquals("本人已接取旧式采购委托", controller.execute("A", offer, "take"));
        assertNotEquals("本人已接取旧式采购委托", controller.execute("B", competingOffer, "take"));
        assertTrue(controller.cards("B").isEmpty());
        assertTrue(controller.locked(room.mission));
        assertEquals(BaseMissionIntel.MissionState.ACCEPTED, room.mission.getMissionState());
        assertSame(room.mission, room.contactMemory.get("$mpm_eventRef"));

        controller = room.adapter();
        room.dock = "other";
        assertTrue(controller.cards("A").get(0).choices().isEmpty());
        room.dock = "relay-market";
        var order = controller.cards("A").get(0);
        assertTrue(order.choices().stream().anyMatch(choice -> "deliver".equals(choice.id())));
        assertNotEquals("正在核对本人的采购货物", controller.execute("B", order, "deliver"));

        if (outcome == Delivery.DEADLINE_BEFORE_DEBIT) {
            room.mission.setElapsedDays(15f);
            assertTrue(controller.cards("A").get(0).choices().isEmpty());
            assertNotEquals("正在核对本人的采购货物", controller.execute("A", order, "deliver"));
            controller.advance();
        } else {
            assertEquals("正在核对本人的采购货物", controller.execute("A", order, "deliver"));
            var debit = room.effect(NativeProcurementHandoff.DEBIT, -10);
            assertEquals("REFUSED", room.transfers.apply("B", debit, room.fleet));
            room.dock = "other";
            assertEquals("REFUSED", room.transfers.apply("A", debit, room.fleet));
            room.dock = "relay-market";
            assertEquals("APPLIED", room.transfers.apply("A", debit, room.fleet));
            assertEquals("APPLIED", room.transfers.apply("A", debit, room.fleet));
            assertEquals(4, room.supplies.get());
            if (outcome == Delivery.DEADLINE_AFTER_DEBIT) room.mission.setElapsedDays(15f);
            if (outcome == Delivery.REPLACED_MARKET)
                room.registered.set(proxy(MarketAPI.class, (method, args) -> "getId".equals(method) ? "relay-market" : null));
            if (outcome == Delivery.REMOVED_BUYER) room.buyerPresent.set(false);
            room.transfers.acknowledge("A", debit.id(), "APPLIED");
            controller = room.adapter();
            controller.advance();
            if (outcome == Delivery.NORMAL) {
                var pay = room.effect("CREDITS", 300);
                assertEquals("APPLIED", room.transfers.apply("A", pay, room.fleet));
                assertEquals("APPLIED", room.transfers.apply("A", pay, room.fleet));
                assertEquals(300f, room.credits.get());
                controller.advance();
                assertEquals(2, room.nativeSubmarketReads.get()); // The stock code checks two submarket lists for an eligible market.
            } else {
                var refund = room.effect("COMMODITY", 10);
                assertTrue(controller.cards("A").get(0).choices().isEmpty());
                controller.advance();
                assertFalse(room.mission.isEnding());
                assertEquals("APPLIED", room.transfers.apply("A", refund, room.fleet));
                assertEquals("APPLIED", room.transfers.apply("A", refund, room.fleet));
                room.transfers.acknowledge("B", refund.id(), "APPLIED");
                controller.advance();
                assertFalse(room.mission.isEnding());
                room.transfers.acknowledge("A", refund.id(), "APPLIED");
                controller.advance();
                assertEquals(14, room.supplies.get());
            }
        }
        assertTrue(room.adapter().cards("A").isEmpty());
        assertTrue(room.transfers.pending("B").isEmpty());
        assertEquals(outcome == Delivery.NORMAL ? BaseMissionIntel.MissionState.COMPLETED : BaseMissionIntel.MissionState.FAILED,
                room.mission.getMissionState());
        assertEquals(outcome == Delivery.REPLACED_MARKET || outcome == Delivery.REMOVED_BUYER ? 0 : 2, room.transfers.pending("A").stream()
                .filter(effect -> CareerLegacyProcurement.REP.equals(effect.kind())).count());
        if (outcome != Delivery.NORMAL) {
            assertEquals(0, room.nativeSubmarketReads.get());
            assertEquals(0f, room.credits.get());
        }
    }

    @Test void insufficientCargoKeepsTheOriginalContractAndCanBeDeliveredAfterReload() throws Exception {
        var room = new Room();
        CoopGuestMirrorHandle.publish("A", room.fleet);
        var controller = room.adapter();
        assertEquals("本人已接取旧式采购委托", controller.execute("A", controller.cards("A").get(0), "take"));
        var order = controller.cards("A").get(0);
        assertEquals("正在核对本人的采购货物", controller.execute("A", order, "deliver"));
        var firstDebit = room.effect(NativeProcurementHandoff.DEBIT, -10);
        room.supplies.set(9);
        assertEquals("REFUSED", room.transfers.apply("A", firstDebit, room.fleet));
        room.transfers.acknowledge("A", firstDebit.id(), "REFUSED");

        controller = room.adapter();
        controller.advance();
        assertEquals(9, room.supplies.get());
        assertEquals(0f, room.credits.get());
        assertTrue(room.transfers.pending("B").isEmpty());
        assertTrue(controller.cards("A").get(0).choices().stream().anyMatch(choice -> "deliver".equals(choice.id())));

        room.supplies.incrementAndGet();
        assertEquals("正在核对本人的采购货物", controller.execute("A", controller.cards("A").get(0), "deliver"));
        var secondDebit = room.effect(NativeProcurementHandoff.DEBIT, -10);
        assertNotEquals(firstDebit.id(), secondDebit.id());
        assertEquals("APPLIED", room.transfers.apply("A", secondDebit, room.fleet));
        room.transfers.acknowledge("A", secondDebit.id(), "APPLIED");
        controller.advance();
        var reward = room.effect("CREDITS", 300);
        assertEquals("APPLIED", room.transfers.apply("A", reward, room.fleet));
        assertEquals(0, room.supplies.get());
        assertEquals(300f, room.credits.get());
    }

    private static final class Room {
        final Map<String, Object> save = new HashMap<>();
        final CareerTransfers transfers = new CareerTransfers(save, "H");
        final AtomicInteger supplies = new AtomicInteger(14), nativeSubmarketReads = new AtomicInteger();
        final AtomicBoolean buyerPresent = new AtomicBoolean(true);
        final MutableValue credits = new MutableValue();
        final AtomicReference<MarketAPI> registered = new AtomicReference<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI contactMemory = ApiProxies.memory(new HashMap<>());
        final ProcurementMissionIntel mission;
        final CampaignFleetAPI fleet;
        final SectorAPI sector;
        String dock = "relay-market";

        Room() throws Exception {
            var world = ApiProxies.memory(new HashMap<>());
            var portFlags = ApiProxies.memory(new HashMap<>(Map.of("$tradeMode","OPEN")));
            var location = proxy(LocationAPI.class, (method, args) -> null);
            var faction = proxy(FactionAPI.class, (method, args) -> "getId".equals(method) ? "independent" : null);
            var site = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getId" -> "relay-planet";
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "getMarket" -> registered.get();
                case "getMemoryWithoutUpdate" -> portFlags;
                default -> null;
            });
            var contact = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> "relay-contact";
                case "getName" -> new FullName("Native", "Buyer", FullName.Gender.FEMALE);
                case "getNameString" -> "Native Buyer";
                case "getGender" -> FullName.Gender.FEMALE;
                case "getFaction" -> faction;
                case "getMemoryWithoutUpdate" -> contactMemory;
                default -> null;
            });
            var entry = proxy(CommDirectoryEntryAPI.class, (method, args) -> "getEntryData".equals(method) ? contact : null);
            var directory = proxy(CommDirectoryAPI.class, (method, args) ->
                    buyerPresent.get() && "getEntryForPerson".equals(method) ? entry : null);
            var market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> "relay-market";
                case "getName" -> "Relay Market";
                case "getFaction" -> faction;
                case "getCommDirectory" -> directory;
                case "getPrimaryEntity" -> site;
                case "isInEconomy" -> true;
                case "getSubmarketsCopy" -> { nativeSubmarketReads.incrementAndGet(); yield List.of(); }
                default -> null;
            });
            registered.set(market);
            var goods = proxy(CommodityOnMarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> "supplies";
                case "getMarket" -> market;
                case "getCommodity" -> proxy(CommoditySpecAPI.class, (name, values) -> "getName".equals(name) ? "Supplies" : null);
                default -> null;
            });
            var cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
                case "getCredits" -> credits;
                case "getCommodityQuantity" -> (float) supplies.get();
                case "removeCommodity" -> { supplies.addAndGet(-((Number) args[1]).intValue()); yield null; }
                case "addCommodity" -> { supplies.addAndGet(((Number) args[1]).intValue()); yield null; }
                default -> null;
            });
            fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getCargo" -> cargo;
                case "getFleetData" -> proxy(FleetDataAPI.class, (name, values) -> null);
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> true;
                default -> null;
            });
            var unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            unsafe.setAccessible(true);
            mission = (ProcurementMissionIntel) ((sun.misc.Unsafe) unsafe.get(null)).allocateInstance(ProcurementMissionIntel.class);
            NativeContactProductionLifecycleTest.field(ProcurementMissionIntel.class, mission, "market", market);
            NativeContactProductionLifecycleTest.field(ProcurementMissionIntel.class, mission, "contact", contact);
            NativeContactProductionLifecycleTest.field(ProcurementMissionIntel.class, mission, "commodity", goods);
            NativeContactProductionLifecycleTest.field(ProcurementMissionIntel.class, mission, "quantity", 10f);
            NativeContactProductionLifecycleTest.field(ProcurementMissionIntel.class, mission, "baseReward", 300f);
            mission.setDuration(15f);
            mission.setPlayerVisibleTimestamp(101L);
            mission.setMissionState(BaseMissionIntel.MissionState.POSTED);
            var intel = proxy(IntelManagerAPI.class, (method, args) -> "getIntel".equals(method) ? List.of(mission) : null);
            var people = proxy(ImportantPeopleAPI.class, (method, args) -> null);
            var economy = proxy(EconomyAPI.class, (method, args) -> "getMarket".equals(method) ? registered.get() : null);
            var clock = proxy(CampaignClockAPI.class, (method, args) -> "convertToDays".equals(method) ? args[0] : null);
            var plugin = java.lang.reflect.Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{com.fs.starfarer.api.campaign.InteractionDialogPlugin.class,RuleBasedDialog.class},
                    (instance,method,args) -> null);
            var dialog = proxy(com.fs.starfarer.api.campaign.InteractionDialogAPI.class,(method,args) -> switch (method) {
                case "getPlugin" -> plugin;
                case "getInteractionTarget" -> site;
                default -> null;
            });
            var ui = proxy(com.fs.starfarer.api.campaign.CampaignUIAPI.class, (method,args) ->
                    "getCurrentInteractionDialog".equals(method) && "relay-market".equals(dock) ? dialog : null);
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> world;
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                case "getScripts" -> List.of();
                case "getPlayerFleet" -> fleet;
                case "getImportantPeople" -> people;
                case "getIntelManager" -> intel;
                case "getClock" -> clock;
                case "getCampaignUI" -> ui;
                default -> null;
            });
            Global.setSector(sector);
            new GenericMissionManager().getActive().add(mission);
        }

        CareerLegacyProcurement adapter() {
            return new CareerLegacyProcurement(sector, "H", transfers, (actor, market) -> "A".equals(actor) && dock.equals(market));
        }

        CareerTransfers.Effect effect(String kind, int quantity) {
            return transfers.pending("A").stream().filter(effect -> kind.equals(effect.kind()) && effect.quantity() == quantity)
                    .findFirst().orElseThrow();
        }
    }
}
