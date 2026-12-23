package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.ImportanceData;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.StageData;
import com.fs.starfarer.api.impl.campaign.world.TTBlackSite;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopNpcFleetSetSnapshot;
import coop.fleet.CoopNpcFleetSnapshot;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class CoopZigguratEncounterTest {
    private final Map<String, Object> save = new HashMap<>();
    private final MemoryAPI global = ApiProxies.memory(new HashMap<>());
    private final LocationAPI alpha = proxy(LocationAPI.class, Map.of());
    private final SectorAPI sector = proxy(SectorAPI.class,
            Map.of("getPersistentData", save, "getMemoryWithoutUpdate", global));

    @Test
    void onlyTheExactInstanceAndNearbyActorAdvanceTheExistingFleetScanOnce() {
        var factory = Global.getFactory();
        Global.setFactory(CareerEngineFixture.factory());
        try {
            var boss = fleet("stock-z", alpha, 100);
            boss.getMemoryWithoutUpdate().set("$ziggurat", true);
            boss.getMemoryWithoutUpdate().set(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN, new TTBlackSite.ZigFIDConfig());
            var mission = new ScanMission();
            var marker = new ImportanceData();
            marker.flag = "$gaPZ_ziggurat";
            marker.entity = boss;
            mission.investigate.important.add(marker);
            var actor = fleet("A", alpha, 125);

            assertFalse(CoopZigguratEncounter.canScan(sector, mission, actor));
            global.set("$gaPZ_ref", mission);
            assertFalse(CoopZigguratEncounter.canScan(sector, mission, fleet("B", alpha, 500)));
            assertFalse(CoopZigguratEncounter.canScan(sector, mission, fleet("B", proxy(LocationAPI.class, Map.of()), 125)));
            assertTrue(CoopZigguratEncounter.scan(sector, mission, actor, "A", "request", "version"));
            assertEquals(GAProjectZiggurat.Stage.RETURN_TO_ACADEMY, mission.stage);
            assertTrue(global.getBoolean(GAProjectZiggurat.SCANNED_ZIGGURAT));
            assertFalse(CoopZigguratEncounter.scan(sector, mission, actor, "A", "request", "version"));
            assertEquals(1, mission.nativeUpdates);
            assertEquals(1, CareerBoard.table(save, "zigguratScans").size());
            assertSame(boss, marker.entity);
        } finally {
            Global.setFactory(factory);
        }
    }

    @Test
    void nativeEncounterMarkerSurvivesTheFleetSetWireAndChangesItsHash() {
        var plain = CoopNpcFleetSnapshot.create("stock-z", "neutral", "Unknown", "alpha",
                0, 0, 0, 0, true, null, "", List.of());
        var marked = CoopNpcFleetSnapshot.create("stock-z", "neutral", "Unknown", "alpha",
                0, 0, 0, 0, true, null, "", List.of(), true);
        assertEquals(plain, CoopNpcFleetSnapshot.decode(plain.encode()));
        assertEquals(marked, CoopNpcFleetSnapshot.decode(marked.encode()));
        assertNotEquals(CoopNpcFleetSetSnapshot.create(List.of(plain)).setHash(),
                CoopNpcFleetSetSnapshot.create(List.of(marked)).setHash());
        assertThrows(IllegalArgumentException.class,
                () -> CoopNpcFleetSnapshot.decode(plain.encode() + "|other"));
    }

    private static CampaignFleetAPI fleet(String id, LocationAPI loc, float x) {
        var member = stockFlagship(id + "-member");
        return proxy(CampaignFleetAPI.class, Map.of("getId", id, "getContainingLocation", loc,
                "getLocation", new Vector2f(x, 0), "isAlive", true,
                "getFlagship", member, "getFleetData", proxy(FleetDataAPI.class, Map.of("getMembersListCopy", List.of(member))),
                "getMemoryWithoutUpdate", ApiProxies.memory(new HashMap<>())));
    }

    static FleetMemberAPI stockFlagship(String id) {
        return proxy(FleetMemberAPI.class, Map.of("getId", id, "getShipName", "TTS Xenorphica",
                "getHullSpec", proxy(ShipHullSpecAPI.class, Map.of("getBaseHullId", "ziggurat"))));
    }

    private static <T> T proxy(Class<T> type, Map<String, Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (instance, method, args) -> values.getOrDefault(method.getName(),
                        ProxyDefaults.defaultValue(method.getReturnType()))));
    }

    private final class ScanMission extends GAProjectZiggurat {
        private final StageData investigate = new StageData();
        private Stage stage = Stage.GO_TO_NASCENT_WELL;
        private int nativeUpdates;

        @Override public Object getCurrentStage() { return stage; }
        @Override public StageData getData(Object id) { return id == Stage.INVESTIGATE_SITE ? investigate : null; }
        @Override public void setCurrentStage(Object id, InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            stage = (Stage) id;
        }
        @Override public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            nativeUpdates++;
            if (global.getBoolean(SCANNED_ZIGGURAT)) stage = Stage.RETURN_TO_ACADEMY;
        }
    }
}
