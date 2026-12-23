package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopFleetInteractionDialogWrapper;
import org.junit.jupiter.api.Test;
import java.util.Deque;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopReturnedForce33Test {
    @Test void nativeReplacementGetsThePaidGateOnlyForTheRecordedVictory() throws Exception {
        var previous=Global.getSector();
        var settings=new CoopD11CSStationInitialTest();
        settings.setup();
        try(var rig=new Rig()) {
            rig.h.session.recordSeedLock(123,"seed","fp");
            var host=CoopD11BQPursuitTest.fresh(rig.h,rig);
            var id=CoopBattleIdentity.createId(rig.h.session.sessionId(),rig.h.id(),1);
            var round=CoopD11BQPursuitTest.round(rig.h.session.sessionId(),id,rig.h.id(),rig.a.id(),true);
            set(round,"outcome","WIN");
            set(host,"sharedBattleTransition",round);
            set(host,"sharedEncounterInitiator",rig.h.id());
            var ui=new CoopD11DFNativePursuitTest.UI(rig,false,true);
            ((Deque<BattleAPI>)get(host,"sharedCampaignBattles")).add(ui.battle);
            ui.options.clear();
            host.observeReturnedPursuit(ui.sector);
            ui.options.add(OptionId.FORCE_ENGAGE);
            host.observeReturnedPursuit(ui.sector);
            assertNotNull(host.observeForceChoice(ui.dialog));
            var bound=assertInstanceOf(CoopFleetInteractionDialogWrapper.class,ui.plugin.get());
            assertEquals(true,get(bound,"battleReturned"),"new wrapper never received backFromEngagement");
            host.observeReturnedPursuit(ui.sector);
            assertSame(bound,ui.plugin.get());
            assertNull(get(host,"hostedTransfer"),"rendering is not a spend");
            var other=new CoopD11DFNativePursuitTest.UI(rig,false,true);
            other.options.add(OptionId.FORCE_ENGAGE);
            host.retainNativeEncounterWrapper(other.dialog);
            host.observeReturnedPursuit(other.sector);
            assertNull(host.observeForceChoice(other.dialog));
            assertEquals(false,get(other.plugin.get(),"battleReturned"));
        } finally {settings.reset();Global.setSector(previous);}
    }
}
