package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.AngryVIPTransport;
import com.fs.starfarer.api.impl.campaign.missions.LuddicPilgrimTransport;
import com.fs.starfarer.api.impl.campaign.missions.LuddicPilgrimTransport.Stage;
import com.fs.starfarer.api.impl.campaign.missions.MercsOnTheRun;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.loading.BarEventSpec;
import coop.campaign.CoopBarSync;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.json.JSONObject;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.DynamicTest;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.*;
import java.util.stream.Stream;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativePilgrimTransportTest {
    @TestFactory Stream<DynamicTest> seededOriginalPilgrimOffersSurvivePassengerHandoff() {
        return List.of("gilead", "beholder_station").stream().flatMap(destination ->
                List.of(false, true).stream().flatMap(rich -> List.of(false, true).stream().map(expired ->
                        DynamicTest.dynamicTest(destination + " rich=" + rich + " expired=" + expired,
                                () -> verify(destination, rich, expired)))));
    }

    private void verify(String place, boolean rich, boolean expired) throws Exception {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        try {
            var guest = new World("A");
            long seed = guest.generate(place, rich);
            var nativeOffer = guest.offer();
            int pay = nativeOffer.getCreditsReward();
            assertEquals(rich, pay > 0);
            var advert = new LinkedHashMap<String,Object>(Map.of("dockMarket", "jangala"));
            CareerBarMarketOffers.advertise(guest.sector, advert);
            assertTrue(advert.containsKey("careerBarStock"));

            var room = new World("H");
            room.readyBar(seed);
            var shop = room.shop();
            shop.observe("A", advert);
            shop.observe("B", advert);
            var offer = shop.cards("A").get(0);
            var rival = shop.cards("B").get(0);
            assertEquals("已接下运送卢德朝圣者", shop.execute("A", offer, offer.choices().get(0).id()));
            assertTrue(room.barData.getEvents().isEmpty());
            assertFalse(shop.execute("B", rival, rival.choices().get(0).id()).startsWith("已接下"));
            var mission = assertInstanceOf(LuddicPilgrimTransport.class, room.intel.get(0));
            assertNotSame(nativeOffer, mission);
            assertEquals(place, destination(mission).getId());
            assertEquals(Stage.TRANSPORT, mission.getCurrentStage());
            String id = NativeCareerMissions.savedIdentity(room.sector, mission);
            assertEquals("A", room.owners.get(id));
            room.passengers().choose(id, mission, "A", "PORT_ESCROW");
            var resumed = room.passengers();
            resumed.choose(id, mission, "B", "PORT_RECEIVE");
            assertEquals("B", room.owners.get(id));
            assertTrue(resumed.choices(id, mission, "C").isEmpty());
            resumed.choose(id, mission, "B", "PORT_DROPOFF");
            assertEquals(Stage.TRANSPORT,mission.getCurrentStage());
            room.positions.put("B", destination(mission).getContainingLocation());
            if ("gilead".equals(place)) room.docks.put("B", place);
            if (expired) FourPlayerFieldReviewTest.field(mission, "elapsed", LuddicPilgrimTransport.MISSION_DAYS + 1f);

            resumed.choose(id, mission, "A", "PORT_DROPOFF");
            room.passengers().choose(id, mission, "B", "PORT_DROPOFF");
            room.passengers().choose(id, mission, "B", "PORT_DROPOFF");
            assertTrue(room.transfers.pending("A").isEmpty());
            assertTrue(room.transfers.pending("H").isEmpty());
            if (expired) {
                assertEquals(Stage.TRANSPORT,mission.getCurrentStage());
                assertFalse(destination(mission).getMemoryWithoutUpdate().getBoolean("$lpt_completed"));
                assertTrue(room.transfers.pending("B").isEmpty());
            } else {
                assertEquals(Stage.COMPLETED, mission.getCurrentStage());
                assertTrue(mission.getResult().success);
                assertEquals(0, mission.getResult().reward);
                var payments = room.transfers.pending("B");
                assertEquals(pay, payments.stream().filter(row -> "CREDITS".equals(row.kind())).mapToInt(CareerTransfers.Effect::quantity).sum());
                var credit = payments.stream().filter(row -> NativePassengerContracts.PILGRIMS.equals(row.kind())).findFirst().orElseThrow();
                var local = new CareerAssetCheckpointTest.Assets("B", 1000);
                room.localSeat = "B";
                assertEquals("REFUSED", local.transfers.apply("A", credit, local.fleet));
                assertEquals("APPLIED", local.transfers.apply("B", credit, local.fleet));
                assertEquals("APPLIED", new CareerTransfers(local.save, "local").apply("B", credit, local.fleet));
                assertEquals(1, room.personal.get("B").getInt("$hasTransportedPilgrims"));
                assertEquals(0, room.personal.get("A").getInt("$hasTransportedPilgrims"));
                assertEquals(0, room.personal.get("H").getInt("$hasTransportedPilgrims"));
            }
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    private static SectorEntityToken destination(LuddicPilgrimTransport mission) throws Exception {
        var field = LuddicPilgrimTransport.class.getDeclaredField("destination_entity");
        field.setAccessible(true);
        return (SectorEntityToken) field.get(mission);
    }

    static final class World {
        final String specId;
        final String originId;
        final Map<String,Object> save = new HashMap<>();
        final Map<String,MemoryAPI> personal = new HashMap<>();
        final Map<String,LocationAPI> positions = new HashMap<>();
        final Map<String,String> docks = new HashMap<>();
        final Map<String,CampaignFleetAPI> fleets = new HashMap<>();
        final Map<String,MarketAPI> vipMarkets = new HashMap<>();
        final Set<String> offline = new HashSet<>();
        final Map<String,String> owners = CareerBoard.table(save, "owners");
        final CareerTransfers transfers = new CareerTransfers(save, "H");
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<CampaignFleetAPI> portFleets = new ArrayList<>();
        final MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI issuerMemory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI barMemory = ApiProxies.memory(new HashMap<>());
        final FactionAPI church = proxy(FactionAPI.class,(method,args)->"getId".equals(method) ? Factions.LUDDIC_CHURCH : null);
        final StarSystemAPI originSystem = system("jangala-system"), gileadSystem = system("canaan"), beholderSystem = system("kumari kandam");
        final StarSystemAPI vipSystem = system("vip-destination-system");
        final SectorEntityToken station = destinationToken("beholder_station", beholderSystem, false);
        final PlanetAPI gilead = (PlanetAPI) destinationToken("gilead", gileadSystem, true);
        final MarketAPI shrine = proxy(MarketAPI.class,(method,args)->switch(method) {
            case "getId", "getName" -> "gilead";
            case "getFactionId" -> Factions.LUDDIC_CHURCH;
            case "getFaction" -> church;
            case "isInEconomy" -> true;
            case "getPrimaryEntity", "getPlanetEntity" -> gilead;
            default -> null;
        });
        final SectorEntityToken entrance = proxy(SectorEntityToken.class,(method,args)->switch(method) {
            case "getId" -> "bar-entrance";
            case "getActivePerson" -> person();
            case "getMarket" -> port();
            case "getContainingLocation" -> originSystem;
            case "getLocation" -> new Vector2f();
            case "isAlive" -> true;
            case "getMemoryWithoutUpdate" -> barMemory;
            default -> null;
        });
        final MarketAPI origin = proxy(MarketAPI.class,(method,args)->switch(method) {
            case "getId", "getName" -> sourceId();
            case "getSize" -> 6;
            case "getFactionId" -> Factions.LUDDIC_CHURCH;
            case "getFaction" -> church;
            case "isInEconomy" -> true;
            case "getPrimaryEntity" -> entrance;
            case "getContainingLocation" -> originSystem;
            case "getSupplyPrice" -> 150f;
            case "getMemory", "getMemoryWithoutUpdate" -> barMemory;
            case "getCommDirectory" -> proxy(CommDirectoryAPI.class,(name,unused)->"getEntryForPerson".equals(name)
                    ? proxy(CommDirectoryEntryAPI.class,(entry,params)->null) : null);
            default -> null;
        });
        final PersonAPI pilgrim;
        final SectorAPI sector;
        final PortsideBarData barData;
        HubMissionBarEventWrapper event;
        String localSeat;
        String closedVipDestination;
        long now=100L;

        World(String seat) throws Exception { this(seat,"lpt"); }

        World(String seat,String specId) throws Exception {
            this.specId=specId;
            originId="avipt".equals(specId) ? "eventide" : "jangala";
            localSeat=seat;
            for(String actor:List.of("H","A","B","C")) {
                positions.put(actor,originSystem);
                docks.put(actor,originId);
                personal.put(actor,ApiProxies.memory(new HashMap<>()));
                fleets.put(actor,proxy(CampaignFleetAPI.class,(method,args)->switch(method) {
                    case "getContainingLocation" -> positions.get(actor);
                    case "getLocation" -> new Vector2f();
                    case "isAlive" -> true;
                    default -> null;
                }));
            }
            if ("avipt".equals(specId)) {
                for (String id : List.of("kazeron", "fikenhild", "culann_starforge", "eochu_bres", "eldfell", "salamanca",
                        "yesod", "olinadu", "station_tse_enterprise", "coatl")) vipMarkets.put(id, vipMarket(id));
            }
            pilgrim=proxy(PersonAPI.class,(method,args)->switch(method) {
                case "getId" -> "pilgrim-"+seat;
                case "getName" -> new FullName("Luddic", "Pilgrim", FullName.Gender.FEMALE);
                case "getGender" -> FullName.Gender.FEMALE;
                case "getFaction" -> church;
                case "getMarket" -> origin;
                case "getMemory", "getMemoryWithoutUpdate" -> issuerMemory;
                default -> null;
            });
            var personData=proxy(ImportantPeopleAPI.PersonDataAPI.class,(method,args)->"getPerson".equals(method) ? pilgrim : null);
            var important=proxy(ImportantPeopleAPI.class,(method,args)->switch(method) {
                case "getPerson" -> args[0] instanceof Random ? personData : pilgrim;
                case "isLastGetPersonResultWasExistingPerson" -> true;
                default -> null;
            });
            var economy=proxy(EconomyAPI.class,(method,args)->switch (method) {
                case "getMarket" -> originId.equals(args[0]) ? origin : "gilead".equals(args[0]) ? shrine : vipMarkets.get(args[0]);
                case "getMarkets" -> args[0] == originSystem ? List.of(origin) : List.of();
                default -> null;
            });
            var nativeSector=CareerEngineFixture.sector(save,intel);
            var manager=proxy(IntelManagerAPI.class,(method,args)->switch(method) {
                case "hasIntel" -> intel.contains(args[0]);
                case "getIntel" -> List.copyOf(intel);
                case "addIntel" -> { intel.add((IntelInfoPlugin) args[0]); yield null; }
                default -> null;
            });
            var options=proxy(MemoryAPI.class,(method,args)->"getString".equals(method) ? specId : null);
            var plugin=proxy(InteractionDialogPlugin.class,(method,args)->"getMemoryMap".equals(method) ? Map.of(MemKeys.LOCAL,options) : null);
            var dialog=proxy(InteractionDialogAPI.class,(method,args)->switch(method) {
                case "getPlugin" -> plugin;
                case "getInteractionTarget" -> entrance;
                default -> null;
            });
            var ui=proxy(CampaignUIAPI.class,(method,args)->"getCurrentInteractionDialog".equals(method) ? dialog : null);
            var clock=proxy(CampaignClockAPI.class,(method,args)->"getTimestamp".equals(method) ? 100L : null);
            sector=proxy(SectorAPI.class,(method,args)->switch(method) {
                case "getPersistentData" -> save;
                case "getMemory", "getMemoryWithoutUpdate" -> memory;
                case "getPlayerMemoryWithoutUpdate" -> personal.get(localSeat);
                case "getPlayerFleet" -> fleets.get(localSeat);
                case "getStarSystem" -> Map.of("canaan",gileadSystem,"kumari kandam",beholderSystem).get(args[0]);
                case "getEntityById" -> Map.of("gilead",gilead,"beholder_station",station).get(args[0]);
                case "getImportantPeople" -> important;
                case "getFaction" -> church;
                case "getEconomy" -> economy;
                case "getCampaignUI" -> ui;
                case "getClock" -> clock;
                case "getIntelManager" -> manager;
                case "getListenerManager" -> nativeSector.getListenerManager();
                case "getGenericPlugins" -> proxy(GenericPluginManagerAPI.class,(name,params)->null);
                case "getCharacterData" -> proxy(CharacterDataAPI.class,(name,params)->"getMemoryWithoutUpdate".equals(name)
                        ? personal.get(localSeat) : null);
                default -> null;
            });
            var missionType = switch (specId) {
                case "avipt" -> AngryVIPTransport.class;
                case "motr" -> MercsOnTheRun.class;
                default -> LuddicPilgrimTransport.class;
            };
            var spec=new BarEventSpec(new JSONObject().put("bar event id",specId).put("freq",10).put("prob",1)
                    .put("min dur",30).put("max dur",40).put("min timeout",15).put("max timeout",20)
                    .put("min accepted timeout",60).put("max accepted timeout",90)
                    .put("plugin",missionType.getName()));
            Global.setSettings(proxy(SettingsAPI.class,(method,args)->switch(method) {
                case "getBarEventSpec" -> spec;
                case "getInstanceOfScript" -> switch (specId) {
                    case "avipt" -> new AngryVIPTransport();
                    case "motr" -> new MercsOnTheRun();
                    default -> new LuddicPilgrimTransport();
                };
                case "getAllBarEventSpecs" -> List.of(spec);
                case "getColor" -> Color.WHITE;
                default -> null;
            }));
            Global.setFactory(CareerEngineFixture.factory());
            Global.setSector(sector);
            new BarEventManager();
            barData=new PortsideBarData();
            barMemory.set("$BarCMD",new BarCMD(){
                @Override public HubMissionBarEventWrapper getWrapperFor(String id) { return specId.equals(id) ? event : null; }
            });
            fleets.forEach(CoopGuestMirrorHandle::publish);
        }

        void readyBar(long seed) {
            event=new HubMissionBarEventWrapper(specId);
            assertTrue(CoopBarSync.writeEventSeed(event,seed));
            barData.addEvent(event);
        }

        long generate(String place,boolean rich) throws Exception {
            for(long seed=1;seed<=96;seed++) {
                generateOffer(seed);
                if (place.equals(destination(offer()).getId()) && rich==(offer().getCreditsReward()>0)) return seed;
                event.abortMission();
                barData.removeEvent(event);
            }
            throw new AssertionError("No native offer from the seeded bar pool for "+place+" rich="+rich);
        }

        BaseHubMission generateOffer(long seed) {
            readyBar(seed);
            assertTrue(event.shouldShowAtMarket(origin));
            var mission=(BaseHubMission)event.getMission();
            mission.createAndAbortIfFailed(origin,true);
            assertFalse(mission.isMissionCreationAborted());
            return mission;
        }

        LuddicPilgrimTransport offer() { return (LuddicPilgrimTransport)event.getMission(); }
        PersonAPI person() { return pilgrim; }
        MarketAPI port() { return origin; }
        String sourceId() { return originId; }
        boolean docked(String actor,String market) { return market.equals(docks.get(actor)); }

        CareerContactHulls shop() {
            return new CareerContactHulls(sector,"H",new CareerOrders(save,transfers),transfers,this::docked,()->Map.of("A","A","B","B"));
        }

        NativePassengerContracts passengers() {
            return new NativePassengerContracts(sector,"H",new CareerTransfers(save,"H"),owners,fleets::get,this::docked,
                    actor->!offline.contains(actor),()->now,()->50);
        }

        private MarketAPI vipMarket(String id) {
            var memory=ApiProxies.memory(new HashMap<>());
            var token=proxy(SectorEntityToken.class,(method,args)->switch(method) {
                case "getId", "getName" -> id;
                case "getContainingLocation", "getStarSystem" -> vipSystem;
                case "getLocation" -> new Vector2f();
                case "getMemory", "getMemoryWithoutUpdate" -> memory;
                case "isAlive" -> true;
                default -> null;
            });
            return proxy(MarketAPI.class,(method,args)->switch(method) {
                case "getId", "getName" -> id;
                case "isInEconomy" -> !id.equals(closedVipDestination);
                case "getPrimaryEntity" -> token;
                case "getMemory", "getMemoryWithoutUpdate" -> memory;
                case "getFactionId" -> Factions.LUDDIC_CHURCH;
                case "getFaction" -> church;
                default -> null;
            });
        }

        private StarSystemAPI system(String id) {
            return proxy(StarSystemAPI.class,(method,args)->switch(method) {
                case "getId", "getName" -> id;
                case "getFleets" -> "jangala-system".equals(id) ? portFleets : List.of();
                case "getEntitiesWithTag" -> "kumari kandam".equals(id) && Tags.LUDDIC_SHRINE.equals(args[0]) ? List.of(station) : List.of();
                default -> null;
            });
        }

        private SectorEntityToken destinationToken(String id,StarSystemAPI system,boolean planet) {
            var flags=ApiProxies.memory(new HashMap<>());
            Class<? extends SectorEntityToken> type=planet ? PlanetAPI.class : SectorEntityToken.class;
            return proxy(type,(method,args)->switch(method) {
                case "getId", "getName" -> id;
                case "getContainingLocation", "getStarSystem" -> system;
                case "getMarket" -> planet ? shrine : null;
                case "getLocation" -> new Vector2f();
                case "getMemory", "getMemoryWithoutUpdate" -> flags;
                case "isAlive" -> true;
                default -> null;
            });
        }
    }
}
