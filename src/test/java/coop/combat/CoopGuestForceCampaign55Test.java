package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.net.CoopMessages;
import coop.save.CoopGuestFleetImage.ForceImage;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopBattleTransition.Action.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopGuestForceCampaign55Test {
    private static final String KEY="coop.career.guestForceReceipts.v1";
    private static void use(Map<String,Object> data) {
        Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?data:null));
    }
    private static void copy(Map<String,Object> data,Map<String,Object> cold) {
        if(data.containsKey(KEY)) cold.put(KEY,new LinkedHashMap<>((Map<?,?>)data.get(KEY)));
        assertEquals(data.get(KEY),cold.get(KEY));
        use(cold);
    }
    @ParameterizedTest @ValueSource(strings={"before","capture","after","postCapture","dispatch","action","wallet","attach","facade"})
    void guestAuthorityDoesNotChargeOrSendAReceiptFromAnotherCampaign(String cut)throws Exception {
        var settings=new CoopD11CSStationInitialTest();
        settings.setup();
        try(var r=new Rig(3)){
            var id=r.invite();r.active(id);
            var bridge=bridge(r.a,r.now);
            var previous=(CoopBattleTransition)get(bridge,"sharedBattleTransition");
            previous.apply(RETURN_BEGIN,r.a.id(),"WIN",2);
            previous.apply(RETURN_READY,r.b.id(),"",3);
            previous.apply(RETURN_COMMIT,r.a.id(),"",4);
            r.a.co.localClosed();
            var ui=new CoopD11DFNativePursuitTest.UI(r,false,true);
            ((Deque<BattleAPI>)get(bridge,"sharedCampaignBattles")).add(ui.battle);
            ((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add("npc");
            set(bridge,"localBattleId",id);set(bridge,"localBattleActive",false);
            ((CoopReturnedGuestPursuit)get(bridge,"guestPursuit")).won(id,ui.dialog,ui.battle);
            var cold=new HashMap<String,Object>();
            var calls=new AtomicInteger();
            bridge.setForceCapture(tag->{
                calls.incrementAndGet();
                boolean first="BEFORE".equals(tag.get("forceStage"));
                if(cut.equals(first?"capture":"postCapture"))copy(r.saved,cold);
                return first?new ForceImage("r","p",3,"Cargo","pre"):new ForceImage("u","r",2,"Cargo","post");
            });
            var op=assertInstanceOf(CoopGuestForce.class,bridge.observeForceChoice(ui.dialog));
            assertTrue(op.allowed());
            if(cut.equals("before"))copy(r.saved,cold);
            var order=op.before();
            if(Set.of("before","capture").contains(cut)){
                assertEquals("",order);assertFalse(CoopGuestForce.exists(r.saved,id));assertTrue(cold.isEmpty());
                assertEquals(cut.equals("before")?0:1,calls.get());return;
            }
            assertFalse(order.isBlank());
            var first=CoopGuestForce.read(r.saved,id);
            if(cut.equals("after"))copy(r.saved,cold);
            op.after(order);
            if(Set.of("after","postCapture").contains(cut)){
                assertEquals(first,CoopGuestForce.read(r.saved,id));assertEquals(first,CoopGuestForce.read(cold,id));
                assertEquals("",op.confirmed());assertEquals(cut.equals("after")?1:2,calls.get());return;
            }
            assertEquals(order,op.confirmed());
            var paid=CoopGuestForce.read(r.saved,id);
            if(cut.equals("dispatch"))copy(r.saved,cold);
            if(cut.equals("facade"))use(r.saved);
            var wallet=Map.of("storyPoints","2","credits","99","supplies","0");
            var nativeCalls=new AtomicInteger();
            boolean sent=op.dispatch("child",wallet,()->{
                if(cut.equals("wallet"))copy(r.saved,cold);
                return wallet;
            },()->{
                nativeCalls.incrementAndGet();
                if(cut.equals("action"))copy(r.saved,cold);
            });
            assertEquals(Set.of("facade","attach").contains(cut),sent);
            assertEquals(cut.equals("dispatch")?0:1,nativeCalls.get());
            if(cut.equals("dispatch")){
                assertEquals(paid,CoopGuestForce.read(r.saved,id));assertEquals(paid,CoopGuestForce.read(cold,id));return;
            }
            if(cut.equals("attach"))copy(r.saved,cold);
            var bare=CoopMessages.battleTransition(op.scope.session(),20,9,"st1.child","child",
                    CoopMessages.BattleTransitionAction.COMMIT,"","enemy","Corvus","npc").withSenderId(r.a.id());
            var attached=op.attach(bare,id,"npc",r.a.id(),r.a.session.peerSessionId());
            assertEquals(cut.equals("facade"),attached!=bare);
            if(!sent) {
                assertEquals("CALLING",CoopGuestForce.read(cold,id).get("state"));
                assertNotEquals("DISPATCHED",CoopGuestForce.read(r.saved,id).get("state"));
            }
            use(r.saved);
            assertFalse(op.dispatch("child",wallet,()->wallet,()->fail("replayed callback")));
            assertEquals(2,calls.get());
        } finally {settings.reset();}
    }
}
