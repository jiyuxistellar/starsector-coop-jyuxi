package coop.compat;

import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.StoryPointActionDelegate;
import com.fs.starfarer.api.ui.ButtonAPI;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Confirmation metadata for the audited RC8 native saved-option layouts. */
public final class CoopNativeOptionConfirmation {
    private static final String PC_PANEL = "com.fs.starfarer.ui.newui.OoOO";
    private static final String MAC_PANEL = "com.fs.starfarer.ui.newui.B";

    private CoopNativeOptionConfirmation() { }

    private static final class SavedOptions extends ArrayList<Object> {
        final Map<Object, Boolean> enabled;
        SavedOptions(List<?> options, Map<Object, Boolean> enabled) {
            super(options);
            this.enabled = enabled;
        }
    }

    private record Fields(MethodHandle id, MethodHandle text, MethodHandle yes, MethodHandle no,
                          MethodHandle delegate, MethodHandle story) {
        static Fields bind(Class<?> row, String panel, String id, String text, String yes, String no,
                           String delegate, String story) throws ReflectiveOperationException {
            var lookup = MethodHandles.publicLookup();
            Class<?> storyType = Class.forName(panel + "$Oo", false, row.getClassLoader());
            return new Fields(lookup.findGetter(row, id, Object.class),
                    lookup.findGetter(row, text, String.class), lookup.findGetter(row, yes, String.class),
                    lookup.findGetter(row, no, String.class), lookup.findGetter(row, delegate, StoryPointActionDelegate.class),
                    lookup.findGetter(row, story, storyType));
        }

        boolean plain(Object row) throws ReflectiveOperationException {
            return invoke(text, row) == null && invoke(yes, row) == null && invoke(no, row) == null
                    && invoke(delegate, row) == null && invoke(story, row) == null;
        }

        void restore(OptionPanelAPI panel, Object row) throws ReflectiveOperationException {
            Object option = invoke(id, row);
            String message = (String) invoke(text, row);
            String accept = (String) invoke(yes, row);
            String decline = (String) invoke(no, row);
            if (message != null || accept != null || decline != null)
                panel.addOptionConfirmation(option, message, accept, decline);
            var action = (StoryPointActionDelegate) invoke(delegate, row);
            if (action != null) panel.addOptionConfirmation(option, action);
            // The native restoreSavedOptions call already restores the story-point parameters.
        }
    }

    // The Windows and Linux classes share a name but have different typed public fields.
    // Cache by the actual row Class, so different game class loaders never share handles.
    private static final ClassValue<Fields> FIELDS = new ClassValue<>() {
        @Override protected Fields computeValue(Class<?> row) {
            try {
                if (row.getName().equals(MAC_PANEL + "$o"))
                    return Fields.bind(row, MAC_PANEL, "return", "ø00000", "Õ00000", "int", "Ò00000", "Object");
                try {
                    return Fields.bind(row, PC_PANEL, "Ö00000", "ø00000", "Õ00000", "õ00000", "Ò00000", "Ó00000");
                } catch (NoSuchFieldException differentLayout) {
                    return Fields.bind(row, PC_PANEL, "Ö00000", "float", "class", "õ00000", "new", "Ó00000");
                }
            } catch (ReflectiveOperationException unavailable) {
                throw new IllegalStateException("Unknown native option layout: " + row.getName(), unavailable);
            }
        }
    };

    private static boolean nativeRow(Object item) {
        if (item == null) return false;
        String name = item.getClass().getName();
        return name.equals(PC_PANEL + "$o") || name.equals(MAC_PANEL + "$o");
    }

    private static boolean nativePanel(OptionPanelAPI panel) {
        String name = panel.getClass().getName();
        return name.equals(PC_PANEL) || name.equals(MAC_PANEL);
    }

    public static List<?> saveOptions(OptionPanelAPI panel) {
        var options = panel.getSavedOptionList();
        return options == null ? null : new SavedOptions(options, enabledOptions(panel));
    }

    static StoryPointActionDelegate currentStory(OptionPanelAPI panel,Object id) {
        try {
            var saved=panel.getSavedOptionList();
            if (saved!=null) for (var item:saved) if (nativeRow(item)) {
                var fields=FIELDS.get(item.getClass());
                if (id==invoke(fields.id(),item) && invoke(fields.story(),item)!=null)
                    return (StoryPointActionDelegate)invoke(fields.delegate(),item);
            }
        } catch (ReflectiveOperationException | RuntimeException unknown) { return null; }
        return null;
    }

    public static boolean canRelay(OptionPanelAPI panel, Object option) {
        if (panel == null || panel.getOptionDataBeingConfirmed() != null) return false;
        try {
            if (Boolean.FALSE.equals(enabledOptions(panel).get(option))) return false;
            var saved = panel.getSavedOptionList();
            if (saved != null) for (Object item : saved) {
                if (!nativeRow(item)) continue;
                Fields fields = FIELDS.get(item.getClass());
                if (Objects.equals(invoke(fields.id(), item), option)) return fields.plain(item);
            }
            return !nativePanel(panel) && !panel.optionHasConfirmDelegate(option);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    public static void restoreSavedOptions(OptionPanelAPI panel, List<?> saved) {
        panel.restoreSavedOptions(saved);
        if (saved == null) return;
        for (Object item : saved) {
            if (!nativeRow(item)) continue;
            try {
                FIELDS.get(item.getClass()).restore(panel, item);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                throw new IllegalStateException("Native option confirmation could not be restored", unavailable);
            }
        }
        if (saved instanceof SavedOptions options)
            options.enabled.forEach(panel::setEnabled);
    }

    static ButtonAPI nativeButton(OptionPanelAPI panel,Object option) {
        if (!nativePanel(panel)) return null;
        try {
            var getter = MethodHandles.publicLookup().findVirtual(panel.getClass(),
                    "getButtonToItemMap", MethodType.methodType(Map.class));
            ButtonAPI found=null;
            for(var entry:((Map<?,?>)invoke(getter,panel)).entrySet()){
                Object row=entry.getValue();
                if(!nativeRow(row))return null;
                if(option==invoke(FIELDS.get(row.getClass()).id(),row)){
                    if(found!=null)return null;
                    found=(ButtonAPI)entry.getKey();
                }
            }
            return found;
        } catch(ReflectiveOperationException|RuntimeException unknown){return null;}
    }

    private static Map<Object, Boolean> enabledOptions(OptionPanelAPI panel) {
        var result = new LinkedHashMap<Object, Boolean>();
        if (!nativePanel(panel)) return result;
        try {
            var getter = MethodHandles.publicLookup().findVirtual(panel.getClass(),
                    "getButtonToItemMap", MethodType.methodType(Map.class));
            var buttons = (Map<?, ?>) invoke(getter, panel);
            for (var entry : buttons.entrySet()) {
                Object row = entry.getValue();
                if (!nativeRow(row)) throw new IllegalStateException("Unknown native option row");
                result.put(invoke(FIELDS.get(row.getClass()).id(), row), ((ButtonAPI) entry.getKey()).isEnabled());
            }
            return result;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            throw new IllegalStateException("Native option enabled state could not be read", unavailable);
        }
    }

    private static Object invoke(MethodHandle getter, Object receiver) throws ReflectiveOperationException {
        try {
            return getter.invoke(receiver);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new ReflectiveOperationException("Native public option access failed", failure);
        }
    }
}
