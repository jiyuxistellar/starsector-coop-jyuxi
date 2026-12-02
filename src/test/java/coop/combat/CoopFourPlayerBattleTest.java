package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopFourPlayerBattleTest {
    static CoopBattleTransition offered(){var t=new CoopBattleTransition("s","t","b","host",List.of("a","b","c"),0);t.apply(CoopBattleTransition.Action.OFFER,"host","",0);return t;}
    @Test void threeIndependentAcceptSceneAndReturnBarriersRejectDuplicateAndForeignReplies(){
        var t=offered();assertThrows(IllegalArgumentException.class,()->t.apply(CoopBattleTransition.Action.ACCEPT,"outsider","",1));
        assertTrue(t.apply(CoopBattleTransition.Action.ACCEPT,"b","",1));assertFalse(t.apply(CoopBattleTransition.Action.ACCEPT,"b","",2));
        assertTrue(t.apply(CoopBattleTransition.Action.ACCEPT,"a","",3));assertEquals(CoopBattleTransition.Phase.OFFERED,t.phase());
        t.apply(CoopBattleTransition.Action.ACCEPT,"c","",4);assertEquals(CoopBattleTransition.Phase.ACCEPTED,t.phase());
        t.apply(CoopBattleTransition.Action.START,"host","",5);
        for(String id:List.of("c","a"))t.apply(CoopBattleTransition.Action.SCENE_READY,id,"",6);
        assertEquals(CoopBattleTransition.Phase.STARTING,t.phase());t.apply(CoopBattleTransition.Action.SCENE_READY,"b","",7);
        t.apply(CoopBattleTransition.Action.COMMIT,"host","",8);t.apply(CoopBattleTransition.Action.RETURN_BEGIN,"host","WIN",9);
        t.apply(CoopBattleTransition.Action.RETURN_READY,"a","",10);t.apply(CoopBattleTransition.Action.RETURN_READY,"c","",11);
        assertThrows(IllegalStateException.class,()->t.apply(CoopBattleTransition.Action.RETURN_COMMIT,"host","",12));
        t.apply(CoopBattleTransition.Action.RETURN_READY,"b","",13);t.apply(CoopBattleTransition.Action.RETURN_COMMIT,"host","",14);
        assertEquals(CoopBattleTransition.Phase.CLOSED,t.phase());
    }
    @Test void declineDoesNotCancelOtherGuestsAndDeclinerCannotControlOrAcknowledge(){
        var t=offered();t.apply(CoopBattleTransition.Action.ACCEPT,"a","",1);
        t.apply(CoopBattleTransition.Action.ABORT,"b","participant declined battle invitation",2);
        assertEquals(CoopBattleTransition.Phase.OFFERED,t.phase());assertFalse(t.isParticipant("b"));
        t.apply(CoopBattleTransition.Action.ACCEPT,"c","",3);assertEquals(CoopBattleTransition.Phase.ACCEPTED,t.phase());
        t.apply(CoopBattleTransition.Action.START,"host","",4);
        assertThrows(IllegalArgumentException.class,()->t.apply(CoopBattleTransition.Action.SCENE_READY,"b","",5));
        t.apply(CoopBattleTransition.Action.SCENE_READY,"c","",6);t.apply(CoopBattleTransition.Action.SCENE_READY,"a","",7);
        assertEquals(CoopBattleTransition.Phase.SCENE_READY,t.phase());
    }
    @Test void lastDeclineCompletesAcceptanceBarrierAndAllDeclinesPermitHostSolo(){
        var t=offered();t.apply(CoopBattleTransition.Action.ACCEPT,"c","",1);
        t.apply(CoopBattleTransition.Action.ABORT,"a","declined",2);t.apply(CoopBattleTransition.Action.ABORT,"b","declined",3);
        assertEquals(CoopBattleTransition.Phase.ACCEPTED,t.phase());
        var solo=offered();solo.apply(CoopBattleTransition.Action.ABORT,"a","declined",1);
        solo.apply(CoopBattleTransition.Action.ABORT,"b","declined",2);solo.apply(CoopBattleTransition.Action.ABORT,"c","declined",3);
        assertEquals(CoopBattleTransition.Phase.ABORTED,solo.phase());
    }
    @Test void selectedNativeGroupFiresOnlyItsWeaponsAndUpdatesAim(){
        var fired=new ArrayList<String>();var mouse=new org.lwjgl.util.vector.Vector2f();
        var a=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.WeaponAPI.class,(m,v)->{if(m.equals("setForceFireOneFrame")&&Boolean.TRUE.equals(v[0]))fired.add("a");return null;});
        var b=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.WeaponAPI.class,(m,v)->{if(m.equals("setForceFireOneFrame")&&Boolean.TRUE.equals(v[0]))fired.add("b");return null;});
        var group=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.WeaponGroupAPI.class,(m,v)->switch(m){case "getWeaponsCopy"->List.of(a,b);case "getType"->com.fs.starfarer.api.loading.WeaponGroupType.ALTERNATING;case "getActiveWeapon"->b;default->null;});
        var ship=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.ShipAPI.class,(m,v)->switch(m){case "isAlive"->true;case "getMouseTarget"->mouse;case "getWeaponGroupsCopy"->List.of(group);default->null;});
        var ai=new CoopCombatPilotShipAI(ship,null);
        var command=new CoopCombatInputCommand("s","b","a",1,1,"ship",0,0,0,1,-1,false,false,"").withAim(new org.lwjgl.util.vector.Vector2f(600,700));
        ai.setInput(command);ai.advance(.016f);assertEquals(List.of("b"),fired);assertEquals(600,mouse.x);assertEquals(700,mouse.y);
        ai.setInput(null);ai.advance(.016f);assertEquals(1,fired.size());
    }
}
