package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import org.junit.jupiter.api.Test;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11AARegressionTest {
    @Test void explicitGroupSelectionMustNotBeReplacedByTheOldNativeSelection()throws Exception{
        var c=new CoopCombatPilotInputCollector();c.setSelectedGroup(2);
        // Production polls the selected group after collecting the key; that observation is stale.
        Method observe;
        try{observe=c.getClass().getDeclaredMethod("observeSelectedGroup",int.class);}
        catch(NoSuchMethodException absent){observe=c.getClass().getDeclaredMethod("setSelectedGroup",int.class);}
        observe.invoke(c,0);
        var fire=(InputEventAPI)Proxy.newProxyInstance(InputEventAPI.class.getClassLoader(),new Class[]{InputEventAPI.class},(p,m,a)->m.getReturnType()==boolean.class?m.getName().equals("isLMBDownEvent"):null);
        c.capture(List.of(fire));assertEquals(4,c.state().weaponGroupMask());
    }
    @Test void localWeaponSelectionMustRemainAvailableInAnIsolatedReplica()throws Exception{
        var f=new CoopCombatEngineReplicaTest.Fixture();Set<ShipCommand> blocked=EnumSet.noneOf(ShipCommand.class);
        var ship=(ShipAPI)Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),new Class[]{ShipAPI.class},(p,m,a)->{
            if(m.getName().equals("blockCommandForOneFrame"))blocked.add((ShipCommand)a[0]);return m.invoke(f.ship,a);
        });
        var r=new CoopCombatEngineReplica(f.engine,"guest",x->{});var method=r.getClass().getDeclaredMethod("isolate",ShipAPI.class);method.setAccessible(true);method.invoke(r,ship);
        assertFalse(blocked.contains(ShipCommand.SELECT_GROUP));assertTrue(blocked.contains(ShipCommand.FIRE));
    }
    @Test void authoritativeVisualContractMustIncludeVentingState(){assertTrue(Arrays.stream(CoopCombatAuthorityFrame.VisualState.class.getRecordComponents()).anyMatch(c->c.getName().equals("venting")));}
    @Test void destroyedReplicaMustEmitOneVisualExplosionAndNeverRepeatIt(){
        var f=new CoopCombatEngineReplicaTest.Fixture();AtomicInteger explosions=new AtomicInteger();
        var engine=(CombatEngineAPI)Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),new Class[]{CombatEngineAPI.class},(p,m,a)->{if(m.getName().equals("applyDamage"))explosions.incrementAndGet();return m.invoke(f.engine,a);});
        var r=new CoopCombatEngineReplica(engine,"guest",x->{});r.remove(f.ship,true);r.remove(f.ship,true);assertEquals(1,explosions.get());
    }
}
