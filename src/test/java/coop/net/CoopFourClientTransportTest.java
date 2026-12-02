package coop.net;
import org.junit.jupiter.api.Test;
import java.nio.channels.ServerSocketChannel;
import java.net.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopFourClientTransportTest {
 @Test void threeGuestsHaveDistinctTcpAndUdpRoutesAndOneDisconnectDoesNotCloseOthers() throws Exception {
  int port;try(var reserve=ServerSocketChannel.open()){reserve.bind(new InetSocketAddress("127.0.0.1",0));port=((InetSocketAddress)reserve.getLocalAddress()).getPort();}
  var host=new CoopNetService(3);var guests=List.of(new CoopNetService(3),new CoopNetService(3),new CoopNetService(3));
  var received=new ArrayList<CoopMessages.Message>();var datagrams=new ArrayList<String>();
  try {
   host.setLocalSenderId("host");host.setExpectedSessionToken(CoopMessages.wireToken("s"));host.startHost(port);
   for(int i=0;i<3;i++){var guest=guests.get(i);guest.setLocalSenderId("guest-"+i);guest.setExpectedSessionToken(CoopMessages.wireToken("s"));guest.connect("127.0.0.1",port);}
   long until=System.nanoTime()+5_000_000_000L;
   while(System.nanoTime()<until && guests.stream().anyMatch(g->!g.isConnected())){pump(host,guests,received,datagrams);Thread.sleep(2);}
   assertTrue(guests.stream().allMatch(CoopNetService::isConnected));
   for(int i=0;i<3;i++)guests.get(i).send(CoopMessages.ping("s",10+i,100));
   until=System.nanoTime()+5_000_000_000L;
   while(System.nanoTime()<until && received.stream().filter(m->m.type()==CoopMessages.Type.PING).count()<3){pump(host,guests,received,datagrams);Thread.sleep(2);}
   assertEquals(Set.of("guest-0","guest-1","guest-2"),received.stream().filter(m->m.type()==CoopMessages.Type.PING).map(CoopMessages.Message::senderId).collect(java.util.stream.Collectors.toSet()));
   host.setExpectedSessionToken(CoopMessages.wireToken("s"));
   for(var guest:guests)guest.setExpectedSessionToken(CoopMessages.wireToken("s"));
   for(int i=0;i<3;i++)guests.get(i).sendDatagram(CoopMessages.datagram(CoopMessages.wireToken("s"),CoopMessages.wireToken("guest-"+i),CoopMessages.Type.COMBAT_INPUT,1,100,"pilot-"+i));
   until=System.nanoTime()+5_000_000_000L;
   while(System.nanoTime()<until && datagrams.size()<3){pump(host,guests,received,datagrams);Thread.sleep(2);}
   assertEquals(3,datagrams.size(),"guest capacity must not duplicate UDP traffic");
   for(var guest:guests){assertEquals(1,guest.connectionGeneration());assertEquals(0,guest.outboundQueueDepth());}
   for(int i=0;i<3;i++){final String expected="pilot-"+i;assertTrue(datagrams.stream().anyMatch(x->x.endsWith(expected)),expected);}
   assertFalse(host.sendToPeerIfConnected("unknown",CoopMessages.pong("s",1,100,10)));
   assertTrue(host.sendToPeerIfConnected("guest-2",CoopMessages.pong("s",2,100,10)));host.flushOutbound();
   guests.get(0).shutdown();for(int i=0;i<50;i++){pump(host,guests.subList(1,3),received,datagrams);Thread.sleep(2);}
   assertTrue(host.isConnected());assertTrue(guests.get(1).isConnected());assertTrue(guests.get(2).isConnected());
   assertTrue(host.sendToPeerIfConnected("guest-1",CoopMessages.pong("s",3,100,11)));
  }finally{for(var guest:guests)guest.shutdown();host.shutdown();}
 }
 static void pump(CoopNetService host,List<CoopNetService> guests,List<CoopMessages.Message> messages,List<String> datagrams){
  host.beginFrame();for(var guest:guests){guest.beginFrame();guest.flushOutbound();while(guest.pollInbound()!=null){}while(guest.pollDatagram()!=null){}}
  CoopMessages.Message message;while((message=host.pollInbound())!=null)messages.add(message);
  String datagram;while((datagram=host.pollDatagram())!=null)datagrams.add(datagram);host.flushOutbound();
 }
}
