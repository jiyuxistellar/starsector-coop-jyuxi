package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.BaseEveryFrameCombatPlugin;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import coop.util.CoopLog;

import java.lang.ref.WeakReference;
import java.util.List;

/**
 * The only mod code that runs while a client is inside a battle (Phase 14).
 *
 * <p>Registered through the mod's {@code data/config/settings.json} {@code "plugins"} map, which is
 * vanilla's documented surface for it ("add EveryFrameCombatPlugins here (with unique keys)",
 * core {@code settings.json}) and the same merge the mod already relies on for
 * {@code newGameSectorProcGen}. The engine instantiates it and adds it to <em>every</em> combat
 * engine, including the refit simulator, missions, and the title-screen sim.
 * {@link CoopBattleBridge#onCombatFrame} performs the campaign-battle checks.
 *
 * <p>One native engine forwards to the session that first bound it. After a save changes the
 * active session, late callbacks cannot bind the old engine to the replacement.
 *
 * <p>Never throws: an exception escaping a combat-plugin frame would take the player's battle down.
 */
public class CoopBattleStatusCombatPlugin extends BaseEveryFrameCombatPlugin {

    private CombatEngineAPI engine;
    private WeakReference<CoopBattleBridge> registration;
    private boolean preCoreCaptured;

    @Override
    public void init(CombatEngineAPI engine) {
        if (engine == null || (this.engine != null && this.engine != engine)) return;
        this.engine = engine;
        preCoreCaptured = false;
        try {
            var bridge = boundBridge(engine, true);
            if (bridge != null) bridge.prepareCombatScene(engine);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Coop early combat scene preparation deferred", ex);
        }
    }

    private CoopBattleBridge boundBridge(CombatEngineAPI target, boolean initializing) {
        var active = CoopBattleBridge.active();
        if (active == null || target == null) return null;
        if (registration != null) return registration.get() == active ? active : null;
        if (!initializing && target != Global.getCombatEngine()) return null;
        engine = target;
        registration = new WeakReference<>(active);
        return active;
    }

    private CombatEngineAPI callbackEngine() {
        return engine != null ? engine : Global.getCombatEngine();
    }

    @Override
    public void processInputPreCoreControls(float amount, List<InputEventAPI> events) {
        try {
            var target = callbackEngine();
            var bridge = boundBridge(target, false);
            if (bridge != null) {
                bridge.captureCombatInputEvents(target, events);
                preCoreCaptured = true;
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleStatusCombatPlugin.class, "Coop pilot input capture failed", ex);
        }
    }

    @Override
    public void advance(float amount, List<InputEventAPI> events) {
        try {
            var target = callbackEngine();
            var bridge = boundBridge(target, false);
            if (bridge == null) return;
            boolean captured = preCoreCaptured;
            preCoreCaptured = false;
            if (!captured) bridge.captureCombatInputEvents(target, events);
            bridge.onCombatFrame(target, System.currentTimeMillis());
        if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","FRAME_ENTERED","CHANGE","INFO","ORIGINAL_CALLBACK","","","","","engine",coop.presence.Flight.ref(target));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleStatusCombatPlugin.class, "Coop combat status frame failed", ex);
        }
    }
    @Override
    public void renderInUICoords(com.fs.starfarer.api.combat.ViewportAPI viewport) {
        try {
            var target = callbackEngine();
            var bridge = boundBridge(target, false);
            if (bridge != null) bridge.renderDeploymentButton(target);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.debug(getClass(), "Coop reinforcement button render unavailable: " + ex.getClass().getSimpleName());
        }
    }

}
