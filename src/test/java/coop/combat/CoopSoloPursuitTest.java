package coop.combat;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import coop.save.CoopGuestFleetImage.ForceImage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class CoopSoloPursuitTest {
    final CoopSoloPursuit host=new CoopSoloPursuit();
    final String session="room",owner="A",lease="lease-A",permit="original",target="80cc";
    final String parent=CoopBattleIdentity.createId(session,owner,578), child=CoopBattleIdentity.createId(session,owner,1552);
    final CoopGuestForce.Scope scope=new CoopGuestForce.Scope(session,parent,owner,lease,target,permit);
    final Map<String,Object> room=new LinkedHashMap<>(),local=new LinkedHashMap<>();
    @ParameterizedTest @ValueSource(strings={"normal","lease","wrongTarget","zero","late","changedActor","lostAfter","lostAfterRejoin"})
    void paidSoloUsesOriginalParentAndOneChildOnly(String mode) throws Exception {
        assertFalse(host.begin(scope,false,1,room));
        assertTrue(host.begin(scope,true,2,room));
        host.end(owner,parent,"WIN",mode.equals("zero")?"":"74ea",100);
        var points=new AtomicInteger(20);
        var fixture=new coop.career.ForceArchiveFixture(owner,points);
        var images=new ArrayList<ForceImage>();
        var charge=new CoopGuestForce(local,scope,()->true,tag->{
            var frame=mode.startsWith("lostAfter")?fixture.transientRoster(session,10+images.size()):fixture.frame(session,10+images.size());images.add(frame);return frame;
        });
        coop.compat.CoopForceSourceTest.debit(points,charge);
        assertEquals(19,points.get());assertFalse(charge.allowed());assertEquals("",charge.before());
        var operation=charge.confirmed();
        var before=images.get(0);var after=images.get(1);
        assertFalse(operation.isBlank());
        assertNull(host.frame(room,"B","lease-B",session,parent,scope.binding(),operation,"AFTER",child,after,8,120,true));
        assertNull(host.frame(room,owner,lease,session,parent,scope.binding(),operation,"BEFORE",child,before,10,121,true));
        assertFalse(host.begin(new CoopGuestForce.Scope(session,child,owner,lease,target,permit),true,122,room));
        boolean lost=mode.startsWith("lostAfter");
        String payLease=mode.equals("lostAfterRejoin")?"recovered":lease;
        if(lost){
            assertNull(host.frame(room,owner,payLease,session,parent,scope.binding(),operation,"RETRY",child,before,13,150,true));
            assertFalse(charge.allowed());
        }
        var reply=host.frame(room,mode.equals("changedActor")?"B":owner,payLease,session,parent,scope.binding(),operation,
                lost?"RETRY":"AFTER",child,after,mode.equals("lostAfterRejoin")?1:14,mode.equals("late")?60100:155,!mode.equals("wrongTarget"));
        if(Set.of("changedActor","late","zero","wrongTarget").contains(mode)){
            assertNull(reply);assertEquals(19,points.get());return;
        }
        assertNotNull(reply);
        assertTrue(CoopSoloPursuit.matches(reply,scope,operation,child,payLease));
        assertFalse(CoopSoloPursuit.matches(reply,scope,operation,parent,lease));
        assertFalse(CoopSoloPursuit.matches(reply,scope,operation,child,"lease-B"));
        assertTrue(host.pending(130));
        String active=mode.equals("lease")?"next":payLease;
        var retry=host.frame(room,owner,active,session,parent,scope.binding(),operation,"RETRY",child,after,12,2500,true);
        assertNotNull(retry);assertTrue(CoopSoloPursuit.matches(retry,scope,operation,child,active));
        assertNull(host.frame(room,owner,active,session,parent,scope.binding(),operation,"RETRY",
                CoopBattleIdentity.createId(session,owner,9999),after,13,2501,true));
        var wallet=Map.of("storyPoints","19");
        var calls=new AtomicInteger();
        assertTrue(charge.dispatch(child,wallet,()->wallet,calls::incrementAndGet));
        assertFalse(charge.dispatch(child,wallet,()->wallet,calls::incrementAndGet));
        assertEquals(1,calls.get());
        assertFalse(host.begin(new CoopGuestForce.Scope(session,child,owner,active,"8036",permit),true,2600,room));
        assertFalse(host.begin(new CoopGuestForce.Scope(session,child,owner,active,target,"other"),true,2600,room));
        assertEquals("PAID",CoopGuestForce.read(room,parent).get("state"));
        var next=new CoopGuestForce.Scope(session,child,owner,active,target,permit);
        assertTrue(host.begin(next,true,2601,room));
        assertTrue(host.begin(next,true,2602,room));
        assertFalse(host.pending(2700));
        assertEquals("ENTERED",CoopGuestForce.read(room,parent).get("state"));
        host.reconciled(room,owner,child,Set.of(target));
        assertEquals("ENTERED",CoopGuestForce.read(room,parent).get("state"));
        host.end(owner,child,"WIN","74ea",3000);
        host.reconciled(room,owner,child,Set.of("8036"));
        assertEquals("ENTERED",CoopGuestForce.read(room,parent).get("state"));
        host.reconciled(room,owner,child,Set.of(target));
        host.reconciled(room,owner,child,Set.of(target));
        assertEquals("SETTLED",CoopGuestForce.read(room,parent).get("state"));
        assertFalse(host.held(target,3500));
        assertEquals(19,points.get());
    }
    @Test void hostWitnessMustPrecedeNativeDebitAndSurvivesLostAfter() throws Exception {
        var settings=com.fs.starfarer.api.Global.getSettings();
        try {com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings());verifyDebit();}
        finally {com.fs.starfarer.api.Global.setSettings(settings);}
    }
    private void witnesses(CoopGuestForce.Scope from, String next, AtomicInteger points, long now) {
        var fixture=new coop.career.ForceArchiveFixture(owner,points);
        String op=UUID.randomUUID().toString();
        var before=fixture.frame(session,10);
        assertNotNull(host.frame(room,owner,lease,session,from.round(),from.binding(),op,"PREPARE",next,before,1,now,true));
        points.decrementAndGet();
        var after=fixture.frame(session,11);
        assertNotNull(host.frame(room,owner,lease,session,from.round(),from.binding(),op,"AFTER",next,after,2,now+1,true));
    }
    private boolean unconnectedRound(int number,long now) {
        var name="visitor"+number;
        return host.begin(new CoopGuestForce.Scope(session,CoopBattleIdentity.createId(session,name,100+number),
                name,lease,"fresh"+number,"permit"+number),true,now,room);
    }
    @ParameterizedTest @ValueSource(strings={"limit","parentFirst","parentLate","pressure","grandchild","replay"})
    void childMustActuallyEnterAndRetainItsOriginalReceiptUntilFinalReconciliation(String mode) {
        var settings=com.fs.starfarer.api.Global.getSettings();
        try {
            com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            var points=new AtomicInteger(20);
            assertTrue(host.begin(scope,true,1,room));host.end(owner,parent,"WIN","member",100);
            assertTrue(host.held(target,101));
            var next=new CoopGuestForce.Scope(session,child,owner,lease,target,permit);
            assertFalse(host.begin(next,true,110,room));
            witnesses(scope,child,points,150);
            long now=300;
            if(mode.equals("limit")){
                for(int i=0;i<127;i++)assertTrue(unconnectedRound(i,2));
                assertFalse(host.begin(next,true,now,room));
                assertEquals("PAID",CoopGuestForce.read(room,parent).get("state"));
                assertTrue(host.pending(now));now=60004;
            }
            if(mode.equals("parentFirst"))host.reconciled(room,owner,parent,Set.of(target));
            if(mode.equals("replay")){
                var paid=CoopGuestForce.read(room,parent);
                var image=new ForceImage((String)paid.get("paidRevision"),"other-lineage",19,(String)paid.get("other"),"unrelated");
                assertNull(host.frame(room,owner,"rotated",session,parent,scope.binding(),(String)paid.get("id"),
                        "RETRY",child,image,1,250,true));
            }
            assertTrue(host.begin(next,true,now,room));
            assertTrue(host.begin(next,true,now,room));
            assertEquals("ENTERED",CoopGuestForce.read(room,parent).get("state"));
            if(mode.equals("pressure")){
                for(int i=0;i<126;i++)assertTrue(unconnectedRound(i,400));
                assertFalse(unconnectedRound(201,60101)); // parent TTL ends earlier than the paid child
                assertEquals(scope,host.origin(parent));now=60102;
            }
            host.end(owner,child,"WIN","member2",now+1);
            if(mode.equals("parentLate")){
                host.reconciled(room,owner,parent,Set.of(target));
                assertTrue(host.held(target,now+2));
                assertEquals("ENTERED",CoopGuestForce.read(room,parent).get("state"));
            }
            var last=child;
            if(mode.equals("grandchild")){
                last=CoopBattleIdentity.createId(session,owner,2334);
                witnesses(next,last,points,now+3);
                assertTrue(host.begin(new CoopGuestForce.Scope(session,last,owner,lease,target,permit),true,now+6,room));
                host.end(owner,last,"LOSS","",now+7);
            }
            host.reconciled(room,owner,last,Set.of("wrong"));
            assertEquals("ENTERED",CoopGuestForce.read(room,parent).get("state"));
            host.reconciled(room,owner,last,Set.of(target));
            host.reconciled(room,owner,last,Set.of(target));
            assertEquals("SETTLED",CoopGuestForce.read(room,parent).get("state"));
            if(!last.equals(child))assertEquals("SETTLED",CoopGuestForce.read(room,child).get("state"));
            assertEquals(last.equals(child)?19:18,points.get());
            assertFalse(host.held(target,now+10));
        } finally {com.fs.starfarer.api.Global.setSettings(settings);}
    }
    private void verifyDebit() throws Exception {
        assertTrue(host.begin(scope,true,1,room));host.end(owner,parent,"WIN","member",100);
        var points=new AtomicInteger(19);var fixture=new coop.career.ForceArchiveFixture(owner,points);
        var frames=new ArrayList<ForceImage>();
        var charge=new CoopGuestForce(local,scope,()->true,t->{
            var frame=fixture.frame(session,10+frames.size());frames.add(frame);return frame;
        });
        charge.prepare();
        assertEquals("",charge.before());assertEquals(19,points.get());
        String op=charge.probe();
        assertNull(host.frame(room,owner,lease,session,parent,scope.binding(),op,"PREPARE",child,frames.get(0),1035,18009,false));
        var reply=host.frame(room,owner,lease,session,parent,scope.binding(),op,"PREPARE",child,frames.get(0),1035,18009,true);
        assertTrue(CoopSoloPursuit.matches(reply,scope,op,child,lease));
        charge.acknowledge("old");assertFalse(charge.prepared());
        charge.acknowledge(frames.get(0).digest());assertTrue(charge.prepared());
        coop.compat.CoopForceSourceTest.debit(points,charge);
        assertEquals(op,charge.confirmed());assertEquals(18,points.get());assertEquals("",charge.before());
        assertFalse(CoopGuestForce.exists(room,parent)); // lost AFTER
        var fresh=frames.get(frames.size()-1);
        assertNull(host.frame(room,"B","nextB",session,parent,scope.binding(),op,"RETRY",child,fresh,1,20000,true));
        for(int i=1;i<3;i++) assertNotNull(host.frame(room,owner,"nextA",session,parent,scope.binding(),op,"RETRY",child,fresh,i,21000+i,true));
        assertTrue(host.begin(new CoopGuestForce.Scope(session,child,owner,"nextA",target,permit),true,21200,room));
        assertEquals("ENTERED",CoopGuestForce.read(room,parent).get("state"));
        host.end(owner,child,"WIN","member",22000);host.reconciled(room,owner,child,Set.of(target));
        assertEquals("SETTLED",CoopGuestForce.read(room,parent).get("state"));
        assertEquals(18,points.get());
    }
}
