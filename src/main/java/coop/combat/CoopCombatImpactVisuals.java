package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.awt.Color;
import org.lwjgl.util.vector.Vector2f;

/** Game-native particles only. No damage, flux, scripts or authoritative state changes. */
final class CoopCombatImpactVisuals {
    record Style(float radius,Color color,float angle,boolean ballistic){}
    static Style style(DamagingProjectileAPI shot){
        if(shot==null)return null;
        Color color=new Color(255,170,70);float radius=30;
        try{var spec=shot.getProjectileSpec();
        if(spec!=null){
            if(spec.getFringeColor()!=null&&spec.getFringeColor().getAlpha()>0)color=spec.getFringeColor();
            float configured=spec.getHitGlowRadius();
            // This is also the native ballistic fallback when hitGlowRadius is zero.
            if(configured==0)configured=spec.getLength()*2;
            if(Float.isFinite(configured)&&configured>0)radius=Math.max(12,Math.min(180,configured));
        }}catch(RuntimeException|LinkageError ignored){ /* unknown mod spec: retain visible fallback */ }
        var velocity=shot.getVelocity();
        float angle=velocity!=null&&Math.hypot(velocity.x,velocity.y)>1?(float)Math.atan2(velocity.y,velocity.x):
                Float.isFinite(shot.getFacing())?(float)Math.toRadians(shot.getFacing()):0;
        boolean ballistic=!(shot instanceof MissileAPI)&&!CoopCombatNativeWeapons.nativeRay(shot);
        return new Style(radius,color,angle,ballistic);
    }
    static void emp(CombatEngineAPI engine,ShipAPI target,Vector2f hit){
        if(target==null||hit==null||target.getLocation()==null)return;
        var from=new Vector2f(hit);var to=new Vector2f(target.getLocation());
        if(Math.hypot(to.x-from.x,to.y-from.y)<4)to.x+=Math.max(12,Math.min(60,target.getCollisionRadius()*.3f));
        engine.spawnEmpArcVisual(from,target,to,target,12,new Color(100,165,255,220),Color.WHITE);
    }
    static boolean show(CombatEngineAPI engine,ShipAPI target,Vector2f point,boolean shield,DamagingProjectileAPI shot){
        return show(engine,target,point,shield,style(shot),0,false);
    }
    static boolean show(CombatEngineAPI engine,ShipAPI target,Vector2f point,boolean shield,Style style,float damage,boolean projectileHit){
        if(target==null||point==null||!Float.isFinite(point.x)||!Float.isFinite(point.y))return false;
        Color fringe=shield?new Color(110,180,255):new Color(255,170,70);
        float size=shield?45:30;
        if(style!=null){fringe=style.color();size=style.radius();}
        else if(projectileHit&&Float.isFinite(damage)&&damage>0)size=Math.max(18,Math.min(100,12+(float)Math.sqrt(damage)*3));
        if(shield&&target.getShield()!=null&&target.getShield().getRingColor()!=null)
            fringe=target.getShield().getRingColor();
        fringe=new Color(fringe.getRed(),fringe.getGreen(),fringe.getBlue(),Math.max(160,fringe.getAlpha()));
        var at=new Vector2f(point);var velocity=target.getVelocity()==null?new Vector2f():new Vector2f(target.getVelocity());
        engine.addHitParticle(at,velocity,size,1f,.18f,new Color(235,245,255));
        engine.addSmoothParticle(new Vector2f(at),velocity,size*1.8f,.85f,.28f,fringe);
        if(style!=null&&style.ballistic()||style==null&&projectileHit){
            // Bounded native particle burst, independent of the cosmetic projectile's zero damage.
            // Never replay an OnHit script: it can apply real damage, EMP or spawn new entities.
            int count=size>=45?6:3;float incoming=style==null?0:style.angle();
            for(int n=0;n<count;n++){
                double angle=incoming+Math.PI+(n-(count-1)*.5)*.34;
                float speed=50+size*(.7f+n*.12f);
                engine.addHitParticle(new Vector2f(at),new Vector2f(velocity.x+(float)Math.cos(angle)*speed,velocity.y+(float)Math.sin(angle)*speed),
                        Math.max(3,Math.min(10,size*.12f)),1f,.15f+n*.025f,fringe);
            }
            if(!shield&&size>=45)try{engine.spawnExplosion(new Vector2f(at),new Vector2f(velocity),fringe,Math.min(90,size*.8f),.22f);}
            catch(RuntimeException|LinkageError ignored){ /* particles already provide the hit */ }
        }
        return true;
    }
}
