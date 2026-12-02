package coop.combat;
import org.junit.jupiter.api.*;
import com.fs.starfarer.api.combat.listeners.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatAuthorityFrame.*;
class CoopD11DDFeedbackTest {
 @Test void eightyContactsSurviveUntilCapture(){var r=new CoopD11BRContactCaptureTest.Rig();for(int i=0;i<80;i++){((DamageTakenModifier)r.observer).modifyDamageTaken(r.shot,r.target,null,new org.lwjgl.util.vector.Vector2f(i,20),false);((DamageListener)r.observer).reportDamageApplied(r.source,r.target,r.result);}assertEquals(80,r.hits().size());r.capture.cleanup(r.engine);}
 @Test void lastHitOnUnboundHullAppearsOnce(){var r=new CoopD11UNativePresentationTest.Fixture();var ship=CoopCombatEngineReplicaTest.frame().entities().get(0);boolean[] bound={true};var p=new CoopCombatNativePresentation(r.engine,id->bound[0]?r.ship:null);
  p.offer(CoopD11UNativePresentationTest.frame(1,List.of(ship),List.of(),List.of(),List.of()),1000);p.advance(1000);bound[0]=false;var hit=new HitEvent("last-hit",2,"source",ship.entityId(),"shot",30,0,false,true,true,20,30);p.offer(CoopD11UNativePresentationTest.frame(2,List.of(),List.of(),List.of(hit),List.of()),1100);p.advance(1100);int n=r.particles;assertTrue(n>=4);p.advance(1116);assertEquals(n,r.particles);p.cleanup();}
 @Test void lostHitIsRetriedWithoutEveryFrameReplay(){var s=new CoopCombatEntityStream.Sender("s","b","host");var r=new CoopCombatEntityStream.Receiver("s","b","host");var hit=new HitEvent("hit",1,"source","target","shot",30,0,false,false);
  s.encode(frame(1,hit),Map.of(),1000);CoopD11APRegressionTest.deliver(r,s.encode(frame(2,hit),Map.of(),1016),1016);assertTrue(r.flush(1016).hitEvents().isEmpty());CoopD11APRegressionTest.deliver(r,s.encode(frame(3,hit),Map.of(),1100),1100);assertEquals(List.of(hit),r.flush(1100).hitEvents());}
 static CoopCombatAuthorityFrame frame(long tick,HitEvent h){return new CoopCombatAuthorityFrame("s","b","host",tick,tick*100,List.of(),List.of(),List.of(h));}
 @Test void duplicateHitsDoNotCopyRollbackLedger(){var s=new CoopCombatEntityStream.Sender("s","b","host");var r=new CoopCombatEntityStream.Receiver("s","b","host");var hit=new HitEvent("hit",1,"source","target","shot",1,0,false,false);CoopD11APRegressionTest.deliver(r,s.encode(frame(1,hit),Map.of(),1000),1000);long n=r.rollbackCopiedEntries;CoopD11APRegressionTest.deliver(r,s.encode(frame(2,hit),Map.of(),1100),1100);assertEquals(n,r.rollbackCopiedEntries);assertEquals(List.of(hit),r.flush(1100).hitEvents());}
}
