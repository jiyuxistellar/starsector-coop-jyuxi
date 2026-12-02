package coop.combat;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.combat.CoopCombatEntityStream.*;
import static coop.combat.CoopD11APRegressionTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DVBeamTest {
 @Test void unrelatedEntityTicksDoNotBlinkALiveBeamAndExplicitEmptyStateStopsIt(){
  var r=receiver();var f=fixture(1);String id=f.entities().get(0).entityId();var beam=new CoopCombatAuthorityFrame.BeamState(0,0,1,1,2,0xffffffff,1,id,"WS0001");
  var b=new CoopCombatAuthorityFrameBinary.Output(256);b.writeByte(BEAMS);b.count(1);b.count(1);b.record(beam);
  raw(r,f,profileRecord(1,profile(f,1)),armorRecord(1,armor(f,1)),dynamic(f,1,1,1),b.finish());assertEquals(1,r.flush(1100).beams().size());
  var later=new CoopCombatAuthorityFrame("s","b","host",20,200,List.of(),List.of(),List.of()).withAuthorityMillis(1200);raw(r,later);assertEquals(1,r.flush(1200).beams().size());
  var stop=new CoopCombatAuthorityFrameBinary.Output(256);stop.writeByte(BEAMS);stop.count(1);stop.count(0);raw(r,new CoopCombatAuthorityFrame("s","b","host",21,210,List.of(),List.of(),List.of()).withAuthorityMillis(1201),stop.finish());assertTrue(r.flush(1201).beams().isEmpty());
 }
}
