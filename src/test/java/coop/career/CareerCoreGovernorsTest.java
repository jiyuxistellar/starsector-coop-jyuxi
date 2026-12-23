package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.PluginPickerAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.impl.campaign.AICoreAdminPluginImpl;
import com.fs.starfarer.api.impl.campaign.econ.AICoreAdmin;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HIActionStage;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerCoreGovernorsTest {
    private final SectorAPI previousSector = Global.getSector();
    private final SettingsAPI previousSettings = Global.getSettings();
    private final FactoryAPI previousFactory = Global.getFactory();

    @BeforeEach void prepare() {
        Global.setSettings(ApiProxies.whiteSettings());
        Global.setFactory(proxy(FactoryAPI.class, (method, args) -> method.equals("createPerson") ? person(false) : null));
    }

    @AfterEach void restore() {
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
        Global.setFactory(previousFactory);
    }

    @Test void nativePickerAndInspectionCannotRedirectTheOriginalCoreRefund() throws Exception {
        var world = new World();
        var a = new CareerAssetCheckpointTest.Assets("A", 1000);
        var b = new CareerAssetCheckpointTest.Assets("B", 1500);
        a.fuel = 1;
        b.fuel = 2;
        var aMirror = world.mirror();
        var bMirror = world.mirror();
        CoopGuestMirrorHandle.publish("A", aMirror);
        CoopGuestMirrorHandle.publish("B", bMirror);
        try {
            world.use();
            var host = world.transfers();
            var governors = world.governors(host);
            var first = world.ports.get("first");
            var second = world.ports.get("second");
            appoint(governors, host, a, "first");
            appoint(governors, host, b, "second");
            assertEquals(0f, a.fuel);
            assertEquals(1f, b.fuel);
            assertEquals(Commodities.ALPHA_CORE, first.api.getAdmin().getAICoreId());
            assertFalse(AICoreAdmin.get(first.api).canRemove(), "the native picker must ask the shared governor rule");
            var normal = card(governors, "A", "first");
            assertEquals(List.of("remove"), normal.choices().stream().map(CareerBoard.Choice::id).toList());
            assertFalse(governors.execute("B", normal, "remove").contains("已申请"));

            var replica = new World();
            replica.use();
            replica.governors(replica.transfers()).apply(governors.snapshot("B"));
            assertFalse(AICoreAdmin.get(replica.ports.get("first").api).canRemove());
            assertEquals(1f, b.fuel);

            world.use();
            second.industry.setAICoreId(Commodities.BETA_CORE);
            var raid = allocate(NativeInspection.class);
            assertEquals(List.of(Commodities.BETA_CORE, Commodities.ALPHA_CORE), new Action(raid, second.api).confiscate());
            governors.advance();
            assertNull(second.industry.getAICoreId());
            assertFalse(second.api.getAdmin().isAICore());
            assertTrue(host.pending("B").isEmpty());
            assertEquals(Commodities.ALPHA_CORE, first.api.getAdmin().getAICoreId());

            AICoreAdmin.get(first.api).setDaysActive(75);
            governors.execute("A", normal, "remove");
            var returning = world.transfers();
            var rebuilt = world.governors(returning);
            var refund = returning.pending("A").get(0);
            assertEquals(1, refund.quantity());
            assertTrue(returning.pending("B").isEmpty());
            CareerBarMarketOffersTest.settle(returning, a, refund);
            rebuilt.advance();
            assertEquals(1f, a.fuel);
            assertEquals(1f, b.fuel);

            appoint(rebuilt, returning, a, "first");
            assertEquals(75f, AICoreAdmin.get(first.api).getDaysActive());
            assertFalse(rebuilt.execute("A", normal, "remove").contains("已申请"));
            AICoreAdmin.get(first.api).setDaysActive(410);
            var hidden = card(rebuilt, "A", "first");
            assertEquals(List.of("force"), hidden.choices().stream().map(CareerBoard.Choice::id).toList());
            rebuilt.execute("A", hidden, "force");
            rebuilt.advance();
            assertFalse(first.api.getAdmin().isAICore());
            assertTrue(first.api.hasCondition(Conditions.ROGUE_AI_CORE));
            assertTrue(returning.pending("A").isEmpty());
            assertEquals(0f, a.fuel);
        } finally {
            CoopGuestMirrorHandle.clearIfSame("A", aMirror);
            CoopGuestMirrorHandle.clearIfSame("B", bMirror);
        }
    }

    private static void appoint(CareerCoreGovernors governors, CareerTransfers host,
                                CareerAssetCheckpointTest.Assets seat, String market) {
        governors.execute(seat.owner, card(governors, seat.owner, market), "install");
        governors.advance();
        var debit = host.pending(seat.owner).get(0);
        if (host.managedResult(debit.id())) CareerBarMarketOffersTest.settle(host, seat, debit);
        else {
            assertEquals("APPLIED", seat.transfers.apply(seat.owner, debit, seat.fleet));
            host.acknowledge(seat.owner, debit.id(), "APPLIED");
        }
        governors.advance();
    }

    private static CareerBoard.Card card(CareerCoreGovernors governors, String actor, String port) {
        return governors.cards(actor).stream().filter(c -> c.target().equals(port)).findFirst().orElseThrow();
    }

    private static <T> T allocate(Class<T> type) throws ReflectiveOperationException {
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return type.cast(((sun.misc.Unsafe) field.get(null)).allocateInstance(type));
    }

    private static PersonAPI person(boolean player) {
        var data = memory(new LinkedHashMap<>());
        var stats = proxy(MutableCharacterStatsAPI.class, (method, args) -> null);
        var core = new String[1];
        return proxy(PersonAPI.class, (method, args) -> switch (method) {
            case "getMemoryWithoutUpdate" -> data;
            case "setAICoreId" -> { core[0] = (String) args[0]; yield null; }
            case "getAICoreId" -> core[0];
            case "isAICore" -> core[0] != null;
            case "isPlayer" -> player;
            case "getStats" -> stats;
            default -> null;
        });
    }

    private static final class World {
        final Map<String, Object> saved = new LinkedHashMap<>();
        final Map<String, Port> ports = new LinkedHashMap<>();
        final SectorAPI sector;
        final StarSystemAPI location = proxy(StarSystemAPI.class, (method, args) -> null);

        World() {
            ports.put("first", new Port("first", location));
            ports.put("second", new Port("second", location));
            var picker = proxy(PluginPickerAPI.class, (method, args) ->
                    method.equals("pickAICoreAdminPlugin") ? new AICoreAdminPluginImpl() : null);
            var economy = proxy(EconomyAPI.class, (method, args) -> switch (method) {
                case "getMarketsCopy" -> ports.values().stream().map(p -> p.api).toList();
                case "getMarket" -> ports.containsKey(args[0]) ? ports.get(args[0]).api : null;
                default -> null;
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> saved;
                case "getEconomy" -> economy;
                case "getPluginPicker" -> picker;
                default -> null;
            });
        }

        void use() { Global.setSector(sector); }
        CareerTransfers transfers() { return new CareerTransfers(saved, "H"); }
        CareerCoreGovernors governors(CareerTransfers transfers) {
            return new CareerCoreGovernors(sector, "H", transfers,
                    (actor, market) -> ("A".equals(actor) ? "first" : "second").equals(market));
        }

        CampaignFleetAPI mirror() {
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
        }
    }

    private static final class Port {
        final MarketAPI api;
        final Industry industry;
        final Map<String, MarketConditionAPI> conditions = new LinkedHashMap<>();
        final PersonAPI player = person(true);
        PersonAPI admin = player;

        Port(String id, StarSystemAPI location) {
            var memory = memory(new LinkedHashMap<>());
            String[] core = new String[1];
            industry = proxy(Industry.class, (method, args) -> switch (method) {
                case "getAICoreId" -> core[0];
                case "setAICoreId" -> { core[0] = (String) args[0]; yield null; }
                default -> null;
            });
            var entity = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
            var dynamic = proxy(DynamicStatsAPI.class, (method, args) -> method.equals("getMod") ? new StatBonus() : null);
            var stats = proxy(MutableMarketStatsAPI.class, (method, args) -> method.equals("getDynamic") ? dynamic : null);
            api = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId", "getName" -> id;
                case "isPlayerOwned", "isInEconomy" -> true;
                case "getSize" -> 3;
                case "getPrimaryEntity" -> entity;
                case "getMemoryWithoutUpdate", "getMemory" -> memory;
                case "getStats" -> stats;
                case "getIndustries" -> List.of(industry);
                case "getAdmin" -> admin;
                case "setAdmin" -> { admin = args[0] == null ? player : (PersonAPI) args[0]; yield null; }
                case "getCondition" -> conditions.get(args[0]);
                case "hasCondition" -> conditions.containsKey(args[0]);
                case "addCondition" -> { addCondition((String) args[0]); yield args[0]; }
                default -> null;
            });
        }

        private void addCondition(String id) {
            if (!Conditions.AI_CORE_ADMIN.equals(id)) {
                conditions.put(id, proxy(MarketConditionAPI.class, (method, args) -> null));
                return;
            }
            try {
                var type = Class.forName("com.fs.starfarer.campaign.econ.MarketCondition");
                var condition = (MarketConditionAPI) allocate(type);
                var plugin = type.getDeclaredField("plugin");
                plugin.setAccessible(true);
                var stock = new AICoreAdmin();
                stock.init(api, condition);
                plugin.set(condition, stock);
                conditions.put(id, condition);
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError("The RC8 native condition fixture could not initialize", ex);
            }
        }
    }

    private static final class NativeInspection extends HegemonyInspectionIntel {
        private NativeInspection() { super(null, null, 0); }
        @Override public AntiInspectionOrders getOrders() { return AntiInspectionOrders.COMPLY; }
        @Override public float getRaidFPAdjusted() { return 100f; }
        @Override public float getNumFleets() { return 1f; }
        @Override public List<String> getExpectedCores() { return List.of(Commodities.BETA_CORE, Commodities.ALPHA_CORE); }
    }

    private static final class Action extends HIActionStage {
        Action(HegemonyInspectionIntel raid, MarketAPI market) { super(raid, market); }
        List<String> confiscate() { return removeCores(null, false); }
    }
}
