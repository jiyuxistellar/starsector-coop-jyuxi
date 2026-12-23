package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopFleetTacticalInputTest {
    @Test void v215OrderSurvivesImmediateMapClosureAndAutopilotTracksTheNativeUi(){
        var map=new AtomicReference<>(true);
        var ordered=new AtomicReference<>(false);
        var tasks=proxy(CombatTaskManagerAPI.class,(m,a)->m.equals("isInFullRetreat")?ordered.get():null);
        var manager=proxy(CombatFleetManagerAPI.class,(m,a)->m.equals("getTaskManager")?tasks:null);
        var ui=proxy(CombatUIAPI.class,(m,a)->m.equals("isShowingCommandUI")?map.get():null);
        var engine=proxy(CombatEngineAPI.class,(m,a)->switch(m){
            case "getCombatUI" -> ui;
            case "isUIAutopilotOn" -> !ordered.get();
            case "getShips" -> List.of();
            case "getFleetManager" -> manager;
            default -> null;
        });
        var i=new CoopFleetTacticalInput();
        var pilot=new CoopCombatPilotInputCollector();
        i.replicaScope("b","L");
        pilot.afterNativeUi(engine);assertFalse(pilot.autopilot());
        i.before(engine,List.of(proxy(InputEventAPI.class,(m,a)->m.equals("isMouseDownEvent")?true:null)),"a",s->"");
        ordered.set(true);map.set(false);
        i.after(engine,"a",s->"");
        pilot.afterNativeUi(engine);assertTrue(pilot.autopilot());
        assertEquals(CoopFleetCommand.Action.FULL_RETREAT,i.next().action());i.sent();
        for(int n=0;n<10;n++)i.after(engine,"a",s->"");
        assertNull(i.next());
        ordered.set(false);pilot.afterNativeUi(engine);assertFalse(pilot.autopilot());
    }
    @Test void flagshipPodCannotReplaceRetainedHulkOrReplayFirstObservation(){
        var j=new CoopCombatParticipantJournal();
        var h=proxy(ShipAPI.class,(m,a)->m.equals("isHulk")?true:null);
        var pod=proxy(ShipAPI.class,(m,a)->m.equals("isShuttlePod")?true:null);
        var live=proxy(ShipAPI.class,(m,a)->m.equals("getHitpoints")?54f:null);
        String wire=new CoopBattleEntityId("A","fleet-member:968b").wireKey();
        var seen=new java.util.ArrayList<String>();
        for(int i=0;i<5000;i++)j.observe(List.of(h,pod,live),s->wire,(id,ship)->seen.add(id));
        assertEquals(List.of(wire),seen);assertTrue(j.witnessed(wire,h));
        assertEquals(List.of("968b"),j.finish().get(0).destroyedMemberIds());
    }
    @Test void nativeFullRetreatWaitsForFirstSimulationAndDoesNotLeakAcrossLeases(){
        for(boolean replaced:List.of(false,true)) {
            var clicked=new AtomicReference<>(false);
            var tasks=proxy(CombatTaskManagerAPI.class,(m,a)->m.equals("isInFullRetreat")?clicked.get():null);
            var manager=proxy(CombatFleetManagerAPI.class,(m,a)->m.equals("getTaskManager")?tasks:null);
            var ui=proxy(CombatUIAPI.class,(m,a)->m.equals("isShowingCommandUI")?true:null);
            var engine=proxy(CombatEngineAPI.class,(m,a)->switch(m){
                case "getCombatUI" -> ui;
                case "getShips" -> List.of();
                case "getFleetManager" -> manager;
                default -> null;
            });
            var input=new CoopFleetTacticalInput();
            input.replicaScope("b","initial");
            var click=proxy(InputEventAPI.class,(m,a)->m.equals("isMouseUpEvent")?true:null);
            input.before(engine,List.of(click),"a",s->"");
            clicked.set(true);input.after(engine,"a",s->"");
            assertNotNull(input.next());
            assertNull(input.nextReplicaOrder(null));
            assertNull(input.nextReplicaOrder(new CoopCombatAuthorityFrame("s","b","h",1,0,List.of(),List.of(),List.of())));
            assertNull(input.nextReplicaOrder(new CoopCombatAuthorityFrame("s","other","h",2,10,List.of(),List.of(),List.of())));
            input.replicaScope("b",replaced?"new":"initial");
            var first=new CoopCombatAuthorityFrame("s","b","h",2,10,List.of(),List.of(),List.of());
            if(replaced)assertNull(input.nextReplicaOrder(first));
            else {
                assertEquals(CoopFleetCommand.Action.FULL_RETREAT,input.nextReplicaOrder(first).action());
                input.sent();assertNull(input.nextReplicaOrder(first));
            }
        }
    }
    @Test void eachGuestCanBeAuthorityAndOnlyTheRequestingSeatReceivesTheResult() {
        Map<String, String> leases = Map.of("A", "lease-a", "B", "lease-b", "C", "lease-c");
        for (String authority : leases.keySet()) {
            var binding = new CoopDelegatedBattleCoordinator.Binding("battle", authority, leases.keySet(), leases,
                    "npc", "enemy", "system", "permit");
            for (String guest : binding.replicas()) {
                var order = new CoopFleetCommand.Request("session", "battle", guest, 1L, 0L,
                        CoopFleetCommand.Action.ESCORT_TARGET, new CoopBattleEntityId(guest, "ai").wireKey(),
                        new CoopBattleEntityId(authority, "flagship").wireKey());
                var request = CoopMessages.fleetCommandRequest("session", 5L, 70L, order, authority, leases.get(guest)).withSenderId(guest);
                assertTrue(CoopDelegatedControlRoute.checkTacticalControl(request, CoopMessages.payload(request), binding, CoopBattleTransition.Phase.ACTIVE));
                assertEquals(authority, CoopDelegatedControlRoute.directedRecipient(request, CoopMessages.payload(request), binding));
                var fromAuthority = CoopMessages.fleetCommandRequest("session", 5L, 70L, order, authority, leases.get(guest)).withSenderId(authority);
                assertFalse(CoopDelegatedControlRoute.checkTacticalControl(fromAuthority, CoopMessages.payload(fromAuthority), binding, CoopBattleTransition.Phase.ACTIVE));
                var result = new CoopFleetCommand.Result("session", "battle", guest, 1L, 1L, CoopFleetCommand.Code.APPLIED, "done");
                var response = CoopMessages.fleetCommandResult("session", 6L, 80L, result, guest, leases.get(guest)).withSenderId(authority);
                assertTrue(CoopDelegatedControlRoute.checkTacticalControl(response, CoopMessages.payload(response), binding, CoopBattleTransition.Phase.ACTIVE));
                assertEquals(guest, CoopDelegatedControlRoute.directedRecipient(response, CoopMessages.payload(response), binding));
                var forged = CoopMessages.fleetCommandResult("session", 7L, 81L, result, guest, leases.get(authority)).withSenderId(authority);
                assertThrows(IllegalArgumentException.class,
                        () -> CoopDelegatedControlRoute.directedRecipient(forged, CoopMessages.payload(forged), binding));
            }
        }
    }

    @Test void staleTacticalCommandsRetryForEachSeatPastTheFifthResponseAndExposeExhaustion() {
        for (String actor:List.of("H","A","B","C")) {
            var input=new CoopFleetTacticalInput();
            input.scope("battle");
            String member=new CoopBattleEntityId(actor,"escort").wireKey();
            for (int attempt=1;attempt<=13;attempt++) {
                var order=new CoopFleetCommand.Request("session","battle",actor,attempt,attempt-1,
                        CoopFleetCommand.Action.ESCORT_TARGET,member,"leader");
                assertEquals(attempt<=12,input.result(order,CoopFleetCommand.Code.STALE_REVISION));
                if (attempt<=12) {
                    assertEquals(member,input.next().member());
                    input.sent();
                } else {
                    assertNull(input.next());
                }
            }
        }
    }

    @Test void nativePursuitReceiptsRetainTheSixtyFifthFleetAndLargeLossRosters() {
        var losses=new java.util.LinkedHashSet<String>();
        for (int i=0;i<513;i++) losses.add("native-member-"+i+"-"+ "id".repeat(45));
        var survivor=Map.of("remaining",new CoopPursuitDamage.Ship(500,950));
        var outcome=new CoopPursuitDamage(losses,survivor);
        assertTrue(outcome.wire().length()>60_000);
        assertEquals(outcome,CoopPursuitDamage.parse(outcome.wire()));
        String state=CoopPursuitDamage.fingerprint(survivor);
        var wings=java.util.stream.IntStream.range(0,65)
                .mapToObj(i->new CoopEncounterTargetHolds.PursuitWing("support-"+i,state,state)).toList();
        var report=new CoopPursuitPair(wings,survivor.keySet(),outcome,Map.of(wings.get(64).target(),outcome));
        assertEquals(report,CoopPursuitPair.parse(report.wire()));
        assertEquals(513,report.supportingDamage().get(wings.get(64).target()).lost().size());
    }

    @Test void nativeMapInputEmitsOnlyTheCurrentSeatsOwnAssignment() {
        for (String seat : List.of("A", "B", "C")) {
            var input = new CoopFleetTacticalInput();
            input.scope("battle");
            var mine = ship();
            var pilot = ship();
            var other = ship();
            var assigned = new AtomicReference<CombatFleetManagerAPI.AssignmentInfo>();
            var manager = proxy(CombatFleetManagerAPI.class, (name, args) -> switch (name) {
                case "getDeployedFleetMember" -> proxy(DeployedFleetMemberAPI.class, (method, values) -> "canBeGivenOrders".equals(method) ? true : null);
                case "getTaskManager" -> proxy(CombatTaskManagerAPI.class, (method, values) -> "getAssignmentFor".equals(method) ? assigned.get() : null);
                default -> null;
            });
            var ui = proxy(CombatUIAPI.class, (name, args) -> "isShowingCommandUI".equals(name) ? true : null);
            var engine = proxy(CombatEngineAPI.class, (name, args) -> switch (name) {
                case "getCombatUI" -> ui;
                case "getFleetManager" -> manager;
                case "getPlayerShip" -> pilot;
                case "getShips" -> List.of(mine, pilot, other);
                default -> null;
            });
            var event = proxy(InputEventAPI.class, (name, args) -> "isMouseDownEvent".equals(name) ? true : null);
            var objective = proxy(BattleObjectiveAPI.class, (name, args) -> switch (name) {
                case "getType" -> "sensor_array";
                case "getLocation" -> new Vector2f(15, 35);
                default -> null;
            });
            String own = new CoopBattleEntityId(seat, "wingmate").wireKey();
            java.util.function.Function<ShipAPI, String> ids = s -> s == mine ? own
                    : new CoopBattleEntityId(s == pilot ? seat : "H", "non-wingmate").wireKey();
            input.before(engine, List.of(event), seat, ids);
            assigned.set(proxy(CombatFleetManagerAPI.AssignmentInfo.class, (name, args) -> switch (name) {
                case "getType" -> CombatAssignmentType.CAPTURE;
                case "getTarget" -> objective;
                default -> null;
            }));
            input.after(engine, seat, ids);
            assertEquals(new CoopFleetTacticalInput.Order(CoopFleetCommand.Action.NATIVE_ASSIGNMENT, own,
                    "objective:sensor_array:15:35", new CoopNativeTacticalCommand(CombatAssignmentType.CAPTURE,
                            CoopNativeTacticalCommand.Target.OBJECTIVE, false)), input.next());
            input.sent();
            input.after(engine, seat, ids);
            assertNull(input.next());
        }
    }

    @Test void theRc8BindingAndNativeRequestPreserveRallyCoordinatesAndAttackTypes() {
        String point = CoopNativeTacticalCommand.encodePoint(new Vector2f(14.75f, -946.25f));
        for (var type : List.of(CombatAssignmentType.RALLY_TASK_FORCE, CombatAssignmentType.RALLY_CARRIER,
                CombatAssignmentType.RALLY_CIVILIAN, CombatAssignmentType.RALLY_STRIKE_FORCE, CombatAssignmentType.RALLY_FIGHTERS,
                CombatAssignmentType.DEFEND)) {
            var order = new CoopNativeTacticalCommand(type, CoopNativeTacticalCommand.Target.POINT, false);
            var request = new CoopFleetCommand.Request("session","battle","A",1,0,
                    CoopFleetCommand.Action.NATIVE_ASSIGNMENT,"",point,order);
            assertEquals(request, CoopFleetCommand.Request.decodeBody(request.encodeBody()));
        }
        for (var type : List.of(CombatAssignmentType.ENGAGE, CombatAssignmentType.STRIKE, CombatAssignmentType.INTERCEPT,
                CombatAssignmentType.HARASS, CombatAssignmentType.IGNORE, CombatAssignmentType.HEAVY_ESCORT)) {
            var order = new CoopNativeTacticalCommand(type, CoopNativeTacticalCommand.Target.SHIP, true);
            var request = new CoopFleetCommand.Request("session","battle","C",1,0,
                    CoopFleetCommand.Action.NATIVE_ASSIGNMENT,"","ship-id",order);
            assertEquals(request, CoopFleetCommand.Request.decodeBody(request.encodeBody()));
        }
    }

    @Test void anUnassignedGroupAttackAndItsRemovalTravelForEveryGuestSeat() {
        for (String seat : List.of("A","B","C")) {
            var mine = ship();
            var hostile = ship();
            var target = proxy(DeployedFleetMemberAPI.class,(name,args) -> name.equals("getShip") ? hostile : null);
            var owned = proxy(DeployedFleetMemberAPI.class,(name,args) -> name.equals("canBeGivenOrders") ? true : null);
            var mark = proxy(CombatFleetManagerAPI.AssignmentInfo.class,(name,args) -> switch (name) {
                case "getType" -> CombatAssignmentType.HARASS;
                case "getTarget" -> target;
                case "getAssignedMembers" -> List.of();
                default -> null;
            });
            var current = new AtomicReference<List<CombatFleetManagerAPI.AssignmentInfo>>(List.of());
            var tasks = proxy(CombatTaskManagerAPI.class,(name,args) -> name.equals("getAllAssignments") ? current.get() : null);
            var fleet = proxy(CombatFleetManagerAPI.class,(name,args) -> name.equals("getDeployedFleetMember") ? owned : tasks);
            var ui = proxy(CombatUIAPI.class,(name,args) -> name.equals("isShowingCommandUI") ? true : null);
            var engine = proxy(CombatEngineAPI.class,(name,args) -> switch (name) {
                case "getCombatUI" -> ui;
                case "getFleetManager" -> fleet;
                case "getShips" -> List.of(mine);
                default -> null;
            });
            var click = proxy(InputEventAPI.class,(name,args) -> name.equals("isMouseUpEvent") ? true : null);
            java.util.function.Function<ShipAPI,String> ids = ship -> ship == mine
                    ? new CoopBattleEntityId(seat,"escort").wireKey() : "encounter-target";
            var input = new CoopFleetTacticalInput();
            input.scope("same-battle");
            input.before(engine,List.of(click),seat,ids);
            current.set(List.of(mark));
            input.after(engine,seat,ids);
            var sent = input.next();
            assertNotNull(sent);
            assertEquals("",sent.member());
            assertEquals(CombatAssignmentType.HARASS,sent.nativeOrder().type());
            assertFalse(sent.nativeOrder().remove());
            input.sent();
            input.before(engine,List.of(click),seat,ids);
            current.set(List.of());
            input.after(engine,seat,ids);
            assertTrue(input.next().nativeOrder().remove());
            assertEquals(sent.target(),input.next().target());
        }
    }

    @Test void noWingmateDirectiveIsLostBeyondTheOldQueueSizeAndReversalsStayInOrder() {
        for (String seat : List.of("H", "A", "B", "C")) {
            var ships = java.util.stream.IntStream.range(0, 33).mapToObj(index -> ship()).toList();
            var members = new java.util.IdentityHashMap<ShipAPI, String>();
            for (int index=0; index<ships.size(); index++) members.put(ships.get(index), new CoopBattleEntityId(seat,"wing-"+index).wireKey());
            var assignment = new AtomicReference<CombatFleetManagerAPI.AssignmentInfo>();
            var deployed = proxy(DeployedFleetMemberAPI.class,(name,args) -> "canBeGivenOrders".equals(name) ? true : null);
            var task = proxy(CombatTaskManagerAPI.class,(name,args) -> "getAssignmentFor".equals(name) ? assignment.get() : null);
            var fleet = proxy(CombatFleetManagerAPI.class,(name,args) -> "getDeployedFleetMember".equals(name) ? deployed : task);
            var ui = proxy(CombatUIAPI.class,(name,args) -> "isShowingCommandUI".equals(name) ? true : null);
            var engine = proxy(CombatEngineAPI.class,(name,args) -> switch (name) {
                case "getShips" -> ships;
                case "getCombatUI" -> ui;
                case "getFleetManager" -> fleet;
                default -> null;
            });
            var click = proxy(InputEventAPI.class,(name,args) -> "isMouseUpEvent".equals(name) ? true : null);
            var input = new CoopFleetTacticalInput();
            input.scope("four-seat-battle");
            for (int x : new int[]{10,20,10}) {
                input.before(engine,List.of(click),seat,members::get);
                var objective = proxy(BattleObjectiveAPI.class,(name,args) -> switch(name) {
                    case "getType" -> "sensor_array";
                    case "getLocation" -> new Vector2f(x,35);
                    default -> null;
                });
                assignment.set(proxy(CombatFleetManagerAPI.AssignmentInfo.class,(name,args) -> switch (name) {
                    case "getType" -> CombatAssignmentType.CAPTURE;
                    case "getTarget" -> objective;
                    default -> null;
                }));
                input.after(engine,seat,members::get);
            }
            for (int x : new int[]{10,20,10}) for (var ship:ships) {
                var order = input.next();
                assertNotNull(order);
                assertEquals(members.get(ship),order.member());
                assertEquals("objective:sensor_array:"+x+":35",order.target());
                input.sent();
            }
            assertNull(input.next());
        }
    }

    @Test void nativeOrdersLinkAgainstTheDistributedRc8Classes() throws Exception {
        var child = new ProcessBuilder(System.getProperty("java.home") + "/bin/java", "-noverify",
                "-cp", System.getProperty("java.class.path"), NativeProbe.class.getName()).redirectErrorStream(true).start();
        try {
            assertTrue(child.waitFor(20, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, child.exitValue(), new String(child.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    public static final class NativeProbe {
        public static void main(String[] args) {
            if (!CoopRc8MemberOrders.available()) throw new IllegalStateException("RC8 native direct-order signature did not link");
        }
    }

    private static ShipAPI ship() {
        return proxy(ShipAPI.class, (name, args) -> switch (name) {
            case "isAlive" -> true;
            case "getOwner" -> 0;
            default -> null;
        });
    }
}
