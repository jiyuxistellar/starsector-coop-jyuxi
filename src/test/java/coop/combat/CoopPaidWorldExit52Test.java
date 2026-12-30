package coop.combat;

import coop.net.CoopMessages;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopPursuitOrders.*;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopPaidWorldExit52Test {
    @ParameterizedTest @ValueSource(strings={"cold","missingReceipt","missingReceiptLive","wrongBinding","wrongRound","noDispatch","active"})
    void paidDelegatedWorldReceiptAfterReopenReleasesOnlyItsOriginalTarget(String cut,TestInfo info)throws Exception {
        var f=new CoopWorldEvidenceTest();f.setup(info);
        try{
            var r=f.r;var host=r.h.co;
            String first=f.battle;
            f.returned();
            String sid=r.h.session.sessionId(),owner=r.a.id(),lease=r.a.session.peerSessionId();
            var scope=CoopGuestForce.scope(sid,r.a.binding);
            var points=new AtomicInteger(20);
            var archive=new coop.career.ForceArchiveFixture(owner,points);
            var frames=new ArrayList<coop.save.CoopGuestFleetImage.ForceImage>();
            var op=new CoopGuestForce(f.guest,scope,()->true,tag->{
                var image=archive.frame(sid,10+frames.size());frames.add(image);return image;
            });
            coop.compat.CoopForceSourceTest.debit(points,op);
            var id=op.confirmed();
            assertEquals(19,points.get());assertEquals(2,frames.size());
            assertTrue(host.observeForce(owner,lease,first,scope.binding(),id,"BEFORE",frames.get(0),10));
            assertTrue(host.observeForce(owner,lease,first,scope.binding(),id,"AFTER",frames.get(1),11));
            var fee=CoopGuestForce.read(f.data,first);
            r.a.co.localClosed();r.b.co.localClosed();
            assertTrue(r.a.co.requestPursuit("npc",()->{},id));
            r.deliver(r.a,r.h);CoopMultiplayerLifecycle285Test.health(r,1001);
            String child=f.battle=r.a.co.binding().battleId();assertNotEquals(first,child);
            r.action(child,r.b,ACCEPT);r.action(child,r.a,START);r.action(child,r.b,SCENE_READY);
            var calls=new AtomicInteger();var wallet=Map.of("storyPoints","19","credits","180","supplies","0");
            var bare=CoopMessages.battleTransition(sid,42,r.now.get(),"st1."+child,child,COMMIT,"","enemy","Corvus","npc").withSenderId(owner);
            assertTrue(op.dispatch(child,wallet,()->wallet,calls::incrementAndGet));
            var commit=op.attach(bare,first,"npc",owner,lease);
            assertNotSame(bare,commit);assertTrue(host.relayControl(commit));
            var selected=read(f.data,"npc",first);
            assertEquals(ENTERED,selected.get("phase"));assertTrue(verifyGuest(f.data,selected));
            f.report=f.make("WIN",3,"npc");
            f.returned();f.prepare();
            boolean live=cut.equals("active")||cut.equals("missingReceiptLive");
            if(!live){
                f.cold();
                assertEquals(REVIEW,read(f.data,"npc",first).get("phase"));
                assertTrue(blocked(f.data,"npc"));
            }
            String receiptKey="coop.career.guestForceReceipts.v1";
            var escrow=f.data.get(receiptKey);
            var ledger=new LinkedHashMap<>(orders(f.data));
            if(cut.startsWith("missingReceipt"))f.data.remove(receiptKey);
            if(cut.equals("wrongBinding")||cut.equals("wrongRound")){
                var mismatch=new LinkedHashMap<>(fee);
                mismatch.put(cut.equals("wrongBinding")?"bind":"round","other");
                f.data.put(receiptKey,new LinkedHashMap<>(Map.of(first,sealed(mismatch))));
            }
            if(cut.equals("noDispatch")){
                var row=read(f.data,"npc",first);row.remove("nativeDispatch");
                orders(f.data).replaceAll((k,v)->sealed(row));
            }
            if(live)assertTrue(r.h.co.admitWorldEvidence(f.report,true));
            else f.retry(4500);
            System.out.println("PAID_WORLD cut="+cut+" writes="+f.h.writes+" permits="+f.h.settled
                    +" phase="+read(f.data,"npc",first).get("phase")+" blocked="+blocked(f.data,"npc"));
            if(!cut.equals("cold")&&!cut.equals("active")){
                assertTrue(blocked(f.data,"npc"));
                assertNotNull(escrow);f.data.put(receiptKey,escrow);
                f.data.put(KEY,ledger);
                var old=read(f.data,"npc",first);
                closeWitnessedTarget(f.data,"other",child,"npc");
                closeWitnessedTarget(f.data,sid,child,"other");
                closeWitnessedTarget(f.data,sid,first,"npc");
                assertEquals(old,read(f.data,"npc",first));
            }
            f.cold();f.retry(8700);f.ack();
            assertEquals(1,f.h.writes);assertEquals(2,f.h.settled);assertEquals(2,f.h.dispositions);
            assertEquals(child,CoopWorldEvidence.read(f.data,first).get("confirmedBy"));
            assertEquals("RELEASED",CoopWorldEvidence.read(f.data,first).get("awards"));
            assertEquals("RELEASED",CoopWorldEvidence.read(f.data,child).get("awards"));
            assertFalse(CoopDelegatedReceipt.has(f.data,first));
            assertTrue(CoopDelegatedReceipt.has(f.data,child));
            assertEquals(1,calls.get());assertEquals(19,points.get());assertEquals(fee,CoopGuestForce.read(f.data,first));
            var result=read(f.data,"npc",first);
            for(var key:List.of("operation","target","owner","version","choice","fees","nativeDispatch"))
                assertEquals(selected.get(key),result.get(key));
            assertFalse(blocked(f.data,"npc"),"exact world and fee evidence should release the original completed chain");
            assertFalse(CoopWorldEvidence.blocked(f.data,"npc"));
            assertEquals(END,result.get("phase"));
        }finally{f.finish();}
    }
    private static String sealed(Map<String,Object> row){
        String body=coop.compat.CoopNexCommandLedger.json(row);
        return coop.handshake.CoopChecksum.sha256Text(body)+body;
    }
}
