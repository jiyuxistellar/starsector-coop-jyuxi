package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;

/** The native victory banner and ESC victory menu use this timer, not doNotEndCombat. */
final class CoopCombatReplicaVictoryHold {
    static void maintain(CombatEngineAPI engine) {
        // A renewable simulation-time lease, never extra engine advances or accumulated time.
        // Preserve another mod's longer hold. Authenticated return owns the existing explicit reset.
        engine.setCombatNotOverForAtLeast(1f);
    }
    private CoopCombatReplicaVictoryHold() {}
}
