package coop.combat;

import com.fs.starfarer.api.combat.AssignmentTargetAPI;
import com.fs.starfarer.api.combat.CombatAssignmentType;
import com.fs.starfarer.api.combat.CombatTaskManagerAPI;
import com.fs.starfarer.api.combat.DeployedFleetMemberAPI;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import static java.lang.invoke.MethodType.methodType;

/** RC8's audited public member-order API. Do not obtain a side-wide assignment as a fallback. */
final class CoopRc8MemberOrders {
    private record Api(Class<?> target, Class<?> manager, MethodHandle convert, MethodHandle create,
                       MethodHandle order, Object carryOut, MethodHandle repair, Object repairType,
                       MethodHandle set, MethodHandle current, MethodHandle cancel) {}

    private static final Api API = resolve();
    private CoopRc8MemberOrders() {}

    private static Class<?> engine(String name) throws ClassNotFoundException {
        return Class.forName("com.fs.starfarer.combat."+name,false,CoopRc8MemberOrders.class.getClassLoader());
    }
    private static Api resolve() {
        try {
            var manager=engine("tasks.CombatTaskManager");
            var task=engine("tasks.CombatTask");
            var type=engine("tasks.CombatTask$CombatTaskType");
            var target=engine("tasks.CombatTask$Oo");
            var member=engine("CombatFleetManager$O0");
            var order=engine("tasks.C");
            var orderType=engine("tasks.C$o");
            var lookup=MethodHandles.publicLookup();
            return new Api(target,manager,
                    lookup.findStatic(type,"convertFromAssignmentType",methodType(type,CombatAssignmentType.class)),
                    lookup.findStatic(task,"super",methodType(task,type,target)),
                    lookup.findConstructor(order,methodType(void.class,orderType,task,member)),
                    constant(orderType,"CARRY_OUT_COMBAT_TASK"),
                    lookup.findConstructor(order,methodType(void.class,orderType,Object.class)),
                    constant(orderType,"REPAIR_AND_REFIT"),
                    lookup.findVirtual(manager,"giveDirectOrder",methodType(void.class,member,order,boolean.class,boolean.class)),
                    lookup.findVirtual(manager,"getDirectOrders",methodType(order,member)),
                    lookup.findVirtual(manager,"cancelDirectOrdersForMember",methodType(void.class,member,boolean.class,boolean.class)));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            coop.util.CoopLog.warn(CoopRc8MemberOrders.class,"RC8 direct member order binding unavailable",unavailable);
            return null;
        }
    }
    private static Object constant(Class<?> type,String name) {
        for(Object value:type.getEnumConstants()) if(((Enum<?>)value).name().equals(name))return value;
        throw new IllegalArgumentException("RC8 order constant missing "+name);
    }
    private static Object call(MethodHandle fn,Object... args) throws ReflectiveOperationException {
        try{return fn.invokeWithArguments(args);}
        catch(RuntimeException | Error failure){throw failure;}
        catch(Throwable failure){throw new ReflectiveOperationException("RC8 order failed",failure);}
    }
    static boolean available() { return API != null; }

    static boolean supports(CombatTaskManagerAPI manager) { return API != null && API.manager().isInstance(manager); }

    static Object apply(CombatTaskManagerAPI manager, DeployedFleetMemberAPI member, CombatAssignmentType type,
                        AssignmentTargetAPI target) throws ReflectiveOperationException {
        Object order;
        if (type == CombatAssignmentType.REPAIR_AND_REFIT) {
            order = call(API.repair(), API.repairType(), target);
        } else {
            if (!API.target().isInstance(target)) throw new IllegalArgumentException("RC8 assignment target is unavailable");
            var nativeType = call(API.convert(), type);
            var nativeTask = call(API.create(), nativeType, target);
            order = call(API.order(), API.carryOut(), nativeTask, member);
        }
        call(API.set(), manager, member, order, true, false);
        if (current(manager, member) != order) throw new IllegalStateException("RC8 direct order did not commit");
        return order;
    }

    static void clear(CombatTaskManagerAPI manager, DeployedFleetMemberAPI member, Object own) throws ReflectiveOperationException {
        if (current(manager, member) == own) call(API.cancel(), manager, member, false, false);
    }

    static Object current(CombatTaskManagerAPI manager, DeployedFleetMemberAPI member) throws ReflectiveOperationException {
        return call(API.current(), manager, member);
    }
}
