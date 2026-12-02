package coop.testing;

import java.lang.reflect.*;
import java.util.*;

/** Test fixture only: keeps one behavioral input valid when its actual owner moves.
 * Direct members take precedence. Missing/ambiguous nested owners fail rather than guessing.
 * No service, transport, Global or arbitrary object-graph traversal is permitted.
 */
public final class OwnedState {
    private static final Set<String> OWNERS=Set.of("lobbyFlow","lobbyAdmission","handshakeFlow",
            "primaryRecovery","peerLifecycle","inboundSchedule","reliableReceive","marketApplication","marketSession","marketAccess","marketRuntime","inventory","people","hulls","colonySession");
    private OwnedState() { }
    private record Location(Object owner,Field field) { }
    private record Invocation(Object owner,Method method) { }
    public static Object get(Object target,String name) {
        try {var found=locate(target,name);return found.field().get(found.owner());}
        catch(ReflectiveOperationException e){throw new AssertionError("Cannot read owned field "+name,e);}
    }
    public static void set(Object target,String name,Object value) {
        try {var found=locate(target,name);found.field().set(found.owner(),value);}
        catch(ReflectiveOperationException e){throw new AssertionError("Cannot write owned field "+name,e);}
    }
    public static Object invoke(Object target,String name,Class<?>[] types,Object... args) throws Throwable {
        var found=findInvocation(target,name,types);
        try{return found.method().invoke(found.owner(),args);}
        catch(InvocationTargetException e){throw e.getCause();}
    }
    public static Object invokeChecked(Object target,String name,Class<?>[] types,Object... args) throws Exception {
        try{return invoke(target,name,types,args);}
        catch(Exception error){throw error;}
        catch(Error error){throw error;}
        catch(Throwable error){throw new AssertionError(error);}
    }
    private static Location locate(Object target,String name) throws ReflectiveOperationException {
        var direct=directField(target,name);if(direct!=null)return direct;
        var matches=new ArrayList<Location>();
        collect(target,new IdentityHashMap<>(),value->{var f=directField(value,name);if(f!=null)matches.add(f);});
        if(matches.size()!=1)throw new NoSuchFieldException(name+": expected one owned field, found "+matches.size());
        return matches.get(0);
    }
    private static Invocation findInvocation(Object target,String name,Class<?>[] types) throws ReflectiveOperationException {
        var direct=directMethod(target,name,types);if(direct!=null)return direct;
        var matches=new ArrayList<Invocation>();
        collect(target,new IdentityHashMap<>(),value->{var m=directMethod(value,name,types);if(m!=null)matches.add(m);});
        if(matches.size()!=1)throw new NoSuchMethodException(name+": expected one owned method, found "+matches.size());
        return matches.get(0);
    }
    private static Location directField(Object target,String name) {
        for(Class<?> c=target.getClass();c!=null;c=c.getSuperclass())try{var f=c.getDeclaredField(name);f.setAccessible(true);return new Location(target,f);}catch(NoSuchFieldException ignored) { }
        return null;
    }
    private static Invocation directMethod(Object target,String name,Class<?>[] types) {
        for(Class<?> c=target.getClass();c!=null;c=c.getSuperclass())try{var m=c.getDeclaredMethod(name,types);m.setAccessible(true);return new Invocation(target,m);}catch(NoSuchMethodException ignored) { }
        return null;
    }
    private static void collect(Object target,IdentityHashMap<Object,Boolean> visited,java.util.function.Consumer<Object> inspect) throws IllegalAccessException {
        if(visited.put(target,Boolean.TRUE)!=null)return;
        for(Class<?> c=target.getClass();c!=null;c=c.getSuperclass())for(Field f:c.getDeclaredFields()){
            if(!OWNERS.contains(f.getName())||Modifier.isStatic(f.getModifiers()))continue;
            f.setAccessible(true);Object owner=f.get(target);if(owner==null||visited.containsKey(owner))continue;
            inspect.accept(owner);collect(owner,visited,inspect);
        }
    }
}
