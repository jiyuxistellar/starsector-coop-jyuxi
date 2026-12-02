package coop.campaign;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import coop.colony.CoopColonyManagement;
import coop.colony.CoopColonyRecovery;
import coop.colony.CoopColonySync;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.campaign.ColonyRecoveryFixtures298.*;
import static coop.campaign.CoopColonyStorageSafety298Test.ORIGINAL;
import static coop.campaign.CoopColonyStorageSafety298Test.Stock;
import static coop.campaign.CoopColonyStorageSafety298Test.wrapped;
import static org.junit.jupiter.api.Assertions.*;

/** Production market/colony message handling against the divergent Grendel start configuration. */
class CoopNexStartingColonyMarket119Test {
    private static final String PLANET = "thule:planet_6";
    private static final String MARKET = "market_" + PLANET;
    private SettingsAPI settings;
    private SectorAPI sector;
    private FactoryAPI factory;

    @BeforeEach void bind() {
        settings = Global.getSettings();
        sector = Global.getSector();
        factory = Global.getFactory();
        Global.setSettings(ApiProxies.whiteSettings());
        Global.setFactory(api(FactoryAPI.class, (method, args) -> null));
    }

    @AfterEach void restore() {
        Global.setSector(sector);
        Global.setSettings(settings);
        Global.setFactory(factory);
    }

    @TestFactory List<DynamicTest> matchingMarketUsesHostShopAndPreservesIsolatedCargo() {
        var tests = new ArrayList<DynamicTest>();
        for (int players : List.of(2, 3, 4)) {
            for (boolean stateBeforeStock : List.of(false, true)) {
                for (boolean storageFirst : List.of(false, true)) {
                    tests.add(DynamicTest.dynamicTest(players + " seats, "
                            + (stateBeforeStock ? "state first" : "stock first") + ", "
                            + (storageFirst ? "storage first" : "market first"),
                            () -> ordinaryShop(players, stateBeforeStock, storageFirst)));
                }
            }
        }
        return tests;
    }

    private static void ordinaryShop(int players, boolean stateBeforeStock, boolean storageFirst) {
        try (var rig = new Rig(players)) {
            var guest = rig.lastGuest();
            guest.locker.stack("supplies", 12f, false);
            var state = rig.captureAuthorityState();
            if (stateBeforeStock) guest.deliver(state);
            guest.open();
            var ordinary = rig.stock(Submarkets.SUBMARKET_OPEN, 2, 44);
            var storage = rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 0);
            guest.deliver(storageFirst ? storage : ordinary);
            assertEquals(MARKET, guest.end.replicator.marketSyncGate().pendingMarketId(),
                    "a single piece cannot complete the whole batch");
            guest.deliver(storageFirst ? ordinary : storage);
            if (!stateBeforeStock) {
                assertEquals(MARKET, guest.end.replicator.marketSyncGate().pendingMarketId(),
                        "stock alone cannot establish a verified colony conflict");
                guest.deliver(state);
            }
            guest.tickMarket();
            assertEquals(44f, guest.shop.quantity("supplies"));
            assertEquals(12f, guest.locker.quantity("supplies"));
            assertEquals(0, guest.locker.writes);
            String pending = guest.end.replicator.marketSyncGate().pendingMarketId();
            rig.room.now.addAndGet(CoopMarketSyncGate.TIMEOUT_MILLIS + 1);
            guest.tickMarket();
            assertAll(() -> assertNull(pending, "confirmed isolated storage cannot hold the ordinary half indefinitely"),
                    () -> assertTrue(guest.options.values().stream().allMatch(Boolean::booleanValue)),
                    () -> assertFalse(guest.notices.stream().anyMatch(s -> s.contains("市场库存同步超时")), guest.notices::toString));
            assertTrue(guest.model.industries.containsKey("refining"));
            assertTrue(guest.model.industries.containsKey("battlestation_mid"));
            assertFalse(guest.model.industries.containsKey("fuelprod"));
            assertFalse(guest.model.conditions.contains("luddic_majority"));
        }
    }

    @Test void nonemptyWarehouseNeedsMoreThanMatchingMetadataToReconcile() {
        try (var rig = new Rig(2)) {
            var guest = rig.lastGuest();
            guest.locker.stack("supplies", 12f, false);
            var state = rig.captureAuthorityState();
            guest.deliver(state);
            guest.open();
            guest.deliver(rig.stock(Submarkets.SUBMARKET_OPEN, 2, 44));
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 0));
            guest.tickMarket();
            assertNull(guest.end.replicator.marketSyncGate().pendingMarketId());

            // An equivalent native state can be observed after the UI opened. The current dock
            // still uses the isolated locker. A late canonical snapshot may only apply on redock.
            guest.matchHostMetadata();
            guest.deliver(state);
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 37));
            guest.deliver(rig.delta(Submarkets.SUBMARKET_STORAGE, 3));
            guest.localStorageTransaction();
            assertEquals(12f, guest.locker.quantity("supplies"));
            assertEquals(0, guest.locker.writes);
            assertFalse(guest.end.net.wire.stream().anyMatch(w -> w.message().type() == CoopMessages.Type.MARKET_TXN));
            assertTrue(guest.end.replicator.marketSync().contents(MARKET, Submarkets.SUBMARKET_STORAGE).isEmpty());

            guest.closeDock();
            guest.open();
            guest.deliver(rig.stock(Submarkets.SUBMARKET_OPEN, 2, 44));
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 37));
            assertNull(guest.end.replicator.marketSyncGate().pendingMarketId());
            assertEquals(12f, guest.locker.quantity("supplies"));

            guest.closeDock();
            guest.locker.change("supplies", -12f);
            guest.deliver(state);
            guest.open();
            guest.deliver(rig.stock(Submarkets.SUBMARKET_OPEN, 2, 44));
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 37));
            assertNull(guest.end.replicator.marketSyncGate().pendingMarketId());
            assertEquals(37f, guest.locker.quantity("supplies"));
        }
    }

    @Test void depositIntoAnIsolatedLockerAfterMatchingStateSurvivesRedock() {
        try (var rig = new Rig(2)) {
            var guest = rig.lastGuest();
            var state = rig.captureAuthorityState();
            guest.deliver(state);
            guest.open();
            guest.deliver(rig.stock(Submarkets.SUBMARKET_OPEN, 2, 44));
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 0));
            guest.tickMarket();
            assertNull(guest.end.replicator.marketSyncGate().pendingMarketId());

            guest.matchHostMetadata();
            guest.deliver(state);
            // The original local locker is still exposed during this visit. Cargo placed here
            // after authority updates should still survive the next canonical snapshot.
            guest.locker.change("supplies", 12f);
            guest.localStorageTransaction();
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 37));
            assertEquals(12f, guest.locker.quantity("supplies"));
            assertEquals(0, guest.locker.writes);
            guest.closeDock();
            guest.tickColony();
            guest.open();
            guest.deliver(rig.stock(Submarkets.SUBMARKET_OPEN, 2, 44));
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 37));
            assertEquals(12f, guest.locker.quantity("supplies"), "redock must not wipe an isolated local deposit");
        }
    }

    @Test void matchingStateDeferredDuringAnEmptyDockIsRetriedAfterClose() {
        try (var rig = new Rig(2)) {
            var guest = rig.lastGuest();
            var state = rig.captureAuthorityState();
            guest.deliver(state);
            guest.open();
            guest.deliver(rig.stock(Submarkets.SUBMARKET_OPEN, 2, 44));
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 0));
            guest.tickMarket();
            assertNull(guest.end.replicator.marketSyncGate().pendingMarketId());

            guest.matchHostMetadata();
            guest.deliver(state);
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 37));
            assertEquals(0f, guest.locker.quantity("supplies"));
            assertEquals(0, guest.locker.writes);

            guest.closeDock();
            guest.tickColony();
            guest.open();
            guest.deliver(rig.stock(Submarkets.SUBMARKET_OPEN, 2, 44));
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 37));
            assertNull(guest.end.replicator.marketSyncGate().pendingMarketId());
            assertEquals(37f, guest.locker.quantity("supplies"), "the already received authority state needs no resend");
        }
    }

    @Test void aNewerConflictingStateSupersedesTheMatchingStateQueuedDuringDock() {
        try (var rig = new Rig(3)) {
            var guest = rig.lastGuest();
            var state = rig.captureAuthorityState();
            guest.deliver(state);
            guest.open();
            guest.deliver(rig.stock(Submarkets.SUBMARKET_OPEN, 2, 44));
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 0));
            guest.tickMarket();
            assertNull(guest.end.replicator.marketSyncGate().pendingMarketId());

            guest.matchHostMetadata();
            guest.deliver(state);
            guest.deliver(rig.updatedAuthorityState(state));
            guest.deliver(state); // reordered old packet cannot overtake the newer state
            guest.closeDock();
            guest.tickColony();
            guest.open();
            guest.deliver(rig.stock(Submarkets.SUBMARKET_OPEN, 2, 44));
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 37));
            assertNull(guest.end.replicator.marketSyncGate().pendingMarketId());
            assertEquals(0f, guest.locker.quantity("supplies"));
            assertEquals(0, guest.locker.writes);
        }
    }

    @Test void foreignColonyStateDoesNotPermitExcludingStorage() {
        try (var rig = new Rig(2)) {
            var guest = rig.lastGuest();
            guest.open();
            var state = rig.captureAuthorityState();
            guest.deliver(new CoopMessages.Message(state.type(), state.sessionId(), state.seq(), state.sentAtMillis(),
                    state.payloadJson(), "unrelated-player"));
            guest.deliver(rig.stock(Submarkets.SUBMARKET_OPEN, 2, 44));
            guest.deliver(rig.stock(Submarkets.SUBMARKET_STORAGE, 2, 0));
            assertEquals(MARKET, guest.end.replicator.marketSyncGate().pendingMarketId());
            assertTrue(guest.options.values().stream().noneMatch(Boolean::booleanValue));
            assertEquals(0, guest.locker.writes);
        }
    }

    private static final class Rig implements AutoCloseable {
        final Room room;
        final Map<End, Dock> docks = new LinkedHashMap<>();

        Rig(int players) {
            room = new Room(players);
            for (var end : room.ends) {
                var dock = new Dock(end);
                docks.put(end, dock);
                dock.use();
                CoopSeedSync.storeCampaignId("grendel-market-119");
                end.replicator.registerOn(dock.sector);
                end.replicator.setMarketAccessCheck(ignored -> true);
                if (end == room.host) {
                    dock.matchHostMetadata();
                }
            }
        }

        Dock lastGuest() { return docks.get(room.ends.get(room.ends.size() - 1)); }

        CoopMessages.Message captureAuthorityState() {
            var host = docks.get(room.host);
            host.use();
            host.end.replicator.tickColonyLifecycle();
            var guest = lastGuest();
            return host.end.net.take().stream().filter(wire -> guest.end.id().equals(wire.to()))
                    .map(Wire::message)
                    .filter(message -> message.type() == CoopMessages.Type.COLONY_FOUNDED
                            && CoopMessages.payload(message).optionalString("colonyRecovery", "").equals("STATE"))
                    .findFirst().orElseThrow();
        }

        CoopMessages.Message updatedAuthorityState(CoopMessages.Message previous) {
            var host = docks.get(room.host);
            host.use();
            host.model.addIndustry("militarybase");
            var event = CoopColonySync.captureFounded("revised", host.end.id(), PLANET, host.market);
            var management = CoopColonyManagement.capture("revised", host.end.id(), host.market);
            var envelope = CoopMessages.payload(previous);
            return CoopColonyRecovery.message(previous.type(), previous.sessionId(), room.host.net.nextSeq(), room.now.get(),
                    "STATE", envelope.requiredString("worldKey"), envelope.requiredLong("revision") + 1,
                    0, "revised", new CoopColonyRecovery.Snapshot(event, management), "").withSenderId(host.end.id());
        }

        CoopMessages.Message stock(String submarket, int count, int quantity) {
            var items = quantity == 0 ? List.<CoopMarketSync.StockItem>of()
                    : List.of(new CoopMarketSync.StockItem(CoopMarketSync.ItemKind.COMMODITY, "supplies", quantity, 0f));
            return CoopMessages.marketSnapshot(lastGuest().end.session.sessionId(), room.host.net.nextSeq(),
                    room.now.get(), MARKET, submarket, count, CoopMarketSync.encodeStock(items)).withSenderId(room.host.id());
        }

        CoopMessages.Message delta(String submarket, int quantity) {
            return CoopMessages.marketTxn(lastGuest().end.session.sessionId(), room.host.net.nextSeq(), room.now.get(),
                    MARKET, submarket, "COMMODITY", "supplies", quantity, 0f, room.host.id(), "").withSenderId(room.host.id());
        }

        @Override public void close() {
            for (var dock : docks.values()) {
                dock.use();
                dock.end.replicator.dispose(dock.sector);
            }
            room.close();
        }
    }

    private static final class Dock {
        final End end;
        final Market model;
        final MarketAPI market;
        final SectorAPI sector;
        final Stock shop = new Stock();
        final Stock locker = new Stock();
        final SubmarketAPI lockerMarket;
        final Map<String, Boolean> options = new LinkedHashMap<>(Map.of("marketOpenCoreUI", true, "marketOpenCargo", true));
        final List<String> notices = new ArrayList<>();
        InteractionDialogAPI dialog;

        Dock(End end) {
            this.end = end;
            model = end.world.add(PLANET);
            model.nativeFounded("Grendel");
            model.size = 5;
            model.conditions.clear();
            model.surveyed.clear();
            model.conditions.addAll(List.of("poor_light", "population_5", "ore_moderate"));
            model.surveyed.addAll(model.conditions);
            for (String industry : List.of("population", "spaceport", "waystation", "mining", "commerce",
                    "battlestation_mid", "refining")) model.addIndustry(industry);
            var storage = new StoragePlugin();
            storage.setPlayerPaidToUnlock(true);
            lockerMarket = submarket(Submarkets.SUBMARKET_STORAGE, locker, storage);
            var ordinary = submarket(Submarkets.SUBMARKET_OPEN, shop, new BaseSubmarketPlugin());
            var submarkets = Map.of(Submarkets.SUBMARKET_OPEN, ordinary, Submarkets.SUBMARKET_STORAGE, lockerMarket);
            var planet = new PlanetAPI[1];
            market = wrapped(MarketAPI.class, model.api, (method, args) -> switch (method.getName()) {
                case "getSubmarketsCopy" -> new ArrayList<>(submarkets.values());
                case "hasSubmarket" -> submarkets.containsKey(args[0]);
                case "getSubmarket" -> submarkets.get(args[0]);
                case "getPrimaryEntity", "getPlanetEntity" -> planet[0];
                case "getConnectedEntities" -> Set.of(planet[0]);
                default -> ORIGINAL;
            });
            planet[0] = wrapped(PlanetAPI.class, model.planet, (method, args) ->
                    method.getName().equals("getMarket") ? market : ORIGINAL);
            var optionPanel = api(OptionPanelAPI.class, (method, args) -> switch (method) {
                case "hasOption" -> options.containsKey(args[0]);
                case "setEnabled" -> { options.put((String) args[0], (Boolean) args[1]); yield null; }
                default -> null;
            });
            var text = api(TextPanelAPI.class, (method, args) -> {
                if (method.equals("addPara") && args[0] instanceof String s) notices.add(s);
                return null;
            });
            var dockDialog = api(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getInteractionTarget" -> planet[0];
                case "getOptionPanel" -> optionPanel;
                case "getTextPanel" -> text;
                default -> null;
            });
            var economy = wrapped(EconomyAPI.class, end.world.sector.getEconomy(), (method, args) ->
                    switch (method.getName()) {
                        case "getMarket" -> MARKET.equals(args[0]) && model.inEconomy ? market : null;
                        case "getMarketsCopy" -> List.of(market);
                        default -> ORIGINAL;
                    });
            var ui = wrapped(CampaignUIAPI.class, end.world.sector.getCampaignUI(), (method, args) ->
                    switch (method.getName()) {
                        case "getCurrentInteractionDialog" -> dialog;
                        case "isShowingDialog" -> dialog != null;
                        case "addMessage" -> { if (args[0] instanceof String s) notices.add(s); yield null; }
                        default -> ORIGINAL;
                    });
            sector = wrapped(SectorAPI.class, end.world.sector, (method, args) -> switch (method.getName()) {
                case "getCampaignUI" -> ui;
                case "getEconomy" -> economy;
                case "getEntityById" -> PLANET.equals(args[0]) ? planet[0] : null;
                default -> ORIGINAL;
            });
            this.dockDialog = dockDialog;
        }

        private final InteractionDialogAPI dockDialog;

        void use() { Global.setSector(sector); }

        void open() {
            use();
            dialog = dockDialog;
            end.replicator.onPlayerOpenedMarket(market, false);
            tickMarket();
        }

        void tickMarket() {
            use();
            end.replicator.tickMarketSyncGate();
        }

        void tickColony() {
            use();
            end.replicator.tickColonyLifecycle();
        }

        void closeDock() {
            use();
            end.replicator.onPlayerClosedMarket(market);
            dialog = null;
        }

        void deliver(CoopMessages.Message message) {
            use();
            assertTrue(end.replicator.handle(message));
        }

        void matchHostMetadata() {
            model.industries.remove("battlestation_mid");
            model.industries.remove("refining");
            model.industryData.remove("battlestation_mid");
            model.industryData.remove("refining");
            model.addIndustry("battlestation");
            model.addIndustry("fuelprod");
            model.conditions.add("luddic_majority");
            model.surveyed.add("luddic_majority");
        }

        void localStorageTransaction() {
            use();
            var txn = new PlayerMarketTransaction(market, lockerMarket, CampaignUIAPI.CoreUITradeMode.OPEN);
            var bought = new Stock();
            bought.stack("supplies", 1f, false);
            txn.setBought(bought.api);
            end.replicator.onPlayerMarketTransaction(txn);
        }

        private static SubmarketAPI submarket(String id, Stock stock, BaseSubmarketPlugin plugin) {
            return api(SubmarketAPI.class, (method, args) -> switch (method) {
                case "getSpecId" -> id;
                case "getCargo", "getCargoNullOk" -> stock.api;
                case "getPlugin" -> plugin;
                default -> null;
            });
        }
    }
}
