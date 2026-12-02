package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.*;
import java.awt.Color;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Native explosion graphics only: never call missile.explode(), replay OnHit scripts or deal damage. */
final class CoopCombatMissileExplosions {
    private record Sample(CoopCombatAuthorityFrame.EntityState state,MissileSpecAPI spec,long at){}
    private final Map<String,Sample> samples=new LinkedHashMap<>();
    private final Set<String> played=new LinkedHashSet<>();
    private long explosions,failures,riftExplosions;
    void remember(CoopCombatAuthorityFrame frame,Map<String,DamagingProjectileAPI> objects,long now){
        samples.entrySet().removeIf(e->now-e.getValue().at()>2500);
        for(var state:frame.entities())if(state.kind()==CoopSharedCombatFrame.EntityKind.MISSILE){
            var old=samples.get(state.entityId());MissileSpecAPI spec=old==null?null:old.spec();
            try{if(objects.get(state.entityId()) instanceof MissileAPI m)spec=m.getSpec();}catch(RuntimeException|LinkageError ignored){}
            samples.put(state.entityId(),new Sample(state,spec,now));
        }
        while(samples.size()>1024)samples.remove(samples.keySet().iterator().next());
    }
    boolean event(CombatEngineAPI engine,CoopCombatAuthorityFrame.HitEvent event){
        if(!CoopCombatMissileEndCapture.terminal(event))return false;
        if(!played.add(event.projectileEntityId()))return true;
        while(played.size()>8192)played.remove(played.iterator().next());
        var sample=samples.get(event.projectileEntityId());MissileSpecAPI spec=sample==null?null:sample.spec();
        try{
            boolean destroyed=event.eventId().startsWith(CoopCombatMissileEndCapture.DESTROYED);
            if(!destroyed&&sample!=null)try{if(rift(engine,sample.state().specId(),spec,event.hitX(),event.hitY())){explosions++;riftExplosions++;return true;}}catch(RuntimeException|LinkageError ex){failures++;}
            var at=new Vector2f(event.hitX(),event.hitY());
            var original=spec==null?null:spec.getExplosionSpec();
            Color color=spec==null?null:destroyed?spec.getDestroyedExplosionColor():spec.getExplosionColor();
            if(color==null||color.getAlpha()==0)color=new Color(255,180,90);
            float radius=spec==null?45:destroyed?Math.max(16,Math.min(80,spec.getExplosionRadius()*.25f)):spec.getExplosionRadius();
            if((!Float.isFinite(radius)||radius<=0)&&original!=null)radius=original.getRadius();
            if(!Float.isFinite(radius)||radius<=0)radius=45;
            // Native missiles have a hit glow separate from their damage-only explosion.
            // A spec with showGraphic=false is valid. Always draw the glow, stationary at
            // the hit, even if a custom secondary explosion configuration fails to load.
            engine.spawnExplosion(at,new Vector2f(),color,Math.max(24,Math.min(240,radius)),.45f);
            if(!destroyed&&original!=null)try{
                var visual=original.clone();visual.setMaxDamage(0);visual.setMinDamage(0);
                visual.setMaxEMPDamage(0);visual.setMinEMPDamage(0);
                visual.setCollisionClass(CollisionClass.NONE);visual.setCollisionClassByFighter(CollisionClass.NONE);
                visual.setEffect(null);visual.setModifier(new MutableStat(1));
                engine.spawnDamagingExplosion(visual,null,at);
            }catch(RuntimeException|LinkageError ex){failures++;}
            explosions++;
        }catch(RuntimeException|LinkageError ex){failures++;}
        return true;
    }
    private static boolean rift(CombatEngineAPI engine,String id,MissileSpecAPI spec,float x,float y){
        float radius=switch(id){case "riftbeam_minelayer_mine"->10;case "riftcascade_minelayer_mine"->25;
            case "riftlance_minelayer_mine","rift_lightning_minelayer_mine"->20;default->0;};
        if(radius==0)return false;
        Color color=spec==null?null:spec.getGlowColor();if(color==null)color=new Color(100,100,255);
        boolean lightning=id.equals("rift_lightning_minelayer_mine");if(lightning)color=new Color(255,75,75);
        for(int n=0;n<2;n++){
            // Pure native renderer; never call the proximity/on-hit script that owns gameplay.
            var p=com.fs.starfarer.api.impl.combat.RiftCascadeMineExplosion.createStandardRiftParams(color,radius*(n==0?.85f:1.15f));
            p.withHitGlow=n==0;
            if(id.equals("riftbeam_minelayer_mine")||lightning)p.thickness=50;
            if(id.equals("riftcascade_minelayer_mine")||lightning)p.fadeOut=1;
            if(lightning)p.hitGlowSizeMult=.6f;
            var object=engine.addLayeredRenderingPlugin(new com.fs.starfarer.api.impl.combat.NegativeExplosionVisual(p));
            if(object!=null&&object.getLocation()!=null)object.getLocation().set(x+(n==0?-1:1)*radius*.25f,y);
        }
        return true;
    }
    String statistics(){return " missileEndExplosions="+explosions+" riftVisualExplosions="+riftExplosions+" missileEndFailures="+failures;}
    void clear(){samples.clear();played.clear();}
}
