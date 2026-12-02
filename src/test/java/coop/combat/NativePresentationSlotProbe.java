package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import java.lang.management.ManagementFactory;
import java.lang.reflect.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.*;
import org.json.JSONObject;
import org.lwjgl.util.vector.Vector2f;

/** Actual presentation path, counted API topology and cosmetic outputs; not native FPS. */
public final class NativePresentationSlotProbe {
    enum Mode { DEFAULT, LEGACY, STABLE_LEGACY, FRAME }
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type,BiFunction<String,Object[],Object> answer){
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
            if(m.getName().equals("equals"))return p==a[0];if(m.getName().equals("hashCode"))return System.identityHashCode(p);
            Object value=answer.apply(m.getName(),a==null?new Object[0]:a);
            if(value!=null||!m.getReturnType().isPrimitive()||m.getReturnType()==void.class)return value;
            if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==float.class)return 0f;
            if(m.getReturnType()==double.class)return 0d;if(m.getReturnType()==long.class)return 0L;return 0;
        });
    }
    static final class Gun {
        final String slot,id;final WeaponAPI api;int writes;boolean beam;
        Gun(String slot,String id){this.slot=slot;this.id=id;
            var mount=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?slot:null);
            api=api(WeaponAPI.class,(m,a)->switch(m){case "getSlot"->mount;case "getId"->id;case "isBeam"->beam;
                case "getBeams"->List.of();case "getLocation"->new Vector2f();
                default->{if(m.startsWith("set"))writes++;yield null;}
            });
        }
    }
    static final class Hull {
        final String id;final List<Gun> guns=new ArrayList<>();final ShipAPI ship;
        long nativeReads,topologyGets;int failReads;boolean nullRoster;
        Hull(String name,int count){id=new CoopBattleEntityId("host","fleet-member:"+name).wireKey();
            for(int i=0;i<count;i++)guns.add(new Gun("slot"+i,"weapon-slot"+i));
            ship=api(ShipAPI.class,(m,a)->switch(m){
                case "getAllWeapons"->{nativeReads++;if(failReads-->0)throw new IllegalStateException("injected roster failure");
                    if(nullRoster)yield null;
                    // Match the native API's fresh roster copy; count reads of that returned list.
                    var copy=new ArrayList<WeaponAPI>();for(var gun:guns)copy.add(gun==null?null:gun.api);
                    yield new AbstractList<WeaponAPI>(){public int size(){return copy.size();}public WeaponAPI get(int i){topologyGets++;return copy.get(i);}};
                }
                case "getLocation","getVelocity"->new Vector2f();case "isAlive"->true;default->null;
            });
        }
    }
    static final class Rig implements AutoCloseable {
        final Map<String,Hull> hulls=new LinkedHashMap<>();
        final IdentityHashMap<ShipAPI,List<WeaponAPI>> frameRosters=new IdentityHashMap<>();
        final Set<Object> present=Collections.newSetFromMap(new IdentityHashMap<>());
        final List<String> outputs=new ArrayList<>();final List<WeaponAPI> spawnedWith=new ArrayList<>();
        final CoopCombatNativePresentation presentation;final Mode mode;
        IntConsumer onSpawn=n->{};Runnable onMuzzle=()->{};long samplerCalls;int spawnCount,muzzleCount;
        boolean frameContractAvailable;final IdentityHashMap<ShipAPI,String> names=new IdentityHashMap<>();
        Rig(Mode mode,Hull... initial){this.mode=mode;for(var h:initial){hulls.put(h.id,h);names.put(h.ship,h.id);}
            var engine=api(CombatEngineAPI.class,(m,a)->switch(m){
                case "getShips"->hulls.values().stream().map(h->h.ship).toList();
                case "getMissiles","getProjectiles"->List.of();case "isEntityInPlay"->present.contains(a[0]);
                case "removeEntity"->{present.remove(a[0]);yield null;}
                case "spawnProjectile"->{
                    spawnCount++;spawnedWith.add((WeaponAPI)a[1]);
                    var at=(Vector2f)a[3];outputs.add("spawn:"+names.get(a[0])+":"+((WeaponAPI)a[1]).getSlot().getId()+":"+a[2]+":"+Float.floatToIntBits(at.x)+":"+Float.floatToIntBits(at.y)+":"+a[4]);
                    onSpawn.accept(spawnCount);
                    var position=new Vector2f(at);var velocity=new Vector2f();
                    var projectile=api(DamagingProjectileAPI.class,(n,b)->switch(n){case "getLocation"->position;case "getVelocity"->velocity;default->null;});
                    present.add(projectile);yield projectile;
                }
                case "spawnMuzzleFlashOrSmoke"->{muzzleCount++;outputs.add("muzzle");onMuzzle.run();yield null;}
                case "applyDamage","spawnDamagingExplosion"->throw new AssertionError("presentation cannot deal damage");
                default->null;
            });
            presentation=new CoopCombatNativePresentation(engine,id->{var h=hulls.get(id);return h==null?null:h.ship;});
            Function<ShipAPI,List<WeaponAPI>> raw=ship->{samplerCalls++;return ship.getAllWeapons();};
            Function<ShipAPI,List<WeaponAPI>> snapshot=ship->{samplerCalls++;return frameRosters.computeIfAbsent(ship,s->s.getAllWeapons());};
            if(mode==Mode.LEGACY)presentation.setWeaponRosterSampler(raw);
            if(mode==Mode.STABLE_LEGACY)presentation.setWeaponRosterSampler(snapshot);
            if(mode==Mode.FRAME){
                // The same compiled fixture runs against the real pre-S13 JAR too. Only the new
                // explicit capability differs; its old fallback keeps identical stable input.
                try{var setter=CoopCombatNativePresentation.class.getDeclaredMethod("setFrameWeaponRosterSampler",Function.class);setter.invoke(presentation,snapshot);frameContractAvailable=true;}
                catch(NoSuchMethodException e){presentation.setWeaponRosterSampler(snapshot);}
                catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
            }
        }
        CoopCombatAuthorityFrame frame(long tick,int shots,boolean weapons){
            var first=hulls.values().iterator().next();var active=first.guns.stream().filter(Objects::nonNull).toList();
            var entities=new ArrayList<CoopCombatAuthorityFrame.EntityState>();
            for(int i=0;i<shots;i++){var gun=active.get(i%active.size());
                entities.add(new CoopCombatAuthorityFrame.EntityState("shot-"+tick+"-"+i,"",CoopSharedCombatFrame.EntityKind.PROJECTILE,CoopSharedCombatFrame.Side.HOSTILE,"projectile-spec","",i,0,100,0,0,0,0,0,0,true).withOrigin(first.id,gun.slot,gun.id));
            }
            var states=new ArrayList<CoopCombatAuthorityFrame.WeaponState>();
            if(weapons)for(var h:hulls.values())entities.add(new CoopCombatAuthorityFrame.EntityState(h.id,"host",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.HOSTILE,"wolf","",0,0,0,0,0,0,1,0,0,true));
            if(weapons)for(var h:hulls.values())for(var gun:h.guns)if(gun!=null)states.add(new CoopCombatAuthorityFrame.WeaponState(h.id,gun.slot,gun.id,0,-1,false,false));
            return new CoopCombatAuthorityFrame("session","battle","host",tick,tick*33,entities,states,List.of());
        }
        void offer(long tick,int shots,boolean weapons){presentation.offer(frame(tick,shots,weapons),1000+tick*33);}
        void advance(long now){frameRosters.clear();presentation.advance(now);}
        void resetCounters(){samplerCalls=0;for(var h:hulls.values()){h.nativeReads=0;h.topologyGets=0;}}
        public void close(){presentation.cleanup();}
    }
    static long allocated(){
        var bean=ManagementFactory.getThreadMXBean();
        if(bean instanceof com.sun.management.ThreadMXBean tracked&&tracked.isThreadAllocatedMemorySupported()){
            if(!tracked.isThreadAllocatedMemoryEnabled())tracked.setThreadAllocatedMemoryEnabled(true);
            return tracked.getThreadAllocatedBytes(Thread.currentThread().getId());
        }return -1;
    }
    static String digest(List<String> rows)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(String.join("\n",rows).getBytes(StandardCharsets.UTF_8)));}
    static JSONObject scenario(int shots,boolean weapons)throws Exception {
        var h=new Hull("dense",32);try(var rig=new Rig(Mode.FRAME,h)){
            rig.offer(1,shots,weapons);rig.resetCounters();long allocation=allocated();rig.advance(1033);long spent=allocated()-allocation;
            return new JSONObject().put("shots",shots).put("weaponStates",weapons?32:0).put("samplerCalls",rig.samplerCalls).put("nativeRosterReads",h.nativeReads).put("topologyListGets",h.topologyGets).put("spawnCount",rig.spawnCount).put("muzzleCount",rig.muzzleCount).put("outputSha256",digest(rig.outputs)).put("callerAllocatedBytes",spent);
        }
    }
    public static void main(String[] args)throws Exception {
        // Warm proxy/JIT/JSON-independent paths; allocation samples below exclude fixture construction.
        for(int i=0;i<12;i++){scenario(96,true);scenario(0,false);}
        var result=new JSONObject().put("nativePresentationCodeSource",CoopCombatNativePresentation.class.getProtectionDomain().getCodeSource().getLocation().toString()).put("slotIndexCodeSource",CoopCombatWeaponSlots.class.getProtectionDomain().getCodeSource().getLocation().toString());
        var rounds=new ArrayList<JSONObject>();for(int round=0;round<7;round++)rounds.add(new JSONObject().put("dense",scenario(96,true)).put("no-activity",scenario(0,false)).put("weapons-only",scenario(0,true)));
        result.put("rounds",rounds).put("scope","Actual presentation/slot index via counted native API proxies; operation counts and allocations, not native FPS");
        Files.writeString(Path.of(args[0]),result.toString(2)+"\n",StandardCharsets.UTF_8);System.out.println("probeResult="+args[0]);
    }
}
