package coop.combat;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import coop.fleet.CoopNpcFleetSetSnapshot;
import coop.net.CoopJson;
import coop.net.CoopMessages;
import coop.net.CoopNetService;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** Preparation for one host-authoritative transition, tied to each accepted guest's TCP link. */
final class CoopBattleEntryPreparation {
    private record Guest(long generation, long deadline, boolean ready, String patrolReceipt) {}

    private final CoopBattleTransition transition;
    private final CoopNetService service;
    private final Map<String, Guest> guests = new LinkedHashMap<>();
    private boolean receivedRoster;
    private String installedPatrolReceipt = "";
    private InteractionDialogAPI preparedDialog;
    private String preparedTarget;
    private long preparedGeneration;

    CoopBattleEntryPreparation(CoopBattleTransition transition, CoopNetService service) {
        this.transition = transition;
        this.service = service;
    }

    boolean belongsTo(CoopBattleTransition current) {
        return transition == current;
    }

    boolean matches(CoopMessages.Message message, CoopMessages.Payload payload) {
        return transition.sessionId().equals(message.sessionId())
                && transition.transitionId().equals(payload.requiredString("transitionId"))
                && transition.battleId().equals(payload.requiredString("battleId"));
    }

    boolean sendRoster(String guest, long now, long gameTimeMillis, Supplier<CoopNpcFleetSetSnapshot> capture,
                       String patrolTarget, String patrolScene) {
        if (guests.containsKey(guest)) {
            return false;
        }
        long generation = service.peerConnectionGeneration(guest);
        String receipt = patrolScene.isEmpty() ? "" : coop.handshake.CoopChecksum.sha256Text(patrolScene);
        guests.put(guest, new Guest(generation, now + CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS, false, receipt));
        var snapshot = capture.get();
        return service.sendToPeerIfConnected(guest, message("PREPARE", now,
                "\"gameTimeMillis\":" + gameTimeMillis + ",\"set\":\"" + CoopJson.escape(snapshot.encode()) + '"'
                + (patrolScene.isEmpty() ? "" : ",\"patrolTarget\":\"" + CoopJson.escape(patrolTarget)
                + "\",\"patrolBaselineV1\":\"" + CoopJson.escape(patrolScene) + '"')));
    }

    boolean confirmGuest(String guest, long now, String patrolReceipt) {
        var progress = guests.get(guest);
        if (progress == null || progress.ready() || now >= progress.deadline() || !isCurrent(guest, progress)
                || !progress.patrolReceipt().equals(patrolReceipt)) {
            return false;
        }
        guests.put(guest, new Guest(progress.generation(), progress.deadline(), true, patrolReceipt));
        return true;
    }

    boolean allGuestsReady() {
        for (String id : transition.participantPlayerIds()) {
            var progress = guests.get(id);
            if (progress == null || !progress.ready() || !isCurrent(id, progress)) {
                return false;
            }
        }
        return true;
    }

    String unavailableGuest(long now) {
        for (String id : transition.acceptedParticipantPlayerIds()) {
            var progress = guests.get(id);
            if (progress != null && (!isCurrent(id, progress) || !progress.ready() && now >= progress.deadline())) {
                return id;
            }
        }
        return "";
    }

    private boolean isCurrent(String id, Guest progress) {
        return service.isPeerConnected(id) && service.peerConnectionGeneration(id) == progress.generation();
    }

    boolean receivedRoster() { return receivedRoster; }

    void rosterReceived(String patrolScene) {
        installedPatrolReceipt = patrolScene.isEmpty() ? "" : coop.handshake.CoopChecksum.sha256Text(patrolScene);
        receivedRoster = true;
    }

    boolean locallyReady() { return preparedDialog != null; }

    boolean stillPrepared(InteractionDialogAPI dialog, String target) {
        return preparedDialog != null && preparedDialog == dialog && preparedTarget.equals(target)
                && service.isConnected() && preparedGeneration == service.connectionGeneration();
    }

    boolean sendReady(InteractionDialogAPI dialog, String target, long now) {
        if (!service.sendToPeerIfConnected(transition.authorityPlayerId(), message("READY", now,
                "\"target\":\"" + CoopJson.escape(target) + '"'
                + (installedPatrolReceipt.isEmpty() ? "" : ",\"patrolReceipt\":\"" + installedPatrolReceipt + '"')))) {
            return false;
        }
        preparedDialog = dialog;
        preparedTarget = target;
        preparedGeneration = service.connectionGeneration();
        return true;
    }

    private CoopMessages.Message message(String action, long now, String fields) {
        String payload = "{\"action\":\"" + action + "\",\"transitionId\":\""
                + CoopJson.escape(transition.transitionId()) + "\",\"battleId\":\""
                + CoopJson.escape(transition.battleId()) + "\"," + fields + '}';
        return new CoopMessages.Message(CoopMessages.Type.BATTLE_ENTRY, transition.sessionId(),
                service.nextSeq(), now, payload);
    }
}
