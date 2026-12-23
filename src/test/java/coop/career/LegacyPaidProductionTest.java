package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.intel.misc.ProductionReportIntel.ProductionData;
import com.fs.starfarer.api.impl.campaign.missions.CustomProductionContract;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import coop.career.fixtures.CareerEngineFixture;
import coop.rewards.CoopSharedRewardService;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static coop.career.NativeContactProductionLifecycleTest.field;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class LegacyPaidProductionTest {
    @Test
    void everyGuestCanReceiveTheOriginalPaidOrderAndASecondGuestCannotClaim() throws Exception {
        for (var guest : List.of("A", "B", "C")) settle(CustomProductionContract::new, "cpc", guest);
    }

    static void settle(Supplier<CustomProductionContract> create, String type, String guest) throws Exception {
        var sector = Global.getSector();
        var previous = Global.getSettings();
        var factory = Global.getFactory();
        Global.setSettings(ApiProxies.whiteSettings());
        Global.setFactory(CareerEngineFixture.factory());
        try {
            var mission = create.get();
            var test = new Fixture(mission, type);
            var card = test.offer();
            var choice = card.choices().stream().filter(it -> it.label().endsWith(" " + guest)).findFirst().orElseThrow();
            assertTrue(test.feature.cards(guest, Map.of(test.id, mission)).isEmpty());
            assertEquals("原订单不可转交", test.feature.execute(guest, card, choice.id(), Map.of(test.id, mission)));
            assertTrue(test.feature.execute("H", card, choice.id(), Map.of(test.id, mission)).contains("已转交"));
            assertTrue(test.data().data.isEmpty());
            test.feature.advance();
            assertTrue(test.transfers.pending(guest).isEmpty());
            test.complete();
            assertTrue(test.hostDeposits.isEmpty());
            test.feature = test.reopen();
            test.feature.advance();
            var manifest = test.transfers.pending(guest);
            assertEquals(4, manifest.size());
            assertEquals(Set.of("WEAPON", "FIGHTER", "SHIP", ContactProduction.STORAGE),
                    Set.copyOf(manifest.stream().map(CareerTransfers.Effect::kind).toList()));
            var hull=manifest.stream().filter(it->it.kind().equals("SHIP")).findFirst().orElseThrow();
            assertEquals(test.ship.getId(),hull.item());
            assertEquals(CoopSharedRewardService.encodeCareerShip(test.ship),hull.payload());
            var weapons = item(manifest, "WEAPON");
            var fighters = item(manifest, "FIGHTER");
            var unlock = item(manifest, ContactProduction.STORAGE);
            assertEquals("port", unlock.item());
            var recipient = new CareerAssetCheckpointTest.Assets(guest, 1_000);
            var rival = new CareerAssetCheckpointTest.Assets(guest.equals("A") ? "B" : "A", 1_000);
            for (String seat : List.of("H", "A", "B", "C")) {
                if (seat.equals(guest)) continue;
                assertTrue(test.transfers.pending(seat).isEmpty());
                test.transfers.acknowledge(seat, manifest.get(0).id(), "APPLIED");
            }
            assertEquals(4, test.transfers.pending(guest).size());
            assertEquals("REFUSED", rival.transfers.apply(rival.owner, weapons, rival.fleet));
            assertEquals("APPLIED", recipient.transfers.apply(guest, weapons, recipient.fleet));
            assertEquals(3, recipient.cargo.getNumWeapons("lightmg"));
            test.feature = test.reopen();
            test.feature.advance();
            assertEquals(manifest, test.transfers.pending(guest));
            var rejoined = new CareerTransfers(recipient.save, "local");
            test.transfers.acknowledge(guest, weapons.id(), rejoined.apply(guest, weapons, recipient.fleet));
            assertEquals(3, recipient.cargo.getNumWeapons("lightmg"));
            assertEquals(3, test.transfers.pending(guest).size());

            assertEquals("APPLIED", rejoined.apply(guest, fighters, recipient.fleet));
            assertEquals("APPLIED", rejoined.apply(guest, fighters, recipient.fleet));
            assertEquals(2, recipient.cargo.getNumFighters("talon_wing"));
            assertTrue(rival.equipment.isEmpty());
            CareerBarMarketOffersTest.verifyShipDelivery(test.ship, hull, recipient, rival);
            NativeContactProductionLifecycleTest.verifyLocalStorage(test.sector, recipient, unlock, "port");
            for (var effect : List.of(fighters, hull, unlock)) test.transfers.acknowledge(guest, effect.id(), "APPLIED");
            test.feature.advance();
            assertEquals("本人已收齐", test.feature.cards(guest, Map.of()).get(0).state());
            test.feature.advance();
            assertTrue(test.transfers.pending(guest).isEmpty());
            assertEquals(1_000f, recipient.wallet.get());
        } finally {
            Global.setSector(sector);
            Global.setSettings(previous);
            Global.setFactory(factory);
        }
    }

    private static CareerTransfers.Effect item(List<CareerTransfers.Effect> manifest, String kind) {
        return manifest.stream().filter(effect -> kind.equals(effect.kind())).findFirst().orElseThrow();
    }

    @Test
    void alreadyDepositedAndFailedContractsDoNotCreateReplacementGoods() throws Exception {
        var sector = Global.getSector();
        var previous = Global.getSettings();
        var factory = Global.getFactory();
        Global.setSettings(ApiProxies.whiteSettings());
        Global.setFactory(CareerEngineFixture.factory());
        try {
            var test = new Fixture(new CustomProductionContract(), "cpc");
            var card = test.offer();
            var selected = card.choices().get(0);
            test.complete();
            assertEquals(2, test.hostDeposits.stream().flatMap(cargo -> cargo.getStacksCopy().stream()).count());
            assertEquals(List.of(test.ship), test.hostDeposits.stream().filter(cargo -> cargo.getMothballedShips() != null)
                    .flatMap(cargo -> cargo.getMothballedShips().getMembersListCopy().stream()).toList());
            assertEquals("原订单已结算或无法验证",
                    test.feature.execute("H", card, selected.id(), Map.of(test.id, test.mission)));
            assertTrue(test.feature.cards("H", Map.of(test.id, test.mission)).isEmpty());
            test = new Fixture(new CustomProductionContract(), "cpc");
            card = test.offer();
            selected = card.choices().get(0);
            assertTrue(test.feature.execute("H", card, selected.id(), Map.of(test.id, test.mission)).contains("已转交"));
            test.stage(CustomProductionContract.Stage.FAILED);
            test.feature.advance();
            assertEquals("原生生产失败", test.feature.cards("H", Map.of()).get(0).state());
            for (String seat : List.of("H", "A", "B", "C")) assertTrue(test.transfers.pending(seat).isEmpty());
        } finally {
            Global.setSector(sector);
            Global.setSettings(previous);
            Global.setFactory(factory);
        }
    }

    private static final class Fixture {
        private final String id = UUID.randomUUID().toString();
        private final Map<String, Object> save = new LinkedHashMap<>();
        private final CustomProductionContract mission;
        private final FleetMemberAPI ship=NativeContactProductionLifecycleTest.ship("old-paid-wolf");
        private final SectorAPI sector;
        private final List<CargoAPI> hostDeposits = new ArrayList<>();
        private final CareerTransfers transfers = new CareerTransfers(save, "H");
        private LegacyPaidProduction feature;

        Fixture(CustomProductionContract mission, String type) throws Exception {
            this.mission = mission;
            var stockCargo = proxy(CargoAPI.class, (name, args) -> {
                if (name.equals("addAll")) hostDeposits.add((CargoAPI) args[0]);
                return null;
            });
            var storage = new StoragePlugin() {
                @Override public CargoAPI getCargo() { return stockCargo; }
            };
            var submarket = proxy(SubmarketAPI.class, (name, args) -> "getPlugin".equals(name) ? storage : null);
            var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId" -> "port";
                case "getName" -> "Port";
                case "isInEconomy" -> true;
                case "getSubmarket" -> submarket;
                default -> null;
            });
            var contact = proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getId" -> "producer";
                case "getMarket" -> market;
                default -> null;
            });
            var manager = proxy(IntelManagerAPI.class, (name, args) -> name.equals("hasIntel") ? args[0] == mission : null);
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getIntelManager" -> manager;
                case "getPlayerFleet" -> throw new AssertionError("old order was already paid");
                default -> null;
            });
            Global.setSector(sector);
            mission.setMissionId(type);
            mission.setHub(new BaseMissionHub(contact));
            mission.setSuccessStage(CustomProductionContract.Stage.DELIVERED);
            mission.setRepPersonChangesNone();
            mission.setRepFactionChangesNone();
            stage(CustomProductionContract.Stage.WAITING);
            field(CustomProductionContract.class, mission, "cost", 400);
            field(CustomProductionContract.class, mission, "weapons", null);
            var goods=ContactProductionCrossTest.output(3,2);
            goods.data.putAll(NativeContactProductionLifecycleTest.manifest(ship).data);
            field(CustomProductionContract.class, mission, "data", goods);
            feature = reopen();
        }

        LegacyPaidProduction reopen() {
            return new LegacyPaidProduction(sector, "H", transfers, () -> Map.of("H", "H", "A", "A", "B", "B", "C", "C"));
        }

        CareerBoard.Card offer() { return feature.cards("H", Map.of(id, mission)).get(0); }

        void stage(CustomProductionContract.Stage stage) throws Exception {
            field(BaseHubMission.class, mission, "currentStage", stage);
        }

        void complete() {
            mission.setCurrentStage(CustomProductionContract.Stage.DELIVERED, null, null);
            assertTrue(mission.getResult().success);
        }

        ProductionData data() throws Exception {
            var field = CustomProductionContract.class.getDeclaredField("data");
            field.setAccessible(true);
            return (ProductionData) field.get(mission);
        }
    }
}
