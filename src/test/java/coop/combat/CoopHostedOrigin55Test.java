package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import coop.net.CoopMessages;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static coop.combat.CoopBattleTransition.Action.*;
import static org.junit.jupiter.api.Assertions.*;

import static coop.combat.CoopFreshPursuitInvitation297Test.*;
import static coop.combat.CoopPursuitOrders.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;

/** A valid group can still be added at the first frame. Its location is not a new offer. */
class CoopHostedOrigin55Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    CombatEngineAPI old;
    @BeforeEach void setup(){ settings.setup();old=Global.getCombatEngine();Global.setCombatEngine(null); }
    @AfterEach void reset(){Global.setCombatEngine(old);settings.reset();}

    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"otherEngine","detached","over","nativeSwap","wrongSeat","wrongLocation","wrongTarget","readFailure"})
    void lastReceiptCannotTransferWhileTheAuthorityFrameIsNoLongerCurrent(String cut)throws Exception{
        try(var room=new Rig(3);var host=new Host(room,3)){
            var stage=host.stage("b290");
            host.sealPrior(stage,room.a.id(),Set.of(room.a.id(),room.b.id(),room.h.id()));
            set(call(host.bridge,"continuation",new Class<?>[0]),"dispatchVersion","G29|menu|PURSUE");
            assertTrue(host.bridge.onHostFleetEngageSelected(stage.dialog,"pursuit",OptionId.PURSUE,"FID"));
            var tx=(CoopHostedTransfer)get(host.bridge,"hostedTransfer");var scene=host.model();
            var s=room.h.session;
            for(var seat:List.of(room.b,room.a))
                assertTrue(tx.apply(s,room.h.net::isPeerConnected,scene,ACCEPT,seat.id(),"",2));
            assertTrue(tx.apply(s,room.h.net::isPeerConnected,scene,START,room.h.id(),"",3));
            assertTrue(tx.apply(s,room.h.net::isPeerConnected,scene,SCENE_READY,room.a.id(),"",4));
            var creation=new BattleCreationContext(host.player,FleetGoal.ATTACK,stage.target,FleetGoal.ESCAPE);
            var state=new AtomicReference<>(creation);
            var end=new AtomicBoolean();var unavailable=new AtomicBoolean();
            var ui=api(CombatUIAPI.class,(m,a)->null);
            var engine=api(CombatEngineAPI.class,(m,a)->switch(m) {
                case "getContext"->state.get(); case "getCombatUI"->ui;case "isInCampaign"->true;
                case "isCombatOver"->{if(unavailable.get())throw new IllegalStateException("lost API");yield end.get();}
                case "getShips"->List.of(); default->null;
            });
            Global.setCombatEngine(engine);room.now.set(8);
            host.bridge.prepareCombatScene(engine);host.bridge.onCombatFrame(engine,8);
            assertEquals(CoopBattleTransition.Phase.STARTING,scene.phase());
            assertSame(engine,get(host.bridge,"deploymentEntryEngine"));
            switch(cut) {
                case "otherEngine"->Global.setCombatEngine(api(CombatEngineAPI.class,(n,x)->null));
                case "detached"->Global.setCombatEngine(null);
                case "over"->end.set(true);
                case "nativeSwap"->host.currentBattle.set(api(BattleAPI.class,(n,x)->null));
                case "wrongSeat"->state.set(new BattleCreationContext(stage.target,FleetGoal.ATTACK,stage.target,FleetGoal.ESCAPE));
                case "wrongTarget"->state.set(new BattleCreationContext(host.player,FleetGoal.ATTACK,host.player,FleetGoal.ESCAPE));
                case "wrongLocation"->set(host.bridge,"sharedTransitionLocationName","changed");
                case "readFailure"->unavailable.set(true);
            }
            var ready=CoopInvitationLifecycle293Test.message(room,scene,room.b,CoopMessages.BattleTransitionAction.SCENE_READY,"native");
            host.bridge.handle(ready);
            System.out.println("F38 last seat, H="+cut+" phase="+scene.phase()+" holder="+read(room.saved,tx.target,tx.parent).get("phase"));
            assertTrue(scene.committedParticipantPlayerIds().isEmpty());
            assertNotEquals(ENTERED,read(room.saved,tx.target,tx.parent).get("phase"));
            if(!cut.equals("detached")&&!cut.equals("readFailure"))return;
            Global.setCombatEngine(engine);unavailable.set(false);host.bridge.onCombatFrame(engine,9);
            assertEquals(CoopBattleTransition.Phase.ACTIVE,scene.phase());
            assertEquals(ENTERED,read(room.saved,tx.target,tx.parent).get("phase"));
        }
    }
    @ParameterizedTest @CsvSource({"Corvus,true","Other,false","'   ',false"})
    void onlyThePlaceAlreadyOfferedMayReceiveTheParentOrder(String original, boolean allowed)throws Exception {
        try(var room=new Rig(3);var host=new Host(room,3)){
            var stage=host.stage("b290");
            host.sealPrior(stage,room.a.id(),Set.of(room.a.id(),room.b.id(),room.h.id()));
            set(call(host.bridge,"continuation",new Class<?>[0]),"dispatchVersion","G29|menu|PURSUE");
            assertTrue(host.bridge.onHostFleetEngageSelected(stage.dialog,"pursuit",OptionId.PURSUE,"FID"));
            var tx=(CoopHostedTransfer)get(host.bridge,"hostedTransfer");
            var scene=host.model();
            var s=room.h.session;
            set(host.bridge,"sharedTransitionLocationName",original);
            for(var seat:List.of(room.b,room.a))
                assertTrue(tx.apply(s,room.h.net::isPeerConnected,scene,ACCEPT,seat.id(),"",2));
            assertTrue(tx.apply(s,room.h.net::isPeerConnected,scene,START,room.h.id(),"",3));
            for(var seat:List.of(room.b,room.a))
                assertTrue(tx.apply(s,room.h.net::isPeerConnected,scene,SCENE_READY,seat.id(),"",4));
            var creation=new BattleCreationContext(host.player,FleetGoal.ATTACK,stage.target,FleetGoal.ESCAPE);
            var ui=api(CombatUIAPI.class,(m,a)->null);
            var engine=api(CombatEngineAPI.class,(m,a)->switch(m) {
                case "getContext"->creation; case "getCombatUI"->ui;case "isInCampaign"->true;
                case "getShips"->List.of(); default->null;
            });
            Global.setCombatEngine(engine); room.now.set(8);
            host.bridge.prepareCombatScene(engine);host.bridge.onCombatFrame(engine,8);
            var row=read(room.saved,tx.target,tx.parent);
            System.out.println("H parent scope offered="+original+" actual=Corvus phase="+scene.phase()+" order="+row.get("phase"));
            assertEquals(allowed?CoopBattleTransition.Phase.ACTIVE:CoopBattleTransition.Phase.ABORTED,scene.phase());
            assertEquals(allowed?ENTERED:REVIEW,row.get("phase"));
            assertEquals(tx.operation,row.get("operation"));
            if(!allowed)assertTrue(scene.committedParticipantPlayerIds().isEmpty());
        }
    }
}
