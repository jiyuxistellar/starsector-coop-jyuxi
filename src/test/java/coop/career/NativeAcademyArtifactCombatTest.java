package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.career.fixtures.CareerEngineFixture;
import org.junit.jupiter.api.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact.Stage.*;
import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeAcademyArtifactCombatTest {
    final SectorAPI sector = Global.getSector();
    final com.fs.starfarer.api.FactoryAPI factory = Global.getFactory();
    final com.fs.starfarer.api.SettingsAPI settings = Global.getSettings();

    @BeforeEach void install() {
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }
    @AfterEach void restore() {
        Global.setSector(sector);
        Global.setFactory(factory);
        Global.setSettings(settings);
    }

    @TestFactory Stream<DynamicTest> realTargetAndFinalVictoryRequiredBeforeTransferableCustody() {
        return List.of("A", "B", "C").stream().flatMap(owner -> List.of(GET_IT_FROM_PIRATES, GET_IT_FROM_SCAVENGER)
                .stream().map(stage -> DynamicTest.dynamicTest(owner + " " + stage, () -> {
                    var f = new World(stage, owner);
                    f.round("unrelated", owner, "different-fleet", true, true);
                    f.round("wrong-seat", "H", "target", true, true, Set.of("H"));
                    f.round("lost", owner, "target", true, false);
                    f.round("pending", owner, "target", false, true);
                    f.resume();
                    assertEquals(stage, f.mission.getCurrentStage());
                    assertEquals("BEFORE", f.custody().get("artifact").state());
                    if (stage == GET_IT_FROM_PIRATES) {
                        f.round("won", "H", "target", true, true, Set.of("H", owner));
                    } else {
                        f.round("won", owner, "target", true, false);
                        // A victorious encounter can produce the stock salvage clue without destroying the whole fleet.
                        f.save.put("coop.delegatedBattleJournal.v1", Map.of("won:phase", "CLOSED",
                                "won:settlement", "READY", "won:outcome", "WIN"));
                    }
                    f.resume();
                    f.resume();
                    assertEquals(RETURN_TO_ACADEMY, f.mission.getCurrentStage());
                    var custody = f.custody();
                    var entry = custody.presence("artifact", false, 100);
                    assertEquals(owner, entry.holder());
                    var recipient = owner.equals("C") ? "A" : "C";
                    assertFalse(custody.take("artifact", entry.version(), recipient, 109, 10));
                    assertTrue(custody.take("artifact", entry.version(), recipient, 110, 10));
                    assertTrue(custody.deliverable(custody.get("artifact"), recipient));
                    assertFalse(custody.deliverable(custody.get("artifact"), owner));
                })));
    }

    @Test void aSavedCombatClaimSurvivesTheTransitionBeforeCustodyWasRecorded() throws Exception {
        var f = new World(GET_IT_FROM_PIRATES, "B");
        CareerBoard.table(f.save, "academyArtifactCombatClaims").put("artifact", "B");
        f.global.set("$gaDA_gotWidget", true);
        FourPlayerFieldReviewTest.field(f.mission, "currentStage", RETURN_TO_ACADEMY);
        f.resume();
        assertEquals("B", f.custody().get("artifact").executor());
        assertTrue(CareerBoard.table(f.save, "academyArtifactCombatClaims").isEmpty());
    }

    private static final class World {
        final Map<String, Object> save = new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI global = memory(new HashMap<>());
        final GADerelictArtifact mission = new GADerelictArtifact();
        final SectorAPI sector;
        final String owner;

        World(GADerelictArtifact.Stage stage, String owner) throws Exception {
            this.owner = owner;
            var targetFlag = stage == GET_IT_FROM_PIRATES ? "$gaDA_pirate" : "$gaDA_scavenger";
            var marker = memory(new HashMap<>(Map.of(targetFlag, true)));
            var target = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "target";
                case "getMemoryWithoutUpdate" -> marker;
                default -> null;
            });
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getEntityById" -> null;
                default -> null;
            });
            Global.setSector(sector);
            mission.setMissionId("gaDA");
            FourPlayerFieldReviewTest.field(mission, "currentStage", stage);
            FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
            var important = new BaseHubMission.ImportanceData();
            important.entity = target;
            important.memory = marker;
            important.flag = targetFlag;
            mission.getData(stage).important.add(important);
            mission.setStageOnGlobalFlag(RETURN_TO_ACADEMY, "$gaDA_gotWidget");
            save.put(NativeCareerMissions.REFERENCES, Map.of("artifact", mission));
            global.set("$gaDA_ref", mission);
            custody().observe("artifact", stage.name(), false, true, owner);
        }
        ResearchCustody custody() { return new ResearchCustody(save); }
        void resume() { CoopAcademyArtifactPickup.recoverAfterBattle(sector, mission, "artifact", owner, custody()); }
        void round(String round, String actor, String target, boolean settled, boolean defeat) {
            round(round, actor, target, settled, defeat, Set.of("H", "A", "B", "C"));
        }
        void round(String round, String actor, String target, boolean settled, boolean defeat, Set<String> participants) {
            CoopEncounterRounds.seal(save, round, "", actor, actor, participants, List.of(target));
            CoopEncounterRounds.confirmCasualties(save, round, actor, target, 10L, Set.of("enemy-member"));
            if (defeat) {
                CoopEncounterRounds.confirmDefeat(save, round, actor, target, 10L);
                if (settled) CoopEncounterRounds.settleDefeatReturn(save, round, actor, target);
            }
            if (settled) CoopEncounterRounds.settleCasualtyReturn(save, round, actor, target);
        }
    }
}
