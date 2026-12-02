package coop.fleet;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.loading.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.fleet.CoopD11AULoadoutTest.api;
/** Save-time stripping is simulated; the real resolver/loadout installation is exercised. */
class CoopD11AUDeploymentTest {
 static final class Fit {
  String id="apogee_Hull",original="apogee_Hull";int vents,caps;VariantSource source=VariantSource.HULL;
  final Map<String,String> weapons=new TreeMap<>();final List<WeaponGroupSpec> groups=new ArrayList<>();
  ShipVariantAPI variant(){return api(ShipVariantAPI.class,(m,a)->switch(m){
   case "clone"->{var f=new Fit();f.id=id;f.original=original;f.vents=vents;f.caps=caps;f.source=source;f.weapons.putAll(weapons);f.groups.addAll(groups);yield f.variant();}
   case "getHullVariantId"->id;case "getOriginalVariant"->original;case "getSource"->source;
   case "setHullVariantId"->{id=(String)a[0];yield null;}case "setOriginalVariant"->{original=(String)a[0];yield null;}
   case "setSource"->{source=(VariantSource)a[0];yield null;}
   case "getNumFluxVents"->vents;case "getNumFluxCapacitors"->caps;
   case "setNumFluxVents"->{vents=(int)a[0];yield null;}case "setNumFluxCapacitors"->{caps=(int)a[0];yield null;}
   case "getNonBuiltInWeaponSlots"->new ArrayList<>(weapons.keySet());case "getWeaponId"->weapons.get(a[0]);
   case "clearSlot"->{weapons.remove(a[0]);yield null;}case "addWeapon"->{weapons.put((String)a[0],(String)a[1]);yield null;}
   case "getWeaponGroups"->groups;case "addWeaponGroup"->{groups.add((WeaponGroupSpec)a[0]);yield null;}
   case "getHullMods","getWings"->List.of();default->null;
  });}
 }
 static void set(Object target,String field,Object value)throws Exception {var f=target.getClass().getDeclaredField(field);f.setAccessible(true);f.set(target,value);}
 @Test void allGuestShipsRecoverEquipmentBeforeDeploymentEvenWhenRosterHashDidNotChange()throws Exception {
  var mirror=new CoopFleetMirror();var members=new ArrayList<FleetMemberAPI>();var expected=new ArrayList<CoopFleetSnapshot.Member>();var ids=new HashMap<String,String>();
  var refs=new ArrayList<AtomicReference<ShipVariantAPI>>();
  for(int i=0;i<5;i++){
   String local="mirror-"+i,owner="owner-"+i;var ref=new AtomicReference<ShipVariantAPI>(new Fit().variant());refs.add(ref);
   var member=api(FleetMemberAPI.class,(m,a)->switch(m){case "getId"->local;case "getVariant"->ref.get();case "setVariant"->{ref.set((ShipVariantAPI)a[0]);yield null;}default->null;});
   members.add(member);ids.put(local,owner);
   expected.add(new CoopFleetSnapshot.Member(owner,"apogee","apogee_Hull","ship","",1,1,"","","",false,0,"","","L1|5|6\nW|Z3Vu|bGFzZXI\nG|LINKED|0|Z3Vu"));
  }
  var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?members:null);
  set(mirror,"mirrorFleet",api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null));
  set(mirror,"senderIdsByEngineId",ids);set(mirror,"expectedCombatMembers",expected);
  for(int battle=0;battle<3;battle++){
   for(var ref:refs)ref.set(new Fit().variant()); // equivalent of engine restoring the stock _Hull
   for(int i=0;i<5;i++){
    assertSame(members.get(i),mirror.combatMemberForOwner("owner-"+i));
    assertTrue(CoopShipLoadout.matches(members.get(i),expected.get(i).combatLoadout()));
    assertEquals("laser",members.get(i).getVariant().getWeaponId("gun"));
    assertEquals(1,members.get(i).getVariant().getWeaponGroups().size());
   }
  }
  assertNull(mirror.combatMemberForOwner("foreign-member"));
 }
 @Test void privateVariantIdentityIsStablePerMemberAndDistinctAcrossMembers(){
  var a=new Fit().variant();var b=new Fit().variant();var again=new Fit().variant();
  CoopShipLoadout.protect(a,"a");CoopShipLoadout.protect(b,"b");CoopShipLoadout.protect(again,"a");
  assertEquals(a.getHullVariantId(),again.getHullVariantId());assertNotEquals(a.getHullVariantId(),b.getHullVariantId());assertNull(a.getOriginalVariant());
 }
}
