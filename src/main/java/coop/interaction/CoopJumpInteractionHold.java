package coop.interaction;

import com.fs.starfarer.api.campaign.*;
import coop.time.CoopJumpUiPolicy;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import com.fs.starfarer.api.PluginPick;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import java.util.Map;

/** Per-pump source-point claim retained through the exact native fleet's full jump animation. */
public final class CoopJumpInteractionHold {
    public record Target(String entityId, String entityName) { }
    private final BooleanSupplier active;
    private final Function<String, String> occupiedNotice;
    private final String pluginId = "coop.jumpInteraction." + java.util.UUID.randomUUID();
    private SectorAPI registered;
    private Watch listener;
    private Guard guard;
    private CampaignFleetAPI fleet;
    private InteractionDialogAPI dialog;
    private Target target;
    private boolean deniedUiEdge;

    public CoopJumpInteractionHold(BooleanSupplier active) { this(active, id -> null); }
    public CoopJumpInteractionHold(BooleanSupplier active, Function<String, String> occupiedNotice) {
        this.active = active; this.occupiedNotice = occupiedNotice;
    }

    public void sync(SectorAPI sector, boolean enabled) {
        if (registered != null && (registered != sector || !enabled)) {
            var previous = registered;
            var previousListener = listener;
            registered = null; listener = null; guard = null; deniedUiEdge = false; clear();
            try { previous.removeListener(previousListener); }
            finally { previous.unregisterPlugin(pluginId); }
        }
        if (enabled && sector != null && registered == null) {
            var next = new Watch(sector);
            var nextGuard = new Guard(sector);
            sector.registerPlugin(nextGuard);
            try { sector.addTransientListener(next); }
            catch (RuntimeException | LinkageError unavailable) {
                sector.unregisterPlugin(pluginId); throw unavailable;
            }
            registered = sector; listener = next; guard = nextGuard;
        }
    }

    /** Called before generic claim bookkeeping; no guessed animation duration or location shortcut. */
    public Target current(SectorAPI sector, InteractionDialogAPI open) {
        if (sector != registered || !active.getAsBoolean()) { clear(); return null; }
        var player = sector.getPlayerFleet();
        if (player != fleet) clear();
        observe(sector, open);
        if (target != null && open != dialog && !fleet.isInHyperspaceTransition()) clear();
        return target;
    }

    public void clear() { fleet = null; dialog = null; target = null; }

    public boolean inNativeTransition(SectorAPI sector) {
        return registered == sector && active.getAsBoolean() && target != null
                && fleet == sector.getPlayerFleet() && fleet.isInHyperspaceTransition();
    }

    /** Native denial dismissals auto-unpause; ignore that edge only once the native UI is gone. */
    public boolean consumeDenialCloseEdge(SectorAPI sector) {
        if (registered != sector || !active.getAsBoolean()) { deniedUiEdge = false; return false; }
        if (!deniedUiEdge || sector.getCampaignUI() != null
                && sector.getCampaignUI().getCurrentInteractionDialog() != null) return false;
        deniedUiEdge = false; return true;
    }

    private void observe(SectorAPI sector, InteractionDialogAPI shown) {
        if (!CoopJumpUiPolicy.nativeJumpDialog(shown)) return;
        var player = sector.getPlayerFleet();
        if (player == null) return;
        // Opening another screen cannot replace the source of an animation already in progress.
        if (fleet == player && target != null && fleet.isInHyperspaceTransition()) return;
        var source = shown.getInteractionTarget();
        String id = source.getId();
        if (id == null || id.isBlank()) return;
        fleet = player; dialog = shown; target = new Target(id, source.getName());
    }

    private final class Watch extends BaseCampaignEventListener {
        private final SectorAPI sector;
        Watch(SectorAPI sector) { super(false); this.sector = sector; }
        @Override public void reportShownInteractionDialog(InteractionDialogAPI shown) {
            if (listener == this && registered == sector && active.getAsBoolean()) observe(sector, shown);
        }
    }

    /** Only known busy targets are intercepted; a free source keeps the engine/mod's own picker. */
    private final class Guard extends BaseCampaignPlugin {
        private final SectorAPI sector;
        Guard(SectorAPI sector) { this.sector = sector; }
        @Override public String getId() { return pluginId; }
        @Override public boolean isTransient() { return true; }
        @Override public PluginPick<InteractionDialogPlugin> pickInteractionDialogPlugin(SectorEntityToken source) {
            if (registered != sector || guard != this || !active.getAsBoolean()
                    || !(source instanceof JumpPointAPI)) return null;
            String notice = occupiedNotice.apply(source.getId());
            if (notice != null) return new PluginPick<>(new OccupiedDialog(this, notice),CampaignPlugin.PickPriority.HIGHEST);
            if (coop.career.CoopCareerIntel.managedWormhole(source))
                return new PluginPick<>(new CoopWormholeJumpDialog(),CampaignPlugin.PickPriority.HIGHEST);
            return null;
        }
        @Override public PluginPick<InteractionDialogPlugin> pickInteractionDialogPlugin(Object param, SectorEntityToken source) {
            return pickInteractionDialogPlugin(source);
        }
    }

    public static boolean deniedDialog(InteractionDialogAPI dialog) {
        return dialog != null && dialog.getPlugin() instanceof CoopJumpInteractionHold.OccupiedDialog;
    }

    public static boolean activeDeniedDialog(InteractionDialogAPI dialog) {
        return dialog != null && dialog.getPlugin() instanceof CoopJumpInteractionHold.OccupiedDialog denied
                && denied.current();
    }

    private final class OccupiedDialog implements InteractionDialogPlugin {
        private final Guard owner;
        private final String notice;
        OccupiedDialog(Guard owner, String notice) { this.owner = owner; this.notice = notice; }
        private boolean current() { return guard == owner && registered == owner.sector && active.getAsBoolean(); }
        @Override public void init(InteractionDialogAPI denied) {
            if (current()) {
                deniedUiEdge = true;
                var ui = registered.getCampaignUI();
                if (ui != null) ui.addMessage(notice);
            }
            denied.dismiss();
        }
        @Override public void optionSelected(String text, Object optionData) { }
        @Override public void optionMousedOver(String text, Object optionData) { }
        @Override public void advance(float amount) { }
        @Override public void backFromEngagement(EngagementResultAPI result) { }
        @Override public Object getContext() { return null; }
        @Override public Map<String, MemoryAPI> getMemoryMap() { return null; }
    }
}
