package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import org.junit.jupiter.api.Test;
import java.lang.reflect.*;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;
import static org.junit.jupiter.api.Assertions.*;

class CoopCombatEngineReplicaTest {
    interface Call { Object invoke(String method,Object[] args); }
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type,Call call) {
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(self,m,args)-> {
            if(m.getDeclaringClass()==Object.class)return switch(m.getName()) {
                case "hashCode"->System.identityHashCode(self);case "equals"->self==args[0];case "toString"->type.getSimpleName();default->null;};
            Object value=call.invoke(m.getName(),args==null?new Object[0]:args);
            if(value!=null||!m.getReturnType().isPrimitive())return value;
            if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==float.class)return 0f;
            if(m.getReturnType()==int.class)return 0;if(m.getReturnType()==long.class)return 0L;return null;
        });
    }
    static class Fixture {
        List<ShipAPI> ships=new ArrayList<>();Map<String,Object> writes=new HashMap<>();
        Map<String,MutableStat> stats=new HashMap<>();Vector2f location=new Vector2f(),velocity=new Vector2f();
        ShipAIPlugin ai=api(ShipAIPlugin.class,(m,a)->null);ShipAIPlugin currentAi=ai;
        CollisionClass collision=CollisionClass.SHIP;float alpha=1f;int creates,adds,failAdds;
        float[][] armor={{999}};
        ArmorGridAPI grid=api(ArmorGridAPI.class,(m,a)->switch(m) {
            case "getGrid"->armor;case "setArmorValue"->{armor[(int)a[0]][(int)a[1]]=(float)a[2];yield null;}default->null;
        });
        FluxTrackerAPI flux=api(FluxTrackerAPI.class,(m,a)->{if(m.startsWith("set"))writes.put(m,a[0]);return m.equals("getMaxFlux")?1000f:null;});
        ShieldAPI shield=api(ShieldAPI.class,(m,a)->{if(m.equals("forceFacing"))writes.put(m,a[0]);if(m.startsWith("toggle"))writes.put("shield",m);return null;});
        WeaponSlotAPI slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?"slot":null);
        WeaponAPI weapon=api(WeaponAPI.class,(m,a)->switch(m) {
            case "getSlot"->slot;case "getId"->"laser";case "usesAmmo"->true;
            case "setAmmo","setRemainingCooldownTo","setForceNoFireOneFrame","setSuspendAutomaticTurning"->{writes.put(m,a[0]);yield null;}
            default->null;
        });
        MutableShipStatsAPI mutable=api(MutableShipStatsAPI.class,(m,a)->stats.computeIfAbsent(m,k->new MutableStat(1f)));
        ShipVariantAPI variant=api(ShipVariantAPI.class,(m,a)->null);
        ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m) {
            case "getFleetMemberId"->"a";case "getLocation"->location;case "getVelocity"->velocity;
            case "getAllWeapons"->List.of(weapon);case "getArmorGrid"->grid;case "getFluxTracker"->flux;
            case "getShield"->shield;case "getMutableStats"->mutable;case "getShipAI"->currentAi;
            case "setShipAI"->{currentAi=(ShipAIPlugin)a[0];yield null;}
            case "getCollisionClass"->collision;case "setCollisionClass"->{collision=(CollisionClass)a[0];yield null;}
            case "getAlphaMult"->alpha;case "setAlphaMult"->{alpha=(float)a[0];yield null;}
            case "setHitpoints","setCurrentCR","setFacing","setAngularVelocity","setHulk"->{writes.put(m,a[0]);yield null;}
            case "getMaxHitpoints","getMaxFlux"->1000f;default->null;
        });
        CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m) {
            case "getShips"->ships;case "isEntityInPlay"->ships.contains(a[0]);
            case "createFXDrone"->{creates++;yield ship;}
            case "addEntity"->{adds++;if(failAdds-->0)throw new IllegalStateException("injected add failure");ships.add((ShipAPI)a[0]);yield null;}
            case "removeEntity"->{ships.remove(a[0]);yield null;}
            case "applyDamage"->{writes.put("setHulk",true);yield null;}
            case "setDoNotEndCombat"->{writes.put(m,a[0]);yield null;}
            case "endCombat"->{writes.put(m,a.length>1?a[1]:"unknown");yield null;}
            default->null;
        });
    }
    static CoopCombatAuthorityFrame frame() {
        var base=CoopD11RCodecTest.detailed();var id=base.entities().get(0).entityId();
        return new CoopCombatAuthorityFrame("s","b","host",7,700,base.entities(),
                List.of(new CoopCombatAuthorityFrame.WeaponState(id,"slot","laser",250,17,false,false)),
                List.of(),base.shipStates(),List.of());
    }
    @Test void writesActualShipHpArmorFluxCrWeaponsAndRestoresOnlyOwnModifiers() {
        Fixture f=new Fixture();f.ships.add(f.ship);
        f.stats.computeIfAbsent("getHullDamageTakenMult",k->new MutableStat(1f)).modifyMult("third-party",.8f);
        var replica=new CoopCombatEngineReplica(f.engine,"guest",r->fail());
        replica.offer(frame());replica.advance(1000);
        assertEquals(123f,f.writes.get("setHitpoints"));assertEquals(400f,f.writes.get("setCurrFlux"));
        assertEquals(200f,f.writes.get("setHardFlux"));assertEquals(.7f,f.writes.get("setCurrentCR"));
        assertEquals(100f,f.armor[0][0]);assertEquals(17,f.writes.get("setAmmo"));
        assertEquals(.25f,f.writes.get("setRemainingCooldownTo"));
        assertEquals(1f,f.location.x);assertEquals(2f,f.location.y);assertNull(f.currentAi);
        assertEquals(CollisionClass.NONE,f.collision);assertEquals(0f,f.stats.get("getHullDamageTakenMult").getModifiedValue());
        replica.cleanup();assertSame(f.ai,f.currentAi);assertEquals(CollisionClass.SHIP,f.collision);
        assertEquals(.8f,f.stats.get("getHullDamageTakenMult").getModifiedValue(),.0001f);
        assertEquals(false,f.writes.get("setDoNotEndCombat"));
    }
    @Test void engineAddFailureRetriesSameCreatedObjectInsteadOfSpawningDuplicates() {
        Fixture f=new Fixture();f.failAdds=1;var previous=Global.getSettings();
        try {
            Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?f.variant:null));
            var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});
            replica.offer(frame());replica.advance(0);assertEquals(1,f.creates);assertTrue(f.ships.isEmpty());
            replica.advance(249);assertEquals(1,f.adds);
            replica.advance(250);assertEquals(1,f.creates);assertEquals(2,f.adds);assertEquals(1,f.ships.size());
            replica.cleanup();assertTrue(f.ships.isEmpty());
        } finally { Global.setSettings(previous); }
    }
    @Test void authorityResultEndsReplicaWithAuthorityWinner() {
        Fixture f=new Fixture();var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});
        replica.finish("LOSS");assertEquals(com.fs.starfarer.api.mission.FleetSide.ENEMY,f.writes.get("endCombat"));
        assertEquals(false,f.writes.get("setDoNotEndCombat"));
    }
}
