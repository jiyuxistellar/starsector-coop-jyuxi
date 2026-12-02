package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.MissileAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShieldAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.combat.listeners.ApplyDamageResultAPI;
import com.fs.starfarer.api.combat.listeners.CombatListenerManagerAPI;
import com.fs.starfarer.api.combat.listeners.DamageListener;
import com.fs.starfarer.api.loading.MissileSpecAPI;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises the real capture adapter against API-shaped local engine proxies, without pretending they are a live game engine. */
class CoopCombatAuthorityCaptureTest {
    @Test
    void capturesResolvedShipWeaponAndProjectileStateFromCombatApi() {
        ShieldAPI shield = api(ShieldAPI.class, (m, a) -> switch (m.getName()) {
            case "isOn" -> true;
            default -> defaultValue(m.getReturnType());
        });
        ShipHullSpecAPI hull = api(ShipHullSpecAPI.class, (m, a) -> switch (m.getName()) {
            case "getHullId" -> "wolf";
            default -> defaultValue(m.getReturnType());
        });
        WeaponSlotAPI slot = api(WeaponSlotAPI.class, (m, a) -> switch (m.getName()) {
            case "getId" -> "WS 001";
            default -> defaultValue(m.getReturnType());
        });
        WeaponSpecAPI spec = api(WeaponSpecAPI.class, (m, a) -> switch (m.getName()) {
            case "getWeaponId" -> "lightdualac";
            default -> defaultValue(m.getReturnType());
        });
        WeaponAPI weapon = api(WeaponAPI.class, (m, a) -> switch (m.getName()) {
            case "getSlot" -> slot;
            case "getSpec" -> spec;
            case "getCooldownRemaining" -> .35f;
            case "usesAmmo" -> true;
            case "getAmmo" -> 17;
            case "isFiring" -> true;
            case "isDisabled" -> false;
            case "getId" -> "weapon-local-id";
            default -> defaultValue(m.getReturnType());
        });

        AtomicReference<ShipAPI> shipRef = new AtomicReference<>();
        ShipAPI ship = api(ShipAPI.class, (m, a) -> switch (m.getName()) {
            case "getFleetMemberId" -> "member-host-1";
            case "getId" -> "ship-local-1";
            case "getLocation" -> new Vector2f(125f, -42f);
            case "getVelocity" -> new Vector2f(2.5f, 6f);
            case "getFacing" -> 90f;
            case "getAngularVelocity" -> -3f;
            case "getName" -> "Wolf Test";
            case "getHullSpec" -> hull;
            case "getHullLevel" -> .76f;
            case "getFluxLevel" -> .31f;
            case "getShield" -> shield;
            case "getOwner" -> 0;
            case "isAlive" -> true;
            case "isHulk" -> false;
            case "isFighter" -> false;
            case "isDrone" -> false;
            case "getAllWeapons" -> List.of(weapon);
            default -> defaultValue(m.getReturnType());
        });
        shipRef.set(ship);
        ShipHullSpecAPI missileHull = api(ShipHullSpecAPI.class, (m, a) -> switch (m.getName()) {
            case "getHullId" -> "tactical_missile_hull";
            default -> defaultValue(m.getReturnType());
        });
        MissileSpecAPI missileSpec = api(MissileSpecAPI.class, (m, a) -> switch (m.getName()) {
            case "getHullSpec" -> missileHull;
            default -> defaultValue(m.getReturnType());
        });
        MissileAPI missile = api(MissileAPI.class, (m, a) -> switch (m.getName()) {
            case "getSpec" -> missileSpec;
            case "getProjectileSpecId" -> "tactical_missile_projectile_spec";
            case "getLocation" -> new Vector2f(135f, -38f);
            case "getVelocity" -> new Vector2f(12f, 1f);
            case "getFacing" -> 190f;
            case "getOwner" -> 0;
            case "getHullLevel" -> 1f;
            case "isExpired" -> false;
            default -> defaultValue(m.getReturnType());
        });
        DamagingProjectileAPI projectile = api(DamagingProjectileAPI.class, (m, a) -> switch (m.getName()) {
            case "getProjectileSpecId" -> "test_bolt";
            case "getSource" -> shipRef.get();
            case "getLocation" -> new Vector2f(130f, -40f);
            case "getVelocity" -> new Vector2f(10f, 0f);
            case "getFacing" -> 180f;
            case "getAngularVelocity" -> 0f;
            case "getOwner" -> 0;
            case "getHullLevel" -> 1f;
            case "isExpired" -> false;
            default -> defaultValue(m.getReturnType());
        });

        AtomicReference<Object> registeredListener = new AtomicReference<>();
        CombatListenerManagerAPI manager = api(CombatListenerManagerAPI.class, (m, a) -> switch (m.getName()) {
            case "addListener" -> { registeredListener.set(a[0]); yield null; }
            case "hasListener" -> registeredListener.get() == a[0];
            case "removeListener" -> { if (registeredListener.get() == a[0]) registeredListener.set(null); yield null; }
            default -> defaultValue(m.getReturnType());
        });
        CombatEngineAPI engine = api(CombatEngineAPI.class, (m, a) -> switch (m.getName()) {
            case "getPlayerShip" -> shipRef.get();
            case "getShips" -> List.of(shipRef.get());
            case "getMissiles" -> List.of(missile);
            case "getProjectiles" -> List.of(projectile);
            case "getTotalElapsedTime" -> 3.25f;
            case "getListenerManager" -> manager;
            default -> defaultValue(m.getReturnType());
        });

        CoopCombatAuthorityCapture capture = new CoopCombatAuthorityCapture();
        CoopCombatAuthorityFrame frame = capture.capture(engine, "session", "battle", "host", 1, ignored -> null);
        assertEquals(3, frame.entities().size());
        CoopCombatAuthorityFrame.EntityState capturedShip = frame.entities().stream()
                .filter(e -> e.kind() == CoopSharedCombatFrame.EntityKind.SHIP).findFirst().orElseThrow();
        assertEquals("wolf", capturedShip.specId());
        assertEquals("Wolf Test", capturedShip.displayName());
        CoopCombatAuthorityFrame.EntityState capturedMissile = frame.entities().stream()
                .filter(e -> e.kind() == CoopSharedCombatFrame.EntityKind.MISSILE).findFirst().orElseThrow();
        assertEquals("tactical_missile_projectile_spec", capturedMissile.specId(),
                "missile rendering resolves the MissileSpec by its actual projectile spec ID");
        assertEquals(125f, capturedShip.x());
        assertEquals(0.76f, capturedShip.hullFraction());
        assertEquals(0.31f, capturedShip.fluxLevel());
        assertTrue(capturedShip.shieldPresent());
        assertTrue(capturedShip.shieldActive());
        assertEquals(CoopShieldType.UNKNOWN, capturedShip.shieldType());
        assertEquals(1f, capturedShip.shieldFraction(), "legacy accessor remains an on/off projection only");
        assertEquals(1, frame.weapons().size());
        assertEquals("WS 001", frame.weapons().get(0).slotId());
        assertEquals(350, frame.weapons().get(0).cooldownRemainingMillis());
        assertEquals(17, frame.weapons().get(0).ammoRemaining());
        assertNotNull(registeredListener.get());

        ApplyDamageResultAPI damageResult = api(ApplyDamageResultAPI.class, (m, a) -> switch (m.getName()) {
            case "getDamageToHull" -> 11f;
            case "getTotalDamageToArmor" -> 4f;
            case "getDamageToShields" -> 3f;
            case "getEmpDamage" -> 2f;
            default -> defaultValue(m.getReturnType());
        });
        ((DamageListener) registeredListener.get()).reportDamageApplied(projectile, shipRef.get(), damageResult);
        CoopCombatAuthorityFrame next = capture.capture(engine, "session", "battle", "host", 2, ignored -> null);
        assertEquals(1, next.hitEvents().size());
        assertEquals(18f, next.hitEvents().get(0).damage());
        assertEquals(2f, next.hitEvents().get(0).empDamage());
        assertTrue(next.hitEvents().get(0).shieldHit());

        capture.cleanup(engine);
        assertNull(registeredListener.get());
    }

    @Test
    void boundedShipPagesGiveDeferredHullsACompleteTurnAndKeepLocalControlFair() {
        ShipAPI player = api(ShipAPI.class, (m, a) -> defaultValue(m.getReturnType()));
        ShipAPI escort = api(ShipAPI.class, (m, a) -> defaultValue(m.getReturnType()));
        int full = CoopCombatAuthorityFrame.MAX_WEAPONS;
        java.util.function.ToIntFunction<ShipAPI> counts = ship -> ship == player ? 4 : full;
        var order = new CoopCombatSamplingOrder();
        assertEquals(List.of(player), order.ships(List.of(player, escort), player, 128, counts));
        assertEquals(List.of(escort), order.ships(List.of(escort, player), player, 128, counts));
        assertEquals(List.of(player), order.ships(List.of(player, escort), player, 128, counts));
        order.clear();
        assertEquals(List.of(player), order.ships(List.of(escort, player), player, 128, counts));
    }

    @Test
    void nativeProjectileListsDoNotDuplicateSharedMissileObjects() {
        MissileAPI mine = api(MissileAPI.class, (m, a) -> m.getName().equals("isMine")
                ? true : defaultValue(m.getReturnType()));
        MissileAPI missile = api(MissileAPI.class, (m, a) -> defaultValue(m.getReturnType()));
        DamagingProjectileAPI bullet = api(DamagingProjectileAPI.class, (m, a) -> defaultValue(m.getReturnType()));
        var order = new CoopCombatSamplingOrder();
        assertEquals(List.of(mine, missile, bullet),
                order.projectiles(List.of(mine), List.of(bullet, missile, mine), 128));
        assertEquals(List.of(missile, bullet),
                order.projectiles(List.of(), List.of(missile, bullet), 128));
    }

    private interface MethodCall { Object call(Method method, Object[] args) throws Throwable; }

    private static <T> T api(Class<T> type, MethodCall call) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "toString" -> "API proxy " + type.getSimpleName();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == (args == null ? null : args[0]);
                    default -> null;
                };
            }
            return call.call(method, args == null ? new Object[0] : args);
        };
        Object proxy = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
        return type.cast(proxy);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == char.class) return '\0';
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
}
