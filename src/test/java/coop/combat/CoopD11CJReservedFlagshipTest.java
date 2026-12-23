package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import coop.net.CoopMessages;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopD11CEDeploymentTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11CJReservedFlagshipTest {
    /** A real native pilot has both a campaign roster and a deployed tactical member. */
    static final class NativePilot implements AutoCloseable{
        final SectorAPI old=Global.getSector();final CombatEngineAPI engine;
        NativePilot(ShipAPI ship,boolean uiAutopilot){
            var m=member(ship.getFleetMemberId());var own=fleet(List.of(m),List.of());
            Global.setSector(api(SectorAPI.class,(n,a)->n.equals("getPlayerFleet")?own:null));
            var manager=api(CombatFleetManagerAPI.class,(n,a)->n.equals("getDeployedCopy")?List.of(m):null);
            engine=api(CombatEngineAPI.class,(n,a)->switch(n){case "getPlayerShip"->ship;case "getFleetManager"->manager;case "isUIAutopilotOn"->uiAutopilot;default->null;});
        }
        public void close(){Global.setSector(old);}
    }
    static ShipAPI shuttle(){return api(ShipAPI.class,(m,a)->switch(m){case "isShuttlePod","isAlive"->true;case "getFleetMemberId"->"command-shuttle";default->null;});}
    @TestFactory Stream<DynamicTest> allRolesKeepNativeShuttleWhenOnlyEscortsDeploy(){
        return IntStream.rangeClosed(2,4).boxed().flatMap(count->IntStream.range(0,count).mapToObj(role->
            DynamicTest.dynamicTest(count+" players role "+role,()->{
                var escort=member(role+"-escort");var body=ship(escort.getId());var pod=shuttle();
                var manager=api(CombatFleetManagerAPI.class,(m,a)->m.equals("getShipFor")?body:null);
                var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getPlayerShip"->pod;case "getFleetManager"->manager;default->null;});
                assertNull(CoopCombatDeploymentSelection.pilot(engine,List.of(escort)),"deployment is not a request to transfer command");
            })));
    }
    @Test void spectatorDoesNotSelectFirstShipEvenWithNullPlayer(){
        var member=member("escort");var escort=ship("escort");
        var manager=api(CombatFleetManagerAPI.class,(m,a)->m.equals("getShipFor")?escort:null);
        var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getFleetManager")?manager:null);
        assertNull(CoopCombatDeploymentSelection.pilot(engine,List.of(member)));
    }
    @Test void deadPilotDoesNotAutomaticallyJumpIntoRemainingEscort(){
        var dead=api(ShipAPI.class,(m,a)->m.equals("getFleetMemberId")?"lost":null);
        var manager=api(CombatFleetManagerAPI.class,(m,a)->m.equals("getShipFor")?ship("escort"):null);
        var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getPlayerShip")?dead:m.equals("getFleetManager")?manager:null);
        assertNull(CoopCombatDeploymentSelection.pilot(engine,List.of(member("escort"))));
    }
    @Test void replicaDoesNotSeizeAnEscortFromNativeShuttle()throws Exception{
        var old=Global.getSector();Global.setSector(null);
        try{
            var pod=shuttle();var escort=ship("escort");var current=new AtomicReference<>(pod);var switches=new AtomicInteger();
            var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getPlayerShip"->current.get();case "getShips"->List.of(escort);case "isEntityInPlay"->true;case "setPlayerShipExternal"->{switches.incrementAndGet();current.set((ShipAPI)a[0]);yield null;}default->null;});
            var replica=new CoopCombatEngineReplica(engine,"A",v->{});
            replica.preferControlMember("");
            var bind=CoopCombatEngineReplica.class.getDeclaredMethod("bindPlayerShip",ShipAPI.class,CoopCombatAuthorityFrame.EntityState.class);bind.setAccessible(true);
            for(int i=0;i<120;i++)bind.invoke(replica,escort,CoopD11BVDeploymentIdentityTest.state("A","escort"));
            assertSame(pod,current.get());assertEquals(0,switches.get());
        }finally{Global.setSector(old);}
    }
    @Test void bridgeSendsDeploymentWithoutChangingNativeCameraOrPilot()throws Exception{
        try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
            var member=member("escort");var own=fleet(List.of(member("flagship"),member),List.of());
            Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?own:m.equals("getPersistentData")?r.saved:null));
            var pod=shuttle();var current=new AtomicReference<>(pod);var switches=new AtomicInteger();
            var manager=api(CombatFleetManagerAPI.class,(m,a)->m.equals("getDeployedCopy")?List.of(member):m.equals("getShipFor")?ship("escort"):null);
            var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getFleetManager"->manager;case "getPlayerShip"->current.get();case "setPlayerShipExternal"->{switches.incrementAndGet();current.set((ShipAPI)a[0]);yield null;}default->null;});
            var bridge=new CoopBattleBridge(r.a.net,r.a.session,r.now::get,new CoopSharedPauseCoordinator());
            var send=CoopBattleBridge.class.getDeclaredMethod("sendLocalCombatInput",CombatEngineAPI.class,long.class,String.class);send.setAccessible(true);
            var round=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
            CoopCombatPause280Test.activate(bridge,r.a.session,r.h.id(),java.util.Set.of(r.a.id()),round);
            CoopCombatPause280Test.resumed(bridge);
            send.invoke(bridge,engine,1000L,round);
            assertSame(pod,current.get());assertEquals(0,switches.get());assertEquals(1,r.a.net.udp.size());
            var msg=CoopMessages.parseDatagram(r.a.net.udp.get(0).data());
            var command=CoopCombatInputCommand.decodeBody(msg.sections().get(0).body());
            assertEquals(List.of("escort"),CoopCombatEngineReplica.unpack(command.deployedMembers()));
            assertNotEquals(new CoopBattleEntityId(r.a.id(),"escort").wireKey(),command.controlledEntityId(),"deployment must not impersonate a piloted escort");
        }
    }
    static CoopCombatInputCommand manifest(String player,long seq){
        return new CoopCombatInputCommand("s","b",player,"lease-"+player,seq,seq,
            CoopCombatInputCommand.deploymentIdentity(player),0,0,0,0,-1,false,false,"")
            .withAutopilot(true).withDeployment(List.of("escort"));
    }
    static CoopCombatInputCommand manual(String player,long seq){
        return new CoopCombatInputCommand("s","b",player,"lease-"+player,seq,seq,
            new CoopBattleEntityId(player,"escort").wireKey(),1,0,0,1,-1,false,false,"");
    }
    @Test void deploymentOnlyRoundTripCannotBeConfusedWithPilotCommands(){
        var command=manifest("A",1);assertTrue(command.deploymentOnly());
        assertEquals(command,CoopCombatInputCommand.decodeBody(command.encodeBody()));
        assertFalse(command.withAim(new org.lwjgl.util.vector.Vector2f(1,2)).deploymentOnly());
        assertFalse(command.withWeaponControl(1,0).deploymentOnly());
        assertFalse(command.withAutopilot(false).deploymentOnly());
    }
    @Test void spectatorTransitionClearsOnlyThatPlayersCommandsAndRejectsLateInput(){
        var a=manual("A",1);var b=manual("B",1);
        var model=new CoopCombatAuthorityModel("s","b","H",Map.of(a.controlledEntityId(),"A",b.controlledEntityId(),"B"));
        model.requireNamespacedPlayerEntities();model.requirePeerSessionAuthorization();
        model.syncPeerSessionBindings(Map.of("A","lease-A","B","lease-B","C","lease-C"));
        assertTrue(model.submitInput(a,"A",100).accepted());assertTrue(model.submitInput(b,"B",100).accepted());
        assertTrue(model.submitInput(manifest("A",2),"A",110).accepted());
        assertNull(model.latestFreshInput(a.controlledEntityId(),110,500));
        assertEquals(b,model.latestFreshInput(b.controlledEntityId(),110,500));
        assertTrue(model.drainFreshActions(a.controlledEntityId(),110,500).isEmpty());
        assertFalse(model.submitInput(a,"A",111).accepted());
        assertFalse(model.submitInput(manifest("B",3),"C",112).accepted());
        assertTrue(model.submitInput(manual("A",3),"A",120).accepted(),"explicit native command transfer can resume piloting");
    }
    @Test void manifestStillRequiresCorrectSessionBattleAndPeerLease(){
        var model=new CoopCombatAuthorityModel("s","b","H",Map.of());
        model.requireNamespacedPlayerEntities();model.requirePeerSessionAuthorization();
        model.syncPeerSessionBindings(Map.of("A","different-lease"));
        assertEquals(CoopCombatAuthorityModel.InputStatus.PEER_SESSION_MISMATCH,model.submitInput(manifest("A",1),"A",100).status());
        assertEquals(CoopCombatAuthorityModel.InputStatus.SENDER_MISMATCH,model.submitInput(manifest("A",1),"B",100).status());
        assertEquals(CoopCombatAuthorityModel.InputStatus.UNKNOWN_PEER,model.submitInput(manifest("C",1),"C",100).status());
    }
    @Test void recreatedSelectedHullStaysInDeploymentManifestAfterNativeRowIsDetached(){
        var m=member("escort");var body=ship("escort");var foreign=ship("foreign");
        var manager=api(CombatFleetManagerAPI.class,(n,a)->n.equals("getDeployedCopy")?List.of():null);
        var engine=api(CombatEngineAPI.class,(n,a)->switch(n){case "getFleetManager"->manager;case "getShips"->List.of(body,foreign,shuttle());case "isEntityInPlay"->true;default->null;});
        assertEquals(List.of(m),CoopCombatDeploymentSelection.members(engine,fleet(List.of(m,member("flagship")),List.of())));
    }
    @Test void explicitTransferIsKeptAndClearingPreferenceStopsFurtherReplicaSeizures()throws Exception{
        var old=Global.getSector();Global.setSector(null);
        try{
            var pod=shuttle();var escort=ship("escort");var current=new AtomicReference<>(pod);var switches=new AtomicInteger();
            var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getPlayerShip"->current.get();case "setPlayerShipExternal"->{switches.incrementAndGet();current.set((ShipAPI)a[0]);yield null;}default->null;});
            var replica=new CoopCombatEngineReplica(engine,"A",v->{});
            var bind=CoopCombatEngineReplica.class.getDeclaredMethod("bindPlayerShip",ShipAPI.class,CoopCombatAuthorityFrame.EntityState.class);bind.setAccessible(true);
            var state=CoopD11BVDeploymentIdentityTest.state("A","escort");
            replica.preferControlMember("escort");bind.invoke(replica,escort,state);assertSame(escort,current.get());
            current.set(pod);replica.preferControlMember("");
            for(int i=0;i<120;i++)bind.invoke(replica,escort,state);
            assertSame(pod,current.get());assertEquals(1,switches.get());
        }finally{Global.setSector(old);}
    }
}
