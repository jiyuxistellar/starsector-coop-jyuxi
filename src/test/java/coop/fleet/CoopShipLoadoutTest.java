package coop.fleet;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.loading.*;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;
import static org.junit.jupiter.api.Assertions.*;
class CoopShipLoadoutTest {
 @SuppressWarnings("unchecked") static <T>T api(Class<T> type,BiFunction<String,Object[],Object> call){
  return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(o,m,a)->{
   Object result=call.apply(m.getName(),a);if(result!=null || !m.getReturnType().isPrimitive())return result;
   if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==int.class)return 0;
   if(m.getReturnType()==float.class)return 0f;return null;});
 }
 @Test void equipmentAndGroupsRebuildOnPrivateCloneAndSurviveRosterCodec() {
  var group=new WeaponGroupSpec(WeaponGroupType.LINKED);group.addSlot("gun");group.setAutofireOnByDefault(true);
  List<WeaponGroupSpec> copiedGroups=new ArrayList<>();Map<String,String> guns=new HashMap<>();List<String> installs=new ArrayList<>();
  ShipVariantAPI copy=api(ShipVariantAPI.class,(m,a)->switch(m){
   case "getNonBuiltInWeaponSlots"->List.of("old");case "getWeaponGroups"->copiedGroups;
   case "addWeapon"->{guns.put((String)a[0],(String)a[1]);yield null;}
   case "addWeaponGroup"->{copiedGroups.add((WeaponGroupSpec)a[0]);yield null;}
   default->null;});
  ShipVariantAPI original=api(ShipVariantAPI.class,(m,a)->switch(m){
   case "clone"->copy;case "getNonBuiltInWeaponSlots"->List.of("gun");case "getWeaponId"->"laser";
   case "getNumFluxVents"->5;case "getNumFluxCapacitors"->6;
   case "getHullMods"->List.of("hardenedshieldemitter");case "getWings"->List.of("talon_wing");case "getWeaponGroups"->List.of(group);default->null;});
  FleetMemberAPI member=api(FleetMemberAPI.class,(m,a)->{
   if(m.equals("getVariant"))return original;if(m.equals("setVariant")){assertSame(copy,a[0]);installs.add("installed");}return null;});
  String loadout=CoopShipLoadout.capture(original);CoopShipLoadout.apply(member,loadout);
  assertEquals(Map.of("gun","laser"),guns);assertEquals(List.of("gun"),copiedGroups.get(0).getSlots());
  assertTrue(copiedGroups.get(0).isAutofireOnByDefault());assertEquals(List.of("installed"),installs);
  var record=new CoopFleetSnapshot.Member("a","h","runtime-private","ship","",1,1,"","","",false,0,"","",loadout);
  var roster=new CoopFleetRoster("guest","Guest","player","hash",List.of(record));
  assertEquals(roster,CoopFleetRoster.decode(roster.encode()));
  var changed=new CoopFleetSnapshot.Member("a","h","runtime-private","ship","",1,1,"","","",false,0,"","",loadout.replace("L1|5|6","L1|7|6"));
  assertNotEquals(CoopFleetSnapshot.computeFleetHash(List.of(record)),CoopFleetSnapshot.computeFleetHash(List.of(changed)));
 }
 @Test void malformedLoadoutCannotInstallPartialVariant() {
  int[] installs={0};FleetMemberAPI member=api(FleetMemberAPI.class,(m,a)->{if(m.equals("setVariant"))installs[0]++;return null;});
  assertThrows(IllegalArgumentException.class,()->CoopShipLoadout.apply(member,"L9|0|0"));assertEquals(0,installs[0]);
 }

 @Test void repairingAndRestoringABuiltInDmodRoundTripsEvenOnAnOtherwiseEmptyShip() {
     String id = "ill_advised";
     var hull = api(ShipHullSpecAPI.class, (method, args) ->
             method.equals("getBuiltInMods") ? List.of(id) : null);
     var ownerMods = new HashSet<String>();
     var owner = api(ShipVariantAPI.class, (method, args) ->
             method.equals("getHullMods") ? ownerMods : null);
     Set<String> suppressed = new HashSet<>();
     Set<String> active = new HashSet<>(Set.of(id));
     var clone = api(ShipVariantAPI.class, (method, args) -> switch (method) {
         case "getHullSpec" -> hull;
         case "getSuppressedMods" -> suppressed;
         case "getNonBuiltInWeaponSlots", "getWeaponGroups" -> new ArrayList<>();
         case "addSuppressedMod" -> { suppressed.add((String) args[0]); active.remove(args[0]); yield null; }
         case "removeSuppressedMod" -> { suppressed.remove(args[0]); active.add((String) args[0]); yield null; }
         case "addMod" -> { if (!suppressed.contains(args[0])) active.add((String) args[0]); yield null; }
         default -> null;
     });
     var stock = api(ShipVariantAPI.class, (method, args) -> method.equals("clone") ? clone : null);
     var mirror = api(FleetMemberAPI.class, (method, args) -> method.equals("getVariant") ? stock : null);
     String repaired = CoopShipLoadout.capture(owner);
     assertEquals("L1|0|0", repaired);
     CoopShipLoadout.apply(mirror, repaired);
     assertEquals(Set.of(id), suppressed);
     assertTrue(active.isEmpty());
     ownerMods.add(id);
     CoopShipLoadout.apply(mirror, CoopShipLoadout.capture(owner));
     assertTrue(suppressed.isEmpty());
     assertEquals(ownerMods, active);
 }
}
