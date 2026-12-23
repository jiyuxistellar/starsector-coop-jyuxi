package coop.career;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.ShipRolePick;
import com.fs.starfarer.api.campaign.comm.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.hub.*;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import exerelin.campaign.SectorManager;
import exerelin.campaign.intel.missions.remnant.RemnantLostScientist;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.*;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexScientistJourneyTest {
    @ParameterizedTest
    @CsvSource({"dissonant,paper", "dissonant,destroyed", "dissonant,withhold",
            "towering,paper", "towering,destroyed", "towering,withhold"})
    void originalContactTheAcademyAndTheExactPaperRecipientAcrossReload(String recipient,String ending) throws Exception {
        var previous=Global.getSector();
        var settings=Global.getSettings();
        var factory=Global.getFactory();
        try {
            var world = new World();
            var mission = world.nativeOffer();
            var open = new NexPrivateOffers(world.sector,"H",world.book(),world::docked,
                    (actor,original,hub)->world.journey().accept(actor,(RemnantLostScientist)original,hub));
            var observation = new HashMap<String,Object>(Map.of("dockMarket","prism","nexContact","nex_dissonant",
                    "nexContactOffers",List.of(NexMissionWork.LOST_SCIENTIST)));
            open.contact("A",observation);
            assertTrue(open.cards("B").isEmpty());
            var contract = open.cards("A").get(0);
            assertTrue(open.execute("A",contract,"accept").startsWith("已接取"));
            var id = NativeCareerMissions.savedIdentity(world.sector,mission);
            assertEquals("A",world.owners.get(id));
            assertEquals(RemnantLostScientist.Stage.GO_TO_ACADEMY,mission.getCurrentStage());
            assertTrue(world.journey().cards("A").isEmpty());

            world.go("A",world.academySystem,35f);
            var journey = world.journey();
            assertTrue(journey.execute("A",choice(journey,"A"),"ASK").startsWith("已记录"));
            journey=world.journey();
            assertTrue(journey.execute("A",choice(journey,"A"),"SPACER").startsWith("已确认"));
            assertEquals(RemnantLostScientist.Stage.GO_TO_PLANET,mission.getCurrentStage());
            world.go("A",world.remoteSystem,45f);
            journey=world.journey();
            var choice=choice(journey,"A");
            assertFalse(journey.execute("B",choice,"KEEP").startsWith("已封存"));
            assertTrue(journey.execute("A",choice,ending.equals("destroyed") ? "DESTROY" : "KEEP").startsWith("已封存"));
            assertFalse(journey.execute("A",choice,"KEEP").startsWith("已封存"));
            journey=world.journey();
            assertTrue(journey.execute("A",choice(journey,"A"),recipient.equals("towering") ? "INVESTIGATE" : "LEAVE").startsWith("已登记"));
            assertEquals(RemnantLostScientist.Stage.RETURN,mission.getCurrentStage());
            assertEquals(445f,world.responsePoint.x);
            assertEquals(recipient.equals("towering"),mission.getWantCheckOutFleet());
            assertEquals(45f,world.planetPoint.x);

            world.offline.add("A");
            journey=world.journey();
            journey.advance();
            world.now+=49;
            assertTrue(journey.cards("B").isEmpty());
            world.now+=2;
            journey=world.journey();
            assertTrue(journey.execute("B",choice(journey,"B"),"TAKE").startsWith("已接过"));
            assertEquals("B",world.owners.get(id));
            var authority=world.closures();
            assertTrue(authority.cards("A").isEmpty());
            assertTrue(authority.cards("B").isEmpty());

            if (recipient.equals("towering")) world.go("B",world.remoteSystem,world.responsePoint.x);
            else {
                world.go("B",world.sourceSystem,0f);
                world.docks.put("B","prism");
            }
            authority=world.closures();
            var end=authority.cards("B").get(0);
            assertTrue(end.target().startsWith(recipient+"."));
            var wrong=CareerBoard.Card.of(end.id(),end.group(),end.title(),end.detail(),end.owner(),
                    "alternate-receiver",end.state(),end.revision(),end.choices());
            assertFalse(authority.execute("B",wrong,ending).startsWith("已提交"));
            var chapters = CareerBoard.table(world.save, "personalRemnantChapters");
            String priorOwner = ending.equals("paper") ? "B" : "A";
            chapters.put(CareerBoard.hash(priorOwner) + ".fragments", java.util.UUID.randomUUID().toString());
            assertTrue(authority.execute("B",end,ending).startsWith("已提交"));
            assertEquals(RemnantLostScientist.Stage.COMPLETED,mission.getCurrentStage());
            assertTrue(mission.getResult().success);
            assertTrue(world.global.getBoolean("$nex_remLostSci_missionCompleted"));
            var batch=world.book().pending("B");
            assertEquals(ending.equals("paper") ? 1 : 0, batch.stream().filter(e -> "nex_remnant1".equals(e.item())).count());
            assertEquals(ending.equals("paper") ? 90_000 : 45_000, batch.stream().filter(e->"CREDITS".equals(e.kind())).mapToInt(CareerTransfers.Effect::quantity).sum());
            assertEquals(1,batch.stream().filter(e->"STORY".equals(e.kind())).count());
            assertEquals(ending.equals("withhold") ? 1 : 0,batch.stream().filter(e->"REMNANT_LIE".equals(e.kind())).count());
            assertEquals(ending.equals("destroyed") ? 0 : 2,world.book().pending("A").stream().filter(e->NexScientistJourney.ETHOS.equals(e.kind())).count());
            assertTrue(world.book().pending("H").isEmpty());
            authority=world.closures();
            assertFalse(authority.execute("B",end,ending).startsWith("已提交"));
            authority.advance();
            assertEquals(batch,world.book().pending("B"));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setSettings(settings);
            Global.setFactory(factory);
        }
    }

    private static CareerBoard.Card choice(NexScientistJourney journey,String actor) {
        return journey.cards(actor).get(0);
    }

    static final class World {
        final Map<String,Object> save=new HashMap<>();
        final Map<String,String> owners=CareerBoard.table(save,"owners");
        final Map<String,LocationAPI> places=new HashMap<>();
        final Map<String,Vector2f> positions=new HashMap<>();
        final Map<String,CampaignFleetAPI> fleets=new HashMap<>();
        final Map<String,String> docks=new HashMap<>();
        final Map<String,MarketAPI> addedMarkets=new HashMap<>();
        final Map<String,PersonAPI> addedPeople=new HashMap<>();
        final Map<String,WeaponSpecAPI> weaponSpecs=new LinkedHashMap<>();
        final Map<String,CommoditySpecAPI> commoditySpecs=new HashMap<>();
        ShipVariantAPI surplusVariant;
        RepLevel quoteStanding=RepLevel.COOPERATIVE;
        final MemoryAPI global=memory(), contactFlags=memory(), academyFlags=memory(), planetFlags=memory(), responseFlags=memory();
        final MemoryAPI remnantFactionFlags=memory();
        final List<IntelInfoPlugin> intel=new ArrayList<>();
        final ListenerManagerAPI listeners=ApiProxies.listenerManager(new ArrayList<>());
        final Set<String> offline=new HashSet<>();
        final List<SectorEntityToken> remoteEntities=new ArrayList<>();
        final List<SectorEntityToken> debris=new ArrayList<>();
        final Vector2f planetPoint=new Vector2f(45,0), responsePoint=new Vector2f(1500,0);
        final StarSystemAPI sourceSystem=system("prism-system",5000), academySystem=system("Galatia",0), remoteSystem=system("remote",32000);
        final SectorEntityToken entrance=entity("prism",sourceSystem,memory(),new Vector2f());
        final SectorEntityToken academy=entity("station_galatia_academy",academySystem,academyFlags,new Vector2f(35,0));
        final FactionAPI remnants=proxy(FactionAPI.class,(name,args)->switch (name) {
            case "getId" -> Factions.REMNANTS;
            case "getKnownWeapons" -> weaponSpecs.keySet();
            case "getDoctrine" -> proxy(FactionDoctrineAPI.class,(method,args2)->"getWarships".equals(method)?5:1);
            case "pickShip" -> List.of(new ShipRolePick("coop-test-glimmer"));
            case "getMemory", "getMemoryWithoutUpdate" -> remnantFactionFlags;
            default -> null;
        });
        final MarketAPI source=proxy(MarketAPI.class,(name,args)->switch(name) {
            case "getId", "getName" -> "prism";
            case "isInEconomy" -> true;
            case "getPrimaryEntity" -> entrance;
            case "getLocationInHyperspace" -> sourceSystem.getLocation();
            case "getPeopleCopy" -> java.util.stream.Stream.concat(java.util.stream.Stream.of(dissonant()),
                    addedPeople.values().stream().filter(person->person.getMarket()==sourceMarket())).toList();
            case "getCommDirectory" -> proxy(CommDirectoryAPI.class,(m,a)->"getEntryForPerson".equals(m)
                    ? proxy(CommDirectoryEntryAPI.class,(inner,unused)->"getEntryData".equals(inner) ? a[0] : null) : null);
            default -> null;
        });
        final MarketAPI deciv=proxy(MarketAPI.class,(name,args)->switch(name) {
            case "hasCondition" -> Conditions.DECIVILIZED.equals(args[0]) || Conditions.HABITABLE.equals(args[0]);
            case "getConditions" -> List.of(condition(Conditions.DECIVILIZED),condition(Conditions.HABITABLE));
            case "isPlanetConditionMarketOnly" -> true;
            default -> null;
        });
        final PlanetAPI planet=proxy(PlanetAPI.class,(name,args)->switch(name) {
            case "getId", "getName" -> "liu-planet";
            case "getLocation" -> planetPoint;
            case "getLocationInHyperspace" -> remoteSystem.getLocation();
            case "getContainingLocation", "getStarSystem" -> remoteSystem;
            case "getMemoryWithoutUpdate", "getMemory" -> planetFlags;
            case "getMarket" -> deciv;
            case "isAlive", "isPlanet" -> true;
            default -> null;
        });
        final PersonAPI dissonant=person("nex_dissonant",contactFlags);
        final PersonAPI scientist=person("nex_lostScientist",memory());
        final CampaignFleetAPI response=proxy(CampaignFleetAPI.class,(name,args)->switch(name) {
            case "getId", "getName" -> "towering-original";
            case "getContainingLocation", "getStarSystem" -> remoteSystem;
            case "getMemory", "getMemoryWithoutUpdate" -> responseFlags;
            case "getAbilities" -> Map.of();
            case "getLocation" -> responsePoint;
            case "setLocation" -> { responsePoint.set((Float)args[0],(Float)args[1]); yield null; }
            case "isAlive" -> true;
            default -> null;
        });
        final SectorAPI sector;
        PersonMissionSpec spec;
        SalvageEntityGenDataSpec salvageSpec;
        long now=100;

        World() throws Exception {
            for (String actor:List.of("A","B","H")) {
                go(actor,sourceSystem,"H".equals(actor)?1100:0);
                fleets.put(actor,proxy(CampaignFleetAPI.class,(name,args)->switch(name) {
                    case "getId" -> actor;
                    case "isAlive" -> true;
                    case "getContainingLocation" -> places.get(actor);
                    case "getLocation" -> positions.get(actor);
                    case "getMaxSensorRangeToDetect" -> 700f;
                    case "getLocationInHyperspace" -> ((StarSystemAPI)places.get(actor)).getLocation();
                    case "getCargo" -> proxy(CargoAPI.class,(m,a)->"getCredits".equals(m) ? new MutableValue(200_000) : null);
                    default -> null;
                }));
                if (!"H".equals(actor)) CoopGuestMirrorHandle.publish(actor,fleets.get(actor));
            }
            docks.put("A","prism");
            remoteEntities.add(planet);
            var economy=proxy(EconomyAPI.class,(name,args)->switch(name) {
                case "getMarket" -> "prism".equals(args[0]) ? source : addedMarkets.get(args[0]);
                case "getMarkets" -> args[0]==sourceSystem ? List.of(source) : List.of();
                case "getMarketsCopy" -> List.of(source);
                default -> null;
            });
            var manager=proxy(IntelManagerAPI.class,(name,args)->switch(name) {
                case "getIntel" -> args==null ? List.copyOf(intel) : intel.stream().filter(((Class<?>)args[0])::isInstance).toList();
                case "addIntel" -> { intel.add((IntelInfoPlugin)args[0]); yield null; }
                case "hasIntel" -> intel.contains(args[0]);
                default -> null;
            });
            var people=proxy(ImportantPeopleAPI.class,(name,args)->"getPerson".equals(name)
                    ? "nex_dissonant".equals(args[0]) ? dissonant : "nex_lostScientist".equals(args[0]) ? scientist : addedPeople.get(args[0]) : null);
            sector=proxy(SectorAPI.class,(name,args)->switch(name) {
                case "getPersistentData" -> save;
                case "getMemory", "getMemoryWithoutUpdate" -> global;
                case "getEconomy" -> economy;
                case "getIntelManager" -> manager;
                case "getListenerManager" -> listeners;
                case "getScripts" -> List.of();
                case "getGenericPlugins" -> proxy(GenericPluginManagerAPI.class,(m,a)->null);
                case "getImportantPeople" -> people;
                case "getCharacterData" -> proxy(CharacterDataAPI.class,(method,unused) ->
                        "getMemoryWithoutUpdate".equals(method) ? global : null);
                case "getPlayerFleet" -> fleets.get("H");
                case "getStarSystem" -> academySystem;
                case "getStarSystems" -> List.of(sourceSystem,academySystem,remoteSystem);
                case "getHyperspace" -> proxy(LocationAPI.class,(method,unused)->"createToken".equals(method) ? entrance : null);
                case "getFaction" -> remnants;
                case "getClock" -> proxy(CampaignClockAPI.class,(key,unused)->"getTimestamp".equals(key) ? 100L : null);
                default -> null;
            });
            Global.setSector(sector);
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,"H");
            var definitions=new JSONObject(Map.of("events",new JSONArray(),"builtInFactions",new JSONArray().put(Factions.INDEPENDENT),
                    "industries",new JSONObject(),"conditions",new JSONObject(),"abilities",new JSONObject(),
                    "unitTypes",new JSONObject(),"plugins",new JSONObject(),"natoAlphabet",new JSONArray()))
                    .put("namesByAlignment",new JSONObject()).put("prefixes",new JSONObject().put("common",new JSONArray()))
                    .put("staticNames",new JSONObject()).put("milestones",new JSONObject());
            Global.setSettings(proxy(SettingsAPI.class,(name,args)->switch(name) {
                case "getMergedJSONForMod", "loadJSON" -> definitions;
                case "getJSONArray", "getMergedSpreadsheetDataForMod" -> new JSONArray();
                case "getAllBarEventSpecs" -> List.of();
                case "getAllMissionSpecs" -> List.of(spec);
                case "getMissionSpec" -> spec;
                case "getWeaponSpec" -> weaponSpecs.get(args[0]);
                case "getCommoditySpec" -> commoditySpecs.get(args[0]);
                case "getVariant" -> surplusVariant;
                case "getSpec" -> salvageSpec != null && args[0] == SalvageEntityGenDataSpec.class
                        && Entities.DERELICT_MOTHERSHIP.equals(args[1]) ? salvageSpec : null;
                case "getInstanceOfScript" -> new RemnantLostScientist();
                case "getString" -> args[args.length-1];
                case "getFloat" -> Set.of("missionMaxRewardMultFromRel","qualityPerDMod").contains(args[0]) ? 1f : 0f;
                case "getColor" -> Color.WHITE;
                case "getModManager" -> proxy(ModManagerAPI.class,(method,unused)->null);
                default -> null;
            }));
            spec=new PersonMissionSpec(new JSONObject().put("mission id",NexMissionWork.LOST_SCIENTIST)
                    .put("plugin",RemnantLostScientist.class.getName()));
            Global.setFactory(proxy(FactoryAPI.class,(name,args)->"createCargo".equals(name)
                    ? proxy(CargoAPI.class,(m,a)->"getStacksCopy".equals(m) ? List.of() : null) : null));
            new BarEventManager();
        }

        RemnantLostScientist nativeOffer() {
            var controller=new SectorManager();
            controller.setCorvusMode(true);
            save.put("exerelin_sectorManager",controller);
            var mission=assertInstanceOf(RemnantLostScientist.class,spec.createMission());
            var hub=new BaseMissionHub(dissonant);
            BaseMissionHub.set(dissonant,hub);
            mission.setPersonOverride(dissonant);
            mission.setHub(hub);
            mission.setGenRandom(new Random(7));
            mission.setCreator(proxy(HubMissionCreator.class,(name,args)->switch(name) {
                case "getSpecId" -> NexMissionWork.LOST_SCIENTIST;
                case "getSpec" -> spec;
                default -> null;
            }));
            mission.createAndAbortIfFailed(source,false);
            assertFalse(mission.isMissionCreationAborted());
            assertSame(planet,mission.getPlanet());
            hub.getOfferedMissions().add(mission);
            return mission;
        }

        NexScientistJourney journey() {
            return new NexScientistJourney(sector,"H",book(),this::docked,actor->!offline.contains(actor),()->now,()->50,
                    references(),owners,(mission,investigate)->{
                mission.setWantCheckOutFleet(investigate);
                mission.setToweringFleet(response);
                mission.makeImportant(response,"$nex_remLostSci_towering",RemnantLostScientist.Stage.RETURN);
                remoteEntities.add(response);
                mission.setCurrentStage(RemnantLostScientist.Stage.RETURN,null,null);
                return true;
            });
        }

        NexRemnantClosures closures() { return new NexRemnantClosures(sector,"H",book(),this::docked,owners,references()); }
        CareerTransfers book() { return new CareerTransfers(save,"H"); }
        @SuppressWarnings("unchecked")
        Map<String,IntelInfoPlugin> references() {
            return (Map<String,IntelInfoPlugin>)save.computeIfAbsent(NativeCareerMissions.REFERENCES,key->new LinkedHashMap<>());
        }
        boolean docked(String actor,String market) { return market.equals(docks.get(actor)); }
        void go(String actor, LocationAPI system,float x) { places.put(actor,system); positions.put(actor,new Vector2f(x,0)); }
        PersonAPI dissonant() { return dissonant; }
        private MarketAPI sourceMarket() { return source; }
        private static MarketConditionAPI condition(String id) {
            return proxy(MarketConditionAPI.class,(method,args)->"getId".equals(method) ? id : null);
        }
        PersonAPI person(String id,MemoryAPI flags) {
            var proper=new FullName(id,"",FullName.Gender.FEMALE);
            return proxy(PersonAPI.class,(name,args)->switch(name) {
                case "getId", "getNameString" -> id;
                case "getName" -> proper;
                case "getFaction" -> remnants;
                case "getMarket" -> source;
                case "getMemory", "getMemoryWithoutUpdate" -> flags;
                case "getGender" -> FullName.Gender.FEMALE;
                case "getImportance" -> PersonImportance.HIGH;
                case "getRelToPlayer" -> proxy(RelationshipAPI.class,(method,unused)->switch (method) {
                    case "getRel" -> .6f;
                    case "getLevel" -> quoteStanding;
                    default -> null;
                });
                case "getTags" -> Set.of();
                default -> null;
            });
        }

        private SectorEntityToken entity(String id,StarSystemAPI location,MemoryAPI flags,Vector2f point) {
            return proxy(SectorEntityToken.class,(name,args)->switch(name) {
                case "getId", "getName" -> id;
                case "getLocation" -> point;
                case "getLocationInHyperspace" -> location.getLocation();
                case "getContainingLocation", "getStarSystem" -> location;
                case "getMemory", "getMemoryWithoutUpdate" -> flags;
                case "isAlive" -> true;
                default -> null;
            });
        }

        private StarSystemAPI system(String id,float x) {
            return proxy(StarSystemAPI.class,(name,args)->switch(name) {
                case "getId", "getName", "getNameWithLowercaseTypeShort" -> id;
                case "getLocation" -> new Vector2f(x,0);
                case "getPlanets" -> "remote".equals(id) ? List.of(planet) : List.of();
                case "getEntityById" -> "Galatia".equals(id) ? academy : null;
                case "getAllEntities" -> "remote".equals(id) ? remoteEntities : List.of();
                case "getFleets", "getTerrainCopy" -> List.of();
                case "getTags" -> Set.of();
                case "addTerrain" -> {
                    var flags = memory();
                    var terrain = proxy(CampaignTerrainAPI.class,(method,unused) -> switch (method) {
                        case "getMemoryWithoutUpdate" -> flags;
                        case "getDetectedRangeMod" -> new StatBonus();
                        case "getPlugin" -> proxy(CampaignTerrainPlugin.class,(key,data)->"getTerrainName".equals(key)?"Debris":null);
                        default -> null;
                    });
                    debris.add(terrain);
                    yield terrain;
                }
                default -> null;
            });
        }

        static MemoryAPI memory() { return ApiProxies.memory(new HashMap<>()); }
    }
}
