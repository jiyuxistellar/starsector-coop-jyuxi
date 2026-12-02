package coop.presence;

import com.fs.starfarer.api.combat.CombatUIAPI;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Native RC8 combat UI adapter. Its only operation resets the automatic reminder timer. */
public final class CoopRetreatReminder {
    private CoopRetreatReminder() { }

    private static final class Binding {
        static final Class<?> STATE;
        static final Method ROOM;
        static final Field TIMER;
        static {
            try {
                STATE = Class.forName("com.fs.starfarer.combat.CombatState", false, CoopRetreatReminder.class.getClassLoader());
                ROOM = STATE.getMethod("getWarroom");
                Class<?> type = ROOM.getReturnType();
                String name = switch (type.getName()) {
                    case "com.fs.starfarer.combat.new.OoOO", "com.fs.starfarer.combat.OoOO.Object" -> "if.String$do";
                    case "com.fs.starfarer.combat.B.ooOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOO" -> "öÕOo00";
                    default -> throw new NoSuchFieldException("Unsupported RC8 combat UI");
                };
                TIMER = type.getDeclaredField(name);
                if (TIMER.getType() != float.class || Modifier.isStatic(TIMER.getModifiers())) {
                    throw new NoSuchFieldException("Unexpected automatic reminder field");
                }
                TIMER.setAccessible(true);
            } catch (ReflectiveOperationException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    public static void reset(CombatUIAPI ui) {
        if (ui == null) return;
        if (ui.getClass() != Binding.STATE) throw new IllegalStateException("Unsupported combat UI");
        try {
            Object room = Binding.ROOM.invoke(ui);
            if (room != null) Binding.TIMER.setFloat(room, 0f);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Automatic retreat reminder unavailable", failure);
        }
    }
}
