package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;

/** Local deployment panels stop input, not a fresh authoritative replica's effect clock. */
final class CoopCombatReplicaUiClock {
    static boolean release(CombatEngineAPI engine) {
        if(engine==null)return false;
        var ui=engine.getCombatUI();
        if(ui==null||!(ui.isShowingDeploymentDialog()||ui.isShowingCommandUI()))return false;
        // Caller must authenticate ACTIVE, connection health and a fresh progressing scene.
        // Do not close panels or select/deploy the reserved flagship as a side effect.
        if(engine.isPaused())engine.setPaused(false);
        return true;
    }
}
