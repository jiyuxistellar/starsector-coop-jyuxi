package coop.compat;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.Status;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.rewards.CoopSharedRewardService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BIRecoveryScopeTest {
 @Test void nativeCallbackSeesRegisteredAllyAsOwnAndFlagIsRestoredEvenOnFailure()throws Exception{
  CoopD11BDRecoveryTest.initialize();try(var w=new CoopD11BDRecoveryTest.World()){
   boolean[] ally={true};var original=w.ship("guest-loss",false,false);
   var member=(FleetMemberAPI)java.lang.reflect.Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),new Class[]{FleetMemberAPI.class},(p,m,a)->switch(m.getName()){case "isAlly"->ally[0];case "setAlly"->{ally[0]=(boolean)a[0];yield null;}default->m.invoke(original,a);});
   w.side.addOwn(member,Status.DISABLED);w.rewards.setRecoveryOwner(m->m==member?new CoopSharedRewardService.RecoveryOwner("g","original"):null);
   CoopGuestShipRecoveryScope.run(w.menu,w.rewards,w.players(),OptionId.RECOVERY_SELECT,()->assertFalse(member.isAlly()));assertTrue(member.isAlly());
   assertThrows(IllegalStateException.class,()->CoopGuestShipRecoveryScope.run(w.menu,w.rewards,w.players(),null,()->{assertFalse(member.isAlly());throw new IllegalStateException("native failure");}));assertTrue(member.isAlly());
  }
 }
 @Test void unknownOrNonparticipantNpcAllyIsUntouched()throws Exception{
  CoopD11BDRecoveryTest.initialize();try(var w=new CoopD11BDRecoveryTest.World()){
   var original=w.ship("npc",false,false);
   var member=(FleetMemberAPI)java.lang.reflect.Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),new Class[]{FleetMemberAPI.class},(p,m,a)->switch(m.getName()){case "isAlly"->true;case "setAlly"->throw new AssertionError("NPC touched");default->m.invoke(original,a);});
   w.side.addOwn(member,Status.DISABLED);w.rewards.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner("outside","original"));CoopGuestShipRecoveryScope.run(w.menu,w.rewards,w.players(),OptionId.RECOVERY_SELECT,()->assertTrue(member.isAlly()));
   w.rewards.setRecoveryOwner(m->null);CoopGuestShipRecoveryScope.run(w.menu,w.rewards,w.players(),OptionId.RECOVERY_SELECT,()->assertTrue(member.isAlly()));
  }
 }
}
