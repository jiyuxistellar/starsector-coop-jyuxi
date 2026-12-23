package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.intel.missions.remnant.RemnantQuestUtils;
import exerelin.campaign.intel.missions.remnant.RemnantSalvation;
import org.json.JSONObject;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

import static coop.testing.ApiProxies.proxy;
import static exerelin.campaign.intel.missions.remnant.RemnantSalvation.Stage;
import static org.junit.jupiter.api.Assertions.*;

class NexSalvationJourneyTest {
    @ParameterizedTest
    @CsvSource({"A,COMPLETED", "B,FAILED", "A,BAD_END", "B,ABANDONED", "A,ABANDONED_LATE", "A,EPILOGUE"})
    void originalQuoteClueSitesAndNativeResultStayWithTheSamePlayer(String actor,String ending) throws Exception {
        var oldSector=Global.getSector();
        var oldSettings=Global.getSettings();
        var oldFactory=Global.getFactory();
        try {
            var world=new NexScientistJourneyTest.World();
            world.docks.clear();
            world.docks.put(actor,"prism");
            String observer="A".equals(actor)?"B":"A";
            var contact=world.dissonant();
            world.addedPeople.put(RemnantQuestUtils.PERSON_TOWERING,proxy(PersonAPI.class,(key,args)->switch (key) {
                case "getNameString" -> "Mauve Towering";
                case "getId" -> RemnantQuestUtils.PERSON_TOWERING;
                default -> null;
            }));
            var hub=new BaseMissionHub(contact);
            BaseMissionHub.set(contact,hub);
            var spec=new PersonMissionSpec(new JSONObject().put("mission id",NexMissionWork.REMNANT_SALVATION)
                    .put("plugin",RemnantSalvation.class.getName()));
            var mission=new RemnantSalvation();
            mission.setMissionId(NexMissionWork.REMNANT_SALVATION);
            mission.setGenRandom(new Random(8));
            mission.setPersonOverride(contact);
            mission.setHub(hub);
            mission.setCreator(proxy(HubMissionCreator.class,(method,args)->switch (method) {
                case "getSpec" -> spec;
                case "getSpecId" -> NexMissionWork.REMNANT_SALVATION;
                default -> null;
            }));
            mission.setStartingStage(Stage.GO_TO_BASE);
            mission.addSuccessStages(Stage.COMPLETED);
            mission.addFailureStages(Stage.FAILED,Stage.BAD_END);
            mission.setCreditReward(28000);
            mission.setXPReward(1200);
            mission.setRepPersonChangesVeryHigh();
            mission.setRepFactionChangesHigh();
            var base=port(world,"base",world.academySystem,15,new AtomicReference<>());
            var target=port(world,"target",world.remoteSystem,1700,new AtomicReference<>());
            var arroyoRef=new AtomicReference<PersonAPI>();
            var hiddenArroyo=new AtomicBoolean(true);
            var arroyoPort=port(world,"arroyo-port",world.academySystem,1300,arroyoRef,hiddenArroyo);
            var arroyoFlags=NexScientistJourneyTest.World.memory();
            var arroyo=proxy(PersonAPI.class,(key,data)->switch (key) {
                case "getId" -> People.ARROYO;
                case "getMarket" -> arroyoPort;
                case "getMemory", "getMemoryWithoutUpdate" -> arroyoFlags;
                default -> null;
            });
            arroyoRef.set(arroyo);
            world.addedPeople.put(People.ARROYO,arroyo);
            NexMissionSite.field(RemnantSalvation.class,"base",MarketAPI.class).set(mission,base);
            NexMissionSite.field(RemnantSalvation.class,"target",MarketAPI.class).set(mission,target);
            NexMissionSite.field(RemnantSalvation.class,"arroyoMarket",MarketAPI.class).set(mission,arroyoPort);
            var towerSystem=proxy(StarSystemAPI.class,(k,a)->"getHyperspaceAnchor".equals(k) ? world.academy : null);
            NexMissionSite.field(RemnantSalvation.class,"remnantSystem",StarSystemAPI.class).set(mission,towerSystem);
            mission.makeImportant(base,"$nex_remSalvation_base_imp",Stage.GO_TO_BASE);
            mission.makeImportant(contact,"$nex_remSalvation_returnStage_imp",Stage.RETURN_TO_MIDNIGHT);
            var wreck=site("remnant-wreck",world.remoteSystem,35);
            wreck.getMemoryWithoutUpdate().set("$nex_remSalvation_flagship1",true);
            mission.makeImportant(wreck,"$nex_remSalvation_flagship1_impFlag",Stage.INVESTIGATE_LEADS);
            hub.getOfferedMissions().add(mission);
            world.global.set(NexSalvationJourney.REF,mission);

            var local=NexScientistJourneyTest.World.memory();
            local.set("$missionId",NexMissionWork.REMNANT_SALVATION);
            var dialog=proxy(InteractionDialogAPI.class,(key,data)->"getInteractionTarget".equals(key)
                    ? proxy(SectorEntityToken.class,(name,args)->"getActivePerson".equals(name) ? contact : null) : null);
            var memoryMap=Map.of(MemKeys.LOCAL,local);
            assertSame(mission,NexMissionWork.dialogMission(dialog,memoryMap,"nex_remSalvation_accept"));
            assertNull(NexMissionWork.dialogMission(dialog,memoryMap,"nex_remBrawl_accept"));

            var journey=journey(world);
            var start=journey;
            var offers=new NexPrivateOffers(world.sector,"H",world.book(),world::docked,
                    (player,offer,originalHub)->start.accept(player,(RemnantSalvation)offer,originalHub));
            var offer=Map.<String,Object>of("dockMarket","prism","nexContact",contact.getId(),
                    "nexContactOffers",List.of(NexMissionWork.REMNANT_SALVATION));
            offers.contact(actor,offer);
            var quote=offers.cards(actor).get(0);
            assertTrue(offers.execute(actor,quote,"accept").contains("已接取"));
            assertFalse(offers.execute(actor,quote,"accept").contains("已接取"));
            assertEquals(Stage.GO_TO_BASE,mission.getCurrentStage());
            for (var market:List.of(base,arroyoPort,target)) assertTrue(market.getMemoryWithoutUpdate().getBoolean(MemFlags.STORY_CRITICAL));
            assertEquals(target.getName(),world.global.getString("$nex_remSalvation_targetNamePermanent"));
            String id=NativeCareerMissions.savedIdentity(world.sector,mission);
            world.closures().advance();
            assertEquals(0,mission.getCreditsReward());

            assertTrue(onlyAbandon(journey,actor));
            world.go(actor,world.academySystem,15);
            world.docks.put(actor,"base");
            assertTrue(journey.cards(observer).isEmpty());
            choose(journey,actor,"BASE");
            assertEquals(Stage.INVESTIGATE_LEADS,mission.getCurrentStage());
            journey=journey(world);
            world.go(actor,world.remoteSystem,35);
            assertTrue(onlyAbandon(journey,actor));
            NexMissionSite.field(RemnantSalvation.class,"defeatedFleet1",boolean.class).set(mission,true);
            choose(journey,actor,"TOWERING");
            assertTrue(mission.getTalkedToTowering1());
            assertTrue(wreck.getMemoryWithoutUpdate().getBoolean("$nex_remSalvation_seenAfterBattle1Dialog"));
            assertEquals(Stage.INVESTIGATE_LEADS,mission.getCurrentStage());
            world.go(actor,world.academySystem,1300);
            world.docks.put(actor,"arroyo-port");
            assertTrue(onlyAbandon(journey,actor));
            world.go(actor,world.sourceSystem,0);
            world.docks.put(actor,"prism");
            choose(journey,actor,"ARROYO_CONTACT");
            assertFalse(hiddenArroyo.get());
            world.go(actor,world.academySystem,1300);
            world.docks.put(actor,"arroyo-port");
            choose(journey,actor,"ARROYO");
            assertEquals(Stage.RETURN_TO_MIDNIGHT,mission.getCurrentStage());
            assertEquals(1,world.book().pending(actor).stream().filter(e->NexSalvationJourney.WITNESS.equals(e.kind())).count());
            assertEquals(1,world.book().pending(actor).stream().filter(e->"STORY".equals(e.kind())).count());
            assertFalse(world.global.getBoolean("$nex_witnessed_arroyo_attempted_assassination"));
            world.go(actor,world.sourceSystem,0);
            world.docks.put(actor,"prism");
            choose(journey(world),actor,"DEFEND");
            assertEquals(Stage.DEFEND_PLANET,mission.getCurrentStage());

            CoopEncounterRounds.seal(world.save,"withdrawn","",actor,actor,java.util.Set.of(actor),List.of("first-probe"));
            CoopEncounterRounds.recordReturnOutcome(world.save,"withdrawn",actor,false);
            world.closures().advance();
            assertEquals(Stage.DEFEND_PLANET,mission.getCurrentStage());
            if (ending.startsWith("ABANDONED")) {
                if (ending.endsWith("_LATE")) NexMissionSite.field(BaseHubMission.class,"elapsed",float.class).set(mission,5f);
                choose(journey(world),actor,NexSalvationJourney.ABANDON);
                assertEquals(BaseHubMission.Abandon.ABANDON,mission.getCurrentStage());
                for (var market:List.of(base,arroyoPort,target))
                    assertFalse(Misc.flagHasReason(market.getMemoryWithoutUpdate(),MemFlags.STORY_CRITICAL,"nex_remSalvation"));
            } else if ("EPILOGUE".equals(ending)) {
                mission.makeImportant(contact,"$nex_remSalvation_epilogue",Stage.EPILOGUE);
                mission.setCurrentStage(Stage.EPILOGUE,null,null);
                var closures=world.closures();
                var epilogue=closures.cards(actor).stream().filter(c->c.id().equals(NexRemnantClosures.PREFIX+id)).findFirst().orElseThrow();
                assertFalse(closures.execute(observer,epilogue,"salvation").contains("已提交"));
                assertTrue(closures.execute(actor,epilogue,"salvation").contains("已提交"));
                assertEquals(Stage.COMPLETED,mission.getCurrentStage());
                assertTrue(world.global.getBoolean("$nex_remSalvation_missionDone"));
                assertEquals(3,world.book().pending(actor).stream().filter(e->"STORY".equals(e.kind())).mapToInt(CareerTransfers.Effect::quantity).sum());
            } else {
                mission.setCurrentStage(Stage.valueOf(ending),null,null);
            }
            world.closures().advance();
            world.closures().advance();
            var state=new NexSalvationOutcomes(world.sector,world.book()).terms(id);
            assertEquals(switch (ending) {
                case "EPILOGUE" -> "COMPLETED";
                case "ABANDONED_LATE" -> "ABANDONED";
                default -> ending;
            },state.phase());
            assertEquals(actor,state.actor());
            assertEquals(List.of("COMPLETED","EPILOGUE").contains(ending)?28000:0,world.book().pending(actor).stream()
                    .filter(e->"CREDITS".equals(e.kind())).mapToInt(CareerTransfers.Effect::quantity).sum());
            assertEquals(List.of("COMPLETED", "EPILOGUE").contains(ending) ? 1 : 0,
                    world.book().pending(actor).stream().filter(e -> "nex_remnant3".equals(e.item())).count());
            if (ending.startsWith("ABANDONED")) assertEquals(ending.endsWith("_LATE")?2:0,
                    world.book().pending(actor).stream().filter(e->CoopGuestMilitaryBountyStanding.KIND.equals(e.kind())).count());
            assertTrue(world.book().pending(observer).isEmpty());
            assertTrue(world.book().pending("H").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }

    private static NexSalvationJourney journey(NexScientistJourneyTest.World world) {
        return new NexSalvationJourney(world.sector,"H",world.book(),world::docked,world.references(),world.owners);
    }

    private static void choose(NexSalvationJourney journey,String actor,String option) {
        var card=journey.cards(actor).stream().filter(row->row.choices().get(0).id().equals(option)).findFirst().orElseThrow();
        assertTrue(journey.execute(actor,card,option).contains("已由本人"),option);
        assertFalse(journey.execute(actor,card,option).contains("已由本人"),option);
    }

    private static boolean onlyAbandon(NexSalvationJourney journey,String actor) {
        var cards=journey.cards(actor);
        return cards.size()==1 && NexSalvationJourney.ABANDON.equals(cards.get(0).choices().get(0).id());
    }

    private static MarketAPI port(NexScientistJourneyTest.World world,String id,StarSystemAPI system,float position,
                                  AtomicReference<PersonAPI> contact) {
        return port(world,id,system,position,contact,new AtomicBoolean(false));
    }

    private static MarketAPI port(NexScientistJourneyTest.World world,String id,StarSystemAPI system,float position,
                                  AtomicReference<PersonAPI> contact,AtomicBoolean hidden) {
        var point=site(id,system,position);
        var flags=NexScientistJourneyTest.World.memory();
        var planet=proxy(PlanetAPI.class,(key,data)->"getId".equals(key) ? id+"-planet" : null);
        var entry=proxy(CommDirectoryEntryAPI.class,(key,data)->switch (key) {
            case "isHidden" -> hidden.get();
            case "setHidden" -> {hidden.set((Boolean)data[0]);yield null;}
            default -> null;
        });
        var comms=proxy(CommDirectoryAPI.class,(key,data)->"getEntryForPerson".equals(key) && data[0]==contact.get()?entry:null);
        var port=proxy(MarketAPI.class,(key,data)->switch (key) {
            case "getId", "getName" -> id;
            case "getPrimaryEntity" -> point;
            case "getPeopleCopy" -> contact.get()==null?List.of():List.of(contact.get());
            case "getCommDirectory" -> comms;
            case "getPlanetEntity" -> planet;
            case "getMemory", "getMemoryWithoutUpdate" -> flags;
            case "isInEconomy" -> true;
            default -> null;
        });
        world.addedMarkets.put(id,port);
        return port;
    }

    private static SectorEntityToken site(String id,StarSystemAPI location,float position) {
        var flags=NexScientistJourneyTest.World.memory();
        return proxy(SectorEntityToken.class,(key,data)->switch (key) {
            case "getId", "getName" -> id;
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(position,0);
            case "getMemory", "getMemoryWithoutUpdate" -> flags;
            case "isAlive" -> true;
            default -> null;
        });
    }
}
