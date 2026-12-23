package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import exerelin.campaign.intel.missions.remnant.RemnantBrawl;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.stream.*;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.lwjgl.util.vector.Vector2f;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;

class NexBrawlEndingsTest {
    final com.fs.starfarer.api.FactoryAPI factory=Global.getFactory();
    final com.fs.starfarer.api.SettingsAPI settings=Global.getSettings();
    final SectorAPI oldSector=Global.getSector();
    @BeforeEach void prepare(){Global.setFactory(CareerEngineFixture.factory());Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void restore(){Global.setFactory(factory);Global.setSettings(settings);Global.setSector(oldSector);}

    @ParameterizedTest
    @CsvSource({"A,B", "B,A"})
    void nativeQuoteAssignedScoutAndPursuitOnlyLossesCloseForTheSupportingOwner(String owner,String pilot) throws Exception {
        try {
            var world=new NexScientistJourneyTest.World();
            world.docks.clear();
            world.docks.put(owner,"prism");
            var contact=world.dissonant();
            var hub=new BaseMissionHub(contact);
            BaseMissionHub.set(contact,hub);
            var spec=new PersonMissionSpec(new JSONObject().put("mission id",NexMissionWork.REMNANT_BRAWL)
                    .put("plugin",CoopRemnantBrawl.class.getName()));
            var mission=new CoopRemnantBrawl();
            mission.setMissionId(NexMissionWork.REMNANT_BRAWL);
            mission.setGenRandom(new Random(8));
            mission.setPersonOverride(contact);
            mission.setHub(hub);
            mission.setCreator(proxy(HubMissionCreator.class,(method,args)->switch (method) {
                case "getSpec" -> spec;
                case "getSpecId" -> NexMissionWork.REMNANT_BRAWL;
                default -> null;
            }));
            mission.setStartingStage(RemnantBrawl.Stage.GO_TO_ORIGIN_SYSTEM);
            mission.addSuccessStages(RemnantBrawl.Stage.COMPLETED);
            mission.addFailureStages(RemnantBrawl.Stage.FAILED);
            mission.setCreditReward(25000);
            mission.setXPReward(1000);
            mission.setRepPersonChangesVeryHigh();
            mission.setRepFactionChangesHigh();
            hub.getOfferedMissions().add(mission);
            world.global.set("$nex_remBrawl_ref",mission);
            var offers=new NexPrivateOffers(world.sector,"H",world.book(),world::docked,
                    (actor,row,at)->((CoopRemnantBrawl)row).acceptFor(world.sector,actor,at));
            var quote=Map.<String,Object>of("dockMarket","prism","nexContact",contact.getId(),
                    "nexContactOffers",List.of(NexMissionWork.REMNANT_BRAWL));
            offers.contact(owner,quote);
            offers.contact(pilot,quote);
            assertTrue(offers.cards(pilot).isEmpty());
            var card=offers.cards(owner).get(0);
            assertTrue(offers.execute(owner,card,"accept").contains("已接取"));
            assertFalse(offers.execute(owner,card,"accept").contains("已接取"));
            assertEquals(RemnantBrawl.Stage.GO_TO_ORIGIN_SYSTEM,mission.getCurrentStage());
            assertTrue(world.intel.contains(mission));
            var id=NativeCareerMissions.savedIdentity(world.sector,mission);
            assertEquals(owner,world.owners.get(id));

            var discoverable=new AtomicBoolean(true);
            var stagingPoint=proxy(SectorEntityToken.class,(method,args)->switch (method) {
                case "getContainingLocation" -> world.remoteSystem;
                case "getLocation" -> new Vector2f(20,0);
                case "isDiscoverable" -> discoverable.get();
                case "setDiscoverable" -> {discoverable.set(Boolean.TRUE.equals(args[0]));yield null;}
                default -> null;
            });
            NativeContactProductionLifecycleTest.field(RemnantBrawl.class,mission,"stagingPoint",stagingPoint);
            NativeContactProductionLifecycleTest.field(RemnantBrawl.class,mission,"spawnedAttackFleets",true);
            world.go(pilot,world.remoteSystem,20);
            world.closures().advance();
            assertTrue(discoverable.get());
            world.go(owner,world.remoteSystem,1500);
            world.closures().advance();
            assertTrue(discoverable.get());
            world.go(owner,world.remoteSystem,20);
            world.closures().advance();
            assertFalse(discoverable.get());
            assertEquals(RemnantBrawl.Stage.GO_TO_TARGET_SYSTEM,mission.getCurrentStage());

            var force=new AtomicInteger(100);
            var flags=NexScientistJourneyTest.World.memory();
            flags.set("$startingFP",100f);
            String target="heg-original";
            var attackers=proxy(CampaignFleetAPI.class,(method,args)->switch (method) {
                case "getId", "getFullName" -> target;
                case "getFleetPoints" -> force.get();
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            NativeContactProductionLifecycleTest.field(RemnantBrawl.class,mission,"attackFleets",new HashSet<>(Set.of(attackers)));
            mission.setCurrentStage(RemnantBrawl.Stage.BATTLE,null,null);

            CoopEncounterRounds.seal(world.save,"independent","",pilot,pilot,Set.of(pilot),Set.of(target));
            assertNotNull(CoopEncounterRounds.confirmCasualties(world.save,"independent",pilot,target,11,Set.of("escort")));
            assertNotNull(CoopEncounterRounds.settleCasualtyReturn(world.save,"independent",pilot,target));
            force.set(35);
            world.closures().advance();
            assertEquals(RemnantBrawl.Stage.BATTLE,mission.getCurrentStage());
            force.set(55);
            var party=Set.of(owner,pilot);
            CoopEncounterRounds.seal(world.save,"first","",pilot,pilot,party,Set.of(target));
            CoopEncounterRounds.recordReturnOutcome(world.save,"first",pilot,false);
            world.closures().advance();
            assertEquals(RemnantBrawl.Stage.BATTLE,mission.getCurrentStage());
            CoopEncounterRounds.seal(world.save,"pursuit","first",pilot,pilot,party,Set.of(target));
            assertNotNull(CoopEncounterRounds.confirmCasualties(world.save,"pursuit",pilot,target,12,Set.of("original-flagship")));
            force.set(30);
            world.closures().advance();
            assertEquals(RemnantBrawl.Stage.BATTLE,mission.getCurrentStage());
            assertNotNull(CoopEncounterRounds.settleCasualtyReturn(world.save,"pursuit",pilot,target));
            world.closures().advance();
            assertEquals(RemnantBrawl.Stage.COMPLETED,mission.getCurrentStage());
            world.closures().advance();
            var payouts=world.book().pending(owner);
            assertEquals(25000,payouts.stream().filter(e->"CREDITS".equals(e.kind())).mapToInt(CareerTransfers.Effect::quantity).sum());
            assertEquals(1,payouts.stream().filter(e->"nex_remnant2".equals(e.item())).count());
            assertTrue(world.book().pending(pilot).isEmpty());
            assertTrue(world.book().pending("H").isEmpty());
        } finally { CoopGuestMirrorHandle.clear(); }
    }
    static PersonAPI person(String id,String faction,AtomicReference<PersonImportance> rating){
        var fac=proxy(FactionAPI.class,(n,a)->n.equals("getId")?faction:null);
        return proxy(PersonAPI.class,(n,a)->switch(n){
            case "getId"->id;case "getFaction"->fac;case "getGender"->FullName.Gender.FEMALE;
            case "getName"->new FullName(id,"",FullName.Gender.FEMALE);
            case "getImportance"->rating.get();case "setImportance"->{rating.set((PersonImportance)a[0]);yield null;}default->null;
        });
    }
    @TestFactory Stream<DynamicTest> nativeBattleOutcomes(){
        return List.of("A","B","C").stream().flatMap(actor->Stream.of("defended","betrayed","failed").map(branch->DynamicTest.dynamicTest(actor+" "+branch,()->{
            var save=new HashMap<String,Object>();var sector=CareerEngineFixture.sector(save,new ArrayList<>());Global.setSector(sector);
            var mission=new CoopRemnantBrawl();mission.setMissionId("nex_remBrawl");
            var rating=new AtomicReference<>(PersonImportance.MEDIUM);
            var midnight=person("midnight","remnant",rating);mission.setPersonOverride(midnight);
            var admiral=person("admiral","hegemony",new AtomicReference<>(PersonImportance.HIGH));
            NativeContactProductionLifecycleTest.field(RemnantBrawl.class,mission,"admiral",admiral);
            boolean betrayed=branch.equals("betrayed"),defended=branch.equals("defended"),success=betrayed||defended;
            NativeContactProductionLifecycleTest.field(RemnantBrawl.class,mission,"betrayed",betrayed);
            var removed=new AtomicInteger();var loc=proxy(LocationAPI.class,(n,a)->{if(n.equals("removeEntity"))removed.incrementAndGet();return null;});
            var point=proxy(SectorEntityToken.class,(n,a)->n.equals("getContainingLocation")?loc:null);
            NativeContactProductionLifecycleTest.field(RemnantBrawl.class,mission,"stagingPoint",point);
            FourPlayerFieldReviewTest.field(mission,"currentStage",betrayed?RemnantBrawl.Stage.BATTLE_DEFECTED:RemnantBrawl.Stage.BATTLE);
            mission.setSuccessStage(RemnantBrawl.Stage.COMPLETED);mission.addFailureStages(RemnantBrawl.Stage.FAILED);
            mission.setCreditReward(15000);mission.setXPReward(1000);mission.setRepPersonChangesVeryHigh();mission.setRepFactionChangesHigh();
            save.put("coop.localPlayerId","H");save.put(NativeCareerMissions.REFERENCES,Map.of("battle",mission));
            CareerBoard.table(save,"owners").put("battle",actor);
            if(defended)mission.remnantVictory();else mission.hegemonyVictory();
            mission.finish();mission.remnantVictory();mission.hegemonyVictory();
            assertEquals(success,mission.getResult().success);
            assertEquals(betrayed?admiral:midnight,mission.getPerson());
            assertEquals(defended?PersonImportance.MEDIUM.next():PersonImportance.MEDIUM,rating.get());
            assertEquals(1,removed.get());assertEquals(success,sector.getMemoryWithoutUpdate().getBoolean("$nex_remBrawl_missionCompleted"));
            var t=new CareerTransfers(save,"H");for(var peer:FourPlayerCareerOrdersTest.ROOM)if(!peer.equals(actor))assertTrue(t.pending(peer).isEmpty());
            var effects=t.pending(actor);
            assertEquals(success?15000:0,effects.stream().filter(e->e.kind().equals("CREDITS")).mapToInt(CareerTransfers.Effect::quantity).sum());
            assertEquals(success?1000:0,effects.stream().filter(e->e.kind().equals("XP")).mapToInt(CareerTransfers.Effect::quantity).sum());
            assertEquals(success?1:0,effects.stream().filter(e->e.item().equals("nex_remnant2")).count());
            assertEquals(betrayed?4:2,effects.stream().filter(e->e.kind().equals(PersonalStoryStanding.KIND)).count());
        })));
    }
}
