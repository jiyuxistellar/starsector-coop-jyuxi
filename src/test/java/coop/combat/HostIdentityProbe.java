package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.CombatListenerManagerAPI;
import com.fs.starfarer.api.combat.listeners.DamageListener;
import java.lang.reflect.*;
import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.lwjgl.util.vector.Vector2f;

/** Actual production host capture/observation path with API-shaped, counted fixtures. No FPS test. */
public final class HostIdentityProbe {
    interface Call {Object invoke(String method,Object[] args);}
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type,Call call){return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(self,m,args)->{
        if(m.getDeclaringClass()==Object.class)return switch(m.getName()){case "hashCode"->System.identityHashCode(self);case "equals"->self==args[0];case "toString"->type.getSimpleName();default->null;};
        Object value=call.invoke(m.getName(),args==null?new Object[0]:args);if(value!=null||!m.getReturnType().isPrimitive())return value;
        if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==float.class)return 0f;if(m.getReturnType()==double.class)return 0d;if(m.getReturnType()==int.class)return 0;if(m.getReturnType()==long.class)return 0L;return null;
    });}
    static volatile Object sink;
    static final class Rig implements AutoCloseable {
        final List<ShipAPI> ships=new ArrayList<>();final List<DamagingProjectileAPI> shots=new ArrayList<>();
        final AtomicInteger mapperCalls=new AtomicInteger(),memberReads=new AtomicInteger();
        final CoopCombatAuthorityCapture capture=new CoopCombatAuthorityCapture();
        final Map<ShipAPI,String> owners=new IdentityHashMap<>();
        final List<DamageListener> damageListeners=new ArrayList<>();
        boolean failDetails,localOnly,malformedOwner;
        final CombatEngineAPI engine;
        final Function<ShipAPI,String> mapper=ship->{mapperCalls.incrementAndGet();String member=ship.getFleetMemberId();return localOnly?null:malformedOwner?"malformed":new CoopBattleEntityId(owners.get(ship),"owner-member:"+member).wireKey();};
        Rig(int hulls,int shotsPerHull){
            for(int i=0;i<hulls;i++){
                String member="member-"+i;var at=new Vector2f(i,0);var vel=new Vector2f(10,0);
                var ship=api(ShipAPI.class,(m,a)->switch(m){
                    case "getFleetMemberId"->{memberReads.incrementAndGet();yield member;}case "getId"->member;
                    case "getLocation"->at;case "getVelocity"->vel;case "getAllWeapons"->List.of();
                    case "getVariant"->{if(failDetails)throw new IllegalStateException("injected native detail failure");yield null;}
                    case "getMaxHitpoints","getMaxFlux","getHitpoints"->1000f;case "getHullLevel"->1f;
                    case "getCurrentCR"->.7f;case "getAlphaMult","getExtraAlphaMult","getExtraAlphaMult2"->1f;
                    case "isAlive"->true;default->null;
                });ships.add(ship);owners.put(ship,"guest");
                for(int j=0;j<shotsPerHull;j++){
                    var position=new Vector2f(i,j);var velocity=new Vector2f(100,0);
                    shots.add(api(DamagingProjectileAPI.class,(m,a)->switch(m){case "getSource"->ship;case "getLocation"->position;case "getVelocity"->velocity;case "getProjectileSpecId"->"bullet";default->null;}));
                }
            }
            var listeners=api(CombatListenerManagerAPI.class,(m,a)->switch(m){case "addListener"->{damageListeners.add((DamageListener)a[0]);yield null;}case "hasListener"->damageListeners.contains(a[0]);case "removeListener"->{damageListeners.remove(a[0]);yield null;}default->null;});
            engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getShips"->ships;case "getProjectiles"->shots;case "getMissiles","getBeams"->List.of();case "getListenerManager"->listeners;default->null;});
        }
        CoopCombatAuthorityFrame frame(long tick){return capture.capture(engine,"session","battle","host",tick,mapper,1000+tick*33);}
        void clearCounters(){mapperCalls.set(0);memberReads.set(0);}
        public void close(){capture.cleanup(engine);}
    }
    public static void main(String[] args){
        try(var r=new Rig(20,10)){
            var initial=r.frame(1);r.clearCounters();r.capture.observeProjectiles(r.engine);
            System.out.println("observation hulls=20 projectiles=200 mapperCalls="+r.mapperCalls+" nativeMemberReads="+r.memberReads);
            r.clearCounters();var next=r.frame(2);
            System.out.println("capture hulls="+next.shipStates().size()+" entities="+next.entities().size()+" mapperCalls="+r.mapperCalls+" nativeMemberReads="+r.memberReads);
            System.out.println("sampleWireSha256="+digest(next.encodeBody()));
            require(next.entities().stream().filter(s->s.kind()==CoopSharedCombatFrame.EntityKind.SHIP).allMatch(s->s.ownerPlayerId().equals("guest")),"remote owners lost");
            require(next.entities().stream().filter(s->s.kind()==CoopSharedCombatFrame.EntityKind.PROJECTILE).allMatch(s->CoopBattleEntityId.fromWireKey(s.sourceEntityId()).playerId().equals("guest")),"projectile source identities lost");
            // Ownership can change between callbacks; never retain an earlier sample's result.
            r.owners.replaceAll((ship,old)->"another");r.clearCounters();var changed=r.frame(3);
            require(changed.entities().stream().filter(s->s.kind()==CoopSharedCombatFrame.EntityKind.SHIP).allMatch(s->s.ownerPlayerId().equals("another")),"owner mapping was stale across callbacks");
            System.out.println("ownershipRefresh=all20-current sourceIds="+changed.entities().stream().filter(s->s.kind()==CoopSharedCombatFrame.EntityKind.SHIP).map(CoopCombatAuthorityFrame.EntityState::entityId).distinct().count());
        }
        allocationProbe();
    }
    static String digest(String text){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}}
    static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
    static void allocationProbe(){
        var mx=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();mx.setThreadAllocatedMemoryEnabled(true);long thread=Thread.currentThread().getId();
        try(var r=new Rig(20,10)){
            long tick=1;r.frame(tick++);for(int i=0;i<600;i++){r.capture.observeProjectiles(r.engine);sink=r.frame(tick++);}
            int samples=1000;long before=mx.getThreadAllocatedBytes(thread),start=System.nanoTime();
            for(int i=0;i<samples;i++){r.capture.observeProjectiles(r.engine);sink=r.frame(tick++);}
            long elapsed=System.nanoTime()-start,allocated=mx.getThreadAllocatedBytes(thread)-before;
            System.out.println("hostPair samples="+samples+" allocatedBytes="+allocated+" bytesPerObserveCapturePair="+(allocated/samples)+" nanosPerPair="+(elapsed/samples));
        }
    }
}
