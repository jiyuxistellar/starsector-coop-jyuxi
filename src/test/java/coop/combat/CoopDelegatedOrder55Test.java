package coop.combat;

import com.fs.starfarer.api.Global;
import coop.net.CoopMessages;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopPursuitOrders.*;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import static org.junit.jupiter.api.Assertions.*;

/** Authentic same-key journals from two separate selections may never adopt one another's live room. */
class CoopDelegatedOrder55Test {
    @ParameterizedTest @ValueSource(strings={"config","commit","cold","abort","replay","settle","normal"})
    void originalHandoffSurvivesJournalReplacementAtEveryBarrier(String cut)throws Exception{
        var f=new CoopPursuitOrdersTest();f.open();
        try{
            var r=f.r;
            boolean config=cut.equals("config");
            if(config)f.fixture.choose();
            String child=config?(String)f.current().get("next"):f.prepare();
            if(!config) {
                r.action(child,r.b,ACCEPT);r.action(child,r.a,START);r.action(child,r.b,SCENE_READY);
            }
            var old=f.current();
            boolean entered=Set.of("settle","replay").contains(cut);
            if(entered)r.action(child,r.a,COMMIT);
            if(cut.equals("settle")){
                r.action(child,r.a,RETURN_BEGIN);r.loss(child);r.action(child,r.b,RETURN_READY);r.action(child,r.a,RETURN_COMMIT);
            }
            var original=orders(r.saved);var before=new LinkedHashMap<>(original);
            var foreign=new LinkedHashMap<String,Object>();
            var players=Set.of(r.a.id(),r.b.id());
            if(cut.equals("cold"))foreign.put(KEY,new LinkedHashMap<>(original));
            else {
                assertTrue(select(foreign,f.sid,f.parent,r.a.id(),"npc",child,r.a.session.peerSessionId(),players,1,"DELEGATED"));
                assertNotEquals(old.get("operation"),read(foreign,"npc",f.parent).get("operation"));
                if(entered)enter(foreign,f.sid,f.parent,"npc",child,r.a.id(),players,2);
            }
            var other=orders(foreign);var expected=new LinkedHashMap<>(other);
            var sector=Global.getSector();
            if(cut.equals("cold"))Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?foreign:null));
            else if(!cut.equals("normal"))r.saved.put(KEY,other);
            r.h.net.wire.clear();
            if(config){
                f.fixture.tick(1001);
                assertEquals(f.parent,r.a.binding.battleId(),"replacement CONFIG");
            } else if(cut.equals("abort")) {
                r.action(child,r.a,ABORT);f.fixture.tick(2002);
            } else if(cut.equals("settle")) {
                r.h.co.campaignResultApplied(child);
                assertEquals(0,f.fixture.releases.get(),"foreign ticket released the target");
            } else {
                r.action(child,r.a,COMMIT);
                assertEquals(cut.equals("normal")?1:0,CoopTransferWrite52Test.forwards(r));
            }
            assertEquals(expected,other);
            if(!cut.equals("normal"))assertEquals(before,original);
            Global.setSector(sector);r.saved.put(KEY,original);
            if(Set.of("config","abort").contains(cut)){
                assertEquals(0,f.fixture.releases.get());
                f.fixture.tick(4000);
                assertEquals(1,f.fixture.releases.get());
                assertEquals(REVIEW,f.current().get("phase"));
                assertEquals(expected,other);
            }
            if(Set.of("commit","cold").contains(cut)){
                r.action(child,r.a,COMMIT);
                assertEquals(1,CoopTransferWrite52Test.forwards(r));
            }
            if(Set.of("normal","cold","commit","replay").contains(cut)){
                assertEquals(ENTERED,f.current().get("phase"));
                assertEquals(child,f.current().get("holder"));
                assertEquals(old.get("operation"),f.current().get("operation"));
            }
            if(cut.equals("settle")){
                r.h.co.campaignResultApplied(child);r.h.co.campaignResultApplied(child);
                assertEquals(1,f.fixture.releases.get());assertEquals(END,f.current().get("phase"));assertEquals(2,r.h.settled);
            }
        } finally {f.close();}
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void onlyTheBoundCampaignMayExcludeTheLiveHostTicket(boolean cold){
        try(var r=new Rig(3)) {
            var seats=Set.of(r.a.id(),r.b.id());String h=r.h.id();
            var parent=new CoopBattleTransition(r.h.session.sessionId(),"st1.p","p",h,seats,1);
            var closed=new CoopD11DFRoomLifecycleMatrixTest().copyClosed(r,parent,h,seats);
            var tx=new CoopHostedTransfer(r.h.session,closed,"child","npc",h,seats,"P1",1,60000);
            Map<String,Object> store=cold?new LinkedHashMap<>(r.saved):r.saved;
            if(cold)store.put(KEY,new LinkedHashMap<>(orders(r.saved)));
            assertEquals(cold,blockedExcept(store,"npc",tx));
            assertTrue(blocked(store,"npc"));assertFalse(blocked(store,"other"));
        }
    }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void renewedSupportSeatMustReattestItsNativeFrameBeforeAuthorityCanCommit(boolean pursuit)throws Exception{
        var f=new CoopPursuitOrdersTest();f.open();
        try{
            var r=f.r;
            if(!pursuit)r.h.co.campaignResultApplied(f.parent);
            String child=pursuit?f.prepare():r.invite("other");
            r.action(child,r.b,ACCEPT);r.action(child,r.a,START);r.action(child,r.b,SCENE_READY);
            var room=((Map<?,?>)get(r.h.co,"rooms")).get(child);
            var model=(CoopBattleTransition)get(room,"model");
            long progress=model.lastProgressAtMillis();
            assertEquals(CoopBattleTransition.Phase.SCENE_READY,model.phase());
            var old=r.b.session.peerSessionId();
            f.fixture.drop(r.b,true,2001);
            assertNotEquals(old,CoopMultiplayerLifecycle285Test.renew(r,r.b));
            f.fixture.tick(3001);
            assertEquals(progress,model.lastProgressAtMillis(),"renewing may not extend START");
            r.h.net.wire.clear();
            r.action(child,r.a,COMMIT);
            assertEquals(0,CoopTransferWrite52Test.forwards(r));
            assertEquals(Set.of(r.b.id()),model.waitingForScene());
            if(pursuit)assertEquals(PENDING,f.current().get("phase"));
            r.action(child,r.b,SCENE_READY);
            r.action(child,r.a,COMMIT);
            assertEquals(1,CoopTransferWrite52Test.forwards(r));
            assertEquals(CoopBattleTransition.Phase.ACTIVE,model.phase());
            if(pursuit)assertEquals(ENTERED,f.current().get("phase"));
        }finally{f.close();}
    }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void failedFinalWriteDoesNotReleaseTheTargetUntilReadback(boolean settle){
        var f=new CoopPursuitOrdersTest();f.open();
        try{
            String child=f.prepare();var r=f.r;
            if(settle){
                r.active(child);
                r.action(child,r.a,RETURN_BEGIN);r.loss(child);
                r.action(child,r.b,RETURN_READY);r.action(child,r.a,RETURN_COMMIT);
            }
            var prior=f.current();
            class Drop extends LinkedHashMap<String,String>{
                boolean reject=true;
                Drop(){super(orders(r.saved));}
                @Override public String put(String k,String v){return reject?get(k):super.put(k,v);}
            }
            var drop=new Drop();r.saved.put(KEY,drop);
            if(settle)r.h.co.campaignResultApplied(child);
            else {
                r.action(child,r.b,ACCEPT);r.action(child,r.a,START);r.deliver(r.h,r.b);
                r.action(child,r.a,ABORT);r.now.set(2002);r.h.co.tick(null);
                assertTrue(r.h.net.wire.stream().anyMatch(w->r.b.id().equals(w.to())
                        && "CANCEL_SCENE".equals(CoopMessages.payload(w.m()).optionalString("action",""))));
                r.deliver(r.h,r.b);
                r.b.co.cancelledSceneReturned(child);r.deliver(r.b,r.h);
                assertEquals("",r.h.co.saveProof(r.b.id(),"before-readback"));
            }
            assertEquals(prior,f.current());assertEquals(0,f.fixture.releases.get());
            assertTrue(blocked(r.saved,"npc"));
            drop.reject=false;
            f.fixture.tick(3003);
            assertEquals(settle?END:REVIEW,f.current().get("phase"));
            assertEquals(1,f.fixture.releases.get());assertEquals(settle?2:1,r.h.settled);
            if(!settle)assertEquals(128,r.h.co.saveProof(r.b.id(),"after-readback").length());
        }finally{f.close();}
    }

    @ParameterizedTest @ValueSource(strings={"edge","rotated","pursuit"})
    void staleReadyCannotWinImmediatelyBeforeTheLeasePoll(String cut)throws Exception {
        var f=new CoopPursuitOrdersTest();f.open();
        try {
            var r=f.r;
            if(!cut.equals("pursuit"))r.h.co.campaignResultApplied(f.parent);
            String child=cut.equals("pursuit")?f.prepare():r.invite("other");
            r.action(child,r.b,ACCEPT);r.action(child,r.a,START);r.action(child,r.b,SCENE_READY);
            r.h.net.wire.clear();
            if(cut.equals("edge"))r.h.co.observeDrop(f.sid,r.b.id(),r.b.session.peerSessionId(),6000);
            else CoopMultiplayerLifecycle285Test.renew(r,r.b);
            r.action(child,r.a,COMMIT);
            assertEquals(0,CoopTransferWrite52Test.forwards(r));
            if(cut.equals("pursuit"))assertEquals(PENDING,f.current().get("phase"));
        } finally {f.close();}
    }
}
