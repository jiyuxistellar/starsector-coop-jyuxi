package coop.time;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.campaign.CoopBarAcceptanceWatcher;
import java.lang.invoke.MethodHandleInfo;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** An authentic RC8 script guard loads the production watcher and its nested classes.
 * Only guard debug settings and the campaign-service boundary are supplied by the harness.
 */
class CoopBountyEnrollmentScriptLoader116Test {
    private static final String GUARD = coop.Rc8Fixture.name("com.fs.starfarer.loading.scripts.B","com.fs.starfarer.loading.scripts.new");
    private static final String SETTINGS = "com.fs.starfarer.settings.StarfarerSettings";
    private static final String WATCHER = "coop.campaign.CoopBarAcceptanceWatcher";

    @TempDir static Path work;
    private static URLClassLoader nativeGuardLoader;
    private static ClassLoader guard;
    private FactoryAPI previousFactory;
    private SectorAPI previousSector;
    private SettingsAPI previousSettings;

    @BeforeAll static void setup() throws Exception {
        CoopBarReturnMemory297Test.nativeRoot = Files.createDirectory(work.resolve("memory"));
        CoopBarReturnMemory297Test.nativeRuntime();

        Path debugShell = Files.createDirectory(work.resolve("debug-settings"));
        Path settingsSource = debugShell.resolve(SETTINGS.replace('.', '/') + ".java");
        Files.createDirectories(settingsSource.getParent());
        Files.writeString(settingsSource, """
                package com.fs.starfarer.settings;
                public class StarfarerSettings {
                    public static boolean OÓ0000() { return false; }
                }
                """);
        CoopNativeFixtureCompiler297.compile(debugShell, "", settingsSource);
        URL engine = Path.of("offline-deps/starsector-core/starfarer_obf.jar").toAbsolutePath().toUri().toURL();
        nativeGuardLoader = new URLClassLoader(
                new URL[] {debugShell.toUri().toURL(), engine},
                CoopBountyEnrollmentScriptLoader116Test.class.getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals(GUARD) || name.equals(SETTINGS)) {
                    synchronized (getClassLoadingLock(name)) {
                        Class<?> type = findLoadedClass(name);
                        if (type == null) type = findClass(name);
                        if (resolve) resolveClass(type);
                        return type;
                    }
                }
                return super.loadClass(name, resolve);
            }
        };
        Class<?> guardType = Class.forName(GUARD, true, nativeGuardLoader);
        guard = (ClassLoader) guardType.getConstructor(ClassLoader.class)
                .newInstance(CoopBountyEnrollmentScriptLoader116Test.class.getClassLoader());
        assertThrows(SecurityException.class, () -> guard.loadClass("java.lang.reflect.Method"));
        assertSame(MethodHandleInfo.class, guard.loadClass("java.lang.invoke.MethodHandleInfo"));
    }

    @AfterAll static void cleanup() throws Exception {
        try {
            if (nativeGuardLoader != null) nativeGuardLoader.close();
        } finally {
            CoopBarReturnMemory297Test.closeNativeRuntime();
        }
    }

    @BeforeEach void setupCampaign() {
        previousFactory = Global.getFactory();
        previousSector = Global.getSector();
        previousSettings = Global.getSettings();
        Global.setSettings(CoopBarDecisionMemory304Test.nativeSettings(false));
        Global.setFactory(api(FactoryAPI.class, (name, args) ->
                name.equals("createCargo") ? CoopBountyAcceptanceCommit312Test.emptyCargo() : null));
    }

    @AfterEach void restoreCampaign() {
        Global.setFactory(previousFactory);
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
        coop.ui.CoopSessionIntelFeed.uninstall();
    }

    private static URLClassLoader guardedWatcherLoader() {
        URL mod = CoopBarAcceptanceWatcher.class.getProtectionDomain().getCodeSource().getLocation();
        return new URLClassLoader(new URL[] {mod}, guard) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals(WATCHER) || name.startsWith(WATCHER + "$")) {
                    synchronized (getClassLoadingLock(name)) {
                        Class<?> type = findLoadedClass(name);
                        if (type == null) type = findClass(name);
                        if (resolve) resolveClass(type);
                        return type;
                    }
                }
                return super.loadClass(name, resolve);
            }
        };
    }

    @TestFactory Collection<DynamicTest> acceptsOnlyExactlyEnrolledNativeBounties() {
        List<DynamicTest> tests = new ArrayList<>();
        for (String id : List.of("ucb", "mcb")) {
            for (String evidence : List.of("committed", "missing-intel", "other-script", "no-difficulty")) {
                tests.add(DynamicTest.dynamicTest(id + " " + evidence, () -> verifyNative(id, evidence)));
            }
        }
        return tests;
    }

    private static void verifyNative(String id, String evidence) throws Exception {
        String mode = evidence.equals("no-difficulty") ? "missing-difficulty" : "success";
        try (var rig = new CoopBountyAcceptanceCommit312Test.Rig(2, 1, mode);
             var content = new NativeBountyAcceptFixture(id, rig.view.local);
             var loader = guardedWatcherLoader()) {
            Global.setSector(rig.sector);
            rig.add(content.bounty);
            var type = loader.loadClass(WATCHER);
            assertSame(loader, type.getClassLoader());
            var watcher = type.getConstructor().newInstance();
            var poll = type.getMethod("poll");
            assertEquals(List.of(), poll.invoke(watcher));

            var failure = rig.acceptNative(id);
            if (evidence.equals("no-difficulty")) {
                assertInstanceOf(NullPointerException.class, failure);
            } else {
                assertNull(failure);
                assertTrue(rig.intel.contains(content.bounty));
                assertTrue(rig.scripts.contains(content.bounty));
            }
            if (evidence.equals("missing-intel")) {
                assertTrue(rig.intel.remove(content.bounty));
            } else if (evidence.equals("other-script")) {
                assertTrue(rig.scripts.remove(content.bounty));
                try (var other = new NativeBountyAcceptFixture(id, rig.view.local)) {
                    assertSame(content.bounty.getClass(), other.bounty.getClass());
                    rig.scripts.add(other.bounty);
                }
            }

            assertEquals(evidence.equals("committed") ? List.of(id) : List.of(), poll.invoke(watcher));
            assertEquals(List.of(), poll.invoke(watcher), "a committed acceptance can be reported only once");
        }
    }

    @Test void aNonpublicModOverrideRetainsItsDifferentAcceptanceContract() throws Exception {
        try (var rig = new CoopBountyAcceptanceCommit312Test.Rig(2, 1, "success");
             var loader = guardedWatcherLoader()) {
            var bounty = new CoopBountyAcceptanceCommit312Test.ReplacedAcceptBounty("mod-bounty", rig);
            rig.add(bounty);
            var type = loader.loadClass(WATCHER);
            var watcher = type.getConstructor().newInstance();
            var poll = type.getMethod("poll");
            assertEquals(List.of(), poll.invoke(watcher));
            assertNull(rig.acceptNative("mod-bounty"));
            assertEquals(1, bounty.accepted);
            assertTrue(rig.intel.isEmpty());
            assertTrue(rig.scripts.isEmpty());
            assertEquals(List.of("mod-bounty"), poll.invoke(watcher));
            assertEquals(List.of(), poll.invoke(watcher));
        }
    }
}
