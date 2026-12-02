package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;

class CoopD11CDTacticalCleanupTest {
    @Test void deadShipLeavesTacticalRosterButKeepsNativeWreck() {
        List<String> calls=new ArrayList<>();
        FleetMemberAPI member=api(FleetMemberAPI.class,(m,a)->null);
        ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){case "getOriginalOwner"->1;case "getFleetMember"->member;default->null;});
        CombatFleetManagerAPI manager=api(CombatFleetManagerAPI.class,(m,a)->{
            if(m.equals("removeDeployed")){assertSame(ship,a[0]);assertEquals(false,a[1]);calls.add(m);}
            if(m.equals("removeFromReserves")){assertSame(member,a[0]);calls.add(m);}return null;});
        CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->{
            if(m.equals("getFleetManager")){assertEquals(1,a[0]);return manager;}
            if(m.equals("removeEntity"))fail("must retain native wreck");return null;});
        CoopCombatEngineReplica.detachTacticalRecord(engine,ship);
        assertEquals(List.of("removeDeployed","removeFromReserves"),calls);
    }
    @Test void destroyedStationModuleDoesNotDeleteParentReserveMember() {
        List<String> calls=new ArrayList<>();
        ShipAPI parent=api(ShipAPI.class,(m,a)->null);
        ShipAPI module=api(ShipAPI.class,(m,a)->m.equals("getParentStation")?parent:null);
        CombatFleetManagerAPI manager=api(CombatFleetManagerAPI.class,(m,a)->{calls.add(m);return null;});
        CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->m.equals("getFleetManager")?manager:null);
        CoopCombatEngineReplica.detachTacticalRecord(engine,module);
        assertEquals(List.of("removeDeployed"),calls);
    }
    @Test void exactDuplicateIsRemovedButUnknownReinforcementRemains() throws Exception {
        var f=new CoopCombatEngineReplicaTest.Fixture();
        ShipAPI replacement=enemy(f,"same"); ShipAPI duplicate=enemy(f,"same"); ShipAPI reinforcement=enemy(f,"new");
        f.ships.addAll(List.of(replacement,duplicate,reinforcement));
        var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});
        bind(replica,"host:fleet-member:same",replacement);
        var method=CoopCombatEngineReplica.class.getDeclaredMethod("retireConfirmedDuplicates");method.setAccessible(true);
        method.invoke(replica);
        assertEquals(List.of(replacement,reinforcement),f.ships);
    }
    @Test void stationModuleSharingRootMemberCannotBindToRootRecord() {
        var f=new CoopCombatEngineReplicaTest.Fixture();
        ShipAPI module=api(ShipAPI.class,(m,a)->switch(m) {
            case "getFleetMemberId"->"a";case "isStationModule"->true;case "getOwner"->1;default->null;
        });
        f.ships.add(module);
        var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{},
                ship->CoopCombatEngineReplicaTest.frame().entities().get(0).entityId());
        assertNull(replica.find(CoopCombatEngineReplicaTest.frame().entities().get(0)));
    }
    static ShipAPI enemy(CoopCombatEngineReplicaTest.Fixture f,String member) {
        return api(ShipAPI.class,(m,a)->switch(m) {
            case "getOwner"->1;case "getFleetMemberId"->member;default->null;
        });
    }
    @SuppressWarnings("unchecked") static void bind(CoopCombatEngineReplica replica,String id,ShipAPI ship) throws Exception {
        var bindings=CoopCombatEngineReplica.class.getDeclaredField("bindings");bindings.setAccessible(true);
        ((Map<String,ShipAPI>)bindings.get(replica)).put(id,ship);
        var ids=CoopCombatEngineReplica.class.getDeclaredField("bindingIds");ids.setAccessible(true);
        ((Map<ShipAPI,String>)ids.get(replica)).put(ship,id);
    }
}
