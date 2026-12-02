package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.util.*;
import java.util.function.*;
import org.lwjgl.util.vector.Vector2f;

/** Cosmetic terminal notifications carried by the existing authenticated hit-event envelope.
 * A zero-damage self-target event names the missile; its event-id prefix defines the terminal kind.
 * No disappearance, timeout, fizzle or battle cleanup alone is evidence of detonation. */
final class CoopCombatMissileEndCapture {
    static final String IMPACT="missile-impact:",DESTROYED="missile-destroyed:";
    static boolean terminal(CoopCombatAuthorityFrame.HitEvent e){return e.fatal()&&e.hasPosition()
        &&e.damage()==0&&e.empDamage()==0&&e.targetEntityId().equals(e.projectileEntityId())
        &&(e.eventId().startsWith(IMPACT)||e.eventId().startsWith(DESTROYED));}
    private final IdentityHashMap<MissileAPI,Long> known=new IdentityHashMap<>(),ended=new IdentityHashMap<>();
    private final IdentityHashMap<DamagingProjectileAPI,Long> consumedExplosions=new IdentityHashMap<>();
    void track(MissileAPI m,long now){if(known.containsKey(m)||known.size()<512)known.put(m,now);}
    /** Proximity fuses may remove a healthy missile without didDamage. Require an actual
     * new native explosion at the same point/from the same source, not absence alone. */
    void observeNativeExplosions(List<DamagingProjectileAPI> projectiles,List<MissileAPI> live,long now,BiConsumer<MissileAPI,Boolean> terminal){
        Set<MissileAPI> present=Collections.newSetFromMap(new IdentityHashMap<>());present.addAll(live);
        consumedExplosions.entrySet().removeIf(e->now-e.getValue()>1000);
        int budget=64;
        for(var blast:projectiles)try{
            if(blast==null||consumedExplosions.containsKey(blast)||blast.getExplosionSpecIfExplosion()==null||blast.getElapsed()>.15f)continue;
            if(budget--<=0)break;var at=blast.getLocation();if(at==null)continue;
            for(var m:known.keySet()){
                if(present.contains(m)||ended.containsKey(m)||m.getSource()!=blast.getSource()||m.getLocation()==null)continue;
                if(Math.hypot(at.x-m.getLocation().x,at.y-m.getLocation().y)>8)continue;
                terminal.accept(m,true);consumedExplosions.put(blast,now);break;
            }
        }catch(RuntimeException|LinkageError ignored){}
    }
    void observe(List<MissileAPI> live,long now,Consumer<MissileAPI> terminal){
        Set<MissileAPI> present=Collections.newSetFromMap(new IdentityHashMap<>());present.addAll(live);
        for(var m:live)if(m!=null&&(known.containsKey(m)||known.size()<512))track(m,now);
        for(var m:new ArrayList<>(known.keySet()))try{
            if((m.didDamage()||m.getHitpoints()<=0&&(m.isExpired()||!present.contains(m)))&&!m.isFizzling())terminal.accept(m);
            if(!present.contains(m)&&now-known.get(m)>1000)known.remove(m);
        }catch(RuntimeException|LinkageError ignored){}
        ended.entrySet().removeIf(e->now-e.getValue()>2000&&!present.contains(e.getKey()));
    }
    boolean first(MissileAPI m,long now){if(ended.containsKey(m)||ended.size()>=2048)return false;ended.put(m,now);return true;}
    void clear(){known.clear();ended.clear();consumedExplosions.clear();}
}
