package coop.net;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import coop.time.CoopMarketTradePolicy;
import coop.interaction.CoopInteractionGate;
import coop.testing.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CMMarketLockTest {
 static String key(SectorEntityToken target){
  try{return (String)CoopMarketTradePolicy.class.getMethod("interactionEntityId",SectorEntityToken.class).invoke(null,target);}
  catch(NoSuchMethodException old){return target.getId();}catch(Exception ex){throw new RuntimeException(ex);}
 }
 record World(SectorEntityToken planet,SectorEntityToken station,SectorAPI sector){}
 static World world(){
  var holder=new MarketAPI[1];
  var planet=api(SectorEntityToken.class,(n,a)->n.equals("getId")?"jangala":n.equals("getMarket")?holder[0]:null);
  var station=api(SectorEntityToken.class,(n,a)->n.equals("getId")?"corvus_hegemony_station":n.equals("getMarket")?holder[0]:null);
  holder[0]=api(MarketAPI.class,(n,a)->n.equals("getId")?"jangala":n.equals("getPrimaryEntity")?planet:null);
  var sector=api(SectorAPI.class,(n,a)->n.equals("getEntityById")?(a[0].equals("jangala")?planet:station):null);
  return new World(planet,station,sector);
 }
 @TestFactory Collection<DynamicTest> allTwoThreeFourPlayerOwnersLockBothEntrances(){
  var cases=new ArrayList<DynamicTest>();for(int count=2;count<=4;count++)for(int owner=0;owner<count;owner++){
   int p=count,o=owner;cases.add(DynamicTest.dynamicTest(p+" players market owner "+o,()->{
    var w=world();String planet=key(w.planet),station=key(w.station);
    assertEquals(planet,station,"same market cannot have two independent locks");
    var gate=new CoopInteractionGate();assertTrue(gate.arbitrate(station,"P"+o,"station").accepted());
    for(int n=0;n<p;n++)if(n!=o){assertFalse(gate.arbitrate(planet,"P"+n,"planet").accepted());assertFalse(gate.release(planet,"P"+n));}
    assertTrue(gate.release(planet,"P"+o));assertTrue(gate.arbitrate(planet,"next","planet").accepted());
   }));
  }return cases;
 }
 @Test void authorityNormalizesRawStationClaimBeforeArbitration()throws Exception{
  var old=Global.getSector();try{
   var w=world();Global.setSector(w.sector);var net=new RecordingNetService(CoopConnectionRole.HOST);var pump=new CoopNetPump(net,TestSessions.activeHostSession(),()->1000L);
   var method=CoopNetPump.class.getDeclaredMethod("arbitrateInteractionClaim",CoopMessages.Message.class);method.setAccessible(true);
   method.invoke(pump,CoopMessages.interactionClaim("session-a",1,1000,"corvus_hegemony_station","station","guest-player").withSenderId("guest-player"));
   method.invoke(pump,CoopMessages.interactionClaim("session-a",2,1000,"jangala","planet","B").withSenderId("B"));
   assertEquals(1,net.sent.stream().filter(m->m.type()==CoopMessages.Type.INTERACTION_ACCEPT).count());
   assertEquals(1,net.sent.stream().filter(m->m.type()==CoopMessages.Type.INTERACTION_REJECT).count());
  }finally{Global.setSector(old);}
 }
 @Test void departingPlayerReleasesOnlyTheirMarket()throws Exception{
  var net=new RecordingNetService(CoopConnectionRole.HOST);var pump=new CoopNetPump(net,TestSessions.activeHostSession(),()->1000L);
  var field=CoopNetPump.class.getDeclaredField("interactionGate");field.setAccessible(true);var gate=(CoopInteractionGate)field.get(pump);
  gate.arbitrate("market-a","B","A");gate.arbitrate("market-b","C","B");
  var method=CoopNetPump.class.getDeclaredMethod("releasePeerInteractions",String.class);method.setAccessible(true);
  method.invoke(pump,"B");method.invoke(pump,"B");
  assertNull(gate.holderOf("market-a"));assertEquals("C",gate.holderOf("market-b"));assertEquals(1,net.sent.size());
  assertEquals("B",CoopMessages.payload(net.sent.get(0)).requiredString("playerId"));
 }
}
