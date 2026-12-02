package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import coop.net.CoopMessages;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatAuthorityFrame.*;
import coop.combat.CoopSharedCombatFrame.EntityKind;
import coop.combat.CoopSharedCombatFrame.Side;
import static coop.combat.CoopD11APRegressionTest.deliver;

/** Same synthetic stream in both modes. Not an FPS, RTT or Windows multiplayer benchmark. */
class CoopD11BESyncDetailTest {
 static EntityState entity(int i,long tick,EntityKind kind,boolean alive){return new EntityState("entity-"+i,"",kind,Side.HOSTILE,"test","",i*10+tick,2,100,0,tick,0,1,0,0,alive);}
 static CoopCombatAuthorityFrame frame(long tick,EntityKind kind,boolean alive){return new CoopCombatAuthorityFrame("s","b","host",tick,tick*33,List.of(entity(1,tick,kind,alive)),List.of(),List.of()).withAuthorityMillis(1000+tick*33);}
 static CoopCombatEntityStream.Sender sender(CoopCombatSyncDetail detail){return new CoopCombatEntityStream.Sender("s","b","host",detail);}
 @Test void onlyTheThreeRequestedKindsAreThrottled(){
  assertEquals(150,CoopCombatSyncDetail.LIGHT.interval(EntityKind.PROJECTILE));assertEquals(100,CoopCombatSyncDetail.LIGHT.interval(EntityKind.MISSILE));assertEquals(100,CoopCombatSyncDetail.LIGHT.interval(EntityKind.FIGHTER));
  assertEquals(0,CoopCombatSyncDetail.LIGHT.interval(EntityKind.SHIP));assertEquals(0,CoopCombatSyncDetail.LIGHT.interval(EntityKind.DRONE));
  for(var kind:EntityKind.values())assertEquals(0,CoopCombatSyncDetail.PRECISE.interval(kind));
 }
 @Test void generationAndTerminalStateNeverWaitForTheSparseInterval(){
  for(var kind:List.of(EntityKind.PROJECTILE,EntityKind.MISSILE,EntityKind.FIGHTER)){
   var s=sender(CoopCombatSyncDetail.LIGHT);var r=new CoopCombatEntityStream.Receiver("s","b","host");
   deliver(r,s.encode(frame(1,kind,true),Map.of(),1033),1033);assertTrue(r.flush(1033).entities().get(0).alive());
   deliver(r,s.encode(frame(2,kind,false),Map.of(),1066),1066);assertFalse(r.flush(1066).entities().get(0).alive());
  }
 }
 @Test void rebuildBypassesThrottle(){var s=sender(CoopCombatSyncDetail.LIGHT);s.encode(frame(1,EntityKind.MISSILE,true),Map.of(),1033);long n=s.dynamics;s.request("guest","1",1040);s.encode(frame(2,EntityKind.MISSILE,true),Map.of(),1066);assertEquals(n+1,s.dynamics);}
 @Test void sustainedLiveObjectsSurviveSparseUpdatesAndExpireAfterRealOmission(){
  for(var kind:List.of(EntityKind.PROJECTILE,EntityKind.MISSILE,EntityKind.FIGHTER)){
   var s=sender(CoopCombatSyncDetail.LIGHT);var r=new CoopCombatEntityStream.Receiver("s","b","host");
   for(int t=1;t<=120;t++){var f=frame(t,kind,true);deliver(r,s.encode(f,Map.of(),f.authorityMillis()),f.authorityMillis());var out=r.flush(f.authorityMillis());if(out!=null)assertEquals(1,out.entities().size());}
   if(kind!=EntityKind.FIGHTER){var f=new CoopCombatAuthorityFrame("s","b","host",121,3993,List.of(),List.of(),List.of()).withAuthorityMillis(4993);deliver(r,s.encode(f,Map.of(),4993),4993);assertTrue(r.flush(4993).entities().isEmpty());}
  }
 }
 @Test void individualPrecisionSwitchDoesNotChangeTheOtherKinds(){var d=new CoopCombatSyncDetail(false,true,false);assertEquals(0,d.interval(EntityKind.MISSILE));assertEquals(150,d.interval(EntityKind.PROJECTILE));assertEquals(100,d.interval(EntityKind.FIGHTER));}
 @Test void latestRevisionAfterPacketLossRecoversAndOlderSamplesCannotRewind(){
  var s=sender(CoopCombatSyncDetail.LIGHT);var r=new CoopCombatEntityStream.Receiver("s","b","host");
  var old=s.encode(frame(1,EntityKind.MISSILE,true),Map.of(),1033);s.encode(frame(2,EntityKind.MISSILE,true),Map.of(),1066);
  deliver(r,s.encode(frame(5,EntityKind.MISSILE,true),Map.of(),1165),1165);deliver(r,old,1166);
  assertEquals(5,r.motionSamples().isEmpty()?r.flush(1166).authorityTick():-1);assertEquals(5,r.motionSamples().get("entity-1").tick());
 }
 @Test void sameStateStreamUsesFewerDynamicRecordsAndBytes(){
  var light=sender(CoopCombatSyncDetail.LIGHT);var precise=sender(CoopCombatSyncDetail.PRECISE);
  long liteBytes=0,fullBytes=0;int litePackets=0,fullPackets=0;
  for(int t=1;t<=180;t++){
   var entities=new ArrayList<EntityState>();for(int i=0;i<75;i++){
    float angle=(float)(i*.37+t*.003),x=(float)(i*24+120*Math.cos(angle)),y=(float)(i*13+120*Math.sin(angle));
    entities.add(new EntityState("entity-"+i,"",i%3==0?EntityKind.PROJECTILE:i%3==1?EntityKind.MISSILE:EntityKind.FIGHTER,Side.HOSTILE,"test","",x,y,(float)(-11*Math.sin(angle)),(float)(11*Math.cos(angle)),(float)Math.toDegrees(angle),5.2f,1,0,0,true));
   }
   var f=new CoopCombatAuthorityFrame("s","b","host",t,t*33,entities,List.of(),List.of()).withAuthorityMillis(1000+t*33);
   var l=light.encode(f,Map.of(),f.authorityMillis());var p=precise.encode(f,Map.of(),f.authorityMillis());
   liteBytes+=l.stream().mapToInt(CoopMessages::utf8Length).sum();fullBytes+=p.stream().mapToInt(CoopMessages::utf8Length).sum();litePackets+=l.size();fullPackets+=p.size();
  }
  System.out.println("BE_SYNTHETIC_STREAM frames=180 objects=75 preciseBytes="+fullBytes+" lightBytes="+liteBytes+" precisePackets="+fullPackets+" lightPackets="+litePackets+" preciseDynamics="+precise.dynamics+" lightDynamics="+light.dynamics);
  assertTrue(light.dynamics<precise.dynamics*.4);assertTrue(liteBytes<fullBytes*.7);assertTrue(litePackets<fullPackets);
 }
}
