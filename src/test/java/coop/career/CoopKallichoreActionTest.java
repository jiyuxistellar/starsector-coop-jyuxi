package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.ImportanceData;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.StageData;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class CoopKallichoreActionTest {
    @Test
    void checksNativeLocationAndCovertConditionAgainstTheAuthorizedFleet() {
        var factory = Global.getFactory();
        Global.setFactory(CareerEngineFixture.factory());
        try {
            var global = ApiProxies.memory(new HashMap<>());
            var mission = new RelayMission(global);
            var fleets = new ArrayList<CampaignFleetAPI>();
            var location = proxy(LocationAPI.class, Map.of("getFleets", fleets));
            var relay = proxy(SectorEntityToken.class, Map.of("isAlive", true, "getContainingLocation", location,
                    "getLocation", new Vector2f(100, 0), "getMemoryWithoutUpdate",
                    ApiProxies.memory(new HashMap<>(Map.of("$gaKA_installHack", true)))));
            var sector = proxy(SectorAPI.class, Map.of("getMemoryWithoutUpdate", global, "getEntityById", relay));
            var marker = new ImportanceData();
            marker.flag = "$gaKA_installHack";
            marker.entity = relay;
            mission.install.important.add(marker);
            var actor = fleet(location, 10, VisibilityLevel.NONE);
            var patrol = fleet(location, 200, VisibilityLevel.NONE);
            fleets.add(actor);
            fleets.add(patrol);

            assertFalse(CoopKallichoreAction.canAct(sector, mission, actor, m -> false, CoopKallichoreAction.INSTALL));
            global.set("$gaKA_ref", mission);
            patrol.getMemoryWithoutUpdate().set(MemFlags.MEMORY_KEY_PURSUE_PLAYER, true);
            assertFalse(CoopKallichoreAction.canAct(sector, mission, actor, m -> false, CoopKallichoreAction.INSTALL));
            patrol.getMemoryWithoutUpdate().unset(MemFlags.MEMORY_KEY_PURSUE_PLAYER);
            assertFalse(CoopKallichoreAction.canAct(sector, mission, fleet(location, 800, VisibilityLevel.NONE),
                    m -> false, CoopKallichoreAction.INSTALL));
            assertTrue(CoopKallichoreAction.act(sector, mission, actor, m -> false, CoopKallichoreAction.INSTALL));
            assertFalse(CoopKallichoreAction.act(sector, mission, actor, m -> false, CoopKallichoreAction.INSTALL));
            assertEquals(GAKallichore.Stage.RETRIEVE_ARCHIVE, mission.stage);
        } finally {
            Global.setFactory(factory);
        }
    }

    private static CampaignFleetAPI fleet(LocationAPI location, float x, VisibilityLevel visibility) {
        return proxy(CampaignFleetAPI.class, Map.of("isAlive", true, "getContainingLocation", location,
                "getLocation", new Vector2f(x, 0), "getMemoryWithoutUpdate", ApiProxies.memory(new HashMap<>()),
                "getFaction", proxy(FactionAPI.class, Map.of()), "getVisibilityLevelTo", visibility));
    }

    private static <T> T proxy(Class<T> type, Map<String, Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (instance, method, args) -> values.getOrDefault(method.getName(),
                        ProxyDefaults.defaultValue(method.getReturnType()))));
    }

    private static final class RelayMission extends GAKallichore {
        private final StageData install = new StageData();
        private final MemoryAPI global;
        private Stage stage = Stage.INSTALL_HACK;
        RelayMission(MemoryAPI global) { this.global = global; }
        @Override public Object getCurrentStage() { return stage; }
        @Override public StageData getData(Object id) { return id == Stage.INSTALL_HACK ? install : null; }
        @Override public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            if (global.getBoolean("$gaKA_retrieveArchive")) stage = Stage.RETRIEVE_ARCHIVE;
        }
    }
}
