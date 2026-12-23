package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATransverseJump;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class LegacyAcademyObjectiveTest {
    @Test void lostObjectiveFieldsAreRepairedOnlyFromTheOriginalMissionMemory() throws Exception {
        var prior=Global.getSector();
        var settings=Global.getSettings();
        var factory=Global.getFactory();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            var world=new World();
            Global.setSector(world.sector);

            var ruins=new GADataFromRuins();
            ruins.setMissionId("gaData");
            FourPlayerFieldReviewTest.field(ruins,"currentStage",GADataFromRuins.Stage.GO_TO_RUINS);
            ruins.connectWithInRangeOfCommRelay(GADataFromRuins.Stage.GET_IN_COMMS_RANGE,GADataFromRuins.Stage.COMPLETED);
            world.flags.set(CoopAcademyRuinsMission.REFERENCE,ruins);
            assertTrue(LegacyRuinsRelay.bind(world.sector,ruins));
            var rubble=world.planet("rubble",memory(new HashMap<>()));
            ruins.makeImportant(rubble,"$gaData_targetPlanet",GADataFromRuins.Stage.GO_TO_RUINS);
            ruins.getData(GADataFromRuins.Stage.GO_TO_RUINS).important.clear();
            var ambiguous=world.planet("duplicate",rubble.getMemoryWithoutUpdate());
            LegacyRuinsRelay.rebindPlanet(world.sector,ruins);
            assertNull(LegacyRuinsRelay.originalPlanet(ruins));
            world.entities.remove(ambiguous.getId());
            LegacyRuinsRelay.rebindPlanet(world.sector,ruins);
            LegacyRuinsRelay.rebindPlanet(world.sector,ruins);
            assertSame(rubble,LegacyRuinsRelay.originalPlanet(ruins));
            assertEquals(1,ruins.getData(GADataFromRuins.Stage.GO_TO_RUINS).important.size());

            var jump=new GATransverseJump();
            jump.setMissionId("gaTJ");
            FourPlayerFieldReviewTest.field(jump,"currentStage",GATransverseJump.Stage.GO_TO_OUTPOST);
            world.flags.set("$gaTJ_ref",jump);
            var original=world.planet("actual-outpost",memory(new HashMap<>()));
            jump.makeImportant(original,"$gaTJ_targetPlanet",GATransverseJump.Stage.GO_TO_OUTPOST);
            var stage=jump.getData(GATransverseJump.Stage.GO_TO_OUTPOST);
            stage.important.clear();
            var unrelated=world.planet("unrelated-outpost",memory(new HashMap<>(Map.of("$gaTJ_targetPlanet",true))));
            NativeTransverseJump.canBind(world.sector,jump);
            NativeTransverseJump.canBind(world.sector,jump);
            assertEquals(1,stage.important.size());
            assertSame(original,stage.important.get(0).entity);
            assertNotSame(unrelated,stage.important.get(0).entity);

            var probe=new GAProbePackage();
            probe.setMissionId("gaProbe");
            FourPlayerFieldReviewTest.field(probe,"currentStage",GAProbePackage.Stage.GO_TO_PROBE);
            world.flags.set("$gaProbe_ref",probe);
            var instrument=world.site("gaProbe_probe",memory(new HashMap<>()));
            var homonym=world.site("gaProbe_probe",memory(new HashMap<>(Map.of("$gaProbe_probe",true))));
            probe.makeImportant(instrument,"$gaProbe_probe",GAProbePackage.Stage.GO_TO_PROBE);
            var probeStage=probe.getData(GAProbePackage.Stage.GO_TO_PROBE);
            probeStage.important.clear();
            world.entities.put(homonym.getId(),homonym);
            CoopAcademyProbe.recoverObjective(world.sector,probe);
            assertTrue(probeStage.important.isEmpty());
            world.entities.put(instrument.getId(),instrument);
            CoopAcademyProbe.recoverObjective(world.sector,probe);
            CoopAcademyProbe.recoverObjective(world.sector,probe);
            assertEquals(1,probeStage.important.size());
            assertSame(instrument,probeStage.important.get(0).entity);
        } finally { Global.setSector(prior); Global.setSettings(settings); Global.setFactory(factory); }
    }

    private static final class World {
        final Map<String,SectorEntityToken> entities=new HashMap<>();
        final List<PlanetAPI> planets=new ArrayList<>();
        final MemoryAPI flags=memory(new HashMap<>());
        final StarSystemAPI system=proxy(StarSystemAPI.class,(key,args)->"getPlanets".equals(key)?planets:null);
        final SectorAPI sector=proxy(SectorAPI.class,(key,args)->switch(key) {
            case "getMemoryWithoutUpdate" -> flags;
            case "getStarSystems" -> List.of(system);
            case "getEntityById" -> entities.get(args[0]);
            default -> null;
        });

        PlanetAPI planet(String id,MemoryAPI memory) {
            var planet=proxy(PlanetAPI.class,(key,args)->value(id,memory,key));
            planets.add(planet);
            entities.put(id,planet);
            return planet;
        }

        SectorEntityToken site(String id,MemoryAPI memory) {
            return proxy(SectorEntityToken.class,(key,args)->value(id,memory,key));
        }

        private Object value(String id,MemoryAPI memory,String key) {
            return switch(key) {
                case "getId" -> id;
                case "getMemoryWithoutUpdate" -> memory;
                case "getStarSystem", "getContainingLocation" -> system;
                case "isAlive" -> true;
                default -> null;
            };
        }
    }
}
