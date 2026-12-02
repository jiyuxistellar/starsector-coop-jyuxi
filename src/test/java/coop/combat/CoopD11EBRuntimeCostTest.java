package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises native runtime application; no renderer or real network is simulated by these proxies. */
class CoopD11EBRuntimeCostTest {
    static final class Fixture {
        long slotReads, glowWrites;
        final List<WeaponAPI> weapons=new ArrayList<>();
        final ShipAPI ship=api(ShipAPI.class,(m,a)->m.equals("getAllWeapons")?weapons:null);
        final CoopCombatNativeRuntime.State state;
        Fixture(int count){
            var remote=new ArrayList<CoopCombatNativeRuntime.Weapon>();
            for(int i=0;i<count;i++){
                String id="slot-"+i;remote.add(new CoopCombatNativeRuntime.Weapon(id,.5f,0xffaaccee));
                weapons.add(weapon(id));
            }
            state=new CoopCombatNativeRuntime.State(0,false,"",0,0,0,0,0,List.of(),remote);
        }
        WeaponAPI weapon(String id){
            var slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?id:null);
            return api(WeaponAPI.class,(m,a)->switch(m){
                case "getSlot"->{slotReads++;yield slot;}
                case "setGlowAmount"->{glowWrites++;assertEquals(.5f,a[0]);yield null;}
                default->null;
            });
        }
    }
    @Test void everyGlowStillUpdatesEachFrameWithoutQuadraticSlotSearch(){
        for(int count:new int[]{32,64,128,256,512}){
            var f=new Fixture(count);var index=new CoopCombatWeaponSlots();
            for(int frame=0;frame<5;frame++)CoopCombatNativeRuntime.apply(f.ship,f.state,id->null,false,index.slots(f.ship));
            assertEquals(5L*count,f.glowWrites);
            assertTrue(f.slotReads<=2L*count,"native slot access must stay linear, count="+count+" reads="+f.slotReads);
        }
    }
    @Test void topologyReplacementInSameNativeListDoesNotKeepOldWeapon(){
        var f=new Fixture(2);var index=new CoopCombatWeaponSlots();var old=f.weapons.get(0);
        assertSame(old,index.slots(f.ship).get("slot-0"));
        var replacement=f.weapon("slot-0");f.weapons.set(0,replacement);
        assertSame(replacement,index.slots(f.ship).get("slot-0"));
        f.weapons.remove(1);assertFalse(index.slots(f.ship).containsKey("slot-1"));
        index.retain(null);assertSame(replacement,index.slots(f.ship).get("slot-0"));
    }
    @Test void defaultApplicationUsesOneSlotPassAndToleratesMissingSlots(){
        var f=new Fixture(128);f.weapons.remove(70);
        CoopCombatNativeRuntime.apply(f.ship,f.state,id->null,false);
        assertEquals(127,f.glowWrites);assertTrue(f.slotReads<=254);
        CoopCombatNativeRuntime.apply(f.ship,null);assertEquals(127,f.glowWrites);
    }
    @Test void duplicateSlotKeepsNativeFirstMatchAndRetiredShipsAreEvicted(){
        var f=new Fixture(1);var first=f.weapons.get(0);f.weapons.add(f.weapon("slot-0"));
        var index=new CoopCombatWeaponSlots();assertSame(first,index.slots(f.ship).get("slot-0"));
        var slots=index.slots(f.ship);index.forget(f.ship);assertNotSame(slots,index.slots(f.ship));
        slots=index.slots(f.ship);index.retain(List.of());assertNotSame(slots,index.slots(f.ship));
    }
}
