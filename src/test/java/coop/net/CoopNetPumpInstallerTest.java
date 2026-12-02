package coop.net;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CoopNetPumpInstallerTest {
    @Test
    void installsPumpAsTransientScriptSoItIsNotSaved() {
        RecordingSector recording = new RecordingSector();
        SectorAPI sector = recording.proxy();
        CoopNetService service = new CoopNetService();

        var installed = CoopNetPumpInstaller.install(sector, service);
        try {
            assertEquals(List.of(CoopNetPump.class), recording.persistentRemovals);
            assertEquals(List.of(CoopNetPump.class), recording.transientRemovals);
            assertEquals(0, recording.persistentScripts.size(), "network pump must not enter saved script list");
            assertEquals(1, recording.transientScripts.size());
            assertInstanceOf(CoopNetPump.class, recording.transientScripts.get(0));
        } finally {
            installed.close();
        }
    }

    @Test
    void failedTransientAttachmentClosesThePartiallyRegisteredSession() {
        var settings = Global.getSettings();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            var recording = new RecordingSector();
            recording.rejectAfterAdding = true;
            assertThrows(IllegalStateException.class, () -> CoopNetPumpInstaller.install(recording.proxy(),
                    new coop.testing.RecordingNetService(CoopConnectionRole.HOST)));
            assertTrue(recording.lastAdded.isDone());
            assertTrue(recording.transientScripts.isEmpty());
            assertNull(coop.combat.CoopBattleBridge.active());
        } finally {
            Global.setSettings(settings);
        }
    }

    @Test
    void replacingExistingScriptsClosesTheirRuntimeBeforePublishingTheNewPump() {
        var settings = Global.getSettings();
        CoopNetPump old = null, current = null;
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            RecordingSector recording = new RecordingSector();
            old = new CoopNetPump(new coop.testing.RecordingNetService(CoopConnectionRole.HOST), () -> 1000L);
            recording.persistentScripts.add(old);
            recording.transientScripts.add(old); // Defensive identity dedupe across both engine lists.
            current = CoopNetPumpInstaller.install(recording.proxy(),
                    new coop.testing.RecordingNetService(CoopConnectionRole.HOST));
            assertTrue(old.isDone());
            assertFalse(current.isDone());
            assertEquals(List.of(current), recording.transientScripts);
            assertTrue(recording.persistentScripts.isEmpty());
            var active = coop.combat.CoopBattleBridge.active();
            old.close();
            assertSame(active, coop.combat.CoopBattleBridge.active());
        } finally {
            if (old != null) old.close();
            if (current != null) current.close();
            Global.setSettings(settings);
        }
    }

    private static final class RecordingSector {
        private final List<Class<?>> persistentRemovals = new ArrayList<>();
        private final List<Class<?>> transientRemovals = new ArrayList<>();
        private final List<EveryFrameScript> persistentScripts = new ArrayList<>();
        private final List<EveryFrameScript> transientScripts = new ArrayList<>();
        private EveryFrameScript lastAdded;
        private boolean rejectAfterAdding;

        private SectorAPI proxy() {
            return (SectorAPI) Proxy.newProxyInstance(
                    SectorAPI.class.getClassLoader(),
                    new Class<?>[]{SectorAPI.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "removeScriptsOfClass" -> {
                                persistentRemovals.add((Class<?>) args[0]);
                                persistentScripts.removeIf(((Class<?>) args[0])::isInstance);
                                return null;
                            }
                            case "removeTransientScriptsOfClass" -> {
                                transientRemovals.add((Class<?>) args[0]);
                                transientScripts.removeIf(((Class<?>) args[0])::isInstance);
                                return null;
                            }
                            case "addScript" -> {
                                persistentScripts.add((EveryFrameScript) args[0]);
                                return null;
                            }
                            case "addTransientScript" -> {
                                lastAdded = (EveryFrameScript) args[0];
                                transientScripts.add(lastAdded);
                                if (rejectAfterAdding) throw new IllegalStateException("engine registration failed");
                                return null;
                            }
                            case "getScripts" -> { return persistentScripts; }
                            case "getTransientScripts" -> { return transientScripts; }
                            default -> throw new UnsupportedOperationException(method.getName());
                        }
                    });
        }
    }
}
