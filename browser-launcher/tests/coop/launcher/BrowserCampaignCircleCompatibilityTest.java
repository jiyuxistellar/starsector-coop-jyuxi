package coop.launcher;

import java.lang.reflect.Method;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

/** Resolves production presentation adapters against actual supplied engines; no native rendering. */
public final class BrowserCampaignCircleCompatibilityTest {
    private static int assertions;
    public static void main(String[] args) throws Throwable {
        if(args.length==0) {
            // These supplied obfuscated engines use non-Java method names; native game launch
            // already requires -noverify. Scope that requirement to this isolated test JVM.
            List<String> command=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                    "-noverify","-Djava.awt.headless=true"));
            for(String property:List.of("coop.test.project","coop.test.inputs","coop.test.linuxGame","coop.test.latestWindowsGame"))
                command.add("-D"+property+"="+System.getProperty(property));
            command.addAll(List.of("-cp",System.getProperty("java.class.path"),BrowserCampaignCircleCompatibilityTest.class.getName(),"native"));
            Process child=new ProcessBuilder(command).inheritIO().start();
            if(!child.waitFor(120,TimeUnit.SECONDS)){child.destroyForcibly();throw new AssertionError("Native circle probe timeout");}
            if(child.exitValue()!=0)throw new AssertionError("Native circle probe failed: "+child.exitValue());
            return;
        }
        Path project=Path.of(System.getProperty("coop.test.project"));
        Path inputs=Path.of(System.getProperty("coop.test.inputs"));
        Path linux=Path.of(System.getProperty("coop.test.linuxGame"));
        Path optimized=Path.of(System.getProperty("coop.test.latestWindowsGame"));
        Path temporary=Files.createTempDirectory("coop-circle-compat-");
        try {
            check(project,linux,"linux","com.fs.starfarer.campaign.util.A","Ó00000");
            for(String platform:List.of("win","mac")) {
                Path archive;
                try(var files=Files.list(inputs)) {
                    archive=files.filter(p->p.getFileName().toString().contains("starsector_"+platform+"-0.98a-RC8"))
                            .findFirst().orElseThrow();
                }
                Path engine=extract(archive,temporary.resolve(platform));
                check(project,engine,platform,platform.equals("mac")?"com.fs.starfarer.campaign.util.oOOO":"com.fs.starfarer.campaign.util.super",
                        platform.equals("mac")?"Object":"Ó00000");
            }
            check(project,extract(optimized,temporary.resolve("win-cn")),"win-cn","com.fs.starfarer.campaign.util.super","Ó00000");
            System.out.println("PASS "+assertions+" assertions; four actual engine descriptors, native shield calls and circle alpha continuity; no graphical game acceptance");
        } finally {
            try(var paths=Files.walk(temporary)) {
                for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }
    private static Path extract(Path archive,Path destination) throws Exception {
        Files.createDirectories(destination);
        try(var zip=new ZipFile(archive.toFile())) {
            for(String jar:List.of("starfarer_obf.jar","starfarer.api.jar","fs.common_obf.jar")) {
                var entry=zip.stream().filter(e->e.getName().endsWith("/"+jar)||e.getName().equals(jar)).findFirst().orElseThrow();
                try(var stream=zip.getInputStream(entry)){Files.copy(stream,destination.resolve(jar));}
            }
        }
        return destination;
    }
    private static void check(Path project,Path nativeCore,String label,String indicatorName,String accessor) throws Throwable {
        List<URL> urls=new ArrayList<>();
        urls.add(project.resolve("jars/coop.jar").toUri().toURL());
        for(String jar:List.of("starfarer_obf.jar","starfarer.api.jar","fs.common_obf.jar"))urls.add(nativeCore.resolve(jar).toUri().toURL());
        try(var paths=Files.list(project.resolve("offline-deps/starsector-core"))) {
            for(Path p:paths.filter(p->p.toString().endsWith(".jar")&&!Set.of("starfarer_obf.jar","starfarer.api.jar","fs.common_obf.jar").contains(p.getFileName().toString())).toList())urls.add(p.toUri().toURL());
        }
        try(var loader=new URLClassLoader(urls.toArray(URL[]::new),ClassLoader.getPlatformClassLoader())) {
            Class<?> fleet=Class.forName("com.fs.starfarer.campaign.fleet.CampaignFleet",false,loader);
            Class<?> adapter=Class.forName("coop.fleet.CoopPlayerPresenceVisuals",true,loader);
            var constructor=adapter.getDeclaredConstructor();constructor.setAccessible(true);
            var bind=adapter.getDeclaredMethod("bind",Class.class);bind.setAccessible(true);
            bind.invoke(constructor.newInstance(),fleet);
            Class<?> indicator=fleet.getMethod("getIndicator").getReturnType();
            require(indicator.getName().equals(indicatorName),label+" native indicator descriptor");
            var resolver=adapter.getDeclaredMethod("circleFaderMethod",Class.class);resolver.setAccessible(true);
            MethodHandle main=(MethodHandle)resolver.invoke(null,indicator);
            Class<?> fader=Class.forName("com.fs.graphics.util.Fader",true,loader);
            require(main.type().equals(MethodType.methodType(Object.class,Object.class))
                    &&indicator.getMethod(accessor).getReturnType()==fader
                    &&indicator.getMethod("ô00000").getReturnType()==fader,label+" exact Fader types");
            var fc=fader.getConstructor(float.class,float.class,float.class);
            Object circle=fc.newInstance(.1f,.25f,.25f),pulse=fc.newInstance(0f,.25f,.5f);
            var stabilize=adapter.getDeclaredMethod("stabilize",fader,fader);stabilize.setAccessible(true);
            Method out=fader.getMethod("fadeOut"),in=fader.getMethod("fadeIn"),bounce=fader.getMethod("setBounceDown",boolean.class),advance=fader.getMethod("advance",float.class),brightness=fader.getMethod("getBrightness");
            for(int i=0;i<240;i++) {
                out.invoke(circle);bounce.invoke(pulse,true);in.invoke(pulse);
                stabilize.invoke(null,circle,pulse);advance.invoke(circle,1/60f);advance.invoke(pulse,1/60f);
                require(((Number)brightness.invoke(circle)).floatValue()==1f,label+" steady main brightness");
                require(((Number)brightness.invoke(pulse)).floatValue()==0f,label+" no selection bounce");
            }
            checkNativeEngagementPulse(loader,fleet,indicator,fader,adapter,label,accessor);
        }
    }

    private static void checkNativeEngagementPulse(ClassLoader loader,Class<?> fleet,Class<?> indicator,
                                                   Class<?> fader,Class<?> adapter,String label,String accessor) throws Throwable {
        // Constructor-free native fixtures avoid creating textures/OpenGL. The methods under test
        // are the actual supplied CampaignFleet methods, not simulated API implementations.
        Class<?> unsafeClass=Class.forName("sun.misc.Unsafe");
        Field unsafeField=unsafeClass.getDeclaredField("theUnsafe");unsafeField.setAccessible(true);
        Object unsafe=unsafeField.get(null);
        Method allocate=unsafeClass.getMethod("allocateInstance",Class.class);
        Method advance=fader.getMethod("advance",float.class),brightness=fader.getMethod("getBrightness");
        Method setNoEngaging=fleet.getMethod("setNoEngaging",float.class);
        Method canBeEngaged=fleet.getMethod("canBeEngaged");
        Method noCombatPulse=fleet.getMethod("getNoCombatPulse");
        require(noCombatPulse.getReturnType()==fader,label+" exact engagement-pulse descriptor");
        MethodHandle main=(MethodHandle)accessible(adapter.getDeclaredMethod("circleFaderMethod",Class.class)).invoke(null,indicator);
        Method selection=indicator.getMethod("ô00000");
        Method oldStabilize=accessible(adapter.getDeclaredMethod("stabilize",fader,fader));
        Object oldFleet=nativeFleet(fleet,indicator,fader,unsafe,allocate);
        Object oldIndicator=fleet.getMethod("getIndicator").invoke(oldFleet);
        // The production handle is adapted to (Object)->Object; compare its real result with the
        // audited platform accessor rather than casting the handle back to reflection metadata.
        require(main.invoke(oldIndicator)==indicator.getMethod(accessor).invoke(oldIndicator),label+" actual main accessor");
        float oldMin=1,oldMax=0;
        for(int frame=0;frame<240;frame++) {
            if(frame%15==0)setNoEngaging.invoke(oldFleet,1f);
            oldStabilize.invoke(null,main.invoke(oldIndicator),selection.invoke(oldIndicator));
            Object pulse=noCombatPulse.invoke(oldFleet);
            advance.invoke(pulse,1/60f);
            float alpha=.75f+.25f*(1-((Number)brightness.invoke(pulse)).floatValue());
            oldMin=Math.min(oldMin,alpha);oldMax=Math.max(oldMax,alpha);
        }
        require(oldMax-oldMin>.20f,label+" reproduces old correction's missed native pulse");

        Class<?> mirrorType=Class.forName("coop.fleet.CoopFleetMirror",true,loader);
        Method shield=mirrorType.getMethod("assertEngagementShield",long.class);
        Method sensors=mirrorType.getMethod("assertSensorState");
        List<Object> nativeFleets=new ArrayList<>(),mirrors=new ArrayList<>();
        // Three remote players cover the one-host/three-guests case; the fourth fixture is an NPC.
        for(int index=0;index<4;index++) {
            Object nativeFleet=nativeFleet(fleet,indicator,fader,unsafe,allocate);
            Object mirror=mirrorType.getConstructor().newInstance();
            put(mirror,mirrorType,"mirrorFleet",nativeFleet);
            put(mirror,mirrorType,"playerMirror",index<3);
            nativeFleets.add(nativeFleet);mirrors.add(mirror);
        }
        float npcMin=1,npcMax=0;
        for(int frame=0;frame<300;frame++) {
            float dt=frame>=100&&frame<140?0:1/60f;
            for(int index=0;index<4;index++) {
                Object nativeFleet=nativeFleets.get(index),mirror=mirrors.get(index);
                // Production order: rate-limited engagement protection, then per-frame visuals.
                shield.invoke(mirror,frame*17L);
                sensors.invoke(mirror);
                Object pulse=noCombatPulse.invoke(nativeFleet);
                advance.invoke(pulse,dt);
                Field protection=fleet.getDeclaredField("noCombat");protection.setAccessible(true);
                Object guard=protection.get(nativeFleet);
                advance.invoke(guard,dt);
                require(!(boolean)fader.getMethod("isIdle").invoke(guard),label+" protection has not expired");
                require(!(boolean)canBeEngaged.invoke(nativeFleet),label+" native engagement remains blocked");
                float alpha=.75f+.25f*(1-((Number)brightness.invoke(pulse)).floatValue());
                if(index<3) {
                    require(alpha==1f,label+" remote player constant native rendered alpha including pause");
                    Object nativeIndicator=fleet.getMethod("getIndicator").invoke(nativeFleet);
                    require(((Number)brightness.invoke(main.invoke(nativeIndicator))).floatValue()==1f,label+" main circle stays visible");
                    require(((Number)brightness.invoke(selection.invoke(nativeIndicator))).floatValue()==0f,label+" selection stays stable");
                } else {
                    npcMin=Math.min(npcMin,alpha);npcMax=Math.max(npcMax,alpha);
                }
            }
        }
        require(npcMax-npcMin>.20f,label+" NPC native feedback was not suppressed");
        System.out.println("PASS "+label+" native setNoEngaging: old alpha="+oldMin+".."+oldMax
                +"; player alpha=1; NPC pulse preserved; native canBeEngaged=false");
    }

    private static Object nativeFleet(Class<?> fleet,Class<?> indicator,Class<?> fader,
                                      Object unsafe,Method allocate) throws Exception {
        Object nativeFleet=allocate.invoke(unsafe,fleet);
        Object nativeIndicator=allocate.invoke(unsafe,indicator);
        var fc=fader.getConstructor(float.class,float.class,float.class);
        // Only renderer/protection dependencies are initialized. No campaign world is created.
        for(Field field:indicator.getDeclaredFields())if(field.getType()==fader) {
            field.setAccessible(true);field.set(nativeIndicator,fc.newInstance(0f,.25f,.25f));
        }
        Class<?> base=fleet.getSuperclass();
        put(nativeFleet,base,"indicator",nativeIndicator);
        put(nativeFleet,base,"sensorFader",fc.newInstance(1f,.25f,.25f));
        put(nativeFleet,base,"sensorContactFader",fc.newInstance(1f,.25f,.25f));
        put(nativeFleet,fleet,"noCombatPulse",fader.getConstructor(float.class,float.class,float.class,boolean.class,boolean.class)
                .newInstance(0f,.1f,.1f,true,true));
        return nativeFleet;
    }
    private static Method accessible(Method method) { method.setAccessible(true);return method; }
    private static void put(Object target,Class<?> owner,String name,Object value) throws Exception {
        Field field=owner.getDeclaredField(name);field.setAccessible(true);field.set(target,value);
    }
    private static void require(boolean condition,String label) {
        if(!condition)throw new AssertionError(label);
        assertions++;
    }
}
