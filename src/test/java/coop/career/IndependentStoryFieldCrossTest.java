package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADetectHyperspaceOddity;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADetectHyperspaceOddity.Stage;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.lwjgl.util.vector.Vector2f;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;

class IndependentStoryFieldCrossTest {
    @org.junit.jupiter.api.Test void nativeHazardFeeUsesTheOriginalOfferAndPriorPaymentSource() {
        assertEquals(25_000,NativeIndependentStory.hazardCredits(20_000,false,false));
        assertEquals(62_500,NativeIndependentStory.hazardCredits(50_000,false,false));
        assertEquals(125_000,NativeIndependentStory.hazardCredits(100_000,false,false));
        assertEquals(250_000,NativeIndependentStory.hazardCredits(200_000,false,false));
        assertEquals(5_000,NativeIndependentStory.hazardCredits(20_000,true,false));
        assertEquals(50_000,NativeIndependentStory.hazardCredits(200_000,true,false));
        assertEquals(25_000,NativeIndependentStory.hazardCredits(50_000,true,true));
    }

    @TestFactory Stream<DynamicTest> arrayPaymentAndSecondHazardPaymentAreIssuedOnlyToTheTraveller() {
        return List.of("A", "B", "C").stream().map(actor -> DynamicTest.dynamicTest(actor, () -> {
            var prior = Global.getSector();
            var factory = Global.getFactory();
            try {
                Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
                var world = new FourPlayerFieldReviewTest.World();
                var fleet = world.fleet(world.destination);
                var people = new java.util.ArrayList<PersonAPI>();
                var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                    case "isInEconomy" -> true;
                    case "getId" -> "academy";
                    case "getPrimaryEntity" -> world.array;
                    case "getPeopleCopy" -> List.copyOf(people);
                    default -> null;
                });
                var elek = proxy(PersonAPI.class, (name, args) -> switch (name) {
                    case "getId" -> "elek";
                    case "getMarket" -> market;
                    default -> null;
                });
                people.add(elek);
                var registry = proxy(ImportantPeopleAPI.class, (name, args) -> name.equals("getPerson") ? elek : null);
                var economy = proxy(EconomyAPI.class, (name, args) -> name.equals("getMarket") ? market : null);
                var sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                    case "getPersistentData" -> world.save;
                    case "getEconomy" -> economy;
                    case "getImportantPeople" -> registry;
                    case "getMemoryWithoutUpdate" -> world.global;
                    case "getPlayerFleet" -> fleet;
                    case "getCharacterData" -> proxy(com.fs.starfarer.api.campaign.CharacterDataAPI.class,
                            (m, a) -> "getMemory".equals(m) ? world.personal : null);
                    default -> null;
                });
                Global.setSector(sector);
                var mission = new GADetectHyperspaceOddity();
                mission.setMissionId("gaDHO");
                FourPlayerFieldReviewTest.field(mission, "currentStage", Stage.ARRAY_THEN_ELEK);
                FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
                NativeContactProductionLifecycleTest.field(GADetectHyperspaceOddity.class, mission, "elek", elek);
                mission.connectWithGlobalFlag(Stage.ARRAY_THEN_ELEK, Stage.GO_TO_LOCATION, "$gaDHO_gotCoordinates");
                mission.connectWithGlobalFlag(Stage.RETURN_TO_ELEK, Stage.COMPLETED, "$gaDHO_completed");
                world.save.put(NativeCareerMissions.REFERENCES, Map.of("oddity", mission));
                world.global.set("$gaDHO_ref", mission);
                var board = new NativeStoryWaypoints(sector, "H", ignored -> fleet, (p, m) -> p.equals(actor), new CareerTransfers(world.save, "H"));
                String array = "VISIT.FIELD.ODDITY_ARRAY_75";
                for (String other : List.of("H", "A", "B", "C")) {
                    if (!other.equals(actor)) board.execute(mission, actor, other, array, null);
                }
                assertEquals(Stage.ARRAY_THEN_ELEK, mission.getCurrentStage());
                assertTrue(board.choices(mission, actor, actor, null).stream().anyMatch(c -> c.id().equals(array)));
                board.execute(mission, actor, actor, array, null);
                board.execute(mission, actor, actor, array, null);
                assertEquals(Stage.ARRAY_THEN_ELEK, mission.getCurrentStage());
                var effects = new CareerTransfers(world.save, "host");
                assertEquals(List.of(75_000), effects.pending(actor).stream().filter(e -> e.kind().equals("CREDITS"))
                        .map(CareerTransfers.Effect::quantity).toList());
                String option = "VISIT.FIELD." + switch (actor) {
                    case "A" -> "ODDITY_PROMISE_TRUTH";
                    case "B" -> "ODDITY_PROMISE_LIE";
                    default -> "ODDITY_COORDINATES";
                };
                assertTrue(board.choices(mission, actor, actor, null).stream().anyMatch(c -> c.id().equals(option)));
                board.execute(mission, actor, actor, option, null);
                board.execute(mission, actor, actor, option, null);
                assertEquals(Stage.GO_TO_LOCATION, mission.getCurrentStage());
                var promises = effects.pending(actor).stream().filter(e -> e.kind().equals(NativeIndependentStory.ODDITY_PROMISE)).toList();
                assertEquals("C".equals(actor) ? 0 : 1, promises.size());
                for (var promise : promises) {
                    assertEquals("REFUSED", effects.apply("H", promise, fleet));
                    assertEquals("APPLIED", effects.apply(actor, promise, fleet));
                    assertEquals("APPLIED", new CareerTransfers(world.save, "host").apply(actor, promise, fleet));
                }
                assertEquals(!"C".equals(actor), world.personal.getBoolean("$gaDHO_promisedElekNotToRevealPatron"));
                assertEquals("B".equals(actor), world.personal.getBoolean("$gaDHO_promisedElekNotToRevealPatronLied"));
                assertEquals("B".equals(actor) ? 1 : 0, effects.pending(actor).stream().filter(e -> "$ethosLiar".equals(e.item())).count());

                FourPlayerFieldReviewTest.field(mission, "currentStage", Stage.RETURN_TO_ELEK);
                String hazard = "VISIT.FIELD.ODDITY_HAZARD";
                assertTrue(board.choices(mission, actor, actor, null).stream().anyMatch(c -> c.id().equals(hazard)));
                assertFalse(board.choices(mission, actor, actor, null).stream().anyMatch(c -> c.id().endsWith("ODDITY_PAYOUT")));
                board.execute(mission, actor, actor, hazard, null);
                assertTrue(world.global.getBoolean("$gaDHO_gotRewardAgain"));
                assertEquals(Stage.COMPLETED, mission.getCurrentStage());
                var nativeResult = new BaseHubMission.HubMissionResult();
                nativeResult.success = true;
                FourPlayerFieldReviewTest.field(mission, "result", nativeResult);
                for (int replay = 0; replay < 2; replay++) board.reconcile(Map.of("oddity", mission), Map.of("oddity", actor));
                assertEquals(List.of(75_000, 25_000), effects.pending(actor).stream().filter(e -> e.kind().equals("CREDITS"))
                        .map(CareerTransfers.Effect::quantity).toList());
                for (String other : List.of("H", "A", "B", "C")) if (!other.equals(actor)) assertTrue(effects.pending(other).isEmpty());
            } finally {
                Global.setSector(prior);
                Global.setFactory(factory);
            }
        }));
    }

    @TestFactory Stream<DynamicTest> exactOriginalTargetsAndPlayerInBothStories() {
        return List.of("A","B","C").stream().flatMap(actor -> List.of("gaDHO","sdtu").stream().map(id -> DynamicTest.dynamicTest(actor+" "+id,()->{
            var prior=Global.getSector();var settings=Global.getSettings();var factory=Global.getFactory();
            try {
                Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
                Global.setSettings(ApiProxies.whiteSettings());
                var w=new FourPlayerFieldReviewTest.World();
                Global.setSector(w.sector);
                boolean oddity=id.equals("gaDHO");
                var quest=oddity ? new GADetectHyperspaceOddity() : new TheUsurpers();
                quest.setMissionId(id);
                FourPlayerFieldReviewTest.field(quest,"doNotEndMission",true);
                var from=oddity ? GADetectHyperspaceOddity.Stage.INVESTIGATE_SHIP : TheUsurpers.Stage.EMERGENCY_INTERCEPT;
                var to=oddity ? GADetectHyperspaceOddity.Stage.RETURN_TO_ELEK : TheUsurpers.Stage.DELIVER_NEWS;
                String flag=oddity?"$gaDHO_foundOneslaught":"$sdtu_deliverNews";
                FourPlayerFieldReviewTest.field(quest,"currentStage",from);
                NativeContactProductionLifecycleTest.field(quest.getClass(),quest,oddity?"oneslaught":"debris",w.array);
                quest.connectWithGlobalFlag(from,to,flag);
                w.save.put(NativeCareerMissions.REFERENCES,Map.of("quest",quest));
                w.global.set("$"+id+"_ref",quest);w.marker.set(oddity?"$onslaughtMkI":"$sdtuAgentDebris",true);
                if (!oddity) CareerBoard.table(w.save,"commissions").put(actor,"{\"faction\":\"hegemony\"}");
                var location=new Vector2f(w.destination);
                var fleet=w.fleet(location);
                var board=new NativeStoryWaypoints(w.sector,"H",unused->fleet,(p,m)->false,new CareerTransfers(w.save,"H"));
                String choice=board.choices(quest,actor,actor,null).get(0).id();
                for (var other:List.of("H","A","B","C")) {
                    if (other.equals(actor)) continue;
                    assertTrue(board.choices(quest,actor,other,null).isEmpty());
                    board.execute(quest,actor,other,choice,null);
                    assertEquals(from,quest.getCurrentStage());
                }
                location.set(10000,0);
                board.execute(quest,actor,actor,choice,null);
                assertEquals(from,quest.getCurrentStage());
                location.set(w.destination);
                board.execute(quest,actor,actor,choice,null);
                assertEquals(to,quest.getCurrentStage());
                assertTrue(w.global.getBoolean(flag));
                assertTrue(board.choices(quest,actor,actor,null).isEmpty());
            } finally {Global.setSector(prior);Global.setSettings(settings);Global.setFactory(factory);}
        })));
    }
}
