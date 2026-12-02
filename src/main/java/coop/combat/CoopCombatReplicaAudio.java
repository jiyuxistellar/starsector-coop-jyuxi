package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.combat.*;
import java.util.*;

/** Presentation only: spawning a projectile through CombatEngineAPI bypasses weapon fire audio.
 * Resolves standard .wpn resources through SettingsAPI (including mod overrides).
 * Never edits a spec, invokes a mod weapon plugin or fires a weapon.
 */
final class CoopCombatReplicaAudio {
    private final Set<String> heard=new LinkedHashSet<>();
    private long played,failures,unsupported,beamLoops;
    private final Map<WeaponAPI,Long> missingBeamSince=new IdentityHashMap<>();
    private final Map<WeaponAPI,Long> lastShot=new IdentityHashMap<>();
    private final java.util.function.Supplier<SoundPlayerAPI> sounds;
    private final Map<String,String> definitions=new HashMap<>();
    CoopCombatReplicaAudio(){this(Global::getSoundPlayer);}
    CoopCombatReplicaAudio(java.util.function.Supplier<SoundPlayerAPI> sounds){this.sounds=sounds;}
    void projectile(String id,WeaponAPI weapon,ShipAPI source,long sample){
        if(heard.contains(id))return;
        // Mark before attempting audio: an unavailable device must not retry every render frame.
        heard.add(id);while(heard.size()>16384)heard.remove(heard.iterator().next());
        if(weapon==null||source==null)return;
        if(lastShot.getOrDefault(weapon,Long.MIN_VALUE)==sample)return;
        if(lastShot.size()>=4096&&!lastShot.containsKey(weapon))return;
        lastShot.put(weapon,sample);
        try{
            String sound=definition(weapon);
            if(sound==null||sound.isBlank())return;
            var player=sounds.get();if(player==null)return;
            var at=weapon.getLocation()==null?source.getLocation():weapon.getLocation();
            player.playSound(sound,1f,1f,at,source.getVelocity());played++;
        }catch(RuntimeException|LinkageError ex){failures++;}
    }
    // Native beams normally play their own audio. Only supply the missing native path;
    // never layer a second loop over an existing engine beam.
    void beam(WeaponAPI weapon,ShipAPI source,boolean firing,boolean nativeBeam,long now){
        if(!firing||nativeBeam){missingBeamSince.remove(weapon);return;}
        if(missingBeamSince.size()>=512&&!missingBeamSince.containsKey(weapon))return;
        long start=missingBeamSince.computeIfAbsent(weapon,k->now);
        if(now-start<250||source==null)return;
        try{String sound=definition(weapon);var player=sounds.get();
            if(sound==null||sound.isBlank()||player==null)return;
            player.playLoop(sound,weapon,1f,1f,weapon.getLocation()==null?source.getLocation():weapon.getLocation(),source.getVelocity());beamLoops++;
        }catch(RuntimeException|LinkageError ex){failures++;}
    }
    private String definition(WeaponAPI weapon){
        var spec=weapon.getSpec();String id=spec==null?weapon.getId():spec.getWeaponId();
        if(id==null||!id.matches("[A-Za-z0-9_-]{1,160}"))return "";
        if(definitions.containsKey(id))return definitions.get(id);
        if(definitions.size()>=4096)return "";
        String sound="";
        try{var settings=Global.getSettings();if(settings==null)return "";
            var json=settings.loadJSON("data/weapons/"+id+".wpn");
            sound=json==null?"":json.optString("fireSoundTwo","");
        }catch(Exception|LinkageError ex){unsupported++;}
        definitions.put(id,sound);return sound;
    }
    String statistics(){return "shotSounds="+played+" beamAudioFallbackSamples="+beamLoops+" audioFailures="+failures+" unsupportedAudioSpecs="+unsupported;}
    void clear(){heard.clear();lastShot.clear();definitions.clear();missingBeamSince.clear();}
}
