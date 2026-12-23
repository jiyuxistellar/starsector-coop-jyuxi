package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant.Stage.GO_TO_MAZALOT;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class KnightPatherPatrolTest {
    private static final List<String> SEATS = List.of("H","A","B","C");

    @Test void allGuestSeatsSeeTheirOwnQualificationsAndOnlyTheOriginalFleetCanStandDown() throws Exception {
        var previous = Global.getSector();
        var settings = Global.getSettings();
        var factory = Global.getFactory();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            for (String owner : SEATS.subList(1,4)) {
                var fixture = new Fixture(owner);
                var patrol = fixture.adapter();
                patrol.observe("H",Map.of("knightPatherQualifications",63));
                var unqualified = patrol.cards("quest",fixture.mission,owner).get(0);
                assertFalse(option(unqualified,"MERCY"));
                assertFalse(option(unqualified,"SERVE"));
                assertFalse(option(unqualified,"QUESTION"));
                int qualification = "A".equals(owner) ? 1 : "B".equals(owner) ? 2 : 16;
                patrol.observe(owner,Map.of("knightPatherQualifications",qualification));
                var card = patrol.cards("quest",fixture.mission,owner).get(0);
                assertEquals("native-left-path",card.target());
                assertEquals("A".equals(owner),option(card,"MERCY"));
                assertEquals("B".equals(owner),option(card,"SERVE"));
                assertEquals("C".equals(owner),option(card,"QUESTION"));
                for (String spectator : SEATS) if (!owner.equals(spectator)) {
                    assertTrue(patrol.cards("quest",fixture.mission,spectator).isEmpty());
                    patrol.choose("quest",fixture.mission,spectator,card,"KNIGHT_PATROL_CUT");
                    assertFalse(fixture.flags.getBoolean(KnightPatherPatrol.PEACE));
                }
                String answer = "A".equals(owner) ? "MERCY" : "B".equals(owner) ? "SERVE" : "CUT";
                fixture.position.set(900,0);
                patrol.choose("quest",fixture.mission,owner,card,"KNIGHT_PATROL_" + answer);
                assertFalse(fixture.flags.getBoolean(KnightPatherPatrol.PEACE));
                fixture.position.set(10,0);
                patrol.choose("quest",fixture.mission,owner,card,"KNIGHT_PATROL_" + answer);
                patrol.choose("quest",fixture.mission,owner,card,"KNIGHT_PATROL_" + answer);
                fixture.adapter().advance(Map.of("quest",fixture.mission));
                assertTrue(fixture.flags.getBoolean(KnightPatherPatrol.PEACE));
                assertFalse(fixture.otherFlags.getBoolean(KnightPatherPatrol.PEACE));
                assertEquals(1,fixture.departures.get());
                assertEquals(0,fixture.transfers.pending("H").size());
                assertEquals("C".equals(owner) ? 0 : 2,fixture.transfers.pending(owner).stream()
                        .filter(effect -> PersonalStoryStanding.KIND.equals(effect.kind())).count());
            }
        } finally { Global.setSector(previous); Global.setSettings(settings); Global.setFactory(factory); }
    }

    @Test void cottonBluffUsesTheOriginalPatrolAndTheOwnersPaidReceiptAfterRebinding() throws Exception {
        var previous = Global.getSector();
        var settings = Global.getSettings();
        var factory = Global.getFactory();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            var fixture = new Fixture("B");
            var patrol = fixture.adapter();
            var report = new HashMap<String,Object>();
            fixture.personal.put("$metBrotherCotton",true);
            fixture.personal.put("$luddicAttitudeFaithful",5);
            fixture.personal.put("$luddicAttitudePather",5);
            KnightPatherPatrol.write(fixture.sector,report);
            patrol.observe("B",report);
            var card = patrol.cards("quest",fixture.mission,"B").get(0);
            assertTrue(option(card,"BLUFF"));
            assertTrue(option(card,"MERCY"));
            assertFalse(option(card,"SERVE"));
            assertTrue(KnightPatherPatrol.localStory(fixture.sector,fixture.players.get("B"),card.target()));
            patrol.choose("quest",fixture.mission,"B",card,"KNIGHT_PATROL_BLUFF");
            var debit = fixture.transfers.pending("B").get(0);
            assertEquals(KnightPatherPatrol.STORY,debit.item());
            assertEquals("native-left-path",debit.payload());
            fixture.transfers.acknowledge("C",debit.id(),"APPLIED");
            patrol = fixture.adapter();
            patrol.advance(Map.of("quest",fixture.mission));
            assertFalse(fixture.flags.getBoolean(KnightPatherPatrol.PEACE));
            fixture.transfers.acknowledge("B",debit.id(),"APPLIED");
            patrol.advance(Map.of("quest",fixture.mission));
            patrol.advance(Map.of("quest",fixture.mission));
            assertTrue(fixture.flags.getBoolean(KnightPatherPatrol.PEACE));
            assertEquals(1,fixture.departures.get());
            assertEquals(1,fixture.transfers.pending("B").stream().filter(effect -> "$heardCottonHearsSong".equals(effect.item())).count());
        } finally { Global.setSector(previous); Global.setSettings(settings); Global.setFactory(factory); }
    }

    private static boolean option(CareerBoard.Card card, String name) {
        return card.choices().stream().anyMatch(choice -> ("KNIGHT_PATROL_" + name).equals(choice.id()));
    }

    private static final class Fixture {
        final Map<String,Object> save = new HashMap<>(), personal = new HashMap<>();
        final CampaignFleetAPI origin;
        final Map<String,CampaignFleetAPI> players = new HashMap<>();
        final LuddicKnightErrant mission = new LuddicKnightErrant();
        final MemoryAPI flags = ApiProxies.memory(new HashMap<>()), otherFlags = ApiProxies.memory(new HashMap<>());
        final Vector2f position = new Vector2f(10,0);
        final CareerTransfers transfers = new CareerTransfers(save,"room");
        final AtomicInteger departures = new AtomicInteger();
        final SectorAPI sector;
        final String owner;

        Fixture(String owner) throws Exception {
            this.owner = owner;
            var world = ApiProxies.memory(new HashMap<>());
            var character = proxy(MemoryAPI.class,(method,args) -> switch (method) {
                case "getBoolean" -> Boolean.TRUE.equals(personal.get(args[0]));
                case "getInt" -> personal.getOrDefault(args[0],0);
                default -> null;
            });
            var fleets = new ArrayList<CampaignFleetAPI>();
            var safePoint = proxy(SectorEntityToken.class,(method,args) -> null);
            var location = proxy(LocationAPI.class,(method,args) -> switch (method) {
                case "getFleets" -> fleets;
                case "createToken" -> safePoint;
                default -> null;
            });
            var faction = proxy(FactionAPI.class,(method,args) -> "getId".equals(method) ? Factions.LUDDIC_PATH : null);
            var person = proxy(PersonAPI.class,(method,args) -> switch (method) {
                case "getId" -> "original-native-pather-commander";
                case "getFaction" -> faction;
                case "getName" -> new FullName("Abel","Path",FullName.Gender.MALE);
                case "getGender" -> FullName.Gender.MALE;
                default -> null;
            });
            origin = proxy(CampaignFleetAPI.class,(method,args) -> switch (method) {
                case "getId" -> "native-left-path";
                case "getFaction" -> faction;
                case "getCommander" -> person;
                case "getLocation" -> new Vector2f(15,0);
                case "getContainingLocation" -> location;
                case "getMemoryWithoutUpdate" -> flags;
                case "isAlive" -> true;
                case "clearAssignments" -> { departures.incrementAndGet(); yield null; }
                default -> null;
            });
            var wrong = proxy(CampaignFleetAPI.class,(method,args) -> switch (method) {
                case "getId" -> "unrelated-pather";
                case "getFaction" -> faction;
                case "getLocation" -> new Vector2f(900,0);
                case "getContainingLocation" -> location;
                case "getMemoryWithoutUpdate" -> otherFlags;
                case "isAlive" -> true;
                default -> null;
            });
            fleets.addAll(List.of(origin,wrong));
            otherFlags.set(KnightPatherPatrol.STOCK,true);
            for (String seat : SEATS) players.put(seat,proxy(CampaignFleetAPI.class,(method,args) -> switch(method) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> seat.equals(owner) ? position : new Vector2f(900,0);
                default -> null;
            }));
            sector = proxy(SectorAPI.class,(method,args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> world;
                case "getPlayerMemoryWithoutUpdate" -> character;
                case "getPlayerFleet" -> players.get("H");
                case "getHyperspace" -> location;
                default -> null;
            });
            Global.setSector(sector);
            FourPlayerFieldReviewTest.field(mission,"currentStage",GO_TO_MAZALOT);
            world.set(NativeKnightOptions.REF,mission);
            flags.set(KnightPatherPatrol.STOCK,true);
            flags.set(NativeKnightOptions.REF,mission);
            flags.set(CoopMissionPursuit.OWNER,owner);
            var original = new BaseHubMission.ImportanceData();
            original.entity = origin;
            original.memory = flags;
            mission.getData(GO_TO_MAZALOT).important.add(original);
        }

        KnightPatherPatrol adapter() { return new KnightPatherPatrol(sector,"H",transfers,players::get,Map.of("quest",owner)); }
    }
}
