package coop.time;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.net.*;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.*;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.TestSessions.*;

/** Simulated campaign/UI boundaries, not a native Windows game acceptance test. */
class CoopD11CAMarketExitTest {
    boolean menu, root = true, confirmation, showingDialog = true;
    CoreUITabId tab;
    InteractionDialogPlugin plugin;
    SectorEntityToken target;
    AtomicBoolean paused = new AtomicBoolean();
    OptionPanelAPI options;
    CampaignUIAPI ui;
    SectorAPI sector;
    interface Call { Object get(String name); }
    @SuppressWarnings("unchecked")
    static <T> T proxy(Class<T> type, Call call) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class[]{type}, (p,m,a) -> {
            Object v = call.get(m.getName());
            return v != null ? v : coop.testing.ProxyDefaults.defaultValue(m.getReturnType());
        });
    }
    @BeforeEach void setup() {
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        plugin = new RuleBasedInteractionDialogPluginImpl();
        var market = proxy(MarketAPI.class, n -> n.equals("getId") ? "market" : null);
        target = proxy(SectorEntityToken.class, n -> n.equals("getMarket") ? market : null);
        options = proxy(OptionPanelAPI.class, n -> switch(n) {
            case "hasOption" -> root;
            case "getOptionDataBeingConfirmed" -> confirmation ? "confirm" : null;
            default -> null;
        });
        var dialog = proxy(InteractionDialogAPI.class, n -> switch(n) {
            case "getPlugin" -> plugin;
            case "getInteractionTarget" -> target;
            case "getOptionPanel" -> options;
            default -> null;
        });
        ui = proxy(CampaignUIAPI.class, n -> switch(n) {
            case "isShowingMenu" -> menu;
            case "isShowingDialog" -> showingDialog;
            case "getCurrentInteractionDialog" -> showingDialog ? dialog : null;
            case "getCurrentCoreTab" -> tab;
            default -> null;
        });
        sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class[]{SectorAPI.class}, (p,m,a) -> {
            if (m.getName().equals("getCampaignUI")) return ui;
            if (m.getName().equals("isPaused")) return paused.get();
            if (m.getName().equals("setPaused")) { paused.set((Boolean)a[0]); return null; }
            return coop.testing.ProxyDefaults.defaultValue(m.getReturnType());
        });
        Global.setSector(sector);
    }
    @AfterEach void cleanup() { Global.setSector(null); coop.ui.CoopSessionIntelFeed.uninstall(); }
    static void invoke(CoopNetPump pump, String method) throws Exception {
        var m = CoopNetPump.class.getDeclaredMethod(method); m.setAccessible(true); m.invoke(pump);
    }
    CoopNetPump host() { return new CoopNetPump(new RecordingNetService(CoopConnectionRole.HOST), activeHostSession(), () -> 1000L); }


    CoopNetPump guest(boolean hostPaused) throws Exception {
        var p = new CoopNetPump(new RecordingNetService(CoopConnectionRole.GUEST), activeGuestSession(), () -> 1000L);
        var f = CoopNetPump.class.getDeclaredField("latestTimeSnapshot"); f.setAccessible(true);
        f.set(p, new CoopTimeLock.TimeSnapshot(hostPaused,false,1000,1,1000,""));
        return p;
    }
    @Test void runningHostNeverOverwritesMarketNativePauseAcrossTabs() throws Exception {
        var p=guest(false);
        for(var t:new CoreUITabId[]{CoreUITabId.CARGO,CoreUITabId.FLEET,CoreUITabId.REFIT}) {
            tab=t;
            for(int frame=0;frame<120;frame++) {
                boolean nativePause=frame%3!=0; paused.set(nativePause);
                invoke(p,"maybeApplyTimeSnapshot");
                assertEquals(nativePause,paused.get(),"UI transition phase must survive: "+t);
            }
        }
    }
    @Test void pausedHostNeverOverwritesMarketNativeAdvancingPhase() throws Exception {
        var p=guest(true); tab=CoreUITabId.CARGO; paused.set(false);
        invoke(p,"maybeApplyTimeSnapshot"); assertFalse(paused.get());
    }
    @Test void closingWithoutBuyingResumesSnapshotMirrorAfterNativeDialogDisappears() throws Exception {
        var p=guest(false);tab=CoreUITabId.CARGO; paused.set(true);
        invoke(p,"maybeApplyTimeSnapshot");assertTrue(paused.get());
        tab=null;invoke(p,"maybeApplyTimeSnapshot");assertTrue(paused.get());
        showingDialog=false;invoke(p,"maybeApplyTimeSnapshot");assertFalse(paused.get());
    }
    @Test void closeDoesNotClearHostManualPause() throws Exception {
        var p=guest(true);tab=CoreUITabId.FLEET;paused.set(false);
        invoke(p,"maybeApplyTimeSnapshot");assertFalse(paused.get());
        showingDialog=false;tab=null;invoke(p,"maybeApplyTimeSnapshot");assertTrue(paused.get());
    }
    @Test void repeatedOpenCloseCyclesDoNotLatchTheLocalPause() throws Exception {
        var p=guest(false);
        for(int i=0;i<12;i++) {
            showingDialog=true;tab=CoreUITabId.REFIT;paused.set(true);
            invoke(p,"maybeApplyTimeSnapshot");assertTrue(paused.get());
            showingDialog=false;tab=null;invoke(p,"maybeApplyTimeSnapshot");assertFalse(paused.get());
        }
    }
    @Test void marketDoesNotPauseOtherPlayersDespiteKeepingItsLocalNativeState() throws Exception {
        var g=guest(false);tab=CoreUITabId.CARGO;paused.set(true);
        invoke(g,"syncGuestSharedPauseIntent");
        assertFalse(g.pauseCoordinatorForBridge().guestScreenLevel());
        invoke(g,"maybeApplyTimeSnapshot"); assertTrue(paused.get());
        showingDialog=false;tab=null;paused.set(false);
        var h=host();invoke(h,"syncHostSharedPause");assertFalse(paused.get());
    }
    @Test void openingDialogClearsBufferedClockCorrectionAndDoesNotTickIt() throws Exception {
        var p=guest(false);
        long[] stamp={1_000_000L};int[] writes={0};
        var reconciler=new CoopClockReconciler(()->new CoopClockReconciler.ClockPort(){
            public long getTimestamp(){return stamp[0];}
            public void setTimestamp(long v){stamp[0]=v;writes[0]++;}
        },()->1000L,false);
        var f=CoopNetPump.class.getDeclaredField("clockReconciler");f.setAccessible(true);f.set(p,reconciler);
        var armed=CoopNetPump.class.getDeclaredField("clockReconcilerArmed");armed.setAccessible(true);armed.set(p,true);
        for(int i=0;i<9;i++)reconciler.onSnapshot(stamp[0]+86_400_000L,false,false,false);
        assertTrue(reconciler.sampleCount()>0);
        var tick=CoopNetPump.class.getDeclaredMethod("tickClockReconciler",float.class);tick.setAccessible(true);
        tab=CoreUITabId.CARGO;tick.invoke(p,0.016f);
        assertEquals(0,reconciler.sampleCount());assertEquals(0,writes[0]);
        tick.invoke(p,1f);assertEquals(0,writes[0]);
        showingDialog=false;tab=null;tick.invoke(p,0.016f);assertEquals(0,writes[0]);
    }
}
