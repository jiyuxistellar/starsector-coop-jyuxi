package coop.fleet;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.fleet.CoopD11AULoadoutTest.api;
import static coop.fleet.CoopD11AUDeploymentTest.set;
class CoopD11CDDeploymentRetryTest {
 @Test void permanentReadbackFailureDoesNotReinstallEveryFrameAndChangedEquipmentRetriesImmediately() throws Exception {
  var mirror=new CoopFleetMirror();var stock=new CoopD11AUDeploymentTest.Fit().variant();int[] installs={0};
  FleetMemberAPI member=api(FleetMemberAPI.class,(m,a)->switch(m) {
   case "getId"->"mirror";case "getVariant"->stock;
   // Simulate an engine or missing-resource failure to retain the installed equipment.
   case "setVariant"->{installs[0]++;yield null;}default->null;
  });
  var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(member):null);
  set(mirror,"mirrorFleet",api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null));
  set(mirror,"senderIdsByEngineId",Map.of("mirror","owner"));
  set(mirror,"expectedCombatMembers",List.of(expected("L1|5|6")));
  assertNull(mirror.combatMemberForOwner("owner"));int first=installs[0];assertTrue(first>0);
  for(int frame=0;frame<1000;frame++)assertNull(mirror.combatMemberForOwner("owner"));
  assertEquals(first,installs[0],"must not rebuild 1000 times");
  set(mirror,"expectedCombatMembers",List.of(expected("L1|7|6")));
  assertNull(mirror.combatMemberForOwner("owner"));assertTrue(installs[0]>first);
 }
 static CoopFleetSnapshot.Member expected(String body) {
  return new CoopFleetSnapshot.Member("owner","apogee","apogee_Hull","ship","",1,1,"","","",false,0,"","",body);
 }
 @Test void removedOrdinaryModAndWingDoNotSurviveTheNextOwnerLoadout() {
  Set<String> mods=new LinkedHashSet<>(List.of("builtin","obsolete"));
  List<String> wings=new ArrayList<>(List.of("old_wing"));String[] id={"stock"};int[] vents={0},caps={0};
  var copy=api(com.fs.starfarer.api.combat.ShipVariantAPI.class,(m,a)->switch(m) {
   case "getNonBuiltInHullmods"->List.of("obsolete");case "getHullMods"->mods;
   case "removeMod"->{mods.remove(a[0]);yield null;}case "addMod"->{mods.add((String)a[0]);yield null;}
   case "getWings"->wings;case "setWingId"->{wings.set((int)a[0],(String)a[1]);yield null;}
   case "getNonBuiltInWeaponSlots","getWeaponGroups"->new ArrayList<>();
   case "getHullVariantId"->id[0];case "setHullVariantId"->{id[0]=(String)a[0];yield null;}
   case "getNumFluxVents"->vents[0];case "setNumFluxVents"->{vents[0]=(int)a[0];yield null;}
   case "getNumFluxCapacitors"->caps[0];case "setNumFluxCapacitors"->{caps[0]=(int)a[0];yield null;}
   default->null;
  });
  var original=api(com.fs.starfarer.api.combat.ShipVariantAPI.class,(m,a)->m.equals("clone")?copy:null);
  var ref=new java.util.concurrent.atomic.AtomicReference<com.fs.starfarer.api.combat.ShipVariantAPI>(original);
  FleetMemberAPI member=api(FleetMemberAPI.class,(m,a)->switch(m) {
   case "getId"->"mirror";case "getVariant"->ref.get();case "setVariant"->{ref.set((com.fs.starfarer.api.combat.ShipVariantAPI)a[0]);yield null;}default->null;
  });
  String expected="L1|5|6\nH|YnVpbHRpbg";
  CoopShipLoadout.apply(member,expected);
  assertTrue(CoopShipLoadout.matches(member,expected));
  assertEquals(Set.of("builtin"),mods);assertNull(wings.get(0));assertNotSame(original,member.getVariant());
 }
}
