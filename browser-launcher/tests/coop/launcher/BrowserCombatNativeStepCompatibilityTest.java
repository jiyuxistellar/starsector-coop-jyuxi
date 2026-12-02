package coop.launcher;

import java.lang.reflect.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.*;
import java.util.regex.*;
import java.util.zip.ZipFile;

/** Final-JAR driver and unchanged native method prefixes; no game scene, renderer or FPS claim. */
public final class BrowserCombatNativeStepCompatibilityTest {
    private static final List<String> GAME_JARS=List.of("starfarer_obf.jar","starfarer.api.jar","fs.common_obf.jar","fs.sound_obf.jar");
    private static final List<String> PROPERTIES=List.of("coop.test.project","coop.test.inputs","coop.test.linuxGame","coop.test.latestWindowsGame");
    private static int assertions;
    // An Error deliberately escapes the production driver's RuntimeException boundary. Only
    // independent tail/effect listeners throw it; the actual production driver returns normally.
    private static final class PrefixComplete extends Error {
        PrefixComplete(){super("native prefix complete",null,false,false);}
    }
    public static void main(String[] args) throws Throwable {
        if(args.length==3){checkProfile(Path.of(args[1]),args[0],args[2]);return;}
        Path inputs=property("coop.test.inputs"),linux=property("coop.test.linuxGame");
        Path temporary=Files.createTempDirectory("coop-native-steps-");
        try {
            runProfile(linux,"linux","public.class",temporary);
            for(String platform:List.of("win","mac")) {
                Path archive;
                try(var files=Files.list(inputs)) {
                    archive=files.filter(p->p.getFileName().toString().contains("starsector_"+platform+"-0.98a-RC8"))
                            .findFirst().orElseThrow();
                }
                runProfile(extract(archive,temporary.resolve(platform)),platform,
                        platform.equals("mac")?"public.class":"õØ0000",temporary);
            }
            runProfile(extract(property("coop.test.latestWindowsGame"),temporary.resolve("win-cn")),"win-cn","õØ0000",temporary);
            System.out.println("PASS "+assertions+" assertions; final-JAR native-step driver and four actual engine beam/Ship prefixes; no full combat loop, graphical or FPS acceptance");
        } finally {
            try(var paths=Files.walk(temporary)) {
                for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }
    private static void runProfile(Path core,String label,String numericSettingsField,Path temporary) throws Exception {
        // Isolate each native profile: LWJGL's timing library cannot be loaded by four independent
        // classloaders in one JVM. Supplied obfuscated games themselves require -noverify.
        List<String> command=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-noverify","-Djava.awt.headless=true","-Djava.library.path="+property("coop.test.linuxGame").resolve("native/linux")));
        for(String name:PROPERTIES)command.add("-D"+name+"="+System.getProperty(name));
        command.addAll(List.of("-cp",System.getProperty("java.class.path"),BrowserCombatNativeStepCompatibilityTest.class.getName(),label,core.toString(),numericSettingsField));
        Path log=temporary.resolve(label+".log");
        Process process=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if(!process.waitFor(60,TimeUnit.SECONDS)) {
            process.destroyForcibly();process.waitFor(5,TimeUnit.SECONDS);
            throw new AssertionError(label+" native prefix probe timed out");
        }
        String output=Files.readString(log);System.out.print(output);
        if(process.exitValue()!=0)throw new AssertionError(label+" native prefix probe failed: "+process.exitValue());
        Matcher count=Pattern.compile("PROFILE assertions=(\\d+)").matcher(output);
        require(count.find(),label+" native profile summary");assertions+=Integer.parseInt(count.group(1));
        require(!count.find(),label+" unique native profile summary");
    }
    private static Path extract(Path archive,Path destination) throws Exception {
        Files.createDirectories(destination);
        try(var zip=new ZipFile(archive.toFile())) {
            for(String jar:GAME_JARS) {
                var matches=zip.stream().filter(e->e.getName().endsWith("/"+jar)||e.getName().equals(jar)).toList();
                require(matches.size()==1,archive.getFileName()+" unique "+jar);
                try(var stream=zip.getInputStream(matches.get(0))){Files.copy(stream,destination.resolve(jar));}
            }
        }
        return destination;
    }
    private static String beamClass(Path core) throws Exception {
        List<String> candidates=new ArrayList<>();
        try(var jar=new ZipFile(core.resolve("starfarer_obf.jar").toFile())) {
            for(var entries=jar.entries();entries.hasMoreElements();) {
                var entry=entries.nextElement();if(!entry.getName().endsWith(".class"))continue;
                try(var stream=jar.getInputStream(entry)) {
                    if(new String(stream.readAllBytes(),StandardCharsets.ISO_8859_1).contains("Advancing beam weapon"))
                        candidates.add(entry.getName().substring(0,entry.getName().length()-6).replace('/','.'));
                }
            }
        }
        require(candidates.size()==1,"unique actual native beam implementation marker");return candidates.get(0);
    }
    private static void checkProfile(Path core,String label,String numericSettingsField) throws Throwable {
        Path project=property("coop.test.project");
        List<URL> urls=new ArrayList<>();urls.add(project.resolve("jars/coop.jar").toUri().toURL());
        for(String jar:GAME_JARS)urls.add(core.resolve(jar).toUri().toURL());
        try(var files=Files.list(project.resolve("offline-deps/starsector-core"))) {
            for(Path file:files.filter(p->p.toString().endsWith(".jar")&&!GAME_JARS.contains(p.getFileName().toString())).sorted().toList())
                urls.add(file.toUri().toURL());
        }
        try(var loader=new URLClassLoader(urls.toArray(URL[]::new),ClassLoader.getPlatformClassLoader())) {
            Class<?> unsafeType=Class.forName("sun.misc.Unsafe");
            Field unsafeField=field(unsafeType,"theUnsafe");Object unsafe=unsafeField.get(null);
            Method allocate=unsafeType.getMethod("allocateInstance",Class.class);
            Class<?> settings=Class.forName("com.fs.starfarer.settings.StarfarerSettings",true,loader);
            Class<?> json=Class.forName("org.json.JSONObject",true,loader);
            // Exact fields were resolved from each supplied profile's numeric getter bytecode.
            // Seed only Ship's two static numeric dependencies, without loading game settings/assets.
            Field numeric=field(settings,numericSettingsField);require(numeric.getType()==json,label+" numeric settings descriptor");
            numeric.set(null,json.getConstructor(String.class).newInstance("{\"fluxPerCapacitor\":200,\"dissipationPerVent\":10}"));
            Class<?> engineType=Class.forName("com.fs.starfarer.combat.CombatEngine",true,loader);
            Field singleton=null;
            for(Field candidate:engineType.getDeclaredFields())if(Modifier.isStatic(candidate.getModifiers())&&candidate.getType()==engineType) {
                require(singleton==null,label+" unique native engine singleton");singleton=candidate;
            }
            require(singleton!=null,label+" native engine singleton found");singleton.setAccessible(true);
            Object previousEngine=singleton.get(null),engine=allocate.invoke(unsafe,engineType);singleton.set(null,engine);
            try {
                exercise(loader,project,core,label,unsafe,allocate,engineType,engine);
            } finally {singleton.set(null,previousEngine);}
        }
    }
    private static void exercise(ClassLoader loader,Path project,Path core,String label,Object unsafe,Method allocate,
                                 Class<?> engineType,Object engine) throws Throwable {
        Class<?> beamType=Class.forName(beamClass(core),true,loader);
        Class<?> weapon=Class.forName("com.fs.starfarer.api.combat.WeaponAPI",true,loader);
        require(weapon.isAssignableFrom(beamType),label+" discovered beam implements actual WeaponAPI");
        Object beam=allocate.invoke(unsafe,beamType);
        Method setFire=weapon.getMethod("setForceFireOneFrame",boolean.class),setNoFire=weapon.getMethod("setForceNoFireOneFrame",boolean.class);
        Method getFire=beamType.getMethod("isForceFireOneFrame"),getNoFire=beamType.getMethod("isForceNoFireOneFrame");
        Method beamAdvance=beamType.getMethod("advance",boolean.class,Object.class,float.class);
        Class<?> effectType=Class.forName("com.fs.starfarer.api.combat.EveryFrameWeaponEffectPlugin",true,loader);
        Field effect=null;
        for(Field candidate:beamType.getDeclaredFields())if(candidate.getType()==effectType) {
            require(effect==null,label+" unique actual native effect hook");effect=candidate;
        }
        require(effect!=null,label+" actual native effect hook found");effect.setAccessible(true);
        int[] beamSteps={0},drivers={0},tails={0};List<String> timeline=new ArrayList<>();
        effect.set(beam,java.lang.reflect.Proxy.newProxyInstance(loader,new Class<?>[]{effectType},(p,m,a)->{
            if(m.getName().equals("advance")) {
                beamSteps[0]++;timeline.add("beam:"+beamSteps[0]);
                require(!(boolean)getFire.invoke(beam),label+" native beam consumed fire before effect");
                require(!(boolean)getNoFire.invoke(beam),label+" native beam consumed noFire before effect");
                throw new PrefixComplete();
            }
            return objectMethod(p,m,a);
        }));
        setFire.invoke(beam,true);setNoFire.invoke(beam,true);
        require((boolean)getFire.invoke(beam)&&(boolean)getNoFire.invoke(beam),label+" native setters write flags");
        prefix(beamAdvance,beam,false,null,1f/60);
        require(beamSteps[0]==1,label+" actual beam prefix reached effect");
        setFire.invoke(beam,true);setNoFire.invoke(beam,false);prefix(beamAdvance,beam,false,null,1f/60);
        require(!(boolean)getFire.invoke(beam),label+" single-frame fire is consumed");
        prefix(beamAdvance,beam,false,null,1f/60);
        require(beamSteps[0]==3,label+" another native substep has no retained fire");

        Class<?> shipType=Class.forName("com.fs.starfarer.combat.entities.Ship",true,loader);
        Class<?> shipApi=Class.forName("com.fs.starfarer.api.combat.ShipAPI",true,loader);
        Object ship=allocate.invoke(unsafe,shipType);Method shipAdvance=shipType.getMethod("advance",float.class);
        // Verified against the public getter, so a changed obfuscation cannot silently seed another field.
        Field player=field(engineType,"OO0000");require(player.getType()==shipType,label+" native player descriptor");
        Object playerShip=allocate.invoke(unsafe,shipType);player.set(engine,playerShip);
        require(engineType.getMethod("getPlayerShip").invoke(engine)==playerShip,label+" fixture player matches native getter");
        Class<?> driverType=Class.forName("coop.combat.CoopCombatNativeSteps",true,loader);
        require(Path.of(driverType.getProtectionDomain().getCodeSource().getLocation().toURI()).equals(project.resolve("jars/coop.jar")),label+" driver loaded from final production JAR");
        Class<?> engineApi=Class.forName("com.fs.starfarer.api.combat.CombatEngineAPI",true,loader);
        long[] nanos={1_000_000_000L},expectedNow={1_000L};
        BiConsumer<Object,Long> driver=(actualShip,now)->{
            require(actualShip==ship,label+" production callback preserves native ship identity");
            require(now==expectedNow[0],label+" production callback uses prepared clock anchor");
            drivers[0]++;timeline.add("driver:"+drivers[0]);
            try{setFire.invoke(beam,true);setNoFire.invoke(beam,false);}catch(ReflectiveOperationException failure){throw new AssertionError(failure);}
        };
        Constructor<?> constructor=driverType.getDeclaredConstructor(engineApi,BiConsumer.class,LongSupplier.class);constructor.setAccessible(true);
        Object steps=constructor.newInstance(engine,driver,(LongSupplier)()->nanos[0]);
        Method prepare=method(driverType,"prepare",shipApi,long.class),forget=method(driverType,"forget",shipApi),
                seconds=method(driverType,"seconds",shipApi),baseline=method(driverType,"baseline"),cleanup=method(driverType,"cleanup");
        require((boolean)prepare.invoke(steps,ship,1_000L),label+" production prepare registers native listener");
        Class<?> listenerType=Class.forName("com.fs.starfarer.api.combat.listeners.AdvanceableListener",true,loader);
        List<?> listeners=(List<?>)shipType.getMethod("getListeners",Class.class).invoke(ship,listenerType);
        require(listeners.size()==1&&listeners.get(0).getClass().getEnclosingClass()==driverType,label+" actual Ship owns final-JAR Step listener");
        Object tail=java.lang.reflect.Proxy.newProxyInstance(loader,new Class<?>[]{listenerType},(p,m,a)->{
            if(m.getName().equals("advance")){tails[0]++;throw new PrefixComplete();}
            return objectMethod(p,m,a);
        });
        Method add=shipType.getMethod("addListener",Object.class),remove=shipType.getMethod("removeListener",Object.class);
        add.invoke(ship,tail);
        // These are explicit native prefixes, not a claim to execute CombatEngine's full fast-time loop.
        for(int step=1;step<=3;step++) {
            nanos[0]+=10_000_000L;expectedNow[0]+=10;
            prefix(shipAdvance,ship,step*.01f);
            require(drivers[0]==step&&tails[0]==step,label+" actual Ship calls production driver before tail on step "+step);
            require((boolean)getFire.invoke(beam),label+" actual native ship listener refreshes real beam flag "+step);
            prefix(beamAdvance,beam,false,null,step*.01f);
        }
        require(Math.abs((double)seconds.invoke(steps,ship)-.06)<1e-6,label+" production driver records actual native amounts");
        engineType.getMethod("setPaused",boolean.class).invoke(engine,true);
        prefix(shipAdvance,ship,.02f);
        require(drivers[0]==3&&!(boolean)getFire.invoke(beam),label+" paused native engine does not drive weapons");
        require(Math.abs((double)seconds.invoke(steps,ship)-.06)<1e-6,label+" pause does not accumulate native time");
        engineType.getMethod("setPaused",boolean.class).invoke(engine,false);
        int beforeZero=tails[0];
        // Zero amount skips all native AdvanceableListeners; this deliberately incomplete ship
        // reaches an expected missing-scene NPE later. A listener/driver assertion is never swallowed.
        try {invoke(shipAdvance,ship,0f);throw new AssertionError("zero amount unexpectedly completed a scene-less ship");}
        catch(NullPointerException expected){require(expected.getStackTrace()[0].getClassName().equals(shipType.getName()),label+" zero-dt stop is in actual Ship");}
        require(drivers[0]==3&&tails[0]==beforeZero,label+" native zero-dt bypasses both listeners");
        forget.invoke(steps,ship);prefix(shipAdvance,ship,.02f);
        require(drivers[0]==3&&!(boolean)getFire.invoke(beam),label+" forget removes production listener from actual Ship");
        require((double)seconds.invoke(steps,ship)==0,label+" forgotten ship has no retained clock");
        remove.invoke(ship,tail);
        require((boolean)prepare.invoke(steps,ship,2_000L),label+" ship can be prepared after forget");
        expectedNow[0]=2_000L;add.invoke(ship,tail);prefix(shipAdvance,ship,.01f);
        require(drivers[0]==4&&(boolean)getFire.invoke(beam),label+" re-prepared actual ship drives once");
        prefix(beamAdvance,beam,false,null,.01f);
        baseline.invoke(steps);prefix(shipAdvance,ship,.01f);
        require(drivers[0]==4&&!(boolean)getFire.invoke(beam),label+" baseline removes native listener");
        cleanup.invoke(steps);cleanup.invoke(steps);
        require(!(boolean)prepare.invoke(steps,ship,3_000L),label+" closed production hook cannot re-register");
        prefix(shipAdvance,ship,.01f);
        require(drivers[0]==4,label+" closed hook cannot receive native callback");
        System.out.println("PROFILE assertions="+assertions+" profile="+label+" nativeBeam="+beamType.getName()+" beamPrefixes="+beamSteps[0]
                +" productionDriverCalls="+drivers[0]+" timeline="+timeline+"; Linux JVM and timer; bounded native prefixes only");
    }
    private static Object objectMethod(Object proxy,Method method,Object[] args) {
        return switch(method.getName()){case "equals"->proxy==args[0];case "hashCode"->System.identityHashCode(proxy);case "toString"->"bounded-native-prefix-listener";default->null;};
    }
    private static void prefix(Method method,Object target,Object... args) throws Throwable {
        try{invoke(method,target,args);throw new AssertionError("native prefix unexpectedly completed");}
        catch(PrefixComplete expected){}
    }
    private static Object invoke(Method method,Object target,Object... args) throws Throwable {
        try{return method.invoke(target,args);}catch(InvocationTargetException failure){throw failure.getCause();}
    }
    private static Field field(Class<?> owner,String name) throws Exception {Field value=owner.getDeclaredField(name);value.setAccessible(true);return value;}
    private static Method method(Class<?> owner,String name,Class<?>... args) throws Exception {Method value=owner.getDeclaredMethod(name,args);value.setAccessible(true);return value;}
    private static Path property(String name){return Path.of(Objects.requireNonNull(System.getProperty(name),name));}
    private static void require(boolean condition,String message){if(!condition)throw new AssertionError(message);assertions++;}
}
