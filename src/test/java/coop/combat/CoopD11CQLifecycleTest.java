package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEntityReconcilerTest.*;
/** Reconciliation API simulations, not actual multi-client game acceptance. */
class CoopD11CQLifecycleTest {
 @Test void newerRemovalRevisionIsAcknowledgedImmediatelyInsteadOfKeepingTheOldTick(){
  var p=new Port();var a=new ArrayList<CoopCombatAuthorityFrame.Removal>();var r=new CoopCombatEntityReconciler<>(p,a::add);
  r.offer(frame(1,List.of(),List.of(new CoopCombatAuthorityFrame.Removal("a",1,false))));r.advance(0);
  r.offer(frame(2,List.of(),List.of(new CoopCombatAuthorityFrame.Removal("a",2,true))));r.advance(16);
  assertEquals(List.of(1L,2L),a.stream().map(CoopCombatAuthorityFrame.Removal::tick).toList());assertTrue(a.get(1).destroyed());
 }
 @Test void moduleBeforeParentInTheSameFrameDoesNotWaitForBackoff(){
  var p=new Port(){public String parentId(CoopCombatAuthorityFrame.EntityState s){return s.entityId().equals("child")?"parent":"";}public String spawn(CoopCombatAuthorityFrame.EntityState s,CoopCombatAuthorityFrame f){if(s.entityId().equals("child")&&!present.contains("parent"))return null;return super.spawn(s,f);}};
  var r=new CoopCombatEntityReconciler<>(p,x->{});r.offer(frame(1,List.of(ship("child"),ship("parent")),List.of()));r.advance(0);
  assertEquals(2,r.mappedCount());assertEquals(0,r.pendingRetryCount());
 }
 @Test void parentCycleDoesNotCreateUnattachedBodies(){
  var p=new Port(){public String parentId(CoopCombatAuthorityFrame.EntityState s){return s.entityId().equals("a")?"b":"a";}};
  var r=new CoopCombatEntityReconciler<>(p,x->{});r.offer(frame(1,List.of(ship("a"),ship("b")),List.of()));r.advance(0);assertEquals(0,p.spawns);
 }
 @Test void aNewCompleteBlueprintWakesAWaitingEntityWithoutResettingAllFailures(){
  var p=new Port(){public String spawn(CoopCombatAuthorityFrame.EntityState s,CoopCombatAuthorityFrame f){return f.shipStates().isEmpty()?null:super.spawn(s,f);}};
  var original=CoopCombatEngineReplicaTest.frame();var r=new CoopCombatEntityReconciler<>(p,x->{});
  var first=new CoopCombatAuthorityFrame("s","b","host",1,100,original.entities(),List.of(),List.of(),List.of(),List.of());r.offer(first);r.advance(0);
  var complete=new CoopCombatAuthorityFrame("s","b","host",2,200,original.entities(),original.weapons(),List.of(),original.shipStates(),List.of());r.offer(complete);r.advance(16);assertEquals(1,r.mappedCount());
 }
 @Test void olderWeaponTickCannotRefillAmmoOrEraseADisabledState(){var f=new CoopD11AWWeaponsTest.Rig();var n=f.registry();n.sync(f.ship,f.weapon,CoopD11AWWeaponsTest.state(false,5,500),10);f.disabled=true;n.sync(f.ship,f.weapon,CoopD11AWWeaponsTest.state(false,10,0),9);assertEquals(5,f.ammo);assertTrue(f.disabled);n.cleanup();}
 @Test void repeatedWeaponTickCannotRepairItBeforeANewAuthorityStateArrives(){var f=new CoopD11AWWeaponsTest.Rig();var n=f.registry();n.sync(f.ship,f.weapon,CoopD11AWWeaponsTest.state(false,5,500),10);f.disabled=true;n.sync(f.ship,f.weapon,CoopD11AWWeaponsTest.state(false,5,500),10);assertTrue(f.disabled);n.cleanup();}

 @Test void confirmedTombstonesDoNotScanTheWholeEngineEveryRenderFrame(){
  int[] lookups={0};var p=new Port(){public String findRemoved(String id){lookups[0]++;return super.findRemoved(id);}};var r=new CoopCombatEntityReconciler<>(p,x->{});var dead=new ArrayList<CoopCombatAuthorityFrame.Removal>();for(int i=0;i<100;i++)dead.add(new CoopCombatAuthorityFrame.Removal("dead"+i,1,true));r.offer(frame(1,List.of(),dead));for(int i=0;i<120;i++)r.advance(i*16L);assertEquals(200,lookups[0]);System.out.println("CQ_SIM confirmedRemovalLookups="+lookups[0]+" formerPerFrameLookups=12000 frames=120 tombstones=100");
 }
 @Test void aLateNativeOrphanStillGetsRemovedByTheBoundedRecheck(){var p=new Port();var r=new CoopCombatEntityReconciler<>(p,x->{});r.offer(frame(1,List.of(),List.of(new CoopCombatAuthorityFrame.Removal("a",1,true))));r.advance(0);p.present.add("a");r.advance(1000);assertFalse(p.present.contains("a"));}
 @Test void authoritativeAmmoIncreaseCannotOverflowTheLocalMagazineCounter(){var f=new CoopD11AWWeaponsTest.Rig();var n=f.registry();n.sync(f.ship,f.weapon,CoopD11AWWeaponsTest.state(false,0,0),1);f.ammo=10;n.sync(f.ship,f.weapon,CoopD11AWWeaponsTest.state(false,Integer.MAX_VALUE,0),2);assertEquals(10,f.ammo);n.cleanup();}
}
