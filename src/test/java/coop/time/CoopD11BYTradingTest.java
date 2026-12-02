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
class CoopD11BYTradingTest {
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

    @Test void ordinaryDockAndAllThreeTradeTabsReleaseScreenPause() {
        assertTrue(CoopMarketTradePolicy.isTrading(ui));
        root = false;
        for (var t : new CoreUITabId[]{CoreUITabId.CARGO,CoreUITabId.FLEET,CoreUITabId.REFIT}) {
            tab=t; assertTrue(CoopMarketTradePolicy.isTrading(ui));
        }
    }
    @Test void storyMilitaryAndUnknownDialogsKeepPause() {
        root=false; assertFalse(CoopMarketTradePolicy.isTrading(ui));
        root=true; plugin=proxy(InteractionDialogPlugin.class,n->null);
        assertFalse(CoopMarketTradePolicy.isTrading(ui));
    }
    @Test void menuAndConfirmationKeepPause() {
        menu=true; assertFalse(CoopMarketTradePolicy.isTrading(ui));
        menu=false; confirmation=true; assertFalse(CoopMarketTradePolicy.isTrading(ui));
    }
    @Test void fleetWithMarketIsNeverATradingDock() {
        target=proxy(CampaignFleetAPI.class,n->n.equals("getMarket") ? proxy(MarketAPI.class,x->null) : null);
        assertFalse(CoopMarketTradePolicy.isTrading(ui));
    }
    @Test void unrelatedCoreTabKeepsExistingPolicy() {
        tab=CoreUITabId.INTEL; assertFalse(CoopMarketTradePolicy.isTrading(ui));
    }
    @Test void hostDockAutoPauseDoesNotLatchManualPause() throws Exception {
        var p=host(); showingDialog=false; invoke(p,"syncHostSharedPause");
        showingDialog=true; paused.set(true); invoke(p,"syncHostSharedPause");
        assertFalse(paused.get()); assertFalse(p.pauseCoordinatorForBridge().hostPauseIntent());
        showingDialog=false; paused.set(true); invoke(p,"syncHostSharedPause");
        assertFalse(paused.get(),"native dialog close must not leave a sticky pause");
    }
    @Test void enteringTradeWithManualPauseNeverResumesWorld() throws Exception {
        var p=host(); p.pauseCoordinatorForBridge().setHostPauseIntent(true);
        paused.set(true); invoke(p,"syncHostSharedPause"); assertTrue(paused.get());
    }
    @Test void combatReconnectAndOtherGuestPauseSurviveHostTrade() throws Exception {
        var p=host(); var c=p.pauseCoordinatorForBridge();
        c.setEitherInCombat(true); invoke(p,"syncHostSharedPause"); assertTrue(paused.get());
        c.setEitherInCombat(false); c.setReconnectHold(true); invoke(p,"syncHostSharedPause"); assertTrue(paused.get());
        c.setReconnectHold(false); c.applyGuestKeyPauseIntent("C",true,1);
        invoke(p,"syncHostSharedPause"); assertTrue(paused.get());
    }
    @Test void militaryBranchReturningToTradeDoesNotLeaveAStickyPause() throws Exception {
        var p=host(); showingDialog=false; invoke(p,"syncHostSharedPause");
        showingDialog=true;root=false;paused.set(true);invoke(p,"syncHostSharedPause");
        assertTrue(paused.get());assertFalse(p.pauseCoordinatorForBridge().hostPauseIntent());
        root=true;invoke(p,"syncHostSharedPause");assertFalse(paused.get());
    }
    @Test void guestTradingClearsOnlyScreenIntent() throws Exception {
        var service=new RecordingNetService(CoopConnectionRole.GUEST);
        var p=new CoopNetPump(service,activeGuestSession(),()->1000L);
        root=false; invoke(p,"syncGuestSharedPauseIntent");
        assertTrue(p.pauseCoordinatorForBridge().guestScreenLevel());
        root=true; tab=CoreUITabId.CARGO; invoke(p,"syncGuestSharedPauseIntent");
        assertFalse(p.pauseCoordinatorForBridge().guestScreenLevel());
        assertEquals("false",CoopMessages.requiredPayloadString(service.sent.get(service.sent.size()-1),"paused"));
    }
    @Test void guestTradeAndStoryBothRetainNativeTransitionHandling() throws Exception {
        var p=new CoopNetPump(new RecordingNetService(CoopConnectionRole.GUEST),activeGuestSession(),()->1000L);
        var field=CoopNetPump.class.getDeclaredField("latestTimeSnapshot");field.setAccessible(true);
        field.set(p,new CoopTimeLock.TimeSnapshot(false,false,1000,1,1000,""));
        tab=CoreUITabId.CARGO;paused.set(true);invoke(p,"maybeApplyTimeSnapshot");
        assertTrue(paused.get(),"D11CA: market UI owns local pause while host world may continue");
        tab=null;root=false;paused.set(true);invoke(p,"maybeApplyTimeSnapshot");
        assertTrue(paused.get(),"the existing non-trade dialog transition exemption is preserved");
    }
}
