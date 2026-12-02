package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
/** Timed stream simulations with the unchanged CEF3/HitEvent wire shape. */
class CoopD11BRHitRetentionTest {
 static CoopCombatAuthorityFrame frame(long tick){return new CoopCombatAuthorityFrame("s","b","host",tick,tick*16,List.of(),List.of(),List.of());}
 static byte[] record(CoopCombatAuthorityFrame.HitEvent h){var out=new CoopCombatAuthorityFrameBinary.Output();out.writeByte(CoopCombatEntityStream.HIT);out.record(h);return out.finish();}
 static CoopCombatAuthorityFrame.HitEvent hit(){return new CoopCombatAuthorityFrame.HitEvent("hit",1,"source","target","shot",10,0,false,false,true,10,20);}
 @Test void lateHitRemainsVisibleEvenAfterEightAuthorityTicksHavePassed(){
  var r=new CoopCombatEntityStream.Receiver("s","b","host");r.acceptRaw(CoopCombatEntityStream.Sender.batch(frame(20),List.of(record(hit()))),1000);
  assertEquals(List.of(hit()),r.flush(1000).hitEvents());r.acceptRaw(CoopCombatEntityStream.Sender.batch(frame(40),List.of()),1100);assertEquals(List.of(hit()),r.flush(1100).hitEvents());
 }
 @Test void retentionUsesFirstReceiptAndRepeatedPacketsDoNotProlongIt(){
  var r=new CoopCombatEntityStream.Receiver("s","b","host");r.acceptRaw(CoopCombatEntityStream.Sender.batch(frame(1),List.of(record(hit()))),1000);
  r.acceptRaw(CoopCombatEntityStream.Sender.batch(frame(2),List.of(record(hit()))),2100);assertEquals(1,r.flush(2100).hitEvents().size());
  r.acceptRaw(CoopCombatEntityStream.Sender.batch(frame(3),List.of()),2201);assertTrue(r.flush(2201).hitEvents().isEmpty());
 }
 @Test void malformedLateBatchCannotEraseAnAlreadyAcceptedHit(){
  var r=new CoopCombatEntityStream.Receiver("s","b","host");r.acceptRaw(CoopCombatEntityStream.Sender.batch(frame(1),List.of(record(hit()))),1000);
  var bytes=CoopCombatEntityStream.Sender.batch(frame(100),List.of());assertThrows(IllegalArgumentException.class,()->r.acceptRaw(Arrays.copyOf(bytes,bytes.length-1),1200));
  assertEquals(List.of(hit()),r.flush(1200).hitEvents());
 }
}
