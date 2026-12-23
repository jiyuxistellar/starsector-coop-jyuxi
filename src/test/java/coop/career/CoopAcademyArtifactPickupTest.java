package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.ImportanceData;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.StageData;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class CoopAcademyArtifactPickupTest {
    @Test
    void stockMissionSetterSerializesTheEnumNameAndBasicOffersAreRecognized() {
        var factory = Global.getFactory();
        Global.setFactory(proxy(FactoryAPI.class, Map.of("createMemory", ApiProxies.memory(new HashMap<>()))));
        try {
            var memory = ApiProxies.memory(new HashMap<>());
            var mission = new ArtifactMission(memory);
            mission.setVariant(GADerelictArtifact.Variation.BASIC);
            mission.updateInteractionData(null, Map.of(MemKeys.LOCAL, memory, MemKeys.ENTITY, memory));
            assertEquals("BASIC", memory.get("$gaDA_variation"));
            assertEquals(GADerelictArtifact.Variation.BASIC, CoopAcademyArtifactPickup.nativeVariant(mission));
            assertTrue(CoopAcademyArtifactPickup.direct(CoopAcademyArtifactPickup.nativeVariant(mission)));
        } finally {
            Global.setFactory(factory);
        }
    }

    @Test
    void directNativeBranchesRecoverOneWidgetFromTheExactMarker() {
        var factory = Global.getFactory();
        var fixture = CareerEngineFixture.factory();
        Global.setFactory((FactoryAPI) Proxy.newProxyInstance(FactoryAPI.class.getClassLoader(),
                new Class<?>[]{FactoryAPI.class}, (proxy, method, args) -> method.getName().equals("createMemory")
                ? ApiProxies.memory(new HashMap<>()) : method.invoke(fixture, args)));
        try {
            var global = ApiProxies.memory(new HashMap<>());
            var save = new HashMap<String, Object>();
            var sector = proxy(SectorAPI.class, Map.of("getMemoryWithoutUpdate", global, "getPersistentData", save));
            var location = proxy(LocationAPI.class, Map.of("getFleets", List.of()));
            var entity = proxy(SectorEntityToken.class, Map.of("isAlive", true, "getContainingLocation", location,
                    "getLocation", new Vector2f(100, 0), "getMemoryWithoutUpdate",
                    ApiProxies.memory(new HashMap<>(Map.of("$gaDA_entity", true)))));
            var actor = proxy(CampaignFleetAPI.class, Map.of("getContainingLocation", location,
                    "getLocation", new Vector2f(110, 0), "isAlive", true));
            var mission = new ArtifactMission(global);
            var marker = new ImportanceData();
            marker.flag = "$gaDA_entity";
            marker.entity = entity;
            mission.source.important.add(marker);
            global.set("$gaDA_ref", mission);
            save.put(NativeCareerMissions.REFERENCES, Map.of("artifact", mission));
            var custody = new ResearchCustody(save);

            assertNull(CoopAcademyArtifactPickup.available(sector, mission, actor));
            mission.setVariant(GADerelictArtifact.Variation.REMNANTS);
            assertSame(entity, CoopAcademyArtifactPickup.available(sector, mission, actor));
            assertTrue(CoopAcademyArtifactPickup.take(sector, mission, "artifact", "A", actor, custody));
            assertEquals(GADerelictArtifact.Stage.RETURN_TO_ACADEMY, mission.stage);
            assertEquals("A", custody.get("artifact").executor());
            assertFalse(CoopAcademyArtifactPickup.take(sector, mission, "artifact", "B", actor, custody));

            CareerBoard.table(save, "research").clear();
            custody.observe("artifact", "RETURN_TO_ACADEMY", true, false, "");
            CoopAcademyArtifactPickup.resumePickup(sector, mission, "artifact", custody);
            assertEquals("UNKNOWN", custody.get("artifact").state());
            CareerBoard.table(save, "academyArtifactPickups").put("artifact", "A");
            CoopAcademyArtifactPickup.resumePickup(sector, mission, "artifact", new ResearchCustody(save));
            assertEquals("A", custody.get("artifact").executor());
            assertFalse(custody.beginDelivery("artifact", "B"));
        } finally {
            Global.setFactory(factory);
        }
    }

    private static <T> T proxy(Class<T> type, Map<String, Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (instance, method, args) -> values.getOrDefault(method.getName(),
                        ProxyDefaults.defaultValue(method.getReturnType()))));
    }

    private static final class ArtifactMission extends GADerelictArtifact {
        private final StageData source = new StageData();
        private final MemoryAPI global;
        private Stage stage = Stage.GO_TO_DERELCIT;
        ArtifactMission(MemoryAPI global) { this.global = global; variation = Variation.PIRATES; }
        void setVariant(Variation next) { this.variation = next; }
        @Override public Object getCurrentStage() { return stage; }
        @Override public StageData getData(Object id) { return id == Stage.GO_TO_DERELCIT ? source : null; }
        @Override protected void updateInteractionDataImpl() {
            set("$gaDA_variation", variation);
        }
        @Override public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            if (global.getBoolean("$gaDA_gotWidget")) stage = Stage.RETURN_TO_ACADEMY;
        }
    }
}
