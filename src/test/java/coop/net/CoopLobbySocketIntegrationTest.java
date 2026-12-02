package coop.net;

import com.fs.starfarer.api.Global;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.CoopSeedSync;
import coop.session.CoopSessionState;
import coop.time.CoopTimeLock;
import org.junit.jupiter.api.*;
import java.net.*;
import java.nio.channels.ServerSocketChannel;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises the actual pump plus sockets, including the production capacity on guest machines. */
class CoopLobbySocketIntegrationTest {
 @BeforeEach void setup(){Global.setSettings(coop.testing.ApiProxies.whiteSettings());Global.setSector(null);}
 @AfterEach void cleanup(){Global.setSector(null);coop.ui.CoopSessionIntelFeed.uninstall();}
 @Test void singleGuestWithProductionCapacityKeepsExactlyOneConnection() throws Exception {runLobby(false,false);}
 @Test void sequentialGuestsDoNotReplaceThePrimaryConnection() throws Exception {runLobby(true,false);}
 @Test void wrongPasswordRejectsOnlyItsOwnSocket() throws Exception {
  int port;try(var reserve=ServerSocketChannel.open()){reserve.bind(new InetSocketAddress("127.0.0.1",0));port=((InetSocketAddress)reserve.getLocalAddress()).getPort();}
  var services=new ArrayList<CoopNetService>();var pumps=new ArrayList<CoopNetPump>();var states=new ArrayList<CoopSessionState>();
  try {
   add(true,true,services,pumps,states);services.get(0).startHost(port);
   add(false,true,services,pumps,states);services.get(1).connect("127.0.0.1",port);awaitLocked(1,pumps,states);
   String session=states.get(0).sessionId();
   add(false,true,services,pumps,states);pumps.get(2).setLobbyPasswordForTest("wrong");services.get(2).connect("127.0.0.1",port);
   long until=System.nanoTime()+3_000_000_000L;
   while(System.nanoTime()<until){tick(pumps);Thread.sleep(2);}
   assertEquals(session,states.get(0).sessionId());assertEquals(1,states.get(0).peerRegistry().size());
   assertTrue(services.get(0).isPeerConnected(states.get(1).localPlayerId()));assertTrue(services.get(1).isConnected());
   assertTrue(states.get(0).peerRegistry().find(states.get(1).localPlayerId()).orElseThrow().seedLocked());
   assertEquals(1,services.get(1).connectionGeneration());
  }finally{services.forEach(CoopNetService::shutdown);}
 }
 @Test void simultaneousPasswordProofsDoNotOverwriteEachOther() throws Exception {runLobby(true,true);}
 private void runLobby(boolean three,boolean password) throws Exception {
  int port;try(var reserve=ServerSocketChannel.open()){reserve.bind(new InetSocketAddress("127.0.0.1",0));port=((InetSocketAddress)reserve.getLocalAddress()).getPort();}
  var services=new ArrayList<CoopNetService>();var pumps=new ArrayList<CoopNetPump>();var states=new ArrayList<CoopSessionState>();
  try {
   add(true,password,services,pumps,states);services.get(0).startHost(port);
   int count=three?3:1;
   for(int i=0;i<count;i++){
    add(false,password,services,pumps,states);services.get(i+1).connect("127.0.0.1",port);
    if(!password)awaitLocked(i+1,pumps,states);
   }
   awaitLocked(count,pumps,states);
   long[] generations=services.stream().mapToLong(CoopNetService::connectionGeneration).toArray();
   for(int i=0;i<150;i++){tick(pumps);Thread.sleep(2);}
   assertEquals(count,states.get(0).peerRegistry().size());
   assertEquals(0,services.get(0).outboundQueueDepth(),"no queues in empty future seats");
   for(var service:services)assertEquals(0,service.outboundQueueDepth());
   assertEquals(count,services.get(0).connectionGeneration());
   for(int i=1;i<services.size();i++){
    assertEquals(1L,services.get(i).connectionGeneration(),"one host socket per guest");
    assertTrue(services.get(i).isConnected());
    assertEquals(states.get(0).sessionId(),states.get(i).sessionId());
    assertEquals(generations[i],services.get(i).connectionGeneration());
    assertTrue(states.get(0).peerRegistry().find(states.get(i).localPlayerId()).orElseThrow().seedLocked());
   }
   if(three){
    services.get(2).shutdown();
    for(int i=0;i<100;i++){pumps.get(0).advance(.016f);pumps.get(1).advance(.016f);pumps.get(3).advance(.016f);Thread.sleep(2);}
    assertTrue(services.get(1).isConnected());assertTrue(services.get(3).isConnected());
    assertTrue(states.get(0).peerRegistry().find(states.get(1).localPlayerId()).orElseThrow().seedLocked());
    assertEquals(states.get(0).sessionId(),states.get(3).sessionId());
   }
  } finally {services.forEach(CoopNetService::shutdown);}
 }
 private static void add(boolean host,boolean password,List<CoopNetService> services,List<CoopNetPump> pumps,List<CoopSessionState> states){
  var state=new CoopSessionState();if(host)state.startHost("Host");else state.startGuest("Guest"+services.size());
  var service=new CoopNetService(3);service.setLocalSenderId(state.localPlayerId());
  var campaign=new AtomicReference<String>();
  var pump=new CoopNetPump(service,state,System::currentTimeMillis,
   ()->new CoopHandshakeManifest("0.98a-RC8","0.1.56","test",List.of()),()->false,
   ()->new CoopSeedSync.SeedData(123L,"coop-seed","fingerprint"),()->"fingerprint",()->"coop-seed",new CoopTimeLock(),
   campaign::get,campaign::set,()->true,()->"fingerprint",()->false);
  pump.setLobbyPasswordForTest(password?"test-room-password":"");services.add(service);pumps.add(pump);states.add(state);
 }
 private static void tick(List<CoopNetPump> pumps){for(var p:pumps)p.advance(0.016f);}
 private static void awaitLocked(int expected,List<CoopNetPump> pumps,List<CoopSessionState> states) throws Exception {
  long until=System.nanoTime()+8_000_000_000L;
  while(System.nanoTime()<until){tick(pumps);if(states.get(0).peerRegistry().size()==expected && states.get(0).peerRegistry().snapshot().stream().allMatch(p->p.seedLocked()))return;Thread.sleep(2);}
  fail("Lobby did not seed-lock all guests: "+states.get(0).peerRegistry().snapshot());
 }
}
