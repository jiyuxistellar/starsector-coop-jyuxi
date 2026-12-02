package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.nio.ByteBuffer;
import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopCombatArmorApplier305Test {
    static CoopCombatAuthorityFrame.ShipState detail(float... values) {
        var bytes=ByteBuffer.allocate(values.length*4);for(float value:values)bytes.putFloat(value);
        return new CoopCombatAuthorityFrame.ShipState("id","",100,0,0,.7f,2,2,
                Base64.getEncoder().encodeToString(bytes.array()),0,0,"","");
    }
    static final class Fixture {
        float[][] values={{0,0},{0,0}};float max=100;int writes,maxReads;
        final ArmorGridAPI armor=api(ArmorGridAPI.class,(m,a)->switch(m){
            case "getGrid"->values;
            case "getMaxArmorInCell"->{maxReads++;yield max;}
            case "setArmorValue"->{values[(int)a[0]][(int)a[1]]=(float)a[2];writes++;yield null;}
            default->null;
        });
        final ShipAPI ship=api(ShipAPI.class,(m,a)->m.equals("getArmorGrid")?armor:null);
    }

    @Test void unchangedAuthorityDoesNotRewriteButStillRepairsLocalModChanges() {
        var f=new Fixture();var applier=new CoopCombatArmorApplier();var detail=detail(10,20,30,40);
        applier.apply(f.ship,detail);assertEquals(4,f.writes);assertEquals(1,f.maxReads);
        applier.apply(f.ship,detail);assertEquals(4,f.writes);assertEquals(2,f.maxReads);
        f.values[1][0]=999;applier.apply(f.ship,detail);
        assertEquals(5,f.writes);assertEquals(30,f.values[1][0]);
    }

    @Test void currentNativeMaximumIsAppliedEvenWithTheSameDecodedPacket() {
        var f=new Fixture();var applier=new CoopCombatArmorApplier();var detail=detail(110,120,130,140);
        applier.apply(f.ship,detail);assertEquals(100,f.values[0][0]);assertEquals(4,f.writes);
        f.max=80;applier.apply(f.ship,detail);assertEquals(80,f.values[1][1]);assertEquals(8,f.writes);
        f.max=0;applier.apply(f.ship,detail);assertEquals(140,f.values[1][1]);assertEquals(12,f.writes);
    }

    @Test void mismatchFailsBeforeAnyCellWriteAndCleanupSupportsReuse() {
        var f=new Fixture();var applier=new CoopCombatArmorApplier();var detail=detail(10,20,30,40);
        f.values=new float[][]{{0}};
        assertThrows(IllegalArgumentException.class,()->applier.apply(f.ship,detail));assertEquals(0,f.writes);
        f.values=new float[][]{{0,0},{0,0}};applier.apply(f.ship,detail);
        applier.forget(f.ship);applier.clear();f.values[0][0]=0;
        applier.apply(f.ship,detail);assertEquals(10,f.values[0][0]);assertEquals(5,f.writes);
    }
}
