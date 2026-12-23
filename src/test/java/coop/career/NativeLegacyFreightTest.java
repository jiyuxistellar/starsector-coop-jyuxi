package coop.career;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.BiFunction;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryMissionIntel;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopLegacyFreightDeliveryGuard;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class NativeLegacyFreightTest {
    private static final String ID = "freight";
    private static final String HOST = "host";
    private static final String OFFER = "FREIGHT_OFFER_HANDOFF";
    private static final String TAKE = "FREIGHT_TAKE_HANDOFF";
    private static final String RETURN = "FREIGHT_RETURN_HANDOFF";
    private static final String DELIVER = "FREIGHT_DELIVER_HANDOFF";
    private static final String RECLAIM = "FREIGHT_RECLAIM_OFFLINE";
    private static final String ACCEPTED = "已登记原生货运操作";
    private SectorAPI oldSector;
    private SettingsAPI oldSettings;
    private World host;
    private CareerTransfers transfers;
    private NativeLegacyFreight adapter;
    private DeliveryMissionIntel mission;
    private long now = 100;
    private boolean carrierOnline = true;

    @BeforeEach
    void installFreight() throws Exception {
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
        var commoditySpec = api(CommoditySpecAPI.class, (m,a) -> switch (m) {
            case "getId", "getName", "getLowerCaseName", "getNameInText" -> "supplies";
            default -> null;
        });
        Global.setSettings(api(SettingsAPI.class, (m,a) -> switch (m) {
            case "getColor" -> Color.WHITE;
            case "getCommoditySpec" -> commoditySpec;
            default -> null;
        }));
        startContract(Factions.INDEPENDENT);
    }

    private void startContract(String faction) throws Exception {
        host = new World();
        host.factionId = faction;
        Global.setSector(host.sector);
        mission = host.accept(4000);
        host.save.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of(ID, mission)));
        transfers = new CareerTransfers(host.save, HOST);
        reload();
        assertEquals(35f, host.units.get());
        assertEquals(16000f, host.credits.get());
    }

    @AfterEach
    void uninstallFreight() {
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
    }

    @Test
    void sealedFreightCompletesAtTheNativeDockAndRefundsOnlyThePayer() {
        offerAndTake();
        assertTrue(NativeLegacyFreight.blocksStock(host.sector, mission));
        host.dock = host.destination;
        host.units.add(35f); // An unrelated purchase of the same fungible commodity does not unlock stock delivery.
        assertFalse(host.stock("checkCompletion"));
        assertTrue(host.stock("completeMissions"));
        assertEquals(35f, host.units.get());
        assertFalse(mission.isCompleted());
        assertFalse(choices("B", "origin").contains(DELIVER));
        assertFalse(choices("C", "destination").contains(DELIVER));
        mission.setElapsedDays(59.99f);
        assertEquals(ACCEPTED, act("B", "destination", DELIVER));
        assertTrue(mission.isCompleted());
        assertTrue(mission.isEnding());
        assertEquals(1, host.reputationChanges);
        reload();
        adapter.advance(mission, ID);
        assertNotEquals(ACCEPTED, act("B", "destination", DELIVER));
        var reward = transfers.pending("B").get(0);
        var deposit = transfers.pending(HOST).get(0);
        assertEquals(13000, reward.quantity());
        assertEquals(4000, deposit.quantity());
        assertTrue(transfers.pending("C").isEmpty());
        assertEquals(16000f, host.credits.get());
        var guest = new World();
        var guestTransfers = new CareerTransfers(guest.save, "B");
        assertEquals("REFUSED", guestTransfers.apply("C", reward, guest.fleet));
        assertEquals("APPLIED", guestTransfers.apply("B", reward, guest.fleet));
        assertEquals("APPLIED", new CareerTransfers(guest.save, "B").apply("B", reward, guest.fleet));
        assertEquals(33000f, guest.credits.get());
        assertEquals("APPLIED", transfers.apply(HOST, deposit, host.fleet));
        assertEquals("APPLIED", new CareerTransfers(host.save, HOST).apply(HOST, deposit, host.fleet));
        assertEquals(20000f, host.credits.get());
        assertEquals(1, host.reputationChanges);
        host.save.remove(NativeCareerMissions.REFERENCES);
        assertTrue(NativeLegacyFreight.routedPayout(host.sector, mission));
    }

    @Test
    void timeoutReturnsOnlyTheReservedGoodsAndKeepsTheNativeDepositForfeit() {
        offerAndTake();
        mission.setElapsedDays(60);
        assertFalse(choices("B", "destination").contains(DELIVER));
        adapter.advance(mission, ID);
        reload();
        adapter.advance(mission, ID);
        var refund = transfers.pending(HOST).get(0);
        assertEquals("COMMODITY", refund.kind());
        assertEquals("APPLIED", transfers.apply(HOST, refund, host.fleet));
        transfers.acknowledge(HOST, refund.id(), "APPLIED");
        adapter.advance(mission, ID);
        assertEquals(35f, host.units.get());
        assertEquals(16000f, host.credits.get());
        assertTrue(transfers.pending("B").isEmpty());
        assertFalse(NativeLegacyFreight.routedPayout(host.sector, mission));
    }

    @Test
    void cargoAtTheWrongPortDoesNotFundAndOnlyOneGuestCanRecoverAnOfflineManifest() {
        assertFalse(choices(HOST, "destination").contains(OFFER));
        offerAndTake();
        carrierOnline = false;
        adapter.advance(mission, ID);
        assertFalse(choices("C", "destination").contains(RECLAIM));
        now += 50;
        reload();
        assertTrue(choices("C", "destination").contains(RECLAIM));
        assertEquals(ACCEPTED, act("C", "destination", RECLAIM));
        assertFalse(choices("B", "destination").contains(DELIVER));
        assertFalse(choices("D", "destination").contains(RECLAIM));
        assertEquals(ACCEPTED, act("C", "destination", DELIVER));
        assertEquals(13000, transfers.pending("C").get(0).quantity());
        assertTrue(transfers.pending("B").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void pirateFreightCanBeClaimedByAnAlternateCarrierAndPaidOnce(boolean contactLookupFails) throws Exception {
        startContract(Factions.PIRATES);
        assertEquals(Factions.PIRATES, mission.getEvent().getPerson().getFaction().getId());
        offerAndTake();
        carrierOnline = false;
        adapter.advance(mission, ID);
        now += 50;
        reload();
        assertEquals(ACCEPTED, act("C", "destination", RECLAIM));
        assertNotEquals(ACCEPTED, act("B", "destination", DELIVER));
        host.contactLookupFails = contactLookupFails;
        assertEquals(ACCEPTED, act("C", "destination", DELIVER));
        reload();
        assertNotEquals(ACCEPTED, act("C", "destination", DELIVER));
        assertEquals(List.of(13000), transfers.pending("C").stream().map(CareerTransfers.Effect::quantity).toList());
        assertEquals(List.of(4000), transfers.pending(HOST).stream().map(CareerTransfers.Effect::quantity).toList());
        assertTrue(transfers.pending("B").isEmpty());
        assertEquals(1, host.reputationChanges);
    }

    @Test
    void ordinaryFreightAtTheSameDestinationStillCompletesViaTheStockRule() throws Exception {
        offerAndTake();
        var ordinary = host.accept(0);
        host.dock = host.destination;
        assertTrue(host.stock("checkCompletion"));
        assertTrue(host.stock("completeMissions"));
        assertTrue(ordinary.isCompleted());
        assertFalse(mission.isCompleted());
        assertEquals(0f, host.units.get());
        assertEquals(29000f, host.credits.get());
    }

    @Test
    void returningAtOriginUnlocksConventionalSettlementAfterTheRefundReceipt() {
        offerAndTake();
        assertFalse(choices("B", "other").contains(RETURN));
        assertEquals(ACCEPTED, act("B", "origin", RETURN));
        assertTrue(NativeLegacyFreight.blocksStock(host.sector, mission));
        var refund = transfers.pending(HOST).get(0);
        assertEquals("APPLIED", transfers.apply(HOST, refund, host.fleet));
        transfers.acknowledge(HOST, refund.id(), "APPLIED");
        adapter.advance(mission, ID);
        assertFalse(NativeLegacyFreight.blocksStock(host.sector, mission));
        assertEquals(35f, host.units.get());
    }

    @Test
    void replacingTheDestinationWithTheSameIdReturnsTheOriginalManifestWithoutPayingTheCarrier() {
        offerAndTake();
        host.registeredDestination = host.market("destination");
        host.dock = host.registeredDestination;
        reload();
        assertFalse(choices("B", "destination").contains(DELIVER));
        assertNotEquals(ACCEPTED, act("B", "destination", DELIVER));
        adapter.advance(mission, ID);
        adapter.advance(mission, ID);
        var refund = transfers.pending(HOST).get(0);
        assertEquals(35, refund.quantity());
        assertEquals("APPLIED", transfers.apply(HOST, refund, host.fleet));
        assertEquals("APPLIED", new CareerTransfers(host.save, HOST).apply(HOST, refund, host.fleet));
        assertEquals(35f, host.units.get());
        assertTrue(transfers.pending("B").isEmpty());
        assertFalse(mission.isCompleted());
    }

    @Test
    void interruptedSuppliesStayWithTheOriginalPayerUntilTheRemainingCargoIsSealed() {
        assertEquals(ACCEPTED, act(HOST, "origin", OFFER));
        var funding = transfers.pending(HOST).get(0);
        host.supplyLimit = 12.5f;
        assertEquals("WAIT", transfers.apply(HOST, funding, host.fleet));
        assertEquals(22.5f, host.units.get());
        reload();
        adapter.advance(mission, ID);
        assertFalse(choices("B", "origin").contains(TAKE));
        assertFalse(choices("C", "origin").contains(TAKE));
        host.dock = host.destination;
        transfers = new CareerTransfers(host.save, HOST);
        assertEquals("WAIT", transfers.apply(HOST, funding, host.fleet));
        assertEquals(22.5f, host.units.get());
        host.dock = host.origin;
        host.supplyLimit = Float.MAX_VALUE;
        assertEquals("APPLIED", transfers.apply(HOST, funding, host.fleet));
        assertEquals("APPLIED", new CareerTransfers(host.save, HOST).apply(HOST, funding, host.fleet));
        assertEquals(0f, host.units.get());
        transfers.acknowledge(HOST, funding.id(), "APPLIED");
        reload();
        adapter.advance(mission, ID);
        assertEquals(ACCEPTED, act("B", "origin", TAKE));
        carrierOnline = false;
        adapter.advance(mission, ID);
        now += 50;
        assertEquals(ACCEPTED, act("C", "destination", RECLAIM));
        assertEquals(ACCEPTED, act("C", "destination", DELIVER));
        assertEquals(13000, transfers.pending("C").get(0).quantity());
        assertTrue(transfers.pending("B").isEmpty());
    }

    @Test
    void anUnrelatedCargoChangeCannotStandInForTheRemainingSupplies() {
        assertEquals(ACCEPTED, act(HOST, "origin", OFFER));
        var funding = transfers.pending(HOST).get(0);
        host.supplyLimit = 12.5f;
        assertEquals("WAIT", transfers.apply(HOST, funding, host.fleet));
        host.units.set(0f);
        assertEquals("REVIEW", new CareerTransfers(host.save, HOST).apply(HOST, funding, host.fleet));
        assertFalse(choices("B", "origin").contains(TAKE));
        assertFalse(mission.isCompleted());
    }

    private void reload() {
        adapter = new NativeLegacyFreight(host.sector, HOST, transfers, actor -> !"B".equals(actor) || carrierOnline,
                () -> now, () -> 50L);
    }

    private List<String> choices(String actor, String dock) {
        return adapter.choices(mission, ID, actor, host.fleet, dock::equals).stream().map(CareerBoard.Choice::id).toList();
    }

    private String act(String actor, String dock, String choice) {
        return adapter.act(mission, ID, actor, host.fleet, dock::equals, choice);
    }

    private void offerAndTake() {
        assertEquals(ACCEPTED, act(HOST, "origin", OFFER));
        assertTrue(NativeLegacyFreight.blocksStock(host.sector, mission));
        assertFalse(choices("B", "origin").contains(TAKE));
        var principal = transfers.pending(HOST).get(0);
        assertEquals(-35, principal.quantity());
        assertEquals("APPLIED", transfers.apply(HOST, principal, host.fleet));
        transfers.acknowledge(HOST, principal.id(), "APPLIED");
        assertEquals(0f, host.units.get());
        reload();
        adapter.advance(mission, ID);
        assertEquals(ACCEPTED, act("B", "origin", TAKE));
        assertNotEquals(ACCEPTED, act("C", "origin", TAKE));
    }

    private static final class World {
        final Map<String, Object> save = new HashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        final MutableValue units = new MutableValue(0f), credits = new MutableValue(20000f);
        String factionId = Factions.INDEPENDENT;
        final FactionAPI faction = api(FactionAPI.class, (m,a) -> switch (m) {
            case "getId" -> factionId;
            case "isPlayerFaction" -> !Factions.PIRATES.equals(factionId);
            default -> null;
        });
        final LocationAPI location = api(LocationAPI.class, (m,a) -> null);
        final MarketAPI origin = market("origin");
        final MarketAPI destination = market("destination");
        MarketAPI registeredDestination = destination;
        MarketAPI dock = origin;
        float supplyLimit = Float.MAX_VALUE;
        boolean contactLookupFails;
        int reputationChanges;
        final CargoAPI cargo = api(CargoAPI.class, (m,a) -> switch (m) {
            case "getCredits" -> credits;
            case "getCommodityQuantity" -> units.get();
            case "addCommodity" -> { units.add(((Number) a[1]).floatValue()); yield null; }
            case "removeCommodity" -> { units.subtract(Math.min(supplyLimit, ((Number) a[1]).floatValue())); yield null; }
            case "removeItems" -> { units.subtract(((Number) a[2]).floatValue()); yield null; }
            default -> null;
        });
        final CampaignFleetAPI fleet = api(CampaignFleetAPI.class, (m,a) -> switch (m) {
            case "isAlive" -> true;
            case "getCargo" -> cargo;
            case "getLocation" -> new Vector2f();
            case "getContainingLocation" -> location;
            case "getFleetData" -> api(FleetDataAPI.class, (n,b) -> null);
            default -> null;
        });
        final IntelManagerAPI manager = api(IntelManagerAPI.class, (m,a) -> switch (m) {
            case "addIntel" -> { intel.add((IntelInfoPlugin) a[0]); yield null; }
            case "hasIntel" -> intel.contains(a[0]);
            case "getIntel" -> a == null ? List.copyOf(intel) : intel.stream().filter(((Class<?>) a[0])::isInstance).toList();
            default -> null;
        });
        final SectorAPI sector = api(SectorAPI.class, (m,a) -> switch (m) {
            case "getPlayerFleet" -> fleet;
            case "getPlayerFaction" -> faction;
            case "getMemory", "getMemoryWithoutUpdate" -> memory;
            case "getIntelManager" -> manager;
            case "getPersistentData" -> save;
            case "getEconomy" -> api(EconomyAPI.class, (n,b) -> "getMarket".equals(n) ? switch ((String)b[0]) {
                case "origin" -> origin;
                case "destination" -> registeredDestination;
                default -> null;
            } : null);
            case "getCampaignUI" -> api(CampaignUIAPI.class, (n,b) -> "getCurrentInteractionDialog".equals(n) ? dialog(dock) : null);
            case "adjustPlayerReputation" -> { reputationChanges++; yield new ReputationActionResponsePlugin.ReputationAdjustmentResult(0.01f); }
            default -> null;
        });

        DeliveryMissionIntel accept(int deposit) throws Exception {
            var event = new DeliveryBarEvent();
            set(event, "market", origin);
            set(event, "destination", destination);
            set(event, "person", api(PersonAPI.class, (m,a) -> switch (m) {
                case "getId" -> "issuer";
                case "getFaction" -> faction;
                case "getRelToPlayer" -> {
                    if (contactLookupFails) throw new IllegalStateException("issuer contact metadata unavailable");
                    yield api(RelationshipAPI.class, (method, args) -> "getRel".equals(method) ? -1f : null);
                }
                default -> null;
            }));
            set(event, "faction", faction);
            set(event, "commodity", "supplies");
            set(event, "quantity", 35);
            set(event, "reward", 13000);
            set(event, "escrow", deposit);
            set(event, "duration", 60f);
            set(event, "random", new Random(801));
            set(event, "dialog", dialog(origin));
            var accept = DeliveryBarEvent.class.getDeclaredMethod("doStandardConfirmActions");
            accept.setAccessible(true);
            accept.invoke(event);
            return (DeliveryMissionIntel) intel.get(intel.size() - 1);
        }

        MarketAPI market(String id) {
            var market = new MarketAPI[1];
            var marketMemory = ApiProxies.memory(new HashMap<>(Map.of("$tradeMode", "OPEN")));
            var entity = api(SectorEntityToken.class, (m,a) -> switch (m) {
                case "getMemory", "getMemoryWithoutUpdate" -> marketMemory;
                case "getMarket" -> market[0];
                case "getFaction" -> faction;
                case "getLocation" -> new Vector2f();
                case "getContainingLocation" -> location;
                case "getId" -> id;
                default -> null;
            });
            market[0] = api(MarketAPI.class, (m,a) -> switch (m) {
                case "getId", "getName" -> id;
                case "getFaction" -> faction;
                case "isInEconomy" -> true;
                case "getPrimaryEntity" -> entity;
                case "getMemory", "getMemoryWithoutUpdate" -> marketMemory;
                case "getSubmarketsCopy" -> List.of();
                case "getCommodityData" -> api(CommodityOnMarketAPI.class, (n,b) -> null);
                default -> null;
            });
            return market[0];
        }

        InteractionDialogAPI dialog(MarketAPI market) {
            var label = api(LabelAPI.class, (m,a) -> null);
            var text = api(TextPanelAPI.class, (m,a) -> "addPara".equals(m) ? label : null);
            var stock = Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{InteractionDialogPlugin.class, RuleBasedDialog.class}, (o,m,a) -> null);
            return api(InteractionDialogAPI.class, (m,a) -> switch (m) {
                case "getTextPanel" -> text;
                case "getPlugin" -> stock;
                case "getOptionPanel" -> api(OptionPanelAPI.class, (n,b) -> null);
                case "getInteractionTarget" -> market.getPrimaryEntity();
                default -> null;
            });
        }

        boolean stock(String action) {
            return new CoopLegacyFreightDeliveryGuard().execute("delivery-stock", dialog(dock), Misc.tokenize(action),
                    Map.of(MemKeys.LOCAL, dock.getMemoryWithoutUpdate()));
        }
    }

    private static void set(Object object, String name, Object value) throws ReflectiveOperationException {
        for (Class<?> owner = object.getClass(); owner != null; owner = owner.getSuperclass()) {
            try {
                var field = owner.getDeclaredField(name);
                field.setAccessible(true);
                field.set(object, value);
                return;
            } catch (NoSuchFieldException missing) {
                // Some terms are declared by the shared stock commodity offer.
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static <T> T api(Class<T> type, BiFunction<String,Object[],Object> value) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, m, args) -> {
            if ("equals".equals(m.getName())) return self == args[0];
            if ("hashCode".equals(m.getName())) return System.identityHashCode(self);
            var answer = value.apply(m.getName(), args);
            return answer == null ? ProxyDefaults.defaultValue(m.getReturnType()) : answer;
        }));
    }
}
