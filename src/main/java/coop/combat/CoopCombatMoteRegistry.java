package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.impl.combat.MoteControlScript;
import java.util.IdentityHashMap;
import java.util.Map;

/** Keeps authenticated visual motes visible to their own native idle spawn cap. */
final class CoopCombatMoteRegistry {
    private record Registration(ShipAPI source,MoteControlScript.SharedMoteAIData data){}
    private final CombatEngineAPI engine;
    private final Map<MissileAPI,Registration> added=new IdentityHashMap<>();
    private long registered,removed,failures;
    CoopCombatMoteRegistry(CombatEngineAPI engine){this.engine=engine;}

    void present(CoopCombatAuthorityFrame.EntityState state,ShipAPI source,MissileAPI missile){
        try{presentNative(state,source,missile);}catch(RuntimeException|LinkageError ex){failures++;}
    }
    private void presentNative(CoopCombatAuthorityFrame.EntityState state,ShipAPI source,MissileAPI missile){
        boolean mote=state.kind()==CoopSharedCombatFrame.EntityKind.MISSILE
                &&state.sourceSlotId().isEmpty()
                &&("mote".equals(state.specId())&&"motelauncher".equals(state.sourceWeaponId())
                    ||"mote_hf".equals(state.specId())&&"motelauncher_hf".equals(state.sourceWeaponId()));
        if(!mote||source==null||missile.getSource()!=source||!state.specId().equals(missile.getProjectileSpecId())
                ||missile.getWeaponSpec()==null||!state.sourceWeaponId().equals(missile.getWeaponSpec().getWeaponId())
                ||!eligible(source)||!engine.isMissileAlive(missile)){
            remove(missile);return;
        }
        // Native MoteControlScript does this after spawning both ordinary and HF motes.
        // Keep the other native layers, engine glow, trail and authority guidance intact.
        missile.getActiveLayers().remove(CombatEngineLayers.FF_INDICATORS_LAYER);
        String key=source+"_mote_AI_shared";
        Object existing=engine.getCustomData().get(key);
        if(existing!=null&&!(existing instanceof MoteControlScript.SharedMoteAIData)){remove(missile);return;}
        var data=(MoteControlScript.SharedMoteAIData)existing;
        if(data==null){data=new MoteControlScript.SharedMoteAIData();engine.getCustomData().put(key,data);}
        var previous=added.get(missile);
        if(previous!=null&&(previous.source()!=source||previous.data()!=data)){
            remove(missile);if(added.containsKey(missile))return;
        }
        for(var current:data.motes)if(current==missile)return; // Adopted native motes are already listed.
        if(added.size()>=8192)return;
        data.motes.add(missile);added.put(missile,new Registration(source,data));registered++;
    }
    private boolean eligible(ShipAPI source){
        if(!source.isAlive()||source.isHulk()||!engine.isEntityInPlay(source))return false;
        var system=source.getSystem();
        return system!=null&&"mote_control".equals(system.getId())&&system.getScript()!=null
                &&system.getScript().getClass()==MoteControlScript.class;
    }
    void maintain(){
        var iterator=added.entrySet().iterator();
        while(iterator.hasNext()){
            var entry=iterator.next();var value=entry.getValue();
            try{
                if(entry.getKey().getSource()==value.source()&&eligible(value.source())
                        &&engine.isMissileAlive(entry.getKey())
                        &&engine.getCustomData().get(value.source()+"_mote_AI_shared")==value.data())continue;
                detach(entry.getKey(),value);iterator.remove();
            }catch(RuntimeException|LinkageError ex){failures++;}
        }
    }
    private void detach(MissileAPI missile,Registration value){
        value.data().motes.removeIf(current->current==missile);removed++;
    }
    void remove(DamagingProjectileAPI projectile){
        if(!(projectile instanceof MissileAPI missile))return;
        var value=added.get(missile);if(value!=null)try{detach(missile,value);added.remove(missile);}
        catch(RuntimeException|LinkageError ex){failures++;}
    }
    void forgetShip(ShipAPI source){
        var iterator=added.entrySet().iterator();
        while(iterator.hasNext()){
            var entry=iterator.next();if(entry.getValue().source()!=source)continue;
            try{detach(entry.getKey(),entry.getValue());}catch(RuntimeException|LinkageError ex){failures++;}
            iterator.remove();
        }
    }
    void clear(){
        for(var entry:added.entrySet())try{detach(entry.getKey(),entry.getValue());}
        catch(RuntimeException|LinkageError ex){failures++;}
        added.clear();
    }
    String statistics(){return "moteRegistered="+registered+" moteRegistryEntries="+added.size()+" moteRegistryRemoved="+removed+" moteRegistryFailures="+failures;}
}
