package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.campaign.events.CampaignEventManagerAPI;
import com.fs.starfarer.api.campaign.events.CampaignEventTarget;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.impl.campaign.econ.RecentUnrest;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseIntel;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.AllianceManager;
import exerelin.campaign.diplomacy.DiplomacyTraits;
import exerelin.campaign.events.covertops.SecurityAlertEvent;
import exerelin.campaign.fleets.InvasionFleetManager;
import exerelin.utilities.NexConfig;
import org.json.JSONArray;
import org.json.JSONObject;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;

final class NexFleetDispatchFixture implements AutoCloseable {
    private final SettingsAPI previousSettings = Global.getSettings();
    private final FactoryAPI previousFactory = Global.getFactory();
    private final SectorAPI previousSector = Global.getSector();
    private final float oldCost;
    private final int oldStabilizeEffect;
    private final boolean oldVictory;
    final Map<String,Object> save = new LinkedHashMap<>();
    final Map<String,MarketAPI> markets = new LinkedHashMap<>();
    final Map<String,SectorEntityToken> entities = new LinkedHashMap<>();
    final List<StarSystemAPI> systems = new ArrayList<>();
    final Map<MarketAPI,RecentUnrest> unrest = new HashMap<>();
    final Map<MarketAPI,SecurityAlertEvent> alerts = new HashMap<>();
    final Map<MarketAPI,String> marketOwners = new HashMap<>();
    final Map<MarketAPI,Float> stabilityValues = new HashMap<>();
    final Map<MarketAPI,Map<String,Industry>> additionalIndustries = new HashMap<>();
    final Map<MarketAPI,Map<String,CommodityOnMarketAPI>> commodities = new HashMap<>();
    final Map<MarketAPI,Map<String,MarketConditionAPI>> extraConditions = new HashMap<>();
    final Map<MarketAPI,List<PersonAPI>> peopleAtPort = new HashMap<>();
    final java.util.Set<MarketAPI> retired = new HashSet<>();
    final Map<String,FactionAPI> factions = new HashMap<>();
    final Map<String,String> enemies = new HashMap<>();
    final List<EveryFrameScript> scripts = new ArrayList<>();
    final List<Object> intel = new ArrayList<>();
    final SectorAPI sector;
    final StarSystemAPI system;
    final InvasionFleetManager stock;
    CareerTransfers book;
    NexPersonalDispatches dispatches;
    long time = 100_000L;
    int month=1;
    String diplomaticWinner;
    float victoryPopulationFraction = 100f;
    Function<FactionAPI,PersonAPI> createPerson=faction -> null;

    NexFleetDispatchFixture() throws Exception {
        this(null);
    }

    NexFleetDispatchFixture(JSONObject agentConfig) throws Exception {
        var config = new JSONObject("""
                {"events":[],"builtInFactions":["neutral"],"enableVictory":false,"actions":{},"milestones":{},
                 "namesByAlignment":{},"prefixes":{"common":[]},"staticNames":{},"traits":[]}
                """);
        var ground = new JSONObject("""
                {"industries":{},"conditions":{},"abilities":{},"plugins":{},"natoAlphabet":["Alpha","Bravo","Charlie"],"unitTypes":{
                   "militia":{"name":"Militia","type":"MILITIA","strength":0.4,"personnel":{"commodityId":"crew","crewReplacerJobId":""}},
                   "marine":{"name":"Marines","type":"MARINE","strength":1,"personnel":{"commodityId":"marines","crewReplacerJobId":""}},
                   "heavy":{"name":"Heavy","type":"HEAVY","strength":5.5,"personnel":{"commodityId":"marines","crewReplacerJobId":""},
                            "equipment":{"commodityId":"hand_weapons","crewReplacerJobId":""}}
                 }}
                """);
        var mods = proxy(ModManagerAPI.class, (key, args) -> switch (key) {
            case "isModEnabled" -> List.of("nexerelin", "MagicLib", "lw_lazylib").contains(args[0]);
            case "getModSpec" -> proxy(ModSpecAPI.class, (name, unused) -> "getVersion".equals(name)
                    ? switch ((String) args[0]) { case "nexerelin" -> "0.12.2d"; case "MagicLib" -> "1.5.6"; default -> "3.0.0"; }
                    : null);
            default -> null;
        });
        Global.setSettings(proxy(SettingsAPI.class, (key,args) -> switch (key) {
            case "getMergedJSONForMod", "loadJSON" -> {
                if (args[0].toString().endsWith("groundBattleDefs.json")) yield ground;
                yield agentConfig!=null && args[0].toString().endsWith("agentConfig.json") ? agentConfig : config;
            }
            case "getJSONArray", "getMergedSpreadsheetDataForMod" -> new JSONArray();
            case "getSortedAbilityIds" -> List.of();
            case "getModManager" -> mods;
            case "getScriptClassLoader" -> getClass().getClassLoader();
            case "getColor" -> Color.WHITE;
            case "getString" -> "Dispatch";
            case "getFloat" -> switch ((String)args[0]) {
                case "nex_fleetRequestMaxFP" -> 1200f;
                case "nex_sizeFractionForVictory" -> victoryPopulationFraction;
                default -> 100f;
            };
            case "getCommoditySpec" -> proxy(CommoditySpecAPI.class, (name,unused) -> switch (name) {
                case "getBasePrice" -> 40f;
                case "getId", "getName" -> args[0];
                default -> null;
            });
            default -> null;
        }));
        Global.setFactory(proxy(FactoryAPI.class, (key,args) -> "createMemory".equals(key) ? memory(new HashMap<>()) : null));
        var doctrine = proxy(FactionDoctrineAPI.class, (key,args) -> null);
        for (String id : List.of(Factions.PLAYER, Factions.HEGEMONY, Factions.TRITACHYON, Factions.DIKTAT,
                Factions.PIRATES,Factions.NEUTRAL,Factions.INDEPENDENT,Factions.LUDDIC_PATH)) {
            var marks = memory(new HashMap<>(Map.of(DiplomacyTraits.MEM_KEY_RANDOM_TRAITS,new ArrayList<String>())));
            factions.put(id, proxy(FactionAPI.class, (key,args) -> switch (key) {
                case "getId", "getDisplayName", "getDisplayNameWithArticle", "getPersonNamePrefix", "getFleetTypeName" -> id;
                case "getMemoryWithoutUpdate" -> marks;
                case "getRelationshipLevel" -> RepLevel.NEUTRAL;
                case "isAtBest" -> diplomaticWinner != null && !id.equals(diplomaticWinner);
                case "createRandomPerson" -> createPerson.apply(factions.get(id));
                case "isHostileTo" -> {
                    String other=args[0] instanceof FactionAPI faction ? faction.getId() : (String)args[0];
                    yield other!=null && other.equals(enemies.get(id));
                }
                case "getDoctrine" -> doctrine;
                case "getApproximateMaxFPPerFleet" -> 200f;
                case "isPlayerFaction" -> Factions.PLAYER.equals(id);
                case "isNeutralFaction" -> Factions.NEUTRAL.equals(id);
                default -> null;
            }));
        }
        var worldMemory = memory(new HashMap<>());
        var clock = proxy(CampaignClockAPI.class, (key,args) -> switch (key) {
            case "getTimestamp" -> time;
            case "convertToDays" -> args[0];
            case "getElapsedDaysSince" -> (float)(time-(long)args[0]);
            case "getCycle" -> 206;
            case "getMonth" -> month;
            default -> null;
        });
        var economy = proxy(EconomyAPI.class, (key,args) -> switch (key) {
            case "getMarkets" -> markets.values().stream().filter(m -> m.getContainingLocation() == args[0]).toList();
            case "getMarketsCopy" -> new ArrayList<>(markets.values());
            case "getMarket" -> markets.get(args[0]);
            case "addMarket" -> { var market=(MarketAPI)args[0];markets.put(market.getId(),market);yield null; }
            default -> null;
        });
        var intelManager = proxy(IntelManagerAPI.class, (key,args) -> switch (key) {
            case "hasIntel" -> intel.contains(args[0]);
            case "getIntel" -> args == null || args.length == 0 ? new ArrayList<>(intel)
                    : intel.stream().filter(((Class<?>) args[0])::isInstance).toList();
            case "addIntel" -> {
                if (args[0] instanceof PirateBaseIntel base && args.length>1 && base.getPlayerVisibleTimestamp()==null)
                    base.setPlayerVisibleTimestamp(time);
                if (args[0] instanceof exerelin.campaign.intel.VictoryIntel victory && victory.getPlayerVisibleTimestamp()==null)
                    victory.setPlayerVisibleTimestamp(time);
                intel.add(args[0]);
                yield null;
            }
            case "queueIntel" -> { intel.add(args[0]); yield null; }
            case "removeIntel" -> { intel.remove(args[0]); yield null; }
            default -> null;
        });
        var events = proxy(CampaignEventManagerAPI.class,(key,args) -> switch (key) {
            case "getOngoingEvent" -> alerts.get(((CampaignEventTarget)args[0]).getMarket());
            case "startEvent" -> alerts.computeIfAbsent(((CampaignEventTarget)args[0]).getMarket(),unused -> new SecurityAlertEvent());
            default -> null;
        });
        var character = proxy(CharacterDataAPI.class, (key,args) -> "getMemoryWithoutUpdate".equals(key) ? worldMemory : null);
        var playerStats=new MutableStat(1f);
        var playerDynamic=proxy(DynamicStatsAPI.class,(key,args) -> "getStat".equals(key) ? playerStats : null);
        var stats=proxy(MutableCharacterStatsAPI.class,(key,args) -> "getDynamic".equals(key) ? playerDynamic : null);
        var outside = proxy(LocationAPI.class, (key,args) -> null);
        LocationAPI[] hyper=new LocationAPI[1];
        hyper[0]=proxy(LocationAPI.class,(key,args) -> switch (key) {
            case "isHyperspace" -> true;
            case "createToken" -> waypoint(hyper[0],(Vector2f)args[0]);
            default -> null;
        });
        var hostCargo = proxy(CargoAPI.class,(key,args)->null);
        var fleetDynamic = proxy(DynamicStatsAPI.class,(key,args)->switch (key) {
            case "getStat" -> new MutableStat(1f);
            case "getMod" -> new StatBonus();
            default -> null;
        });
        var hostStats = proxy(MutableFleetStatsAPI.class,(key,args)->"getDynamic".equals(key) ? fleetDynamic : null);
        var host = proxy(CampaignFleetAPI.class,(key,args)->switch (key) {
            case "isAlive" -> true;
            case "getContainingLocation" -> outside;
            case "getCargo" -> hostCargo;
            case "getStats" -> hostStats;
            default -> null;
        });
        sector = proxy(SectorAPI.class, (key,args) -> switch (key) {
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate", "getPlayerMemoryWithoutUpdate" -> worldMemory;
            case "getCharacterData" -> character;
            case "getFaction" -> factions.get(args[0]);
            case "getAllFactions" -> new ArrayList<>(factions.values());
            case "getPlayerFaction" -> factions.get(Factions.PLAYER);
            case "getPlayerFleet" -> host;
            case "getPlayerStats" -> stats;
            case "adjustPlayerReputation" -> new ReputationActionResponsePlugin.ReputationAdjustmentResult(0);
            case "getEconomy" -> economy;
            case "getHyperspace" -> hyper[0];
            case "getStarSystems" -> systems;
            case "getEntityById" -> entities.get(args[0]);
            case "getIntelManager" -> intelManager;
            case "getEventManager" -> events;
            case "getClock" -> clock;
            case "getCampaignUI" -> proxy(CampaignUIAPI.class, (method, unused) -> null);
            case "getPluginPicker" -> proxy(PluginPickerAPI.class, (method, unused) -> null);
            case "getGenericPlugins" -> proxy(GenericPluginManagerAPI.class, (method, unused) -> null);
            case "getScripts" -> scripts;
            case "getListenerManager" -> proxy(com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI.class,
                    (method, unused) -> "getListeners".equals(method) ? List.of() : null);
            case "addScript" -> { scripts.add((EveryFrameScript)args[0]); yield null; }
            case "removeScript" -> { scripts.remove(args[0]); yield null; }
            default -> null;
        });
        Global.setSector(sector);
        system = system("original-system");
        systems.add(system);
        oldCost = NexConfig.fleetRequestCostPerFP;
        oldStabilizeEffect = NexConfig.stabilizePackageEffect;
        oldVictory = NexConfig.enableVictory;
        NexConfig.fleetRequestCostPerFP = 100f;
        NexConfig.stabilizePackageEffect = 3;
        NexConfig.enableVictory = false;
        AllianceManager.create();
        new NexCollectivePeaceTest.CampaignFactions().install(save,factions.keySet());
        new NexCollectivePeaceTest.CampaignDiplomacy(save);
        stock = InvasionFleetManager.create();
        stock.modifyFleetRequestStock(600 - (int)stock.getFleetRequestStock());
        var contracts = CareerBoard.table(save,"commissions");
        for (String actor : List.of("A", "B")) {
            CoopGuestMirrorHandle.publish(actor, fleet(outside));
            contracts.put(actor, json(Map.of("faction", Factions.HEGEMONY)));
        }
        reload();
    }

    private CampaignFleetAPI fleet(LocationAPI location) {
        return proxy(CampaignFleetAPI.class, (key,args) -> switch (key) {
            case "isAlive" -> true;
            case "getContainingLocation" -> location;
            default -> null;
        });
    }

    private SectorEntityToken waypoint(LocationAPI location,Vector2f point) {
        var marks=memory(new HashMap<>());
        var position=point==null ? new Vector2f() : point;
        return proxy(SectorEntityToken.class,(key,args) -> switch (key) {
            case "getLocation", "getLocationInHyperspace" -> position;
            case "getContainingLocation" -> location;
            case "getStarSystem" -> location instanceof StarSystemAPI system ? system : null;
            case "isInHyperspace" -> location.isHyperspace();
            case "isAlive" -> true;
            case "getMemoryWithoutUpdate" -> marks;
            default -> null;
        });
    }

    StarSystemAPI system(String id) {
        StarSystemAPI[] reference = new StarSystemAPI[1];
        var marks = memory(new HashMap<>());
        var point = new Vector2f(100, 0);
        var center = proxy(SectorEntityToken.class, (key,args) -> switch (key) {
            case "getName", "getId" -> id;
            case "getLocation", "getLocationInHyperspace" -> point;
            case "getContainingLocation", "getStarSystem" -> reference[0];
            case "isSystemCenter" -> true;
            case "getMemoryWithoutUpdate" -> marks;
            default -> null;
        });
        var gate = proxy(JumpPointAPI.class, (key,args) -> switch (key) {
            case "getLocation", "getLocationInHyperspace" -> point;
            case "getContainingLocation", "getStarSystem" -> reference[0];
            case "getMemoryWithoutUpdate" -> marks;
            default -> null;
        });
        reference[0] = proxy(StarSystemAPI.class, (key,args) -> switch (key) {
            case "getId", "getName", "getNameWithLowercaseTypeShort" -> id;
            case "getCenter", "getHyperspaceAnchor" -> center;
            case "getLocation" -> point;
            case "createToken" -> waypoint(reference[0],(Vector2f)args[0]);
            case "addEntity" -> { ((SectorEntityToken)args[0]).setContainingLocation(reference[0]); yield null; }
            case "getEntities" -> args[0] == JumpPointAPI.class ? List.of(gate) : List.of();
            case "getFleets", "getEntitiesWithTag" -> List.of();
            case "getPlanets" -> entities.values().stream().filter(PlanetAPI.class::isInstance).map(PlanetAPI.class::cast)
                    .filter(p -> p.getContainingLocation()==reference[0]).toList();
            case "getEntityById" -> entities.get(args[0]);
            case "getMemoryWithoutUpdate" -> marks;
            default -> null;
        });
        entities.put(id,center);
        return reference[0];
    }

    MarketAPI port(String id,String factionId,boolean working) {
        return port(id,factionId,4,working);
    }

    MarketAPI port(String id,String factionId,int size,boolean working) {
        return port(id,factionId,size,working,system);
    }

    MarketAPI port(String id,String factionId,int size,boolean working,StarSystemAPI system) {
        var marks = memory(new HashMap<>());
        var conditions = new HashSet<>(List.of(Conditions.RECENT_UNREST));
        var disturbance = new RecentUnrest();
        var recent = proxy(MarketConditionAPI.class, (key,args) -> "getPlugin".equals(key) ? disturbance : null);
        MarketAPI[] reference = new MarketAPI[1];
        var location = new Vector2f(400, 50);
        var site = proxy(SectorEntityToken.class, (key,args) -> switch (key) {
            case "getId", "getName" -> id;
            case "getLocation", "getLocationInHyperspace" -> location;
            case "getContainingLocation", "getStarSystem" -> system;
            case "getFaction" -> factions.get(marketOwners.getOrDefault(reference[0],factionId));
            case "getMarket" -> reference[0];
            case "getMemoryWithoutUpdate" -> marks;
            case "isAlive" -> true;
            default -> null;
        });
        var spaceportSpec = proxy(IndustrySpecAPI.class, (key,args) -> switch (key) {
            case "getId" -> "spaceport";
            case "hasTag" -> Industries.TAG_SPACEPORT.equals(args[0]);
            default -> null;
        });
        var spaceport = proxy(Industry.class, (key,args) -> switch (key) {
            case "getId" -> Industries.SPACEPORT;
            case "getSpec" -> spaceportSpec;
            case "getMarket" -> reference[0];
            default -> null;
        });
        var dynamic = proxy(DynamicStatsAPI.class, (key,args) -> "getMod".equals(key) ? new StatBonus() : null);
        var stats = proxy(MutableMarketStatsAPI.class, (key,args) -> "getDynamic".equals(key) ? dynamic : null);
        var stability=new MutableStatWithTempMods(5f);
        var entry = proxy(CommDirectoryEntryAPI.class, (key,args) -> null);
        var directory = proxy(CommDirectoryAPI.class, (key,args) -> "getEntryForPerson".equals(key)
                && peopleAtPort.getOrDefault(reference[0],List.of()).contains(args[0]) ? entry : null);
        reference[0] = proxy(MarketAPI.class, (key,args) -> switch (key) {
            case "getId", "getName" -> id;
            case "getFactionId" -> marketOwners.getOrDefault(reference[0],factionId);
            case "getFaction" -> factions.get(marketOwners.getOrDefault(reference[0],factionId));
            case "isInEconomy" -> !retired.contains(reference[0]);
            case "getConnectedEntities" -> java.util.Set.of(site);
            case "isPlayerOwned" -> Factions.PLAYER.equals(factionId);
            case "getContainingLocation", "getStarSystem" -> system;
            case "getLocationInHyperspace" -> location;
            case "getPrimaryEntity" -> site;
            case "getPeopleCopy" -> new ArrayList<>(peopleAtPort.getOrDefault(reference[0],List.of()));
            case "getCommDirectory" -> directory;
            case "getMemoryWithoutUpdate" -> marks;
            case "getSize" -> size;
            case "getTariff" -> new MutableStat(.3f);
            case "getStabilityValue" -> stabilityValues.getOrDefault(reference[0],5f);
            case "getStability" -> stability;
            case "getIndustries" -> {
                var all=new ArrayList<>(additionalIndustries.get(reference[0]).values());
                if (working) all.add(spaceport);
                yield all;
            }
            case "getIndustry" -> working && Industries.SPACEPORT.equals(args[0]) ? spaceport : additionalIndustries.get(reference[0]).get(args[0]);
            case "getAllCommodities" -> new ArrayList<>(commodities.get(reference[0]).values());
            case "getCommodityData" -> commodities.get(reference[0]).get(args[0]);
            case "getStats" -> stats;
            case "hasCondition" -> conditions.contains(args[0]) || extraConditions.get(reference[0]).containsKey(args[0]);
            case "getCondition" -> Conditions.RECENT_UNREST.equals(args[0]) ? recent : extraConditions.get(reference[0]).get(args[0]);
            case "getConditions" -> new ArrayList<>(extraConditions.get(reference[0]).values());
            case "addCondition" -> { conditions.add((String)args[0]); yield args[0]; }
            case "removeCondition" -> { conditions.remove(args[0]); yield null; }
            default -> null;
        });
        additionalIndustries.put(reference[0],new LinkedHashMap<>());
        commodities.put(reference[0],new LinkedHashMap<>());
        extraConditions.put(reference[0],new LinkedHashMap<>());
        disturbance.init(reference[0],recent);
        entities.put(id,site);
        unrest.put(reference[0],disturbance);
        markets.put(id,reference[0]);
        return reference[0];
    }

    void reload() {
        book = new CareerTransfers(save,"H");
        dispatches = new NexPersonalDispatches(sector,"H",book);
    }

    CareerBoard.Card card(String actor,String extension) {
        return dispatches.cards(actor).stream().filter(c -> c.id().startsWith(NexPersonalDispatches.PREFIX+extension))
                .findFirst().orElseThrow();
    }

    CareerBoard.Card target(String actor, NexPersonalDispatches.Kind kind, MarketAPI target) {
        dispatches.execute(actor,card(actor,"select"),kind.name());
        return dispatches.cards(actor).stream().filter(c -> c.id().startsWith(NexPersonalDispatches.PREFIX+"target.")
                && target.getId().equals(c.target())).findFirst().orElseThrow();
    }

    @Override public void close() {
        CoopGuestMirrorHandle.clear();
        NexConfig.fleetRequestCostPerFP = oldCost;
        NexConfig.stabilizePackageEffect = oldStabilizeEffect;
        NexConfig.enableVictory = oldVictory;
        Global.setFactory(previousFactory);
        Global.setSettings(previousSettings);
        Global.setSector(previousSector);
    }
}
