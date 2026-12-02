package coop.compat;

import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;

import coop.util.CoopLog;

/**
 * Optional, non-invasive runtime compatibility surface for Nexerelin.
 *
 * <p>This class deliberately has no compile-time dependency on Nexerelin classes. Nexerelin is a
 * campaign overhaul with many independent systems; merely detecting it does not mean those systems
 * are synchronized. The co-op handshake already compares the complete enabled-mod manifests on both
 * peers. This adapter adds runtime diagnostics and a stable place for feature-specific adapters to
 * attach without patching Nexerelin itself.
 */
public final class CoopNexerelinCompat {
    public static final String NEXERELIN_ID = "nexerelin";
    public static final String LAZYLIB_ID = "lw_lazylib";
    public static final String MAGICLIB_ID = "MagicLib";
    public static final String NEX_FLEET_DIALOG_CLASS =
            "exerelin.campaign.battle.NexFleetInteractionDialogPluginImpl";

    public enum DialogKind {
        NONE,
        NEXERELIN_FLEET_INTERACTION,
        NEXERELIN_OTHER,
        VANILLA_OR_OTHER
    }

    public record ModPresence(boolean enabled, String version) {
        public ModPresence {
            version = version == null || version.isBlank() ? "unknown" : version.trim();
        }

        public static ModPresence absent() {
            return new ModPresence(false, "not-enabled");
        }
    }

    /** Read-only view of public Nexerelin API surfaces that D11 may adapt to. */
    public record NexApiSurface(boolean fleetInteractionDialog,
                                 boolean allianceManager,
                                 boolean allianceListMethod,
                                 boolean allianceByUuidMethod,
                                 boolean diplomacyManager,
                                 boolean diplomacyGetManagerMethod,
                                 boolean warWearinessMethod,
                                 boolean strategicAi,
                                 boolean offensiveFleetIntel,
                                 boolean invasionIntel,
                                 boolean nexRaidIntel,
                                 boolean operationReadMethods,
                                 boolean hostileActivityIntel,
                                 boolean groundBattleIntel,
                                 boolean groundBattleReadMethods,
                                 boolean covertActionIntel,
                                 boolean covertActionReadMethods) {
        public boolean allianceReadSurfaceReady() {
            return allianceManager && allianceListMethod && allianceByUuidMethod;
        }

        public boolean diplomacyReadSurfaceReady() {
            return diplomacyManager && diplomacyGetManagerMethod && warWearinessMethod;
        }

        /** The read-only D11-E adapter depends on this exact Nex 0.12.2c public getter surface. */
        public boolean operationIntelReadSurfaceReady() {
            // OffensiveFleetIntel is the common audited getter contract; the two specialized subclasses
            // must also exist so the capture adapter can classify them before the generic fallback.
            return offensiveFleetIntel && invasionIntel && nexRaidIntel && operationReadMethods;
        }

        /** D11-F getter-only contract for market, sides, aggregate strengths and deployment counts. */
        public boolean groundBattleIntelReadSurfaceReady() {
            return groundBattleIntel && groundBattleReadMethods;
        }

        /** D11-G getter-only contract for the Nexerelin 0.12.2c CovertActionIntel read mirror. */
        public boolean covertActionIntelReadSurfaceReady() {
            return covertActionIntel && covertActionReadMethods;
        }

        public String diagnostic() {
            return "fleetDialog=" + fleetInteractionDialog
                    + ", allianceManager=" + allianceManager
                    + ", allianceList=" + allianceListMethod
                    + ", allianceByUuid=" + allianceByUuidMethod
                    + ", diplomacyManager=" + diplomacyManager
                    + ", diplomacyGetManager=" + diplomacyGetManagerMethod
                    + ", warWeariness=" + warWearinessMethod
                    + ", strategicAI=" + strategicAi
                    + ", offensiveFleetIntel=" + offensiveFleetIntel
                    + ", invasionIntel=" + invasionIntel
                    + ", nexRaidIntel=" + nexRaidIntel
                    + ", operationReadMethods=" + operationReadMethods
                    + ", hostileActivityIntel=" + hostileActivityIntel
                    + ", groundBattleIntel=" + groundBattleIntel
                    + ", groundBattleReadMethods=" + groundBattleReadMethods
                    + ", covertActionIntel=" + covertActionIntel
                    + ", covertActionReadMethods=" + covertActionReadMethods;
        }
    }

    public record RuntimeStatus(ModPresence nexerelin, ModPresence lazyLib, ModPresence magicLib) {
        public boolean enabled() {
            return nexerelin.enabled();
        }

        public boolean dependenciesPresent() {
            return !enabled() || (lazyLib.enabled() && magicLib.enabled());
        }

        public String diagnostic() {
            return "Nexerelin=" + describe(nexerelin)
                    + ", LazyLib=" + describe(lazyLib)
                    + ", MagicLib=" + describe(magicLib)
                    + ", requiredDependenciesPresent=" + dependenciesPresent();
        }

        private static String describe(ModPresence mod) {
            return (mod.enabled() ? "enabled" : "disabled") + "(" + mod.version() + ")";
        }
    }

    /** Nex classes belong to the engine script loader, not the launcher context loader. */
    public static ClassLoader scriptClassLoader() {
        try {
            if (com.fs.starfarer.api.Global.getSettings() != null) {
                ClassLoader loader = com.fs.starfarer.api.Global.getSettings().getScriptClassLoader();
                if (loader != null) return loader;
            }
        } catch (RuntimeException | LinkageError unavailable) { /* headless or unloaded */ }
        return CoopNexerelinCompat.class.getClassLoader();
    }

    private CoopNexerelinCompat() {
    }

    public static RuntimeStatus inspect(ModManagerAPI manager) {
        if (manager == null) {
            return new RuntimeStatus(ModPresence.absent(), ModPresence.absent(), ModPresence.absent());
        }
        return new RuntimeStatus(presence(manager, NEXERELIN_ID),
                presence(manager, LAZYLIB_ID), presence(manager, MAGICLIB_ID));
    }

    private static ModPresence presence(ModManagerAPI manager, String id) {
        try {
            if (!manager.isModEnabled(id)) {
                return ModPresence.absent();
            }
            ModSpecAPI spec = manager.getModSpec(id);
            String version = spec == null ? "unknown" : spec.getVersion();
            return new ModPresence(true, version);
        } catch (RuntimeException | LinkageError ex) {
            return new ModPresence(false, "unreadable");
        }
    }

    public static DialogKind classifyDialogPluginName(String className) {
        if (className == null || className.isBlank()) {
            return DialogKind.NONE;
        }
        String name = className.trim();
        if (name.equals(NEX_FLEET_DIALOG_CLASS) || name.startsWith(NEX_FLEET_DIALOG_CLASS + "$")) {
            return DialogKind.NEXERELIN_FLEET_INTERACTION;
        }
        if (name.startsWith("exerelin.")) {
            return DialogKind.NEXERELIN_OTHER;
        }
        return DialogKind.VANILLA_OR_OTHER;
    }

    public static String pluginClassName(InteractionDialogAPI dialog) {
        if (dialog == null) {
            return "none";
        }
        try {
            InteractionDialogPlugin plugin = dialog.getPlugin();
            if (plugin == null) return "null-plugin";
            if (plugin instanceof CoopFleetInteractionDialogWrapper wrapper) {
                return wrapper.delegatePluginClassName();
            }
            return plugin.getClass().getName();
        } catch (RuntimeException | LinkageError ex) {
            return "unreadable-plugin";
        }
    }

    /**
     * Constructs the plugin that would normally own a plain fleet interaction, without a compile-time
     * Nexerelin dependency. If Nexerelin is enabled but its expected class cannot be instantiated,
     * returns null so the engine's normal plugin picker remains in control.
     */
    public static InteractionDialogPlugin createNativeFleetInteractionPlugin(ModManagerAPI manager) {
        return createNativeFleetInteractionPlugin(manager, null);
    }

    public static InteractionDialogPlugin createNativeFleetInteractionPlugin(ModManagerAPI manager,
            com.fs.starfarer.api.campaign.SectorEntityToken target) {
        try {
            InteractionDialogPlugin specialized = CoopOptionalFleetDialogs.magic(manager, target);
            if (specialized != null) return specialized;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            CoopLog.warn(CoopNexerelinCompat.class, "Optional native fleet picker unavailable; retaining engine selection", unavailable);
            return null;
        }
        if (!inspect(manager).enabled()) {
            return new FleetInteractionDialogPluginImpl();
        }
        try {
            // The thread context loader belongs to the launcher, not the mod ScriptStore.
            // Ask the supported game API so Nex keeps ownership of its native interaction logic.
            if (com.fs.starfarer.api.Global.getSettings() != null) {
                Object plugin = com.fs.starfarer.api.Global.getSettings().getInstanceOfScript(NEX_FLEET_DIALOG_CLASS);
                return plugin instanceof InteractionDialogPlugin ? (InteractionDialogPlugin) plugin : null;
            }
            Class<?> type = Class.forName(NEX_FLEET_DIALOG_CLASS, true, scriptClassLoader());
            if (!InteractionDialogPlugin.class.isAssignableFrom(type)) {
                CoopLog.warn(CoopNexerelinCompat.class,
                        "Nexerelin fleet dialog class is not an InteractionDialogPlugin; leaving plugin selection unchanged");
                return null;
            }
            return (InteractionDialogPlugin) CoopNexPublicAccess.construct(type);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNexerelinCompat.class,
                    "Could not instantiate Nexerelin fleet dialog; leaving plugin selection unchanged", ex);
            return null;
        }
    }

    /** True only for the native fleet plugin's initial explicit Engage/Force Engage choice. */
    public static boolean isPrimaryEngageOption(Object optionData) {
        // Vanilla MarketCMD sets straightToEngage and starts inside init(), bypassing fleet hooks.
        if("mktEngage".equals(optionData))return true;
        if (!(optionData instanceof Enum<?> option)) return false;
        String declaringClass = option.getDeclaringClass().getName();
        if (!"com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl$OptionId".equals(declaringClass)) {
            return false;
        }
        return "ENGAGE".equals(option.name()) || "FORCE_ENGAGE".equals(option.name());
    }

    public static boolean isBattleStartOption(Object option){
        return isPrimaryEngageOption(option) || option instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId id && id==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.PURSUE;
    }

    /**
     * True only for explicit choices that abandon the encounter before a combat scene exists.
     * Keep this scoped to the stock OptionId type: similarly named IDs from unrelated dialog plugins
     * must not cancel a Coop transition.
     */
    public static boolean isPreBattleCancellationOption(Object optionData) {
        if("mktGoBack".equals(optionData)||"marketLeave".equals(optionData))return true;
        if (!(optionData instanceof Enum<?> option)) return false;
        if (!"com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl$OptionId"
                .equals(option.getDeclaringClass().getName())) {
            return false;
        }
        return switch (option.name()) {
            case "LEAVE", "LOOT_THEN_LEAVE", "CONTINUE_LEAVE", "DISENGAGE",
                    "CLEAN_DISENGAGE", "LET_THEM_GO", "ATTEMPT_TO_DISENGAGE" -> true;
            default -> false;
        };
    }

    /**
     * Inspects version-sensitive Nexerelin API symbols without initializing their classes or invoking
     * methods that mutate campaign state. It intentionally has no compile-time dependency on Nex.
     */
    public static NexApiSurface inspectNexApiSurface(ClassLoader requestedLoader) {
        ClassLoader loader = requestedLoader;
        if (loader == null) loader = scriptClassLoader();
        if (loader == null) loader = CoopNexerelinCompat.class.getClassLoader();

        Class<?> fleetDialog = loadOptionalClass(NEX_FLEET_DIALOG_CLASS, loader);
        Class<?> allianceManager = loadOptionalClass("exerelin.campaign.AllianceManager", loader);
        Class<?> diplomacyManager = loadOptionalClass("exerelin.campaign.DiplomacyManager", loader);
        Class<?> offensiveIntel = loadOptionalClass("exerelin.campaign.intel.fleets.OffensiveFleetIntel", loader);
        Class<?> invasionIntel = loadOptionalClass("exerelin.campaign.intel.invasion.InvasionIntel", loader);
        Class<?> nexRaidIntel = loadOptionalClass("exerelin.campaign.intel.raid.NexRaidIntel", loader);
        boolean operationReadMethods = offensiveIntel != null
                && hasPublicMethod(offensiveIntel, "getType")
                && hasPublicMethod(offensiveIntel, "getName")
                && hasPublicMethod(offensiveIntel, "getMarketFrom")
                && hasPublicMethod(offensiveIntel, "getTarget")
                && hasPublicMethod(offensiveIntel, "getTargetFaction")
                && hasPublicMethod(offensiveIntel, "getOutcome")
                && hasPublicMethod(offensiveIntel, "getRaidFP")
                && hasPublicMethod(offensiveIntel, "getCurrentStage")
                && hasPublicMethod(offensiveIntel, "getETA")
                && hasPublicMethod(offensiveIntel, "getFaction")
                && hasPublicMethod(offensiveIntel, "isEnded")
                && hasPublicMethod(offensiveIntel, "isEnding");
        Class<?> groundBattleIntel = loadOptionalClass(
                "exerelin.campaign.intel.groundbattle.GroundBattleIntel", loader);
        boolean groundBattleReadMethods = CoopNexerelinGroundBattleCapture.readSurfaceReady(groundBattleIntel, loader);
        Class<?> covertActionIntel = loadOptionalClass("exerelin.campaign.intel.agents.CovertActionIntel", loader);
        boolean covertActionReadMethods = CoopNexerelinCovertActionCapture.readSurfaceReady(covertActionIntel, loader);
        return new NexApiSurface(
                fleetDialog != null,
                allianceManager != null,
                hasPublicMethod(allianceManager, "getAllianceList"),
                hasPublicMethod(allianceManager, "getAllianceByUUID", String.class),
                diplomacyManager != null,
                hasPublicMethod(diplomacyManager, "getManager"),
                hasPublicMethod(diplomacyManager, "getWarWeariness", String.class),
                loadOptionalClass("exerelin.campaign.ai.StrategicAI", loader) != null,
                offensiveIntel != null,
                invasionIntel != null,
                nexRaidIntel != null,
                operationReadMethods,
                loadOptionalClass("exerelin.campaign.intel.hostileactivity.NexHostileActivityEventIntel", loader) != null,
                groundBattleIntel != null,
                groundBattleReadMethods,
                covertActionIntel != null,
                covertActionReadMethods);
    }

    private static Class<?> loadOptionalClass(String name, ClassLoader loader) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException | LinkageError | SecurityException ex) {
            return null;
        }
    }

    private static boolean hasPublicMethod(Class<?> type, String name, Class<?>... parameterTypes) {
        return CoopNexPublicAccess.has(type,null,name,parameterTypes);
    }

    /** Logs status once per campaign load; it never fails a session or changes gameplay. */
    public static void logRuntimeStatus(ModManagerAPI manager) {
        RuntimeStatus status = inspect(manager);
        CoopLog.info(CoopNexerelinCompat.class, "Coop compatibility runtime: " + status.diagnostic()
                + "; enabled-mod parity is checked by the normal Coop handshake; this line does not"
                + " claim that Nexerelin campaign state or combat is fully synchronized");
        if (status.enabled()) {
            NexApiSurface surface = inspectNexApiSurface(scriptClassLoader());
            CoopLog.info(CoopNexerelinCompat.class, "D11 Nexerelin public API surface (read-only probe): "
                    + surface.diagnostic());
            CoopNexerelinDomainRegistry.Summary summary = CoopNexerelinDomainRegistry.summary();
            CoopLog.info(CoopNexerelinCompat.class, "D11 campaign-domain coverage: " + summary.diagnostic());
            for (CoopNexerelinDomainRegistry.DomainStatus domain : CoopNexerelinDomainRegistry.all()) {
                CoopLog.info(CoopNexerelinCompat.class, "D11 domain: " + domain.diagnostic());
            }
            CoopLog.warn(CoopNexerelinCompat.class,
                    "D11 is an incremental compatibility audit; API symbols being present does not mean"
                            + " alliance, diplomacy, AI, Intel, hostile operations or save state are synchronized");
            if (!surface.allianceReadSurfaceReady() || !surface.diplomacyReadSurfaceReady()) {
                CoopLog.warn(CoopNexerelinCompat.class,
                        "D11 detected missing Nexerelin Alliance/Diplomacy read API symbols; skip any adapter "
                                + "that assumes the supported Nexerelin public API");
            }
            if (!surface.operationIntelReadSurfaceReady()) {
                CoopLog.warn(CoopNexerelinCompat.class,
                        "D11-E operation Intel mirror disabled: required Nexerelin InvasionIntel/NexRaidIntel "
                                + "getter surface is incomplete");
            }
            if (!surface.groundBattleIntelReadSurfaceReady()) {
                CoopLog.warn(CoopNexerelinCompat.class,
                        "D11-F ground battle mirror disabled: audited GroundBattleIntel getter surface is incomplete");
            }
            if (!surface.covertActionIntelReadSurfaceReady()) {
                CoopLog.warn(CoopNexerelinCompat.class,
                        "D11-G covert-action mirror disabled: audited CovertActionIntel getter surface is incomplete");
            }
        }
        if (status.enabled() && !status.dependenciesPresent()) {
            CoopLog.warn(CoopNexerelinCompat.class, "Nexerelin is enabled but one or more declared"
                    + " runtime dependencies are not enabled; Nexerelin compatibility may be incomplete");
        }
    }
}
