package coop.combat;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;

/** Run in a separate JVM with each *real supplied platform engine* on its classpath.
 * This proves member resolution and bounded field mutation, not native UI rendering or gameplay.
 * No fixture is allowed to replace the engine classes being tested. */
public final class CoopCrossPlatformEngineAdapterProbe {
    public static void main(String[] args) throws Exception {
        String platform = args.length == 0 ? "win" : args[0];
        String expectedDialog = platform.equals("mac") ? "com.fs.starfarer.ui.impl.M" : "com.fs.starfarer.ui.impl.oO0O";
        String expectedBar = platform.equals("linux") ? "com.fs.starfarer.campaign.ui.while" : "com.fs.starfarer.campaign.ui.N";
        String timerName = platform.equals("linux") ? "öÕOo00" : "if.String$do";
        Class<?> nativeAdapter = Class.forName("coop.presence.CoopDeploymentUiAccess$Native");
        Field dialogAdapter = nativeAdapter.getDeclaredField("DIALOG"); dialogAdapter.setAccessible(true);
        Field barAdapter = nativeAdapter.getDeclaredField("BAR"); barAdapter.setAccessible(true);
        Field dialog = (Field) dialogAdapter.get(null);
        Field bar = (Field) barAdapter.get(null);
        require(dialog.getName().equals("fdd") && dialog.getType().getName().equals(expectedDialog), "specific deployment dialog field/type");
        require(bar.getName().equals("ôoÖ000") && bar.getType().getName().equals(expectedBar), "specific primary bar, not same-shaped sibling");

        Class<?> combatState = Class.forName("com.fs.starfarer.combat.CombatState", false, nativeAdapter.getClassLoader());
        Class<?> warroomType = combatState.getMethod("getWarroom").getReturnType();
        Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); unsafeField.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);
        Object room = unsafe.allocateInstance(warroomType);
        Map<Field,Object> untouched = new LinkedHashMap<>();
        for (Field field : warroomType.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || Modifier.isFinal(field.getModifiers())) continue;
            field.setAccessible(true);
            if (field.getType() == float.class) { field.setFloat(room,13.75f); untouched.put(field,field.get(room)); }
            if (field.getType() == boolean.class) { field.setBoolean(room,true); untouched.put(field,field.get(room)); }
        }
        Field timer = warroomType.getDeclaredField(timerName); timer.setAccessible(true);
        Object ui = unsafe.allocateInstance(combatState);
        Field roomField = combatState.getDeclaredField("warroom");
        roomField.setAccessible(true);
        roomField.set(ui, room);
        CoopCombatAllySurvival.resetNativeReminder(ui);
        require(timer.getFloat(room) == 0f,"automatic five-second reminder accumulator reset");
        for (Map.Entry<Field,Object> entry : untouched.entrySet()) {
            if (!entry.getKey().equals(timer)) require(entry.getValue().equals(entry.getKey().get(room)),"unrelated timer/latch retained: "+entry.getKey().getName());
        }
        Class<?> driver = Class.forName("coop.fleet.CoopFullFidelitySystemDriver");
        var resolve = driver.getDeclaredMethod("resolveAdvancePair",Class.class); resolve.setAccessible(true);
        Class<?> location = Class.forName("com.fs.starfarer.campaign.BaseLocation",false,driver.getClassLoader());
        Object pair = resolve.invoke(null,location);
        for (String name : new String[]{"advance","advanceEvenIfPaused"}) {
            var getter = pair.getClass().getDeclaredMethod(name); getter.setAccessible(true);
            MethodHandle handle = (MethodHandle) getter.invoke(pair);
            require(handle.type().toMethodDescriptorString().equals("(Ljava/lang/Object;FLjava/lang/Object;)V"),"both platform advance handles resolve");
        }
        System.out.println("PASS "+platform+": real deployment members, reminder-only mutation, advance handle pair; no UI/gameplay claim");
    }
    private static void require(boolean value,String label) { if(!value) throw new AssertionError(label); }
}
