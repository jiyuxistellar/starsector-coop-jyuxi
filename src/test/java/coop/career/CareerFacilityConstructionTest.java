package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.impl.campaign.BaseCampaignObjectivePlugin;
import com.fs.starfarer.api.impl.campaign.CommRelayEntityPlugin;
import com.fs.starfarer.api.impl.campaign.NavBuoyEntityPlugin;
import com.fs.starfarer.api.impl.campaign.SensorArrayEntityPlugin;
import com.fs.starfarer.api.impl.campaign.econ.CommRelayCondition;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Objectives;
import coop.campaign.CoopWorldEntitySpawn;
import coop.campaign.CoopObjectiveCondition;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerFacilityConstructionTest {
    @Test void onlyOneCompetingBuilderPaysAndLateSeatsReceiveEachNativeMakeshiftFacility() {
        var settings = Global.getSettings();
        var previous = Global.getSector();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            for (String type : List.of(Entities.COMM_RELAY_MAKESHIFT,Entities.NAV_BUOY_MAKESHIFT,Entities.SENSOR_ARRAY_MAKESHIFT)) {
                var host = new World();
                Global.setSector(host.sector);
                var original = new Objectives(host.site);
                assertArrayEquals(new int[] {15,30,5},original.getQuantities());
                assertArrayEquals(new String[] {Commodities.HEAVY_MACHINERY,Commodities.METALS,Commodities.RARE_METALS},original.getResources());
                var transfers = new CareerTransfers(host.save,"H");
                var builder = new CareerFacilityConstruction(host.sector,transfers,id -> host.player);
                var a = builder.cards("A").get(0);
                var b = builder.cards("B").get(0);
                assertEquals("已登记设施建造，由本人交付原版材料",builder.execute("B",b,type));
                assertEquals("原稳定点已变化，或其他玩家先提交了建造",builder.execute("A",a,type));
                assertTrue(transfers.pending("A").isEmpty());
                var debit = transfers.pending("B").get(0);
                var ticket = (String)transfers.transport(debit).get("assetAuthority");
                var guest = new World();
                Global.setSector(guest.sector);
                var personal = new CareerTransfers(guest.save,"B");
                assertEquals("REVIEW",personal.applyHosted("A",debit,ticket,guest.player));
                guest.failAfterHeavyMachinery = true;
                assertEquals("WAIT",personal.applyHosted("B",debit,ticket,guest.player));
                assertEquals(85f,guest.inventory.get(Commodities.HEAVY_MACHINERY));
                assertEquals(100f,guest.inventory.get(Commodities.METALS));
                var pending = roundTrip(CareerAssetCheckpoint.portableLedger(guest.sector,"B"));
                var joined = new World();
                joined.inventory.putAll(guest.inventory);
                Global.setSector(joined.sector);
                CareerAssetCheckpoint.prepareRestore(joined.sector,"B",CareerAssetCheckpoint.validate(pending,"B")).run();
                var replay = new CareerTransfers(joined.save,"B");
                assertEquals("APPLIED",replay.applyHosted("B",debit,ticket,joined.player));
                assertEquals("APPLIED",replay.applyHosted("B",debit,ticket,joined.player));
                assertEquals(85f,joined.inventory.get(Commodities.HEAVY_MACHINERY));
                assertEquals(70f,joined.inventory.get(Commodities.METALS));
                assertEquals(95f,joined.inventory.get(Commodities.RARE_METALS));

                Global.setSector(host.sector);
                assertEquals(1,transfers.acceptCheckpoint("B",roundTrip(CareerAssetCheckpoint.portableLedger(joined.sector,"B"))));
                builder = new CareerFacilityConstruction(host.sector,new CareerTransfers(host.save,"H"),id -> host.player);
                builder.advance();
                assertNull(host.sector.getEntityById("original-stable-point"));
                var built = host.sector.getEntityById("stock-constructed");
                assertEquals(type,built.getCustomEntityType());
                assertSame(host.site,built.getMemoryWithoutUpdate().get("$originalStableLocation"));
                assertEquals(new Vector2f(50f,70f),built.getLocation());
                assertEquals(100f,host.inventory.get(Commodities.METALS));
                assertTrue(builder.cards("A").isEmpty());
                var snapshot = builder.snapshot(host.player);
                assertEquals(1,snapshot.size());
                var spawn = CoopWorldEntitySpawn.decode(snapshot.get(0).spawn());
                var condition = CoopObjectiveCondition.decode(snapshot.get(0).condition());
                for (var world : List.of(joined,new World())) {
                    Global.setSector(world.sector);
                    CareerFacilityConstruction.applySnapshot(world.sector,spawn,condition);
                    CareerFacilityConstruction.applySnapshot(world.sector,spawn,condition);
                    var replica = world.sector.getEntityById(spawn.coopEntityId());
                    assertNotNull(replica);
                    assertEquals(1,world.entities.size());
                    assertEquals(type,replica.getCustomEntityType());
                    assertEquals(built.getLocation(),replica.getLocation());
                    assertSame(world.site,replica.getMemoryWithoutUpdate().get("$originalStableLocation"));
                    world.verifyNativeBonus(replica,type);
                }
            }
        } finally {
            Global.setSettings(settings);
            Global.setSector(previous);
        }
    }

    private static Map<String,Object> roundTrip(Map<String,Object> fields) {
        return CoopJson.parseObject(CoopNexCommandLedger.json(fields));
    }

    static final class World {
        final Map<String,Object> save = new HashMap<>();
        final Map<String,CustomCampaignEntityAPI> entities = new HashMap<>();
        final Map<String,Float> inventory = new HashMap<>(Map.of(Commodities.HEAVY_MACHINERY,100f,Commodities.METALS,100f,Commodities.RARE_METALS,100f));
        final FactionAPI playerFaction = proxy(FactionAPI.class,(method,args) -> switch (method) {
            case "getId" -> Factions.PLAYER;
            case "isPlayerFaction" -> true;
            default -> null;
        });
        final FactionAPI neutral = proxy(FactionAPI.class,(method,args) -> "getId".equals(method) ? Factions.NEUTRAL : null);
        final StarSystemAPI location = proxy(StarSystemAPI.class,this::system);
        final StatBonus navigation = new StatBonus(), sensors = new StatBonus();
        final List<Object> objectiveListeners = new ArrayList<>();
        long day = 40L;
        final CampaignClockAPI clock = proxy(CampaignClockAPI.class,(method,args) -> switch (method) {
            case "getTimestamp" -> day;
            case "getElapsedDaysSince" -> (float)(day-(Long)args[0]);
            default -> null;
        });
        final ListenerManagerAPI listeners = proxy(ListenerManagerAPI.class,
                (method,args) -> "getListeners".equals(method) ? objectiveListeners : null);
        final EconomyAPI economy = proxy(EconomyAPI.class,(method,args) -> "getMarkets".equals(method) ? List.of() : null);
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class,(method,args) -> null);
        final MutableFleetStatsAPI fleetStats = proxy(MutableFleetStatsAPI.class,(method,args) -> switch (method) {
            case "getFleetwideMaxBurnMod" -> navigation;
            case "getSensorRangeMod" -> sensors;
            case "addTemporaryModFlat" -> { ((StatBonus)args[4]).modifyFlat((String)args[1],(Float)args[3]); yield null; }
            default -> null;
        });
        boolean failAfterHeavyMachinery;
        final CargoAPI cargo = proxy(CargoAPI.class,(method,args) -> switch (method) {
            case "getCommodityQuantity" -> inventory.getOrDefault(args[0],0f);
            case "addCommodity" -> { inventory.merge((String)args[0],(Float)args[1],Float::sum); yield null; }
            case "removeCommodity" -> {
                inventory.merge((String)args[0],-(Float)args[1],Float::sum);
                if (failAfterHeavyMachinery) {
                    failAfterHeavyMachinery=false;
                    throw new IllegalStateException("test interruption after first facility material");
                }
                yield null;
            }
            default -> null;
        });
        final FleetDataAPI fleetData = proxy(FleetDataAPI.class,(method,args) -> null);
        final CampaignFleetAPI player = proxy(CampaignFleetAPI.class,(method,args) -> switch (method) {
            case "getCargo" -> cargo;
            case "getFaction" -> playerFaction;
            case "getFleetData" -> fleetData;
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(55f,75f);
            case "getStats" -> fleetStats;
            case "isAlive" -> true;
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class,(method,args) -> switch (method) {
            case "getPlayerFleet" -> player;
            case "getPlayerFaction" -> playerFaction;
            case "getFaction" -> Factions.PLAYER.equals(args[0]) ? playerFaction : neutral;
            case "getEconomy" -> economy;
            case "getClock" -> clock;
            case "getCampaignUI" -> ui;
            case "getListenerManager" -> listeners;
            case "getPersistentData" -> save;
            case "getAllLocations", "getStarSystems" -> List.of(location);
            case "getEntityById" -> entities.get(args[0]);
            default -> null;
        });
        final CustomCampaignEntityAPI site = add("original-stable-point",Entities.STABLE_LOCATION,Factions.NEUTRAL);

        World() { site.setLocation(50f,70f); }

        private Object system(String method,Object[] args) {
            return switch (method) {
                case "getId" -> "facility-system";
                case "getAllEntities", "getCustomEntities" -> new ArrayList<>(entities.values());
                case "getEntitiesWithTag" -> entities.values().stream().filter(entity -> entity.hasTag((String)args[0])).toList();
                case "getEntityById" -> entities.get(args[0]);
                case "getFleets" -> List.of(player);
                case "removeEntity" -> { entities.remove(((SectorEntityToken)args[0]).getId()); yield null; }
                case "addCustomEntity" -> add(args[0] == null ? "stock-constructed" : (String)args[0],(String)args[2],(String)args[3]);
                default -> null;
            };
        }

        CustomCampaignEntityAPI add(String id,String type,String faction) {
            var memory = nativeMemory();
            var coordinates = new Vector2f();
            BaseCampaignObjectivePlugin plugin = switch (type) {
                case Entities.COMM_RELAY_MAKESHIFT -> new CommRelayEntityPlugin();
                case Entities.NAV_BUOY_MAKESHIFT -> new NavBuoyEntityPlugin();
                case Entities.SENSOR_ARRAY_MAKESHIFT -> new SensorArrayEntityPlugin();
                default -> null;
            };
            var entity = proxy(CustomCampaignEntityAPI.class,(method,args) -> switch (method) {
                case "getId" -> id;
                case "getCustomEntityType" -> type;
                case "getCustomPlugin" -> plugin;
                case "getFaction" -> Factions.PLAYER.equals(faction) ? playerFaction : neutral;
                case "getMemoryWithoutUpdate" -> memory;
                case "getLocation" -> coordinates;
                case "getContainingLocation" -> location;
                case "hasTag" -> plugin == null ? Tags.STABLE_LOCATION.equals(args[0])
                        : Tags.OBJECTIVE.equals(args[0]) || Tags.MAKESHIFT.equals(args[0])
                        || Entities.COMM_RELAY_MAKESHIFT.equals(type) && Tags.COMM_RELAY.equals(args[0]);
                case "setLocation" -> { coordinates.set((Float)args[0],(Float)args[1]); yield null; }
                case "isAlive" -> true;
                default -> null;
            });
            if (plugin != null) plugin.init(entity,null);
            entities.put(id,entity);
            return entity;
        }

        MemoryAPI nativeMemory() {
            var flags = new HashMap<String,Object>();
            var expiry = new HashMap<String,Float>();
            return proxy(MemoryAPI.class,(method,args) -> {
                String key = (String)args[0];
                if (expiry.containsKey(key) && expiry.get(key) <= day) {
                    expiry.remove(key);
                    flags.remove(key);
                }
                return switch (method) {
                    case "get", "getString" -> flags.get(key);
                    case "getBoolean" -> Boolean.TRUE.equals(flags.get(key));
                    case "contains" -> flags.containsKey(key);
                    case "getExpire" -> expiry.containsKey(key) ? expiry.get(key) - day : -1f;
                    case "set" -> {
                        flags.put(key,args[1]);
                        if (args.length == 3 && (Float)args[2] > 0f) expiry.put(key,day + (Float)args[2]);
                        else expiry.remove(key);
                        yield null;
                    }
                    case "unset" -> { flags.remove(key); expiry.remove(key); yield null; }
                    default -> null;
                };
            });
        }

        void verifyNativeBonus(SectorEntityToken entity,String type) {
            switch (type) {
                case Entities.NAV_BUOY_MAKESHIFT -> {
                    ((NavBuoyEntityPlugin)entity.getCustomPlugin()).advance(1f);
                    assertEquals(NavBuoyEntityPlugin.NAV_BONUS_MAKESHIFT,navigation.getFlatBonus("nav_buoy").value);
                }
                case Entities.SENSOR_ARRAY_MAKESHIFT -> {
                    ((SensorArrayEntityPlugin)entity.getCustomPlugin()).advance(1f);
                    assertEquals(SensorArrayEntityPlugin.SENSOR_BONUS_MAKESHIFT,sensors.getFlatBonus("sensor_array").value);
                }
                case Entities.COMM_RELAY_MAKESHIFT -> {
                    var stability = new MutableStatWithTempMods(0f);
                    var market = proxy(MarketAPI.class,(method,args) -> switch (method) {
                        case "getFaction" -> playerFaction;
                        case "getContainingLocation" -> location;
                        case "getStability" -> stability;
                        default -> null;
                    });
                    var condition = new CommRelayCondition();
                    condition.init(market,null);
                    condition.getRelays().add(entity);
                    condition.apply("native relay");
                    assertEquals(CommRelayCondition.MAKESHIFT_COMM_RELAY_BONUS,stability.getModifiedValue());
                }
                default -> fail("unexpected native facility");
            }
        }
    }
}
