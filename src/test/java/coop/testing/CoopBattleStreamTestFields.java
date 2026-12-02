package coop.testing;

import coop.combat.CoopBattleBridge;
import java.util.Map;
import java.util.Set;

/** Keeps existing lifecycle fixtures attached to the actual state owner after modularization. */
public final class CoopBattleStreamTestFields {
    private static final Set<String> MOVED = Set.of("entityStreamSender", "entityStreamReceiver", "encodeWorker",
            "syncServer", "syncClient", "previousReplicaSyncScope", "syncInboundOverflows", "encoderStatistics",
            "lastEncodedChunks", "lastEncodedBytes", "lastEncodedMicros");
    private static final Set<String> PILOTS = Set.of("combatPilotAis", "activePilots");
    private static final Set<String> DEPLOYMENT = Set.of("deployedRemoteEntityIds", "remoteDeployRetryAt",
            "remoteDeploymentRequests", "deploymentSlots");
    private static final Map<String, String> BATTLE_OFFER = Map.of(
            "pendingPreEngageBattleId", "battle", "pendingPreEngageTargetId", "target",
            "pendingPreEngageDialog", "dialog", "pendingPreEngageAtMillis", "renewedAt");
    private CoopBattleStreamTestFields() { }

    private static Object owner(Object target, String name) throws ReflectiveOperationException {
        String module = MOVED.contains(name) ? "combatStreams" : PILOTS.contains(name) ? "combatPilots"
                : DEPLOYMENT.contains(name) ? "participantDeployer" : null;
        if (target instanceof CoopBattleBridge && module != null) {
            var field = CoopBattleBridge.class.getDeclaredField(module);
            field.setAccessible(true);
            return field.get(target);
        }
        return target;
    }

    public static Object get(Object target, String name) throws ReflectiveOperationException {
        if (target instanceof CoopBattleBridge && BATTLE_OFFER.containsKey(name)) {
            var entry = OwnedState.get(target, "battleEntryState");
            var offer = OwnedState.get(entry, "offer");
            return OwnedState.get(offer, BATTLE_OFFER.get(name));
        }
        Object owner = owner(target, name);
        return OwnedState.get(owner, name);
    }

    public static void set(Object target, String name, Object value) throws ReflectiveOperationException {
        if (target instanceof CoopBattleBridge && BATTLE_OFFER.containsKey(name)) {
            var entry = OwnedState.get(target, "battleEntryState");
            var offer = OwnedState.get(entry, "offer");
            var stage = entry.getClass().getDeclaredMethod("stageOffer", String.class, String.class, Object.class, long.class);
            stage.setAccessible(true);
            stage.invoke(entry,
                    name.equals("pendingPreEngageBattleId") ? value : OwnedState.get(offer, "battle"),
                    name.equals("pendingPreEngageTargetId") ? value : OwnedState.get(offer, "target"),
                    name.equals("pendingPreEngageDialog") ? value : OwnedState.get(offer, "dialog"),
                    name.equals("pendingPreEngageAtMillis") ? value : OwnedState.get(offer, "renewedAt"));
            return;
        }
        Object owner = owner(target, name);
        OwnedState.set(owner, name, value);
    }
}
