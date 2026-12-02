package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.*;
import java.lang.ref.Reference;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopCombatPartIdentity283Test {
    static final class Body {
        String nativeId="",kind="fighter";boolean alive=true,phased;ShipAPI parent,target;
        final Vector2f location=new Vector2f(20,30);
        final ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){
            case "getId"->nativeId;case "getFleetMemberId"->"same-parent-member";
            case "isFighter"->kind.equals("fighter");case "isDrone"->kind.equals("drone");case "isStationModule"->kind.equals("module");
            case "isAlive"->alive;case "isHulk"->!alive;case "isPhased"->phased;
            case "getLocation","getMouseTarget"->location;case "getVelocity"->new Vector2f();
            case "getParentStation"->parent;case "getShipTarget"->target;
            case "getHullLevel"->alive?1f:0f;case "getHitpoints","getMaxHitpoints","getMaxFlux"->100f;
            case "getAllWeapons"->List.of();default->null;
        });
    }
    static final class Scene implements AutoCloseable {
        final List<ShipAPI> ships=new ArrayList<>();final List<DamagingProjectileAPI> projectiles=new ArrayList<>();final List<Object> listeners=new ArrayList<>();final List<BeamAPI> beams=new ArrayList<>();
        final CoopCombatAuthorityCapture capture=new CoopCombatAuthorityCapture();long now=100000,tick;boolean unreadable;
        final CombatListenerManagerAPI manager=api(CombatListenerManagerAPI.class,(m,a)->switch(m){
            case "addListener"->{listeners.add(a[0]);yield null;}case "removeListener"->{listeners.remove(a[0]);yield null;}case "hasListener"->listeners.contains(a[0]);default->null;});
        final CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){
            case "getShips"->{if(unreadable)throw new IllegalStateException("fixture native roster temporarily unavailable");yield ships;}
            case "getProjectiles"->projectiles;case "getBeams"->beams;case "getMissiles"->List.of();case "getListenerManager"->manager;
            case "getTotalElapsedTime"->(now-100000)/1000f;default->null;});
        CoopCombatAuthorityFrame frame(){return capture.capture(engine,"s","b","host",++tick,s->null,now);}
        List<CoopCombatEncodeWorker.Input> recovery(){return capture.recoveryPages(engine,"s","b","host",++tick,now,s->null);}
        public void close(){capture.cleanup(engine);}
    }
    static String local(String id){return CoopBattleEntityId.fromWireKey(id).localEntityId();}

    @Test void actualCaptureAndRecoveryKeepAllBlankIdPartsDistinctAndPinned(){
        try(var scene=new Scene()){
            var bodies=new ArrayList<Body>();for(String kind:List.of("fighter","fighter","drone","module")){var b=new Body();b.kind=kind;bodies.add(b);scene.ships.add(b.ship);}
            var first=scene.frame();assertEquals(4,first.entities().size());var expected=new HashSet<String>();for(var e:first.entities()){assertTrue(e.ownerPlayerId().isEmpty());assertTrue(local(e.entityId()).startsWith("runtime-part:"));assertTrue(expected.add(e.entityId()));}
            bodies.forEach(b->b.nativeId="native-arrived");scene.now+=33;var second=scene.frame();assertEquals(expected,new HashSet<>(second.entities().stream().map(CoopCombatAuthorityFrame.EntityState::entityId).toList()));
            var recovery=scene.recovery();assertEquals(expected,new HashSet<>(recovery.stream().flatMap(p->p.frame().entities().stream()).map(CoopCombatAuthorityFrame.EntityState::entityId).toList()));
            assertEquals(4,recovery.stream().mapToInt(p->p.runtime().size()).sum());
        }
    }
    @Test void knownNativeIdRemainsPinnedWhenAccessorLaterReturnsBlank(){
        try(var s=new Scene()){var b=new Body();b.nativeId="native-42";s.ships.add(b.ship);String id=s.frame().entities().get(0).entityId();assertEquals("engine-part:native-42",local(id));b.nativeId="";assertEquals(id,s.frame().entities().get(0).entityId());assertEquals(id,s.recovery().get(0).frame().entities().get(0).entityId());}
    }
    @Test void parentTargetProjectileAndDamageReferencesUseTheSamePartIdentity(){
        try(var s=new Scene()){
            var parent=new Body();parent.kind="drone";var child=new Body();child.kind="module";child.parent=parent.ship;child.target=parent.ship;s.ships.addAll(List.of(parent.ship,child.ship));
            s.frame();String parentId=s.capture.nativeStates().entrySet().stream().filter(e->e.getValue().attachment().parent().isEmpty()).findFirst().orElseThrow().getKey();
            var childState=s.capture.nativeStates().entrySet().stream().filter(e->!e.getValue().attachment().parent().isEmpty()).findFirst().orElseThrow();String childId=childState.getKey();assertEquals(parentId,childState.getValue().attachment().parent());assertEquals(parentId,childState.getValue().target().entityId());
            var shot=api(DamagingProjectileAPI.class,(m,a)->switch(m){case "getSource"->parent.ship;case "getProjectileSpecId"->"probe-shot";case "getLocation","getVelocity"->new Vector2f();default->null;});s.projectiles.add(shot);
            s.beams.add(api(BeamAPI.class,(m,a)->switch(m){case "getSource"->parent.ship;case "getFrom","getTo"->new Vector2f();default->null;}));
            var frame=s.frame();assertEquals(parentId,frame.beams().get(0).sourceEntityId());assertEquals(parentId,frame.entities().stream().filter(e->e.kind()==CoopSharedCombatFrame.EntityKind.PROJECTILE).findFirst().orElseThrow().sourceEntityId());
            var damage=api(ApplyDamageResultAPI.class,(m,a)->m.equals("getDamageToHull")?5f:null);
            s.listeners.stream().filter(x->x instanceof DamageListener).map(x->(DamageListener)x).findFirst().orElseThrow().reportDamageApplied(parent.ship,child.ship,damage);
            var hit=s.frame().hitEvents().stream().filter(x->x.damage()==5f).findFirst().orElseThrow();assertEquals(parentId,hit.sourceEntityId());assertEquals(childId,hit.targetEntityId());
            var page=s.recovery().get(0);assertEquals(parentId,page.frame().beams().get(0).sourceEntityId());assertEquals(parentId,page.runtime().get(childId).target().entityId());assertEquals(parentId,page.runtime().get(childId).attachment().parent());
        }
    }
    @Test void phaseOmissionAndLateDeathReferencesDoNotRetireTheLiveObjectPin(){
        try(var s=new Scene()){var b=new Body();s.ships.add(b.ship);String id=s.frame().entities().get(0).entityId();s.ships.clear();b.phased=true;s.now+=33;assertTrue(s.frame().removals().isEmpty());s.ships.add(b.ship);b.nativeId="late";assertEquals(id,s.frame().entities().get(0).entityId());b.alive=false;s.ships.clear();var removal=s.frame().removals().get(0);assertEquals(id,removal.entityId());
            var lookup=CoopCombatAuthorityCapture.class.getDeclaredMethod("shipEntityId",ShipAPI.class,ShipAPI.class,java.util.function.Function.class);lookup.setAccessible(true);assertEquals(id,lookup.invoke(s.capture,b.ship,null,null));
        }catch(ReflectiveOperationException e){throw new AssertionError(e);}
    }
    @Test void directRecoveryFirstAndAllScopeChangesClearPinsAndOldObservations(){
        try(var s=new Scene()){var b=new Body();s.ships.add(b.ship);var first=s.recovery();String old=first.get(0).frame().entities().get(0).entityId();assertEquals("host",CoopBattleEntityId.fromWireKey(old).playerId());
            for(var scope:List.of(List.of("s2","b","host"),List.of("s2","b2","host"),List.of("s2","b2","other"))){b.nativeId="scope-"+scope;var pages=s.capture.recoveryPages(s.engine,scope.get(0),scope.get(1),scope.get(2),++s.tick,s.now,x->null);String id=pages.get(0).frame().entities().get(0).entityId();assertEquals(scope.get(2),CoopBattleEntityId.fromWireKey(id).playerId());assertEquals("engine-part:"+b.nativeId,local(id));assertNotEquals(old,id);old=id;assertEquals(1,pages.get(0).runtime().size());}
            s.capture.cleanup(s.engine);assertTrue(s.listeners.isEmpty());b.nativeId="after-cleanup";assertEquals("engine-part:after-cleanup",local(s.recovery().get(0).frame().entities().get(0).entityId()));
        }
    }
    @Test void detachedModuleKeepsItsPartIdentityAndNeverInheritsParentPlayerOwnership(){
        try(var s=new Scene()){var b=new Body();b.kind="module";s.ships.add(b.ship);String id=s.frame().entities().get(0).entityId();b.kind="detached";b.nativeId="later-native";
            var remote=new CoopBattleEntityId("guest","member").wireKey();var frame=s.capture.capture(s.engine,"s","b","host",++s.tick,ship->remote,s.now);assertEquals(id,frame.entities().get(0).entityId());assertTrue(frame.entities().get(0).ownerPlayerId().isEmpty());
            var recovery=s.capture.recoveryPages(s.engine,"s","b","host",++s.tick,s.now,ship->remote);assertEquals(id,recovery.get(0).frame().entities().get(0).entityId());assertTrue(recovery.get(0).frame().entities().get(0).ownerPlayerId().isEmpty());
            var main=new Body();main.kind="main";s.ships.add(main.ship);var next=s.capture.recoveryPages(s.engine,"s","b","host",++s.tick,s.now,ship->remote);assertTrue(next.get(0).frame().entities().stream().anyMatch(e->e.entityId().equals(remote)&&e.ownerPlayerId().equals("guest")));
        }
    }
    @Test void actuallyObservedShortLivedShotSurvivesItsScopeAndIsClearedByDirectRecoveryScopeChange(){
        try(var s=new Scene()){
            var body=new Body();s.ships.add(body.ship);s.frame();
            var shot=api(DamagingProjectileAPI.class,(m,a)->switch(m){case "getSource"->body.ship;case "getProjectileSpecId"->"short-lived-shot";case "getLocation","getVelocity"->new Vector2f();default->null;});
            s.projectiles.add(shot);s.capture.observeProjectiles(s.engine);s.projectiles.clear();s.now+=33;
            assertTrue(s.frame().entities().stream().anyMatch(e->e.specId().equals("short-lived-shot")),"retain the observed birth even after the native shot leaves the list");
            s.capture.recoveryPages(s.engine,"s","new-battle","host",++s.tick,s.now,x->null);
            var next=s.capture.capture(s.engine,"s","new-battle","host",++s.tick,x->null,s.now);
            assertFalse(next.entities().stream().anyMatch(e->e.specId().equals("short-lived-shot")),"a real scope switch clears the old shot before its ordinary retention timeout");
        }
    }
    @Test void weakIdentityReapsOnlyCollectedKeysWithoutReusingSequenceAndKeepsLiveBound()throws Exception{
        var ids=new CoopCombatPartIdentity();var bodies=new ArrayList<Body>();for(int n=0;n<CoopCombatPartIdentity.LIMIT;n++){var b=new Body();bodies.add(b);assertEquals("runtime-part:"+(n+1),local(ids.identity(b.ship,"host","")));}
        assertThrows(IllegalStateException.class,()->ids.identity(new Body().ship,"host",""));assertEquals("runtime-part:1",local(ids.identity(bodies.get(0).ship,"host","now-native")));
        var field=CoopCombatPartIdentity.class.getDeclaredField("identities");field.setAccessible(true);var map=(Map<?,?>)field.get(ids);Reference<?> key=(Reference<?>)map.keySet().stream().filter(k->((Reference<?>)k).get()==bodies.get(1).ship).findFirst().orElseThrow();key.clear();key.enqueue();
        assertEquals("runtime-part:8193",local(ids.identity(new Body().ship,"host","")));assertEquals(CoopCombatPartIdentity.LIMIT,map.size());ids.clear();assertEquals("runtime-part:1",local(ids.identity(bodies.get(0).ship,"next","")));assertEquals(1,map.size());java.lang.ref.Reference.reachabilityFence(bodies);
    }
}
