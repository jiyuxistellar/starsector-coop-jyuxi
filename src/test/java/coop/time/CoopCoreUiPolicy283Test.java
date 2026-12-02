package coop.time;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.config.CoopOptionsRegistry;
import coop.net.*;
import coop.testing.RecordingNetService;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.TestSessions.*;

/** Actual pump/coordinator rules with API UI fixtures; not a native input/render acceptance test. */
class CoopCoreUiPolicy283Test {
    static final Set<CoreUITabId> CONTINUES = EnumSet.of(CoreUITabId.CHARACTER, CoreUITabId.FLEET,
            CoreUITabId.REFIT, CoreUITabId.CARGO, CoreUITabId.OUTPOSTS);
    CoreUITabId tab;
    boolean menu, paused;
    InteractionDialogAPI interaction;
    final List<CoopNetPump> pumps = new ArrayList<>();
    final Map<String,Object> persistent = new HashMap<>();
    final CampaignUIAPI ui = api(CampaignUIAPI.class, (name,args) -> switch(name) {
        case "getCurrentCoreTab" -> tab;
        case "getCurrentInteractionDialog" -> interaction;
        case "isShowingDialog" -> tab != null || interaction != null; // native standalone core reports this too
        case "isShowingMenu" -> menu;
        default -> null;
    });
    final SectorAPI sector = api(SectorAPI.class, (name,args) -> switch(name) {
        case "getCampaignUI" -> ui;
        case "getPersistentData" -> persistent;
        case "isPaused" -> paused;
        case "setPaused" -> { paused=(Boolean)args[0]; yield null; }
        default -> null;
    });
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type, java.util.function.BiFunction<String,Object[],Object> call) {
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(p,m,a)->{
            if(m.getName().equals("equals"))return p==a[0];
            if(m.getName().equals("hashCode"))return System.identityHashCode(p);
            var value=call.apply(m.getName(),a);
            return value!=null?value:coop.testing.ProxyDefaults.defaultValue(m.getReturnType());
        });
    }
    @BeforeEach void setup(){Global.setSettings(coop.testing.ApiProxies.whiteSettings());Global.setSector(sector);}
    @AfterEach void cleanup(){for(var p:pumps)p.close();Global.setSector(null);coop.ui.CoopSessionIntelFeed.uninstall();}
    CoopNetPump pump(CoopConnectionRole role){
        var p=new CoopNetPump(new RecordingNetService(role),role==CoopConnectionRole.HOST?activeHostSession():activeGuestSession(),()->1000L);
        pumps.add(p);return p;
    }
    static Object invoke(CoopNetPump pump,String name) throws Exception {
        var m=CoopNetPump.class.getDeclaredMethod(name);m.setAccessible(true);return m.invoke(pump);
    }
    boolean ownsInput() throws Exception {
        var m=CoopNetPump.class.getDeclaredMethod("isVanillaBlockingScreenOpen",SectorAPI.class);m.setAccessible(true);
        return (Boolean)m.invoke(null,sector);
    }
    @Test void exactSevenPagePolicyKeepsNativeInputOwnershipAndDoesNotBecomeShopping() throws Exception {
        assertEquals(7,CoreUITabId.values().length);
        for(var t:CoreUITabId.values()){
            tab=t;assertEquals(CONTINUES.contains(t),CoopCoreUiPolicy.continuesWorld(ui),t.name());
            assertTrue(ownsInput(),"native UI still owns input: "+t);
            assertFalse(CoopMarketTradePolicy.isTrading(ui),"standalone page never acquires market behavior: "+t);
        }
        tab=null;assertFalse(CoopCoreUiPolicy.continuesWorld(ui));assertFalse(ownsInput());
    }
    @Test void hostOpenCloseAndNextFrameNeverTurnNativeUiAutoPauseIntoManualPause() throws Exception {
        var p=pump(CoopConnectionRole.HOST);invoke(p,"syncHostSharedPause");
        for(var t:CoreUITabId.values()){
            tab=t;paused=true;invoke(p,"syncHostSharedPause");
            assertEquals(!CONTINUES.contains(t),paused,t.name());
            assertEquals(!CONTINUES.contains(t),p.pauseCoordinatorForBridge().hostScreenPauseIntent());
            assertFalse(p.pauseCoordinatorForBridge().hostPauseIntent());
            tab=null;paused=true;invoke(p,"syncHostSharedPause"); // native restores the pre-open clock
            assertFalse(paused,"close "+t);invoke(p,"syncHostSharedPause");
            assertFalse(paused,"frame after close "+t);assertFalse(p.pauseCoordinatorForBridge().hostPauseIntent());
        }
    }
    @Test void guestBothLegacyValuesKeepFivePagesLiveAndIntelMapPaused() throws Exception {
        for(String value:List.of("true","false")){
            var p=pump(CoopConnectionRole.GUEST);
            p.optionsPolicy().applySnapshot(Map.of(CoopOptionsRegistry.PAUSE_ON_GUEST_SCREENS,value),7,CoopOptionsRegistry.PAUSE_ON_GUEST_SCREENS);
            tab=null;invoke(p,"syncGuestSharedPauseIntent");
            assertEquals(value,p.optionsPolicy().applied(CoopOptionsRegistry.PAUSE_ON_GUEST_SCREENS));
            for(var t:CoreUITabId.values()){
                tab=t;invoke(p,"syncGuestSharedPauseIntent");
                assertEquals(!CONTINUES.contains(t),p.pauseCoordinatorForBridge().guestScreenLevel(),value+" / "+t);
                assertTrue(ownsInput());
            }
            tab=null;invoke(p,"syncGuestSharedPauseIntent");assertFalse(p.pauseCoordinatorForBridge().guestScreenLevel());
        }
    }
    @Test void directPageSwitchesChangeOnlyScreenIntentOnBothRoles() throws Exception {
        var host=pump(CoopConnectionRole.HOST);var guest=pump(CoopConnectionRole.GUEST);
        for(var t:List.of(CoreUITabId.CARGO,CoreUITabId.INTEL,CoreUITabId.OUTPOSTS,CoreUITabId.MAP,CoreUITabId.REFIT)){
            tab=t;paused=true;invoke(host,"syncHostSharedPause");invoke(guest,"syncGuestSharedPauseIntent");
            assertEquals(!CONTINUES.contains(t),paused);
            assertEquals(!CONTINUES.contains(t),guest.pauseCoordinatorForBridge().guestScreenLevel());
            assertFalse(host.pauseCoordinatorForBridge().hostPauseIntent());
        }
    }
    @Test void menuAndStoryOrUnknownInteractionOverrideEveryPureCoreExemption() throws Exception {
        var host=pump(CoopConnectionRole.HOST);var guest=pump(CoopConnectionRole.GUEST);
        for(var t:CONTINUES){
            tab=t;menu=true;assertFalse(CoopCoreUiPolicy.continuesWorld(ui));
            invoke(host,"syncHostSharedPause");invoke(guest,"syncGuestSharedPauseIntent");assertTrue(paused);assertTrue(guest.pauseCoordinatorForBridge().guestScreenLevel());
            menu=false;interaction=api(InteractionDialogAPI.class,(n,a)->null);assertFalse(CoopCoreUiPolicy.continuesWorld(ui));
            invoke(host,"syncHostSharedPause");invoke(guest,"syncGuestSharedPauseIntent");assertTrue(paused);assertTrue(guest.pauseCoordinatorForBridge().guestScreenLevel());
            interaction=null;invoke(host,"syncHostSharedPause");invoke(guest,"syncGuestSharedPauseIntent");assertFalse(paused);assertFalse(guest.pauseCoordinatorForBridge().guestScreenLevel());
        }
    }
    @Test void manualPeerCombatReconnectAndHandoffHoldsSurviveEveryNonpausingPage() throws Exception {
        var p=pump(CoopConnectionRole.HOST);var c=p.pauseCoordinatorForBridge();invoke(p,"syncHostSharedPause");long seq=0;
        for(var t:CONTINUES){tab=t;
            c.setHostPauseIntent(true);invoke(p,"syncHostSharedPause");assertTrue(paused);assertTrue(c.hostPauseIntent());c.setHostPauseIntent(false);
            c.applyGuestKeyPauseIntent("peer-C",true,++seq);invoke(p,"syncHostSharedPause");assertTrue(paused);c.applyGuestKeyPauseIntent("peer-C",false,++seq);
            c.applyGuestScreenPauseIntent("peer-B",true,++seq);invoke(p,"syncHostSharedPause");assertTrue(paused);c.applyGuestScreenPauseIntent("peer-B",false,++seq);
            c.setEitherInCombat(true);invoke(p,"syncHostSharedPause");assertTrue(paused);c.setEitherInCombat(false);
            c.setReconnectHold(true);invoke(p,"syncHostSharedPause");assertTrue(paused);c.setReconnectHold(false);
            c.setEncounterHandoffHold(true,1000);invoke(p,"syncHostSharedPause");assertTrue(paused);c.setEncounterHandoffHold(false,1000);
            invoke(p,"syncHostSharedPause");assertFalse(paused);assertFalse(c.hostScreenPauseIntent());
        }
    }
    @Test void guestScriptBridgePauseSurvivesNonpausingCorePage() throws Exception {
        var p=pump(CoopConnectionRole.GUEST);var field=CoopNetPump.class.getDeclaredField("bridgePauseIntent");field.setAccessible(true);
        tab=CoreUITabId.CARGO;field.setBoolean(p,true);invoke(p,"syncGuestSharedPauseIntent");assertTrue(p.pauseCoordinatorForBridge().guestScreenLevel());
        field.setBoolean(p,false);invoke(p,"syncGuestSharedPauseIntent");assertFalse(p.pauseCoordinatorForBridge().guestScreenLevel());
    }
    @Test void hotkeySessionSupplierStopsBeforeNextSyncOnDisconnectOrClose() throws Exception {
        var service=new RecordingNetService(CoopConnectionRole.HOST);var session=activeHostSession();
        var p=new CoopNetPump(service,session,()->1000L);pumps.add(p);
        assertFalse((Boolean)invoke(p,"coreUiSessionActive"));session.releaseLobby();assertTrue((Boolean)invoke(p,"coreUiSessionActive"));
        service.connected=false;assertFalse((Boolean)invoke(p,"coreUiSessionActive"));service.connected=true;
        p.close();assertFalse((Boolean)invoke(p,"coreUiSessionActive"));
    }
}
