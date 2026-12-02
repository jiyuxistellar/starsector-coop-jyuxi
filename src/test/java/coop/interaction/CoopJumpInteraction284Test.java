package coop.interaction;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.JumpPointInteractionDialogPluginImpl;
import coop.net.*;
import coop.testing.RecordingNetService;
import coop.time.CoopJumpUiPolicy;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static coop.testing.CoopD11CMFixtures.api;
import static coop.testing.TestSessions.*;
import static org.junit.jupiter.api.Assertions.*;

/** Campaign/API fixtures, not graphical or multi-machine acceptance. */
class CoopJumpInteraction284Test {
    com.fs.starfarer.api.SettingsAPI previousSettings;
    SectorAPI previousSector;
    final List<CoopNetPump> pumps = new ArrayList<>();
    static class World {
        boolean transit, paused, menu, confirmation, disallow;
        CoreUITabId tab;
        final List<CampaignEventListener> listeners = new ArrayList<>();
        final List<CampaignPlugin> pickers = new ArrayList<>();
        final List<String> notices = new ArrayList<>();
        CampaignFleetAPI player = fleet();
        InteractionDialogAPI open;
        final JumpPointAPI point = point("source");
        final CampaignUIAPI ui = api(CampaignUIAPI.class,(n,a)->switch(n) {
            case "getCurrentInteractionDialog" -> open;
            case "isShowingDialog" -> open != null;
            case "isShowingMenu" -> menu;
            case "getCurrentCoreTab" -> tab;
            case "setDisallowPlayerInteractionsForOneFrame" -> { disallow = true; yield null; }
            case "addMessage" -> { notices.add((String)a[0]); yield null; }
            default -> null;
        });
        final SectorAPI sector = api(SectorAPI.class,(n,a)->switch(n) {
            case "getCampaignUI" -> ui;
            case "getPlayerFleet" -> player;
            case "isPaused" -> paused;
            case "setPaused" -> { paused=(boolean)a[0]; yield null; }
            case "addTransientListener" -> { listeners.add((CampaignEventListener)a[0]); yield null; }
            case "removeListener" -> { listeners.remove(a[0]); yield null; }
            case "registerPlugin" -> { pickers.add((CampaignPlugin)a[0]); yield null; }
            case "unregisterPlugin" -> { pickers.removeIf(p->p.getId().equals(a[0])); yield null; }
            case "getEntityById" -> "source".equals(a[0]) ? point : null;
            default -> null;
        });
        CampaignFleetAPI fleet() { return api(CampaignFleetAPI.class,(n,a)->n.equals("isInHyperspaceTransition")?transit:null); }
        JumpPointAPI point(String id) { return api(JumpPointAPI.class,(n,a)->n.equals("getId")?id:n.equals("getName")?"跳跃点"+id:null); }
        InteractionDialogAPI dialog(SectorEntityToken source, InteractionDialogPlugin plugin) {
            var options=api(OptionPanelAPI.class,(n,a)->n.equals("getOptionDataBeingConfirmed")&&confirmation?"confirm":null);
            return api(InteractionDialogAPI.class,(n,a)->switch(n) {
                case "getPlugin" -> plugin;
                case "getInteractionTarget" -> source;
                case "getOptionPanel" -> options;
                case "dismiss" -> { open=null; yield null; }
                default -> null;
            });
        }
        InteractionDialogAPI jump() { return dialog(point,new JumpPointInteractionDialogPluginImpl()); }
    }
    @BeforeEach void setup(){
        previousSettings=Global.getSettings();previousSector=Global.getSector();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }
    @AfterEach void cleanup(){
        try { for(var p:pumps)p.close(); }
        finally { Global.setSector(previousSector);Global.setSettings(previousSettings);coop.ui.CoopSessionIntelFeed.uninstall(); }
    }
    static void invoke(CoopNetPump p,String method)throws Exception {
        var m=CoopNetPump.class.getDeclaredMethod(method);m.setAccessible(true);m.invoke(p);
    }
    static Object field(CoopNetPump p,String name)throws Exception {
        var f=CoopNetPump.class.getDeclaredField(name);f.setAccessible(true);return f.get(p);
    }
    CoopNetPump pump(World w,CoopConnectionRole role,RecordingNetService net){
        Global.setSector(w.sector);var session=role==CoopConnectionRole.HOST?activeHostSession():activeGuestSession();
        session.releaseLobby();var pump=new CoopNetPump(net,session,()->1000L);pumps.add(pump);return pump;
    }
    @Test void onlyExactStockJumpDialogContinuesWorld(){
        var w=new World();w.open=w.jump();assertTrue(CoopJumpUiPolicy.continuesWorld(w.ui));
        assertFalse(coop.time.CoopMarketTradePolicy.isTrading(w.ui));
        w.open=w.dialog(w.point,new JumpPointInteractionDialogPluginImpl(){});assertFalse(CoopJumpUiPolicy.continuesWorld(w.ui));
        w.open=w.dialog(api(SectorEntityToken.class,(n,a)->null),new JumpPointInteractionDialogPluginImpl());assertFalse(CoopJumpUiPolicy.continuesWorld(w.ui));
    }
    @Test void nativeMenusConfirmationsAndIntelMapKeepPause(){
        var w=new World();w.open=w.jump();
        w.menu=true;assertFalse(CoopJumpUiPolicy.continuesWorld(w.ui));w.menu=false;
        w.confirmation=true;assertFalse(CoopJumpUiPolicy.continuesWorld(w.ui));w.confirmation=false;
        for(var tab:List.of(CoreUITabId.INTEL,CoreUITabId.MAP,CoreUITabId.REFIT)){
            w.tab=tab;assertFalse(CoopJumpUiPolicy.continuesWorld(w.ui));
        }
    }
    @Test void closedDialogKeepsSourceUntilExactNativeTransitionEnds(){
        var w=new World();var hold=new CoopJumpInteractionHold(()->true);hold.sync(w.sector,true);
        w.open=w.jump();assertEquals("source",hold.current(w.sector,w.open).entityId());
        w.transit=true;w.open=null;
        for(int stage=0;stage<6;stage++)assertEquals("source",hold.current(w.sector,null).entityId(),"move/out/switch/fade/in");
        w.transit=false;assertNull(hold.current(w.sector,null));
        hold.sync(null,false);assertTrue(w.listeners.isEmpty());assertTrue(w.pickers.isEmpty());
    }
    @Test void oneClickCallbackAfterDismissCapturesTheSource(){
        var w=new World();var hold=new CoopJumpInteractionHold(()->true);hold.sync(w.sector,true);
        var source=w.jump();w.transit=true;w.open=null;
        w.listeners.get(0).reportShownInteractionDialog(source);
        assertEquals("source",hold.current(w.sector,null).entityId());
        w.transit=false;assertNull(hold.current(w.sector,null));
    }
    @Test void cancelWithoutTransitionReleasesImmediately(){
        var w=new World();var hold=new CoopJumpInteractionHold(()->true);hold.sync(w.sector,true);
        w.open=w.jump();assertNotNull(hold.current(w.sector,w.open));w.open=null;assertNull(hold.current(w.sector,null));
    }
    @Test void replacingFleetCannotCarryAnotherFleetsTransitionClaim(){
        var w=new World();var hold=new CoopJumpInteractionHold(()->true);hold.sync(w.sector,true);
        w.open=w.jump();hold.current(w.sector,w.open);w.transit=true;w.player=w.fleet();
        assertNull(hold.current(w.sector,null));
    }
    @Test void lateListenerAndPickerCannotReviveAfterDisconnectOrSameSectorRestart(){
        var w=new World();var active=new AtomicBoolean(true);var hold=new CoopJumpInteractionHold(active::get,id->"A正在使用");
        hold.sync(w.sector,true);var oldListener=w.listeners.get(0);var oldPicker=w.pickers.get(0);
        hold.sync(null,false);oldListener.reportShownInteractionDialog(w.jump());assertNull(hold.current(w.sector,null));
        assertNull(oldPicker.pickInteractionDialogPlugin(w.point));
        hold.sync(w.sector,true);oldListener.reportShownInteractionDialog(w.jump());assertNull(hold.current(w.sector,null));
        active.set(false);w.listeners.get(0).reportShownInteractionDialog(w.jump());assertNull(hold.current(w.sector,null));
        assertNull(w.pickers.get(0).pickInteractionDialogPlugin(w.point));
    }
    @Test void knownBusySourceIsDeniedBeforeNativeOneClickCanInitButOtherTargetsUseOriginalPicker(){
        var w=new World();var hold=new CoopJumpInteractionHold(()->true,id->id.equals("source")?"玩家甲正在使用此跳跃点":null);
        hold.sync(w.sector,true);var picker=w.pickers.get(0);
        var chosen=picker.pickInteractionDialogPlugin(w.point);assertNotNull(chosen);
        var denied=w.dialog(w.point,chosen.plugin);w.open=denied;chosen.plugin.init(denied);
        assertNull(w.open);assertFalse(w.transit);assertEquals(List.of("玩家甲正在使用此跳跃点"),w.notices);
        assertTrue(CoopJumpInteractionHold.deniedDialog(denied));
        assertNull(picker.pickInteractionDialogPlugin(w.point("other")));
        assertNull(picker.pickInteractionDialogPlugin(api(SectorEntityToken.class,(n,a)->n.equals("getId")?"source":null)));
    }
    @Test void oldDenialCallbackCannotWriteIntoAReplacementSession(){
        var w=new World();var hold=new CoopJumpInteractionHold(()->true,id->"A占用");hold.sync(w.sector,true);
        var denied=w.pickers.get(0).pickInteractionDialogPlugin(w.point).plugin;
        hold.sync(null,false);hold.sync(w.sector,true);var retired=w.dialog(w.point,denied);denied.init(retired);assertTrue(w.notices.isEmpty());
        w.open=retired;assertTrue(CoopJumpInteractionHold.deniedDialog(retired));assertFalse(CoopJumpUiPolicy.continuesWorld(w.ui));
    }
    @Test void hostNativeJumpReleasesOnlyItsScreenPause()throws Exception{
        var w=new World();var net=new RecordingNetService(CoopConnectionRole.HOST);var p=pump(w,CoopConnectionRole.HOST,net);
        invoke(p,"syncHostSharedPause");w.open=w.jump();w.paused=true;invoke(p,"syncHostSharedPause");
        assertFalse(w.paused);assertFalse(p.pauseCoordinatorForBridge().hostPauseIntent());
        p.pauseCoordinatorForBridge().setHostPauseIntent(true);invoke(p,"syncHostSharedPause");assertTrue(w.paused);
        p.pauseCoordinatorForBridge().setHostPauseIntent(false);p.pauseCoordinatorForBridge().applyGuestKeyPauseIntent("B",true,1);
        invoke(p,"syncHostSharedPause");assertTrue(w.paused);
    }
    @Test void guestJumpOnlyDropsItsOwnScreenIntent()throws Exception{
        var w=new World();var net=new RecordingNetService(CoopConnectionRole.GUEST);var p=pump(w,CoopConnectionRole.GUEST,net);
        w.open=w.dialog(w.point,api(InteractionDialogPlugin.class,(n,a)->null));invoke(p,"syncGuestSharedPauseIntent");
        assertTrue(p.pauseCoordinatorForBridge().guestScreenLevel());
        w.open=w.jump();invoke(p,"syncGuestSharedPauseIntent");assertFalse(p.pauseCoordinatorForBridge().guestScreenLevel());
        w.menu=true;invoke(p,"syncGuestSharedPauseIntent");assertTrue(p.pauseCoordinatorForBridge().guestScreenLevel());
    }
    @Test void pumpRetainsClaimAcrossClosedDialogAndCorePageUntilNativeFinish()throws Exception{
        var w=new World();var net=new RecordingNetService(CoopConnectionRole.HOST);var p=pump(w,CoopConnectionRole.HOST,net);
        w.open=w.jump();invoke(p,"syncInteractionGate");
        var gate=(CoopInteractionGate)field(p,"interactionGate");assertEquals("host-player",gate.holderOf("source"));
        w.transit=true;w.open=null;w.tab=CoreUITabId.OUTPOSTS;invoke(p,"syncInteractionGate");
        assertEquals("host-player",gate.holderOf("source"));assertEquals(0,net.sent.stream().filter(m->m.type()==CoopMessages.Type.INTERACTION_RELEASE).count());
        w.tab=null;w.transit=false;invoke(p,"syncInteractionGate");invoke(p,"syncInteractionGate");
        assertNull(gate.holderOf("source"));assertEquals(1,net.sent.stream().filter(m->m.type()==CoopMessages.Type.INTERACTION_RELEASE).count());
    }
    @Test void busyJumpDoesNotFreezeOtherPlayersWorldAndIncludesActualOwnerName()throws Exception{
        var w=new World();var net=new RecordingNetService(CoopConnectionRole.HOST);var p=pump(w,CoopConnectionRole.HOST,net);
        var gate=(CoopInteractionGate)field(p,"interactionGate");gate.arbitrate("source","B","source");
        @SuppressWarnings("unchecked") var names=(Map<String,String>)field(p,"interactionPlayerNames");names.put("B","玩家乙");
        invoke(p,"syncInteractionGate");assertFalse(w.disallow);
        var guard=w.pickers.get(0);assertNull(guard.pickInteractionDialogPlugin(w.point("other")));
        var chosen=guard.pickInteractionDialogPlugin(w.point);assertNotNull(chosen);
        chosen.plugin.init(w.dialog(w.point,chosen.plugin));assertTrue(w.notices.get(0).contains("玩家乙"));
        assertEquals("B",gate.holderOf("source"));
        assertFalse(gate.release("source","host-player"));assertTrue(gate.arbitrate("other","host-player","other").accepted());
    }
    @Test void lateJumpRejectCannotDismissAnUnrelatedDialogDuringTransit()throws Exception{
        var w=new World();var net=new RecordingNetService(CoopConnectionRole.GUEST);var p=pump(w,CoopConnectionRole.GUEST,net);
        w.open=w.jump();invoke(p,"syncInteractionGate");w.transit=true;
        var foreign=api(SectorEntityToken.class,(n,a)->n.equals("getId")?"foreign":null);
        w.open=w.dialog(foreign,api(InteractionDialogPlugin.class,(n,a)->null));var open=w.open;
        ((CoopRejectTracker)field(p,"rejectTracker")).onRejected("source","B");
        invoke(p,"syncInteractionGate");assertSame(open,w.open);
        assertEquals("source",((CoopJumpInteractionHold)field(p,"jumpInteractionHold")).current(w.sector,w.open).entityId());
    }
    @Test void unrelatedNonMarketClaimStillUsesOriginalGlobalGuard()throws Exception{
        var w=new World();var net=new RecordingNetService(CoopConnectionRole.HOST);var p=pump(w,CoopConnectionRole.HOST,net);
        var gate=(CoopInteractionGate)field(p,"interactionGate");gate.arbitrate("story","B","story");
        invoke(p,"syncInteractionGate");assertTrue(w.disallow);
    }
    @Test void instantDeniedNativeAutoUnpauseCannotClearExistingHostManualPause()throws Exception{
        for(boolean manual:List.of(false,true)) {
            var w=new World();var net=new RecordingNetService(CoopConnectionRole.HOST);var p=pump(w,CoopConnectionRole.HOST,net);
            p.pauseCoordinatorForBridge().setHostPauseIntent(manual);w.paused=manual;
            invoke(p,"syncInteractionGate");invoke(p,"syncHostSharedPause");
            var gate=(CoopInteractionGate)field(p,"interactionGate");gate.arbitrate("source","B","source");
            var denied=w.pickers.get(0).pickInteractionDialogPlugin(w.point).plugin;
            // Native show auto-pauses, denial init dismisses, then native close auto-unpauses.
            w.paused=true;denied.init(w.dialog(w.point,denied));w.paused=false;
            invoke(p,"syncHostSharedPause");assertEquals(manual,w.paused);
            assertEquals(manual,p.pauseCoordinatorForBridge().hostPauseIntent());
            // The close edge is consumed, so a later real vanilla pause still works normally.
            if(!manual){w.paused=true;invoke(p,"syncHostSharedPause");assertTrue(w.paused);}
            p.close();
        }
    }
    @Test void deniedCloseMarkerWaitsForActualNativeDismissal(){
        var w=new World();var hold=new CoopJumpInteractionHold(()->true,id->"A占用");hold.sync(w.sector,true);
        var denied=w.pickers.get(0).pickInteractionDialogPlugin(w.point).plugin;
        var dialog=w.dialog(w.point,denied);denied.init(dialog);w.open=dialog;
        assertFalse(hold.consumeDenialCloseEdge(w.sector));
        assertTrue(CoopJumpUiPolicy.continuesWorld(w.ui));
        w.open=null;assertTrue(hold.consumeDenialCloseEdge(w.sector));assertFalse(hold.consumeDenialCloseEdge(w.sector));
    }
    @Test void jumpClassificationIsBoundedReleasedAndFailsClosedOnLookupError(){
        var w=new World();var cache=new CoopInteractionTargetCache();
        assertNull(cache.marketEntity(w.sector,"source",1000,false));assertTrue(cache.knownJumpPoint("source"));
        cache.retainClaims(w.sector,List.of());assertFalse(cache.knownJumpPoint("source"));
        var broken=api(SectorAPI.class,(n,a)->{if(n.equals("getEntityById"))throw new IllegalStateException("transition");return null;});
        assertDoesNotThrow(()->cache.marketEntity(broken,"source",1001,false));assertFalse(cache.knownJumpPoint("source"));
        var points=api(SectorAPI.class,(n,a)->n.equals("getEntityById")?w.point((String)a[0]):null);
        for(int i=0;i<65;i++)cache.marketEntity(points,"point"+i,1000,false);
        assertFalse(cache.knownJumpPoint("point0"));assertTrue(cache.knownJumpPoint("point64"));
        cache.clear();assertFalse(cache.knownJumpPoint("point64"));
    }
    @Test void closedPumpUnregistersItsOwnListenerAndGuard()throws Exception{
        var w=new World();var net=new RecordingNetService(CoopConnectionRole.HOST);var p=pump(w,CoopConnectionRole.HOST,net);
        invoke(p,"syncInteractionGate");assertEquals(1,w.pickers.size());assertEquals(1,w.listeners.size());
        p.close();p.close();assertTrue(w.pickers.isEmpty());assertTrue(w.listeners.isEmpty());
    }
}
