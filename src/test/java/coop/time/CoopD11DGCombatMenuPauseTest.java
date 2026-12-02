package coop.time;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DGCombatMenuPauseTest {
 @TestFactory Stream<DynamicTest> expiredCombatNoticeDoesNotResurrectPreBattleOrEscPause(){return IntStream.range(1,8).mapToObj(mask->DynamicTest.dynamicTest("combatMask="+mask,()->{
  var p=new CoopSharedPauseCoordinator();var fighting=new HashSet<String>();for(int i=0;i<3;i++)if((mask&(1<<i))!=0){String id="ABC".substring(i,i+1);fighting.add(id);p.applyGuestScreenPauseIntent(id,true,1);p.applyGuestKeyPauseIntent(id,true,2);}
  p.setGuestsInCombat(fighting);assertFalse(p.effectivePaused());for(String id:fighting){p.applyGuestScreenPauseIntent(id,true,3);p.applyGuestKeyPauseIntent(id,true,4);}
  p.setGuestsInCombat(Set.of());assertFalse(p.effectivePaused(),"silence expiry must not revive combat UI intent");
  for(String id:fighting){assertFalse(p.applyGuestScreenPauseIntent(id,true,3));assertFalse(p.effectivePaused());assertTrue(p.applyGuestScreenPauseIntent(id,true,5));assertTrue(p.effectivePaused());p.applyGuestScreenPauseIntent(id,false,6);}
  p.setHostPauseIntent(true);assertTrue(p.effectivePaused());p.setHostPauseIntent(false);p.setReconnectHold(true);assertTrue(p.effectivePaused());
 }));}
}
