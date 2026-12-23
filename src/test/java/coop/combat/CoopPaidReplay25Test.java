package coop.combat;

import coop.net.CoopMessages;
import coop.save.CoopGuestFleetImage.ForceImage;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import static coop.combat.CoopPursuitOrders.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopPaidReplay25Test {
    private static CoopMessages.Message find(CoopDelegatedBattleCoordinatorTest.End e,String action){
        return e.net.wire.stream().map(CoopDelegatedBattleCoordinatorTest.Wire::m)
            .filter(m->action.equals(CoopMessages.payload(m).optionalString("action",""))).findFirst().orElseThrow();
    }
    private static CoopMessages.Message past(CoopMessages.Message m){
        return new CoopMessages.Message(m.type(),"prior-session",m.seq(),m.sentAtMillis(),m.payloadJson(),m.senderId());
    }
    private static CoopMessages.Message other(CoopMessages.Message m,String player){
        return new CoopMessages.Message(m.type(),m.sessionId(),m.seq(),m.sentAtMillis(),m.payloadJson(),player);
    }
    @Test void samePaidOrderAcrossSelectionEntryAndWorldConfirmation()throws Exception{
        try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(3)){
            String parent=r.invite();CoopD11BQPursuitTest.close(r,parent);
            var h=r.h.co;
            String session=r.h.session.sessionId(),owner=r.a.id(),lease=r.a.session.peerSessionId();
            var scope=CoopGuestForce.scope(session,r.a.binding);
            var points=new AtomicInteger(19);var seq=new AtomicLong(9);
            var archive=new coop.career.ForceArchiveFixture(owner,points);
            var client=new HashMap<String,Object>();var frames=new ArrayList<ForceImage>();
            var op=new CoopGuestForce(client,scope,()->true,tag->{
                var f=archive.frame(session,seq.incrementAndGet());frames.add(f);return f;
            });
            coop.compat.CoopForceSourceTest.debit(points,op);
            var id=op.confirmed();
            assertEquals(18,points.get());assertEquals(2,frames.size());assertFalse(id.isEmpty());
            assertTrue(h.observeForce(owner,lease,parent,scope.binding(),id,"BEFORE",frames.get(0),10));
            assertTrue(h.observeForce(owner,lease,parent,scope.binding(),id,"AFTER",frames.get(1),11));
            assertTrue(r.a.co.requestPursuit("npc",()->{},id));
            var request=find(r.a,"PURSUIT");
            h.handle(past(request));h.handle(other(request,r.b.id()));
            assertFalse(chosen(r.saved,parent));
            r.deliver(r.a,r.h);
            for(int i=0;i<4;i++)h.handle(request);
            r.now.set(2000);h.tick(null);
            assertEquals(2,CoopD11BQPursuitTest.configurations(r).size());
            r.deliver(r.h,r.a);r.deliver(r.h,r.b);
            String child=r.a.binding.battleId();assertNotEquals(parent,child);
            assertEquals(child,r.b.binding.battleId());assertEquals(parent,r.a.co.parentBattle());
            assertEquals("npc",r.a.binding.target());
            var before=read(r.saved,"npc",parent);
            assertEquals(PENDING,before.get("phase"));assertEquals(parent,before.get("holder"));
            assertFalse(h.offer("npc",r.b.id(),9,"enemy","Corvus"));
            r.action(child,r.b,ACCEPT);r.action(child,r.a,START);r.action(child,r.b,SCENE_READY);
            var calls=new AtomicInteger();var wallet=Map.of("storyPoints","18","credits","180","supplies","0");
            assertTrue(op.dispatch(child,wallet,()->wallet,calls::incrementAndGet));
            r.a.co.notifyForceDispatch(id);var notice=find(r.a,"FORCE_DISPATCHED");
            var bare=CoopMessages.battleTransition(session,42,r.now.get(),"st1."+child,child,COMMIT,"","enemy","Corvus","npc").withSenderId(owner);
            var commit=op.attach(bare,parent,"npc",owner,lease);
            assertNotSame(bare,commit);
            h.handle(past(notice));h.handle(other(notice,r.b.id()));
            assertFalse(h.relayControl(past(commit)));
            assertEquals(before,read(r.saved,"npc",parent));
            r.deliver(r.a,r.h);h.handle(notice);
            assertTrue(h.relayControl(commit));
            var entered=read(r.saved,"npc",parent);
            assertEquals(ENTERED,entered.get("phase"));assertEquals(child,entered.get("holder"));
            assertEquals(owner,entered.get("nativePayer"));assertTrue(verifyGuest(r.saved,entered));
            for(int i=0;i<4;i++){
                h.handle(request);h.handle(notice);assertTrue(h.relayControl(commit));op.after(id);
                assertFalse(op.dispatch(child,wallet,()->wallet,calls::incrementAndGet));
                assertEquals(entered,read(r.saved,"npc",parent));
            }
            assertFalse(h.offer("npc",r.b.id(),10,"enemy","Corvus"));
            r.action(child,r.a,RETURN_BEGIN);r.loss(child);r.action(child,r.b,RETURN_READY);r.action(child,r.a,RETURN_COMMIT);
            // The ledger receives a world acknowledgement, not a simulated second native fight.
            settled(r.saved,session,"npc",parent,child);
            var end=read(r.saved,"npc",parent);
            assertEquals(END,end.get("phase"));assertEquals(List.of(),end.get("occupied"));
            int count=r.h.settled;
            for(int i=0;i<4;i++){
                h.handle(request);h.handle(notice);h.handle(past(request));h.handle(past(notice));
                settled(r.saved,session,"npc",parent,child);
                assertEquals(end,read(r.saved,"npc",parent));
            }
            assertEquals(count,r.h.settled);assertEquals(1,orders(r.saved).size());
            assertTrue(CoopD11BQPursuitTest.configurations(r).isEmpty());
            assertEquals(1,calls.get());assertEquals(18,points.get());assertEquals(2,frames.size());
            System.out.println("PX5 same request+dispatch+commit x4, prior session refused, paid=19->18, one child one call, B ready first, contention blocked, final ledger SETTLED");
        }
    }
}
