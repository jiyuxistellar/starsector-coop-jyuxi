package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import java.lang.reflect.*;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Runs the actual production replica path against counted API fixtures; not an FPS benchmark. */
public final class ReplicaWeaponRosterProbe {
    interface Call { Object invoke(String name,Object[] args); }
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type,Call call) {
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(self,m,args)-> {
            if(m.getDeclaringClass()==Object.class)return switch(m.getName()) {
                case "hashCode"->System.identityHashCode(self);case "equals"->self==args[0];case "toString"->type.getSimpleName();default->null;};
            Object value=call.invoke(m.getName(),args==null?new Object[0]:args);
            if(value!=null||!m.getReturnType().isPrimitive())return value;
            if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==float.class)return 0f;
            if(m.getReturnType()==int.class)return 0;if(m.getReturnType()==long.class)return 0L;return null;
        });
    }
    static final class Hull {
        final String id,member;
        final List<WeaponAPI> guns=new ArrayList<>();
        final List<Object> listeners=new ArrayList<>();
        void nativeStep(){for(var l:List.copyOf(listeners))if(l instanceof com.fs.starfarer.api.combat.listeners.AdvanceableListener step)step.advance(.016f);}
        final Vector2f position=new Vector2f(),velocity=new Vector2f();
        final Map<String,MutableStat> stats=new HashMap<>();
        final ShipAPI ship;
        int rosterReads,rosterEntries;float facing;
        Hull(int ordinal,int count){
            member="m"+ordinal;id=new CoopBattleEntityId("host","fleet-member:"+member).wireKey();
            var mutable=api(MutableShipStatsAPI.class,(m,a)->stats.computeIfAbsent(m,k->new MutableStat(1)));
            var flux=api(FluxTrackerAPI.class,(m,a)->m.equals("getMaxFlux")?1000f:null);
            ship=api(ShipAPI.class,(m,a)->switch(m){
                case "addListener"->{listeners.add(a[0]);yield null;}case "removeListener"->{listeners.remove(a[0]);yield null;}
                case "getFleetMemberId","getId"->member;case "getLocation"->position;case "getVelocity"->velocity;
                case "getMaxHitpoints","getMaxFlux"->1000f;case "getMutableStats"->mutable;case "getFluxTracker"->flux;
                case "getCollisionClass"->CollisionClass.SHIP;case "isAlive"->true;
                // Actual RC8 Ship.getAllWeapons creates a new list by scanning native modules.
                case "getAllWeapons"->{rosterReads++;rosterEntries+=guns.size();yield new ArrayList<>(guns);}
                case "getFacing"->facing;case "setFacing"->{facing=(float)a[0];yield null;}default->null;
            });
            for(int i=0;i<count;i++){
                String slotId="slot"+i;var slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?slotId:null);
                guns.add(api(WeaponAPI.class,(m,a)->switch(m){case "getSlot"->slot;case "getId"->"laser";case "getShip"->ship;case "getBeams"->List.of();default->null;}));
            }
        }
    }
    static CoopCombatAuthorityFrame frame(List<Hull> hulls,long tick){
        var entities=new ArrayList<CoopCombatAuthorityFrame.EntityState>();var weapons=new ArrayList<CoopCombatAuthorityFrame.WeaponState>();
        for(var h:hulls){entities.add(new CoopCombatAuthorityFrame.EntityState(h.id,"host",CoopSharedCombatFrame.EntityKind.SHIP,
            CoopSharedCombatFrame.Side.HOSTILE,"wolf","",0,0,0,0,0,0,1,0,0,true));
            for(int i=0;i<h.guns.size();i++)weapons.add(new CoopCombatAuthorityFrame.WeaponState(h.id,"slot"+i,"laser",0,-1,false,false));}
        return new CoopCombatAuthorityFrame("session","battle","host",tick,tick*48,entities,weapons,List.of(),List.of(),List.of());
    }
    static CombatEngineAPI engine(List<ShipAPI> ships){return api(CombatEngineAPI.class,(m,a)->switch(m){case "getShips"->ships;case "getProjectiles","getMissiles"->List.of();case "isEntityInPlay"->ships.contains(a[0]);default->null;});}
    static void require(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    static void topologyRefreshCheck(){
        var h=new Hull(0,1);var hulls=new ArrayList<Hull>();hulls.add(h);
        var ships=new ArrayList<ShipAPI>();ships.add(h.ship);
        var replica=new CoopCombatEngineReplica(engine(ships),"guest",r->{});
        replica.offer(frame(hulls,1),1000);replica.advance(1000);
        int[] newWrites={0};var slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?"slot0":null);
        var replacement=api(WeaponAPI.class,(m,a)->switch(m){
            case "getSlot"->slot;case "getId"->"laser";case "getBeams"->List.of();
            case "setForceNoFireOneFrame"->{newWrites[0]++;yield null;}default->null;
        });
        // Topology changes between native frames must be visible without an authority tick.
        h.guns.set(0,replacement);h.rosterReads=0;replica.advance(1016);h.nativeStep();
        require(newWrites[0]>0,"a newly replaced native weapon was not guarded on the next render");
        require(h.rosterReads>0,"weapon topology survived across frames without being re-read");
        var late=new Hull(1,1);ships.add(late.ship);hulls.add(late);
        replica.offer(frame(hulls,2),1032);replica.advance(1032);
        require(late.rosterReads>0,"newly deployed hull was not sampled");
        require(replica.statistics().contains("mapped=2"),"newly deployed hull did not reconcile");
        replica.cleanup();
        System.out.println("topologyRefresh=replaced-weapon-observed,next-frame-fresh,new-hull-mapped");
    }
    public static void main(String[] args){
        int size=args.length>0?Integer.parseInt(args[0]):40;var hulls=new ArrayList<Hull>();
        for(int i=0;i<size;i++)hulls.add(new Hull(i,12));
        var ships=hulls.stream().map(h->h.ship).toList();
        var replica=new CoopCombatEngineReplica(engine(ships),"guest",r->{});
        for(int i=0;i<6;i++){
            if(i%3==0)replica.offer(frame(hulls,1+i/3),1000+i*16);
            for(var h:hulls){h.rosterReads=0;h.rosterEntries=0;}
            replica.advance(1000+i*16);
            int calls=hulls.stream().mapToInt(h->h.rosterReads).sum(),entries=hulls.stream().mapToInt(h->h.rosterEntries).sum();
            System.out.println("frame="+i+" newAuthorityTick="+(i%3==0)+" hulls="+size+" rosterApiCalls="+calls+" copiedWeaponEntries="+entries);
        }
        System.out.println(replica.statistics());replica.cleanup();
        topologyRefreshCheck();
    }
}
