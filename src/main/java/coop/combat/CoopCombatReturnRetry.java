package coop.combat;
import coop.net.CoopMessages.BattleTransitionAction;
import java.util.EnumMap;
/** Bounded idempotent return replay using existing authenticated control messages, never rewards. */
final class CoopCombatReturnRetry {
 private static final class Slot {long next;int retries;Slot(long now){next=now+1000;}}
 private String transition="";
 private final EnumMap<BattleTransitionAction,Slot> slots=new EnumMap<>(BattleTransitionAction.class);
 void sent(String id,BattleTransitionAction action,long now){
  if(action!=BattleTransitionAction.RETURN_BEGIN&&action!=BattleTransitionAction.RETURN_READY&&action!=BattleTransitionAction.RETURN_COMMIT)return;
  if(!transition.equals(id)){transition=id;slots.clear();}
  slots.computeIfAbsent(action,a->new Slot(now));
 }
 boolean due(String id,BattleTransitionAction action,long now){
  if(!transition.equals(id))return false;
  var slot=slots.get(action);int cap=action==BattleTransitionAction.RETURN_COMMIT?5:30;
  if(slot==null||now<slot.next||slot.retries>=cap)return false;
  slot.retries++;slot.next=now+1000;return true;
 }
}
