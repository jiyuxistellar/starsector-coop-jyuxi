package coop.combat;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DVTransientTest {
 @Test void partialStreamOmissionDoesNotRespawnTheSameProjectileEveryFrame(){
  var f=new CoopD11UNativePresentationTest.Fixture();var p=f.create();p.setMotionSampler(id->null);var shot=CoopD11UNativePresentationTest.bullet();
  p.offer(CoopD11UNativePresentationTest.frame(1,List.of(shot),List.of(),List.of(),List.of()),1000);p.advance(1000);
  for(int i=2;i<120;i++){p.offer(CoopD11UNativePresentationTest.frame(i,i%2==0?List.of():List.of(shot),List.of(),List.of(),List.of()),1000+i*5);p.advance(1000+i*5);}
  assertEquals(1,f.spawns);assertTrue(f.present.contains(f.projectile));
  p.offer(CoopD11UNativePresentationTest.frame(120,List.of(),List.of(),List.of(),List.of()),1700);p.advance(1700);p.advance(2201);assertTrue(f.present.isEmpty());
 }
 @Test void expiredLocalGraphicCannotReplayFromTheSameRetainedSnapshot(){
  var f=new CoopD11UNativePresentationTest.Fixture();var p=f.create();p.offer(CoopD11UNativePresentationTest.frame(1,List.of(CoopD11UNativePresentationTest.bullet()),List.of(),List.of(),List.of()),1000);p.advance(1000);f.present.clear();for(int i=0;i<20;i++)p.advance(1010+i);assertEquals(1,f.spawns);
 }
 @Test void explicitAuthorityRemovalOverridesOmissionLease(){
  var f=new CoopD11UNativePresentationTest.Fixture();var p=f.create();p.setMotionSampler(id->null);var shot=CoopD11UNativePresentationTest.bullet();p.offer(CoopD11UNativePresentationTest.frame(1,List.of(shot),List.of(),List.of(),List.of()),1000);p.advance(1000);
  p.offer(new CoopCombatAuthorityFrame("session","battle","host",2,200,List.of(),List.of(),List.of(),List.of(),List.of(new CoopCombatAuthorityFrame.Removal(shot.entityId(),2,false)),List.of()),1010);p.advance(1010);assertTrue(f.present.isEmpty());
 }
}
