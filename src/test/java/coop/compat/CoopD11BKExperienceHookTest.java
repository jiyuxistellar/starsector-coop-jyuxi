package coop.compat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import org.json.JSONObject;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BKExperienceHookTest {
 @BeforeAll static void initialize()throws Exception{CoopD11BDRecoveryTest.initialize();}
 @Test void nativeEncounterCallbackIsObservedAndPursuitGainAddsOnlyTheNewDelta()throws Exception{
  try(var w=new CoopD11BDRecoveryTest.World()){
   long[] xp={10000};var stats=api(MutableCharacterStatsAPI.class,(m,a)->m.equals("getXP")?xp[0]:null);
   Global.setSector((SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPlayerStats")?stats:m.invoke(wSector(w),a)));
   var dialog=api(InteractionDialogAPI.class,(m,a)->null);
   CoopNativeRewardHooks.run(w.menu,dialog,w.rewards,w.players(),OptionId.LET_THEM_GO,"",()->xp[0]+=750);
   assertEquals(10750,xp[0]);assertEquals(750,amount(w));
   CoopNativeRewardHooks.run(w.menu,dialog,w.rewards,w.players(),OptionId.CONTINUE,"",()->{});assertEquals(750,amount(w));
   CoopNativeRewardHooks.run(w.menu,dialog,w.rewards,w.players(),OptionId.LET_THEM_GO,"",()->xp[0]+=250);assertEquals(1000,amount(w));assertEquals(11000,xp[0]);
  }
 }
 private static final java.util.Map<CoopD11BDRecoveryTest.World,SectorAPI> sectors=new IdentityHashMap<>();
 private static SectorAPI wSector(CoopD11BDRecoveryTest.World w){return sectors.computeIfAbsent(w,key->api(SectorAPI.class,(m,a)->switch(m){case "getPersistentData"->w.saved;case "getPlayerFleet"->w.player;default->null;}));}
 private static long amount(CoopD11BDRecoveryTest.World w)throws Exception{var journal=(Map<?,?>)w.saved.get("coop.sharedBattleXp.v1");assertNotNull(journal);assertEquals(1,journal.size());return Long.parseLong(new JSONObject((String)journal.values().iterator().next()).getString("amount"));}
 @Test void unrelatedCallbackWithoutABattleCannotMintSharedExperience(){try(var w=new CoopD11BDRecoveryTest.World()){
  long[] xp={0};w.context.setBattle(null);var stats=api(MutableCharacterStatsAPI.class,(m,a)->m.equals("getXP")?xp[0]:null);
  Global.setSector((SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPlayerStats")?stats:m.invoke(wSector(w),a)));
  CoopNativeRewardHooks.run(w.menu,api(InteractionDialogAPI.class,(m,a)->null),w.rewards,w.players(),OptionId.CONTINUE,"",()->xp[0]+=500);assertFalse(w.saved.containsKey("coop.sharedBattleXp.v1"));
 }}
}
