package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.net.*;
import coop.session.*;
import coop.time.CoopSharedPauseCoordinator;
import java.lang.reflect.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Observable bridge behavior, run unchanged before and after the input refactor. */
class CoopCombatInputFlow306Test {
    static final class Net extends CoopNetService {
        final Set<String> connected = new HashSet<>();
        final Map<String,Long> attached = new HashMap<>(), confirmed = new HashMap<>();
        @Override public long peerConnectionGeneration(String id) { return attached.getOrDefault(id,0L); }
        @Override public boolean isPeerConnectionProven(long generation,String id) {
            return connected.contains(id) && generation==peerConnectionGeneration(id)
                    && Objects.equals(confirmed.get(id),generation);
        }
        public CoopConnectionRole role() { return CoopConnectionRole.HOST; }
        public boolean isConnected() { return true; }
        public boolean isPeerConnected(String player) { return connected.contains(player); }
    }

    static final class Hull {
        final String id;
        final Vector2f location = new Vector2f(), velocity = new Vector2f(12, 34);
        final List<ShipCommand> commands = new ArrayList<>();
        int nativeAdvances;
        boolean alive = true, hulk, ally;
        String unpiloted="";
        final ShipAIPlugin nativeAI = api(ShipAIPlugin.class, (m, a) -> {
            if (m.equals("advance")) nativeAdvances++;
            return null;
        });
        ShipAIPlugin ai = nativeAI;
        final ShipAPI ship;
        Hull(String id) { this.id = id; ship = createShip(); }
        private ShipAPI createShip() { return api(ShipAPI.class, (m, a) -> switch (m) {
            case "getFleetMemberId" -> id;
            case "isAlive" -> alive;
            case "isHulk" -> hulk;
            case "isFighter","isDrone","isShuttlePod","isStationModule" -> m.equals(unpiloted);
            case "getLocation" -> location;
            case "getVelocity", "getMouseTarget" -> velocity;
            case "getCollisionRadius" -> 50f;
            case "getShipAI" -> ai;
            case "setShipAI" -> { ai = (ShipAIPlugin) a[0]; yield null; }
            case "getAllWeapons", "getWeaponGroupsCopy" -> List.of();
            case "giveCommand" -> { commands.add((ShipCommand) a[0]); yield null; }
            case "setAlly" -> { ally = (boolean) a[0]; yield null; }
            case "isAlly" -> ally;
            default -> null;
        }); }
    }

    static final class Rig implements AutoCloseable {
        final Net net = new Net();
        final CoopSessionState session;
        final CoopBattleBridge bridge;
        final List<ShipAPI> ships = new ArrayList<>();
        final Map<ShipAPI, String> identities = new IdentityHashMap<>();
        final Map<String, FleetMemberAPI> members = new LinkedHashMap<>();
        final Map<FleetMemberAPI, Hull> deployed = new IdentityHashMap<>();
        final List<String> spawned = new ArrayList<>();
        final List<String> reservations = new ArrayList<>();
        final List<FleetMemberAPI> reserves = new ArrayList<>();
        final List<Hull> hulls = new ArrayList<>();
        boolean failSpawn, failShipRead;
        float mapWidth = 20000;
        final CombatFleetManagerAPI manager = api(CombatFleetManagerAPI.class, (m, a) -> switch (m) {
            case "getReservesCopy" -> new ArrayList<>(reserves);
            case "addToReserves" -> { reserves.add((FleetMemberAPI) a[0]); reservations.add(((FleetMemberAPI) a[0]).getId()); yield null; }
            case "getShipFor" -> deployed.containsKey(a[0]) ? deployed.get(a[0]).ship : null;
            case "spawnFleetMember" -> {
                var member = (FleetMemberAPI) a[0];
                spawned.add(member.getId());
                if (failSpawn) throw new IllegalStateException("injected spawn failure");
                var hull = add(member.getId());
                hull.location.set((Vector2f) a[1]);
                deployed.put(member, hull);
                yield hull.ship;
            }
            default -> null;
        });
        final CombatEngineAPI engine = api(CombatEngineAPI.class, (m, a) -> switch (m) {
            case "getShips" -> { if (failShipRead) throw new IllegalStateException("injected getShips failure"); yield ships; }
            case "getFleetManager" -> manager;
            case "getMapWidth" -> mapWidth;
            case "getMapHeight" -> 20000f;
            case "isEntityInPlay" -> ships.contains(a[0]) || deployed.values().stream().anyMatch(h -> h.ship == a[0]);
            case "removeEntity" -> { ships.remove(a[0]); yield null; }
            default -> null;
        });
        Rig(int guests) throws Exception {
            var ids = new ArrayDeque<>(List.of("lobby", "host", "session"));
            session = new CoopSessionState(ids::removeFirst);
            session.startHost("H");
            for (int n = 0; n < guests; n++) {
                String player = "p" + n;
                session.hostAcceptGuest(new CoopPlayerInfo(player, player), 3);
                session.hostAcceptHandshakeForPeer(player);
                session.peerRegistry().recordSeedLock(player, 1, "seed", "fingerprint");
                net.connected.add(player);
                net.attached.put(player,n+1L);
                if(session.peerRegistry().find(player).orElseThrow().handshakeValidated())
                    net.confirmed.put(player,n+1L);
            }
            session.recordSeedLock(1, "seed", "fingerprint");
            bridge = new CoopBattleBridge(net, session, () -> 100L, new CoopSharedPauseCoordinator());
            var transition = new CoopBattleTransition("session", "transition", "battle", "host",
                    new TreeSet<>(net.connected), 0);
            transition.apply(CoopBattleTransition.Action.OFFER, "host", "", 0);
            for (String player : new TreeSet<>(net.connected)) transition.apply(CoopBattleTransition.Action.ACCEPT, player, "", 0);
            transition.apply(CoopBattleTransition.Action.START, "host", "", 0);
            for (String player : new TreeSet<>(net.connected)) transition.apply(CoopBattleTransition.Action.SCENE_READY, player, "", 0);
            transition.apply(CoopBattleTransition.Action.COMMIT, "host", "", 0);
            field("sharedBattleTransition", transition);
            field("localBattleActive", true);
            field("sawCombatFrame", true);
            field("localBattleSharesTransition", true);
            bridge.setCombatEntityMapper(identities::get);
            bridge.setRemoteCombatMemberResolver(members::get);
        }
        void field(String name, Object value) throws Exception {
            var field = CoopBattleBridge.class.getDeclaredField(name);
            field.setAccessible(true); field.set(bridge, value);
        }
        String id(String player, String member) { return new CoopBattleEntityId(player, member).wireKey(); }
        Hull add(String entity) {
            var hull = new Hull(entity); hulls.add(hull); ships.add(hull.ship); identities.put(hull.ship, entity); return hull;
        }
        FleetMemberAPI member(String entity) {
            var spec = api(ShipHullSpecAPI.class, (m, a) -> m.equals("getCollisionRadius") ? 50f : null);
            var member = api(FleetMemberAPI.class, (m, a) -> switch (m) {
                case "getId" -> entity; case "getHullSpec" -> spec; default -> null;
            });
            members.put(entity, member); return member;
        }
        CoopCombatInputCommand input(String player, String member, long sequence, float throttle) {
            return new CoopCombatInputCommand("session", "battle", player,
                    session.peerRegistry().find(player).orElseThrow().peerSessionId(), sequence, 100,
                    id(player, member), throttle, 0, 0, 0, -1, false, false, "");
        }
        void queue(CoopCombatInputCommand input, long received) { bridge.enqueueCombatInput(input.playerId(), input, received); }
        void frame(long now) throws Exception {
            var method = CoopBattleBridge.class.getDeclaredMethod("applyQueuedCombatInputs", CombatEngineAPI.class, long.class, String.class);
            method.setAccessible(true);
            try { method.invoke(bridge, engine, now, "battle"); }
            catch (InvocationTargetException error) { throw new AssertionError(error.getCause()); }
        }
        void advance() { for (var hull : hulls) if (hull.ai != null) hull.ai.advance(.01f); }
        public void close() { bridge.close(); }
    }

    @TestFactory List<DynamicTest> sameMemberNamesStayIsolatedInThreeAndFourPlayerRooms() {
        var cases = new ArrayList<DynamicTest>();
        for (int guests : new int[]{2, 3}) cases.add(DynamicTest.dynamicTest("players=" + (guests + 1), () -> {
            try (var r = new Rig(guests)) {
                for (int n = 0; n < guests; n++) {
                    r.add(r.id("p" + n, "same"));
                    r.queue(r.input("p" + n, "same", 1, n == 0 ? 1 : -1), 100);
                }
                r.frame(100); r.advance();
                assertTrue(r.hulls.get(0).commands.contains(ShipCommand.ACCELERATE));
                for (int n = 1; n < guests; n++) assertTrue(r.hulls.get(n).commands.contains(ShipCommand.ACCELERATE_BACKWARDS));
                r.net.connected.remove("p0");
                for (var hull : r.hulls) hull.commands.clear();
                r.frame(110); r.advance();
                assertTrue(r.hulls.get(0).commands.isEmpty());
                for (int n = 1; n < guests; n++) assertTrue(r.hulls.get(n).commands.contains(ShipCommand.ACCELERATE_BACKWARDS));
            }
        }));
        return cases;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"isFighter","isDrone","isShuttlePod","isStationModule","dead"})
    void n18NonPilotsCannotInheritAnOriginalHullCommand(String kind)throws Exception{
        try(var r=new Rig(1)){
            var a=r.add(r.id("p0","a"));
            r.queue(r.input("p0","a",1,1),100);r.frame(100);r.advance();
            assertTrue(a.commands.contains(ShipCommand.ACCELERATE));a.commands.clear();
            a.unpiloted=kind;a.alive=!kind.equals("dead");
            r.queue(r.input("p0","a",2,-1),110);r.frame(110);r.advance();
            assertTrue(a.commands.isEmpty());assertSame(a.nativeAI,a.ai);
            var escort=r.add(r.id("p0","escort"));
            r.queue(r.input("p0","escort",3,-1),120);r.frame(120);r.advance();
            assertTrue(escort.commands.contains(ShipCommand.ACCELERATE_BACKWARDS));
        }
    }

    @Test void n21DetachedUnitBetweenSelectionAndAiAdvanceNeverFires(){
        var a=new Hull("Azimuth");var pilot=new CoopCombatPilotShipAI(a.ship,a.nativeAI);
        var cmd=new CoopCombatInputCommand("s","b","p0","lease",1,100,
                new CoopBattleEntityId("p0","Azimuth").wireKey(),1,0,1,0,-1,true,false,"");
        pilot.setInput(cmd);a.unpiloted="isShuttlePod";pilot.advance(.1f);
        assertTrue(a.commands.isEmpty());a.unpiloted="";pilot.advance(.1f);
        assertTrue(a.commands.isEmpty(),"no replay after temporary reassignment");
    }

    @Test void duplicateStableIdentityRestoresBothShipsAndCannotSteerEither() throws Exception {
        try (var r = new Rig(1)) {
            var first = r.add(r.id("p0", "a")); r.queue(r.input("p0", "a", 1, 1), 100); r.frame(100);
            assertNotSame(first.nativeAI, first.ai);
            var second = r.add(r.id("p0", "a")); r.frame(110); r.advance();
            assertSame(first.nativeAI, first.ai); assertSame(second.nativeAI, second.ai);
            assertTrue(first.commands.isEmpty()); assertTrue(second.commands.isEmpty());
        }
    }

    @Test void switchingPilotReturnsPreviousShipToNativeAiAndCloseRestoresBoth() throws Exception {
        try (var r = new Rig(1)) {
            var a = r.add(r.id("p0", "a")); var b = r.add(r.id("p0", "b"));
            r.queue(r.input("p0", "a", 1, 1), 100); r.frame(100); r.advance(); a.commands.clear();
            assertSame(b.nativeAI, b.ai, "unpiloted escorts keep their AI");
            r.queue(r.input("p0", "b", 2, -1), 110); r.frame(110); r.advance();
            assertTrue(a.commands.isEmpty()); assertEquals(1, a.nativeAdvances);
            assertTrue(b.commands.contains(ShipCommand.ACCELERATE_BACKWARDS));
            r.bridge.close(); assertSame(a.nativeAI, a.ai); assertSame(b.nativeAI, b.ai);
        }
    }

    @Test void staleFutureAndRenewedLeasePacketsNeverDeploy() throws Exception {
        try (var r = new Rig(1)) {
            r.member(r.id("p0", "a"));
            r.queue(r.input("p0", "a", 1, 1), 0); r.frame(1001);
            r.queue(r.input("p0", "a", 2, 1), 2000); r.frame(1100);
            r.queue(r.input("p0", "a", 3, 1), 1200);
            r.session.peerRegistry().markHandshakeValidated("p0", "session"); r.frame(1200);
            assertTrue(r.spawned.isEmpty()); assertTrue(r.reserves.isEmpty());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"same","old","futureShip","reverseTime","wrongOwner","duplicateShip","replacedLease"})
    void staleIntentCannotSpendADeploymentOrMoveAnAmbiguousShip(String cut)throws Exception{
        try(var r=new Rig(2)){
            var a=r.add(r.id("p0","a"));r.member(r.id("p0","escort"));r.member(r.id("p0","extra"));
            var pilot=r.input("p0","a",9,1);
            r.queue(pilot,100);r.frame(100);r.advance();assertTrue(a.commands.contains(ShipCommand.ACCELERATE));a.commands.clear();
            String lease=pilot.peerSessionId();
            if(cut.equals("replacedLease")){
                r.member(r.id("p0","reserve"));
                r.queue(r.input("p0","a",10,-1).withDeployment(List.of("escort","extra","reserve")),101);r.frame(101);
                assertEquals(2,r.spawned.size());r.session.peerRegistry().markHandshakeValidated("p0","session");
                r.frame(110);assertEquals(2,r.spawned.size(),"unissued manifest entries belong to the first lease");
                assertSame(a.nativeAI,a.ai);r.queue(r.input("p0","a",1,-1).withDeployment(List.of("reserve")),111);
                r.frame(111);r.advance();assertEquals(3,r.spawned.size());assertTrue(a.commands.contains(ShipCommand.ACCELERATE_BACKWARDS));return;
            }
            if(cut.equals("duplicateShip")){
                var twin=r.add(r.id("p0","a"));
                r.queue(r.input("p0","a",10,-1),105);r.frame(105);r.advance();assertTrue(a.commands.isEmpty());
                r.ships.remove(twin.ship);r.frame(110);r.advance();assertTrue(a.commands.isEmpty(),"never resume a command from ambiguous ownership");
                r.queue(r.input("p0","a",10,-1),111);r.frame(111);r.advance();assertTrue(a.commands.isEmpty(),"duplicate of the ambiguous packet");
                r.queue(r.input("p0","a",11,-1),112);r.frame(112);r.advance();assertTrue(a.commands.contains(ShipCommand.ACCELERATE_BACKWARDS));return;
            }
            var cmd=new CoopCombatInputCommand("session","battle","p0",lease,
                cut.equals("same")?9:cut.equals("reverseTime")||cut.equals("wrongOwner")?10:8,cut.equals("reverseTime")?99:101,
                r.id(cut.equals("wrongOwner")?"p1":"p0",cut.equals("futureShip")?"extra":"a"),-1,0,0,0,-1,false,false,"")
                .withDeployment(List.of("escort"));
            r.queue(CoopCombatInputCommand.decodeBody(cmd.encodeBody()),105);r.frame(105);
            assertTrue(r.spawned.isEmpty(),"a rejected command cannot request or deploy any member");
            r.queue(r.input("p0","a",11,-1).withDeployment(List.of("escort")),110);r.frame(110);r.advance();
            assertEquals(List.of(r.id("p0","escort")),r.spawned);assertTrue(a.commands.contains(ShipCommand.ACCELERATE_BACKWARDS));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={2,3})
    void g16MovementAfterRotationRunsOnlyOnTheOriginalHullAndReturnsItsOwnFrame(int seats)throws Exception{
        try(var p=new CoopCombatPause280Test.Party(seats)){
            var r=p.room;var host=p.host();var guest=p.bridges.get(r.a);
            var session=r.h.session.sessionId();var id=r.a.id();var entity=new CoopBattleEntityId(id,"m1").wireKey();
            String oldLease=r.a.session.peerSessionId();
            String lease=CoopMultiplayerLifecycle285Test.renew(r,r.a);assertNotEquals(lease,oldLease);
            CoopCombatPause280Test.resumed(guest);
            var ctrl=(CoopCombatPilotInputCollector)CoopDelegatedBattleCoordinatorTest.get(guest,"combatInputCollector");
            var local=new Hull("m1");var remote=new Hull("m1");var other=new Hull("m1");
            var ships=seats==3?List.of(remote.ship,other.ship):List.of(remote.ship);
            var engine=api(CombatEngineAPI.class,(m,a)->switch(m){
                case "getShips"->ships;case "isEntityInPlay"->ships.contains(a[0]);
                case "getMissiles","getProjectiles","getBeams"->List.of();default->null;
            });
            String second=new CoopBattleEntityId(r.b.id(),"m1").wireKey();
            host.setCombatEntityMapper(ship->ship==remote.ship?entity:ship==other.ship?second:null);
            var send=CoopBattleBridge.class.getDeclaredMethod("sendLocalCombatInput",CombatEngineAPI.class,long.class,String.class);
            send.setAccessible(true);var apply=CoopBattleBridge.class.getDeclaredMethod("applyQueuedCombatInputs",CombatEngineAPI.class,long.class,String.class);
            apply.setAccessible(true);
            var capture=new CoopCombatAuthorityCapture();
            for(int i=0;i<3;i++){
                long now=3000+100*i;boolean automatic=i==1;
                try(var stage=new CoopD11CJReservedFlagshipTest.NativePilot(local.ship,!automatic)){
                    var input=api(com.fs.starfarer.api.input.InputEventAPI.class,(m,a)->switch(m){
                        case "isControlDownEvent"->"SHIP_TURN_RIGHT".equals(a[0])||"SHIP_ACCELERATE".equals(a[0]);
                        default->null;
                    });
                    ctrl.capture(List.of(input));ctrl.afterNativeUi(stage.engine);
                    assertEquals(automatic,ctrl.autopilot());r.a.net.udp.clear();
                    send.invoke(guest,stage.engine,now,p.battle);
                }
                assertEquals(1,r.a.net.udp.size());var wire=CoopMessages.parseDatagram(r.a.net.udp.get(0).data());
                var commands=wire.sections().stream().map(t->CoopCombatInputCommand.decodeBody(t.body())).toList();
                var last=commands.stream().max(java.util.Comparator.comparingLong(CoopCombatInputCommand::inputSequence)).orElseThrow();
                assertEquals(lease,last.peerSessionId());assertEquals(entity,last.controlledEntityId());
                assertEquals(automatic,last.autopilot());assertEquals(1f,last.turn());
                var old=new CoopCombatInputCommand(session,p.battle,id,oldLease,700+i,now,entity,-1,0,-1,0,-1,false,false,"");
                host.enqueueCombatInput(id,CoopCombatInputCommand.decodeBody(old.encodeBody()),now);
                var queue=(Deque<?>)CoopDelegatedBattleCoordinatorTest.get(host,"queuedCombatInputs");assertTrue(queue.isEmpty());
                for(int j=0;j<2;j++)for(var cmd:commands)host.enqueueCombatInput(id,cmd,now);
                assertFalse(queue.isEmpty());apply.invoke(host,engine,now,p.battle);
                assertEquals(i+1,((Number)CoopDelegatedBattleCoordinatorTest.get(host,"acceptedPilotPackets")).intValue());
                remote.commands.clear();remote.ai.advance(.1f);assertEquals(i==0?0:1,remote.nativeAdvances);
                assertEquals(!automatic,remote.commands.contains(ShipCommand.TURN_RIGHT));
                assertFalse(remote.commands.contains(ShipCommand.TURN_LEFT));
                assertTrue(other.commands.isEmpty());assertSame(other.nativeAI,other.ai);
                // The engine fixture advances one coordinate only after an actual authority giveCommand.
                if(remote.commands.contains(ShipCommand.ACCELERATE))remote.location.x+=12;
                var snap=capture.capture(engine,session,p.battle,r.h.id(),i+1,ship->ship==remote.ship?entity:second);
                var echo=CoopCombatAuthorityFrame.decodeBody(snap.encodeBody());
                var data=echo.entities().stream().filter(e->entity.equals(e.entityId())).findFirst().orElseThrow();
                assertEquals(id,data.ownerPlayerId());assertEquals(i<2?12f:24f,data.x());
                System.out.println("G16 owner=A tick="+echo.authorityTick()+" seq="+last.inputSequence()+" automatic="+automatic+" aiTicks="+remote.nativeAdvances+" x="+data.x());
            }
            var retire=CoopBattleBridge.class.getDeclaredMethod("retireLocalBattleScene");
            retire.setAccessible(true);retire.invoke(host);assertSame(remote.nativeAI,remote.ai);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={2,3})
    void hostedDeploymentReportAfterAllPilotDatagramsLostAdmitsOnlyLiveMembers(int seats)throws Exception {
        try(var p=new CoopCombatPause280Test.Party(seats);var env=new Rig(1)){
            var r=p.room;var host=p.host();var guest=p.bridges.get(r.a);var sid=r.h.session.sessionId();
            String owner=r.a.id(),lease=r.a.session.peerSessionId(),entity=new CoopBattleEntityId(owner,"5b58").wireKey();
            env.member(entity);host.setRemoteCombatMemberResolver(env.members::get);host.setCombatEntityMapper(env.identities::get);
            var publish=CoopBattleBridge.class.getDeclaredMethod("sendAuthorityStateFrame",CombatEngineAPI.class,long.class,String.class);
            publish.setAccessible(true);publish.invoke(host,env.engine,1000L,p.battle);
            var server=(CoopCombatSyncServer)CoopDelegatedBattleCoordinatorTest.get(host,"syncServer");assertNotNull(server);
            var epoch=server.epoch;assertTrue(server.readyForInput(owner,lease));
            var reports=new ArrayList<CoopCombatSyncJson>();
            try(var replica=new CoopCombatSyncClient(sid,p.battle,r.h.id(),owner,lease,reports::add,false)){
                CoopDelegatedBattleCoordinatorTest.set(guest,"syncClient",replica);
                CoopCombatPause280Test.hello(guest,epoch,true);guest.handle(CoopCombatPause280Test.state(guest,epoch,0,false));
                var snap=new CoopCombatAuthorityFrame(sid,p.battle,r.h.id(),1,5,List.of(),List.of(),List.of());
                replica.applied(new CoopCombatSyncClient.Publication(snap,1001,1,Map.of(),Map.of(),List.of(),false,"",0,0,""),10,1001);
                try(var stage=new CoopD11CJReservedFlagshipTest.NativePilot(new Hull("5b58").ship,true)){
                    var send=CoopBattleBridge.class.getDeclaredMethod("sendLocalCombatInput",CombatEngineAPI.class,long.class,String.class);
                    send.setAccessible(true);send.invoke(guest,stage.engine,1002L,p.battle);
                }
                assertFalse(r.a.net.udp.isEmpty());r.a.net.udp.clear();replica.tick(1003);
                var report=reports.stream().filter(t->"REPORT".equals(t.getString("action"))).findFirst().orElseThrow();
                assertEquals(List.of("5b58"),CoopDeploymentReport.page(report,0));
                var message=new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,sid,32,1004,report.toString(),owner);
                var wrong=new CoopCombatSyncJson(report.toString()).put("lease","stale");
                server.handle(new CoopMessages.Message(message.type(),sid,31,1004,wrong.toString(),owner),1004);
                var pending=(Map<?,?>)CoopDelegatedBattleCoordinatorTest.get(host,"remoteDeploymentRequests");
                assertTrue(pending.isEmpty());
                server.handle(message,1005);server.handle(message,1006);assertEquals(Map.of(entity,owner),pending);
                var apply=CoopBattleBridge.class.getDeclaredMethod("applyQueuedCombatInputs",CombatEngineAPI.class,long.class,String.class);
                apply.setAccessible(true);apply.invoke(host,env.engine,1007L,p.battle);apply.invoke(host,env.engine,1010L,p.battle);
                assertEquals(List.of(entity),env.spawned);
                assertEquals(0,((Number)CoopDelegatedBattleCoordinatorTest.get(host,"acceptedPilotPackets")).intValue());
                assertSame(env.hulls.get(0).nativeAI,env.hulls.get(0).ai);
            }
        }
    }

    @Test void directAndManifestDeploymentShareTwoAttemptsInQueueOrder() throws Exception {
        try (var r = new Rig(1)) {
            for (String member : List.of("a", "b", "c")) r.member(r.id("p0", member));
            r.queue(r.input("p0", "a", 1, 1).withDeployment(List.of("a", "b", "c")), 100);
            r.frame(100);
            assertEquals(List.of(r.id("p0", "a"), r.id("p0", "b")), r.spawned);
            assertEquals(new Vector2f(), r.hulls.get(0).velocity);
            r.frame(110);
            assertEquals(List.of(r.id("p0", "a"), r.id("p0", "b"), r.id("p0", "c")), r.spawned);
            assertEquals(3, r.hulls.size());
        }
    }

    @Test void manifestReusesInPlayNativeMemberWithoutMovingIt() throws Exception {
        try (var r = new Rig(1)) {
            var member = r.member(r.id("p0", "a"));
            var existing = new Hull(r.id("p0", "a")); existing.location.set(17, 29);
            r.deployed.put(member, existing);
            var observer = new CoopCombatInputCommand("session", "battle", "p0",
                    r.session.peerRegistry().find("p0").orElseThrow().peerSessionId(), 1, 100,
                    CoopCombatInputCommand.deploymentIdentity("p0"), 0, 0, 0, 0, -1, false, false, "")
                    .withAutopilot(true).withDeployment(List.of("a"));
            r.queue(observer, 100); r.frame(100);
            assertTrue(r.spawned.isEmpty()); assertTrue(r.reserves.isEmpty());
            assertEquals(new Vector2f(17, 29), existing.location);
            assertEquals(new Vector2f(12, 34), existing.velocity);
            assertSame(existing.nativeAI, existing.ai); assertTrue(existing.ally);
        }
    }

    @Test void failedSpawnWaitsForCooldownThenRetriesSameMember() throws Exception {
        try (var r = new Rig(1)) {
            r.member(r.id("p0", "a")); r.failSpawn = true;
            r.queue(r.input("p0", "a", 1, 1), 100); r.frame(100);
            r.queue(r.input("p0", "a", 2, 1), 1099); r.frame(1099);
            assertEquals(1, r.spawned.size());
            r.failSpawn = false; r.queue(r.input("p0", "a", 3, 1), 1100); r.frame(1100);
            assertEquals(2, r.spawned.size()); assertEquals(1, r.hulls.size());
            assertEquals(List.of(r.id("p0", "a")), r.reservations);
        }
    }

    @Test void directDeploymentAddsReserveBeforeNoSafeSlotAndStillHonorsCooldown() throws Exception {
        try (var r = new Rig(1)) {
            r.member(r.id("p0", "a")); r.mapWidth = 100;
            r.queue(r.input("p0", "a", 1, 1), 100); r.frame(100);
            assertEquals(1, r.reserves.size()); assertTrue(r.spawned.isEmpty());
            r.mapWidth = 20000; r.queue(r.input("p0", "a", 2, 1), 1099); r.frame(1099);
            assertTrue(r.spawned.isEmpty());
            r.queue(r.input("p0", "a", 3, 1), 1100); r.frame(1100);
            assertEquals(1, r.spawned.size());
        }
    }

    @Test void failedShipReadClearsPreviousPilotInputWithoutConsumingQueue() throws Exception {
        try (var r = new Rig(1)) {
            var ship = r.add(r.id("p0", "a")); r.queue(r.input("p0", "a", 1, 1), 100); r.frame(100);
            r.failShipRead = true; r.queue(r.input("p0", "a", 2, -1), 110); r.frame(110); r.advance();
            assertTrue(ship.commands.isEmpty());
            r.failShipRead = false; r.frame(120); r.advance();
            assertTrue(ship.commands.contains(ShipCommand.ACCELERATE_BACKWARDS));
        }
    }
}
