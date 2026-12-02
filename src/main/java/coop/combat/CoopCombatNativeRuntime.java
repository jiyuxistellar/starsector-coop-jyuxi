package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.awt.Color;
import java.util.*;

/** Resolved presentation channels; never fires weapons, invokes useSystem, or restores AI. */
final class CoopCombatNativeRuntime {
    // Adapted from BOCombatSynchronizer.parseShipFluxTrackerString and parseShipTargetString.
    // Finite authoritative overload time replaces the donor's Float.MAX_VALUE hold.
    record Flux(boolean overloaded,float remaining){Flux{if(!Float.isFinite(remaining)||remaining<0||remaining>3600)throw new IllegalArgumentException("overload time");}}
    record Target(boolean aimed,float x,float y,String entityId){Target{if(!Float.isFinite(x)||!Float.isFinite(y)||entityId==null||entityId.length()>2048)throw new IllegalArgumentException("target state");if(!entityId.isEmpty())CoopBattleEntityId.fromWireKey(entityId);}}
    static final Flux NORMAL=new Flux(false,0);
    static final Target NO_TARGET=new Target(false,0,0,"");
    record Limits(float hull,float flux){Limits{if(!Float.isFinite(hull)||!Float.isFinite(flux)||hull<0||flux<0||hull>1e9f||flux>1e9f)throw new IllegalArgumentException("ship limits");}}
    static final Limits NO_LIMITS=new Limits(0,0);
    static final String LIMIT_KEY="coop_replica_limits";
    static void applyLimits(ShipAPI ship,Limits limits){if(limits==null||limits.equals(NO_LIMITS))return;var stats=ship.getMutableStats();if(stats==null)return;
        if(limits.hull()>0){var stat=stats.getHullBonus();stat.unmodify(LIMIT_KEY);var spec=ship.getHullSpec();float base=spec==null?ship.getMaxHitpoints():stat.computeEffective(spec.getHitpoints());if(base>0)stat.modifyMult(LIMIT_KEY,limits.hull()/base);ship.setMaxHitpoints(limits.hull());}
        if(limits.flux()>0){var stat=stats.getFluxCapacity();stat.unmodify(LIMIT_KEY);float base=stat.getModifiedValue();if(base>0)stat.modifyMult(LIMIT_KEY,limits.flux()/base);}
    }
    record Attachment(String parent,float x,float y,float angle){Attachment{if(parent==null||parent.length()>2048||!Float.isFinite(x)||!Float.isFinite(y)||!Float.isFinite(angle)||Math.abs(x)>1e6||Math.abs(y)>1e6)throw new IllegalArgumentException("module attachment");if(!parent.isEmpty())CoopBattleEntityId.fromWireKey(parent);}}
    static final Attachment DETACHED=new Attachment("",0,0,0);
    static Attachment attachment(ShipAPI ship,java.util.function.Function<ShipAPI,String> identities){
        var parent=ship.getParentStation();if(parent==null||parent==ship||parent.getLocation()==null||ship.getLocation()==null)return DETACHED;
        String id=Objects.toString(identities.apply(parent),"");if(id.isEmpty())return DETACHED;
        double angle=Math.toRadians(-parent.getFacing());float dx=ship.getLocation().x-parent.getLocation().x,dy=ship.getLocation().y-parent.getLocation().y;
        return new Attachment(id,(float)(dx*Math.cos(angle)-dy*Math.sin(angle)),(float)(dx*Math.sin(angle)+dy*Math.cos(angle)),ship.getFacing()-parent.getFacing());
    }
    static CoopCombatVisualMotion.Pose compose(CoopCombatVisualMotion.Pose parent,Attachment a){double r=Math.toRadians(parent.facing());return new CoopCombatVisualMotion.Pose(parent.x()+(float)(a.x()*Math.cos(r)-a.y()*Math.sin(r)),parent.y()+(float)(a.x()*Math.sin(r)+a.y()*Math.cos(r)),parent.facing()+a.angle());}
    record Engine(boolean active,boolean disabled,float health){Engine{unit(health);}}
    record Weapon(String slot,float charge,int glow){Weapon{if(slot==null||slot.length()>256)throw new IllegalArgumentException("weapon slot");unit(charge);}}
    record State(int thrust,boolean flamedOut,String systemId,float cooldown,int ammo,float reload,
                 float phaseCooldown,int phaseAmmo,List<Engine> engines,List<Weapon> weapons,Flux flux,Target target,Limits limits,Attachment attachment,SystemTarget systemTarget){
        State(int thrust,boolean flamedOut,String systemId,float cooldown,int ammo,float reload,float phaseCooldown,int phaseAmmo,List<Engine> engines,List<Weapon> weapons,Flux flux,Target target,Limits limits,Attachment attachment){this(thrust,flamedOut,systemId,cooldown,ammo,reload,phaseCooldown,phaseAmmo,engines,weapons,flux,target,limits,attachment,SystemTarget.NONE);}
        State(int thrust,boolean flamedOut,String systemId,float cooldown,int ammo,float reload,float phaseCooldown,int phaseAmmo,List<Engine> engines,List<Weapon> weapons,Flux flux,Target target){this(thrust,flamedOut,systemId,cooldown,ammo,reload,phaseCooldown,phaseAmmo,engines,weapons,flux,target,NO_LIMITS,DETACHED);}
        State(int thrust,boolean flamedOut,String systemId,float cooldown,int ammo,float reload,float phaseCooldown,int phaseAmmo,List<Engine> engines,List<Weapon> weapons){this(thrust,flamedOut,systemId,cooldown,ammo,reload,phaseCooldown,phaseAmmo,engines,weapons,NORMAL,NO_TARGET);}
        State{Objects.requireNonNull(systemTarget);Objects.requireNonNull(limits);Objects.requireNonNull(attachment);Objects.requireNonNull(flux);Objects.requireNonNull(target);if(thrust<0||thrust>127||systemId==null||systemId.length()>160||!Float.isFinite(cooldown)||cooldown<0||cooldown>86400||!Float.isFinite(phaseCooldown)||phaseCooldown<0||phaseCooldown>86400||ammo<0||phaseAmmo<0)throw new IllegalArgumentException("native runtime bounds");unit(reload);engines=List.copyOf(engines);weapons=List.copyOf(weapons);if(engines.size()>256||weapons.size()>512)throw new IllegalArgumentException("native runtime count");}
    }
    record SystemTarget(boolean active,float x,float y,String lock,float remaining,int color,boolean emitting){
        SystemTarget(boolean active,float x,float y,String lock,float remaining,int color){this(active,x,y,lock,remaining,color,active);}
        static final SystemTarget NONE=new SystemTarget(false,0,0,"",0,0);
        SystemTarget{if(lock==null||lock.length()>2048||!Float.isFinite(x)||!Float.isFinite(y)||!Float.isFinite(remaining)||remaining<0||remaining>3600)throw new IllegalArgumentException("system target");if(!lock.isEmpty())CoopBattleEntityId.fromWireKey(lock);}
    }
    private static SystemTarget captureSystemTarget(ShipAPI ship,java.util.function.Function<ShipAPI,String> identities){
        var system=ship.getSystem();if(system==null||!"mote_control".equals(system.getId()))return SystemTarget.NONE;
        try{
            var engine=com.fs.starfarer.api.Global.getCombatEngine();if(engine==null||engine.getCustomData()==null)return SystemTarget.NONE;
            // Read existing native data only. getSharedData() would create/mutate it during capture.
            var data=engine.getCustomData().get(ship+"_mote_AI_shared");
            if(!(data instanceof com.fs.starfarer.api.impl.combat.MoteControlScript.SharedMoteAIData mote)||mote.attractorRemaining<=0||mote.attractorTarget==null)return SystemTarget.NONE;
            var at=mote.attractorLock==null?mote.attractorTarget:mote.attractorLock.getLocation();if(at==null)return SystemTarget.NONE;
            String lock=mote.attractorLock==null?"":Objects.toString(identities.apply(mote.attractorLock),"");
            return new SystemTarget(true,at.x,at.y,lock,Math.min(3600,mote.attractorRemaining),com.fs.starfarer.api.impl.combat.MoteControlScript.getEMPColor(ship).getRGB(),system.getEffectLevel()==1f);
        }catch(RuntimeException|LinkageError ex){return SystemTarget.NONE;}
    }
    private static final ShipCommand[] PROPULSION={ShipCommand.ACCELERATE,ShipCommand.ACCELERATE_BACKWARDS,ShipCommand.DECELERATE,ShipCommand.TURN_LEFT,ShipCommand.TURN_RIGHT,ShipCommand.STRAFE_LEFT,ShipCommand.STRAFE_RIGHT};
    // BOCombatUtils.engineControllerSetCommands: keep every native directional thruster alive between packets.
    static boolean authorizedPropulsion(ShipCommand command,State state){if(state==null||state.flamedOut())return false;for(int n=0;n<PROPULSION.length;n++)if(PROPULSION[n]==command)return (state.thrust()&(1<<n))!=0;return false;}
    static void drivePropulsion(ShipAPI ship,State state){if(state==null||state.flamedOut())return;for(int n=0;n<PROPULSION.length;n++)if((state.thrust()&(1<<n))!=0)ship.giveCommand(PROPULSION[n],null,0);}
    static float unit(float f){if(!Float.isFinite(f)||f<0||f>1)throw new IllegalArgumentException("native fraction");return f;}
    static float clamp(float f){return Float.isFinite(f)?Math.max(0,Math.min(1,f)):0;}
    static State capture(ShipAPI ship){return capture(ship,s->"");}
    static State capture(ShipAPI ship,java.util.function.Function<ShipAPI,String> identities){
        var guns=ship.getAllWeapons();
        return capture(ship,identities,guns==null?List.of():guns);
    }
    static State capture(ShipAPI ship,java.util.function.Function<ShipAPI,String> identities,List<WeaponAPI> sampledWeapons){
        var e=ship.getEngineController();var system=ship.getSystem();var phase=ship.getPhaseCloak();int mask=0;
        var engines=new ArrayList<Engine>();var weapons=new ArrayList<Weapon>();
        if(e!=null){boolean[] flags={e.isAccelerating(),e.isAcceleratingBackwards(),e.isDecelerating(),e.isTurningLeft(),e.isTurningRight(),e.isStrafingLeft(),e.isStrafingRight()};for(int i=0;i<flags.length;i++)if(flags[i])mask|=1<<i;
            var sampledEngines=e.getShipEngines();if(sampledEngines!=null)for(var engine:sampledEngines){if(engines.size()==256)break;engines.add(new Engine(engine.isActive(),engine.isDisabled(),engine.getMaxHitpoints()>0?clamp(engine.getHitpoints()/engine.getMaxHitpoints()):1));}}
        for(var w:sampledWeapons){if(weapons.size()==512)break;if(w.getSlot()!=null){Color c=w.getSpec()==null?null:w.getSpec().getGlowColor();weapons.add(new Weapon(w.getSlot().getId(),clamp(w.getChargeLevel()),c==null?0xffffffff:c.getRGB()));}}
        var tracker=ship.getFluxTracker();var mouse=ship.getMouseTarget();var locked=ship.getShipTarget();
        String target=locked==null?"":Objects.toString(identities.apply(locked),"");
        var flux=new Flux(tracker!=null&&tracker.isOverloaded(),tracker==null||!tracker.isOverloaded()?0:Math.max(0,Math.min(3600,tracker.getOverloadTimeRemaining())));
        var aim=new Target(mouse!=null,mouse==null?0:mouse.x,mouse==null?0:mouse.y,target);
        return new State(mask,e!=null&&e.isFlamedOut(),system==null?"":Objects.toString(system.getId(),""),system==null?0:Math.max(0,system.getCooldownRemaining()),system==null?0:Math.max(0,system.getAmmo()),system==null?0:clamp(system.getAmmoReloadProgress()),phase==null?0:Math.max(0,phase.getCooldownRemaining()),phase==null?0:Math.max(0,phase.getAmmo()),engines,weapons,flux,aim,new Limits(Math.max(0,ship.getMaxHitpoints()),Math.max(0,ship.getMaxFlux())),attachment(ship,identities),captureSystemTarget(ship,identities));
    }
    static void write(CoopCombatAuthorityFrameBinary.Output o,State s){
        o.writeBoolean(s!=null);if(s==null)return;
        o.writeByte(s.thrust()|(s.flamedOut()?128:0));o.string(s.systemId());o.writeFloat(s.cooldown());o.count(s.ammo());o.writeFloat(s.reload());o.writeFloat(s.phaseCooldown());o.count(s.phaseAmmo());
        o.count(s.engines().size());for(var e:s.engines()){o.writeByte((e.active()?1:0)|(e.disabled()?2:0));o.writeFloat(e.health());}
        o.count(s.weapons().size());for(var w:s.weapons()){o.string(w.slot());o.writeFloat(w.charge());o.writeInt(w.glow());}
        o.writeBoolean(s.flux().overloaded());o.writeFloat(s.flux().remaining());o.writeBoolean(s.target().aimed());
        if(s.target().aimed()){o.writeFloat(s.target().x());o.writeFloat(s.target().y());}o.string(s.target().entityId());o.writeFloat(s.limits().hull());o.writeFloat(s.limits().flux());o.string(s.attachment().parent());o.writeFloat(s.attachment().x());o.writeFloat(s.attachment().y());o.writeFloat(s.attachment().angle());
        var target=s.systemTarget();o.writeBoolean(target.active());if(target.active()){o.writeFloat(target.x());o.writeFloat(target.y());o.string(target.lock());o.writeFloat(target.remaining());o.writeInt(target.color());o.writeBoolean(target.emitting());}
    }
    static State read(CoopCombatAuthorityFrameBinary.Input i){
        if(!i.bool())return null;int mask=i.readUnsignedByte();String system=i.string();float cool=i.readFloat();int ammo=i.count();float reload=i.readFloat(),phase=i.readFloat();int phaseAmmo=i.count();
        int n=i.count();if(n>256)throw new IllegalArgumentException("engine count");var engines=new ArrayList<Engine>();for(int j=0;j<n;j++){int flags=i.readUnsignedByte();if(flags>3)throw new IllegalArgumentException("engine flags");engines.add(new Engine((flags&1)!=0,(flags&2)!=0,i.readFloat()));}
        n=i.count();if(n>512)throw new IllegalArgumentException("weapon count");var weapons=new ArrayList<Weapon>();for(int j=0;j<n;j++)weapons.add(new Weapon(i.string(),i.readFloat(),i.readInt()));
        var flux=new Flux(i.bool(),i.readFloat());boolean aimed=i.bool();float x=aimed?i.readFloat():0,y=aimed?i.readFloat():0;var target=new Target(aimed,x,y,i.string());
        var limits=new Limits(i.readFloat(),i.readFloat());var attachment=new Attachment(i.string(),i.readFloat(),i.readFloat(),i.readFloat());
        // Optional tail lives at the end of the bounded native-runtime record. Old records remain readable.
        var systemTarget=SystemTarget.NONE;
        if(i.available()>0&&i.bool()){float sx=i.readFloat(),sy=i.readFloat();String lock=i.string();float remaining=i.readFloat();int color=i.readInt();boolean emitting=i.available()>0&&i.bool();systemTarget=new SystemTarget(true,sx,sy,lock,remaining,color,emitting);}
        return new State(mask&127,(mask&128)!=0,system,cool,ammo,reload,phase,phaseAmmo,engines,weapons,flux,target,limits,attachment,systemTarget);
    }
    static void apply(ShipAPI ship,State s){apply(ship,s,id->null,false);}
    static void apply(ShipAPI ship,State s,java.util.function.Function<String,ShipAPI> targets,boolean mirrorTarget){
        if(s==null)return;
        // Resolve once per ship, rather than scanning all native weapons for every slot.
        // The replica supplies its lifecycle-scoped topology cache on the hot path.
        var slots=new HashMap<String,WeaponAPI>();
        var weapons=ship.getAllWeapons();
        if(weapons!=null)for(var weapon:weapons)if(weapon!=null&&weapon.getSlot()!=null)
            slots.putIfAbsent(weapon.getSlot().getId(),weapon);
        apply(ship,s,targets,mirrorTarget,slots);
    }
    static void apply(ShipAPI ship,State s,java.util.function.Function<String,ShipAPI> targets,boolean mirrorTarget,Map<String,WeaponAPI> slots){
        apply(ship,s,targets,mirrorTarget,slots,rgba->new Color(rgba,true));
    }
    static void apply(ShipAPI ship,State s,java.util.function.Function<String,ShipAPI> targets,boolean mirrorTarget,
            Map<String,WeaponAPI> slots,java.util.function.IntFunction<Color> colors){
        apply(ship,s,targets,mirrorTarget,slots,colors,true);
    }
    static void apply(ShipAPI ship,State s,java.util.function.Function<String,ShipAPI> targets,boolean mirrorTarget,
            Map<String,WeaponAPI> slots,java.util.function.IntFunction<Color> colors,boolean driveCommands){
        if(s==null)return;
        var tracker=ship.getFluxTracker();
        if(tracker!=null){
            if(s.flux().overloaded()){
                if(tracker.isVenting())tracker.stopVenting();
                if(!tracker.isOverloaded())tracker.forceOverload(Math.max(.01f,s.flux().remaining()));
                else {tracker.setOverloadDuration(Math.max(.01f,s.flux().remaining()));tracker.setOverloadProgress(0f);}
            }else if(tracker.isOverloaded())tracker.stopOverload();
        }
        // Never overwrite the local pilot's mouse/lock input with delayed authority output.
        if(mirrorTarget){var t=s.target();if(t.aimed()&&ship.getMouseTarget()!=null)ship.getMouseTarget().set(t.x(),t.y());
            ShipAPI locked=t.entityId().isEmpty()?null:targets.apply(t.entityId());ship.setShipTarget(locked);}
        var e=ship.getEngineController();
        if(e!=null){if(mirrorTarget&&s.flamedOut()&&!e.isFlamedOut())e.forceFlameout();
            if(mirrorTarget&&driveCommands)drivePropulsion(ship,s);
            var list=e.getShipEngines();if(list!=null&&list.size()==s.engines().size())for(int n=0;n<list.size();n++){
                var engine=list.get(n);var remote=s.engines().get(n);
                if(remote.disabled()&&!engine.isDisabled())engine.disable();else if(!remote.disabled()&&engine.isDisabled()&&!engine.isPermanentlyDisabled())engine.repair();
                engine.setHitpoints(engine.getMaxHitpoints()*remote.health());
                // Ordinary flames are generated by native directional commands, not an all-engines-on override.
                if(engine.getEngineSlot()!=null&&(engine.isSystemActivated()||remote.disabled()||s.flamedOut()))e.setFlameLevel(engine.getEngineSlot(),remote.active()&&!remote.disabled()&&!s.flamedOut()?1f:0f);
            }}
        var system=ship.getSystem();if(system!=null&&s.systemId().equals(system.getId())){
            if(system.getMaxAmmo()>0)system.setAmmo(Math.min(system.getMaxAmmo(),s.ammo()));system.setCooldownRemaining(CoopCombatHudValues.cooldown(s.cooldown(),system.getCooldown()));system.setAmmoReloadProgress(s.reload());}
        var phase=ship.getPhaseCloak();if(phase!=null){if(phase.getMaxAmmo()>0)phase.setAmmo(Math.min(phase.getMaxAmmo(),s.phaseAmmo()));phase.setCooldownRemaining(CoopCombatHudValues.cooldown(s.phaseCooldown(),phase.getCooldown()));}
        for(var w:s.weapons()){var weapon=slots.get(w.slot());if(weapon!=null)weapon.setGlowAmount(w.charge(),colors.apply(w.glow()));}
    }
}
