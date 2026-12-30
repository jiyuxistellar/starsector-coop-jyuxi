package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopBattleTransition.Action.*;
import static coop.combat.CoopPursuitOrders.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static org.junit.jupiter.api.Assertions.*;

class CoopCompetingRoutesTest {
    final CoopD11DFRoomLifecycleMatrixTest setup=new CoopD11DFRoomLifecycleMatrixTest();
    @BeforeEach void before(){setup.setup();}
    @AfterEach void after(){setup.reset();}

    @ParameterizedTest @CsvSource({"true,true","true,false","false,true","false,false"})
    void crossingAdmissions(boolean hFirst,boolean same) throws Exception {
        try (var r=new Rig(3)) {
            r.h.session.recordSeedLock(123,"seed","fp");
            var v=setup.ordinary(r.h,r,same?"npc":"east");
            Global.setSector(v.sector);
            var hook=new End(){
                @Override public boolean conflictsWithHost(String target,Set<String> players){
                    return v.bridge.hostedClaim(target,players);
                }
            };
            r.h.co=new CoopDelegatedBattleCoordinator(r.h.net,r.h.session,r.now::get,hook);
            set(v.bridge,"delegated",r.h.co);
            String winner;
            if (hFirst) {
                v.wrapper.optionSelected("交战",OptionId.ENGAGE);
                var t=(CoopBattleTransition)get(v.bridge,"sharedBattleTransition");
                assertEquals(CoopBattleTransition.Phase.OFFERED,t.phase());
                if (same) {
                    assertFalse(r.h.co.offer("npc",r.a.id(),11,"enemy","Corvus"));
                    assertFalse(r.h.co.cancelInvitationRequest(r.a.id(),"npc",11));
                } else {
                    assertTrue(r.h.co.offer("npc",r.a.id(),11,"enemy","Corvus"));
                    assertTrue(r.h.co.cancelInvitationRequest(r.a.id(),"npc",11));
                    assertFalse(r.h.co.cancelInvitationRequest(r.a.id(),"npc",11));
                }
                var guests=t.participantPlayerIds();
                for(String g:guests)assertTrue(t.apply(ACCEPT,g,"",1));
                assertTrue(t.apply(START,r.h.id(),"",1));
                v.wrapper.advance(.016f);
                for(String g:guests)assertTrue(t.apply(SCENE_READY,g,"",1));
                assertTrue((boolean)call(v.bridge,"applyTransitionAction",new Class<?>[]{
                        CoopBattleTransition.Action.class,String.class,String.class,long.class,String.class},
                        COMMIT,r.h.id(),"",1L,"cross-entry"));
                assertEquals(CoopBattleTransition.Phase.ACTIVE,t.phase());
                assertFalse(r.h.co.offer("npc",r.b.id(),12,"enemy","Corvus"));
                winner=t.battleId();
            } else {
                winner=r.invite("npc");
                assertEquals(same,v.bridge.shouldBlockStaleGuestEngage(v.dialog,OptionId.ENGAGE));
                v.wrapper.optionSelected("交战",OptionId.ENGAGE);
                assertNull(get(v.bridge,"sharedBattleTransition"));
                if(same)assertEquals(0,v.calls.getAsInt());
                r.active(winner);
                assertFalse(r.h.co.cancelInvitationRequest(r.a.id(),"npc",1));
                assertEquals("ACTIVE",((Map<?,?>)r.saved.get("coop.delegatedBattleJournal.v1")).get(winner+":phase"));
                assertTrue(r.h.co.engaged(r.a.id()));assertTrue(r.h.co.engaged(r.b.id()));
            }
            System.out.println("R08_CROSS hostFirst="+hFirst+" same="+same+" winner="+winner+" retained=true");
        }
    }

    @ParameterizedTest @ValueSource(strings={"free","paid","after-debit-throw","unknown","missing","reentrant"})
    void originalPursuitCallbackOnlyOnce(String mode) {
        try (var r=new Rig(3)) {
            String h=r.h.id(),sid=r.h.session.sessionId();
            var players=Set.of(r.a.id(),r.b.id());
            var t=new CoopBattleTransition(sid,"st1.parent","parent",h,players,1);
            t=setup.copyClosed(r,t,h,players);
            var tx=new CoopHostedTransfer(r.h.session,t,"child","npc",r.a.id(),players,"v",1,60000);
            var credits=new AtomicInteger(1000);var calls=new AtomicInteger();
            java.util.function.Supplier<Map<String,String>> wallet=()->{
                if (mode.equals("missing") || mode.equals("unknown") && calls.get()>0) return null;
                return Map.of("credits",Integer.toString(credits.get()),"supplies","10","storyPoints","4");
            };
            Runnable callback=()->{
                assertEquals(1,calls.incrementAndGet());
                assertFalse(ready(r.saved,sid,"parent","npc","child",r.a.id(),Set.of(r.a.id()),2));
                if (mode.equals("reentrant"))
                    assertFalse(dispatch(r.saved,tx,h,2,wallet,()->fail("reentrant callback")));
                if (mode.equals("paid") || mode.equals("after-debit-throw")) credits.addAndGet(-125);
                if (mode.equals("after-debit-throw")) throw new IllegalStateException("after native debit");
            };
            boolean pass=mode.equals("free") || mode.equals("reentrant");
            if (mode.equals("after-debit-throw")) assertThrows(IllegalStateException.class,
                    ()->dispatch(r.saved,tx,h,2,wallet,callback));
            else assertEquals(pass,dispatch(r.saved,tx,h,2,wallet,callback));
            assertFalse(dispatch(r.saved,tx,h,3,wallet,callback));
            var row=read(r.saved,"npc","parent");
            assertEquals(pass?PENDING:REVIEW,row.get("phase"));
            if (credits.get()==875) {
                assertEquals("875",((Map<?,?>)row.get("nativeAfter")).get("credits"));
                assertEquals("1000",((Map<?,?>)row.get("nativeBefore")).get("credits"));
                assertEquals(row.get("operation"),((Map<?,?>)row.get("fees")).get("reference"));
            }
            if (!pass) {
                // A pre-existing victory is not a receipt for the NEXT round's native fee.
                coop.career.CoopEncounterRounds.seal(r.saved,"parent","",h,h,Set.of(h,r.a.id(),r.b.id()),Set.of("npc"));
                assertNotNull(coop.career.CoopEncounterRounds.confirmDefeat(r.saved,"parent",h,"npc",10));
                assertNotNull(coop.career.CoopEncounterRounds.settleDefeatReturn(r.saved,"parent",h,"npc"));
                var next=new CoopBattleTransition(sid,"st1.child","child",h,players,1);
                assertTrue(next.apply(OFFER,h,"",1));
                assertFalse(tx.apply(r.h.session,r.h.net::isPeerConnected,next,ABORT,r.a.id(),"",6));
                assertTrue(tx.apply(r.h.session,r.h.net::isPeerConnected,next,ABORT,h,"",6));
                assertFalse(tx.apply(r.h.session,r.h.net::isPeerConnected,next,ABORT,h,"",6));
                assertEquals(CoopBattleTransition.Phase.ABORTED,next.phase());
                assertEquals(row,read(r.saved,"npc","parent"));
                var xml=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
                for(int i=0;i<2;i++) {
                    r.saved.put(KEY,xml.fromXML(xml.toXML(orders(r.saved))));
                    loaded(Global.getSector());
                    assertEquals(row,read(r.saved,"npc","parent"));
                    assertFalse(dispatch(r.saved,tx,h,4,wallet,callback));
                }
            }
            assertEquals(mode.equals("missing")?0:1,calls.get());
            assertEquals(mode.equals("paid")||mode.equals("after-debit-throw")?875:1000,credits.get());
            System.out.println("R02_NATIVE fixture="+mode+" calls="+calls.get()+" balance="+credits.get()+" phase="+row.get("phase"));
        }
    }

    static Map<String,String> wallet(int story) {
        return Map.of("credits","920","supplies","17","storyPoints",Integer.toString(story));
    }
    @ParameterizedTest @ValueSource(strings={"debited","lostAfterDebit","noDebit","changedOther","extraDebit","mismatched","throwOnEntry","afterCommit"})
    void forceOriginalHasIndependentProof(String mode) {
        try (var r=new Rig(3)) {
            String h=r.h.id(),sid=r.h.session.sessionId();var participants=Set.of(r.a.id(),r.b.id());
            var parent=setup.copyClosed(r,new CoopBattleTransition(sid,"st1.parent","parent",h,participants,1),h,participants);
            var tx=new CoopHostedTransfer(r.h.session,parent,"child","npc",h,participants,"RC8_FORCE|parent",1,60000);
            assertTrue(beforeForce(r.saved,tx,r.a.id(),2,wallet(4)).isEmpty());
            String op=beforeForce(r.saved,tx,h,2,wallet(4));
            assertFalse(op.isEmpty());assertTrue(beforeForce(r.saved,tx,h,2,wallet(4)).isEmpty());
            assertFalse(ready(r.saved,sid,"parent","npc","child",h,Set.of(h),3));
            var after=switch (mode) {
                case "changedOther"->Map.of("credits","360","supplies","17","storyPoints","3");
                case "extraDebit"->wallet(2);
                case "noDebit"->wallet(4);
                default->wallet(3);
            };
            boolean ok=Set.of("debited","throwOnEntry","afterCommit").contains(mode);
            if (!mode.equals("lostAfterDebit")) {
                assertEquals(ok,afterForce(r.saved,tx,h,mode.equals("mismatched")?"different":op,after));
                assertFalse(afterForce(r.saved,tx,r.b.id(),op,after));
                if (!mode.equals("mismatched")) assertFalse(afterForce(r.saved,tx,h,op,after));
            }
            var calls=new AtomicInteger();
            if (ok) {
                assertThrows(IllegalStateException.class,()->enter(r.saved,sid,"parent","npc","child",h,Set.of(h),3));
                assertFalse(dispatch(r.saved,tx,r.b.id(),4,()->after,()->fail("wrong player")));
                if (mode.equals("throwOnEntry")) {
                    assertThrows(IllegalStateException.class,()->dispatch(r.saved,tx,h,4,()->after,()->{
                        calls.incrementAndGet();throw new IllegalStateException("entry status unknown");
                    }));
                } else {
                    assertTrue(dispatch(r.saved,tx,h,4,()->after,calls::incrementAndGet));
                    if (mode.equals("afterCommit")) {
                        enter(r.saved,sid,"parent","npc","child",h,Set.of(h,r.a.id(),r.b.id()),5);
                        tx.cancel(sid,"child","obsolete");
                        assertEquals(ENTERED,read(r.saved,"npc","parent").get("phase"));
                    }
                }
            }
            assertFalse(dispatch(r.saved,tx,h,6,()->after,()->fail("duplicate")));
            var xs=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
            for (int i=0;i<2;i++) {
                r.saved.put(KEY,xs.fromXML(xs.toXML(orders(r.saved))));loaded(Global.getSector());
                var row=read(r.saved,"npc","parent");
                assertEquals(op,row.get("operation"));assertEquals("FORCE_ENGAGE",row.get("choice"));
                assertEquals(REVIEW,row.get("phase"));assertEquals(ok,confirmedForce(row));
                assertEquals(op,((Map<?,?>)row.get("fees")).get("reference"));
                assertFalse(dispatch(r.saved,tx,h,8,()->after,()->fail("cold retry")));
            }
            assertEquals(ok?1:0,calls.get());
            System.out.println("R02_FORCE controlled="+mode+" confirmed="+ok+" nativeEntryCalls="+calls+" cold=2");
        }
    }

    @ParameterizedTest @ValueSource(strings={"guest","host","changed","expiry","decline","cancel"})
    void twoIndependentVotes(String cut)throws Exception {
        try(var r=new Rig(3)){
            r.h.session.recordSeedLock(123,"seed","fp");
            var v=setup.ordinary(r.h,r,"east");
            Global.setSector(v.sector);
            var held=new HashSet<String>();
            var valid=new AtomicBoolean(true);
            var hook=new End(){
                public boolean conflictsWithHost(String target,Set<String> ids){return v.bridge.hostedClaim(target,ids);}
                public boolean provisionalHostSeat(String id){return v.bridge.provisionalOfferSeat(id);}
                public boolean hostPreparing(String id){return v.bridge.hostPreparingSeat(id);}
                public boolean holdTarget(String encounter,String target){return held.add(encounter);}
                public boolean validInitialTarget(String encounter,String target){return held.contains(encounter)&&valid.get();}
                public void releaseTargets(String encounter){held.remove(encounter);}
                public void roundCommitted(CoopDelegatedBattleCoordinator.Binding b,String parent,Set<String> ids,Set<String> wings){
                    v.bridge.retireCompetingOffer(ids);
                }
            };
            r.h.co=new CoopDelegatedBattleCoordinator(r.h.net,r.h.session,r.now::get,hook);
            set(v.bridge,"delegated",r.h.co);
            v.wrapper.optionSelected("Engage",OptionId.ENGAGE);
            var host=(CoopBattleTransition)get(v.bridge,"sharedBattleTransition");
            assertEquals(CoopBattleTransition.Phase.OFFERED,host.phase());
            assertFalse(r.h.co.offer("east",r.a.id(),30,"enemy","Corvus"));
            assertTrue(r.h.co.offer("npc",r.a.id(),31,"enemy","Corvus"));
            r.deliver(r.h,r.a);r.deliver(r.h,r.b);
            var guest=r.invited(r.b);
            assertEquals(Set.of(guest),held);
            assertEquals(Set.of(r.a.id(),r.b.id()),host.participantPlayerIds());
            assertTrue(host.apply(ACCEPT,r.b.id(),"",1));
            if(cut.equals("host"))assertTrue(host.apply(ACCEPT,r.a.id(),"",1));
            r.b.co.decide(guest,!cut.equals("decline"));
            var vote=r.b.net.wire.get(0).m();
            if(cut.equals("expiry"))r.now.set(45001);
            if(cut.equals("changed"))valid.set(false);
            if(cut.equals("cancel"))assertTrue(r.h.co.cancelInvitationRequest(r.a.id(),"npc",31));
            r.deliver(r.b,r.h);
            if(cut.equals("guest")){
                r.deliver(r.h,r.a);r.deliver(r.h,r.b);
                assertEquals(Set.of(r.a.id(),r.b.id()),r.a.binding.players());
                r.active(guest);
                assertEquals(CoopBattleTransition.Phase.ABORTED,host.phase());
                assertEquals(0,v.calls.getAsInt());
                assertEquals(Set.of(guest),held);
                assertFalse(r.h.co.cancelInvitationRequest(r.a.id(),"npc",31));
                assertEquals("ACTIVE",((Map<?,?>)r.saved.get("coop.delegatedBattleJournal.v1")).get(guest+":phase"));
            } else {
                assertNull(hook.rewardPlayers);
                if(cut.equals("host")){
                    assertEquals(Set.of(guest),held);
                    assertTrue(host.apply(START,r.h.id(),"",1));
                    v.wrapper.advance(.01f);
                    for(String id:host.participantPlayerIds())assertTrue(host.apply(SCENE_READY,id,"",1));
                    assertTrue((boolean)call(v.bridge,"applyTransitionAction",new Class<?>[]{
                            CoopBattleTransition.Action.class,String.class,String.class,long.class,String.class},
                            COMMIT,r.h.id(),"",1L,"competing"));
                    assertEquals(host.participantPlayerIds(),host.committedParticipantPlayerIds());
                }
                assertTrue(held.isEmpty());
                assertFalse(r.h.co.cancelInvitationRequest(r.a.id(),"npc",31));
                assertEquals(cut.equals("host")?CoopBattleTransition.Phase.ACTIVE:CoopBattleTransition.Phase.OFFERED,host.phase());
            }
            var phase=host.phase();
            r.h.co.handle(vote);r.h.co.handle(vote);
            assertEquals(phase,host.phase());
            assertEquals(cut.equals("guest")?Set.of(guest):Set.of(),held);
            assertEquals(0,hook.solo);assertEquals(0,hook.settled);
        }
    }
}
