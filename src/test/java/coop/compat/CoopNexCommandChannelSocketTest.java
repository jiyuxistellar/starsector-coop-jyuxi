package coop.compat;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.*;
import coop.session.*;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.net.*;
import java.nio.channels.ServerSocketChannel;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.compat.CoopNexCommandLedger.*;
class CoopNexCommandChannelSocketTest {
 static SectorAPI sector(Map<String,Object> data){return (SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPersistentData")?data:m.getReturnType()==boolean.class?false:null);}
 static class Native extends CoopNexNativeCommands {
  final Offer offer=CoopNexCommandLedgerTest.offer("unit");final AtomicInteger calls;
  Native(SectorAPI s,Map<String,Object>d,AtomicInteger n){super(()->s,d);calls=n;}
  public List<Offer> catalogue(){return List.of(offer);}
  public String execute(Offer o){calls.incrementAndGet();return "done";}
 }
 @Test void threeGuestRequestsUseRealTcpAndOnlyOwnerReceivesSavedResult()throws Exception {
  int port;try(var reserve=ServerSocketChannel.open()){reserve.bind(new InetSocketAddress("127.0.0.1",0));port=((InetSocketAddress)reserve.getLocalAddress()).getPort();}
  var services=new ArrayList<CoopNetService>();var states=new ArrayList<CoopSessionState>();var channels=new ArrayList<CoopNexCommandChannel>();var calls=new AtomicInteger();var now=new AtomicLong(10_000);
  try{
   CoopSessionState host=new CoopSessionState();host.startHost("host");host.adoptLocalPlayerId("host");states.add(host);
   services.add(new CoopNetService(3));services.get(0).setLocalSenderId("host");services.get(0).startHost(port);
   for(int i=1;i<=3;i++){
    var state=new CoopSessionState();state.startGuest("guest"+i);state.adoptLocalPlayerId("guest"+i);
    host.hostAcceptGuest(state.localPlayerInfo(),3);String session=host.hostAcceptHandshakeForPeer(state.localPlayerId());host.recordHostSeedLockOfferForPeer(state.localPlayerId(),1,"seed","fp");host.confirmPeerSeedLock(state.localPlayerId());
    state.guestAcceptLobby(host.provisionalLobbyId(),host.localPlayerInfo());state.guestAcceptHandshake(session,host.peerRegistry().peerSessionId(state.localPlayerId()));state.recordSeedLock(1,"seed","fp");states.add(state);
    var service=new CoopNetService(3);service.setLocalSenderId(state.localPlayerId());service.connect("127.0.0.1",port);services.add(service);
   }
   for(int i=0;i<4;i++){Map<String,Object> data=new HashMap<>();data.put(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign");if(i==0){var journal=new CoopNexEventJournal(data,true);for(int e=0;e<31;e++)journal.append("GROUND","battle-"+e,"地面战","VICTORY");}var s=sector(data);channels.add(new CoopNexCommandChannel(services.get(i),states.get(i),now::get,()->true,()->s,()->true,(x,d)->new Native(x,d,calls)));services.get(i).setExpectedSessionToken(CoopMessages.wireToken(host.sessionId()));}
   waitFor(()->services.subList(1,4).stream().allMatch(CoopNetService::isConnected),services,channels,now);
   for(int i=1;i<4;i++)services.get(i).send(CoopMessages.ping(host.sessionId(),services.get(i).nextSeq(),now.get()));
   waitFor(()->List.of("guest1","guest2","guest3").stream().allMatch(services.get(0)::isPeerConnected),services,channels,now);
   for(String id:List.of("guest1","guest2","guest3"))services.get(0).markPeerProven(id);
   waitFor(()->channels.subList(1,4).stream().allMatch(c->!c.offers().isEmpty()),services,channels,now);
   for(int i=1;i<4;i++)services.get(i).markPeerProven("host");
   waitFor(()->channels.subList(1,4).stream().allMatch(c->c.events().size()==31),services,channels,now);
   for(int i=1;i<4;i++)assertEquals(channels.get(0).events(),channels.get(i).events());
   for(int i=1;i<4;i++)channels.get(i).request(channels.get(i).offers().get(0).id());
   waitFor(()->channels.get(0).receipts().size()==3,services,channels,now);
   var rows=List.copyOf(channels.get(0).receipts());for(Receipt row:rows)channels.get(0).decide(row.owner(),row.id(),true);
   waitFor(()->channels.subList(1,4).stream().allMatch(c->c.receipts().size()==1&&c.receipts().get(0).status()==Status.APPLIED),services,channels,now);
   assertEquals(3,calls.get());for(int i=1;i<4;i++)assertEquals(states.get(i).localPlayerId(),channels.get(i).receipts().get(0).owner());
   Receipt row=rows.get(0);String lease=host.sessionId()+":"+host.peerRegistry().peerSessionId(row.owner());
   var bad=CoopMessages.nexCommand(host.sessionId(),999_998,now.get(),"REQUEST",json(Map.of("lease","wrong","id","bad","offer",row.offer().id()))).withSenderId(row.owner());channels.get(0).handle(bad);assertEquals(3,channels.get(0).receipts().size());
   channels.get(0).handle(CoopMessages.nexCommand(host.sessionId(),999_999,now.get(),"REQUEST",json(Map.of("lease",lease,"id",row.id(),"offer",row.offer().id()))).withSenderId(row.owner()));assertEquals(3,calls.get());
   var olderSave=new HashMap<String,Object>();olderSave.put(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign");var reloaded=sector(olderSave);channels.set(1,new CoopNexCommandChannel(services.get(1),states.get(1),now::get,()->true,()->reloaded,()->true,(x,d)->new Native(x,d,calls)));
   waitFor(()->channels.get(1).events().size()==31,services,channels,now);assertEquals(3,calls.get());
   services.get(2).shutdown();for(int i=0;i<20;i++)pump(services,channels,now);assertTrue(services.get(1).isConnected());assertTrue(services.get(3).isConnected());
  }finally{for(var s:services)s.shutdown();}
 }
 interface Check {boolean ok();}
 static void waitFor(Check check,List<CoopNetService>s,List<CoopNexCommandChannel>c,AtomicLong now)throws Exception{long end=System.nanoTime()+8_000_000_000L;while(!check.ok()&&System.nanoTime()<end){pump(s,c,now);Thread.sleep(2);}assertTrue(check.ok(),()->"channel diagnostics: "+c.stream().map(x->x.problem()+" offers="+x.offers().size()+" receipts="+x.receipts().size()).toList());}
 static void pump(List<CoopNetService>s,List<CoopNexCommandChannel>c,AtomicLong now){now.addAndGet(100);for(int i=0;i<s.size();i++){s.get(i).beginFrame();CoopMessages.Message m;while((m=s.get(i).pollInbound())!=null)c.get(i).handle(m);c.get(i).tick();s.get(i).flushOutbound();}}
}
