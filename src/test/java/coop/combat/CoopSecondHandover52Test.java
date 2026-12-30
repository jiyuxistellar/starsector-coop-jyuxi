package coop.combat;
import java.util.*;
import coop.net.CoopMessages;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopPursuitOrders.*;
import static coop.combat.CoopBattleTransition.Action.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopSecondHandover52Test {
    @ParameterizedTest @CsvSource({"false,false","false,true","true,false","true,true"})
    void b290SecondOrderExpiresIndependently(boolean aReady,boolean damagedPrior){
        try(var r=new Rig(3)){
            var s=r.h.session;
            String sid=s.sessionId(),a=r.a.id(),h=r.h.id(),b=r.b.id(),target="b290";
            var seats=Set.of(a,b);
            var blank=new CoopBattleTransition(sid,"st1.initial","initial",h,seats,1);
            var initial=new CoopD11DFRoomLifecycleMatrixTest().copyClosed(r,blank,h,seats);
            var first=new CoopHostedTransfer(s,initial,"one",target,a,seats,"P1",2,60000);
            var m=new CoopBattleTransition(sid,"st1.one","one",h,seats,2);
            var fee=Map.of("storyPoints","19","credits","500","supplies","55");
            var wallet=new LinkedHashMap<>(fee);wallet.put("storyPoints","20");
            assertEquals(first.operation,beforeForce(r.saved,first,a,2,wallet));
            assertTrue(afterForce(r.saved,first,a,first.operation,fee));
            assertTrue(dispatch(r.saved,first,a,2,()->fee,()->{}));
            var proof=Map.<String,Object>of("round","initial","session",sid,"earned",List.of(h,a,b),"lost",Map.of(b,List.of("ship")));
            rememberParent(r.saved,first,proof);
            assertTrue(first.apply(s,r.h.net::isPeerConnected,m,OFFER,h,"",3));
            for(String g:seats)assertTrue(first.apply(s,r.h.net::isPeerConnected,m,ACCEPT,g,"",3));
            assertTrue(first.apply(s,r.h.net::isPeerConnected,m,START,h,"",4));
            for(String g:seats)assertTrue(first.apply(s,r.h.net::isPeerConnected,m,SCENE_READY,g,"",4));
            assertTrue(first.apply(s,r.h.net::isPeerConnected,m,COMMIT,h,"",5));
            assertTrue(m.apply(RETURN_BEGIN,h,"WIN",6));
            for(String g:seats)assertTrue(m.apply(RETURN_READY,g,"",6));
            assertTrue(m.apply(RETURN_COMMIT,h,"",7));
            assertFalse(r.h.co.offer(target,b,1,"enemy","Corvus"));
            var prior=read(r.saved,target,"initial");
            if(damagedPrior){
                prior.remove(aReady?"parentClosed":"nativeDispatch");
                var body=coop.compat.CoopNexCommandLedger.json(prior);
                orders(r.saved).replaceAll((k,v)->coop.handshake.CoopChecksum.sha256Text(body)+body);
                assertThrows(IllegalStateException.class,()->new CoopHostedTransfer(s,m,"two",target,a,seats,"P2",8,60000));
                assertEquals(prior,read(r.saved,target,"initial"));
                assertTrue(read(r.saved,target,"one").isEmpty());return;
            }
            var second=new CoopHostedTransfer(s,m,"two",target,a,seats,"P2",8,60000);
            var next=new CoopBattleTransition(sid,"st1.two","two",h,seats,8);
            var continued=read(r.saved,target,"initial");
            assertEquals("CONTINUED",continued.get("resolution"));
            for(String k:List.of("operation","fees","holder","owner","parentProof","nativeDispatch"))
                assertEquals(prior.get(k),continued.get(k));
            assertTrue(second.apply(s,r.h.net::isPeerConnected,next,OFFER,h,"",9));
            for(String g:seats)assertTrue(second.apply(s,r.h.net::isPeerConnected,next,ACCEPT,g,"",9));
            assertTrue(second.apply(s,r.h.net::isPeerConnected,next,START,h,"",10));
            if(aReady)assertTrue(second.apply(s,r.h.net::isPeerConnected,next,SCENE_READY,a,"",10));
            second.drop(sid,a,r.a.session.peerSessionId(),60010);
            r.h.net.connected.remove(a);
            assertFalse(second.apply(s,r.h.net::isPeerConnected,next,COMMIT,b,"",11));
            assertFalse(second.apply(s,r.h.net::isPeerConnected,next,COMMIT,h,"",60010));
            assertTrue(second.apply(s,r.h.net::isPeerConnected,next,ABORT,h,"",60010));
            first.cancel(sid,"one","stale");second.cancel(sid,"two","duplicate");
            assertEquals(continued,read(r.saved,target,"initial"));
            assertTrue(m.returnedVictory());assertTrue(next.committedParticipantPlayerIds().isEmpty());
            var quarantined=read(r.saved,target,"one");
            assertEquals("one",quarantined.get("holder"));assertEquals(REVIEW,quarantined.get("phase"));
            assertEquals(List.of(),quarantined.get("occupied"));
            CoopMultiplayerLifecycle285Test.renew(r,r.a);
            assertFalse(r.h.co.offer(target,b,2,"enemy","Corvus"));
            assertTrue(r.h.co.offer("other",b,3,"enemy","Corvus"));
            assertTrue(blocked(r.saved,target));assertFalse(blocked(r.saved,"other"));
            System.out.println("N20 ready="+aReady+" prior=preserved phase="+quarantined.get("phase")+" another=true");
        }
    }

    @Test void expiredCommittedDelegateCannotGrantBOrSendOldWritesToANewEncounter(){
        var f=new CoopDelegatedGrace11Test();f.before();
        try{
            var r=f.r;
            f.drop(r.a,true,1001);f.tick(3001);
            String old=r.a.session.peerSessionId();
            assertNotEquals(old,CoopMultiplayerLifecycle285Test.renew(r,r.a));
            assertFalse(r.h.co.offer("npc",r.b.id(),2,"enemy","Corvus"));
            assertTrue(r.h.co.conflictsWithDelegation("npc",Set.of()));
            // The unsettled COMMIT still owns B, even after A renews. The
            // corresponding positive offer runs after a settled return in Grace11.
            assertTrue(r.h.co.conflictsWithDelegation("other",Set.of(r.b.id())));
            assertFalse(r.h.co.offer("other",r.b.id(),3,"enemy","Corvus"));
            r.h.net.wire.clear();
            for(var e:List.of(r.a,r.b)){
                for(var act:List.of(CoopMessages.BattleTransitionAction.RETURN_BEGIN,
                        CoopMessages.BattleTransitionAction.RETURN_COMMIT,CoopMessages.BattleTransitionAction.COMMIT))
                    r.action(f.first,e,act);
                assertTrue(r.h.co.relayControl(CoopCombatLeaseRuntime285Test.deployment(e,f.first,"REQUEST")));
            }
            assertThrows(IllegalArgumentException.class,()->r.loss(f.first));
            assertTrue(r.h.net.wire.isEmpty());
            assertNull(((Map<?,?>)r.saved.get("coop.delegatedBattleJournal.v1")).get(f.first+":outcome"));assertEquals(0,r.h.settled);
            assertTrue(r.h.co.conflictsWithDelegation("npc",Set.of()));
            assertEquals(1,f.releases.get());
            System.out.println("14-25 oldWrites=0 takeover=false nextInvite=false blocked=true");
        }finally{f.after();}
    }
}
