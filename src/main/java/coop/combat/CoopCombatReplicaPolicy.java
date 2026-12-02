package coop.combat;

final class CoopCombatReplicaPolicy {
    enum Motion { LOCAL_CONTROL, AUTHORITY, ATTACHED, DISPLAY_ONLY }

    private CoopCombatReplicaPolicy() {}

    static boolean localLivingOwner(CoopCombatAuthorityFrame.EntityState state, String localPlayer) {
        return state.alive() && localPlayer.equals(state.ownerPlayerId());
    }

    static boolean remoteOwner(CoopCombatAuthorityFrame.EntityState state, String authority, String localPlayer) {
        String owner = state.ownerPlayerId();
        if (!CoopBattleEntityId.hasConsistentOwnerTag(state.entityId(), owner, authority)) return false;
        if (!owner.isBlank()) return !localPlayer.equals(owner);
        return state.side() == CoopSharedCombatFrame.Side.HOSTILE && !localPlayer.equals(authority)
                && CoopBattleEntityId.belongsToPlayer(state.entityId(), authority);
    }

    static Motion motion(boolean predictsLocal, boolean localPilot, boolean attached, boolean authorityAutopilot) {
        if (predictsLocal) return Motion.LOCAL_CONTROL;
        if (attached) return Motion.ATTACHED;
        if (!localPilot || authorityAutopilot) return Motion.AUTHORITY;
        return Motion.DISPLAY_ONLY;
    }
}
