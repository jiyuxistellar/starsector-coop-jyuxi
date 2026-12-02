package coop.compat;

import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.StoryPointActionDelegate;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Runs the delivered adapter behind the supplied engine's actual script restriction filter. */
class CoopNativeOptionScriptLoader291Test {
    private static final String HELPER = "coop.compat.CoopNativeOptionConfirmation";

    private static final class Sandbox implements AutoCloseable {
        private final Map<Field, Object> settings = new LinkedHashMap<>();
        final List<String> denied = new ArrayList<>();
        final ClassLoader filter;
        final Class<?> helper;

        Sandbox() throws Exception {
            for (Field field : Class.forName("com.fs.starfarer.settings.StarfarerSettings").getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) && field.getType() == JSONObject.class) {
                    field.setAccessible(true);
                    settings.put(field, field.get(null));
                    field.set(null, new JSONObject("{\"devMode\":false}"));
                }
            }
            ClassLoader parent = getClass().getClassLoader();
            Class<?> nativeFilter;
            try { nativeFilter = Class.forName("com.fs.starfarer.loading.scripts.B"); }
            catch (ClassNotFoundException linuxProfile) {
                nativeFilter = Class.forName("com.fs.starfarer.loading.scripts.new");
            }
            filter = (ClassLoader) nativeFilter.getConstructor(ClassLoader.class).newInstance(parent);
            ClassLoader scripts = new ClassLoader(filter) {
                @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    synchronized (getClassLoadingLock(name)) {
                        if (name.equals(HELPER) || name.startsWith(HELPER + "$")) {
                            Class<?> type = findLoadedClass(name);
                            if (type == null) {
                                try (var input = parent.getResourceAsStream(name.replace('.', '/') + ".class")) {
                                    if (input == null) throw new ClassNotFoundException(name);
                                    byte[] bytes = input.readAllBytes();
                                    type = defineClass(name, bytes, 0, bytes.length);
                                } catch (IOException failure) {
                                    throw new ClassNotFoundException(name, failure);
                                }
                            }
                            if (resolve) resolveClass(type);
                            return type;
                        }
                        try { return super.loadClass(name, resolve); }
                        catch (SecurityException failure) {
                            denied.add(name);
                            throw failure;
                        }
                    }
                }
            };
            helper = scripts.loadClass(HELPER);
            assertSame(scripts, helper.getClassLoader(), "execute the production bytes inside the script filter");
        }

        Object invoke(String method, Class<?>[] signature, Object... args) throws Throwable {
            try { return helper.getMethod(method, signature).invoke(null, args); }
            catch (InvocationTargetException failure) { throw failure.getCause(); }
        }

        boolean canRelay(OptionPanelAPI panel, Object option) throws Throwable {
            return (boolean) invoke("canRelay", new Class<?>[]{OptionPanelAPI.class, Object.class}, panel, option);
        }

        List<?> save(OptionPanelAPI panel) throws Throwable {
            return (List<?>) invoke("saveOptions", new Class<?>[]{OptionPanelAPI.class}, panel);
        }

        void restore(OptionPanelAPI panel, List<?> options) throws Throwable {
            invoke("restoreSavedOptions", new Class<?>[]{OptionPanelAPI.class, List.class}, panel, options);
        }

        @Override public void close() throws Exception {
            for (var entry : settings.entrySet()) entry.getKey().set(null, entry.getValue());
        }
    }

    @Test void actualGameFilterKeepsBothReflectionEntryPointsForbidden() throws Exception {
        try (var sandbox = new Sandbox()) {
            assertThrows(SecurityException.class, () -> sandbox.filter.loadClass("java.lang.reflect.Method"));
            assertThrows(SecurityException.class, () -> sandbox.filter.loadClass("java.lang.reflect.Field"));
        }
    }

    @TestFactory Collection<DynamicTest> everyRemoteSeatCanSaveAndRestoreNativeStationOptionsInTheGameSandbox() {
        var cases = new ArrayList<DynamicTest>();
        for (int count : List.of(2, 3, 4)) {
            int players = count;
            cases.add(DynamicTest.dynamicTest(players + " players with actual script restrictions", () -> {
                try (var sandbox = new Sandbox()) {
                    assertThrows(SecurityException.class, () -> sandbox.filter.loadClass("java.lang.reflect.Method"));
                    for (int seat = 1; seat < players; seat++) verifyNativeOptions(sandbox, seat);
                    assertTrue(sandbox.denied.isEmpty(), () -> "adapter requested forbidden classes " + sandbox.denied);
                }
            }));
        }
        return cases;
    }

    private static void verifyNativeOptions(Sandbox sandbox, int seat) throws Throwable {
        String attackId = "mktEngage";
        String disabledId = "disabled-" + seat;
        String confirmedId = "confirmation-" + seat;
        String storyId = "story-" + seat;
        Object attack = CoopNativeOptionConfirmation290Test.option(attackId);
        Object disabled = CoopNativeOptionConfirmation290Test.option(disabledId);
        Object confirmed = CoopNativeOptionConfirmation290Test.option(confirmedId);
        Object story = CoopNativeOptionConfirmation290Test.option(storyId);
        CoopNativeOptionConfirmation290Test.field(confirmed, "ø00000", "Confirm attack " + seat);
        CoopNativeOptionConfirmation290Test.field(confirmed, "Õ00000", "Proceed");
        CoopNativeOptionConfirmation290Test.field(confirmed, "õ00000", "Cancel");
        StoryPointActionDelegate delegate = api(StoryPointActionDelegate.class, (method, args) -> null);
        CoopNativeOptionConfirmation290Test.field(story, "Ò00000", delegate);
        var buttons = new LinkedHashMap<Object, Object>();
        buttons.put(CoopNativeOptionConfirmation290Test.button(true), attack);
        buttons.put(CoopNativeOptionConfirmation290Test.button(false), disabled);
        buttons.put(CoopNativeOptionConfirmation290Test.button(true), confirmed);
        buttons.put(CoopNativeOptionConfirmation290Test.button(true), story);
        OptionPanelAPI panel = CoopNativeOptionConfirmation290Test.panel(buttons);

        assertTrue(panel.optionHasConfirmDelegate(attackId), "the real native lookup still reports a plain option");
        List<?> snapshot = assertDoesNotThrow(() -> sandbox.save(panel), "native menu capture must run inside the game sandbox");
        assertTrue(sandbox.canRelay(panel, attackId));
        assertFalse(sandbox.canRelay(panel, disabledId));
        assertFalse(sandbox.canRelay(panel, confirmedId));
        assertFalse(sandbox.canRelay(panel, storyId));

        var rebuilt = new LinkedHashMap<Object, Object>();
        var enabled = new LinkedHashMap<Object, Boolean>();
        OptionPanelAPI target = api(OptionPanelAPI.class, (method, args) -> {
            if (method.equals("restoreSavedOptions")) {
                rebuilt.clear();
                enabled.clear();
                for (Object saved : (List<?>) args[0]) {
                    Object id = CoopNativeOptionConfirmation290Test.metadata(saved, "Ö00000");
                    rebuilt.put(id, CoopNativeOptionConfirmation290Test.option(id));
                    enabled.put(id, true);
                }
            } else if (method.equals("addOptionConfirmation")) {
                Object record = rebuilt.get(args[0]);
                if (args.length == 2) CoopNativeOptionConfirmation290Test.field(record, "Ò00000", args[1]);
                else {
                    CoopNativeOptionConfirmation290Test.field(record, "ø00000", args[1]);
                    CoopNativeOptionConfirmation290Test.field(record, "Õ00000", args[2]);
                    CoopNativeOptionConfirmation290Test.field(record, "õ00000", args[3]);
                }
            } else if (method.equals("setEnabled")) enabled.put(args[0], (boolean) args[1]);
            return null;
        });
        assertDoesNotThrow(() -> sandbox.restore(target, snapshot));
        assertEquals(Map.of(attackId, true, disabledId, false, confirmedId, true, storyId, true), enabled);
        assertEquals("Confirm attack " + seat, CoopNativeOptionConfirmation290Test.metadata(rebuilt.get(confirmedId), "ø00000"));
        assertSame(delegate, CoopNativeOptionConfirmation290Test.metadata(rebuilt.get(storyId), "Ò00000"));
        // Restoring the same native snapshot again preserves each player's original state.
        assertDoesNotThrow(() -> sandbox.restore(target, snapshot));
        assertFalse(enabled.get(disabledId));
    }
}
