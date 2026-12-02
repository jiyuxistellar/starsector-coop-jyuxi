package coop.compat;

import coop.config.CoopNexVersions;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.FIDConfig;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;

/** Version-scoped native dialog capabilities; native plugins retain their encounter contexts. */
final class CoopOptionalFleetDialogs {
    static final String MAGIC_DIALOG = "org.magiclib.bounty.MagicBountyFleetInteractionDialogPlugin";
    private static final String MAGIC_PICKER = "org.magiclib.bounty.MagicBountyCampaignPlugin";
    private static final String MAGIC_VARIABLES = "org.magiclib.util.MagicVariables";
    private static final MethodHandle FLEET_CONFIG = fleetConfigReader();

    private CoopOptionalFleetDialogs() { }

    private static String enabledVersion(ModManagerAPI manager, String id) {
        if (manager == null || !manager.isModEnabled(id)) return null;
        var spec = manager.getModSpec(id);
        return spec == null ? null : spec.getVersion();
    }

    private static boolean exact(ModManagerAPI manager, String id, String version) {
        return version.equals(enabledVersion(manager, id));
    }

    static boolean stockOptions(InteractionDialogPlugin plugin) {
        if (plugin.getClass() == com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.class) return true;
        try {
            if (Global.getSettings() == null) return false;
            var manager = Global.getSettings().getModManager();
            String name = plugin.getClass().getName();
            if (name.equals(CoopNexerelinCompat.NEX_FLEET_DIALOG_CLASS)) {
                // The native fleet dialog and encounter context are byte-identical in C and D.
                var version = enabledVersion(manager, CoopNexerelinCompat.NEXERELIN_ID);
                return CoopNexVersions.supports(version);
            }
            return name.equals(MAGIC_DIALOG) && exact(manager, CoopNexerelinCompat.MAGICLIB_ID, "1.5.6");
        } catch (RuntimeException | LinkageError unavailable) { return false; }
    }

    /** Nex C/D inherit the stock fleet option callbacks. */
    static boolean stockFleetOptions(InteractionDialogPlugin plugin) {
        return plugin.getClass() == com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.class
                || CoopNexerelinCompat.NEX_FLEET_DIALOG_CLASS.equals(plugin.getClass().getName()) && stockOptions(plugin);
    }

    /** A stock plugin class also serves scripted encounters with a supplied config. */
    static boolean ordinaryPursuitOptions(InteractionDialogPlugin plugin) {
        if (!stockFleetOptions(plugin) || FLEET_CONFIG == null) return false;
        try {
            var config = (FIDConfig) FLEET_CONFIG.invoke((FleetInteractionDialogPluginImpl) plugin);
            if (config == null || config.getClass() != FIDConfig.class) return false;
            var ordinary = new FIDConfig();
            for (var setting : FIDConfig.class.getFields()) {
                if (!Objects.equals(setting.get(config), setting.get(ordinary))) return false;
            }
            return true;
        } catch (Throwable unreadable) {
            if (unreadable instanceof VirtualMachineError fatal) throw fatal;
            return false;
        }
    }

    private static MethodHandle fleetConfigReader() {
        try {
            return MethodHandles.privateLookupIn(FleetInteractionDialogPluginImpl.class, MethodHandles.lookup())
                    .findGetter(FleetInteractionDialogPluginImpl.class, "config", FIDConfig.class);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unreadable) {
            return null;
        }
    }

    /** Same public MagicLib picker used by the engine, including its real active-bounty match. */
    static InteractionDialogPlugin magic(ModManagerAPI manager, SectorEntityToken target)
            throws ReflectiveOperationException {
        if (target == null || manager == null || !manager.isModEnabled(CoopNexerelinCompat.MAGICLIB_ID)) return null;
        if (!exact(manager, CoopNexerelinCompat.MAGICLIB_ID, "1.5.6"))
            throw new ReflectiveOperationException("MagicLib version has no audited dialog picker");
        try {
            Class<?> variables = Class.forName(MAGIC_VARIABLES, true, CoopNexerelinCompat.scriptClassLoader());
            Object enabled = MethodHandles.publicLookup().findStatic(variables, "getMagicBounty",
                    MethodType.methodType(boolean.class)).invokeWithArguments();
            if (!Boolean.TRUE.equals(enabled)) return null;
            Object value = Global.getSettings().getInstanceOfScript(MAGIC_PICKER);
            if (!(value instanceof CampaignPlugin picker)) throw new ReflectiveOperationException("MagicLib picker unavailable");
            var picked = picker.pickInteractionDialogPlugin(target);
            return picked == null ? null : picked.plugin;
        } catch (RuntimeException | Error ex) { throw ex; }
        catch (Throwable ex) { throw new ReflectiveOperationException("MagicLib native picker failed", ex); }
    }
}
