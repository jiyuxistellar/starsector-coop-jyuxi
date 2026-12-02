package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.ProjectileSpawnType;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;
import org.lwjgl.util.vector.Vector2f;

/** Calls actual NativeWeapons.observe. Counts geometry reads, not native FPS. */
public final class RayShieldFrameProbe {
    @SuppressWarnings("unchecked") static <T> T api(Class<T> type, BiFunction<String,Object[],Object> answer) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p,m,a) -> {
            if (m.getName().equals("equals")) return p == a[0];
            if (m.getName().equals("hashCode")) return System.identityHashCode(p);
            Object value = answer.apply(m.getName(), a == null ? new Object[0] : a);
            if (value != null || !m.getReturnType().isPrimitive() || m.getReturnType() == void.class) return value;
            if (m.getReturnType() == boolean.class) return false;
            if (m.getReturnType() == float.class) return 0f;
            if (m.getReturnType() == double.class) return 0d;
            if (m.getReturnType() == long.class) return 0L;
            return 0;
        });
    }
    static final class Target {
        final Vector2f center = new Vector2f(1000,0);
        float radius = 20;
        int centerReads, radiusReads, arcReads, owner = 1;
        boolean arc = true, failNextCenter, failNextRadius, alive = true, phased, hulk, on = true;
        Vector2f lastArcPoint;
        CollisionClass collision = CollisionClass.SHIP;
        ShieldAPI shield = api(ShieldAPI.class,(m,a)->switch(m) {
            case "isOn" -> on;
            case "getLocation" -> { centerReads++; if(failNextCenter){failNextCenter=false;throw new IllegalStateException("injected shield transition");} yield new Vector2f(center); }
            case "getRadius" -> { radiusReads++; if(failNextRadius){failNextRadius=false;throw new IllegalStateException("injected radius transition");} yield radius; }
            case "isWithinArc" -> { arcReads++; lastArcPoint=new Vector2f((Vector2f)a[0]); yield arc; }
            default -> null;
        });
        final ShipAPI ship = api(ShipAPI.class,(m,a)->switch(m) {
            case "isAlive" -> alive;
            case "isPhased" -> phased;
            case "isHulk" -> hulk;
            case "getOwner" -> owner;
            case "getShield" -> shield;
            case "getCollisionClass" -> collision;
            default -> null;
        });
    }
    static final class Rig implements AutoCloseable {
        final List<Target> targets = new ArrayList<>();
        final List<DamagingProjectileAPI> rays = new ArrayList<>();
        final List<Vector2f> heads = new ArrayList<>();
        final List<Vector2f> tails = new ArrayList<>();
        final List<String> effects = new ArrayList<>();
        Runnable onEffect = () -> {};
        final Set<CombatEntityAPI> removed = Collections.newSetFromMap(new IdentityHashMap<>());
        final CombatEngineAPI engine;
        ShipAPI source;
        final CoopCombatNativeWeapons nativeWeapons;
        Rig(int shots,int hulls) {
            for(int i=0;i<hulls;i++)targets.add(new Target());
            source=api(ShipAPI.class,(m,a)->m.equals("isAlive")?true:null);
            for(int i=0;i<shots;i++) {
                var head = new Vector2f(1,0); heads.add(head);
                var tail = new Vector2f(0,0); tails.add(tail);
                rays.add(api(DamagingProjectileAPI.class,(m,a)->switch(m) {
                    case "getLocation" -> head;
                    case "getTailEnd" -> tail;
                    case "getSource" -> source;
                    case "getSpawnType" -> ProjectileSpawnType.BEAM;
                    case "getProjectileSpecId" -> "test-ray";
                    default -> null;
                }));
            }
            var ships=targets.stream().map(t->t.ship).toList();
            engine=api(CombatEngineAPI.class,(m,a)->switch(m) {
                case "getShips" -> ships;
                case "getProjectiles" -> rays;
                case "getMissiles" -> List.of();
                case "isEntityInPlay" -> !removed.contains(a[0]);
                case "removeEntity" -> { removed.add((CombatEntityAPI)a[0]); yield null; }
                case "addHitParticle", "addSmoothParticle" -> {
                    var at=(Vector2f)a[0]; effects.add(m+":"+Float.floatToIntBits(at.x)+":"+Float.floatToIntBits(at.y));
                    if(m.equals("addHitParticle"))onEffect.run();yield null;
                }
                default -> null;
            });
            nativeWeapons=new CoopCombatNativeWeapons(engine,s->true,s->false,()->0);
        }
        int centers(){return targets.stream().mapToInt(t->t.centerReads).sum();}
        int radii(){return targets.stream().mapToInt(t->t.radiusReads).sum();}
        public void close(){nativeWeapons.cleanup();}
    }
    public static void main(String[] args) {
        System.out.println("nativeWeaponsArtifact="+CoopCombatNativeWeapons.class.getProtectionDomain().getCodeSource().getLocation());
        try(var rig=new Rig(64,128)) {
            rig.nativeWeapons.observe(1000);
            System.out.println("rays=64 hulls=128 callback=1 shieldCenterReads="+rig.centers()+" shieldRadiusReads="+rig.radii()+" removed="+rig.removed.size());
            for(var h:rig.heads)h.x=2;
            int prior=rig.centers(); rig.nativeWeapons.observe(1016);
            System.out.println("rays=64 hulls=128 callback=2 shieldCenterReads="+(rig.centers()-prior)+" removed="+rig.removed.size());
        }
        try(var rig=new Rig(64,128)) {
            for(var target:rig.targets){target.center.x=.5f;target.radius=.1f;}
            rig.nativeWeapons.observe(1000);
            System.out.println("allContact rays=64 hulls=128 shieldCenterReads="+rig.centers()+" shieldRadiusReads="+rig.radii()+" removed="+rig.removed.size()+" visualEvents="+rig.effects.size());
        }
    }
}
