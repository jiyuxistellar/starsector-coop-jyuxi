package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import coop.net.*;
import coop.session.*;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
class CoopD11AIReturnJournalRegressionTest {
 static class Net extends CoopNetService{List<CoopMessages.Message> sent=new ArrayList<>();public CoopConnectionRole role(){return CoopConnectionRole.HOST;}public boolean isConnected(){return true;}public boolean isPeerConnected(String id){return "guest".equals(id);}
  public boolean sendToPeerIfConnected(String id,CoopMessages.Message m){if(!isPeerConnected(id))return false;sent.add(m);return true;}
  public void send(CoopMessages.Message m){sent.add(m);}public void flushOutbound(){}}
 static void set(Object o,String n,Object v)throws Exception{var f=o.getClass().getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
 static Object get(Object o,String n)throws Exception{var f=o.getClass().getDeclaredField(n);f.setAccessible(true);return f.get(o);}
 static class Rig{
  Net net=new Net();CoopSessionState s=new CoopSessionState();CoopBattleBridge bridge;CoopBattleTransition model;CoopCombatParticipantJournal journal;String id;
  Rig()throws Exception{s.startHost("H");s.hostAcceptGuest(new CoopPlayerInfo("guest","G"));s.hostAcceptHandshake();s.recordSeedLock(1,"s","fp");s.peerRegistry().recordSeedLock("guest",1,"s","fp");bridge=new CoopBattleBridge(net,s,()->10L,new CoopSharedPauseCoordinator());id=CoopBattleIdentity.createId(s.sessionId(),s.localPlayerId(),1);model=new CoopBattleTransition(s.sessionId(),"st1."+id,id,s.localPlayerId(),"guest",1);model.apply(CoopBattleTransition.Action.OFFER,s.localPlayerId(),"",1);model.apply(CoopBattleTransition.Action.ACCEPT,"guest","",1);model.apply(CoopBattleTransition.Action.START,s.localPlayerId(),"",1);model.apply(CoopBattleTransition.Action.SCENE_READY,"guest","",1);model.apply(CoopBattleTransition.Action.COMMIT,s.localPlayerId(),"",1);set(bridge,"sharedBattleTransition",model);set(bridge,"localBattleActive",true);set(bridge,"sawCombatFrame",true);set(bridge,"localBattleSharesTransition",true);set(bridge,"localBattleId",id);set(bridge,"combatAuthorityCaptureBattleId",id);journal=(CoopCombatParticipantJournal)get(bridge,"participantJournal");var ship=api(ShipAPI.class,(m,a)->switch(m){case "getHitpoints"->40f;case "getMaxHitpoints"->100f;case "getCurrentCR"->.5f;default->null;});journal.observe(List.of(ship),x->new CoopBattleEntityId("guest","member").wireKey());}
 }
 @Test void returnFrameMustNotEraseFinalParticipantJournal()throws Exception{var r=new Rig();r.model.apply(CoopBattleTransition.Action.RETURN_BEGIN,r.s.localPlayerId(),"WIN",2);var m=CoopBattleBridge.class.getDeclaredMethod("driveCombatPilotInput",CombatEngineAPI.class,long.class);m.setAccessible(true);m.invoke(r.bridge,api(CombatEngineAPI.class,(n,a)->null),3L);assertEquals(1,r.journal.finish().size());}
 @Test void nativeEndMustSendReturnBeginBeforeFinalLossJournal()throws Exception{var old=Global.getSettings();try{Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getCurrentState")?GameState.CAMPAIGN:null));var r=new Rig();var m=CoopBattleBridge.class.getDeclaredMethod("endLocalBattle",String.class);m.setAccessible(true);m.invoke(r.bridge,"WIN");int begin=-1,loss=-1;for(int i=0;i<r.net.sent.size();i++){var message=r.net.sent.get(i);if(message.type()==CoopMessages.Type.BATTLE_TRANSITION&&CoopMessages.parseBattleTransition(message).action()==CoopMessages.BattleTransitionAction.RETURN_BEGIN)begin=i;if(message.type()==CoopMessages.Type.ALLY_BATTLE_RESULT)loss=i;}assertTrue(begin>=0&&loss>begin,"loss journal must follow RETURN_BEGIN");}finally{Global.setSettings(old);}}
}
