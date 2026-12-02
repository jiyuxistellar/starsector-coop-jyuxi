package coop.combat;
import coop.net.CoopMessages.BattleTransitionAction;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CFReturnRetryTest {
 @Test void allReturnLegsAreRateLimitedAndBounded(){
  for(var action:new BattleTransitionAction[]{BattleTransitionAction.RETURN_BEGIN,BattleTransitionAction.RETURN_READY,BattleTransitionAction.RETURN_COMMIT}){
   var retry=new CoopCombatReturnRetry();assertFalse(retry.due("battle",action,10000));retry.sent("battle",action,10000);
   assertFalse(retry.due("battle",action,10999));int count=0;
   for(long t=11000;t<100000;t+=1000)if(retry.due("battle",action,t)){count++;retry.sent("battle",action,t);assertFalse(retry.due("battle",action,t));}
   assertEquals(action==BattleTransitionAction.RETURN_COMMIT?5:30,count);
  }
 }
 @Test void newTransitionAndBackwardClockCannotReplayAnOldReturn(){
  var r=new CoopCombatReturnRetry();r.sent("old",BattleTransitionAction.RETURN_BEGIN,10000);
  assertFalse(r.due("old",BattleTransitionAction.RETURN_BEGIN,9000));r.sent("new",BattleTransitionAction.RETURN_BEGIN,11000);
  assertFalse(r.due("old",BattleTransitionAction.RETURN_BEGIN,20000));assertTrue(r.due("new",BattleTransitionAction.RETURN_BEGIN,12000));
 }
}
