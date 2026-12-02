package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.MissileSpecAPI;
import coop.combat.CoopCombatAuthorityFrame.*;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.*;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static org.junit.jupiter.api.Assertions.*;

/** Finite actual presenter/replica lifecycle calls; no native graphical combat or load test. */
class CoopCombatMineLifecycle286Test {
    interface Call {Object invoke(String method,Object[] args);}
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type,Call call){
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(self,m,args)->{
            if(m.getDeclaringClass()==Object.class)return switch(m.getName()){
                case "hashCode"->System.identityHashCode(self);case "equals"->self==args[0];case "toString"->type.getSimpleName();default->null;
            };
            Object value=call.invoke(m.getName(),args==null?new Object[0]:args);
            if(value!=null||!m.getReturnType().isPrimitive())return value;
            if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==float.class)return 0f;
            if(m.getReturnType()==int.class)return 0;if(m.getReturnType()==long.class)return 0L;return null;
        });
    }
    static final String SOURCE=new CoopBattleEntityId("host","fleet-member:source").wireKey();
    static final String MINE=new CoopBattleEntityId("host","transient:mine").wireKey();
    static EntityState mine(String spec){
        return new EntityState(MINE,"",CoopSharedCombatFrame.EntityKind.MISSILE,
                CoopSharedCombatFrame.Side.HOSTILE,spec,"",20,30,0,0,45,0,1,0,0,true)
                .withOrigin(SOURCE,"","").withPropulsion(new MissileVisual(0,false,false,1.5f,
                        new MineVisual(true,1.25f,250,56.25f,.35f,true)));
    }
    static CoopCombatAuthorityFrame frame(long tick,List<EntityState> entities,List<Removal> removals,List<HitEvent> hits){
        return new CoopCombatAuthorityFrame("session","battle","host",tick,tick*100,
                entities,List.of(),hits,List.of(),removals,List.of(),tick*100);
    }
    static HitEvent terminal(String entity,long tick,int sequence){
        return new HitEvent(CoopCombatMissileEndCapture.IMPACT+sequence,tick,SOURCE,entity,entity,
                0,0,false,true,true,20,30);
    }
    static final class Rig {
        String spec="minelayer_mine_heavy";boolean paused;int spawned,removed,failRemovals,damages,explosions,cyanExplosions;
        float cyanRadius;final Set<Object> present=Collections.newSetFromMap(new IdentityHashMap<>());
        final Map<String,Object> custom=new HashMap<>();
        final Vector2f at=new Vector2f(),velocity=new Vector2f();
        final DamageAPI damage=api(DamageAPI.class,(m,a)->null);
        final MissileSpecAPI missileSpec=api(MissileSpecAPI.class,(m,a)->switch(m){
            case "getExplosionColor"->Color.CYAN;case "getExplosionRadius"->180f;default->null;
        });
        final ShipAPI source=api(ShipAPI.class,(m,a)->switch(m){
            case "getAllWeapons"->List.of();case "getLocation","getVelocity"->new Vector2f();
            case "isAlive"->true;default->null;
        });
        final MissileAPI missile=api(MissileAPI.class,(m,a)->switch(m){
            case "getSource"->source;case "getProjectileSpecId"->spec;case "getSpec"->missileSpec;
            case "getLocation"->at;case "getVelocity"->velocity;case "getDamage"->damage;
            case "isMine","isMinePrimed","isRenderGlowAbove"->true;
            case "getGlowRadius"->56.25f;case "getBehaviorSpecParams"->new JSONObject(Map.of("pingRadius",450));
            default->null;
        });
        final CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){
            case "spawnProjectile"->{spawned++;assertSame(source,a[0]);present.add(missile);yield missile;}
            case "isPaused"->paused;case "getCustomData"->custom;
            case "getMissiles"->List.copyOf(present);case "getShips","getProjectiles"->List.of();
            case "isEntityInPlay"->a[0]==source||present.contains(a[0]);
            case "removeEntity"->{if(failRemovals-->0)throw new IllegalStateException("injected remove failure");removed++;present.remove(a[0]);yield null;}
            case "applyDamage","spawnDamagingExplosion"->{damages++;yield null;}
            case "spawnExplosion"->{explosions++;if(Color.CYAN.equals(a[2])){cyanExplosions++;cyanRadius=(float)a[3];}yield null;}
            default->null;
        });
        Rig(){this("minelayer_mine_heavy");}
        Rig(String spec){this.spec=spec;}
        CoopCombatNativePresentation presenter(){return new CoopCombatNativePresentation(engine,id->SOURCE.equals(id)?source:null);}
        CoopCombatEngineReplica replica()throws Exception{
            var replica=new CoopCombatEngineReplica(engine,"guest",r->{});
            var field=CoopCombatEngineReplica.class.getDeclaredField("bindings");field.setAccessible(true);
            @SuppressWarnings("unchecked") var bindings=(Map<String,ShipAPI>)field.get(replica);bindings.put(SOURCE,source);
            return replica;
        }
        void alive(CoopCombatNativePresentation p,long tick,long now){p.offer(frame(tick,List.of(mine(spec)),List.of(),List.of()),now);p.advance(now);}
    }
    @Test void latestAuthoritativeRemovalWinsOverDelayedAliveMineForEveryAuditedMine(){
        for(var spec:List.of("minelayer_mine","minelayer_mine_heavy","riftbeam_minelayer_mine",
                "riftcascade_minelayer_mine","riftlance_minelayer_mine","rift_lightning_minelayer_mine")){
            var r=new Rig(spec);var p=r.presenter();r.alive(p,1,1000);assertEquals(1,r.spawned,spec);
            // The latest terminal publication is valid and empty; the display still holds frame 1.
            p.offerWeapons(frame(2,List.of(),List.of(new Removal(MINE,2,true)),List.of()),1010);
            p.advance(1010);assertTrue(r.present.isEmpty(),spec);assertEquals(1,r.removed,spec);
            r.alive(p,3,1020);assertEquals(1,r.spawned,spec);assertEquals(0,r.damages,spec);
            p.cleanup();
        }
    }
    @Test void latestTerminalHitRetiresMineBeforeDelayedDisplayAndWhilePaused()throws Exception{
        var prior=Global.getSector();Global.setSector(null);
        try{
            var r=new Rig();var replica=r.replica();replica.offer(frame(1,List.of(mine(r.spec)),List.of(),List.of()),1000);replica.advance(1000);
            assertEquals(1,r.spawned);r.paused=true;
            // Latest state has no mine, while the 120ms delayed display still selects the live sample.
            replica.offer(frame(2,List.of(),List.of(),List.of(terminal(MINE,2,1))),1001);
            assertTrue(r.present.isEmpty());assertEquals(1,r.removed);replica.advance(1001);
            r.paused=false;replica.offer(frame(3,List.of(mine(r.spec)),List.of(),List.of()),1020);replica.advance(1020);
            assertEquals(1,r.spawned);assertEquals(0,r.damages);assertEquals(0,r.explosions,"paused visuals keep the existing no-explosion-replay policy");replica.cleanup();
        }finally{Global.setSector(prior);}
    }
    @Test void reliableRemovalRetiresOriginalReplicaMineWithoutAReplacementDisplayFrame()throws Exception{
        var prior=Global.getSector();Global.setSector(null);
        try{
            var r=new Rig();var replica=r.replica();replica.offer(frame(1,List.of(mine(r.spec)),List.of(),List.of()),1000);replica.advance(1000);
            r.paused=true;replica.reliableRemovals(List.of(new Removal(MINE,2,true)));
            assertTrue(r.present.isEmpty());assertEquals(1,r.removed);replica.reliableRemovals(List.of(new Removal(MINE,2,true)));replica.advance(1030);
            assertEquals(1,r.removed);r.paused=false;replica.offer(frame(3,List.of(mine(r.spec)),List.of(),List.of()),1040);replica.advance(1040);
            assertEquals(1,r.spawned);assertEquals(0,r.damages);replica.cleanup();
        }finally{Global.setSector(prior);}
    }
    @Test void terminalMineRetiresBeforeHitBudgetButRetainsItsNativeExplosionStyle(){
        var r=new Rig();var p=r.presenter();r.alive(p,1,1000);
        var hits=new ArrayList<HitEvent>();for(int n=0;n<24;n++)hits.add(terminal(new CoopBattleEntityId("host","transient:decoy"+n).wireKey(),2,n));
        hits.add(terminal(MINE,2,24));p.offer(frame(2,List.of(mine(r.spec)),List.of(),hits),1010);
        assertTrue(r.present.isEmpty());assertEquals(1,r.removed);p.advance(1010);
        assertEquals(24,r.explosions);assertEquals(0,r.cyanExplosions);
        p.advance(1020);assertEquals(25,r.explosions);assertEquals(1,r.cyanExplosions);assertEquals(180f,r.cyanRadius);
        p.offer(frame(3,List.of(mine(r.spec)),List.of(),hits),1030);p.advance(1030);
        assertEquals(25,r.explosions);assertEquals(1,r.spawned);assertEquals(0,r.damages);p.cleanup();
    }
    @Test void removalFailureRetriesDuringPauseAndCannotRearmTheMine(){
        var r=new Rig();var p=r.presenter();r.alive(p,1,1000);r.paused=true;r.failRemovals=1;
        p.offer(frame(2,List.of(),List.of(new Removal(MINE,2,false)),List.of()),1010);
        assertFalse(r.present.isEmpty());p.advance(1011);assertTrue(r.present.isEmpty());assertEquals(1,r.removed);
        p.advance(1020);assertEquals(1,r.removed);r.paused=false;r.alive(p,3,1030);assertEquals(1,r.spawned);p.cleanup();
    }
    @Test void liveLongLivedMinesSurvivePauseAndPartialSnapshotOmissionsWithoutADeathCertificate(){
        var r=new Rig();var p=r.presenter();r.alive(p,1,1000);
        p.setMotionSampler(id->new CoopCombatSnapshotBuffer.MotionSample(mine(r.spec),1,100,1000));
        p.offer(frame(2,List.of(),List.of(),List.of()),1300);p.advance(1300);assertFalse(r.present.isEmpty());
        r.paused=true;p.advance(31000);assertFalse(r.present.isEmpty());assertEquals(0,r.removed);
        p.baseline();p.advance(32000);assertFalse(r.present.isEmpty(),"a recovery baseline is paged, not an absence certificate");
        r.paused=false;r.alive(p,3,32100);r.alive(p,4,33000);assertEquals(1,r.spawned);assertEquals(0,r.removed);assertEquals(0,r.damages);p.cleanup();
    }
}
