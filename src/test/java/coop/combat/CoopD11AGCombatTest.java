package coop.combat;

import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;

class CoopD11AGCombatTest {
    @Test void temporarilyAbsentLiveNativeObjectStillPublishesMovementAndHealth() {
        var position=new Vector2f();float[] hp={100};
        var ship=api(ShipAPI.class,(m,a)->switch(m){case "getFleetMemberId","getId"->"phase-ship";case "isAlive","isPhased"->true;case "getLocation"->position;case "getHitpoints","getMaxHitpoints"->hp[0];default->null;});
        var ships=new ArrayList<>(List.of(ship));
        var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getShips")?ships:m.equals("getMissiles")||m.equals("getProjectiles")?List.of():null);
        var capture=new CoopCombatAuthorityCapture();var first=capture.capture(engine,"s","b","host",1,s->null);
        ships.clear();position.set(125,250);hp[0]=50;
        var absent=capture.capture(engine,"s","b","host",2,s->null);
        assertEquals(first.entities().get(0).entityId(),absent.entities().get(0).entityId());
        assertEquals(125,absent.entities().get(0).x());assertEquals(50,absent.shipStates().get(0).hitpoints());assertTrue(absent.removals().isEmpty());
        ships.add(ship);assertEquals(1,capture.capture(engine,"s","b","host",3,s->null).entities().size());
    }
    @Test void graceExpiryDoesNotInventDeathButLaterRealDeathStillProducesRemoval() {
        var f=new CoopCombatRemovalJournalTest.Fixture();f.frame(1);f.ships.clear();assertEquals(1,f.frame(2).entities().size());
        var expired=f.frame(23);assertTrue(expired.entities().isEmpty());assertTrue(expired.removals().isEmpty());
        f.alive=false;assertTrue(f.frame(24).removals().get(0).destroyed());
    }
    @Test void stockSystemUsesAuthoritativeOutStateInsteadOfRestartingActive() {
        var states=new ArrayList<Object>();var system=api(ShipSystemAPI.class,(m,a)->{if(m.equals("getId"))return "damper";if(m.equals("forceState"))states.add(a[0]);return null;});
        var ship=api(ShipAPI.class,(m,a)->m.equals("getSystem")?system:null);
        var d=CoopCombatEngineReplicaTest.frame().shipStates().get(0);
        var v=new CoopCombatAuthorityFrame.VisualState("damper","OUT",.4f,0,1,1,-1,-1,0,0,0,false);
        var detail=new CoopCombatAuthorityFrame.ShipState(d.entityId(),d.variantId(),d.hitpoints(),d.currentFlux(),d.hardFlux(),d.combatReadiness(),d.armorWidth(),d.armorHeight(),d.armor(),d.vents(),d.capacitors(),d.hullMods(),d.wings(),false,1,v);
        new CoopCombatShipVisuals().apply(ship,detail,true);assertEquals(List.of(ShipSystemAPI.SystemState.OUT),states);
    }
}
