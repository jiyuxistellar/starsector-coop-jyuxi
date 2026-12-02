package coop.campaign;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import coop.session.*;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import java.lang.reflect.Proxy;
import java.util.function.BiFunction;
import static coop.testing.ProxyDefaults.defaultValue;
import static org.junit.jupiter.api.Assertions.*;
/** Three/four independent API worlds and real replication handlers, no sockets or Windows engine. */
class CoopD11CWSharedReputationTest {
 @SuppressWarnings("unchecked") static <T>T api(Class<T> type,BiFunction<String,Object[],Object> call){
  return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(o,m,a)->{
   if(m.getDeclaringClass()==Object.class)return switch(m.getName()){case "hashCode"->System.identityHashCode(o);case "equals"->o==a[0];default->type.getSimpleName();};
   Object value=call.apply(m.getName(),a==null?new Object[0]:a);return value!=null?value:defaultValue(m.getReturnType());
  });
 }
 final SectorAPI old=Global.getSector();
 @AfterEach void restore(){Global.setSector(old);}
 static class Member {
  final CoopSessionState session=new CoopSessionState();
  final Map<String,Float> relations=new HashMap<>();
  final RecordingNetService net;CoopCampaignReplicator rep;boolean failWrite;
  final FactionAPI player=api(FactionAPI.class,(m,a)->switch(m){
   case "getId"->"player";case "getRelationship"->relations.getOrDefault((String)a[0],0f);
   case "setRelationship"->{if(failWrite)throw new IllegalStateException("simulated native rejection");String id=(String)a[0];float prior=relations.getOrDefault(id,0f),value=(float)a[1];relations.put(id,value);this.rep.onPlayerReputationChange(id,value-prior);yield null;}
   default->null;
  });
  final SectorAPI sector=api(SectorAPI.class,(m,a)->switch(m){
   case "getPlayerFaction"->player;
   case "getAllFactions"->List.of(player,api(FactionAPI.class,(n,b)->n.equals("getId")?"hegemony":null),api(FactionAPI.class,(n,b)->n.equals("getId")?"pirates":null));
   default->null;
  });
  Member(boolean host){net=new RecordingNetService(host?CoopConnectionRole.HOST:CoopConnectionRole.GUEST);rep=new CoopCampaignReplicator(net,session,()->100000L);}
  void use(){Global.setSector(sector);}
  void change(String faction,float delta){use();relations.put(faction,Math.max(-1,Math.min(1,relations.getOrDefault(faction,0f)+delta)));rep.onPlayerReputationChange(faction,delta);}
 }
 static class Room {
  final Member host=new Member(true);final List<Member> guests=new ArrayList<>();
  Room(int size){host.session.startHost("H");for(int i=1;i<size;i++){
   var g=new Member(false);g.session.startGuest("G"+i);host.session.hostAcceptGuest(new CoopPlayerInfo(g.session.localPlayerId(),"G"+i),3);
   String sid=host.session.hostAcceptHandshakeForPeer(g.session.localPlayerId());var peer=host.session.peerRegistry();peer.recordSeedLock(g.session.localPlayerId(),123,"seed","fp");
   g.session.guestAcceptLobby(host.session.provisionalLobbyId(),new CoopPlayerInfo(host.session.localPlayerId(),"H"));
   g.session.guestAcceptHandshake(sid,peer.find(g.session.localPlayerId()).orElseThrow().peerSessionId());g.session.recordSeedLock(123,"seed","fp");guests.add(g);
  }host.session.recordSeedLock(123,"seed","fp");}
  List<CoopMessages.Message> drain(Member m){var out=List.copyOf(m.net.sent);m.net.sent.clear();return out;}
  void broadcast(){for(var message:drain(host))for(var g:guests){g.use();g.rep.handle(message.withSenderId(host.session.localPlayerId()));}}
  void submit(Member g){for(var m:drain(g)){host.use();host.rep.handle(m.withSenderId(g.session.localPlayerId()));}}
  void assertAll(String faction,float expected){assertEquals(expected,host.relations.getOrDefault(faction,0f),.0001f);for(var g:guests){assertEquals(expected,g.relations.getOrDefault(faction,0f),.0001f);assertTrue(g.net.sent.isEmpty(),"applying host result must not feed back another penalty");}}
 }
 @TestFactory Stream<DynamicTest> threeAndFourPlayersShareHostAndEveryGuestChanges(){return IntStream.of(3,4).mapToObj(size->DynamicTest.dynamicTest("room-"+size,()->{
  var room=new Room(size);room.host.change("hegemony",-.1f);room.broadcast();room.assertAll("hegemony",-.1f);
  float expected=-.1f;for(var g:room.guests){g.change("hegemony",-.05f);room.submit(g);room.broadcast();expected-=.05f;room.assertAll("hegemony",expected);}
  room.host.change("hegemony",.2f);room.broadcast();room.assertAll("hegemony",expected+.2f);
 }));}
 @TestFactory Stream<DynamicTest> concurrentGuestChangesAccumulateOnceWithoutTrustingGuestBaseline(){return IntStream.of(3,4).mapToObj(size->DynamicTest.dynamicTest("concurrent-"+size,()->{
  var r=new Room(size);for(var g:r.guests){g.relations.put("pirates",.8f);g.change("pirates",-.1f);}for(var g:r.guests)r.submit(g);r.broadcast();r.assertAll("pirates",-.1f*(size-1));
 }));}
 @Test void queuedOldSnapshotCannotUndoANewerResult(){var r=new Room(4);var g=r.guests.get(0);g.use();String s=r.host.session.sessionId();
  g.rep.handle(CoopMessages.repDelta(s,20,1,"FACTION","hegemony",-.2f,-.2f));
  g.rep.handle(CoopMessages.playerRepSnapshot(s,10,1,CoopRepDelta.encodeFactionStandings(Map.of("hegemony",0f,"pirates",.1f))));
  assertEquals(-.2f,g.relations.get("hegemony"),.0001f);assertEquals(.1f,g.relations.get("pirates"),.0001f);
 }
 @Test void queuedOldResultCannotUndoANewerSnapshot(){var r=new Room(3);var g=r.guests.get(0);g.use();String s=r.host.session.sessionId();
  g.rep.handle(CoopMessages.playerRepSnapshot(s,30,1,CoopRepDelta.encodeFactionStandings(Map.of("hegemony",-.4f))));
  g.rep.handle(CoopMessages.repDelta(s,20,1,"FACTION","hegemony",-.2f,-.2f));assertEquals(-.4f,g.relations.get("hegemony"),.0001f);
 }
 @Test void differentFactionsDoNotDiscardEachOthersMessages(){var r=new Room(3);var g=r.guests.get(0);g.use();String s=r.host.session.sessionId();
  g.rep.handle(CoopMessages.repDelta(s,20,1,"FACTION","hegemony",-.2f,-.2f));g.rep.handle(CoopMessages.repDelta(s,10,1,"FACTION","pirates",-.1f,-.1f));assertEquals(-.1f,g.relations.get("pirates"),.0001f);
 }
 @Test void rejectedNativeWriteDoesNotBroadcastFalseSuccess(){var r=new Room(4);r.host.failWrite=true;r.host.use();
  r.host.rep.handle(CoopMessages.guestRepDelta(r.host.session.sessionId(),1,1,"FACTION","hegemony",-.2f).withSenderId(r.guests.get(0).session.localPlayerId()));
  assertTrue(r.host.net.sent.isEmpty());assertEquals(0f,r.host.rep.repRelationship(CoopRepDelta.TargetType.FACTION,"hegemony"));
 }
 @Test void upperAndLowerStandingLimitsRemainShared(){var r=new Room(4);r.host.change("pirates",-.95f);r.broadcast();var g=r.guests.get(1);g.change("pirates",-.2f);r.submit(g);r.broadcast();r.assertAll("pirates",-1f);r.host.change("pirates",2f);r.broadcast();r.assertAll("pirates",1f);}
 @Test void newerSnapshotRepairsUnreportedLocalDrift(){var r=new Room(4);for(var g:r.guests)g.relations.put("hegemony",.9f);r.host.relations.put("hegemony",-.2f);r.host.use();r.host.rep.tickPlayerRepSync();r.broadcast();r.assertAll("hegemony",-.2f);}
}
