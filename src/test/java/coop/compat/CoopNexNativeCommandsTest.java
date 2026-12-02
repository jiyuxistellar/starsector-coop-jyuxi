package coop.compat;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopNexNativeCommandsTest {
 static Class<?> load(String name)throws Exception{return Class.forName(name,false,CoopNexNativeCommandsTest.class.getClassLoader());}
 public static class Unit{int calls;public void cancelMove(){calls++;}public void setDestination(Object target){calls++;}}
 @Test void dispatchIsLocalAndMissingMethodDoesNotMutate()throws Exception{Unit u=new Unit();CoopNexNativeCommands.invoke(u,"cancelMove");assertEquals(1,u.calls);assertThrows(NoSuchMethodException.class,()->CoopNexNativeCommands.invoke(u,"unlisted"));assertEquals(1,u.calls);}
 @Test void staleOfferNeverMutates()throws Exception{var nativeCommands=new CoopNexNativeCommands(()->null,new HashMap<>());assertThrows(CoopNexCommandLedger.PreconditionFailed.class,()->nativeCommands.execute(CoopNexCommandLedgerTest.offer("missing")));}
 @Test void suppliedNexExposesExactNativeMutationSignatures()throws Exception{
  Class<?> unit=load("exerelin.campaign.intel.groundbattle.GroundUnit"),industry=load("exerelin.campaign.intel.groundbattle.IndustryForBattle"),manager=load("exerelin.campaign.AllianceManager"),alliance=load("exerelin.campaign.alliances.Alliance");
  assertNotNull(unit.getMethod("setDestination",industry));assertNotNull(unit.getMethod("cancelMove"));assertNotNull(unit.getMethod("orderWithdrawal"));assertNotNull(unit.getMethod("deploy",industry,com.fs.starfarer.api.campaign.InteractionDialogAPI.class));
  assertNotNull(manager.getMethod("createAlliance",String.class,String.class));assertNotNull(manager.getMethod("joinAllianceStatic",String.class,alliance));assertNotNull(manager.getMethod("leaveAlliance",String.class,alliance));
  assertNotNull(load("exerelin.campaign.alliances.AllianceVoter").getMethod("allianceVote",String.class,String.class,boolean.class));
  assertNotNull(load("exerelin.campaign.intel.agents.CovertActionIntel").getMethod("abort"));assertNotNull(load("exerelin.campaign.intel.fleets.OffensiveFleetIntel").getMethod("abortStrategicAction"));
 }
}
