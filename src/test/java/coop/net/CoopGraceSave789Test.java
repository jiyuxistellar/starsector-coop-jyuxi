package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.testing.ApiProxies;
import coop.testing.OwnedState;
import coop.ui.CoopReconnectDialogPlugin;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** A real campaign host can reach the native save controls without extending the hold. */
class CoopGraceSave789Test {
    @BeforeEach void setup(){
        Global.setSettings(ApiProxies.whiteSettings());
        var player=ApiProxies.proxy(CampaignFleetAPI.class,(m,a)->null);
        Global.setSector(ApiProxies.proxy(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:null));
    }
    @AfterEach void cleanup(){
        Global.setSector(null);Global.setSettings(null);
        coop.ui.CoopSessionIntelFeed.uninstall();coop.fleet.CoopGuestMirrorHandle.clear();
    }
    @Test void hostCanReachSaveAndOldDialogCannotControlNewWindow() throws Throwable {
        try(var r=new CoopRecoveryEquivalence311Test.Rig(CoopConnectionRole.HOST,2)){
            r.begin();
            var flow=(CoopPrimaryRecoveryFlow)OwnedState.get(r.pump,"primaryRecovery");
            var controller=r.pump.coopDialogsForBridge().get(0);
            var modal=(CoopReconnectDialogPlugin)controller.pending();
            var ui=new CoopRecoveryClosedUi311Test.Ui();modal.init(ui.api);
            long deadline=r.now.get()+r.reconnect().remainingMillis(r.now.get());
            assertEquals(3,ui.optionIds.size(),"the host needs a reachable F5 while its partner is offline");
            modal.optionSelected("save",ui.optionIds.get(2));
            assertFalse(controller.isRequested());
            assertTrue(r.pump.pauseCoordinatorForBridge().reconnectHold());
            assertTrue(r.reconnect().hostWaiting());
            r.now.addAndGet(4400);flow.tickReconnect();
            assertFalse(controller.isRequested());
            r.now.addAndGet(8100);flow.tickReconnect();
            assertTrue(controller.isRequested());
            assertNotSame(modal,controller.pending());
            for(Object choice:ui.optionIds)modal.optionSelected("stale event",choice);
            assertTrue(controller.isRequested());
            assertTrue(r.reconnect().hostWaiting());
            assertEquals(deadline,r.now.get()+r.reconnect().remainingMillis(r.now.get()));
        }
    }
    @Test void guestHasNoHostSaveChoice() throws Throwable {
        try(var r=new CoopRecoveryEquivalence311Test.Rig(CoopConnectionRole.GUEST,2)){
            r.begin();var ui=new CoopRecoveryClosedUi311Test.Ui();
            r.pump.coopDialogsForBridge().get(0).pending().init(ui.api);
            assertEquals(2,ui.optionIds.size());
        }
    }
    @Test void noModalRevivalAfterRelease() throws Throwable {
        try(var r=new CoopRecoveryEquivalence311Test.Rig(CoopConnectionRole.HOST,2)){
            r.begin();var controller=r.pump.coopDialogsForBridge().get(0);
            var modal=controller.pending();var ui=new CoopRecoveryClosedUi311Test.Ui();modal.init(ui.api);
            assertEquals(3,ui.optionIds.size());
            modal.optionSelected("save",ui.optionIds.get(2));
            var flow=(CoopPrimaryRecoveryFlow)OwnedState.get(r.pump,"primaryRecovery");
            r.reconnect().abandon();flow.releaseReconnectHold();
            r.now.addAndGet(20000);flow.tickReconnect();
            assertFalse(controller.isRequested());assertFalse(r.reconnect().active());
        }
    }
}
