package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact.Stage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.ImportanceData;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static coop.testing.ApiProxies.whiteSettings;
import static org.junit.jupiter.api.Assertions.*;

class AcademyArtifactHandoffTest {
    @Test
    void onlyInvitedNearbyPlayerCanAcceptAndReturnTheOriginalWidgetAfterReload() throws Exception {
        var oldFactory = Global.getFactory();
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(whiteSettings());
        try {
            var save = new HashMap<String, Object>();
            var mission = new GADerelictArtifact();
            var engine = CareerEngineFixture.sector(save, List.<IntelInfoPlugin>of(mission));
            var location = proxy(LocationAPI.class, (name, args) -> List.of());
            var positions = new HashMap<String, Vector2f>();
            var credits = new MutableValue(0);
            var experience = new AtomicLong();
            var cargo = proxy(CargoAPI.class, (name, args) -> name.equals("getCredits") ? credits : null);
            var stats = proxy(MutableCharacterStatsAPI.class, (name, args) -> {
                if (name.equals("addXP")) experience.addAndGet((long) args[0]);
                return null;
            });
            var host = fleet("H", location, positions, cargo);
            for (String peer : Set.of("A", "B", "C"))
                CoopGuestMirrorHandle.publish(peer, fleet(peer, location, positions, null));
            var sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> host;
                case "getPlayerStats" -> stats;
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate", "getMemory" -> engine.getMemoryWithoutUpdate();
                case "getIntelManager" -> engine.getIntelManager();
                case "getListenerManager" -> engine.getListenerManager();
                default -> null;
            });
            Global.setSector(sector);
            var station = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId", "getName" -> "galatia";
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
            var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getPrimaryEntity" -> station;
                case "getId" -> "galatia";
                default -> null;
            });
            var personMemory = memory(new HashMap<>(Map.of("$gaDA_returnHere", true)));
            var contact = proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getId" -> "sebestyen";
                case "getMarket" -> market;
                case "getMemoryWithoutUpdate" -> personMemory;
                default -> null;
            });
            mission.setMissionId("gaDA");
            mission.setPersonOverride(contact);
            mission.setCreditReward(8000);
            mission.setXPReward(1200);
            mission.setRepRewardPerson(0f);
            mission.setRepRewardFaction(0f);
            mission.setSuccessStage(Stage.COMPLETED);
            mission.connectWithGlobalFlag(Stage.RETURN_TO_ACADEMY, Stage.COMPLETED, "$gaDA_returnedWidget");
            FourPlayerFieldReviewTest.field(mission, "currentStage", Stage.RETURN_TO_ACADEMY);
            var marker = new ImportanceData();
            marker.person = contact;
            marker.memory = personMemory;
            marker.flag = "$gaDA_returnHere";
            mission.getData(Stage.RETURN_TO_ACADEMY).important.add(marker);
            var world = sector.getMemoryWithoutUpdate();
            world.set("$gaDA_ref", mission);
            world.set("$gaDA_gotWidget", true);
            save.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of("artifact", mission)));
            new ResearchCustody(save).confirmAcquisition("artifact", Stage.RETURN_TO_ACADEMY.name(), "A");

            var board = board(sector);
            var a = row(board, "A");
            var request = AcademyArtifactHandoff.option("B");
            assertTrue(board.apply("A", "offer", a.id(), a.revision(), request).contains("确认前"));
            assertFalse(row(board, "C").choices().stream().anyMatch(c -> c.id().equals(AcademyArtifactHandoff.ACCEPT)));
            var b = row(board, "B");
            positions.get("B").x = 900;
            assertTrue(board.apply("B", "far", b.id(), b.revision(), AcademyArtifactHandoff.ACCEPT).contains("变化"));
            positions.get("B").x = 0;

            board = board(sector);
            b = row(board, "B");
            assertTrue(board.apply("B", "accept", b.id(), b.revision(), AcademyArtifactHandoff.ACCEPT).contains("已接收"));
            assertEquals("B", new ResearchCustody(save).get("artifact").executor());
            assertFalse(row(board, "A").choices().stream().anyMatch(c -> c.id().equals("RETURN_WIDGET")));
            b = row(board, "B");
            assertEquals("原生委托已完成", board.apply("B", "return", b.id(), b.revision(), "RETURN_WIDGET"));
            assertEquals(Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(mission.getResult().success);
            assertEquals(8000, mission.getResult().reward);
            assertEquals(1200, mission.getResult().xp);
            assertEquals(8000, credits.get());
            assertEquals(1200, experience.get());
            board = board(sector);
            assertEquals("原生委托已完成", board.apply("B", "return", b.id(), b.revision(), "RETURN_WIDGET"));
            assertEquals("DELIVERED", new ResearchCustody(save).get("artifact").state());
            assertEquals(8000, credits.get());
            assertEquals(1200, experience.get());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    private static CampaignFleetAPI fleet(String player, LocationAPI location, Map<String, Vector2f> positions, CargoAPI cargo) {
        var position = new Vector2f();
        positions.put(player, position);
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getName", "getId" -> player;
            case "isAlive" -> true;
            case "getLocation" -> position;
            case "getContainingLocation" -> location;
            case "getCargo" -> cargo;
            default -> null;
        });
    }

    private static CareerBoard board(SectorAPI sector) {
        var state = sector.getPersistentData();
        var transfers = new CareerTransfers(state, "room");
        var missions = new NativeCareerMissions(sector, "H", Set.of("A", "B", "C")::contains, () -> 5, () -> 5,
                transfers, new CareerEntitlements(state, transfers, null), (player, market) -> true);
        return new CareerBoard(state, new CareerBoard.Actions() {
            public List<CareerBoard.Card> view(String player) {
                missions.scan();
                return missions.cards(player);
            }
            public String execute(String player, CareerBoard.Card card, String choice) { return missions.execute(player, card, choice); }
        });
    }

    private static CareerBoard.Card row(CareerBoard board, String player) {
        return board.view(player).stream().filter(card -> card.id().equals("artifact")).findFirst().orElseThrow();
    }
}
