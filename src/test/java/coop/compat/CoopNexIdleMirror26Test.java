package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.ai.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import exerelin.campaign.battle.NexFleetInteractionDialogPluginImpl;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Uses the actual optional 0.12.2d static selector. The surrounding campaign objects are fixtures. */
class CoopNexIdleMirror26Test {
    final List<FleetAssignmentDataAPI> tasks = new ArrayList<>();
    final Set<String> memory = new HashSet<>();
    final MemoryAPI mem = api(MemoryAPI.class,(m,a)->m.equals("getBoolean") ? memory.contains(a[0]) : null);
    final CampaignFleetAIAPI ai = api(CampaignFleetAIAPI.class,(m,a)->switch(m) {
        case "getCurrentAssignment" -> tasks.isEmpty()?null:tasks.get(0);
        case "getAssignmentsCopy" -> new ArrayList<>(tasks);
        case "addAssignment" -> {
            assertEquals(FleetAssignment.HOLD,a[0]);
            assertNull(a[1]);
            tasks.add(assignment(FleetAssignment.HOLD)); yield null;
        }
        case "removeAssignment" -> {assertTrue(tasks.remove(a[0]));yield null;}
        case "wantsToJoin" -> true;
        default -> null;
    });
    private static FleetAssignmentDataAPI assignment(FleetAssignment type) {
        return api(FleetAssignmentDataAPI.class,(m,a)->m.equals("getAssignment")?type:null);
    }
    final CampaignFleetAPI mirror=api(CampaignFleetAPI.class,(m,a)->switch(m) {
        case "getAI" -> ai;
        case "getMemoryWithoutUpdate" -> mem;
        case "getId" -> "d30b";
        case "getLocation" -> new Vector2f(4,5);
        case "isAlive","isVisibleToPlayerFleet" -> true;
        case "getContainingLocation" -> api(LocationAPI.class,(n,b)->null);
        case "getFleetData" -> api(FleetDataAPI.class,(n,b)->n.equals("getNumMembers")?3:null);
        case "getFaction" -> api(FactionAPI.class,(n,b)->n.equals("isPlayerFaction")?true:null);
        default -> null;
    });
    final CampaignFleetAPI player=api(CampaignFleetAPI.class,(m,a)->switch(m) {
        case "getLocation" -> new Vector2f(5,5);
        case "getBaseSensorRangeToDetect" -> 500f;
        case "getFleetData" -> api(FleetDataAPI.class,(n,b)->n.equals("getMembersListCopy")?List.of():null);
        default -> null;
    });
    final BattleAPI battle=api(BattleAPI.class,(m,a)->null);
    private boolean joins(){
        return NexFleetInteractionDialogPluginImpl.shouldPullInFleet(battle,mirror,player,player);
    }
    SettingsAPI old;
    com.fs.starfarer.api.FactoryAPI oldFactory;
    SectorAPI oldSector;
    CoopFleetInteractionDialogWrapper wrapper;
    @BeforeEach void setup(){
        old=Global.getSettings();
        oldFactory=Global.getFactory(); oldSector=Global.getSector();
        Global.setFactory(api(com.fs.starfarer.api.FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null));
        Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:m.equals("getClock")?api(CampaignClockAPI.class,(n,b)->null):null));
        Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){
            case "getColor" -> java.awt.Color.WHITE;
            case "getFloat" -> 500f;
            default -> null;
        }));
        memory.add(CoopMirrorTags.PLAYER_MIRROR_TAG);
        memory.add(MemFlags.FLEET_IGNORES_OTHER_FLEETS);
        CoopGuestMirrorHandle.publish("Birch",mirror);
        wrapper=new CoopFleetInteractionDialogWrapper(new NexFleetInteractionDialogPluginImpl(),null);
    }
    @AfterEach void after(){
        CoopGuestMirrorHandle.clearIfSame("Birch",mirror);
        Global.setSettings(old);
        Global.setFactory(oldFactory);Global.setSector(oldSector);
    }
    @Test void zeroChoiceMirrorIsNotAnAutomaticAlly(){
        assertTrue(joins(),"upstream: idle AI bypasses ignore flag");
        wrapper.runNativeInitialization(()->assertFalse(joins(),"B did not consent"));
        assertTrue(tasks.isEmpty());
    }
    @Test void noAssignmentLeftOnThrowOrNestedCalls(){
        var thrown=new IllegalArgumentException("native");
        assertSame(thrown,assertThrows(IllegalArgumentException.class,()->wrapper.runNativeInitialization(()->{
            wrapper.runNativeInitialization(()->assertFalse(joins()));
            assertEquals(1,tasks.size());
            throw thrown;
        })));
        assertTrue(tasks.isEmpty());
    }
    @Test void explicitAllyIsStillPulledIn(){
        memory.add(CoopMirrorTags.ALLY_ALLOWED_FLAG);
        memory.remove(MemFlags.FLEET_IGNORES_OTHER_FLEETS);
        wrapper.runNativeInitialization(()->{assertTrue(joins());assertTrue(tasks.isEmpty());});
    }
    @Test void existingOrderIsNeverReplaced(){
        var prior=assignment(FleetAssignment.ORBIT_PASSIVE);tasks.add(prior);
        wrapper.runNativeInitialization(()->assertEquals(List.of(prior),tasks));
        assertEquals(List.of(prior),tasks);
    }
    @Test void retainsOrderInstalledByNativeCallback(){
        var order=assignment(FleetAssignment.PATROL_SYSTEM);
        wrapper.runNativeInitialization(()->{
            assertFalse(joins());
            tasks.add(0,order);
        });
        assertEquals(List.of(order),tasks);
    }
    @Test void vanillaInitDoesNotTouchAi(){
        var stock=api(InteractionDialogPlugin.class,(m,a)->null);
        new CoopFleetInteractionDialogWrapper(stock,null).runNativeInitialization(()->assertTrue(tasks.isEmpty()));
    }
    @Test void nonMirrorIsNeverHeld(){
        memory.remove(CoopMirrorTags.PLAYER_MIRROR_TAG);
        wrapper.runNativeInitialization(()->assertTrue(tasks.isEmpty()));
    }
}
