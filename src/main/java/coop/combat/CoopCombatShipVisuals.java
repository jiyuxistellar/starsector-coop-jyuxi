package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.awt.Color;
import java.util.*;

/** Host-resolved rendering with a narrow stock-system state adapter; never a damage authority. */
final class CoopCombatShipVisuals {
    // These are already resolved host outputs, not a new one-second engine pulse. Keep only
    // our visual key alive until it is refreshed or explicitly released during cleanup.
    private static final float FLAME_HOLD_SECONDS=Float.MAX_VALUE;
    // A zero out-duration produces 0/0 in the native fader when a paused frame advances by 0.
    private static final float FLAME_RELEASE_SECONDS=0.000001f;
    private static final Color PHASE_COLOR=new Color(255,175,255,100);
    private static final Color FIELD_COLOR=new Color(255,170,80,140);
    private static final Color EMP_COLOR=new Color(100,165,255,180),LASH_COLOR=new Color(130,155,145,255),FRAGMENT_COLOR=new Color(130,155,145,50);
    private static final Color ACAUSAL_UNDER=new Color(255,155,255,155),ACAUSAL_OVER=new Color(255,155,255,75);
    private static final Color CHIRAL_UNDER=new Color(100,100,255,155),CHIRAL_OVER=new Color(100,100,255,50);
    private static final Set<String> LASH_ACTIVATED=Set.of("extraction_protocol","incursion_mode","fragment_volley");
    private static final Set<String> FIELD_IDS=Set.of("damper","damper_omega","damperfield","damperfield_omega","entropyamplifier");
    private record Colors(int hullRgba,int engineRgba,Color hull,Color engine) { }
    private final Map<ShipAPI,Colors> colors=new IdentityHashMap<>();
    private record Saved(float extra,float extra2,Color hull,boolean venting,boolean hideVent) { }
    private final Map<ShipAPI,Saved> saved=new IdentityHashMap<>();
    private static final class Flame {
        float length,width,glow;long at;
        Flame(CoopCombatAuthorityFrame.VisualState v,long now){length=v.flameLength();width=v.flameWidth();glow=v.flameGlow();at=now;}
        void advance(CoopCombatAuthorityFrame.VisualState v,long now,boolean paused){
            double seconds=paused||now<=at?0:Math.min(50,now-at)/1000.0;at=now;
            float blend=(float)-Math.expm1(-seconds/.10);
            length=approach(length,v.flameLength(),blend);width=approach(width,v.flameWidth(),blend);glow=approach(glow,v.flameGlow(),blend);
        }
        private static float approach(float from,float to,float blend){float next=from+(to-from)*blend;return Math.abs(to-next)<.0001f?to:Math.max(-10,Math.min(10,next));}
    }
    // Per-native-hull render state; cleared at the recovery/battle boundary.
    private final Map<ShipAPI,Flame> flames=new IdentityHashMap<>();
    private final Map<ShipAPI,Boolean> jitterShields=new IdentityHashMap<>();
    private java.util.function.Function<ShipAPI,List<WeaponAPI>> weaponRoster=ShipAPI::getAllWeapons;
    void weaponRoster(java.util.function.Function<ShipAPI,List<WeaponAPI>> sampler){weaponRoster=Objects.requireNonNull(sampler);}
    private long phaseSamples,systemSamples;
    private final Set<String> observedSystemIds=new LinkedHashSet<>();
    String statistics(){return "phaseVisualSamples="+phaseSamples+" systemVisualSamples="+systemSamples+" systemIds="+observedSystemIds;}
    private final Set<ShipAPI> drivenSystems=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<ShipAPI> drivenPhases=Collections.newSetFromMap(new IdentityHashMap<>());
    void apply(ShipAPI ship,CoopCombatAuthorityFrame.ShipState state){apply(ship,state,true);}
    void apply(ShipAPI ship,CoopCombatAuthorityFrame.ShipState state,boolean newTick){
        apply(ship,state,newTick,-1,false);
    }
    void apply(ShipAPI ship,CoopCombatAuthorityFrame.ShipState state,boolean newTick,long now,boolean paused){
        if(state==null)return;
        var sprite=ship.getSpriteAPI();
        saved.computeIfAbsent(ship,s->new Saved(s.getExtraAlphaMult(),s.getExtraAlphaMult2(),sprite==null?null:sprite.getColor(),s.getFluxTracker()!=null&&s.getFluxTracker().isVenting(),s.isDoNotRenderVentingAnimation()));
        var v=state.visual();
        var tint=colors.get(ship);
        if(tint==null || tint.hullRgba()!=v.hullRgba() || tint.engineRgba()!=v.engineRgba()) {
            tint=new Colors(v.hullRgba(),v.engineRgba(),new Color(v.hullRgba(),true),new Color(v.engineRgba(),true));
            colors.put(ship,tint);
        }
        // Native vent rendering without allowing client-side flux resolution or a second command.
        var flux=ship.getFluxTracker();
        if(newTick && flux!=null){if(v.venting()&&!flux.isVenting())flux.ventFlux();else if(!v.venting()&&flux.isVenting())flux.stopVenting();}
        ship.setDoNotRenderVentingAnimation(false);
        if(state.phased()||v.phaseLevel()>0)phaseSamples++;
        if(v.systemLevel()>0){systemSamples++;if(observedSystemIds.size()<64&&!v.systemId().isBlank())observedSystemIds.add(v.systemId());}
        ship.setExtraAlphaMult(v.extraAlpha());ship.setExtraAlphaMult2(v.extraAlpha2());
        if(newTick && sprite!=null)sprite.setColor(tint.hull());
        var system=ship.getSystem();
        if(newTick && system!=null && CoopCombatSystemPolicy.nativeState(system,false) && !Set.of("mote_control","motelauncher","motelauncher_hf").contains(v.systemId()) && v.systemId().equals(system.getId())){
            system.forceState(nativeState(v.systemState()),v.systemLevel());drivenSystems.add(ship);
        }
        var phase=ship.getPhaseCloak();
        if(newTick&&phase!=null&&CoopCombatSystemPolicy.nativeState(phase,true)){
            phase.forceState(v.phaseLevel()>0?(state.phased()?ShipSystemAPI.SystemState.ACTIVE:ShipSystemAPI.SystemState.OUT):ShipSystemAPI.SystemState.IDLE,v.phaseLevel());drivenPhases.add(ship);
        }
        var engine=ship.getEngineController();
        if(engine!=null){
            float flameLength=v.flameLength(),flameWidth=v.flameWidth(),flameGlow=v.flameGlow();
            if(now>=0){
                var flame=flames.get(ship);
                if(flame==null){flame=new Flame(v,now);flames.put(ship,flame);}else flame.advance(v,now,paused);
                flameLength=flame.length;flameWidth=flame.width;flameGlow=flame.glow;
            }
            var length=engine.getExtendLengthFraction();var width=engine.getExtendWidthFraction();var glow=engine.getExtendGlowFraction();
            if(length!=null&&width!=null&&glow!=null){
                length.shift(this,flameLength,0,FLAME_HOLD_SECONDS,1);
                width.shift(this,flameWidth,0,FLAME_HOLD_SECONDS,1);
                glow.shift(this,flameGlow,0,FLAME_HOLD_SECONDS,1);
            }else engine.extendFlame(this,flameLength,flameWidth,flameGlow);
            var flameColor=engine.getFlameColorShifter();
            if(flameColor!=null)flameColor.shift(this,tint.engine(),0,FLAME_HOLD_SECONDS,1);
        }
        // Native hull sprites/jitter layers keep their real textures. These explicit indicators cover
        // common field/phase effects; arbitrary mod-spawned particles/plugins need separate adapters.
        if(v.phaseLevel()>0)ship.setJitterUnder(this,PHASE_COLOR,v.phaseLevel(),3,4*v.phaseLevel());
        if(v.systemLevel()>0&&isField(v.systemId()))ship.setJitter(this,FIELD_COLOR,v.systemLevel(),2,3*v.systemLevel());
        applyResolvedSystem(ship,v);
    }
    private void applyResolvedSystem(ShipAPI ship,CoopCombatAuthorityFrame.VisualState v){
        float level=v.systemLevel();
        boolean lash=LASH_ACTIVATED.contains(v.systemId())&&level>0;
        if(!lash&&jitterShields.containsKey(ship)){ship.setJitterShields(jitterShields.remove(ship));ship.setCircularJitter(false);}
        if(level<=0)return;
        if(v.systemId().equals("mine_strike")||v.systemId().equals("mine_strike_station")){
            float jitter=v.systemState().equals("OUT")?level*level:level;
            ship.setJitterUnder(this,com.fs.starfarer.api.impl.combat.MineStrikeStats.JITTER_UNDER_COLOR,jitter,11,0,3+25*jitter);
            ship.setJitter(this,com.fs.starfarer.api.impl.combat.MineStrikeStats.JITTER_COLOR,jitter,4,0,25*jitter);
        }else if(v.systemId().equals("acausaldisruptor")||v.systemId().equals("chiral_figment")){
            boolean acausal=v.systemId().equals("acausaldisruptor");float jitter=v.systemState().equals("OUT")?level*level:level,range=(acausal?50:25)*jitter;
            ship.setJitterUnder(this,acausal?ACAUSAL_UNDER:CHIRAL_UNDER,jitter,acausal?21:11,0,3+range);
            ship.setJitter(this,acausal?ACAUSAL_OVER:CHIRAL_OVER,jitter,4,0,range);
        }else if(v.systemId().equals("energy_lash")){
            if(v.systemState().equals("IN")||v.systemState().equals("OUT"))
                ship.setJitter(this,LASH_COLOR,level,5,0,3+(v.systemState().equals("IN")?(1-level*level)*150:0));
        }else if(lash){
            float jitter=.5f+.5f*level;if(v.systemState().equals("OUT"))jitter*=jitter;
            ship.setJitter(this,LASH_COLOR,jitter,1,0,4);
            jitterShields.putIfAbsent(ship,ship.isJitterShields());ship.setJitterShields(false);ship.setCircularJitter(true);
            if(v.systemId().equals("fragment_volley"))for(var weapon:weaponRoster.apply(ship))
                if(weapon!=null&&!weapon.hasAIHint(WeaponAPI.AIHints.PD)
                    &&!weapon.hasAIHint(WeaponAPI.AIHints.NO_MANUAL_FIRE)
                    &&weapon.getSpec()!=null&&weapon.getSpec().hasTag(com.fs.starfarer.api.impl.campaign.ids.Tags.FRAGMENT))weapon.setGlowAmount(level,FRAGMENT_COLOR);
        }else if(v.systemId().equals("nova_burst")){
            for(var weapon:weaponRoster.apply(ship))if(weapon!=null&&weapon.isDecorative()&&weapon.getSpec()!=null
                &&weapon.getSpec().hasTag(com.fs.starfarer.api.impl.campaign.ids.Tags.NOVA))weapon.forceShowBeamGlow();
        }else if(v.systemId().equals("recalldevice")){
            var wings=ship.getAllWings();if(wings!=null)for(var wing:wings)if(wing!=null&&wing.getWingMembers()!=null)
                for(var fighter:wing.getWingMembers())if(fighter!=null&&fighter.isAlive()&&!fighter.isHulk())
                    fighter.setJitter(this,com.fs.starfarer.api.impl.combat.RecallDeviceStats.JITTER_COLOR,level,10,0,level*25);
        }else if(Set.of("emp","empemitter","entropyamplifier","interdictor").contains(v.systemId())){
            // Resolved activation indicator only. Do not execute targeting/damage or attach gameplay plugins.
            ship.setJitter(this,EMP_COLOR,level,3,0,level*8);
        }
    }
    private static ShipSystemAPI.SystemState nativeState(String state){
        try{return ShipSystemAPI.SystemState.valueOf(state);}catch(IllegalArgumentException ex){return ShipSystemAPI.SystemState.IDLE;}
    }
    private static boolean isField(String id){return FIELD_IDS.contains(id);}
    void baseline(){flames.clear();}
    void cleanup(){
        for(var e:jitterShields.entrySet())try{e.getKey().setJitterShields(e.getValue());e.getKey().setCircularJitter(false);}catch(RuntimeException|LinkageError ignored){}
        jitterShields.clear();
        for(var e:saved.entrySet())try{var ship=e.getKey();var old=e.getValue();ship.setExtraAlphaMult(old.extra());ship.setExtraAlphaMult2(old.extra2());if(ship.getSpriteAPI()!=null&&old.hull()!=null)ship.getSpriteAPI().setColor(old.hull());
            ship.setDoNotRenderVentingAnimation(old.hideVent());
            if(ship.getFluxTracker()!=null){if(!old.venting()&&ship.getFluxTracker().isVenting())ship.getFluxTracker().stopVenting();}
            var engine=ship.getEngineController();
            if(engine!=null){
                var length=engine.getExtendLengthFraction();var width=engine.getExtendWidthFraction();var glow=engine.getExtendGlowFraction();
                if(length!=null&&width!=null&&glow!=null){
                    length.shift(this,length.getBase(),0,FLAME_RELEASE_SECONDS,1);
                    width.shift(this,width.getBase(),0,FLAME_RELEASE_SECONDS,1);
                    glow.shift(this,glow.getBase(),0,FLAME_RELEASE_SECONDS,1);
                }else engine.extendFlame(this,0,0,0);
                var flameColor=engine.getFlameColorShifter();
                if(flameColor!=null)flameColor.shift(this,flameColor.getBase(),0,FLAME_RELEASE_SECONDS,1);
            }
        }catch(RuntimeException|LinkageError ignored){}
        for(ShipAPI ship:drivenSystems)try{if(ship.getSystem()!=null)ship.getSystem().forceState(ShipSystemAPI.SystemState.IDLE,0);}catch(RuntimeException|LinkageError ignored){}
        for(ShipAPI ship:drivenPhases)try{if(ship.getPhaseCloak()!=null)ship.getPhaseCloak().forceState(ShipSystemAPI.SystemState.IDLE,0);}catch(RuntimeException|LinkageError ignored){}
        drivenPhases.clear();drivenSystems.clear();saved.clear();colors.clear();flames.clear();observedSystemIds.clear();
    }
}
