package coop.time;

import org.junit.jupiter.api.Test;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import static org.junit.jupiter.api.Assertions.*;

class CoopCrossPlatformToggleTest {
    static final class ReviewedUnix { private static boolean Õ00000; }
    static final class Unknown { private static boolean unrelated; }
    static final class WrongType { private static int Õ00000; }
    static final class InstanceField { private boolean Õ00000; }

    private static Object resolve(Class<?> owner) throws Throwable {
        Method method = CoopFastForwardLock.class.getDeclaredMethod("resolveToggleHandles", Class.class);
        method.setAccessible(true);
        try { return method.invoke(null, owner); }
        catch (InvocationTargetException ex) { throw ex.getCause(); }
    }
    private static MethodHandle handle(Object record, String name) throws Exception {
        Method accessor = record.getClass().getDeclaredMethod(name);
        accessor.setAccessible(true);
        return (MethodHandle) accessor.invoke(record);
    }
    @Test void reviewedUnixToggleReadsWritesAndRestoresTheSameField() throws Throwable {
        ReviewedUnix.Õ00000 = false;
        Object handles = resolve(ReviewedUnix.class);
        MethodHandle read = handle(handles, "getter"), write = handle(handles, "setter");
        assertFalse((boolean) read.invoke());
        write.invoke(true);
        assertTrue(ReviewedUnix.Õ00000);
        assertTrue((boolean) read.invoke());
        write.invoke(false);
        assertFalse(ReviewedUnix.Õ00000);
    }
    @Test void unknownBooleanDoesNotBecomeTheToggle() {
        assertThrows(NoSuchFieldException.class, () -> resolve(Unknown.class));
        assertFalse(Unknown.unrelated);
    }
    @Test void wrongTypeAndInstanceFieldAreRejected() {
        assertThrows(ReflectiveOperationException.class, () -> resolve(WrongType.class));
        assertThrows(ReflectiveOperationException.class, () -> resolve(InstanceField.class));
    }
}
