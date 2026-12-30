package coop.combat;

import com.fs.starfarer.api.Global;
import coop.compat.CoopForceSourceTest;
import coop.compat.CoopStoryConfirmation;
import coop.rewards.PaidAbort54;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopBattleTransition.Action.*;
import static coop.combat.CoopPursuitOrders.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopPaidAbort54Test {
    private static final String target="b290";
    private static void win(CoopBattleTransition t,String h,Set<String> seats,long now){
        assertTrue(t.apply(RETURN_BEGIN,h,"WIN",now));
        for(var guest:seats)assertTrue(t.apply(RETURN_READY,guest,"",now));
        assertTrue(t.apply(RETURN_COMMIT,h,"",now));
    }
    private static CoopBattleTransition prepare(PaidAbort54 p,CoopHostedTransfer tx,Set<String> seats,long now){
        var s=p.session();String h=s.localPlayerId();
        var t=new CoopBattleTransition(s.sessionId(),"st1."+tx.child,tx.child,h,seats,now);
        assertTrue(tx.apply(s,seats::contains,t,OFFER,h,"",now));
        for(var g:seats)assertTrue(tx.apply(s,seats::contains,t,ACCEPT,g,"",now));
        assertTrue(tx.apply(s,seats::contains,t,START,h,"",now));
        assertFalse(tx.apply(s,seats::contains,t,COMMIT,p.b(),"",now));
        assertTrue(tx.apply(s,seats::contains,t,SCENE_READY,p.b(),"",now));
        assertFalse(tx.apply(s,seats::contains,t,COMMIT,h,"",now));
        return t;
    }
    private static void pay(PaidAbort54 p,CoopHostedTransfer tx)throws Exception{
        var owner=tx.owner;
        var before=p.wallet(owner);
        assertEquals("",beforeForce(p.store(),tx,p.b(),8,p.wallet(p.b())));
        CoopForceSourceTest.debit(p.points(owner),new CoopStoryConfirmation.Observer(){
            public boolean allowed(){return tx.sameOrder(read(p.store(),target,tx.parent));}
            public String before(){return beforeForce(p.store(),tx,owner,8,p.wallet(owner));}
            public void after(String id){
                assertEquals(tx.operation,id);
                assertTrue(afterForce(p.store(),tx,owner,id,p.wallet(owner)));
            }
        });
        var after=p.wallet(owner);
        assertEquals("20",before.get("storyPoints"));assertEquals("19",after.get("storyPoints"));
        assertTrue(dispatch(p.store(),tx,owner,8,()->p.wallet(owner),()->{}));
        assertFalse(dispatch(p.store(),tx,owner,8,()->p.wallet(owner),()->fail("second dispatch")));
        assertFalse(afterForce(p.store(),tx,owner,tx.operation,after));
        var paid=read(p.store(),target,tx.parent);
        assertEquals(before,paid.get("storyBefore"));assertEquals(after,paid.get("storyAfter"));
        assertTrue(confirmedForce(paid));
        assertEquals("CONFIRMED_PAID",paid.get("nativeDispatch"));
    }
    private static CoopBattleTransition original(PaidAbort54 p,String id,Set<String> seats,boolean rewards){
        var s=p.session();
        String h=s.localPlayerId();
        for(var g:seats)s.peerRegistry().recordSeedLock(g,123,"seed","fp");
        var t=new CoopBattleTransition(s.sessionId(),"st1."+id,id,h,seats,1);
        assertTrue(t.apply(OFFER,h,"",1));
        for(var g:seats)assertTrue(t.apply(ACCEPT,g,"",1));
        assertTrue(t.apply(START,h,"",1));
        for(var g:seats)assertTrue(t.apply(SCENE_READY,g,"",1));
        assertTrue(t.apply(COMMIT,h,"",1));
        if(rewards)p.victory(id,false,true);
        win(t,h,seats,7);
        return t;
    }
    @ParameterizedTest
    @ValueSource(strings={"before","after","dispatch","proof","commit","cancel","duringDispatch","duringCommit","duringWallet"})
    void oldLiveTransferCannotOperateOnAColdCopyOfTheSameReceipt(String cut){
        try(var p=new PaidAbort54()){
            var s=p.session();
            String sid=s.sessionId(),h=s.localPlayerId();
            var seats=Set.of(p.a(),p.b());
            var start=original(p,"initial",seats,false);
            var tx=new CoopHostedTransfer(s,start,"next",target,h,seats,"RC8_FORCE",8,60000);
            if(cut.equals("after"))assertEquals(tx.operation,beforeForce(p.store(),tx,h,8,p.wallet(h)));
            var next=Set.of("commit","duringCommit").contains(cut)?prepare(p,tx,seats,9):null;
            if(next!=null)assertTrue(tx.apply(s,seats::contains,next,SCENE_READY,p.a(),"",9));
            var prior=read(p.store(),target,tx.parent);
            var copy=new LinkedHashMap<>(p.store());
            copy.put(KEY,new LinkedHashMap<>(orders(p.store())));
            var proof=Map.<String,Object>of("round",tx.parent,"session",sid,"earned",List.of(h,p.a(),p.b()));
            if(cut.equals("duringDispatch")||cut.equals("duringWallet")){
                assertFalse(dispatch(p.store(),tx,h,9,()->{
                    if(cut.equals("duringWallet") && read(p.store(),target,tx.parent).containsKey("nativeDispatch"))
                        Global.setSector(p.view(copy));
                    return p.wallet(h);
                },()->{if(cut.equals("duringDispatch"))Global.setSector(p.view(copy));}));
                var interrupted=read(p.store(),target,tx.parent);
                assertEquals("REVIEW",interrupted.get("nativeDispatch"));
                assertFalse(interrupted.containsKey("nativeAfter"));
                p.useHost();
                assertTrue(tx.finishRevocation());
                assertEquals(REVIEW,read(p.store(),target,tx.parent).get("phase"));
                assertTrue(blocked(p.store(),target));
                assertEquals(prior,read(copy,target,tx.parent));
                return;
            }
            if(!cut.equals("duringCommit"))Global.setSector(p.view(copy));
            switch(cut){
                case "duringCommit" -> {
                    assertFalse(tx.apply(s,id->{Global.setSector(p.view(copy));return seats.contains(id);},next,COMMIT,h,"",10));
                    assertTrue(next.committedParticipantPlayerIds().isEmpty());
                }
                case "before" -> assertEquals("",beforeForce(copy,tx,h,9,p.wallet(h)));
                case "after" -> {
                    var wallet=new LinkedHashMap<>(p.wallet(h));wallet.put("storyPoints","19");
                    assertFalse(afterForce(copy,tx,h,tx.operation,wallet));
                }
                case "dispatch" -> assertFalse(dispatch(copy,tx,h,9,()->p.wallet(h),()->fail("stale dispatch")));
                case "proof" -> assertThrows(IllegalStateException.class,()->rememberParent(copy,tx,proof));
                case "commit" -> assertFalse(tx.apply(s,seats::contains,next,COMMIT,h,"",10));
                case "cancel" -> tx.cancel(sid,tx.child,"wrong campaign");
                default -> fail(cut);
            }
            assertEquals(prior,read(copy,target,tx.parent));
            assertEquals(prior,read(p.store(),target,tx.parent));
            p.useHost();
            assertTrue(tx.finishRevocation());
            assertEquals(REVIEW,read(p.store(),target,tx.parent).get("phase"));
            assertEquals(prior,read(copy,target,tx.parent));
        }
    }
    @ParameterizedTest
    @CsvSource({"false,abort","false,droppedA","true,abort","true,facade","true,copy","true,write","true,afterWrite","true,review"})
    void parentAssetsSurviveOnlyTheExactFailedHandoff(boolean extend,String cut)throws Exception{
        try(var p=new PaidAbort54()){
            var s=p.session();
            String sid=s.sessionId(),h=s.localPlayerId(),a=p.a(),b=p.b(),owner=extend||cut.equals("droppedA")?a:h;
            var seats=Set.of(a,b);
            String original=CoopBattleIdentity.createId(sid,h,76),one=CoopBattleIdentity.createId(sid,h,77);
            var start=original(p,original,seats,true);
            var first=new CoopHostedTransfer(s,start,one,target,owner,seats,"RC8_FORCE",8,60000);
            first.stageParent(p.service(),p.battle());
            pay(p,first);
            var child=prepare(p,first,seats,9);
            var stored=read(p.store(),target,original);
            assertEquals(p.service().parentReturnProof(p.battle(),sid,original),stored.get("parentProof"));
            assertTrue(blocked(p.store(),target));
            p.check(owner,false);
            var tx=first;
            if(extend){
                assertTrue(first.apply(s,seats::contains,child,SCENE_READY,a,"",10));
                assertTrue(first.apply(s,seats::contains,child,COMMIT,h,"",10));
                p.victory(one,true,false);
                win(child,h,seats,10);
                assertFalse(canExtendHosted(p.store(),sid,one,b,target));
                assertTrue(canExtendHosted(p.store(),sid,one,a,target));
                var next=CoopBattleIdentity.createId(sid,h,78);
                var active=child;
                assertThrows(IllegalStateException.class,()->new CoopHostedTransfer(s,active,next,target,b,seats,"P2",11,60000));
                tx=new CoopHostedTransfer(s,child,next,target,a,seats,"P2",11,60000);
                tx.stageParent(p.service(),p.battle());
                assertTrue(dispatch(p.store(),tx,h,11,()->p.wallet(h),()->{}));
                assertEquals("CONFIRMED_FREE",read(p.store(),target,one).get("nativeDispatch"));
                child=prepare(p,tx,seats,12);
                var prior=read(p.store(),target,original);
                assertEquals("CONTINUED",prior.get("resolution"));
                for(var key:List.of("operation","fees","storyBefore","storyAfter","parentProof"))assertEquals(stored.get(key),prior.get(key));
                assertEquals(tx.operation,read(p.store(),target,one).get("operation"));
                assertNotEquals(first.operation,tx.operation);
            }
            if(owner.equals(a)){
                var lease=s.peerRegistry().find(a).orElseThrow().peerSessionId();
                tx.drop(sid,a,lease,60012);
                assertFalse(tx.apply(s,b::equals,child,COMMIT,h,"",13));
                assertEquals(CoopHostedTransfer.Status.EXPIRED,tx.status(s,b::equals,60012));
            }
            assertEquals(0,p.repairs());
            abort(p,tx,child,cut);
            assertEquals(CoopBattleTransition.Phase.ABORTED,child.phase());
            assertTrue(child.committedParticipantPlayerIds().isEmpty());
            var after=read(p.store(),target,tx.parent);
            assertEquals(REVIEW,after.get("phase"));
            assertEquals(List.of(),after.get("occupied"));
            assertEquals(tx.operation,after.get("operation"));
            assertEquals(p.service().parentReturnProof(p.battle(),sid,tx.parent),after.get("parentProof"));
            assertTrue(blocked(p.store(),target));assertFalse(blocked(p.store(),"other"));
            assertEquals(1,p.repairs());
            tx.cancel(sid,tx.child,"old");first.cancel(sid,one,"old");
            p.claimRepairs(tx.parent);
            p.check(owner,true);
            p.restoreAndReplay(owner);
            assertEquals(after,read(p.store(),target,tx.parent));
            assertTrue(blocked(p.store(),target));
            assertFalse(canExtendHosted(p.store(),sid,tx.parent,b,target));
            assertEquals("",beforeForce(p.store(),first,owner,60013,p.wallet(owner)));
            assertEquals(first.operation,read(p.store(),target,original).get("operation"));
            assertTrue(confirmedForce(read(p.store(),target,original)));
            System.out.println("14-53/N20 b290 fee="+first.operation+" revoked="+tx.operation+
                    " cut="+cut+" payer="+(owner.equals(a)?"A":"H")+" SP=20->19 creditsA=3103 fuelA=58 xp=701x3 shipA=1 repairs=3 child=0");
        }
    }
    @SuppressWarnings("unchecked")
    private static void abort(PaidAbort54 p,CoopHostedTransfer tx,CoopBattleTransition t,String cut){
        var s=p.session();
        if("copy".equals(cut)){
            var copy=new LinkedHashMap<>(p.store());
            copy.put(KEY,new LinkedHashMap<>(orders(p.store())));
            var prior=read(copy,target,tx.parent);
            Global.setSector(p.view(copy));
            assertFalse(tx.ownsCampaign(Global.getSector()));
            assertFalse(tx.finishRevocation());
            tx.cancel(tx.session,tx.child,"wrong campaign");
            assertEquals(prior,read(copy,target,tx.parent));
            assertEquals(prior,read(p.store(),target,tx.parent));
            p.useHost();
        }
        if("facade".equals(cut))Global.setSector(p.view(p.store()));
        Runnable abort=()->assertTrue(tx.apply(s,p.b()::equals,t,ABORT,s.localPlayerId(),"OWNER_EXPIRED",60012));
        if(Set.of("write","afterWrite","review").contains(cut)){
            String key="review".equals(cut)?KEY:"coop.sharedRewardPools.v1";
            var prior=(Map<String,String>)p.store().get(key);
            var fault=new LinkedHashMap<String,String>(prior){
                boolean armed=true;
                @Override public String put(String k,String v){
                    if(!armed)return super.put(k,v);
                    armed=false;
                    if(!cut.equals("write"))super.put(k,v);
                    throw new IllegalStateException("injected fault "+cut);
                }
            };
            p.store().put(key,fault);
            var failure=assertThrows(IllegalStateException.class,abort::run);
            assertTrue((failure.getCause()==null?failure:failure.getCause()).getMessage().contains("injected fault"),failure.toString());
            assertEquals(cut.equals("write")?0:1,p.repairs());
            p.store().put(key,new LinkedHashMap<>(fault));
            assertTrue(tx.finishRevocation("OWNER_EXPIRED"));
        }else abort.run();
        p.useHost();
    }
}
