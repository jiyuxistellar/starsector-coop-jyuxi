package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import org.junit.jupiter.api.Test;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11BJSpectatorTest {
 @org.junit.jupiter.api.BeforeAll static void initialize()throws Exception{CoopD11BDRecoveryTest.initialize();}
 @Test void leavingUnjoinedNpcBattleMustNotRequireAPlayerSettlementSnapshot(){
  try(var w=new CoopD11BDRecoveryTest.World()){
  var battle=(BattleAPI)java.lang.reflect.Proxy.newProxyInstance(BattleAPI.class.getClassLoader(),new Class[]{BattleAPI.class},(p,m,a)->switch(m.getName()){
   case "hashCode"->System.identityHashCode(p);case "equals"->p==a[0];case "toString"->"npc-battle";default->m.getReturnType()==boolean.class?false:null;});
  var encounter=w.context;encounter.setBattle(battle);
  var menu=new FleetInteractionDialogPluginImpl(){@Override public Object getContext(){return encounter;}};
  assertTrue(CoopPursuitContextGuard.allow(menu,null,OptionId.LEAVE));
  assertTrue(CoopPursuitContextGuard.allow(menu,null,OptionId.CONTINUE_ONGOING_BATTLE));
  assertFalse(CoopPursuitContextGuard.allow(menu,null,OptionId.PURSUE));
  }
 }
}
