package coop.combat;

import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.combat.CoopBattleTransition.Action.*;
import static coop.combat.CoopHostedTransfer.Status.*;
import static coop.combat.CoopPursuitOrders.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopHostedTransferTest {
    @org.junit.jupiter.api.Test void f10RetiredFreeExitRequiresOriginalHostWinOwnerAndReviewWithoutPayment(){
        var data=new HashMap<String,Object>();
        String s="session",h="H",a="A",t="b290",id="parent",token="handoff";
        coop.career.CoopEncounterRounds.seal(data,id,"",a,h,Set.of(h,a,"B"),List.of(t));
        var window=new CoopHostPursuitWindow(()->1L,1000);
        assertTrue(window.retire(data,id,a,token,t,"EXPIRED"));
        isolate(data,s,id,t,"NO_VERIFIED_EXIT");
        assertFalse(finishExpiredExit(data,s,h,a,t,id,token));
        assertTrue(window.retire(data,id,a,token,t,"REVIEW"));
        assertFalse(finishExpiredExit(data,s,h,a,t,id,token));
        coop.career.CoopEncounterRounds.recordReturnOutcome(data,id,h,true);
        assertFalse(finishExpiredExit(data,s,h,"B",t,id,token));
        assertFalse(finishExpiredExit(data,s,"B",a,t,id,token));
        assertFalse(finishExpiredExit(data,s,h,a,t,id,"wrong"));
        assertFalse(finishExpiredExit(data,"cold",h,a,t,id,token));
        assertTrue(blocked(data,t));
        assertTrue(finishExpiredExit(data,s,h,a,t,id,token));
        assertFalse(finishExpiredExit(data,s,h,a,t,id,token));
        assertFalse(blocked(data,t));
        assertTrue(window.closed(data,id));
        assertEquals("PARENT_NATIVE_RETURN_ONLY",read(data,t,id).get("resolution"));
    }

    @org.junit.jupiter.api.Test void d229CutDoesNotPersistOrphanedSeatClaimsOrDropFeeEvidence(){
        // Original checksummed receipt from D2-29 Success29 H. No live player profile is required.
        String original="414d4d9c721c188cdcef3f64b2f19316ec2c655b6efae1a608d9a9064c866ffb{\"choice\":\"PURSUE\",\"due\":\"1797538631281\",\"eligible\":[\"3b109b88-e299-4468-9259-e7f52d1d2f56\",\"414e39df-4631-4317-a7eb-24afc9b1fd6a\"],\"fees\":{\"credits\":\"NOT_REQUIRED\",\"storyPoints\":\"NOT_REQUIRED\",\"supplies\":\"NOT_REQUIRED\"},\"holder\":\"cb1.MjUzZjMxYmUtN2UyMi00MGVjLTk0ODYtMGIwMzI5ZjBkZGQ4.M2IxMDliODgtZTI5OS00NDY4LTkyNTktZTdmNTJkMWQyZjU2.939\",\"nativeAfter\":{\"credits\":\"0x1.e848p17\",\"storyPoints\":\"22\",\"supplies\":\"0x1.0cp7\"},\"nativeBefore\":{\"credits\":\"0x1.e848p17\",\"storyPoints\":\"22\",\"supplies\":\"0x1.0cp7\"},\"nativeDispatch\":\"CONFIRMED_FREE\",\"nativePayer\":\"3b109b88-e299-4468-9259-e7f52d1d2f56\",\"next\":\"cb1.MjUzZjMxYmUtN2UyMi00MGVjLTk0ODYtMGIwMzI5ZjBkZGQ4.M2IxMDliODgtZTI5OS00NDY4LTkyNTktZTdmNTJkMWQyZjU2.10745\",\"occupied\":[\"3b109b88-e299-4468-9259-e7f52d1d2f56\",\"414e39df-4631-4317-a7eb-24afc9b1fd6a\"],\"operation\":\"c88d8080-2c14-4046-88f8-57ccd990a08f\",\"owner\":\"414e39df-4631-4317-a7eb-24afc9b1fd6a\",\"parent\":\"cb1.MjUzZjMxYmUtN2UyMi00MGVjLTk0ODYtMGIwMzI5ZjBkZGQ4.M2IxMDliODgtZTI5OS00NDY4LTkyNTktZTdmNTJkMWQyZjU2.939\",\"phase\":\"SELECTED\",\"result\":\"WIN\",\"route\":\"HOSTED\",\"session\":\"253f31be-7e22-40ec-9486-0b0329f0ddd8\",\"target\":\"b290\",\"version\":\"87d1eb9f-eb0f-4fb8-844a-131c553026a1|4fc8bfb8-6cfb-44db-b660-7d9bcfb8972a|7cfb042b-d5c9-4533-a706-393e1e8bee59\"}";
        Map<String,Object> data=new HashMap<>();
        var body=coop.net.CoopJson.parseObject(original.substring(64));
        String sid=(String)body.get("session"), parent=(String)body.get("parent"), child=(String)body.get("next");
        long due=Long.parseLong((String)body.get("due"));
        String key=coop.compat.CoopNexCommandLedger.json(List.of("b290",parent));
        orders(data).put(key,original);
        reconcileExpiredHost(data,sid,due-1,null);
        reconcileExpiredHost(data,"other",due,null);
        assertEquals(original,orders(data).get(key));
        assertThrows(IllegalStateException.class,()->reconcileExpiredHost(data,sid,due,child));
        assertEquals(original,orders(data).get(key));
        reconcileExpiredHost(data,sid,1797538962032L,null);
        var result=read(data,"b290",parent);
        assertEquals(REVIEW,result.get("phase"));
        assertEquals(List.of(),result.get("occupied"));
        for (var k:List.of("fees","owner","operation","parent","nativeBefore","nativeAfter","next","eligible"))
            assertEquals(body.get(k),result.get(k));
        assertTrue(blocked(data,"b290"));
        reconcileExpiredHost(data,sid,1797538962033L,null);
        assertEquals(result,read(data,"b290",parent));
        assertTrue(cancelledParent(data,sid,"b290",parent,child));
        assertFalse(cancelledParent(data,"new","b290",parent,child));
        assertFalse(cancelledParent(data,sid,"b290",parent,"wrong"));
        finishCancelledParent(data,sid,"b290",parent,child,"wrong");
        assertTrue(blocked(data,"b290"));
        String op=(String)body.get("operation");
        finishCancelledParent(data,sid,"b290",parent,child,op);
        assertFalse(blocked(data,"b290"));
        finishCancelledParent(data,sid,"b290",parent,child,op);
        assertEquals("PARENT_NATIVE_RETURN_ONLY",read(data,"b290",parent).get("resolution"));
        assertEquals(body.get("fees"),read(data,"b290",parent).get("fees"));
    }

    @org.junit.jupiter.api.Test void differentOperationWithSameChildCanNeverBeCancelledOrChargedByOldTransfer(){
        int n=2;long grace=60000;
        try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(n)){
            String sid=r.h.session.sessionId(),owner=r.a.id(),h=r.h.id();
            var guests=n==2?Set.of(owner):Set.of(owner,r.b.id());
            var prior=new CoopBattleTransition(sid,"st1.old","old",h,guests,1);
            prior.apply(OFFER,h,"",1);
            for (var p:guests) prior.apply(ACCEPT,p,"",1);
            prior.apply(START,h,"",1);
            for (var p:guests) prior.apply(SCENE_READY,p,"",1);
            prior.apply(COMMIT,h,"",1);
            prior.apply(RETURN_BEGIN,h,"WIN",1);
            for (var p:guests) prior.apply(RETURN_READY,p,"",1);
            prior.apply(RETURN_COMMIT,h,"",1);
            var order=new CoopHostedTransfer(r.h.session,prior,"next","npc",owner,guests,"PURSUE.1",1,grace);
            var old=new HashMap<>(orders(r.saved));
            var replacement=new java.util.HashMap<String,Object>();
            assertTrue(select(replacement,sid,"old",owner,"npc","next","PURSUE.1",Set.of(h,owner),1,"HOSTED"));
            assertNotEquals(old,orders(replacement));
            r.saved.put(KEY,orders(replacement));
            var other=read(r.saved,"npc","old");
            int[] repairs={0}; order.parentRepairs=()->repairs[0]++;
            order.cancel(sid,"next","OLD_CANCEL");
            assertEquals(0,repairs[0],"a different operation cannot release any parent draft");
            assertEquals(other,read(r.saved,"npc","old"));
            assertEquals("",beforeForce(r.saved,order,owner,2,Map.of("storyPoints","3")));
            assertEquals(other,read(r.saved,"npc","old"));
        }
    }

    @org.junit.jupiter.api.Test void failedParentWriteRemainsRetryableAndCancelledOnlyOnce(){
        int n=2;long grace=60000;
        try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(n)){
            String sid=r.h.session.sessionId(),owner=r.a.id(),h=r.h.id();
            var guests=n==2?Set.of(owner):Set.of(owner,r.b.id());
            var prior=new CoopBattleTransition(sid,"st1.old","old",h,guests,1);
            prior.apply(OFFER,h,"",1);
            for (var p:guests) prior.apply(ACCEPT,p,"",1);
            prior.apply(START,h,"",1);
            for (var p:guests) prior.apply(SCENE_READY,p,"",1);
            prior.apply(COMMIT,h,"",1);
            prior.apply(RETURN_BEGIN,h,"WIN",1);
            for (var p:guests) prior.apply(RETURN_READY,p,"",1);
            prior.apply(RETURN_COMMIT,h,"",1);
            var order=new CoopHostedTransfer(r.h.session,prior,"next","npc",owner,guests,"PURSUE.1",1,grace);
            var proof=Map.<String,Object>of("round","old","session",sid,"earned",List.of(h,owner),
                    "lost",Map.of(owner,List.of("9527")),"casualties",List.of("e8ab"));
            rememberParent(r.saved,order,proof);
            rememberParent(r.saved,order,proof);
            assertThrows(IllegalStateException.class,()->rememberParent(r.saved,order,
                    Map.of("round","old","session",sid,"earned",List.of(h))));
            int[] calls={0};
            order.parentRepairs=()->{if (++calls[0]==1)throw new IllegalStateException("journal unavailable");};
            assertThrows(IllegalStateException.class,()->order.cancel(sid,"next","TIMEOUT"));
            assertEquals(PENDING,read(r.saved,"npc","old").get("phase"));
            order.cancel(sid,"next","TIMEOUT");
            order.cancel(sid,"next","REPLAY");
            assertEquals(2,calls[0]);
            Map<String,Object> cold=new HashMap<>();
            cold.put(KEY,new HashMap<>(orders(r.saved)));
            assertEquals(proof,read(cold,"npc","old").get("parentProof"));
            assertEquals(List.of(),read(cold,"npc","old").get("occupied"));
            assertEquals(REVIEW,read(r.saved,"npc","old").get("phase"));
            assertTrue(blocked(r.saved,"npc"));
        }
    }
    @ParameterizedTest @CsvSource({"2,false,false","3,false,false","3,true,false","3,true,true","3,false,true"})
    void renewedSceneCannotSpendAnOldReadyUntilItsOwnEngineAnswers(int n,boolean bFirst,boolean renewB) {
        long grace=60000;
        try (var r=new CoopDelegatedBattleCoordinatorTest.Rig(n)) {
            String sid=r.h.session.sessionId(),owner=r.a.id(),h=r.h.id();
            var guests=n==2?Set.of(owner):Set.of(owner,r.b.id());
            var prior=new CoopBattleTransition(sid,"st1.old","old",h,guests,1);
            prior.apply(OFFER,h,"",1);
            for (var p:guests) prior.apply(ACCEPT,p,"",1);
            prior.apply(START,h,"",1);
            for (var p:guests) prior.apply(SCENE_READY,p,"",1);
            prior.apply(COMMIT,h,"",1);
            prior.apply(RETURN_BEGIN,h,"WIN",1);
            for (var p:guests) prior.apply(RETURN_READY,p,"",1);
            prior.apply(RETURN_COMMIT,h,"",1);
            var order=new CoopHostedTransfer(r.h.session,prior,"next","npc",owner,guests,"PURSUE.1",1,grace);
            var next=new CoopBattleTransition(sid,"st1.next","next",h,guests,1);
            var session=r.h.session;
            assertTrue(order.apply(session,r.h.net::isPeerConnected,next,OFFER,h,"",1));
            for (var p:guests) assertTrue(order.apply(session,r.h.net::isPeerConnected,next,ACCEPT,p,"",1));
            assertTrue(order.apply(session,r.h.net::isPeerConnected,next,START,h,"",2));
            var seat=renewB?r.b:r.a;
            if(bFirst)assertTrue(order.apply(session,r.h.net::isPeerConnected,next,SCENE_READY,r.b.id(),"",3));
            assertTrue(order.apply(session,r.h.net::isPeerConnected,next,SCENE_READY,owner,"",4));
            if(n==3 && !bFirst)assertTrue(order.apply(session,r.h.net::isPeerConnected,next,SCENE_READY,r.b.id(),"",5));
            assertEquals(CoopBattleTransition.Phase.SCENE_READY,next.phase());
            var original=read(r.saved,"npc","old");
            var lease=seat.session.peerSessionId();
            order.drop(sid,seat.id(),lease,60_005);
            r.h.net.connected.remove(seat.id());
            assertEquals(WAIT,order.status(session,r.h.net::isPeerConnected,6));
            assertNotEquals(lease,CoopMultiplayerLifecycle285Test.renew(r,seat));
            assertEquals(READY,order.status(session,r.h.net::isPeerConnected,4715));
            assertFalse(order.apply(session,r.h.net::isPeerConnected,next,COMMIT,h,"",4715),
                    "14-29: replacement link has not yet confirmed that the original scene still exists");
            assertEquals(original,read(r.saved,"npc","old"));
            assertEquals(Set.of(seat.id()),next.waitingForScene());
            order.drop(sid,seat.id(),lease,4716);
            assertTrue(order.apply(session,r.h.net::isPeerConnected,next,SCENE_READY,seat.id(),"",4717));
            assertTrue(order.apply(session,r.h.net::isPeerConnected,next,COMMIT,h,"",4718));
            order.cancel(sid,"next","stale abort");
            var finalRow=read(r.saved,"npc","old");
            for(var key:List.of("operation","next","parent","fees","owner","eligible","due","version"))
                assertEquals(original.get(key),finalRow.get(key));
            assertEquals(ENTERED,finalRow.get("phase"));assertEquals("next",finalRow.get("holder"));
            assertEquals(guests,next.committedParticipantPlayerIds());
        }
    }

    @ParameterizedTest @CsvSource({"2,0,0","3,0,0","2,2000,1999","3,2000,1999","2,2000,2000","3,2000,2001",
            "2,60000,59999","3,60000,60000","2,120000,60001"})
    void beforeEntryKeepsFirstDeadlineAfterEntryRejectsOldCancel(int n,long grace,long reconnect) {
        try (var r=new CoopDelegatedBattleCoordinatorTest.Rig(n)) {
            String sid=r.h.session.sessionId(),owner=r.a.id(),h=r.h.id();
            var guests=n==2?Set.of(owner):Set.of(owner,r.b.id());
            var prior=new CoopBattleTransition(sid,"st1.old","old",h,guests,1);
            prior.apply(OFFER,h,"",1);
            for (var p:guests) prior.apply(ACCEPT,p,"",1);
            prior.apply(START,h,"",1);
            for (var p:guests) prior.apply(SCENE_READY,p,"",1);
            prior.apply(COMMIT,h,"",1);
            prior.apply(RETURN_BEGIN,h,"WIN",1);
            for (var p:guests) prior.apply(RETURN_READY,p,"",1);
            prior.apply(RETURN_COMMIT,h,"",1);
            var order=new CoopHostedTransfer(r.h.session,prior,"next","npc",owner,guests,"PURSUE.1",1,grace);
            var next=new CoopBattleTransition(sid,"st1.next","next",h,guests,1);
            var session=r.h.session;
            assertTrue(order.apply(session,r.h.net::isPeerConnected,next,OFFER,h,"",1));
            for (var p:guests) assertTrue(order.apply(session,r.h.net::isPeerConnected,next,ACCEPT,p,"",1));
            var lease=r.a.session.peerSessionId();
            order.drop(sid,owner,lease,1+grace);
            order.drop(sid,owner,lease,999999);
            order.drop("foreign",owner,lease,1);
            assertEquals(grace==0?EXPIRED:WAIT,order.status(session,r.h.net::isPeerConnected,1));
            assertFalse(order.apply(session,r.h.net::isPeerConnected,next,START,h,"",1));
            CoopMultiplayerLifecycle285Test.renew(r,r.a);
            long now=1+reconnect;
            boolean inTime=reconnect<Math.min(grace,60000);
            assertEquals(inTime?READY:EXPIRED,order.status(session,r.h.net::isPeerConnected,now));
            if (inTime) {
                assertTrue(order.apply(session,r.h.net::isPeerConnected,next,START,h,"",now));
                for (var p:guests) assertTrue(order.apply(session,r.h.net::isPeerConnected,next,SCENE_READY,p,"",now));
                assertEquals("old",read(r.saved,"npc","old").get("holder"));
                assertTrue(order.apply(session,r.h.net::isPeerConnected,next,COMMIT,h,"",now));
            }
            order.cancel(sid,"next","late");
            var row=read(r.saved,"npc","old");
            assertEquals(inTime?ENTERED:REVIEW,row.get("phase"));
            assertEquals(inTime?"next":"old",row.get("holder"));
            assertEquals(inTime?n:0,((List<?>)row.get("occupied")).size());
            assertEquals(inTime?guests:Set.of(),next.committedParticipantPlayerIds());
            assertTrue(blocked(r.saved,"npc"));
            assertFalse(blocked(r.saved,"other"));
            assertEquals("WIN",prior.outcome());
            System.out.println("H_TRANSFER seats="+n+" owner="+owner+" G="+grace+" now="+now+
                    " D="+(1+grace)+" phase="+row.get("phase")+" previous="+prior.phase()+" oldCancelIgnored="+inTime);
        }
    }
    @org.junit.jupiter.api.Test void supportTimeoutCannotVetoOwnerOrClaimChild() {
        try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            var session=r.h.session;
            String sid=session.sessionId(),h=r.h.id(),owner=r.a.id(),b=r.b.id();
            var guests=Set.of(owner,b);
            var prior=new CoopBattleTransition(sid,"st1.parent","parent",h,guests,1);
            prior=new CoopD11DFRoomLifecycleMatrixTest().copyClosed(r,prior,h,guests);
            var tx=new CoopHostedTransfer(session,prior,"next","npc",owner,guests,"option1",1,2000);
            var child=new CoopBattleTransition(sid,"st1.next","next",h,guests,1);
            assertTrue(tx.apply(session,r.h.net::isPeerConnected,child,OFFER,h,"",1));
            tx.drop(sid,b,r.b.session.peerSessionId(),2001);
            assertTrue(tx.apply(session,r.h.net::isPeerConnected,child,ACCEPT,owner,"",2));
            assertFalse(tx.apply(session,r.h.net::isPeerConnected,child,ACCEPT,b,"",2));
            assertFalse(tx.apply(session,r.h.net::isPeerConnected,child,ABORT,b,"",2));
            assertFalse(tx.apply(session,r.h.net::isPeerConnected,child,START,h,"",2000));
            assertTrue(tx.apply(session,r.h.net::isPeerConnected,child,START,h,"",2001));
            assertTrue(tx.apply(session,r.h.net::isPeerConnected,child,SCENE_READY,owner,"",2001));
            assertTrue(tx.apply(session,r.h.net::isPeerConnected,child,COMMIT,h,"",2002));
            assertEquals(Set.of(owner),child.committedParticipantPlayerIds());
            assertEquals(guests,prior.committedParticipantPlayerIds());
            assertEquals(Set.of(h,owner),new HashSet<>((List<?>)read(r.saved,"npc","parent").get("occupied")));
            var data=r.saved;
            coop.career.CoopEncounterRounds.seal(data,"next","parent",owner,h,Set.of(owner,h),Set.of("npc"));
            coop.career.CoopEncounterRounds.recordReturnOutcome(data,"next",owner,true);
            assertFalse(coop.career.CoopEncounterRounds.confirmedReturn(data,"next",h,true));
            coop.career.CoopEncounterRounds.recordReturnOutcome(data,"next",h,true);
            assertTrue(coop.career.CoopEncounterRounds.confirmedReturn(data,"next",h,true));
            assertFalse(coop.career.CoopEncounterRounds.confirmedReturn(data,"next",h,false));
        }
    }
}
