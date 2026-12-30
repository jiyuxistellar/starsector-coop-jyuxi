package coop.combat;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import coop.net.CoopMessages;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopPursuitOrders.*;
import static coop.combat.CoopBattleTransition.Action.*;
import static org.junit.jupiter.api.Assertions.*;

/** A single failed persistence attempt must never leave one side ACTIVE and the other at SELECTED. */
class CoopTransferWrite52Test {
    static final class Fault extends LinkedHashMap<String,String>{
        String fault;
        int writes;
        Fault(Map<String,Object> data,String fault){
            super(orders(data)); this.fault=fault;data.put(KEY,this);
        }
        @Override public String put(String key,String value){
            if(!value.contains("\"phase\":\"ENTERED\""))return super.put(key,value);
            ++writes;
            String cut=fault;fault="";
            if(cut.equals("before"))throw new IllegalStateException("order storage interrupted");
            if(cut.equals("drop"))return super.get(key);
            var result=super.put(key,value);
            if(cut.equals("after"))throw new IllegalStateException("storage interrupted after write");
            return result;
        }
    }
    @ParameterizedTest @CsvSource({"before,true","drop,true","after,true","normal,true","normal,false"})
    void b290TransferAfter4710msCannotCommitWithoutItsLockedOrder(String cut,boolean bJoins){
        try(var r=new Rig(3)){
            String sid=r.h.session.sessionId(),h=r.h.id(),a=r.a.id(),b=r.b.id();
            var guests=bJoins?Set.of(a,b):Set.of(a);
            var before=new CoopBattleTransition(sid,"st1.first","first",h,guests,1);
            before.apply(OFFER,h,"",1);
            for(var g:guests)before.apply(ACCEPT,g,"",1);
            before.apply(START,h,"",1);
            for(var g:guests)before.apply(SCENE_READY,g,"",1);
            before.apply(COMMIT,h,"",1);
            before.apply(RETURN_BEGIN,h,"WIN",1);
            for(var g:guests)before.apply(RETURN_READY,g,"",1);
            before.apply(RETURN_COMMIT,h,"",1);
            var tx=new CoopHostedTransfer(r.h.session,before,"second","b290",a,guests,"menu",2,60000);
            var next=new CoopBattleTransition(sid,"st1.second","second",h,guests,2);
            var after=Map.of("storyPoints","19","credits","100","supplies","20");
            var wallet=new HashMap<>(after);wallet.put("storyPoints","20");
            assertEquals(tx.operation,beforeForce(r.saved,tx,a,2,wallet));
            assertTrue(afterForce(r.saved,tx,a,tx.operation,after));
            var dispatch=new AtomicInteger();
            assertTrue(CoopPursuitOrders.dispatch(r.saved,tx,a,2,()->after,dispatch::incrementAndGet));
            var order=read(r.saved,"b290","first");
            assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,next,OFFER,h,"",3));
            for(var g:guests)assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,next,ACCEPT,g,"",3));
            assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,next,START,h,"",4));
            if(bJoins)assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,next,SCENE_READY,b,"",4));
            assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,next,SCENE_READY,a,"",5));
            String lease=r.a.session.peerSessionId();
            tx.drop(sid,a,lease,60005);r.h.net.connected.remove(a);
            assertEquals(CoopHostedTransfer.Status.WAIT,tx.status(r.h.session,r.h.net::isPeerConnected,6));
            assertNotEquals(lease,CoopMultiplayerLifecycle285Test.renew(r,r.a));
            assertFalse(tx.apply(r.h.session,r.h.net::isPeerConnected,next,COMMIT,h,"",4715));
            assertEquals(Set.of(a),next.waitingForScene());
            assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,next,SCENE_READY,a,"",4716));
            var fault=new Fault(r.saved,cut);
            boolean committed=false;
            try {committed=tx.apply(r.h.session,r.h.net::isPeerConnected,next,COMMIT,h,"",4717);}
            catch(IllegalStateException injected){System.out.println("handover failure="+injected);}
            boolean persisted=Set.of("normal","after").contains(cut);
            System.out.println("HOSTED cut="+cut+" support="+bJoins+" applied="+committed+" phase="+next.phase()+" order="+read(r.saved,"b290","first").get("phase"));
            assertEquals(persisted,committed);
            if(!persisted){
                assertEquals(order,read(r.saved,"b290","first"));
                assertEquals(CoopBattleTransition.Phase.SCENE_READY,next.phase());
                assertTrue(next.committedParticipantPlayerIds().isEmpty());
                assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,next,COMMIT,h,"",4718));
            }
            assertFalse(tx.apply(r.h.session,r.h.net::isPeerConnected,next,COMMIT,h,"",4719));
            tx.cancel(sid,"second","old abort");
            assertEquals(CoopBattleTransition.Phase.ACTIVE,next.phase());
            assertEquals(guests,next.committedParticipantPlayerIds());
            assertEquals(persisted?1:2,fault.writes);
            var entered=read(r.saved,"b290","first");
            assertEquals(ENTERED,entered.get("phase"));assertEquals("second",entered.get("holder"));
            for(var k:List.of("storyBefore","storyAfter","operation","fees","nativeDispatch"))assertEquals(order.get(k),entered.get(k));
            assertEquals("",beforeForce(r.saved,tx,a,4720,wallet));
            assertFalse(CoopPursuitOrders.dispatch(r.saved,tx,a,4721,()->after,dispatch::incrementAndGet));
            assertEquals(1,dispatch.get());
        }
    }
    @ParameterizedTest @ValueSource(strings={"normal","before","drop","after"})
    void delegatedHandoverMustNotForwardOrRunADivergentCommit(String cut)throws Exception{
        var f=new CoopPursuitOrdersTest();f.open();
        try{
            var child=f.prepare();var r=f.r;
            r.action(child,r.b,CoopMessages.BattleTransitionAction.ACCEPT);
            r.action(child,r.a,CoopMessages.BattleTransitionAction.START);
            r.action(child,r.b,CoopMessages.BattleTransitionAction.SCENE_READY);
            var room=((Map<?,?>)get(r.h.co,"rooms")).get(child);
            var model=(CoopBattleTransition)get(room,"model");
            r.h.net.wire.clear();
            var prior=f.current();var fault=new Fault(r.saved,cut);
            try {r.action(child,r.a,CoopMessages.BattleTransitionAction.COMMIT);}
            catch(IllegalStateException injected){System.out.println("handover failure="+injected);}
            boolean persisted=Set.of("normal","after").contains(cut);
            long forwards=forwards(r);
            System.out.println("DELEGATED cut="+cut+" phase="+model.phase()+" order="+f.current().get("phase")+" forwarded="+forwards);
            assertEquals(persisted?1:0,forwards);
            if(!persisted){
                assertEquals(prior,f.current());
                assertEquals(CoopBattleTransition.Phase.SCENE_READY,model.phase());
                assertTrue(model.committedParticipantPlayerIds().isEmpty());
                r.action(child,r.a,CoopMessages.BattleTransitionAction.COMMIT);
            }
            assertEquals(CoopBattleTransition.Phase.ACTIVE,model.phase());
            assertEquals(ENTERED,f.current().get("phase"));assertEquals(child,f.current().get("holder"));
            r.action(child,r.a,CoopMessages.BattleTransitionAction.COMMIT);
            assertEquals(persisted?1:2,fault.writes);
            r.action(child,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            r.loss(child);r.action(child,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);
            r.action(child,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
            r.h.co.campaignResultApplied(child);r.h.co.campaignResultApplied(child);
            assertEquals(END,f.current().get("phase"));assertEquals(1,f.fixture.releases.get());assertEquals(2,r.h.settled);
        }finally{f.close();}
    }

    static long forwards(Rig r){
        return r.h.net.wire.stream().filter(w->w.to().equals(r.b.id())&&w.m().type()==CoopMessages.Type.DELEGATED_BATTLE
                && "FORWARD".equals(CoopMessages.payload(w.m()).optionalString("action",""))
                && CoopMessages.payload(w.m()).requiredString("payload").contains("COMMIT")).count();
    }
    @ParameterizedTest @ValueSource(strings={"noDispatch","wrongBinding","before","after","normal"})
    void delegatedPaidEntryNeverReleasesSupportBeforeItsCommittedOrder(String cut)throws Exception{
        try(var r=new Rig(3)){
            var parent=r.invite();CoopD11BQPursuitTest.close(r,parent);
            var h=r.h.co;
            String session=r.h.session.sessionId(),owner=r.a.id(),lease=r.a.session.peerSessionId();
            var scope=CoopGuestForce.scope(session,r.a.binding);
            var points=new AtomicInteger(20);
            var archive=new coop.career.ForceArchiveFixture(owner,points);
            var frames=new ArrayList<coop.save.CoopGuestFleetImage.ForceImage>();
            var op=new CoopGuestForce(new HashMap<>(),scope,()->true,tag->{
                var f=archive.frame(session,10+frames.size());frames.add(f);return f;
            });
            coop.compat.CoopForceSourceTest.debit(points,op);
            var id=op.confirmed();
            assertEquals(19,points.get());assertEquals(2,frames.size());
            assertTrue(h.observeForce(owner,lease,parent,scope.binding(),id,"BEFORE",frames.get(0),10));
            assertTrue(h.observeForce(owner,lease,parent,scope.binding(),id,"AFTER",frames.get(1),11));
            assertTrue(r.a.co.requestPursuit("npc",()->{},id));
            r.deliver(r.a,r.h);r.now.set(2000);h.tick(null);
            r.deliver(r.h,r.a);r.deliver(r.h,r.b);
            String child=r.a.binding.battleId();assertNotEquals(parent,child);
            r.action(child,r.b,CoopMessages.BattleTransitionAction.ACCEPT);
            r.action(child,r.a,CoopMessages.BattleTransitionAction.START);
            r.action(child,r.b,CoopMessages.BattleTransitionAction.SCENE_READY);
            var calls=new AtomicInteger();var wallet=Map.of("storyPoints","19","credits","180","supplies","0");
            var bare=CoopMessages.battleTransition(session,42,r.now.get(),"st1."+child,child,CoopMessages.BattleTransitionAction.COMMIT,"","enemy","Corvus","npc").withSenderId(owner);
            r.h.net.wire.clear();
            if(cut.equals("noDispatch")){
                assertTrue(h.relayControl(bare));
                assertEquals(PENDING,read(r.saved,"npc",parent).get("phase"));
                assertEquals(0,forwards(r),"paid COMMIT reached B before a dispatch witness");
            }
            assertTrue(op.dispatch(child,wallet,()->wallet,calls::incrementAndGet));
            var commit=op.attach(bare,parent,"npc",owner,lease);
            assertNotSame(bare,commit);
            if(cut.equals("wrongBinding")){
                assertTrue(h.relayControl(new CoopMessages.Message(commit.type(),session,43,r.now.get(),
                        commit.payloadJson().replace(scope.binding(),"foreign"),owner)));
                assertEquals(PENDING,read(r.saved,"npc",parent).get("phase"));
                assertEquals(0,forwards(r),"wrong dispatch witness must not reach B");
            }
            var fault=new Fault(r.saved,cut);
            try {assertTrue(h.relayControl(commit));}
            catch(IllegalStateException injected){System.out.println("paid handover failure="+injected);}
            System.out.println("PAID cut="+cut+" charge="+points+" order="+read(r.saved,"npc",parent).get("phase")+" forwarded="+forwards(r));
            if(cut.equals("before")){
                assertEquals(0,forwards(r));assertTrue(h.relayControl(commit));
            }
            assertEquals(1,forwards(r));assertEquals(ENTERED,read(r.saved,"npc",parent).get("phase"));
            assertEquals(1,calls.get());assertEquals(19,points.get());
            r.h.net.wire.clear();
            assertTrue(h.relayControl(new CoopMessages.Message(commit.type(),session,44,r.now.get(),commit.payloadJson(),r.b.id())));
            assertFalse(r.h.net.wire.stream().anyMatch(w->w.to().equals(owner)
                    && "FORWARD".equals(CoopMessages.payload(w.m()).optionalString("action",""))),"B is not a COMMIT authority even after acceptance");
            assertFalse(op.dispatch(child,wallet,()->wallet,calls::incrementAndGet));
            assertEquals(cut.equals("before")?2:1,fault.writes);
        }
    }
}
