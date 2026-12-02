package coop.fleet;

import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.loading.VariantSource;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11AULoadoutTest {
    @SuppressWarnings("unchecked")
    static <T> T api(Class<T> type, java.util.function.BiFunction<String,Object[],Object> call) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p,m,a)-> {
            var result=call.apply(m.getName(),a);
            if(result!=null || !m.getReturnType().isPrimitive())return result;
            if(m.getReturnType()==boolean.class)return false;
            if(m.getReturnType()==int.class)return 0;
            if(m.getReturnType()==float.class)return 0f;
            return null;
        });
    }
    @Test void fittedMirrorDoesNotKeepAResolvableStockHullIdentityAcrossEngineSaves() {
        Map<String,Object> fields=new HashMap<>(); fields.put("id","apogee_Hull");
        fields.put("original","apogee_Hull"); fields.put("source",VariantSource.HULL);
        ShipVariantAPI copy=api(ShipVariantAPI.class,(m,a)->switch(m){
            case "getHullVariantId"->fields.get("id"); case "getOriginalVariant"->fields.get("original");
            case "getSource"->fields.get("source");
            case "setHullVariantId"->{fields.put("id",a[0]);yield null;}
            case "setOriginalVariant"->{fields.put("original",a[0]);yield null;}
            case "setSource"->{fields.put("source",a[0]);yield null;}
            case "getNonBuiltInWeaponSlots","getWeaponGroups","getHullMods","getWings"->new ArrayList<>();
            default->null;
        });
        ShipVariantAPI stock=api(ShipVariantAPI.class,(m,a)->m.equals("clone")?copy:null);
        List<ShipVariantAPI> installed=new ArrayList<>();
        FleetMemberAPI member=api(FleetMemberAPI.class,(m,a)->switch(m){
            case "getId"->"mirror-a";case "getVariant"->stock;
            case "setVariant"->{installed.add((ShipVariantAPI)a[0]);yield null;}
            default->null;
        });
        CoopShipLoadout.apply(member,"L1|30|24");
        assertSame(copy,installed.get(0));
        assertEquals(VariantSource.REFIT,fields.get("source"));
        assertNotEquals("apogee_Hull",fields.get("id"),
                "getOriginalVariant can synthesize a stock ID even when its original field is null");
        assertNull(fields.get("original"));
    }
}
