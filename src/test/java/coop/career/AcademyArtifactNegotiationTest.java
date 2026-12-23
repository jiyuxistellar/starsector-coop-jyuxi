package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.EncounterOption;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.plugins.LevelupPlugin;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopMirrorTags;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class AcademyArtifactNegotiationTest {
    final SectorAPI sector = Global.getSector();
    final com.fs.starfarer.api.FactoryAPI factory = Global.getFactory();
    final SettingsAPI settings = Global.getSettings();

    @BeforeEach void install() {
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getColor" -> java.awt.Color.WHITE;
            case "getBonusXP" -> 1f;
            case "getLevelupPlugin" -> proxy(LevelupPlugin.class, (method, values) -> "getMaxLevel".equals(method) ? 15 : null);
            default -> null;
        }));
    }
    @AfterEach void restore() {
        Global.setSector(sector);
        Global.setFactory(factory);
        Global.setSettings(settings);
    }

    record Case(boolean pirate, EncounterOption response, String action, int credits, String story, String consequence) {}

    @TestFactory Stream<DynamicTest> allAlternativesBindToTheOriginalFleetAndActualActor() {
        return List.of("A","B","C").stream().flatMap(actor -> List.of(
                new Case(true, EncounterOption.HOLD,"GET_IT_FROM_PIRATES",12000,"",""),
                new Case(false, EncounterOption.HOLD,"GET_IT_FROM_SCAVENGER",14000,"",""),
                new Case(true, EncounterOption.DISENGAGE, "SURRENDER",0,"",""),
                new Case(true, EncounterOption.HOLD_VS_STRONGER, "COUNTER",3000,"",""),
                new Case(true, EncounterOption.ENGAGE,"KANTA",0,AcademyArtifactNegotiation.KANTA,AcademyArtifactNegotiation.BLUFF_COUNT),
                new Case(false, EncounterOption.DISENGAGE,"SURRENDER",0,"",""),
                new Case(false, EncounterOption.HOLD,"STANDOFF",22000,"",PersonalStoryStanding.KIND),
                new Case(false, EncounterOption.ENGAGE,"BLUFF",0,AcademyArtifactNegotiation.SCAVENGER,"")
        ).stream().map(scenario -> DynamicTest.dynamicTest(actor+" "+scenario.action, () -> {
            var f = new World(scenario,actor);
            var offers=f.field().choices("quest",f.mission,actor,actor,null);
            var selected=offers.stream().filter(c->c.id().endsWith("."+scenario.action+"."+scenario.credits)).findFirst().orElseThrow();
            for (String other : FourPlayerCareerOrdersTest.ROOM) if (!actor.equals(other)) {
                assertTrue(f.field().choices("quest",f.mission,actor,other,null).isEmpty());
                f.field().execute("quest",f.mission,actor,other,selected.id(),null);
            }
            assertFalse(f.field().pending("quest"));
            f.field().execute("quest",f.mission,actor,actor,selected.id(),null);
            f.reconcile();
            if (scenario.credits>0 || !scenario.story.isEmpty()) {
                assertEquals(f.start,f.mission.getCurrentStage());
                var debit=f.transfers.pending(actor).get(0);
                assertEquals(scenario.credits>0?-scenario.credits:-1,debit.quantity());
                assertEquals(scenario.story,debit.item());
                assertEquals(scenario.story.isEmpty()?"CREDITS":NativeStoryPointReceipt.KIND,debit.kind());
                assertEquals("REFUSED", f.debit("bystander", debit));
                assertEquals("APPLIED", f.debit(actor, debit));
                assertEquals("APPLIED", f.debit(actor, debit));
                assertEquals(50_000f - scenario.credits, f.wallet.get());
                assertEquals(scenario.story.isEmpty() ? 3 : 2, f.points);
                assertEquals(scenario.story.isEmpty() ? 0L : 1_600L, f.bonus);
                f.transfers.acknowledge(actor,debit.id(),"APPLIED");
                f.reconcile();
            }
            f.reconcile();
            assertEquals(GADerelictArtifact.Stage.RETURN_TO_ACADEMY,f.mission.getCurrentStage());
            assertFalse(f.field().pending("quest"));
            assertEquals(actor,new ResearchCustody(f.save).get("quest").executor());
            var effects=f.transfers.pending(actor);
            if (scenario.consequence.isEmpty()) assertTrue(effects.isEmpty());
            else {
                assertEquals(1,effects.size());
                assertEquals(scenario.consequence,effects.get(0).kind());
            }
            for (String other : FourPlayerCareerOrdersTest.ROOM) if (!actor.equals(other))
                assertTrue(f.transfers.pending(other).isEmpty());
        })));
    }

    @Test void weakenedPlayerCannotRedeemAStaleFreeSurrender() throws Exception {
        var f=new World(new Case(true,EncounterOption.DISENGAGE,"SURRENDER",0,"",""),"B");
        var action=f.field().choices("quest",f.mission,"B","B",null).stream()
                .filter(c->c.id().endsWith(".SURRENDER.0")).findFirst().orElseThrow();
        f.field().execute("quest",f.mission,"B","B",action.id(),null);
        f.response=EncounterOption.HOLD;
        f.reconcile();
        assertEquals(f.start,f.mission.getCurrentStage());
        assertFalse(f.field().pending("quest"));
        assertTrue(f.transfers.pending("B").isEmpty());
    }

    @Test void aLookalikeAtTheGuestCannotReplaceTheOriginalScavenger() throws Exception {
        var f = new World(new Case(false, EncounterOption.HOLD, "GET_IT_FROM_SCAVENGER", 14_000, "", ""), "B");
        var choice = f.field().choices("quest", f.mission, "B", "B", null).stream()
                .filter(offer -> offer.id().endsWith(".GET_IT_FROM_SCAVENGER.14000")).findFirst().orElseThrow();
        f.targetPosition.set(8_000, 0);
        assertTrue(f.field().choices("quest", f.mission, "B", "B", null).isEmpty());
        f.field().execute("quest", f.mission, "B", "B", choice.id(), null);
        assertFalse(f.field().pending("quest"));
        assertTrue(f.transfers.pending("B").isEmpty());
        f.targetPosition.set(f.actor.getLocation());
        assertTrue(f.field().choices("quest", f.mission, "B", "B", null).stream().anyMatch(offer -> offer.id().equals(choice.id())));
    }

    private static final class World {
        final Map<String,Object> save=new HashMap<>();
        final CareerTransfers transfers=new CareerTransfers(save,"H");
        final GADerelictArtifact mission=new GADerelictArtifact();
        final Object start;
        final SectorAPI sector;
        final CampaignFleetAPI actor;
        final SectorAPI local;
        final MutableValue wallet = new MutableValue(50_000f);
        final Map<String, Object> personal = new HashMap<>();
        int points = 3;
        long bonus;
        final String owner;
        final Vector2f targetPosition = new Vector2f(23, 5);
        EncounterOption response;

        World(Case scenario,String owner) throws Exception {
            this.owner=owner;
            response=scenario.response;
            var global=memory(new HashMap<>());
            String token=scenario.pirate?"$gaDA_pirate":"$gaDA_scavenger";
            var marker=memory(new HashMap<>(Map.of(token,true)));
            var visible = new java.util.ArrayList<CampaignFleetAPI>();
            var location=proxy(LocationAPI.class,(n,a)->n.equals("getFleets") ? visible : null);
            var position=new Vector2f(23,5);
            var cargo = proxy(CargoAPI.class, (n, a) -> n.equals("getCredits") ? wallet : null);
            var data = proxy(FleetDataAPI.class, (n, a) -> null);
            actor=proxy(CampaignFleetAPI.class,(name,args)->switch(name) {
                case "isAlive" -> true; case "getLocation" -> position; case "getContainingLocation" -> location; default -> null;
            });
            var ai=proxy(CampaignFleetAIAPI.class,(name,args)->{
                if (!name.equals("pickEncounterOption")) return null;
                assertSame(actor,args[1]);return response;
            });
            var faction=proxy(FactionAPI.class,(n,a)->n.equals("getId")?"independent":null);
            var person=proxy(PersonAPI.class,(n,a)->switch(n) {
                case "getId" -> "scavenger-captain"; case "getGender" -> FullName.Gender.MALE; case "getFaction" -> faction;
                case "getName" -> new FullName("Kiran","Walsh",FullName.Gender.MALE);default -> null;
            });
            var target=proxy(CampaignFleetAPI.class,(name,args)->switch(name) {
                case "isAlive" -> true;case "getId" -> "artifact-fleet";case "getMemoryWithoutUpdate" -> marker;
                case "getLocation" -> targetPosition;case "getContainingLocation" -> location;case "getAI" -> ai;
                case "isVisibleToPlayerFleet" -> true;
                case "getFaction" -> faction;case "getCommander" -> person;default -> null;
            });
            marker.set(CoopMirrorTags.NPC_MIRROR_TAG, target.getId());
            visible.add(target);
            var otherMarker = memory(new HashMap<>(Map.of(CoopMirrorTags.NPC_MIRROR_TAG, "lookalike-fleet")));
            visible.add(proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive", "isVisibleToPlayerFleet" -> true;
                case "getId" -> "lookalike-fleet";
                case "getMemoryWithoutUpdate" -> otherMarker;
                case "getLocation" -> position;
                case "getContainingLocation" -> location;
                case "getAI" -> ai;
                case "getFaction" -> faction;
                case "getCommander" -> person;
                default -> null;
            }));
            var pilot = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getCargo" -> cargo;
                case "getFleetData" -> data;
                case "getLocation" -> position;
                case "getContainingLocation" -> location;
                default -> null;
            });
            var stats = proxy(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "isPlayerStats" -> true;
                case "getStoryPoints" -> points;
                case "getLevel" -> 15;
                case "getBonusXp" -> bonus;
                case "getTotalBonusAndDeferredXPForStoryPoint" -> 1_600L;
                case "spendStoryPoints" -> { points--; bonus += 1_600; yield null; }
                default -> null;
            });
            local = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> personal;
                case "getPlayerFleet" -> pilot;
                case "getPlayerStats" -> stats;
                default -> null;
            });
            sector=proxy(SectorAPI.class,(name,args)->switch(name) {
                case "getPersistentData" -> save;case "getMemoryWithoutUpdate" -> global;case "getHyperspace" -> location;
                case "getEntityById" -> "artifact-fleet".equals(args[0])?target:null;default -> null;
            });
            Global.setSector(sector);
            mission.setMissionId("gaDA");
            start=scenario.pirate?GADerelictArtifact.Stage.GET_IT_FROM_PIRATES:GADerelictArtifact.Stage.GET_IT_FROM_SCAVENGER;
            FourPlayerFieldReviewTest.field(mission,"currentStage",start);
            FourPlayerFieldReviewTest.field(mission,"doNotEndMission",true);
            NativeContactProductionLifecycleTest.field(GADerelictArtifact.class,mission,"piratePayment",12000);
            NativeContactProductionLifecycleTest.field(GADerelictArtifact.class,mission,"piratePaymentLow",3000);
            NativeContactProductionLifecycleTest.field(GADerelictArtifact.class,mission,"scavPayment",14000);
            NativeContactProductionLifecycleTest.field(GADerelictArtifact.class,mission,"scavPaymentHigh",22000);
            mission.setStageOnGlobalFlag(GADerelictArtifact.Stage.RETURN_TO_ACADEMY,"$gaDA_gotWidget");
            var importance=new BaseHubMission.ImportanceData();
            importance.entity=target;importance.flag=token;importance.memory=marker;
            mission.getData(start).important.add(importance);
            global.set("$gaDA_ref",mission);
            save.put(NativeCareerMissions.REFERENCES,Map.of("quest",mission));
        }
        NativeFieldContracts field(){return new NativeFieldContracts(sector,"H",transfers,p->actor,(p,m)->false);}
        String debit(String player, CareerTransfers.Effect effect) {
            Global.setSector(local);
            try { return new CareerTransfers(personal, "H").apply(player, effect, local.getPlayerFleet()); }
            finally { Global.setSector(sector); }
        }
        void reconcile(){field().reconcile(Map.of("quest",mission),Map.of("quest",owner),null);}
    }
}
