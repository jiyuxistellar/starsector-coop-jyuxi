package coop.combat;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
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
    private final Map<String,String> preparedRosters = new LinkedHashMap<>();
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
        String roster =
                "\"gameTimeMillis\":" + gameTimeMillis + ",\"set\":\"" + CoopJson.escape(snapshot.encode()) + '"'
                + (patrolScene.isEmpty() ? "" : ",\"patrolTarget\":\"" + CoopJson.escape(patrolTarget)
                + "\",\"patrolBaselineV1\":\"" + CoopJson.escape(patrolScene) + '"');
        installedRemoteSnapshot(guest,snapshot.encode());
        preparedRosters.put(guest,roster);
        return service.sendToPeerIfConnected(guest,message("PREPARE",now,roster));
    }

    // Only after the transport proved a resume of this session. Preserve both the
    // original cut and deadline. A new connection must issue its own READY.
    boolean resumeGuest(String id,long now) {
        Guest old=guests.get(id);
        String roster=preparedRosters.get(id);
        if (old==null || roster==null || now>=old.deadline() || !transition.acceptedParticipantPlayerIds().contains(id)
                || !service.isPeerConnected(id) || isCurrent(id,old)) return false;
        long link=service.peerConnectionGeneration(id);
        if (!service.sendToPeerIfConnected(id,message("PREPARE",now,roster))) return false;
        guests.put(id,new Guest(link,old.deadline(),false,old.patrolReceipt()));
        return true;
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
        return unavailableGuest(now,false);
    }

    String unavailableGuest(long now,boolean awaitResume) {
        for (String id : transition.acceptedParticipantPlayerIds()) {
            var progress = guests.get(id);
            if (progress != null && (!isCurrent(id, progress) ? !awaitResume || now>=progress.deadline()
                    : !progress.ready() && now>=progress.deadline())) {
                return id;
            }
        }
        return "";
    }

    private boolean isCurrent(String id, Guest progress) {
        return service.isPeerConnected(id) && service.peerConnectionGeneration(id) == progress.generation();
    }

    // Remember which campaign and connection were covered. Never use a
    // replacement sector or an unverified reconnect to finish a deferred READY.
    private SectorAPI coveredSector;
    private long coveredGeneration;
    private Long resumeGeneration;
    void waitForSurface(SectorAPI sector) {
        if(coveredSector==null){
            coveredSector=sector;
            coveredGeneration=service.connectionGeneration();
        }
    }
    boolean sameSurfaceOwner(SectorAPI sector) {
        return coveredSector==null || coveredSector==sector
                && (coveredGeneration==service.connectionGeneration() || resumePending());
    }
    void deferResume() {resumeGeneration=service.connectionGeneration();}
    boolean resumePending(){return resumeGeneration!=null && resumeGeneration==service.connectionGeneration();}

    CoopRemoteCampaignRelease contact;
    private final Map<String,String> snapshotProofs=new LinkedHashMap<>();
    void installedRemoteSnapshot(String id,String encoded) {
        snapshotProofs.put(id,coop.handshake.CoopChecksum.sha256Text(encoded));
    }
    String remoteSnapshot(String id){return snapshotProofs.getOrDefault(id,"");}

    boolean receivedRoster() { return receivedRoster; }

    void rosterReceived(String patrolScene) {
        installedPatrolReceipt = patrolScene.isEmpty() ? "" : coop.handshake.CoopChecksum.sha256Text(patrolScene);
        receivedRoster = true;
    }

    CoopRemoteCampaignRelease hostContact;
    private String waiting = "";
    void waitFor(String reason) {
        if (!reason.equals(waiting)) {
            waiting = reason;
            coop.util.CoopLog.info(CoopBattleEntryPreparation.class,
                    "Coop entry pending battle=" + transition.battleId() + " stage=" + reason);
        }
    }

    boolean locallyReady() { return preparedDialog != null; }

    boolean sameEncounter(InteractionDialogAPI dialog, String target) {
        return preparedDialog != null && preparedDialog == dialog && preparedTarget.equals(target)
                && (contact == null || contact.canPrepare());
    }

    boolean stillPrepared(InteractionDialogAPI dialog, String target) {
        return sameEncounter(dialog,target) && service.isConnected() && preparedGeneration == service.connectionGeneration();
    }

    boolean sendReady(InteractionDialogAPI dialog, String target, long now) {
        // A resumed transport needs a fresh READY, but cannot replace the
        // original contact or renew the acceptance window.
        if (contact!=null && (transition.isTimedOut(now) || !contact.canOperate()
                || locallyReady() && !sameEncounter(dialog,target))) return false;
        long generation=service.connectionGeneration();
        if (!service.sendToPeerIfConnected(transition.authorityPlayerId(), message("READY", now,
                "\"target\":\"" + CoopJson.escape(target) + '"'
                + (installedPatrolReceipt.isEmpty() ? "" : ",\"patrolReceipt\":\"" + installedPatrolReceipt + '"')))) {
            return false;
        }
        preparedDialog = dialog;
        preparedTarget = target;
        preparedGeneration = generation;
        coveredSector=null;
        resumeGeneration=null;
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
