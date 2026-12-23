package coop.net;
import com.fs.starfarer.api.campaign.*;
import coop.combat.*;
import coop.session.*;
import coop.testing.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
/** API simulation: real inbound battle presence + real interaction arbiter and input gate. */
class CoopD11DITradeDuringBattleTest {
 @TestFactory Collection<DynamicTest> eachRemoteCombatantCannotLockOtherPlayersShops(){
  var cases=new ArrayList<DynamicTest>();
  for(int count=2;count<=4;count++)for(int fighter=1;fighter<count;fighter++)for(int viewer=0;viewer<count;viewer++)if(fighter!=viewer){
   int n=count,f=fighter,v=viewer;cases.add(DynamicTest.dynamicTest(n+" players fighter="+f+" shopper="+v,()->run(n,f,v)));
  }return cases;
 }
 void run(int count,int fighter,int viewer)throws Exception{
  String[] ids={"host-player","guest-player","B","C"};String local=ids[viewer],remote=ids[fighter];
  var session=viewer==0?TestSessions.activeHostSession():TestSessions.activeGuestSession();
  if(viewer>1){session=new CoopSessionState(TestSessions.sequencedIds(local));session.startGuest(local);session.guestAcceptLobby("lobby-a",new CoopPlayerInfo(ids[0],"Host"));session.guestAcceptHandshake("session-a");session.recordSeedLock(123,"seed-a","fingerprint-a");}
  for(int i=1;i<count;i++)if(i!=viewer){var registry=session.peerRegistry();registry.register(new CoopPlayerInfo(ids[i],ids[i]));registry.markHandshakeValidated(ids[i],"session-a");registry.recordSeedLock(ids[i],123,"seed-a","fingerprint-a");}
  var net=new RecordingNetService(viewer==0?CoopConnectionRole.HOST:CoopConnectionRole.GUEST);net.connectedPeerIds.add(remote);var pump=new CoopNetPump(net,session,()->1000L);
  var field=CoopNetPump.class.getDeclaredField("battleBridge");field.setAccessible(true);var bridge=(CoopBattleBridge)field.get(pump);
  var gate=CoopD11CPInteractionNameTest.gate(pump);gate.arbitrate("enemy-fleet",remote,"enemy");
  var blocked=new AtomicInteger();var ui=api(CampaignUIAPI.class,(m,a)->{if(m.equals("setDisallowPlayerInteractionsForOneFrame"))blocked.incrementAndGet();return null;});
  var sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null);
  CoopD11CPInteractionNameTest.call(pump,"applyLocalBlocking",new Class[]{SectorAPI.class},sector);assertEquals(1,blocked.get());
  // Guests receive host-relayed presence; its authenticated producer remains the combatant.
  String battle=CoopBattleIdentity.createId("session-a",remote,10);
  bridge.handle(CoopMessages.battleBegin("session-a",10,1000,battle,remote,"Corvus","enemy","enemy-fleet",CoopMessages.BattleKind.PLAYER).withSenderId(remote));
  CoopD11CPInteractionNameTest.call(pump,"applyLocalBlocking",new Class[]{SectorAPI.class},sector);assertEquals(1,blocked.get(),"remote fight must not prohibit unrelated shop UI");
  assertFalse(gate.arbitrate("enemy-fleet",local,"enemy").accepted(),"battle target remains reserved");
  assertTrue(gate.arbitrate("other-market",local,"shop").accepted());assertFalse(gate.arbitrate("other-market",remote,"shop").accepted(),"same-market exclusivity retained");
  gate.arbitrate("another-dialog","unrelated-player","story");CoopD11CPInteractionNameTest.call(pump,"applyLocalBlocking",new Class[]{SectorAPI.class},sector);assertEquals(2,blocked.get(),"noncombat story claim must still block");
 }
}
