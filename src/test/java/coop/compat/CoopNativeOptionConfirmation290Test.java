package coop.compat;

import com.fs.starfarer.api.campaign.*;
import java.awt.Color;
import java.lang.reflect.Field;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Executes native panel queries without constructing graphical controls or a GL context. */
class CoopNativeOptionConfirmation290Test {
    static Object allocate(Class<?> type) throws Exception {
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        Field field = unsafeType.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Object unsafe = field.get(null);
        return unsafeType.getMethod("allocateInstance", Class.class).invoke(unsafe, type);
    }
    static void field(Object object, String fieldName, Object value) {
        try {
            Field field = object.getClass().getDeclaredField(coop.Rc8Fixture.field(fieldName));
            field.setAccessible(true);
            field.set(object, value);
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    static Object option(Object value) {
        try { return Class.forName("com.fs.starfarer.ui.newui.OoOO$o")
                .getConstructor(String.class, Object.class, Color.class, String.class)
                .newInstance("Attack station", value, Color.WHITE, null);
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    static Object metadata(Object record, String fieldName) {
        try { return record.getClass().getField(coop.Rc8Fixture.field(fieldName)).get(record); }
        catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    static OptionPanelAPI panel(Map<Object, Object> values) throws Exception {
        OptionPanelAPI panel = (OptionPanelAPI) allocate(Class.forName("com.fs.starfarer.ui.newui.OoOO"));
        field(panel, "void.String$if", values);
        return panel;
    }
    static Object button(boolean enabled) throws Exception {
        Object button = allocate(Class.forName("com.fs.starfarer.ui.n"));
        field(button, "ÓOÓO00", enabled);
        return button;
    }
    @Test void actualNativeLookupReturnsTrueForAPlainOptionButItRemainsEligible() throws Exception {
        Object attack = option("mktEngage");
        OptionPanelAPI panel = panel(Map.of(button(true), attack));
        assertTrue(panel.optionHasConfirmDelegate("mktEngage"), "reproduce the native method's actual lookup behavior");
        assertTrue(CoopNativeOptionConfirmation.canRelay(panel, "mktEngage"));
    }
    @Test void actualDisabledNativeButtonCannotBeAutomaticallySelected() throws Exception {
        Object attack = option("mktEngage");
        OptionPanelAPI panel = panel(Map.of(button(false), attack));
        assertTrue(panel.hasOption("mktEngage"));
        assertFalse(CoopNativeOptionConfirmation.canRelay(panel, "mktEngage"));
    }
    @TestFactory Collection<DynamicTest> actualNativeConfirmationFieldsAndPendingPromptRemainGuarded() {
        List<DynamicTest> cases = new ArrayList<>();
        for (String metadata : List.of("ø00000", "Õ00000", "õ00000", "Ò00000", "pending")) {
            cases.add(DynamicTest.dynamicTest(metadata, () -> {
                Object attack = option("mktEngage");
                OptionPanelAPI panel = panel(Map.of(button(true), attack));
                if (metadata.equals("pending")) field(panel, "ÒÓØO00", attack);
                else field(attack, metadata, metadata.equals("Ò00000")
                        ? api(StoryPointActionDelegate.class, (method, args) -> null) : "Confirm attack");
                assertFalse(CoopNativeOptionConfirmation.canRelay(panel, "mktEngage"));
            }));
        }
        return cases;
    }
    @Test void savedNativeSnapshotRestoresDisabledStateAndTrueConfirmationsIntoRebuiltOptions() throws Exception {
        Object attack = option("mktEngage");
        field(attack, "ø00000", "Confirm station attack");
        field(attack, "Õ00000", "Proceed");
        field(attack, "õ00000", "Cancel");
        StoryPointActionDelegate delegate = api(StoryPointActionDelegate.class, (method, args) -> null);
        Object story = option("storyAction");
        field(story, "Ò00000", delegate);
        Map<Object, Object> source = new LinkedHashMap<>();
        source.put(button(false), attack);
        source.put(button(true), story);
        List<?> snapshot = CoopNativeOptionConfirmation.saveOptions(panel(source));
        Map<Object, Object> rebuilt = new LinkedHashMap<>();
        Map<Object, Boolean> enabled = new LinkedHashMap<>();
        OptionPanelAPI target = api(OptionPanelAPI.class, (method, args) -> {
            if (method.equals("restoreSavedOptions")) {
                rebuilt.clear();
                for (Object saved : (List<?>) args[0]) {
                    Object id = metadata(saved, "Ö00000");
                    rebuilt.put(id, option(id));
                    enabled.put(id, true);
                }
            } else if (method.equals("addOptionConfirmation")) {
                Object record = rebuilt.get(args[0]);
                if (args.length == 2) field(record, "Ò00000", args[1]);
                else {
                    field(record, "ø00000", args[1]);
                    field(record, "Õ00000", args[2]);
                    field(record, "õ00000", args[3]);
                }
            } else if (method.equals("setEnabled")) enabled.put(args[0], (boolean) args[1]);
            return null;
        });
        CoopNativeOptionConfirmation.restoreSavedOptions(target, snapshot);
        assertEquals(Map.of("mktEngage", false, "storyAction", true), enabled);
        assertEquals("Confirm station attack", metadata(rebuilt.get("mktEngage"), "ø00000"));
        assertEquals("Proceed", metadata(rebuilt.get("mktEngage"), "Õ00000"));
        assertEquals("Cancel", metadata(rebuilt.get("mktEngage"), "õ00000"));
        assertSame(delegate, metadata(rebuilt.get("storyAction"), "Ò00000"));
    }
    @Test void unknownSavedRecordFormatsKeepTheConservativePanelFallback() {
        for (boolean confirms : List.of(false, true)) {
            OptionPanelAPI panel = api(OptionPanelAPI.class, (method, args) -> switch (method) {
                case "getSavedOptionList" -> List.of("custom-native-record");
                case "optionHasConfirmDelegate" -> confirms;
                default -> null;
            });
            assertEquals(!confirms, CoopNativeOptionConfirmation.canRelay(panel, "mktEngage"));
        }
    }
}
