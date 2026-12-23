package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import com.fs.starfarer.api.util.MutableValue;
import coop.colony.CoopColonyProvenance;
import coop.fleet.CoopGuestMirrorHandle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexOutpostNativeLifecycleTest {
    @Test void paidMaterialsSurviveDisconnectionAndBuildOneNativeStationThenReturnOnlyItsOwnersLocker() throws Exception {
        try (var dependencies = new NexFleetDispatchFixture()) {
            var host = new World(dependencies);
            var guest = new World(dependencies);
            host.use();
            CoopGuestMirrorHandle.publish("A",host.fleet);
            var ledger = new CareerTransfers(host.save,"host");
            var orders = new NexPersonalOutposts(host.sector,"H",ledger);
            orders.observe("A",Map.of("outpostBuildSite",host.ore.getId()));
            var quote = orders.cards("A").get(0);
            assertEquals("前哨站、材料或现场状态已变化",orders.execute("B",quote,"build"));
            assertEquals("已登记个人前哨施工",orders.execute("A",quote,"build"));
            orders.advance();
            var originalDebits = ledger.pending("A");
            assertEquals(5,originalDebits.size());

            guest.use();
            var checkout = new CareerTransfers(guest.save,"guest");
            for (var debit : originalDebits) {
                assertEquals("APPLIED",checkout.apply("A",debit,guest.fleet),debit.kind());
                ledger.acknowledge("A",debit.id(),"APPLIED");
            }
            assertEquals(80f,guest.hold.amount(Commodities.SUPPLIES));
            assertEquals(100f,guest.hold.amount(Commodities.CREW));

            host.use();
            CoopGuestMirrorHandle.clearIfSame("A",host.fleet);
            orders = new NexPersonalOutposts(host.sector,"H",new CareerTransfers(host.save,"host"));
            orders.advance();
            assertTrue(host.markets.isEmpty());
            assertTrue(ledger.pending("A").isEmpty(),"an absent mirror cannot cancel an already paid construction");
            assertEquals("等待原建造点材料回执",orders.cards("A").get(0).state());
            CoopGuestMirrorHandle.publish("A",host.fleet);
            orders.advance();
            orders.advance();
            var market = host.markets.get("nex_outpost_1");
            assertNotNull(market);
            assertEquals(1,host.markets.size());
            assertEquals("A",CoopColonyProvenance.owner(market));
            var station = NexLinkedOutpostIntel.at(market.getPrimaryEntity());
            assertNotNull(station);
            assertFalse(station.replica());
            assertTrue(orders.snapshot("B").isEmpty());
            var savedStation = orders.snapshot("A");
            assertFalse(((List<?>)savedStation.get("stations")).isEmpty());

            guest.use();
            NexPersonalOutposts.mirror(guest.sector,"A",savedStation);
            NexPersonalOutposts.mirror(guest.sector,"A",savedStation);
            var replica = guest.sector.getEntityById(NexLinkedOutpostIntel.replicaId(station.order()));
            assertTrue(NexLinkedOutpostIntel.at(replica).replica());
            assertEquals(1,guest.markets.size());
            guest.target = replica;
            replica.getMarket().getSubmarket(Submarkets.SUBMARKET_STORAGE).getCargo().addCommodity(Commodities.ORE,9);

            host.use();
            orders.observe("A",Map.of("nexOutpostDock",station.order()));
            var teardown = orders.cards("A").get(0);
            assertTrue(teardown.choices().stream().anyMatch(c -> "dismantle".equals(c.id())));
            assertEquals("前哨站、材料或现场状态已变化",orders.execute("B",teardown,"dismantle"));
            assertEquals("已登记本人对前哨站的处置",orders.execute("A",teardown,"dismantle"));
            orders.advance();
            var refund = ledger.pending("A").get(0);
            guest.use();
            assertEquals("APPLIED",checkout.apply("A",refund,guest.fleet));
            assertEquals("APPLIED",checkout.apply("A",refund,guest.fleet));
            assertEquals(9f,guest.hold.amount(Commodities.ORE));
            assertEquals(90f,guest.hold.amount(Commodities.SUPPLIES));
            assertEquals(100f,guest.hold.amount(Commodities.GAMMA_CORE));
            ledger.acknowledge("A",refund.id(),"APPLIED");
            host.use();
            orders.advance();
            assertTrue(host.markets.isEmpty());
            assertTrue(ledger.pending("B").isEmpty());
            var removal = orders.snapshot("A");
            assertEquals(List.of(station.order()),removal.get("lost"));
            guest.use();
            NexPersonalOutposts.mirror(guest.sector,"A",removal);
            NexPersonalOutposts.mirror(guest.sector,"A",savedStation);
            assertTrue(guest.markets.isEmpty());
            assertEquals(9f,guest.hold.amount(Commodities.ORE));
        }
    }

    private static final class World {
        final Map<String,Object> save = new LinkedHashMap<>();
        final Map<String,SectorEntityToken> objects = new LinkedHashMap<>();
        final Map<String,MarketAPI> markets = new LinkedHashMap<>();
        final List<Object> intel = new ArrayList<>();
        final FactionAPI player;
        final SettingsAPI settings;
        final FactoryAPI factory;
        final StarSystemAPI system;
        final SectorAPI sector;
        final AsteroidAPI ore;
        final Hold hold = new Hold();
        final CampaignFleetAPI fleet;
        SectorEntityToken target;

        World(NexFleetDispatchFixture deps) {
            var defaults = Global.getSettings();
            player = deps.factions.get(Factions.PLAYER);
            system = proxy(StarSystemAPI.class,(name,args)->switch (name) {
                case "getId", "getBaseName" -> "outpost-test-system";
                case "getFleets" -> List.of();
                case "addCustomEntity" -> newStation((String)args[0],(String)args[1],(String)args[2]);
                default -> null;
            });
            ore = proxy(AsteroidAPI.class,(name,args)->switch (name) {
                case "getId", "getName" -> "native-asteroid";
                case "getContainingLocation", "getStarSystem" -> system;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> true;
                default -> null;
            });
            objects.put(ore.getId(),ore);
            target = ore;
            for (String id : List.of(Commodities.METALS,Commodities.HEAVY_MACHINERY,Commodities.SUPPLIES,Commodities.GAMMA_CORE,Commodities.CREW))
                hold.goods.put(id,100f);
            var roster = proxy(FleetDataAPI.class,(name,args)->"getMembersListCopy".equals(name) ? List.of() : null);
            fleet = proxy(CampaignFleetAPI.class,(name,args)->switch (name) {
                case "getLocation" -> new Vector2f(12,18);
                case "getContainingLocation" -> system;
                case "getFleetData" -> roster;
                case "getCargo" -> hold.cargo;
                case "isAlive" -> true;
                default -> null;
            });
            var flags = memory(new LinkedHashMap<>());
            var clock = proxy(CampaignClockAPI.class,(name,args)->"getTimestamp".equals(name) ? 1234L : null);
            var economy = proxy(EconomyAPI.class,(name,args)->switch (name) {
                case "getMarket" -> markets.get(args[0]);
                case "getMarketsCopy" -> List.copyOf(markets.values());
                case "addMarket" -> { var market = (MarketAPI)args[0]; markets.put(market.getId(),market); yield null; }
                case "removeMarket" -> { markets.remove(((MarketAPI)args[0]).getId()); yield null; }
                default -> null;
            });
            var directory = proxy(IntelManagerAPI.class,(name,args)->switch (name) {
                case "addIntel" -> { intel.add(args[0]); yield null; }
                case "getIntel" -> args == null ? List.copyOf(intel) : intel.stream().filter(((Class<?>)args[0])::isInstance).toList();
                default -> null;
            });
            var menu = proxy(OptionPanelAPI.class,(name,args)->"hasOption".equals(name) && NexPersonalOutposts.BUILD_OPTION.equals(args[0]));
            var dialog = proxy(InteractionDialogAPI.class,(name,args)->switch (name) {
                case "getInteractionTarget" -> target;
                case "getOptionPanel" -> menu;
                default -> null;
            });
            var ui = proxy(CampaignUIAPI.class,(name,args)->"getCurrentInteractionDialog".equals(name) ? dialog : null);
            sector = proxy(SectorAPI.class,(name,args)->switch (name) {
                case "getClock" -> clock;
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> flags;
                case "getEconomy" -> economy;
                case "getEntityById" -> objects.get(args[0]);
                case "getPlayerFleet" -> fleet;
                case "getFaction", "getPlayerFaction" -> player;
                case "getListenerManager" -> deps.sector.getListenerManager();
                case "getIntelManager" -> directory;
                case "getCampaignUI" -> ui;
                default -> null;
            });
            settings = proxy(SettingsAPI.class,(name,args)->switch (name) {
                case "getInt" -> 20;
                case "getColor" -> java.awt.Color.WHITE;
                case "getString" -> args[args.length-1];
                case "getModManager" -> defaults.getModManager();
                case "loadJSON", "getMergedJSONForMod" -> new org.json.JSONObject();
                case "getMergedSpreadsheetDataForMod", "getJSONArray" -> new org.json.JSONArray();
                default -> null;
            });
            factory = proxy(FactoryAPI.class,(name,args)->switch (name) {
                case "createMarket" -> newMarket((String)args[0],(String)args[1]);
                case "createCargo" -> new Hold().cargo;
                case "createMemory" -> memory(new LinkedHashMap<>());
                default -> null;
            });
        }

        void use() {
            Global.setSettings(settings);
            Global.setFactory(factory);
            Global.setSector(sector);
        }

        SectorEntityToken newStation(String id,String name,String type) {
            var stationMarket = new MarketAPI[1];
            var focus = new SectorEntityToken[1];
            var period = new float[1];
            var where = new Vector2f();
            var orbit = proxy(OrbitAPI.class,(method,args)->"getOrbitalPeriod".equals(method) ? period[0] : null);
            var token = proxy(CustomCampaignEntityAPI.class,(method,args)->switch (method) {
                case "getId" -> id;
                case "getName" -> name;
                case "getCustomEntityType" -> type;
                case "getLocation" -> where;
                case "getStarSystem", "getContainingLocation" -> system;
                case "isAlive" -> true;
                case "getMarket" -> stationMarket[0];
                case "setMarket" -> { stationMarket[0]=(MarketAPI)args[0]; yield null; }
                case "getOrbit" -> orbit;
                case "getOrbitFocus" -> focus[0];
                case "setCircularOrbitPointingDown" -> { focus[0]=(SectorEntityToken)args[0]; where.x=(Float)args[2]; period[0]=(Float)args[3]; yield null; }
                default -> null;
            });
            objects.put(id,token);
            return token;
        }

        MarketAPI newMarket(String id,String name) {
            var flags = memory(new LinkedHashMap<>());
            var center = new SectorEntityToken[1];
            var locker = new Hold();
            var storage = new StoragePlugin();
            storage.setCargo(locker.cargo);
            var submarket = proxy(SubmarketAPI.class,(method,args)->switch (method) {
                case "getPlugin" -> storage;
                case "getCargo" -> locker.cargo;
                default -> null;
            });
            var industry = proxy(Industry.class,(method,args)->null);
            return proxy(MarketAPI.class,(method,args)->switch (method) {
                case "getId" -> id;
                case "getName" -> name;
                case "getFaction" -> player;
                case "getFactionId" -> Factions.PLAYER;
                case "getMemoryWithoutUpdate" -> flags;
                case "getPrimaryEntity" -> center[0];
                case "setPrimaryEntity" -> { center[0]=(SectorEntityToken)args[0]; yield null; }
                case "getSubmarket" -> submarket;
                case "getIndustry" -> industry;
                default -> null;
            });
        }
    }

    private static final class Hold {
        final Map<String,Float> goods = new LinkedHashMap<>();
        final MutableValue credits = new MutableValue(0);
        final CargoAPI cargo = proxy(CargoAPI.class,(name,args)->switch (name) {
            case "getCommodityQuantity" -> amount((String)args[0]);
            case "getCrew" -> (int)amount(Commodities.CREW);
            case "getCredits" -> credits;
            case "addCommodity" -> { goods.merge((String)args[0],(Float)args[1],Float::sum); yield null; }
            case "removeCommodity" -> { goods.merge((String)args[0],-(Float)args[1],Float::sum); yield null; }
            case "clear" -> { goods.clear(); yield null; }
            case "createCopy" -> { var copy=new Hold(); copy.goods.putAll(goods); yield copy.cargo; }
            case "getStacksCopy" -> goods.entrySet().stream().map(row -> proxy(CargoStackAPI.class,(key,unused)->switch (key) {
                case "getCommodityId", "getData" -> row.getKey();
                case "getSize" -> row.getValue();
                case "getType" -> CargoAPI.CargoItemType.RESOURCES;
                case "isCommodityStack" -> true;
                default -> null;
            })).toList();
            case "addAll" -> {
                for (var stack : ((CargoAPI)args[0]).getStacksCopy()) goods.merge(stack.getCommodityId(),stack.getSize(),Float::sum);
                yield null;
            }
            default -> null;
        });

        float amount(String id) { return goods.getOrDefault(id,0f); }
    }
}
