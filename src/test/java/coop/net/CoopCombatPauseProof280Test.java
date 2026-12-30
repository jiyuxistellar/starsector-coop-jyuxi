package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.combat.*;
import coop.session.*;
import coop.testing.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.LongSupplier;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import static coop.net.CoopCombatReconnectPriorityTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real TCP socket proofs composed with production Pump/Bridge/Coordinator dispatch. */
class CoopCombatPauseProof280Test {
 com.fs.starfarer.api.SettingsAPI previousSettings;SectorAPI previousSector;
 @BeforeEach void setup(){previousSettings=Global.getSettings();previousSector=Global.getSector();Global.setSettings(ApiProxies.whiteSettings());var saved=new HashMap<String,Object>();Global.setSector((SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPersistentData")?saved:ProxyDefaults.defaultValue(m.getReturnType())));}
 @AfterEach void cleanup(){Global.setSettings(previousSettings);Global.setSector(previousSector);coop.ui.CoopSessionIntelFeed.uninstall();coop.presence.CoopPresenceRegistry.clear();}
 static Object call(Object o,String name,Class<?>[] types,Object... args)throws Exception{var m=o.getClass().getDeclaredMethod(name,types);m.setAccessible(true);return m.invoke(o,args);}
 static CoopBattleBridge bridge(CoopNetPump p)throws Exception{return (CoopBattleBridge)field(p,"battleBridge");}
 static CoopMessages.Message control(String actor,String action,String battle,Map<String,Object> extra)throws Exception{var body=new JSONObject(extra).put("action",action).put("battle",battle);return new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,"session-a",99,1,body.toString(),actor);}
 static void active(CoopBattleBridge bridge,String authority,String player,String battle)throws Exception{
  var model=new CoopBattleTransition("session-a","st1."+battle,battle,authority,player,1);model.apply(CoopBattleTransition.Action.OFFER,authority,"",1);model.apply(CoopBattleTransition.Action.ACCEPT,player,"",1);model.apply(CoopBattleTransition.Action.START,authority,"",1);model.apply(CoopBattleTransition.Action.SCENE_READY,player,"",1);model.apply(CoopBattleTransition.Action.COMMIT,authority,"",1);set(bridge,"sharedBattleTransition",model);for(String f:List.of("localBattleActive","localBattleSharesTransition","sawCombatFrame"))set(bridge,f,true);
 }
 static void battleDispatch(CoopNetPump pump, CoopMessages.Message message, long generation) throws Exception {
  dispatch(pump, message, generation);
 }
 static CoopDelegatedBattleCoordinator coordinator(CoopBattleBridge b)throws Exception{return (CoopDelegatedBattleCoordinator)call(b,"delegation",new Class[]{});}
 @Test void guestRequiresCurrentProvenHostForDirectStateAndForwardedAuthorityState()throws Exception{
  try(var r=new CoopCombatReconnectPriorityTest.Rig(false)){
   r.service.setExpectedSessionToken(CoopMessages.wireToken("session-a"));long generation=r.service.peerConnectionGeneration(r.sender);assertTrue(r.service.isPeerConnectionProven(generation,r.sender));var b=bridge(r.pump);String battle=CoopBattleIdentity.createId("session-a",r.sender,1);active(b,r.sender,r.session.localPlayerId(),battle);
   var pause=CoopMessages.combatPause("session-a",1,1,battle,true,0,"source-epoch",r.session.localPlayerId(),r.session.peerSessionId()).withSenderId(r.sender);
   for(long bad:new long[]{0,generation+1}){battleDispatch(r.pump,pause,bad);assertNull(field(b,"pendingCombatPause"));}battleDispatch(r.pump,pause,generation);assertNotNull(field(b,"pendingCombatPause"),"current proven direct host reaches pause epoch staging");
   String authority="delegated-A",delegatedBattle=CoopBattleIdentity.createId("session-a",authority,2);active(b,authority,r.session.localPlayerId(),delegatedBattle);var co=coordinator(b);set(co,"local",new CoopDelegatedBattleCoordinator.Binding(delegatedBattle,authority,Set.of(authority,r.session.localPlayerId()),Map.of(authority,"lease-a",r.session.localPlayerId(),r.session.peerSessionId()),"npc","enemy","Corvus","permit"));set(b,"pendingCombatPause",null);
   var inner=CoopMessages.combatPause("session-a",2,1,delegatedBattle,true,0,"delegated-epoch",r.session.localPlayerId(),r.session.peerSessionId());var pausePayload=new JSONObject(inner.payloadJson()).put("authorityLease","lease-a");var forwarded=control(r.sender,"FORWARD",delegatedBattle,Map.of("actor",authority,"type","COMBAT_PAUSE","payload",pausePayload.toString()));
   battleDispatch(r.pump,forwarded,0);assertNull(field(b,"pendingCombatPause"));battleDispatch(r.pump,forwarded,generation);assertNotNull(field(b,"pendingCombatPause"),"only outer room-host socket needs direct proof; A travels inside verified FORWARD");
   set(b,"pendingCombatPause",null);r.dropAndReplace();r.resume();long replacement=r.service.peerConnectionGeneration(r.sender);assertNotEquals(generation,replacement);assertTrue(r.service.isPeerConnectionProven(replacement,r.sender));battleDispatch(r.pump,forwarded,generation);assertNull(field(b,"pendingCombatPause"),"old socket tail cannot change new connection pause");battleDispatch(r.pump,forwarded,replacement);
   assertNull(field(b,"pendingCombatPause"),"retired lease cannot stage a pause even on the replacement");
   assertNotEquals(pausePayload.getString("lease"),r.session.peerSessionId());
   var updated=pausePayload.put("lease",r.session.peerSessionId());
   var fresh=control(r.sender,"FORWARD",delegatedBattle,Map.of("actor",authority,"type","COMBAT_PAUSE","payload",updated.toString()));
   battleDispatch(r.pump,fresh,generation);assertNull(field(b,"pendingCombatPause"));
   battleDispatch(r.pump,fresh,replacement);assertNotNull(field(b,"pendingCombatPause"));
  }
 }
 @Test void guestSyncHelloRequiresCurrentSocketProofAndKeepsOrdinaryDecoderRecovery()throws Exception{
  try(var r=new CoopCombatReconnectPriorityTest.Rig(false)){
   r.service.setExpectedSessionToken(CoopMessages.wireToken("session-a"));long generation=r.service.peerConnectionGeneration(r.sender);var b=bridge(r.pump);String battle=CoopBattleIdentity.createId("session-a",r.sender,1);active(b,r.sender,r.session.localPlayerId(),battle);
   var hello=new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"session-a",1,1,new JSONObject().put("action","HELLO").put("battleId",battle).put("epoch","trusted-epoch").put("target",r.session.localPlayerId()).put("lease",r.session.peerSessionId()).put("version",1).put("tick",0).put("simulation",0).toString(),r.sender);
   battleDispatch(r.pump,hello,0);battleDispatch(r.pump,hello,generation+1);assertNull(field(b,"syncClient"));battleDispatch(r.pump,hello,generation);var client=field(b,"syncClient");assertNotNull(client);for(int i=0;i<100&&!field(client,"epoch").equals("trusted-epoch");i++){call(client,"poll",new Class[]{});Thread.sleep(1);}assertEquals("trusted-epoch",field(client,"epoch"));
   r.dropAndReplace();r.resume();var stale=new CoopMessages.Message(hello.type(),hello.sessionId(),2,2,new JSONObject(hello.payloadJson()).put("epoch","forged-epoch").toString(),hello.senderId());battleDispatch(r.pump,stale,generation);call(client,"poll",new Class[]{});assertEquals("trusted-epoch",field(client,"epoch"));
  }
 }
 @Test void hostRelaysOnlyCurrentProvenDelegatedAuthorityAndRejectsAnUnprovenSameNameSpare()throws Exception{
  try(var r=new CoopHalfOpenResumeTest.Room(2)){
   var b=bridge(r.pump);var hooks=new CoopDelegatedBattleCoordinator.Hooks(){public boolean busy(){return false;}public String authorize(String t,String a,Set<String> p,String id){return "permit";}public void solo(String t,String a,long seq){}public void activate(CoopDelegatedBattleCoordinator.Binding x){}public void control(CoopMessages.Message m){}public void settled(String p){}public void fault(String reason){}};
   var ctor=CoopDelegatedBattleCoordinator.class.getDeclaredConstructor(CoopMessageTransport.class,CoopSessionState.class,LongSupplier.class,CoopDelegatedBattleCoordinator.Hooks.class);ctor.setAccessible(true);var co=ctor.newInstance(r.host,r.session,(LongSupplier)r.now::get,hooks);set(b,"delegated",co);String authority=CoopHalfOpenResumeTest.PRIMARY,target="guest-two";assertEquals(true,call(co,"offer",new Class[]{String.class,String.class,long.class,String.class,String.class},"npc",authority,1L,"enemy","Corvus"));
   var rooms=(Map<?,?>)field(co,"rooms");String battle=(String)rooms.keySet().iterator().next();battleDispatch(r.pump,control(target,"DECISION",battle,Map.of("accept","1")),r.generation(target));var room=rooms.get(battle);assertNotNull(field(room,"binding"));var model=(CoopBattleTransition)field(room,"model");model.apply(CoopBattleTransition.Action.ACCEPT,target,"",r.now.get());model.apply(CoopBattleTransition.Action.START,authority,"",r.now.get());model.apply(CoopBattleTransition.Action.SCENE_READY,target,"",r.now.get());model.apply(CoopBattleTransition.Action.COMMIT,authority,"",r.now.get());r.step();r.receive(r.guests.get(target));
   var pause=CoopMessages.combatPause("session-a",500,1,battle,true,1,"real-source",target,r.lease(target)).withSenderId(authority);var hello=new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"session-a",501,1,new JSONObject().put("action","HELLO").put("battleId",battle).put("epoch","real-source").put("target",target).put("lease",r.lease(target)).put("version",1).put("tick",0).put("simulation",0).toString(),authority);long generation=r.generation(authority);assertTrue(r.host.isPeerConnectionProven(generation,authority));battleDispatch(r.pump,pause,generation);battleDispatch(r.pump,hello,generation);r.step();assertEquals(2,r.receive(r.guests.get(target)).stream().filter(m->m.type()==CoopMessages.Type.DELEGATED_BATTLE&&CoopMessages.payload(m).optionalString("type","").startsWith("COMBAT_")).count());
   var spare=r.candidate(authority);r.ping(spare);r.step();long spareGeneration=r.host.peerForTest(2).attachGeneration();assertTrue(spareGeneration>0);assertFalse(r.host.isPeerConnectionProven(spareGeneration,authority));assertEquals(generation,r.generation(authority));
   // This really arrives over the unproven spare socket with a fully correct session/payload.
   spare.send(pause);spare.send(hello);spare.beginFrame();spare.flushOutbound();r.step();assertTrue(r.receive(r.guests.get(target)).stream().noneMatch(m->m.type()==CoopMessages.Type.DELEGATED_BATTLE&&CoopMessages.payload(m).optionalString("type","").startsWith("COMBAT_")));
   battleDispatch(r.pump,pause,0);battleDispatch(r.pump,pause,spareGeneration);battleDispatch(r.pump,hello,0);battleDispatch(r.pump,hello,spareGeneration);r.step();assertTrue(r.receive(r.guests.get(target)).stream().noneMatch(m->m.type()==CoopMessages.Type.DELEGATED_BATTLE&&CoopMessages.payload(m).optionalString("type","").startsWith("COMBAT_")));
   r.now.addAndGet(CoopNetService.HALF_OPEN_REPLACE_MILLIS+1);r.ping(r.guests.get(target));r.request(spare,authority,r.lease(authority));r.await(()->r.generation(authority)!=generation&&r.host.isPeerConnectionProven(r.generation(authority),authority));r.receive(r.guests.get(target));r.now.addAndGet(1001);call(co,"tick",new Class[]{com.fs.starfarer.api.campaign.SectorAPI.class},(Object)null);r.step();r.receive(r.guests.get(target));
   battleDispatch(r.pump,pause,generation);battleDispatch(r.pump,hello,generation);r.step();assertTrue(r.receive(r.guests.get(target)).stream().noneMatch(m->m.type()==CoopMessages.Type.DELEGATED_BATTLE&&CoopMessages.payload(m).optionalString("type","").startsWith("COMBAT_")));assertEquals("",field(room,"fault"));
   assertTrue(((Set<?>)field(room,"available")).contains(authority),"delegated authority must be renewed");
   assertTrue(((Set<?>)field(room,"available")).contains(target),"replica disconnected");
   battleDispatch(r.pump,pause,r.generation(authority));battleDispatch(r.pump,hello,r.generation(authority));r.step();assertEquals(2,r.receive(r.guests.get(target)).stream().filter(m->m.type()==CoopMessages.Type.DELEGATED_BATTLE&&CoopMessages.payload(m).optionalString("type","").startsWith("COMBAT_")).count());
  }
 }
}
