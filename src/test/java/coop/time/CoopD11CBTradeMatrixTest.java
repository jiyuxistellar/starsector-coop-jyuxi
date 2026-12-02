package coop.time;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.testing.TestSessions.*;
import static org.junit.jupiter.api.Assertions.*;

/** API/input-phase simulations; these do not start four Windows game clients. */
class CoopD11CBTradeMatrixTest {
 @TestFactory Stream<DynamicTest> allFourRolesThreeTabsBothWorldStatesAndBothNativePhases(){
  var tests=new ArrayList<DynamicTest>();
  for(int role=0;role<4;role++)for(var tab:List.of(CoreUITabId.CARGO,CoreUITabId.FLEET,CoreUITabId.REFIT))
   for(boolean world:List.of(false,true))for(boolean nativePause:List.of(false,true)){
    int who=role;tests.add(DynamicTest.dynamicTest("role="+role+" tab="+tab+" worldPaused="+world+" nativePaused="+nativePause,()->check(who,tab,world,nativePause)));
   }
  return tests.stream();
 }
 static void check(int role,CoreUITabId tab,boolean world,boolean nativePause)throws Exception {
  var f=new CoopD11BYTradingTest();f.setup();
  try{
   CoopNetPump p;
   if(role==0){
    var session=activeHostSession();session.releaseLobby();
    p=new CoopNetPump(new RecordingNetService(CoopConnectionRole.HOST),session,()->1000L);
    f.showingDialog=false;f.paused.set(false);CoopD11BYTradingTest.invoke(p,"syncHostSharedPause");
    p.pauseCoordinatorForBridge().setHostPauseIntent(world);
    f.showingDialog=true;f.tab=tab;f.paused.set(nativePause);
    CoopD11BYTradingTest.invoke(p,"syncHostSharedPause");assertEquals(world,f.paused.get());
    var field=CoopNetPump.class.getDeclaredField("hostMarketUiClock");field.setAccessible(true);
    var hook=(CoopHostMarketUiClock)field.get(p);
    for(int i=0;i<20;i++){
     hook.processCampaignInputPreCore(List.of());assertEquals(nativePause,f.paused.get(),"native input phase");
     hook.processCampaignInputPreFleetControl(List.of());assertEquals(world,f.paused.get(),"engine world step");
     CoopD11BYTradingTest.invoke(p,"syncHostSharedPause");assertEquals(world,f.paused.get());
    }
    // Model the real native core callback returning to the market root, then closing it.
    hook.processCampaignInputPreCore(List.of());f.tab=null;f.paused.set(!nativePause);
    hook.processCampaignInputPreFleetControl(List.of());assertEquals(world,f.paused.get());
    hook.processCampaignInputPreCore(List.of());assertEquals(!nativePause,f.paused.get());
    f.showingDialog=false;hook.processCampaignInputPreFleetControl(List.of());
    CoopD11BYTradingTest.invoke(p,"syncHostSharedPause");assertEquals(world,f.paused.get());
   }else{
    p=new CoopNetPump(new RecordingNetService(CoopConnectionRole.GUEST),activeGuestSession(),()->1000L);
    var field=CoopNetPump.class.getDeclaredField("latestTimeSnapshot");field.setAccessible(true);
    field.set(p,new CoopTimeLock.TimeSnapshot(world,false,1000,1,1000,""));
    f.tab=tab;f.paused.set(nativePause);
    for(int i=0;i<20;i++){CoopD11BYTradingTest.invoke(p,"maybeApplyTimeSnapshot");assertEquals(nativePause,f.paused.get());}
    f.tab=null;CoopD11BYTradingTest.invoke(p,"maybeApplyTimeSnapshot");assertEquals(nativePause,f.paused.get());
    f.showingDialog=false;CoopD11BYTradingTest.invoke(p,"maybeApplyTimeSnapshot");assertEquals(world,f.paused.get());
   }
  }finally{f.cleanup();}
 }
 @Test void hostInputBridgeDoesNotTouchStoryConfirmationMenuOrOldDialog() {
  var f=new CoopD11BYTradingTest();f.setup();
  try{
   var hook=new CoopHostMarketUiClock(()->true,()->false);
   f.paused.set(true);hook.applyWorldPause(f.sector,false);
   f.menu=true;hook.processCampaignInputPreCore(List.of());assertFalse(f.paused.get());
   f.menu=false;f.root=false;f.tab=null;f.paused.set(true);
   hook.processCampaignInputPreCore(List.of());assertTrue(f.paused.get());
   f.root=true;f.confirmation=true;hook.processCampaignInputPreCore(List.of());assertTrue(f.paused.get());
   f.showingDialog=false;f.paused.set(false);hook.processCampaignInputPreCore(List.of());assertFalse(f.paused.get());
  }finally{f.cleanup();}
 }
 @Test void missingEndInputCallbackStillReleasesWorldAtPumpBoundary() {
  var f=new CoopD11BYTradingTest();f.setup();
  try{var hook=new CoopHostMarketUiClock(()->true,()->false);f.paused.set(true);
   hook.applyWorldPause(f.sector,false);hook.processCampaignInputPreCore(List.of());assertTrue(f.paused.get());
   hook.applyWorldPause(f.sector,false);assertFalse(f.paused.get());
  }finally{f.cleanup();}
 }
}
