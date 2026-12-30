package coop.combat;
import coop.save.CoopGuestFleetImage.ForceImage;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopPursuitOrders.*;
class CoopGuestForceTest {
    @ParameterizedTest @ValueSource(strings={"dropBegin","changedLease","dropCalling","dropFinish","lostSlot","changedReceipt","mutatedWallet","shortRaw"})
    void nativeDebitAndDispatchNeedTheOriginalReadableSeatAtEachBoundary(String cut) {
        class Store extends LinkedHashMap<String,String> {
            int writes;
            public String put(String k,String v){
                int n=++writes;
                if(n==1&&cut.equals("dropBegin")||n==3&&cut.equals("dropCalling")||n==4&&cut.equals("dropFinish"))return get(k);
                return super.put(k,v);
            }
        }
        var data=new HashMap<String,Object>();var rows=new Store();data.put("coop.career.guestForceReceipts.v1",rows);
        var s=new CoopGuestForce.Scope("session","round","actor","lease","enemy","permit");
        var live=new AtomicBoolean(true);
        var op=new CoopGuestForce(data,s,live::get,tag->{
            if(cut.equals("changedLease"))live.set(false);
            return tag.get("forceStage").equals("BEFORE")?new ForceImage("r","p",3,"Cargo","pre"):new ForceImage("u","r",2,"Cargo","post");
        });
        if(cut.equals("shortRaw")){
            rows.put("round","broken");assertThrows(IllegalStateException.class,()->op.confirmed());assertFalse(op.allowed());return;
        }
        var id=op.before();
        if(cut.equals("dropBegin")||cut.equals("changedLease")){assertEquals("",id);return;}
        assertFalse(id.isEmpty());var original=rows.get("round");op.after(id);assertEquals(id,op.confirmed());
        var wallet=new TreeMap<>(Map.of("storyPoints","2","credits","70"));var called=new AtomicInteger();
        assertFalse(op.dispatch("child",wallet,()->wallet,()->{
            called.incrementAndGet();
            if(cut.equals("lostSlot"))rows.clear();
            if(cut.equals("changedReceipt"))rows.put("round",original);
            if(cut.equals("mutatedWallet"))wallet.put("credits","68");
        }));
        assertEquals(cut.equals("dropCalling")?0:1,called.get());
        if(cut.equals("lostSlot"))assertTrue(rows.isEmpty());
        if(cut.equals("changedReceipt"))assertEquals(original,rows.get("round"));
        if(!cut.equals("dropCalling"))assertFalse(op.dispatch("child",wallet,()->wallet,()->fail("duplicate")));
    }

    @Test void aPaidRequestCannotBecomeAnotherOptionWhileWaiting() {
        try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(3)){
            String p=r.invite();CoopD11BQPursuitTest.close(r,p);var id=UUID.randomUUID().toString();
            assertTrue(r.a.co.requestPursuit("npc",()->{},id));
            assertTrue(r.a.co.requestPursuit("npc",()->fail("rechosen"),id));
            assertFalse(r.a.co.requestPursuit("npc",()->fail("replacement"),UUID.randomUUID().toString()));
            assertFalse(r.a.co.requestPursuit("npc"));
        }
    }

    @ParameterizedTest @ValueSource(strings={"exact","late","noDispatch","otherLease","otherActor","wrongChild","repeat","dropPost","otherSpend","over","reorder","wrongOp","lostNotice","lostBoth","forgedBinding","staleChild","dispatchFault"})
    void rc8ClientPaysBeforeChildAuthorityCommit(String mode) throws Exception {
        try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            String round=r.invite();CoopD11BQPursuitTest.close(r,round);
            String session=r.h.session.sessionId(),owner=r.a.id(),lease=r.a.session.peerSessionId();
            var scope=CoopGuestForce.scope(session,r.a.binding);
            var points=new AtomicInteger(4);var seq=new AtomicLong(9);
            var archive=new coop.career.ForceArchiveFixture(owner,points);
            var client=new HashMap<String,Object>();
            var tags=new ArrayList<Map<String,String>>();
            var frames=new ArrayList<ForceImage>();
            var op=new CoopGuestForce(client,scope,()->true,tag->{
                tags.add(tag);var f=archive.frame(session,seq.incrementAndGet());frames.add(f);return f;
            });
            coop.compat.CoopForceSourceTest.debit(points,op);
            assertEquals(3,points.get());assertEquals(2,frames.size());
            var id=op.confirmed();assertFalse(id.isBlank());assertFalse(op.allowed());assertEquals("",op.before());
            var first=frames.get(0);var last=frames.get(1);
            assertEquals(first.revision(),last.parent());assertEquals(3,last.points());
            assertEquals("BEFORE",tags.get(0).get("forceStage"));assertEquals("AFTER",tags.get(1).get("forceStage"));
            boolean hasBegin=!mode.equals("otherActor") && !mode.equals("otherLease");
            assertEquals(hasBegin,r.h.co.observeForce(mode.equals("otherActor")?r.b.id():owner,
                    mode.equals("otherLease")?"rotated":lease,round,scope.binding(),id,"BEFORE",first,10));
            if(mode.equals("over")||mode.equals("otherSpend")) last=new ForceImage(last.revision(),last.parent(),
                    mode.equals("over")?2:3,mode.equals("otherSpend")?"changed":last.other(),last.digest());
            if(!mode.equals("dropPost"))r.h.co.observeForce(owner,lease,round,scope.binding(),id,"AFTER",last,mode.equals("reorder")?9:11);
            assertTrue(r.a.co.requestPursuit("npc",()->{},mode.equals("wrongOp")?UUID.randomUUID().toString():id));
            r.deliver(r.a,r.h);r.now.set(2000);r.h.co.tick(null);
            if(!Set.of("exact","late","noDispatch","repeat","wrongChild","lostNotice","lostBoth","forgedBinding","staleChild","dispatchFault").contains(mode)) {
                assertTrue(CoopD11BQPursuitTest.configurations(r).isEmpty());
                assertFalse(chosen(r.saved,round));return;
            }
            assertEquals(2,CoopD11BQPursuitTest.configurations(r).size());
            r.deliver(r.h,r.a);r.deliver(r.h,r.b);String child=r.a.binding.battleId();
            assertNotEquals(round,child);assertEquals(round,r.a.co.parentBattle());
            r.action(child,r.b,ACCEPT);r.action(child,r.a,START);
            var wallet=Map.of("credits","180","supplies","0","storyPoints","3");
            var calls=new AtomicInteger();
            if(mode.equals("wrongChild"))
                assertFalse(guestDispatched(r.saved,session,round,"npc","other",owner,lease,id));
            if(mode.equals("late"))r.action(child,r.b,SCENE_READY);
            if(mode.equals("exact")||mode.equals("repeat")||mode.equals("late")) {
                assertTrue(op.dispatch(child,wallet,()->wallet,calls::incrementAndGet));
                r.a.co.notifyForceDispatch(id);r.deliver(r.a,r.h);
                if(mode.equals("repeat")){
                    assertFalse(op.dispatch(child,wallet,()->wallet,calls::incrementAndGet));
                    r.a.co.notifyForceDispatch(id);r.deliver(r.a,r.h);
                }
            }
            if(!mode.equals("late"))r.action(child,r.b,SCENE_READY);
            if(Set.of("lostNotice","lostBoth","forgedBinding","staleChild","dispatchFault").contains(mode)){
                var bare=coop.net.CoopMessages.battleTransition(session,20,r.now.get(),"st1."+child,child,
                        COMMIT,"","enemy","Corvus","npc").withSenderId(owner);
                assertSame(bare,op.attach(bare,round,"npc",owner,lease));
                if(mode.equals("dispatchFault")){
                    assertThrows(IllegalStateException.class,()->op.dispatch(child,wallet,()->wallet,()->{
                        calls.incrementAndGet();throw new IllegalStateException("native");
                    }));
                    assertSame(bare,op.attach(bare,round,"npc",owner,lease));
                }else{
                    assertTrue(op.dispatch(mode.equals("staleChild")?"other":child,wallet,()->wallet,calls::incrementAndGet));
                    r.a.co.notifyForceDispatch(id);
                    r.a.net.wire.clear();
                }
                assertFalse(op.dispatch(child,wallet,()->wallet,calls::incrementAndGet));
                assertSame(bare,op.attach(bare,round,"changed",owner,lease));
                assertSame(bare,op.attach(bare,round,"npc",owner,"rotated"));
                assertSame(bare,op.attach(bare,round,"npc",r.b.id(),lease));
                var msg=op.attach(bare,round,"npc",owner,lease);
                if(mode.equals("forgedBinding"))msg=new coop.net.CoopMessages.Message(msg.type(),session,msg.seq(),
                    msg.sentAtMillis(),msg.payloadJson().replace(scope.binding(),"foreign"),owner);
                if(mode.equals("lostBoth"))msg=bare;
                assertTrue(r.h.co.relayControl(msg));
                assertTrue(r.h.co.relayControl(msg));
                assertEquals(1,calls.get());assertEquals(3,points.get());
            }else r.action(child,r.a,COMMIT);
            var row=read(r.saved,"npc",round);
            assertTrue(verifyGuest(r.saved,row));
            if(Set.of("noDispatch","wrongChild","lostBoth","forgedBinding","staleChild","dispatchFault").contains(mode)) {
                assertEquals(PENDING,row.get("phase"));assertEquals(round,row.get("holder"));return;
            }
            assertEquals(ENTERED,row.get("phase"));assertEquals(child,row.get("holder"));
            assertEquals(owner,row.get("nativePayer"));assertEquals(1,calls.get());assertEquals(3,points.get());
            r.action(child,r.a,COMMIT);assertEquals(row,read(r.saved,"npc",round));
            assertEquals(Set.of(owner,r.b.id()),new HashSet<>((List<?>)row.get("occupied")));
            System.out.println("GUEST-FORCE "+mode+" debit=4->3 snapshots=2 nativeCalls=1 holder=child payer=A roster=A+B");
        }
    }
}
