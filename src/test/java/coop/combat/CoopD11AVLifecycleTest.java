package coop.combat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AVLifecycleTest {
 @Test void fasterFrameTicksDoNotShortenTwoSecondPhaseOmissionGrace(){
  var f=new CoopCombatRemovalJournalTest.Fixture();f.capture.capture(f.engine,"s","b","host",1,s->null,0);f.ships.clear();
  assertEquals(1,f.capture.capture(f.engine,"s","b","host",2,s->null,16).entities().size());
  assertEquals(1,f.capture.capture(f.engine,"s","b","host",90,s->null,1500).entities().size());
  var expired=f.capture.capture(f.engine,"s","b","host",130,s->null,2100);
  assertTrue(expired.entities().isEmpty());assertTrue(expired.removals().isEmpty());
 }
}
