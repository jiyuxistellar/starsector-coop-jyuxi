package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import coop.net.*;
import coop.session.*;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
class CoopD11AJFirstPacketRegressionTest {
 static Object get(Object o,String n)throws Exception{var f=o.getClass().getDeclaredField(n);f.setAccessible(true);return f.get(o);}
 static void set(Object o,String n,Object v)throws Exception{var f=o.getClass().getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
 static class Net extends CoopNetService{List<String> packets=new ArrayList<>();public CoopConnectionRole role(){return CoopConnectionRole.GUEST;}public boolean isConnected(){return true;}public void sendDatagram(String s){packets.add(s);}public void send(CoopMessages.Message m){}public void flushOutbound(){}}
 static class Rig{Net net=new Net();CoopSessionState s=new CoopSessionState();CoopBattleBridge bridge;CoopBattleTransition transition;
  Rig()throws Exception{s.startGuest("G");s.guestAcceptLobby("lobby",new CoopPlayerInfo("host","H"));s.guestAcceptHandshake("session","lease");s.recordSeedLock(1,"s","fp");bridge=new CoopBattleBridge(net,s,()->100L,new CoopSharedPauseCoordinator());String id=CoopBattleIdentity.createId("session","host",1);transition=new CoopBattleTransition("session","st1."+id,id,"host",s.localPlayerId(),1);transition.apply(CoopBattleTransition.Action.OFFER,"host","",1);transition.apply(CoopBattleTransition.Action.ACCEPT,s.localPlayerId(),"",1);transition.apply(CoopBattleTransition.Action.START,"host","",1);transition.apply(CoopBattleTransition.Action.SCENE_READY,s.localPlayerId(),"",1);transition.apply(CoopBattleTransition.Action.COMMIT,"host","",1);set(bridge,"sharedBattleTransition",transition);set(bridge,"localBattleActive",true);set(bridge,"sawCombatFrame",true);set(bridge,"localBattleSharesTransition",true);}
 }
 static InputEventAPI moveAndFire(){return api(InputEventAPI.class,(m,a)->m.equals("isControlDownEvent")?(Set.of("SHIP_ACCELERATE","SHIP_FIRE").contains(a[0])):m.equals("isLMBDownEvent")?Boolean.TRUE:(Object)null);}
 @Test void firstBoundShipDoesNotEraseCapturedMovementOrFire()throws Exception{var r=new Rig();var ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getFleetMemberId"->"m1";case "getWeaponGroupsCopy"->List.of();default->null;});try(var deployment=new CoopD11CJReservedFlagshipTest.NativePilot(ship,false)){var engine=deployment.engine;CoopCombatPause280Test.resumed(r.bridge);var oldEngine=Global.getCombatEngine();try{Global.setCombatEngine(engine);r.bridge.captureCombatInputEvents(List.of(moveAndFire()));}finally{Global.setCombatEngine(oldEngine);}var send=CoopBattleBridge.class.getDeclaredMethod("sendLocalCombatInput",CombatEngineAPI.class,long.class,String.class);send.setAccessible(true);send.invoke(r.bridge,engine,100L,r.transition.battleId());assertEquals(1,r.net.packets.size());var input=CoopCombatInputCommand.decodeBody(CoopMessages.parseDatagram(r.net.packets.get(0)).sections().get(0).body());assertEquals(1f,input.throttle());assertEquals(1L,input.weaponGroupMask());}}
}
