package coop.combat;

import com.fs.starfarer.api.combat.ShipAPI;
import java.util.IdentityHashMap;
import java.util.Objects;

/** Source-to-source discontinuities, never a comparison against a lagging client's displayed position. */
final class CoopCombatDiscontinuities {
    private static final class Track {
        CoopCombatSnapshotBuffer.MotionSample sample;String system="",state="IDLE";int ammo=-1;float cooldown,scale=1;long armedUntil=-1;
    }
    private final IdentityHashMap<ShipAPI,Track> tracks=new IdentityHashMap<>();
    boolean observe(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,CoopCombatAuthorityFrame.ShipState detail,
                    CoopCombatNativeRuntime.State runtime,float scale){
        if(sample==null)return false;
        var t=tracks.get(ship);if(t==null){if(tracks.size()>=4096)return false;t=new Track();tracks.put(ship,t);}
        if(t.sample!=null&&sample.tick()<=t.sample.tick())return false;
        var v=detail==null?null:detail.visual();String system=v==null?"":v.systemId(),state=v==null?"IDLE":v.systemState();
        int ammo=runtime==null?-1:runtime.ammo();float cooldown=runtime==null?0:runtime.cooldown();
        boolean active=state.equals("IN")||state.equals("ACTIVE")||state.equals("OUT");
        boolean activation=system.equals(t.system)&&(ammo>=0&&t.ammo>=0&&ammo<t.ammo||cooldown>t.cooldown+.25f
                ||active&&(t.state.equals("IDLE")||t.state.equals("COOLDOWN")));
        float range=activation||sample.simulationMillis()<=t.armedUntil?teleportRange(ship,system):0;boolean jump=false;
        if(t.sample!=null){
            var a=t.sample.state();var b=sample.state();long gap=sample.simulationMillis()-t.sample.simulationMillis();
            boolean continuous=a.entityId().equals(b.entityId())&&a.ownerPlayerId().equals(b.ownerPlayerId())&&a.kind()==b.kind()&&gap>=0&&gap<=1000
                    &&sample.receivedAt()>=t.sample.receivedAt()&&sample.receivedAt()-t.sample.receivedAt()<=1000;
            if(!continuous)t.armedUntil=-1;
            else{
                if(range>0&&activation)t.armedUntil=sample.simulationMillis()+500;
                double seconds=gap/1000.0;
                double dx=b.x()-a.x()-(a.velocityX()*t.scale+b.velocityX()*scale)*.5*seconds;
                double dy=b.y()-a.y()-(a.velocityY()*t.scale+b.velocityY()*scale)*.5*seconds;
                double innovation=Math.hypot(dx,dy);
                jump=innovation>600||range>0&&sample.simulationMillis()<=t.armedUntil&&innovation>Math.max(32,Math.min(120,range*.25));
                if(jump)t.armedUntil=-1;
            }
        }
        t.sample=sample;t.system=system;t.state=state;t.ammo=ammo;t.cooldown=cooldown;t.scale=scale;return jump;
    }
    private static float teleportRange(ShipAPI ship,String id){
        try{var system=ship.getSystem();if(system==null||!Objects.equals(system.getId(),id))return 0;var spec=system.getSpecAPI();if(spec==null||spec.getSpecJson()==null)return 0;
            String type=spec.getSpecJson().optString("type","");if(!type.equals("DISPLACER")&&!type.equals("TELEPORTER"))return 0;
            float range=spec.getRange(ship.getMutableStats());return Float.isFinite(range)&&range>0?range:0;
        }catch(RuntimeException|LinkageError ex){return 0;}
    }
    void forget(ShipAPI ship){tracks.remove(ship);}void clear(){tracks.clear();}
}
