package coop.presence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopDiagnosticHistoryFileTest {
    @TempDir Path temp;
    static final Clock NOW=Clock.fixed(Instant.parse("2026-11-11T08:00:00Z"),ZoneOffset.UTC);
    Path game(String name) throws Exception {
        Path core=Files.createDirectory(temp.resolve(name));
        Files.write(core.resolve("starfarer_obf.jar"),new byte[]{1});Files.write(core.resolve("starfarer.api.jar"),new byte[]{1});return core;
    }
    CoopDiagnosticHistoryFile writer(Path core,String session) throws Exception {return new CoopDiagnosticHistoryFile(core,session,NOW,512);}
    @Test void appendsAcrossRunsAndRotatesBothBoundedGenerations() throws Exception {
        Path core=game("core");
        try(var h=writer(core,"first")){h.append("Coop perf environment",List.of("Coop perf stage=FRAME_INTERVAL first"));}
        try(var h=writer(core,"second")){h.append("Coop perf environment",List.of("Coop perf stage=FRAME_INTERVAL second"));}
        String across=Files.readString(core.resolve("coop-performance.log"));
        assertTrue(across.contains("SESSION=first"));assertTrue(across.contains("SESSION=second"));
        try(var h=writer(core,"rotate")){for(int i=0;i<20;i++)h.append("Coop perf environment",List.of("Coop perf stage=REPLICA_RENDER i="+i+" "+"x".repeat(100)));}
        for(String name:List.of("coop-performance.log","coop-performance.log.1")) {
            assertTrue(Files.size(core.resolve(name))<=512);String body=Files.readString(core.resolve(name));
            assertTrue(body.startsWith("2026-11-11T08:00:00Z SESSION=rotate"));assertTrue(body.contains("Coop perf environment"));
        }
    }
    @Test void noWriteAfterCloseAndBadRowsDoNotCreateOrReplaceLogs() throws Exception {
        Path core=game("core");var h=writer(core,"one");
        for(String row:List.of("password=must-not-write","Coop perf bad\ninjection","Coop perf "+"x".repeat(513)))
            assertThrows(IOException.class,()->h.append("Coop perf environment",List.of(row)));
        assertThrows(IOException.class,()->h.append("Coop perf environment",Collections.nCopies(65,"Coop perf stage=overflow")));
        assertFalse(Files.exists(core.resolve("coop-performance.log")));
        h.append("Coop perf environment",List.of("Coop perf valid"));byte[] original=Files.readAllBytes(core.resolve("coop-performance.log"));
        h.close();h.close();h.append("Coop perf environment",List.of("Coop perf late"));
        assertArrayEquals(original,Files.readAllBytes(core.resolve("coop-performance.log")));
    }
    @Test void rejectsNonGameDirectorySymlinksAndOversizePreviousWithoutTouchingTargets() throws Exception {
        assertThrows(IOException.class,()->writer(Files.createDirectory(temp.resolve("fake")),"one"));
        Path core=game("core"),outside=Files.writeString(temp.resolve("outside"),"keep");
        Path link=Files.createSymbolicLink(temp.resolve("linked"),core);
        assertThrows(IOException.class,()->writer(link,"one"));
        Files.createSymbolicLink(core.resolve("coop-performance.log"),outside);
        try(var h=writer(core,"one")){assertThrows(IOException.class,()->h.append("Coop perf environment",List.of("Coop perf forbidden")));}
        assertEquals("keep",Files.readString(outside));Files.delete(core.resolve("coop-performance.log"));
        Files.writeString(core.resolve("coop-performance.log.1"),"x".repeat(513));
        try(var h=writer(core,"one")){assertThrows(IOException.class,()->h.append("Coop perf environment",List.of("Coop perf forbidden")));}
        assertFalse(Files.exists(core.resolve("coop-performance.log")));assertEquals(513,Files.size(core.resolve("coop-performance.log.1")));
    }
    @Test void failedOptionalWriteCanRecoverAndCallerCannotSupplyFilename() throws Exception {
        Path core=game("core"),current=core.resolve("coop-performance.log");Files.createDirectory(current);
        try(var h=writer(core,"one")){assertThrows(IOException.class,()->h.append("Coop perf environment",List.of("Coop perf blocked")));
            Files.delete(current);h.append("Coop perf environment",List.of("Coop perf recovered"));}
        assertTrue(Files.readString(current).contains("recovered"));
        assertEquals(List.of(String.class),List.of(CoopDiagnosticHistoryFile.class.getConstructors()[0].getParameterTypes()));
    }
    @Test void actualNativeSandboxRejectsLegacyFilesButAcceptsFixedTrustedWriter() throws Exception {
        Map<java.lang.reflect.Field,Object> settings=new LinkedHashMap<>();
        for(var field:Class.forName("com.fs.starfarer.settings.StarfarerSettings").getDeclaredFields())
            if(field.getType()==org.json.JSONObject.class&&java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                field.setAccessible(true);settings.put(field,field.get(null));field.set(null,new org.json.JSONObject("{devMode:false}"));
            }
        try { verifyNativeSandbox(); } finally {for(var entry:settings.entrySet())entry.getKey().set(null,entry.getValue());}
    }
    private void verifyNativeSandbox() throws Exception {
        Class<?> nativeLoader;
        try{nativeLoader=Class.forName("com.fs.starfarer.loading.scripts.B");}
        catch(ClassNotFoundException linuxProfile){nativeLoader=Class.forName("com.fs.starfarer.loading.scripts.new");}
        var restricted=(ClassLoader)nativeLoader.getConstructor(ClassLoader.class).newInstance(getClass().getClassLoader());
        assertThrows(SecurityException.class,()->restricted.loadClass("java.nio.file.Files"));
        ClassLoader mod=new ClassLoader(restricted) {
            @Override protected Class<?> loadClass(String name,boolean resolve) throws ClassNotFoundException {
                if(name.equals("coop.util.CoopDiagnosticSandboxCaller")||name.equals("coop.util.CoopPerformanceHistory")) {
                    synchronized(getClassLoadingLock(name)) {
                        Class<?> found=findLoadedClass(name);
                        if(found==null)try(var stream=CoopDiagnosticHistoryFileTest.class.getResourceAsStream("/"+name.replace('.','/')+".class")) {
                            if(stream==null)throw new ClassNotFoundException(name);
                            byte[] bytes=stream.readAllBytes();found=defineClass(name,bytes,0,bytes.length);
                        }catch(IOException ex){throw new ClassNotFoundException(name,ex);}
                        if(resolve)resolveClass(found);return found;
                    }
                }
                return super.loadClass(name,resolve);
            }
        };
        var caller=mod.loadClass("coop.util.CoopDiagnosticSandboxCaller");Path core=game("sandbox-core");
        var failure=assertThrows(java.lang.reflect.InvocationTargetException.class,()->caller.getMethod("recordLegacy",Path.class).invoke(null,core));
        assertInstanceOf(SecurityException.class,failure.getCause());assertFalse(Files.exists(core.resolve("coop-performance.log")));
        try(var h=writer(core,"native-sandbox")){caller.getMethod("record",CoopDiagnosticHistoryFile.class).invoke(null,h);}
        assertTrue(Files.readString(core.resolve("coop-performance.log")).contains("fixture=present"));
    }
}
