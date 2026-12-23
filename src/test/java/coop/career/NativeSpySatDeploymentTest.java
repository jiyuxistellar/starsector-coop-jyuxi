package coop.career;

import com.fs.starfarer.api.Global;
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
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.SpySatDeployment;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.loading.BarEventSpec;
import coop.campaign.CoopBarSync;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.json.JSONObject;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;

class NativeSpySatDeploymentTest {
    @ParameterizedTest @CsvSource({"false,false","false,true","true,false","true,true"})
    void onlyTheAssignedGuestAtTheLiveOriginalNodeCanDeploy(boolean fromBar,boolean loseTarget) throws Exception {
        verifyDeployment(fromBar,loseTarget,"native-contact","independent");
    }

    static void verifyDeployment(boolean fromBar,boolean loseTarget,String contactId,String faction) throws Exception {
        var oldSector=Global.getSector();
        var oldSettings=Global.getSettings();
        var oldFactory=Global.getFactory();
        try {
            var spec=new BarEventSpec(new JSONObject().put("bar event id","ssat").put("plugin","test"));
            Global.setSettings(proxy(com.fs.starfarer.api.SettingsAPI.class,(n,a)->switch(n){
                case "getColor" -> java.awt.Color.WHITE;
                case "getBarEventSpec" -> spec;
                case "getAllBarEventSpecs" -> List.of();
                default -> null;
            }));
            Global.setFactory(CareerEngineFixture.factory());
            var host=new World(contactId,faction);
            Global.setSector(host.sector);
            var mission=host.offer(fromBar);
            var actor=host.fleet(false);
            var rival=host.fleet(false);
            CoopGuestMirrorHandle.publish("A",actor);
            try {
                var transfers=new CareerTransfers(host.save,"H");
                var shop=new CareerContactHulls(host.sector,"H",new CareerOrders(host.save,transfers),transfers,
                        (p,m)->"offer-port".equals(m),()->Map.of("H","H","A","A","B","B"));
                host.open(host.site);
                var terms=new LinkedHashMap<String,Object>(Map.of("dockMarket","offer-port"));
                CareerContactHulls.advertise(host.sector,terms);
                shop.observe("A",terms);
                var offer=shop.cards("A").get(0);
                assertEquals("部署间谍卫星",offer.title());
                host.dialog=null;
                assertEquals("已接下部署间谍卫星",shop.execute("A",offer,offer.choices().get(0).id()));
                if (fromBar) assertTrue(PortsideBarData.getInstance().getEvents().isEmpty());
                var id=NativeCareerMissions.savedIdentity(host.sector,mission);
                assertEquals("A",CareerBoard.table(host.save,"owners").get(id));
                assertEquals(SpySatDeployment.Stage.DEPLOY,mission.getCurrentStage());
                host.save.put(coop.seed.CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,"H");
                host.open(host.node);
                assertTrue(CoopCareerIntel.spySatelliteDialog(host.sector,host.dialog,"locked"));
                host.dialog=null;
                var active=Map.<String,IntelInfoPlugin>of(id,mission);

                var picture=SpySatMissionSites.snapshot(host.sector,"A",active);
                assertEquals(List.of(),SpySatMissionSites.snapshot(host.sector,"B",active).get("sites"));
                var client=new World(contactId,faction);
                Global.setSector(client.sector);
                SpySatMissionSites.mirror(client.sector,picture);
                var ghost=client.nodes.get("coop_spy_sat_"+id);
                assertNotNull(ghost);
                assertEquals(id,SpySatMissionSites.quest(client.sector,ghost));
                assertEquals(host.node.getLocation(),ghost.getLocation());
                SpySatMissionSites.mirror(client.sector,picture);
                assertSame(ghost,client.nodes.get(ghost.getId()));
                client.open(client.neighbor);
                assertFalse(CoopCareerIntel.spySatelliteDialog(client.sector,client.dialog,"matches"));
                var wrong=new LinkedHashMap<String,Object>();
                SpySatMissionSites.writeVisit(client.sector,wrong);
                assertTrue(wrong.isEmpty());
                client.open(ghost);
                assertTrue(CoopCareerIntel.spySatelliteDialog(client.sector,client.dialog,"matches"));
                var witness=new LinkedHashMap<String,Object>();
                SpySatMissionSites.writeVisit(client.sector,witness);
                var reported=SpySatMissionSites.readVisit(witness);
                assertEquals(new SpySatMissionSites.Visit(id,host.node.getId()),reported);

                Global.setSector(host.sector);
                var fields=host.fields(transfers,actor,rival);
                fields.observeSpySat("A",wrong);
                fields.observeSpySat("B",witness);
                assertNull(fields.choice(id,mission,"A","A",null));
                assertNull(fields.choice(id,mission,"A","B",null));
                fields.observeSpySat("A",Map.of("spySatelliteVisit",List.of(id,host.neighbor.getId())));
                assertNull(fields.choice(id,mission,"A","A",null));
                assertEquals(SpySatDeployment.Stage.DEPLOY,mission.getCurrentStage());
                fields.observeSpySat("A",witness);
                var patrol=host.fleet(false);
                host.patrols.add(patrol);
                patrol.getMemoryWithoutUpdate().set("$pursuePlayer",true);
                host.detected=true;
                assertNull(fields.choice(id,mission,"A","A",null));
                host.detected=false;
                host.patrols.clear();
                assertNotNull(fields.choice(id,mission,"A","A",null));

                var reloaded=new CareerTransfers(host.save,"H");
                fields=host.fields(reloaded,actor,rival);
                assertNull(fields.choice(id,mission,"A","A",null));
                fields.observeSpySat("A",witness);
                if (loseTarget) host.nodes.remove(host.node.getId());
                String reply=fields.execute(id,mission,"A","A",NativeSpySatDeployment.CHOICE,null).text();
                if (loseTarget) {
                    assertEquals("执行者、目标或报价已变化",reply);
                    fields.reconcile(active,Map.of(id,"A"),null);
                    assertEquals(SpySatDeployment.Stage.FAILED,mission.getCurrentStage());
                    assertFalse(mission.getResult().success);
                    assertTrue(reloaded.pending("A").stream().noneMatch(e->e.kind().equals("CREDITS")||e.kind().equals("XP")));
                    assertEquals(1,reloaded.pending("A").stream().filter(e->e.kind().equals(CoopGuestMilitaryBountyStanding.KIND)).count());
                } else {
                    assertEquals("已登记间谍卫星部署",reply);
                    assertEquals(SpySatDeployment.Stage.COMPLETED,mission.getCurrentStage());
                    assertTrue(mission.getResult().success);
                    var awards=reloaded.pending("A");
                    var cash=awards.stream().filter(e->e.kind().equals("CREDITS")).findFirst().orElseThrow();
                    assertEquals(5000,cash.quantity());
                    assertEquals(350,awards.stream().filter(e->e.kind().equals("XP")).findFirst().orElseThrow().quantity());
                    assertEquals(2,awards.stream().filter(e->e.kind().equals(CoopGuestMilitaryBountyStanding.KIND)).count());
                    reloaded.acknowledge("B",cash.id(),"APPLIED");
                    assertEquals("PENDING",reloaded.status(cash.id()));
                    var again=new CareerTransfers(host.save,"H");
                    var resumed=host.fields(again,actor,rival);
                    resumed.reconcile(active,Map.of(id,"A"),null);
                    resumed.observeSpySat("A",witness);
                    assertEquals("执行者、目标或报价已变化",
                            resumed.execute(id,mission,"A","A",NativeSpySatDeployment.CHOICE,null).text());
                    assertEquals(awards,again.pending("A"));
                    again.acknowledge("A",cash.id(),"APPLIED");
                    resumed.reconcile(active,Map.of(id,"A"),null);
                    assertEquals(0,again.pending("A").stream().filter(e->e.kind().equals("CREDITS")).count());
                }
                assertTrue(reloaded.pending("H").isEmpty());
                assertTrue(reloaded.pending("B").isEmpty());
                var after=SpySatMissionSites.snapshot(host.sector,"A",active);
                assertEquals(List.of(),after.get("sites"));
                Global.setSector(client.sector);
                SpySatMissionSites.mirror(client.sector,after);
                assertNull(client.nodes.get(ghost.getId()));
                assertNull(SpySatMissionSites.quest(client.sector,ghost));
            } finally {
                CoopGuestMirrorHandle.clearIfSame("A",actor);
            }
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }

    private static final class World {
        final Map<String,Object> save=new LinkedHashMap<>();
        final Map<String,SectorEntityToken> nodes=new LinkedHashMap<>();
        final List<CampaignFleetAPI> patrols=new ArrayList<>();
        final Vector2f point=new Vector2f(40,-50);
        final MemoryAPI memory=ApiProxies.memory(new LinkedHashMap<>());
        final MemoryAPI personFlags=ApiProxies.memory(new LinkedHashMap<>());
        final LocationAPI location;
        final SectorEntityToken node,neighbor,site;
        final SectorAPI sector;
        final MarketAPI market;
        final PersonAPI contact;
        InteractionDialogAPI dialog;
        boolean detected;

        World(String contactId,String faction) {
            location=proxy(LocationAPI.class,(n,a)->switch(n){
                case "getId" -> "original-system";
                case "getFleets" -> patrols;
                case "getEntityById" -> nodes.get(a[0]);
                case "addCustomEntity" -> createNode((String)a[0],(String)a[1]);
                case "removeEntity" -> {nodes.remove(((SectorEntityToken)a[0]).getId());yield null;}
                default -> null;
            });
            node=createNode("original-deploy-site","Original satellite node");
            neighbor=createNode("next-to-deploy-site","Different object at the same location");
            var issuer=proxy(FactionAPI.class,(n,a)->n.equals("getId")?faction:null);
            var personRef=new AtomicReference<PersonAPI>();
            var portRef=new AtomicReference<MarketAPI>();
            site=proxy(SectorEntityToken.class,(n,a)->switch(n){
                case "getId" -> "offer-port";
                case "getActivePerson" -> personRef.get();
                case "getMarket" -> portRef.get();
                case "getContainingLocation" -> location;
                case "getLocation" -> point;
                case "getMemoryWithoutUpdate" -> memory;
                default -> null;
            });
            market=proxy(MarketAPI.class,(n,a)->switch(n){
                case "getId" -> "offer-port";
                case "getName" -> "Native Issuing Port";
                case "getPeopleCopy" -> List.of(personRef.get());
                case "getPrimaryEntity" -> site;
                case "isInEconomy" -> true;
                case "getFaction" -> issuer;
                default -> null;
            });
            portRef.set(market);
            contact=proxy(PersonAPI.class,(n,a)->switch(n){
                case "getId" -> contactId;
                case "getMarket" -> market;
                case "getFaction" -> issuer;
                case "getName" -> new FullName("Native","Contact",FullName.Gender.MALE);
                case "getNameString" -> "Native Contact";
                case "getGender" -> FullName.Gender.MALE;
                case "getMemoryWithoutUpdate","getMemory" -> personFlags;
                default -> null;
            });
            personRef.set(contact);
            var ui=proxy(CampaignUIAPI.class,(n,a)->n.equals("getCurrentInteractionDialog")?dialog:null);
            var economy=proxy(EconomyAPI.class,(n,a)->n.equals("getMarket")&&"offer-port".equals(a[0])?market:null);
            var people=proxy(ImportantPeopleAPI.class,(n,a)->n.equals("getPerson")&&contact.getId().equals(a[0])?contact:null);
            var intel=new ArrayList<IntelInfoPlugin>();
            var manager=proxy(IntelManagerAPI.class,(n,a)->switch(n){
                case "addIntel" -> {intel.add((IntelInfoPlugin)a[0]);yield null;}
                case "getIntel" -> a.length==0?List.copyOf(intel):intel.stream().filter(((Class<?>)a[0])::isInstance).toList();
                case "hasIntel" -> intel.contains(a[0]);
                default -> null;
            });
            var clock=proxy(CampaignClockAPI.class,(n,a)->n.equals("getTimestamp")?100L:null);
            sector=proxy(SectorAPI.class,(n,a)->switch(n){
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> memory;
                case "getCampaignUI" -> ui;
                case "getClock" -> clock;
                case "getIntelManager" -> manager;
                case "getImportantPeople" -> people;
                case "getEconomy" -> economy;
                case "getEntityById" -> nodes.get(a[0]);
                case "getAllLocations" -> List.of(location);
                case "getPlayerFleet","getPlayerStats","adjustPlayerReputation" ->
                        throw new AssertionError("the authority received the guest's payment or standing");
                default -> null;
            });
        }

        SpySatDeployment offer(boolean fromBar) throws Exception {
            var mission=new SpySatDeployment();
            mission.setMissionId("ssat");
            mission.setStartingStage(SpySatDeployment.Stage.DEPLOY);
            mission.setSuccessStage(SpySatDeployment.Stage.COMPLETED);
            mission.setFailureStage(SpySatDeployment.Stage.FAILED);
            mission.setCreditReward(5000);
            mission.setXPReward(350);
            mission.setRepPersonChangesVeryLow();
            mission.setRepFactionChangesTiny();
            NativeContactProductionLifecycleTest.field(SpySatDeployment.class,mission,"market",market);
            NativeContactProductionLifecycleTest.field(SpySatDeployment.class,mission,"target",node);
            mission.setPersonMissionRef(contact,NativeSpySatDeployment.REFERENCE);
            mission.setEntityMissionRef(node,NativeSpySatDeployment.REFERENCE);
            mission.makeImportant(node,NativeSpySatDeployment.TARGET,SpySatDeployment.Stage.DEPLOY);
            mission.setStageOnMemoryFlag(SpySatDeployment.Stage.COMPLETED,node,NativeSpySatDeployment.COMPLETED);
            if (fromBar) {
                FourPlayerFieldReviewTest.field(mission,"personOverride",contact);
                FourPlayerFieldReviewTest.field(mission,"isBarEvent",true);
                new BarEventManager();
                var bars=new PortsideBarData();
                var event=new HubMissionBarEventWrapper("ssat");
                assertTrue(CoopBarSync.writeEventSeed(event,38117L));
                bars.addEvent(event);
                NativeContactProductionLifecycleTest.field(HubMissionBarEventWrapper.class,event,"mission",mission);
                memory.set("$BarCMD",new BarCMD(){
                    @Override public HubMissionBarEventWrapper getWrapperFor(String id) {return "ssat".equals(id)?event:null;}
                });
                personFlags.set("$missionId","ssat");
            } else {
                var hub=new BaseMissionHub(contact);
                BaseMissionHub.set(contact,hub);
                mission.setHub(hub);
                mission.setCreator(proxy(HubMissionCreator.class,(n,a)->
                        n.equals("getSpecId")?"ssat":n.equals("getAcceptedTimeoutDuration")?60f:null));
                hub.getOfferedMissions().add(mission);
            }
            return mission;
        }

        SectorEntityToken createNode(String id,String label) {
            var here=new Vector2f(point);
            var flags=ApiProxies.memory(new LinkedHashMap<>());
            var entity=proxy(CustomCampaignEntityAPI.class,(n,a)->switch(n){
                case "getId" -> id;
                case "getName" -> label;
                case "isAlive" -> nodes.containsKey(id);
                case "getContainingLocation" -> location;
                case "getLocation" -> here;
                case "setLocation" -> {here.set((Float)a[0],(Float)a[1]);yield null;}
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            nodes.put(id,entity);
            return entity;
        }

        void open(SectorEntityToken target) {
            var plugin=proxy(InteractionDialogPlugin.class,(n,a)->n.equals("getMemoryMap")?Map.of(MemKeys.LOCAL,personFlags):null);
            dialog=proxy(InteractionDialogAPI.class,(n,a)->switch(n){
                case "getInteractionTarget" -> target;
                case "getPlugin" -> plugin;
                default -> null;
            });
        }

        CampaignFleetAPI fleet(boolean playerFaction) {
            var flags=ApiProxies.memory(new LinkedHashMap<>());
            var faction=proxy(FactionAPI.class,(n,a)->n.equals("isPlayerFaction")?playerFaction:null);
            return proxy(CampaignFleetAPI.class,(n,a)->switch(n){
                case "getLocation" -> point;
                case "getContainingLocation" -> location;
                case "getFaction" -> faction;
                case "isAlive" -> true;
                case "getMemoryWithoutUpdate" -> flags;
                case "getVisibilityLevelTo" -> detected?SectorEntityToken.VisibilityLevel.COMPOSITION_DETAILS:SectorEntityToken.VisibilityLevel.NONE;
                default -> null;
            });
        }

        NativeFieldContracts fields(CareerTransfers transfers,CampaignFleetAPI actor,CampaignFleetAPI rival) {
            return new NativeFieldContracts(sector,"H",transfers,p->"A".equals(p)?actor:rival,(p,m)->true);
        }
    }
}
