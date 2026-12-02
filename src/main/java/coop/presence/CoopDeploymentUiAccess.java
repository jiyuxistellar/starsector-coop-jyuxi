package coop.presence;

import com.fs.starfarer.api.combat.CombatUIAPI;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Bounded adapter for the deployment bar in the inspected 0.98a-RC8 platform builds.
 * Field identities are semantic: the dialog contains another bar with the same type and methods.
 * Never scan for an arbitrary "matching" progress bar. */
public final class CoopDeploymentUiAccess {
    private static boolean warned;
    private record Ops(Method range, Method max, Method clamp, Method text, Method progress,
                       Method sync, Method labelOnly, Method bonus, Method decrease) {}
    private static final class Native {
        static final Field DIALOG, BAR;
        static final Ops OPS;
        static {
            try {
                var loader = CoopDeploymentUiAccess.class.getClassLoader();
                var state = Class.forName("com.fs.starfarer.combat.CombatState", false, loader);
                DIALOG = state.getDeclaredField("fdd");
                Class<?> dialog = DIALOG.getType();
                String dialogName = dialog.getName();
                if (!(dialogName.equals("com.fs.starfarer.ui.impl.oO0O")
                        || dialogName.equals("com.fs.starfarer.ui.impl.M"))) {
                    throw new NoSuchFieldException("unsupported deployment dialog profile");
                }
                BAR = dialog.getDeclaredField("ôoÖ000");
                Class<?> bar = BAR.getType();
                String barName = bar.getName();
                boolean windowsOrMac = barName.equals("com.fs.starfarer.campaign.ui.N");
                boolean linux = dialogName.equals("com.fs.starfarer.ui.impl.oO0O")
                        && barName.equals("com.fs.starfarer.campaign.ui.while");
                if (!(windowsOrMac || linux)) {
                    throw new NoSuchFieldException("unsupported deployment bar profile");
                }
                DIALOG.setAccessible(true);
                BAR.setAccessible(true);
                OPS = new Ops(bar.getMethod("setRangeMax", float.class),
                        bar.getMethod("setMax", float.class),
                        bar.getMethod("setClampCurrToMax", boolean.class),
                        bar.getMethod("setText", String.class),
                        bar.getMethod("setProgress", float.class),
                        bar.getMethod("forceSync"),
                        bar.getMethod("setShowLabelOnly", boolean.class),
                        bar.getMethod("setBonusAmount", float.class),
                        bar.getMethod("setPotentialDecreaseAmount", float.class));
            } catch (ReflectiveOperationException ex) {
                throw new ExceptionInInitializerError(ex);
            }
        }
    }
    public static void update(CombatUIAPI ui, float capacity, float used) {
        update(ui, capacity, used, 0);
    }
    public static void update(CombatUIAPI ui, float capacity, float used, float reserved) {
        if (ui == null || !ui.isShowingDeploymentDialog()
                || !ui.getClass().getName().equals("com.fs.starfarer.combat.CombatState")) return;
        try {
            Object dialog = Native.DIALOG.get(ui);
            if (dialog == null) return;
            Object bar = Native.BAR.get(dialog);
            if (bar == null) return;
            var op = Native.OPS;
            op.range.invoke(bar, capacity); op.max.invoke(bar, capacity);
            op.clamp.invoke(bar, false); op.labelOnly.invoke(bar, true);
            op.bonus.invoke(bar, 0f); op.decrease.invoke(bar, 0f);
            op.text.invoke(bar, "共享部署：" + Math.round(used + reserved) + " / " + Math.round(capacity)
                    + (reserved > 0 ? "（含预留 " + Math.round(reserved) + "）" : ""));
            op.progress.invoke(bar, used + reserved); op.sync.invoke(bar);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            if (!warned) {
                warned = true;
                org.apache.log4j.Logger.getLogger(CoopDeploymentUiAccess.class).warn(
                        "Coop native deployment bar unavailable; ledger HUD retained", ex);
            }
        }
    }
    private CoopDeploymentUiAccess() {}
}
