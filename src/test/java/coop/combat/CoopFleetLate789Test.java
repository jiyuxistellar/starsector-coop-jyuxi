package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopFleetLate789Test {
    final AtomicBoolean retreat=new AtomicBoolean();
    final CoopFleetTacticalInput input=new CoopFleetTacticalInput();
    final CoopFleetCommand.Request request=new CoopFleetCommand.Request("s","b","a",1,0,
            CoopFleetCommand.Action.FULL_RETREAT,"","");
    static final String EMPTY="no living deployed AI ships owned by this player in command scope";

    CoopCombatAuthorityFrame frame(long tick,String... ids){
        return new CoopCombatAuthorityFrame("s","b","h",tick,tick*10,
                java.util.Arrays.stream(ids).map(id->new CoopCombatAuthorityFrame.EntityState(
                key(id),id.startsWith("other")?"B":"a",CoopSharedCombatFrame.EntityKind.SHIP,
                id.startsWith("enemy")?CoopSharedCombatFrame.Side.HOSTILE:CoopSharedCombatFrame.Side.FRIENDLY,
                "ship","",0,0,0,0,0,0,1,0,0,!id.startsWith("dead"))).toList(),List.of(),List.of());
    }
    String key(String id){return new CoopBattleEntityId(id.startsWith("other")?"B":"a",id).wireKey();}

    void initiate(){
        var tasks=proxy(CombatTaskManagerAPI.class,(m,a)->m.equals("isInFullRetreat")?retreat.get():null);
        var manager=proxy(CombatFleetManagerAPI.class,(m,a)->m.equals("getTaskManager")?tasks:null);
        var ui=proxy(CombatUIAPI.class,(m,a)->m.equals("isShowingCommandUI")?true:null);
        var engine=proxy(CombatEngineAPI.class,(m,a)->switch(m){
            case "getCombatUI" -> ui;
            case "getShips" -> List.of();
            case "getFleetManager" -> manager;
            default -> null;
        });
        input.replicaScope("b","L");
        input.before(engine,List.of(proxy(InputEventAPI.class,(m,a)->m.equals("isMouseUpEvent")?true:null)),"a",s->"");
        retreat.set(true);input.after(engine,"a",s->"");
        assertEquals("",input.nextReplicaOrder(frame(10)).member());input.sent();
    }
    void rejected(String cause){
        input.result(request,new CoopFleetCommand.Result("s","b","a",1,0,CoopFleetCommand.Code.UNAUTHORIZED,cause));
    }
    @Test void postFlagshipRawMirrorKeyGetsOneTargetedOrderAfterNewEvidence(){
        initiate();rejected(EMPTY);
        assertNull(input.nextReplicaOrder(frame(11,"dead","enemy","other","transient:7","engine-ship:8","module:9")));
        assertEquals(key("e89a"),input.nextReplicaOrder(frame(12,"e89a","other")).member());
        input.sent();assertNull(input.nextReplicaOrder(frame(13,"e89a")));
        assertEquals(key("fleet-member:885"),input.nextReplicaOrder(frame(14,"e89a","fleet-member:885")).member());
        input.replicaScope("b","new");assertNull(input.nextReplicaOrder(frame(15,"e89a")));
    }
    @Test void noRegrantOnActualAuthorityDenial(){
        initiate();rejected("peer is not this battle participant");
        assertNull(input.nextReplicaOrder(frame(11,"fleet-member:x")));
    }
    @Test void noRegrantOnOldOrUnrelatedFrame(){
        initiate();rejected(EMPTY);
        assertNull(input.nextReplicaOrder(frame(10,"fleet-member:old")));
        var states=frame(11,"fleet-member:wrong").entities();
        assertNull(input.nextReplicaOrder(new CoopCombatAuthorityFrame("foreign","b","h",11,110,states,List.of(),List.of())));
        assertNull(input.nextReplicaOrder(new CoopCombatAuthorityFrame("s","b","B",11,110,states,List.of(),List.of())));
    }
    @Test void truncatedReceiptNeverResubmitsMembersWhoseStatusIsUnknown(){
        initiate();
        input.result(request,new CoopFleetCommand.Result("s","b","a",1,1,CoopFleetCommand.Code.APPLIED,"",7,7,0,List.of()));
        assertNull(input.nextReplicaOrder(frame(12,"fleet-member:x","e89a")));
    }
    @Test void completeReceiptKeepsKnownMemberAndAdmitsOnlyNextArrival(){
        initiate();
        input.result(request,new CoopFleetCommand.Result("s","b","a",1,1,CoopFleetCommand.Code.APPLIED,"",1,1,0,
                List.of(new CoopFleetCommand.MemberResult(key("e89a"),CoopFleetCommand.MemberCode.APPLIED,"done"))));
        assertEquals(key("9037"),input.nextReplicaOrder(frame(12,"e89a","9037")).member());
        input.sent();assertNull(input.nextReplicaOrder(frame(13,"9037")));
    }

    @Test void mirrorAliasCannotSpendTwice() {
        initiate();rejected(EMPTY);
        assertEquals(key("e89a"),input.nextReplicaOrder(frame(11,"e89a")).member());input.sent();
        assertNull(input.nextReplicaOrder(frame(12,"fleet-member:e89a")));
    }
    @Test void noOldQueueAfterRosterChangesOrAuthorityIsReplaced(){
        initiate();rejected(EMPTY);
        assertNotNull(input.nextReplicaOrder(frame(11,"fleet-member:x","fleet-member:y")));
        input.sent();
        assertNull(input.nextReplicaOrder(frame(12)));
        assertNull(input.nextReplicaOrder(new CoopCombatAuthorityFrame("s","b","B",13,130,frame(13,"fleet-member:z").entities(),List.of(),List.of())));
    }
    @Test void oneRosterCannotNameTwoBodiesForTheSameSeatAndMember(){
        initiate();rejected(EMPTY);
        assertNull(input.nextReplicaOrder(frame(11,"fleet-member:x","x")));
    }
    private CoopFleetCommand.Request follow() {
        initiate();rejected(EMPTY);
        var order=input.nextReplicaOrder(frame(11,"968b"));
        input.sent();
        return new CoopFleetCommand.Request("s","b","a",2,1,order.action(),order.member(),"");
    }
    private void stale(CoopFleetCommand.Request request) {
        assertTrue(input.result(request,new CoopFleetCommand.Result("s","b","a",2,2,
                CoopFleetCommand.Code.STALE_REVISION,"someone else went first")));
    }
    @Test void revisionConflictCannotRearmDepartedOrAbsentFlagship(){
        stale(follow());
        assertNull(input.nextReplicaOrder(frame(12)));
        assertNull(input.nextReplicaOrder(frame(13,"968b")));
    }
    @Test void revisionConflictCannotOutliveAuthorityOrRetreat(){
        stale(follow());
        assertNull(input.nextReplicaOrder(new CoopCombatAuthorityFrame("s","b","B",13,130,
                frame(13,"968b").entities(),List.of(),List.of())));
    }
    @Test void changedRevisionNeedsFreshObservationOfSameShip(){
        var q=follow();stale(q);
        assertNull(input.nextReplicaOrder(frame(11,"968b")));
        assertEquals(key("968b"),input.nextReplicaOrder(frame(12,"968b")).member());
        input.sent();assertNull(input.nextReplicaOrder(frame(13,"968b")));
    }
    @Test void targetedDenialOfOneBodyCannotBeMistakenForAnEmptyFleet(){
        var q=follow();
        assertFalse(input.result(q,new CoopFleetCommand.Result("s","b","a",2,1,
                CoopFleetCommand.Code.UNAUTHORIZED,EMPTY)));
        assertNull(input.nextReplicaOrder(frame(12,"968b")));
        assertEquals(key("new"),input.nextReplicaOrder(frame(13,"968b","new")).member());
    }
    @Test void noRevisionReplayAcrossWireAliasOrDuplicatedBodies(){
        stale(follow());
        assertNull(input.nextReplicaOrder(frame(12,"968b","fleet-member:968b")));
        assertNull(input.nextReplicaOrder(frame(13,"fleet-member:968b")));
    }
    @Test void aDeliberateSingleMemberOrderStillRetriesOutsideGroupRetreat(){
        input.replicaScope("b","L");
        var manual=new CoopFleetCommand.Request("s","b","a",2,1,
                CoopFleetCommand.Action.FULL_RETREAT,key("wing"),"");
        stale(manual);
        assertEquals(key("wing"),input.nextReplicaOrder(frame(12,"wing")).member());
    }
    @Test void aGroupConflictMustNotMoveTheSameCommandToADifferentAuthority(){
        initiate();
        assertTrue(input.result(request,new CoopFleetCommand.Result("s","b","a",1,2,
                CoopFleetCommand.Code.STALE_REVISION,"concurrent command")));
        assertNull(input.nextReplicaOrder(new CoopCombatAuthorityFrame("s","b","H2",11,110,
                frame(11,"wing").entities(),List.of(),List.of())));
        assertNull(input.nextReplicaOrder(frame(12,"wing")));
    }
    @Test void groupConflictStillRetriesAgainstSameAuthorityAndCompletes(){
        initiate();
        assertTrue(input.result(request,new CoopFleetCommand.Result("s","b","a",1,2,
                CoopFleetCommand.Code.STALE_REVISION,"concurrent command")));
        assertEquals("",input.nextReplicaOrder(frame(11,"wing")).member());input.sent();
        var q=new CoopFleetCommand.Request("s","b","a",2,2,CoopFleetCommand.Action.FULL_RETREAT,"","");
        assertFalse(input.result(q,new CoopFleetCommand.Result("s","b","a",2,3,CoopFleetCommand.Code.APPLIED,"",1,1,0,
                List.of(new CoopFleetCommand.MemberResult(key("wing"),CoopFleetCommand.MemberCode.APPLIED,"ok")))));
        assertNull(input.nextReplicaOrder(frame(12,"wing")));
    }

    @Test void perMemberMessageCannotCancelAnAlreadyExecutedGroup() {
        var q=follow();
        var single=CoopFleetTacticalInput.emptyRetreatNotice(q);
        assertTrue(single.contains("968b") && single.contains("单舰") && single.contains("未执行"));
        var all=CoopFleetTacticalInput.emptyRetreatNotice(request);
        assertFalse(all.contains("968b"));
        assertTrue(all.contains("本次") && all.contains("未执行"));
    }
    @Test void aForeignBodyIsNeverPresentedAsMyShip(){
        var q=new CoopFleetCommand.Request("s","b","a",2,1,CoopFleetCommand.Action.FULL_RETREAT,
                key("otherMember"),"");
        assertFalse(CoopFleetTacticalInput.emptyRetreatNotice(q).contains("otherMember"));
    }

    // V3-q26b: H admitted the three escorts first. A's own flagship was still
    // selected on the authority when A's first follow-up reached it.
    static final String PILOT_BUSY="pilot selection precedes native retreat AI";
    private void nativeView(String member,boolean auto){
        var tasks=proxy(CombatTaskManagerAPI.class,(m,a)->m.equals("isInFullRetreat")?retreat.get():null);
        var fleet=proxy(CombatFleetManagerAPI.class,(m,a)->m.equals("getTaskManager")?tasks:null);
        var pilot=proxy(ShipAPI.class,(m,a)->switch(m){case "isAlive" -> true;case "getFleetMemberId" -> member;default -> null;});
        var engine=proxy(CombatEngineAPI.class,(m,a)->switch(m){
            case "getFleetManager" -> fleet;
            case "getPlayerShip" -> pilot;
            case "isUIAutopilotOn" -> !auto;
            default -> null;
        });
        input.after(engine,"a",s->key(s.getFleetMemberId()));
    }
    private boolean waitPilot(CoopFleetCommand.Request q){
        return input.result(q,new CoopFleetCommand.Result("s","b","a",q.sequence(),1,
                CoopFleetCommand.Code.UNAUTHORIZED,PILOT_BUSY));
    }
    @Test void autoFlagshipNeedsSameNewAuthorityFrameAfterPilotHandoff(){
        var q=follow();nativeView("968b",true);
        assertTrue(waitPilot(q));
        assertNull(input.nextReplicaOrder(frame(11,"968b")));
        assertEquals(key("968b"),input.nextReplicaOrder(frame(12,"968b")).member());
        input.sent();
        assertNull(input.nextReplicaOrder(frame(13,"968b")));
    }
    @Test void manualFlagshipNeverRetriesOnPilotSelection(){
        var q=follow();nativeView("968b",false);
        assertFalse(waitPilot(q));
        assertNull(input.nextReplicaOrder(frame(12,"968b")));
    }
    @Test void manualTakeoverWhileWaitingCancelsEvenIfAutoResumes(){
        var q=follow();nativeView("968b",true);
        assertTrue(waitPilot(q));nativeView("968b",false);
        assertNull(input.nextReplicaOrder(frame(12,"968b")));
        nativeView("968b",true);
        assertNull(input.nextReplicaOrder(frame(13,"968b")));
    }
    @Test void noPilotReissueOnHandoffToAnotherFlagship(){
        var q=follow();nativeView("968b",true);assertTrue(waitPilot(q));
        nativeView("new",true);
        assertNull(input.nextReplicaOrder(frame(12,"968b")));
    }
    @Test void pilotEvidenceCannotSubstituteOldFrameOrAnotherLease(){
        var q=follow();nativeView("968b",true);assertTrue(waitPilot(q));
        input.replicaScope("b","other");
        assertNull(input.nextReplicaOrder(frame(12,"968b")));
    }
    @Test void pilotReceiptCannotReopenEmptyGroup(){
        initiate();nativeView("968b",true);
        assertFalse(waitPilot(request));
        assertNull(input.nextReplicaOrder(frame(11,"968b")));
    }

    @Test void pilotHandoffCannotOutliveAliasConflictOrRebind() {
        var q=follow();nativeView("968b",true);assertTrue(waitPilot(q));
        assertNull(input.nextReplicaOrder(frame(12,"968b","fleet-member:968b")));
        assertNull(input.nextReplicaOrder(frame(13,"968b")));
    }
    @Test void onlyAuthenticatedEmptyPilotRefusalCanBeRetried() {
        var q=follow();nativeView("968b",true);
        assertFalse(input.result(q,new CoopFleetCommand.Result("s","b","a",2,1,
                CoopFleetCommand.Code.UNAUTHORIZED,EMPTY)));
        assertNull(input.nextReplicaOrder(frame(12,"968b")));
    }
    @Test void noManualRetryWhileResultForAutomaticRequestIsInFlight() {
        var q=follow();nativeView("968b",true);assertTrue(waitPilot(q));
        assertEquals(key("968b"),input.nextReplicaOrder(frame(12,"968b")).member());
        input.sent();nativeView("968b",false);
        assertFalse(input.result(q,new CoopFleetCommand.Result("s","b","a",2,1,
                CoopFleetCommand.Code.STALE_REVISION,"revision changed after manual control")));
        assertNull(input.nextReplicaOrder(frame(13,"968b")));
    }
}
