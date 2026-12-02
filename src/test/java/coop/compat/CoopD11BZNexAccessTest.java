package coop.compat;

import org.junit.jupiter.api.Test;
import java.lang.invoke.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Public signature checks against supplied JARs plus a simulated restricted script loader. */
class CoopD11BZNexAccessTest {
    public static class Unit {
        public int calls;
        public int numSystems=16;
        public void cancelMove(){calls++;}
        public int getSize(){return 7;}
        public static String getPlayerFactionId(){return "player";}
        public void unlistedMutation(){calls++;}
    }
    public static class BrokenUnit { public int getSize(){throw new IllegalStateException("native failure");} }
    @Test void publicGettersActionsStaticCallsAndFieldsUseExactDescriptors() throws Exception {
        var u=new Unit();assertEquals(7,CoopNexPublicAccess.invoke(u,"getSize"));
        CoopNexPublicAccess.invoke(u,"cancelMove");assertEquals(1,u.calls);
        assertEquals("player",CoopNexPublicAccess.invoke(Unit.class,"getPlayerFactionId"));
        assertEquals(16,CoopNexPublicAccess.field(u,"numSystems"));
    }
    @Test void unlistedMutationAndWrongArgumentsNeverExecute() {
        var u=new Unit();assertThrows(NoSuchMethodException.class,()->CoopNexPublicAccess.invoke(u,"unlistedMutation"));
        assertThrows(NoSuchMethodException.class,()->CoopNexPublicAccess.invoke(u,"cancelMove","extra"));assertEquals(0,u.calls);
    }
    @Test void nativeFailureIsPreservedAndAbsenceDoesNotBecomeSuccess() {
        assertEquals("native failure",assertThrows(IllegalStateException.class,()->CoopNexPublicAccess.invoke(new BrokenUnit(),"getSize")).getMessage());
        assertFalse(CoopNexPublicAccess.has(Unit.class,false,"getSize",String.class));
        assertFalse(CoopNexPublicAccess.has(Unit.class,true,"getSize"));
    }
    @Test void suppliedNexInheritedReadSurfaceIsAvailableWithoutInitializingTheCampaign() throws Exception {
        var loader=getClass().getClassLoader();
        var surface=CoopNexerelinCompat.inspectNexApiSurface(loader);
        assertTrue(surface.operationIntelReadSurfaceReady(),surface.diagnostic());
        assertTrue(surface.groundBattleIntelReadSurfaceReady(),surface.diagnostic());
        assertTrue(surface.covertActionIntelReadSurfaceReady(),surface.diagnostic());
        var prism=Class.forName("exerelin.campaign.submarkets.PrismMarket",false,loader);
        assertTrue(CoopNexPublicAccess.has(prism,false,"getAlreadyBoughtShips"));
        assertTrue(CoopNexPublicAccess.has(prism,false,"setAlreadyBoughtShips",Collection.class));
        assertTrue(CoopNexPublicAccess.has(prism,false,"addAlreadyBoughtShip",String.class));
    }
    @Test void restrictedLoaderRejectsReflectionButAdapterStillReadsAndCalls() throws Throwable {
        ClassLoader restricted=new ClassLoader(getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name,boolean resolve) throws ClassNotFoundException {
                if(name.startsWith("java.lang.reflect.")&&!name.equals("java.lang.reflect.InvocationTargetException"))
                    throw new SecurityException("simulated game restriction");
                if(name.startsWith("coop.compat.CoopNexPublicAccess")||name.equals("coop.compat.CoopNex122Signatures")) {
                    synchronized(getClassLoadingLock(name)) {
                        Class<?> type=findLoadedClass(name);
                        if(type==null)try(var input=getParent().getResourceAsStream(name.replace('.','/')+".class")) {
                            if(input==null)throw new ClassNotFoundException(name);
                            var bytes=input.readAllBytes();type=defineClass(name,bytes,0,bytes.length);
                        } catch(java.io.IOException ex){throw new ClassNotFoundException(name,ex);}
                        if(resolve)resolveClass(type);return type;
                    }
                }
                return super.loadClass(name,resolve);
            }
        };
        assertThrows(SecurityException.class,()->restricted.loadClass("java.lang.reflect.Method"));
        Class<?> helper=restricted.loadClass("coop.compat.CoopNexPublicAccess");
        var call=MethodHandles.publicLookup().findStatic(helper,"invoke",MethodType.methodType(Object.class,Object.class,String.class,Object[].class));
        var u=new Unit();assertEquals(7,call.invoke(u,"getSize",new Object[0]));
        call.invoke(u,"cancelMove",new Object[0]);assertEquals(1,u.calls);
    }
}
