package coop.compat;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Public, version-audited optional API access. No java.lang.reflect or private lookup. */
public final class CoopNexPublicAccess {
    private CoopNexPublicAccess() {}
    private record Symbol(String kind, String name, String descriptor, boolean isStatic) {}
    private static final List<Symbol> SYMBOLS = Arrays.stream(CoopNex122Signatures.ROWS).map(row -> {
        var p=row.split("\\|",-1); return new Symbol(p[0],p[1],p[2],p[3].equals("S"));
    }).toList();
    private static final ClassValue<Map<String, Optional<MethodHandle>>> CACHE = new ClassValue<>() {
        protected Map<String, Optional<MethodHandle>> computeValue(Class<?> type) { return new ConcurrentHashMap<>(); }
    };
    private static MethodHandle handle(Class<?> owner, Symbol s) {
        return CACHE.get(owner).computeIfAbsent(s.toString(), ignored -> {
            try {
                ClassLoader loader=owner.getClassLoader();
                if(s.kind.equals("F")) {
                    Class<?> type=MethodType.fromMethodDescriptorString("()"+s.descriptor,loader).returnType();
                    return Optional.of(s.isStatic ? MethodHandles.publicLookup().findStaticGetter(owner,s.name,type)
                            : MethodHandles.publicLookup().findGetter(owner,s.name,type));
                }
                MethodType type=MethodType.fromMethodDescriptorString(s.descriptor,loader);
                return Optional.of(s.isStatic ? MethodHandles.publicLookup().findStatic(owner,s.name,type)
                        : MethodHandles.publicLookup().findVirtual(owner,s.name,type));
            } catch (ReflectiveOperationException | TypeNotPresentException | LinkageError | SecurityException ex) {
                return Optional.empty();
            }
        }).orElse(null);
    }
    private static Class<?> boxed(Class<?> c) {
        if(c==boolean.class)return Boolean.class;if(c==int.class)return Integer.class;
        if(c==float.class)return Float.class;if(c==long.class)return Long.class;
        if(c==double.class)return Double.class;return c;
    }
    private static boolean matches(MethodHandle h, boolean stat, Object[] args) {
        int offset=stat?0:1;
        if(h.type().parameterCount()!=args.length+offset)return false;
        for(int i=0;i<args.length;i++) {
            Class<?> p=h.type().parameterType(i+offset);
            if(args[i]==null ? p.isPrimitive() : !boxed(p).isInstance(args[i]))return false;
        }
        return true;
    }
    public static Object invoke(Object receiver, String name, Object... args) throws ReflectiveOperationException {
        Objects.requireNonNull(receiver);
        boolean stat=receiver instanceof Class<?>;
        Class<?> owner=stat?(Class<?>)receiver:receiver.getClass();
        MethodHandle found=null;
        for(var s:SYMBOLS) {
            if(!s.kind.equals("M")||!s.name.equals(name)||s.isStatic!=stat)continue;
            var h=handle(owner,s);
            if(h==null||!matches(h,stat,args))continue;
            if(found!=null&&!found.type().equals(h.type()))throw new NoSuchMethodException("ambiguous audited public method "+name);
            found=h;
        }
        if(found==null)throw new NoSuchMethodException(owner.getName()+"."+name+" has no audited public signature");
        var values=new ArrayList<Object>();if(!stat)values.add(receiver);Collections.addAll(values,args);
        return call(found,values);
    }
    private static Object call(MethodHandle handle, List<Object> args) throws ReflectiveOperationException {
        try { return handle.invokeWithArguments(args); }
        catch(RuntimeException | Error ex) { throw ex; }
        catch(Throwable ex) { throw new ReflectiveOperationException("Audited Nex public call failed",ex); }
    }
    public static Object field(Object receiver, String name) throws ReflectiveOperationException {
        for(var s:SYMBOLS) {
            if(!s.kind.equals("F")||!s.name.equals(name)||s.isStatic)continue;
            var h=handle(receiver.getClass(),s);
            if(h!=null)return call(h,List.of(receiver));
        }
        throw new NoSuchFieldException(receiver.getClass().getName()+"."+name);
    }
    public static Object staticField(Class<?> owner, String name) throws ReflectiveOperationException {
        for (var symbol : SYMBOLS) {
            if (!symbol.kind.equals("F") || !symbol.name.equals(name) || !symbol.isStatic) continue;
            var getter = handle(owner, symbol);
            if (getter != null) return call(getter, List.of());
        }
        throw new NoSuchFieldException(owner.getName() + "." + name);
    }
    public static boolean has(Class<?> owner, Boolean stat, String name, Class<?>... params) {
        if(owner==null)return false;
        for(var s:SYMBOLS) {
            if(!s.kind.equals("M")||!s.name.equals(name)||(stat!=null&&s.isStatic!=stat))continue;
            var h=handle(owner,s);if(h==null)continue;
            Class<?>[] actual=h.type().parameterArray();
            if(!s.isStatic)actual=Arrays.copyOfRange(actual,1,actual.length);
            if(Arrays.equals(actual,params))return true;
        }
        return false;
    }
    /** Setter access is restricted to the same audited instance-field descriptors as reads. */
    public static void setField(Object receiver,String name,Object value) throws ReflectiveOperationException {
        for(var symbol:SYMBOLS){
            if(!symbol.kind.equals("F")||!symbol.name.equals(name)||symbol.isStatic)continue;
            Class<?> type=MethodType.fromMethodDescriptorString("()"+symbol.descriptor,receiver.getClass().getClassLoader()).returnType();
            try{
                MethodHandle setter=MethodHandles.publicLookup().findSetter(receiver.getClass(),name,type);
                List<Object> values=new ArrayList<>();values.add(receiver);values.add(value);
                call(setter,values);return;
            }catch(NoSuchFieldException ex){ /* A same-named symbol can belong to another optional type. */ }
        }
        throw new NoSuchFieldException(receiver.getClass().getName()+"."+name);
    }
    public static Object construct(Class<?> type) throws ReflectiveOperationException {
        return call(MethodHandles.publicLookup().findConstructor(type,MethodType.methodType(void.class)),List.of());
    }
}
