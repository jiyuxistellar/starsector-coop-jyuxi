package coop.rewards;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import coop.rewards.CoopRewardJson.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DWDamagedRepairTest {
 static ObjectValue state(Rig r){return new ObjectValue(((Map<?,?>)r.host.saved.get("coop.sharedRewardPools.v1")).values().iterator().next().toString());}
 static class Damaged {
  final AtomicReference<Float> hp=new AtomicReference<>(.6f),armor=new AtomicReference<>(20f),cr=new AtomicReference<>(.43f);final AtomicInteger repairs=new AtomicInteger();final FleetMemberAPI member;
  Damaged(String id){var base=ship();var status=api(FleetMemberStatusAPI.class,(m,a)->switch(m){case "getHullFraction"->hp.get();case "getArmorDamageTaken"->armor.get();case "repairFully","repairFullyNoNewFighters"->{repairs.incrementAndGet();hp.set(1f);armor.set(0f);yield null;}default->null;});
   var tracker=api(RepairTrackerAPI.class,(m,a)->switch(m){case "getCR","getBaseCR"->cr.get();case "getMaxCR"->.7f;case "setCR"->{cr.set((float)a[0]);yield null;}default->null;});
   member=(FleetMemberAPI)java.lang.reflect.Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),new Class[]{FleetMemberAPI.class},(p,m,a)->switch(m.getName()){case "getId"->id;case "getShipName"->id;case "getStatus"->status;case "getRepairTracker"->tracker;default->m.invoke(base,a);});
  }
 }
 @Test void repairIsAnOwnerChoiceAndRepairsTheExistingHullExactlyOnce(){try(var r=new Rig()){
  var d=new Damaged("own");r.host.ships.add(d.member);var players=Set.of(r.hs.localPlayerId(),r.gs.localPlayerId());r.h.captureDamagedFleetRepairs(players,"encounter");
  var pool=state(r);String id=pool.getString("id"),item=pool.getJSONArray("items").getJSONObject(0).getString("id");assertEquals("REPAIR",pool.getJSONArray("items").getJSONObject(0).getString("kind"));assertSame(d.member,r.host.ships.get(0));assertEquals(.6f,d.hp.get());
  assertThrows(IllegalArgumentException.class,()->r.claim(r.gs.localPlayerId(),id,Set.of(item)));r.claim(r.hs.localPlayerId(),id,Set.of(item));assertEquals(1,d.repairs.get());assertEquals(1f,d.hp.get());assertEquals(0f,d.armor.get());assertEquals(.7f,d.cr.get());assertEquals(1,r.host.ships.size());assertSame(d.member,r.host.ships.get(0));
  r.h.tick();r.h.captureDamagedFleetRepairs(players,"encounter");assertEquals(1,d.repairs.get());
 }}
 @Test void decliningDamagedHullLeavesItsStateAndDoesNotReofferTheSameEncounter(){try(var r=new Rig()){
  var d=new Damaged("decline");r.host.ships.add(d.member);r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"same");String id=state(r).getString("id");r.claim(r.hs.localPlayerId(),id,Set.of());r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"same");assertEquals(0,d.repairs.get());assertEquals(.6f,d.hp.get());assertEquals(1,((Map<?,?>)r.host.saved.get("coop.sharedRewardPools.v1")).size());
 }}
 @Test void healthyOrMissingHullsAreNotCreatedOrReplaced(){try(var r=new Rig()){
  var d=new Damaged("missing");r.host.ships.add(d.member);r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"first");var p=state(r);r.host.ships.clear();r.claim(r.hs.localPlayerId(),p.getString("id"),Set.of(p.getJSONArray("items").getJSONObject(0).getString("id")));assertTrue(r.host.ships.isEmpty());assertEquals(0,d.repairs.get());
  d.hp.set(1f);d.armor.set(0f);d.cr.set(.7f);r.host.ships.add(d.member);r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"second");assertEquals(1,((Map<?,?>)r.host.saved.get("coop.sharedRewardPools.v1")).size());
 }}
 @Test void guestOwnerRepairUsesTheExistingGuestHullAndReportsAssets(){try(var r=new Rig()){
  var mirror=new Damaged("mirror");var actual=new Damaged("guest-original");r.host.ships.add(mirror.member);r.guest.ships.add(actual.member);r.h.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(r.gs.localPlayerId(),"guest-original"));r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()),"guest-battle");
  var p=state(r);String item=p.getJSONArray("items").getJSONObject(0).getString("id");r.claim(r.gs.localPlayerId(),p.getString("id"),Set.of(item));var message=r.hn.sent.get(r.hn.sent.size()-1);Global.setSector(r.guest.sector);r.g.handle(message);r.g.handle(message);assertEquals(1,actual.repairs.get());assertEquals(0,mirror.repairs.get());assertSame(actual.member,r.guest.ships.get(0));assertEquals(1,r.guest.ships.size());assertTrue(r.guest.saved.containsKey("coop.sharedRewardAssetStates.v1")||r.guest.saved.containsKey("coop.sharedRewardDirtyAssets.v1"));
 }}
}
