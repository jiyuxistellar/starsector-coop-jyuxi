package coop.campaign;

import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.loading.WeaponGroupSpec;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class CoopArchiveGroupsTest {
    private final CoopStoredShipDetails codec = new CoopStoredShipDetails(getClass());
    private final List<WeaponGroupSpec> groups = new ArrayList<>();
    private final Map<String,String> fitted = Map.of("WS 009","a","WS 004","b");
    private final List<CoopShipDetail.WeaponGroup> archive = List.of(
            group(true,"WS 008","WS 007"), group(true,"WS 009","WS 006"),
            group(false,"WS 005","WS 003","WS 001"), group(false,"WS 004","WS 002"));
    private static CoopShipDetail.WeaponGroup group(boolean alt, String... ids) {
        return new CoopShipDetail.WeaponGroup(List.of(ids), alt, !alt);
    }
    private CoopShipDetail row(List<CoopShipDetail.WeaponGroup> saved) {
        return new CoopShipDetail("d2a8","sample","private","hull",.075f,20,17,
                List.of(),List.of(),List.of(),List.of(),List.of(),fitted,Map.of(),saved,.16f,"",Map.of());
    }
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},handler));
    }
    private ShipVariantAPI specimen(){ return specimen(true); }
    private ShipVariantAPI specimen(boolean available){
        var slots = new ArrayList<WeaponSlotAPI>();
        for(int i=1;i<=9;i++){
            String id="WS 00"+i;
            slots.add(proxy(WeaponSlotAPI.class,(p,m,a)->m.getName().equals("getId")?id:null));
        }
        var hull = proxy(ShipHullSpecAPI.class,(p,m,a)->switch(m.getName()){
            case "getHullId" -> "hull";
            case "getAllWeaponSlotsCopy" -> slots;
            case "getBuiltInWeapons" -> new HashMap<String,String>();
            default -> throw new AssertionError(m);
        });
        return proxy(ShipVariantAPI.class,(p,m,a)->switch(m.getName()){
            case "getHullSpec" -> hull;
            case "getWeaponGroups" -> available ? groups : null;
            case "getWeaponId" -> fitted.get(a[0]);
            case "addWeaponGroup" -> {groups.add((WeaponGroupSpec)a[0]);yield null;}
            default -> throw new AssertionError(m);
        });
    }
    @Test void keepEmptyBindingsWithoutCreatingEquipmentAndReplayExactly() {
        var variant=specimen();
        for(int n=0;n<2;n++) {
            codec.restoreArchivedGroups(variant,row(archive));
            assertEquals(archive,codec.captureWeaponGroups(variant));
            assertNull(variant.getWeaponId("WS 001"));
            assertEquals("b",variant.getWeaponId("WS 004"));
        }
    }
    @Test void fictitiousBindingCannotReplaceTheRecordedGroups() {
        var variant=specimen();
        codec.restoreArchivedGroups(variant,row(archive));
        assertThrows(IllegalStateException.class,()->codec.restoreArchivedGroups(variant,
                row(List.of(group(true,"WS 001"),group(false,"WS 010")))));
        assertEquals(archive,codec.captureWeaponGroups(variant));
        assertFalse(row(archive).sameShip(row(List.of(group(true,"WS 008","WS 007")))));
    }
    @Test void emptyListAndOneEmptyGroupRemainDifferent(){
        var v=specimen();
        var one=List.of(group(true));
        codec.restoreArchivedGroups(v,row(one));
        assertEquals(one,codec.captureWeaponGroups(v));
        codec.restoreArchivedGroups(v,row(List.of()));
        assertTrue(codec.captureWeaponGroups(v).isEmpty());
    }
    @Test void absentNativeListCanOnlyRepresentZeroGroups(){
        var v=specimen(false);
        codec.restoreArchivedGroups(v,row(List.of()));
        assertTrue(codec.captureWeaponGroups(v).isEmpty());
        assertThrows(IllegalStateException.class,()->codec.restoreArchivedGroups(v,row(archive)));
        assertTrue(groups.isEmpty());
    }
}
