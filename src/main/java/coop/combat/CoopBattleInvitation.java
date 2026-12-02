package coop.combat;

import coop.net.CoopMessages;
import java.util.Collection;
import java.util.List;

/** What a received offer claims. Reading an offer must not grant consent or replace the active scene. */
record CoopBattleInvitation(CoopMessages.BattleTransitionData data, String authority, String participant,
                            String initiator, String initiatorName, List<String> targets) {
    enum Origin { NEW_ENCOUNTER, INHERITED_PURSUIT, INVALID_PURSUIT }

    CoopBattleInvitation {
        initiator = initiator.isBlank() || initiator.length() > 128 ? authority : initiator;
        initiatorName = initiatorName.length() > 128 ? "" : initiatorName;
        targets = List.copyOf(targets);
    }

    static CoopBattleInvitation from(CoopMessages.BattleTransitionData data, CoopMessages.Payload payload,
                                     String sender, String localPlayer, List<String> targets) {
        return new CoopBattleInvitation(data, sender, localPlayer,
                payload.optionalString("encounterInitiator", sender),
                payload.optionalString("encounterInitiatorName", ""), targets);
    }

    Origin origin(CoopBattleTransition previous, Collection<String> previousTargets) {
        if (!data.reason().startsWith("pursuit:")) return Origin.NEW_ENCOUNTER;
        if (previous == null || previous.phase() != CoopBattleTransition.Phase.CLOSED) return Origin.INVALID_PURSUIT;
        boolean sameEncounter = data.reason().equals("pursuit:" + previous.battleId())
                && previous.isParticipant(participant)
                && previous.authorityPlayerId().equals(authority)
                && targets.stream().anyMatch(previousTargets::contains);
        return sameEncounter ? Origin.INHERITED_PURSUIT : Origin.INVALID_PURSUIT;
    }

    boolean answersLocalAttack(String requestedFleetId, long requestAgeMillis, long timeoutMillis) {
        return initiator.equals(participant) && !requestedFleetId.isBlank()
                && requestAgeMillis >= 0 && requestAgeMillis < timeoutMillis
                && targets.contains(requestedFleetId);
    }
}
