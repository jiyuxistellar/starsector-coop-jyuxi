package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import coop.session.*;
import coop.util.CoopLog;
import coop.util.CoopCutTrace;
import java.util.*;
import java.util.function.LongSupplier;

/** Room-host coordination and bounded relay; it never runs a second combat simulation. */
public final class CoopDelegatedBattleCoordinator {
    private static final String JOURNAL = "coop.delegatedBattleJournal.v1";
    // Up to three UTF-8 bytes per UTF-16 code unit, encoded as four Base64 characters, plus a separator.
    private static final int MAX_WING_REPORT = CoopEncounterTargetHolds.MAX_SUPPORTING
            * (4 * CoopEncounterTargetHolds.MAX_FLEET_ID_LENGTH + 1);

    /**
     * Frozen roster for the delegated path. {@code players} contains guest seats only (including the
     * guest who owns delegated battle authority); the room host is the campaign coordinator and is
     * deliberately not in this roster while it remains on the campaign map. Thus three entries here
     * still means a four-client room: host + three guests. When the host joins the battle, the normal
     * host-authority {@link CoopBattleTransition} path is used instead.
     */
    public record Binding(String battleId,String authority,Set<String> players,Map<String,String> leases,
                          String target,String enemy,String location,String permit){
        public Binding {
            players = Set.copyOf(players);
            leases = Map.copyOf(leases);
            if (players.isEmpty() || players.size() > CoopNetStartupConfig.MAX_GUESTS_V1
                    || !players.contains(authority) || !leases.keySet().equals(players))
                throw new IllegalArgumentException("delegated battle guest roster");
            for (String player : players) {
                if (player.isBlank() || leases.get(player).isBlank()) throw new IllegalArgumentException("delegated peer lease");
            }
        }

        public Set<String> replicas() {
            var ids = new LinkedHashSet<>(players);
            ids.remove(authority);
            return Set.copyOf(ids);
        }

        private static Binding read(String battle, CoopMessages.Payload payload, String messageName) {
            var encodedPlayers = CoopCombatEngineReplica.unpack(required(payload, "players"));
            var players = new LinkedHashSet<>(encodedPlayers);
            if (players.size() != encodedPlayers.size()) throw new IllegalArgumentException(messageName + " duplicate guest");
            var rows = CoopCombatEngineReplica.unpack(required(payload, "leases"));
            if (rows.size() != players.size() * 2) throw new IllegalArgumentException(messageName + " lease count");
            var leases = new LinkedHashMap<String, String>();
            for (int index = 0; index < rows.size(); index += 2) {
                if (leases.put(rows.get(index), rows.get(index + 1)) != null) {
                    throw new IllegalArgumentException("duplicate " + messageName + " lease");
                }
            }
            return new Binding(battle, required(payload, "authority"), players, leases,
                    required(payload, "target"), required(payload, "enemy"), required(payload, "location"),
                    required(payload, "permit"));
        }

        private void writeRoster(Map<String, String> body, Set<String> orderedPlayers, Map<String, String> orderedLeases) {
            body.put("authority", authority);
            body.put("players", CoopCombatEngineReplica.pack(orderedPlayers));
            var rows = new ArrayList<String>(orderedLeases.size() * 2);
            orderedLeases.forEach((player, lease) -> {
                rows.add(player);
                rows.add(lease);
            });
            body.put("leases", CoopCombatEngineReplica.pack(rows));
        }

        private void writeEncounter(Map<String, String> body) {
            body.put("target", target);
            body.put("enemy", enemy);
            body.put("location", location);
            body.put("permit", permit);
        }

        private boolean sameEncounter(Binding next) {
            return battleId.equals(next.battleId) && authority.equals(next.authority) && players.equals(next.players)
                    && target.equals(next.target) && enemy.equals(next.enemy) && location.equals(next.location)
                    && permit.equals(next.permit);
        }

        private boolean usesLease(String player, String lease) {
            return Objects.equals(leases.get(player), lease);
        }
    }
    public interface Hooks {
        default void retryPayment(String battle,String charge) {}
        boolean busy();
        default boolean provisionalHostSeat(String id){return false;}
        default boolean hostPreparing(String id){return false;}
        default boolean collectingHostVote(){return false;}
        default boolean conflictsWithHost(String target,Set<String> players) { return false; }
        default String missionVersion(String kind,String target,String encounter,String battle,String actor,boolean arm) {
            return "";
        }
        default boolean verifyPatrol(CoopBattleResult result,String target,String encounter,String receipt) {return false;}
        default void finishPatrol(String encounter) {}
        default boolean missionJournal() {return false;}
        default boolean stationJournal() {return false;}
        default CoopWorldEvidence.Observation pinned(String target,String encounter) {return null;}
        default String worldVersion(String target,String encounter) { return ""; }
        default Map<String,Runnable> witnessedEffects(CoopBattleResult result) { return Map.of(); }
        default Map<String,Runnable> returnEffects(Binding b,boolean win) {
            var actions=new LinkedHashMap<String,Runnable>();
            actions.put("settlement",()->roundSettlementReady(b));
            if (win) actions.put("bounty",()->roundNativeBountyWin(b));
            return actions;
        }
        default boolean resumeOriginalPatrol(CoopBattleResult result,String target){return false;}
        default boolean applyWitnessed(CoopBattleResult result) { return false; }
        String authorize(String target,String producer,Set<String> players,String battle);
        void solo(String target,String player,long request);
        default boolean requiresPatrolOrder(String target) { return false; }
        default boolean requestedSoloEncounter(String target, long request) { return false; }
        default boolean staleRequest(String target,long request){return false;}
        default void pendingAccepted(){}
        void activate(Binding binding);
        void control(CoopMessages.Message message);
        void settled(String permit);
        default boolean permitMatches(Binding b,boolean ready){return false;}
        void fault(String reason);
        default void fault(String battle,String reason){fault(reason);}
        default void leasesChanged(Binding previous,Binding current,Set<String> available,Set<String> withdrawn){}
        default void notice(String reason){}
        default void participation(String permit,String battle,Map<String,String> firstShips) {}
        default void committed(String permit,Set<String> players){}
        default void roundCommitted(Binding binding, String parent, Set<String> players) {}
        default void roundCommitted(Binding binding, String parent, Set<String> players, String wing) {
            roundCommitted(binding, parent, players);
        }
        default void roundCommitted(Binding binding, String parent, Set<String> players, Set<String> wings) {
            roundCommitted(binding, parent, players, wings.size() == 1 ? wings.iterator().next() : "");
        }
        default boolean attachActivePursuitWing(Binding binding, String wing) { return false; }
        default boolean attachActivePursuitWings(Binding binding, Set<String> wings) {
            return wings.size() == 1 && attachActivePursuitWing(binding, wings.iterator().next());
        }
        default void roundPursuitWingCasualties(Binding binding, String wing, Set<String> members) {}
        default void roundPursuitWingSettlement(Binding binding, String wing) {}
        default boolean holdNativeAlly(Binding binding, String ally, String baseline) { return false; }
        default CoopNativeAllyLoss.Fleet prepareNativeAlly(Binding binding, String ally) { return null; }
        default void nativeAllyPrepared(Binding binding, String ally, CoopNativeAllyLoss.Fleet baseline) {}
        default CoopNativeAllyLoss.Fleet readRestoredNativeAlly(String actor, CoopNativeAllyPreparation.RestoredQuery query) { return null; }
        default void restoredNativeAllyReceived(CoopNativeAllyPreparation.RestoredQuery query, CoopNativeAllyLoss.Fleet state) {}
        default boolean applyNativeAlly(Binding binding, String ally, CoopNativeAllyLoss.Outcome outcome) { return false; }
        default void releaseNativeAllies(Binding binding) {}

        default void roundTargetDefeated(Binding binding) {}
        default void roundTargetCasualties(Binding binding, Set<String> members) {}
        default Set<String> commissionRoster(String player) { return Set.of(); }
        default boolean killTermsReady(Binding binding) {return true;}
        default void roundTargetKills(Binding binding, Map<String, CoopBattleEntityId> evidence) {}
        default void roundSettlementReady(Binding binding) {}
        default void roundMilestonesReady(Binding binding, boolean victory) {}
        default void roundMilestoneLosses(String battle,String authority,String target,Set<String> members) {}
        default void roundNativeBountyWin(Binding binding) {}
        default coop.campaign.CoopStockDerelictWake.DelegatedReceipt nativeDerelictTerminal(
                Binding binding, Set<String> casualties) { return null; }
        default boolean nativeDerelictProof(coop.campaign.CoopStockDerelictWake.DelegatedReceipt proof) { return false; }
        default void nativeDerelictSettled(coop.campaign.CoopStockDerelictWake.DelegatedReceipt proof) {}
        default boolean cancelScene(Binding binding){return false;}
        default boolean leaveAfterAuthorityExpiry(Binding binding){return false;}
        default void cancelledPeer(String battle,String player){}
        default void returningWithdrawn(Set<String> players){}
        default boolean holdTarget(String encounter, String target){return true;}
        default boolean validInitialTarget(String encounter,String target){return true;}
        /** Null keeps the target reserved while the native owner prepares the round. */
        default String preparePatrol(String encounter, String round, String authority, String target) { return ""; }
        default void releasePatrol(String round) {}
        default boolean installPatrol(Binding binding, String baseline) { return baseline.isEmpty(); }
        default boolean acceptPatrolDamage(Binding binding, String encounter, String damage) { return false; }
        default boolean patrolRoundApplied(Binding binding) { return true; }
        default boolean acceptPatrolMenu(Binding binding, String encounter, String menu) { return false; }
        default CoopStationAuthorityState.Anchor captureStationBaseline(String encounter, String target) { return null; }
        default boolean holdPursuitWing(Binding binding, String encounter, String wing) { return false; }
        default boolean holdPursuitWings(Binding binding, String encounter, Set<String> wings) {
            return wings.size() == 1 && holdPursuitWing(binding, encounter, wings.iterator().next());
        }
        default boolean holdRestoredTarget(CoopEncounterTargetHolds.PursuitOption option,String owner){return false;}
        default void commitRestoredTarget(CoopEncounterTargetHolds.PursuitOption option){}
        default void releaseTargets(String encounter){}
        default void recoverableSurvivor(Binding binding, String encounter, Set<String> roster, long expires) {}
        default boolean recoverablePartialSurvivor(Binding binding, String encounter, CoopPursuitDamage damage,
                                                    long expires) { return false; }
        default boolean recoverablePair(Binding binding, String encounter, CoopPursuitPair pair, long expires) { return false; }
        default void abandonSavedSurvivor(String encounter) {}
        default long reconnectGraceMillis(){try{return CoopNetStartupConfig.fromSystemProperties().reconnectGraceMillis();}catch(RuntimeException ex){return CoopNetStartupConfig.DEFAULT_RECONNECT_GRACE_SECONDS*1000L;}}
    }
    private static final long INVITE_MILLIS=45000, PREPARE_MILLIS=60000;
    private static final long AUTHORITY_FRAME_TIMEOUT_MILLIS = 15_000;
    private static final String FRAME_STREAM_STALLED = "authority frame stream stalled";
    private final CoopMessageTransport service;private final CoopSessionState session;private final LongSupplier clock;private final Hooks hooks;
    private static final class Room {
        String id,authority,target,enemy,location,permit="",fault="",previous="",next="";
        String encounter="";
        boolean waitingForPatrol;
        String missionKind="",missionVersion="";
        boolean personalEncounter;
        boolean authorityExpiredInCombat,streamWaiting;
        // BATTLE_STATUS uses the local tactical id, not the authority's transition id.
        final Map<String,String> replicaIds=new HashMap<>();
        final Map<String,CoopMessages.Message> beforeReturn=new HashMap<>();
        String beforeLease="";
        CoopMessages.Message pendingCommit;
        String pendingLease="";
        long patrolDeadline,entryDeadline;
        boolean queuedAdmission, competing;
        long patrolPursuitUntil;
        boolean preparedPatrol;
        boolean patrolWithdrew;
        CoopEncounterTargetHolds.PursuitOption restored;
        CoopStationAuthorityState.Anchor stationBaseline;
        String stationVersion="";
        long request,created,lastProgress,lastFrame;
        boolean campaignEnded,targetDefeatReceived,primaryTargetDestroyed;
        String originalKillClaims="";
        // Only a completed return whose final world submission was interrupted.
        // This is not a control lease or a reopening of the pursuit.
        boolean closedReturnExpired;
        CoopWorldEvidence.Observation closedTargetProof;
        String committedProof="";
        String preparedChild="";
        CoopPursuitOrders.LiveOrder incoming,outgoing;
        boolean pendingRelease;
        String pendingCancellation;
        boolean boundHandoff(){
            return incoming==null || incoming.matches(CoopPursuitOrders.data());
        }
        boolean targetReserved;
        final Map<String,String> invitationLeases=new LinkedHashMap<>();
        String requestLease="";
        String pursuitTarget; // Only the confirmed target for this parent round.
        final Set<String> encounterTargets=new LinkedHashSet<>();
        final Set<String> nativeOpponents = new LinkedHashSet<>();
        final Map<String, String> preparedNativeAllies = new LinkedHashMap<>();
        final Map<String, String> nativeAllyBaselines = new LinkedHashMap<>();
        final Map<String, CoopNativeAllyLoss.Outcome> nativeAllyOutcomes = new LinkedHashMap<>();
        final Set<String> nativeAllySettled = new LinkedHashSet<>();
        Set<String> unchangedSurvivor=Set.of(), targetCasualties=Set.of();
        CoopPursuitDamage partialSurvivor;
        // Candidate survivor reports are not receipts. Recovery can fail or
        // still be waiting for a casualty or an allied fleet proof.
        boolean partialSaved, pairSaved;
        Set<String> frozenWings = Set.of();
        CoopPursuitPair pursuitPair;
        final Map<String, Set<String>> wingCasualties = new LinkedHashMap<>();
        long survivorDeadline;
        final Map<String, Set<String>> killSourceRosters = new LinkedHashMap<>();
        Map<String, CoopBattleEntityId> pendingKills = Map.of();
        final Set<String> invited=new LinkedHashSet<>();final Map<String,Boolean> decisions=new LinkedHashMap<>();
        final Map<String,String> cancelledLeases=new LinkedHashMap<>();String returnBegin="",returnCommit="";final Map<String,String> returnReady=new LinkedHashMap<>(),returnedLeases=new LinkedHashMap<>(),returnAckLeases=new LinkedHashMap<>();final Map<String,Long> nextReturnReplay=new LinkedHashMap<>();final Map<String,String> returnReplayLeases=new LinkedHashMap<>();final Map<String,Integer> returnReplayAttempts=new LinkedHashMap<>();
        boolean pilotUnused;
        long leaseRevision;final Set<String> available=new LinkedHashSet<>(),withdrawn=new LinkedHashSet<>();final Map<String,Long> missingUntil=new LinkedHashMap<>();final Map<String,Set<String>> retiredLeases=new LinkedHashMap<>();Binding binding;CoopBattleTransition model;final Map<String,String> losses=new HashMap<>();
    }
    private final Map<String,Room> rooms=new LinkedHashMap<>();
    private Binding local;private boolean localFault, localClosed;
    private CoopStationAuthorityState.State localStationBaseline;
    private long localLeaseRevision;private Set<String> localAvailable=Set.of(),localWithdrawn=Set.of();
    boolean localReady(){return active()&&session.localPlayerId()!=null&&session.peerSessionId()!=null&&localAvailable.contains(local.authority())&&localAvailable.contains(session.localPlayerId())&&!localWithdrawn.contains(session.localPlayerId())&&Objects.equals(local.leases().get(session.localPlayerId()),session.peerSessionId());}
    private Map<String,String> invitation;private String waiting="";
    private String waitingTarget="",waitingLease="";
    private long waitingRequest=-1;
    private boolean ownsWaiting(String battle){
        return !waiting.isEmpty() && waiting.equals(battle) && Objects.equals(waitingLease,session.peerSessionId())
                && (waitingRequest<0 || !hooks.staleRequest(waitingTarget,waitingRequest));
    }
    private void discardOldWaiting(){
        if(!waiting.isEmpty() && !ownsWaiting(waiting))clearInvitation(waiting);
    }
    private void receivePending(String battle,CoopMessages.Payload payload){
        discardOldWaiting();
        if(!waiting.isEmpty() || retiredOffers.contains(battle) || invitationMatches(battle)
                || hooks.busy() && !hooks.collectingHostVote() || active() && !localClosed || !session.handshakeValidated()
                || !CoopBattleIdentity.belongsTo(battle,session.sessionId(),session.localPlayerId()))return;
        String target=payload.optionalString("target","");
        if(target.isBlank() || target.length()>512)return;
        long request=-1;
        if(session.remoteControlEnabled()){
            String lease=payload.optionalString("lease","");
            String raw=payload.optionalString("requestSeq","");
            if(lease.isBlank() || !lease.equals(session.peerSessionId()) || raw.isEmpty() || raw.length()>19)return;
            try {request=Long.parseLong(raw);}catch(NumberFormatException malformed){return;}
            if(request<0 || !raw.equals(Long.toString(request)) || hooks.staleRequest(target,request))return;
        }
        waitingTarget=target;waitingLease=session.peerSessionId();waitingRequest=request;waiting=battle;
        hooks.pendingAccepted();
    }
    // Votes belong to a battle id. The UI displays one question at a time.
    private final Map<String,Map<String,String>> offers=new LinkedHashMap<>();
    private void showNextOffer(){
        invitation=offers.values().stream().filter(o->!o.containsKey("accepted")).findFirst().orElse(null);
    }
    // Guest-only, same lifetime as the host room journal (at most 64 rounds).
    // A lease rotation must not turn a delivered or cancelled offer into a new one.
    private final Set<String> retiredOffers = new HashSet<>();
    private long nextHealth;
    private long hostFrameWatchResumedAt;

    /** The guest's local fleet object can have a different engine id on every client. */
    String otherEncounterOwner(String target, String player) {
        if (target == null || target.isBlank() || player == null || !roomHost()) return "";
        for (Room room : rooms.values()) {
            if (room.binding == null || room.campaignEnded || !room.next.isEmpty() || !room.fault.isEmpty()
                    || !room.encounterTargets.contains(target)) continue;
            if (!room.binding.players().contains(player) || room.withdrawn.contains(player)) return room.authority;
        }
        return "";
    }

    boolean holdsAuthorityEnd(String id,String owner,long now){
        Room r=rooms.get(id);
        if(r==null && roomHost() && id!=null && !id.isBlank()){
            for(var replica:rooms.values())if(id.equals(replica.replicaIds.get(owner))
                    && replica.binding!=null && replica.binding.replicas().contains(owner)
                    && !replica.withdrawn.contains(owner) && replica.fault.isEmpty()
                    && !replica.campaignEnded && replica.next.isEmpty() && !replica.authorityExpiredInCombat
                    && (replica.model.phase().committedOpen()
                    || replica.model.phase()==CoopBattleTransition.Phase.CLOSED && now-replica.lastProgress<PREPARE_MILLIS))return true;
        }
        if(r==null || !roomHost() || r.binding==null || !r.authority.equals(owner)
                || !r.fault.isEmpty() || r.campaignEnded || !r.next.isEmpty() || r.authorityExpiredInCombat)return false;
        return r.model.phase().committedOpen()
                || r.model.phase()==CoopBattleTransition.Phase.CLOSED && now-r.lastProgress<PREPARE_MILLIS;
    }

    private boolean authorityFramesOverdue(Room room, long now) {
        if (room.model.phase() != CoopBattleTransition.Phase.ACTIVE || !room.available.contains(room.authority)
                || !room.missingUntil.isEmpty()) return false;
        long observedSince = Math.max(hostFrameWatchResumedAt, Math.max(room.lastFrame, room.lastProgress));
        // An attached socket may already be silent. Only a later TCP frame from the
        // same authority proves it is still running while its tactical stream is stalled.
        return now - observedSince > AUTHORITY_FRAME_TIMEOUT_MILLIS
                && service.hasPeerTcpActivitySince(room.authority, observedSince + AUTHORITY_FRAME_TIMEOUT_MILLIS)
                && room.binding.replicas().stream()
                        .anyMatch(player -> room.available.contains(player) && !room.withdrawn.contains(player));
    }
    private long nextDefeatRetry;
    private final Map<String,String> pendingPatrolMenus = new LinkedHashMap<>();
    private final Map<String,String> pendingPatrolDamage = new LinkedHashMap<>();
    private final Map<String,Set<String>> pendingSurvivors=new LinkedHashMap<>();
    private record RoundTarget(String battle, String target) {}
    private final Map<RoundTarget, Set<String>> pendingWingLosses = new LinkedHashMap<>();
    private final Map<RoundTarget, String> pendingNativeAllyOutcomes = new LinkedHashMap<>();
    private final Map<RoundTarget, String> pendingMilestoneLosses = new LinkedHashMap<>();
    private final Map<String,String> pendingPursuitPairs = new LinkedHashMap<>();
    private final Map<String,String> pendingPartialSurvivors=new LinkedHashMap<>();
    // Leave room for the command envelope within the reliable transport's 1 MiB frame.
    static final int ROUND_CASUALTY_CHARS = 384 * 1024;
    private static final int ROUND_KILL_CLAIM_CHARS=256*1024;
    private record TargetCasualties(String target, boolean fleetLost, Set<String> memberIds, String killClaims) {}
    private final Map<String,TargetCasualties> pendingDefeats=new LinkedHashMap<>();
    void reportTargetDefeat(String battle,String target){
        reportTargetDefeat(battle,target,true,Set.of());
    }
    void reportTargetDefeat(String battle,String target,boolean fleetLost,Set<String> memberIds){
        reportTargetDefeat(battle, target, fleetLost, memberIds, Map.of());
    }
    void reportTargetDefeat(String battle,String target,boolean fleetLost,Set<String> memberIds,
                            Map<String, CoopBattleEntityId> evidence){
        if(!authority()||!local.battleId().equals(battle)||!local.target().equals(target))return;
        if (!fleetLost && memberIds.isEmpty()) return;
        if(!pendingDefeats.containsKey(battle)&&pendingDefeats.size()>=64)return;
        Set<String> members = Set.copyOf(memberIds);
        var report=new TargetCasualties(target, fleetLost, members, packKillClaims(members, evidence));
        if(pendingDefeats.putIfAbsent(battle,report)==null)sendDefeat(battle,report);
    }
    private void sendDefeat(String battle,TargetCasualties report){
        var message=fields(report.fleetLost()?"ROUND_DEFEAT":"ROUND_CASUALTIES",battle);
        message.put("target",report.target());
        message.put("lease",session.peerSessionId());
        if(!report.memberIds().isEmpty()){
            String encoded=CoopCombatEngineReplica.pack(report.memberIds());
            if(encoded.length()<=ROUND_CASUALTY_CHARS) {
                message.put("casualties",encoded);
                if (!report.killClaims().isEmpty() && report.killClaims().length() <= ROUND_KILL_CLAIM_CHARS)
                    message.put("killClaims", report.killClaims());
            }
            else if(!report.fleetLost())return;
        }
        send("",message);
    }
    private void replayDefeats(long now){
        if(now<nextDefeatRetry||session.peerSessionId()==null||pendingDefeats.isEmpty()&&pendingSurvivors.isEmpty()&&pendingPartialSurvivors.isEmpty()&&pendingPursuitPairs.isEmpty()&&pendingWingLosses.isEmpty()&&pendingNativeAllyOutcomes.isEmpty()&&pendingMilestoneLosses.isEmpty()&&pendingPatrolDamage.isEmpty()&&pendingPatrolMenus.isEmpty())return;
        nextDefeatRetry=now+1000;
        pendingPatrolDamage.forEach(this::sendPatrolDamage);
        pendingPatrolMenus.forEach(this::sendPatrolMenu);
        pendingDefeats.forEach(this::sendDefeat);
        pendingSurvivors.forEach(this::sendSurvivor);
        pendingPartialSurvivors.forEach(this::sendPartialSurvivor);
        pendingPursuitPairs.forEach(this::sendPursuitPair);
        pendingWingLosses.forEach(this::sendWingLoss);
        pendingNativeAllyOutcomes.forEach(this::sendNativeAllyOutcome);
        pendingMilestoneLosses.forEach(this::sendMilestoneLosses);
    }

    void reportMilestoneLosses(String battle,String target,Set<String> members) {
        if (!authority() || !local.battleId().equals(battle) || !localEncounterTargets.contains(target)
                || pendingMilestoneLosses.size()>CoopEncounterTargetHolds.MAX_SUPPORTING || members.isEmpty()
                || members.stream().anyMatch(id->id.isBlank() || id.length()>256)) return;
        String roster=CoopCombatStringListCodec.pack(new TreeSet<>(members));
        if (roster.length()>ROUND_CASUALTY_CHARS) return;
        var key=new RoundTarget(battle,target);
        if (pendingMilestoneLosses.putIfAbsent(key,roster)==null) sendMilestoneLosses(key,roster);
    }

    private void sendMilestoneLosses(RoundTarget key,String roster) {
        if (!service.isConnected() || session.peerSessionId()==null) return;
        var message=fields("NEX_MILESTONE_LOSSES",key.battle());
        message.put("lease",session.peerSessionId());
        message.put("target",key.target());
        message.put("losses",roster);
        send("",message);
    }

    void reportPatrolMenu(String round, String menu) {
        if (!authority() || !local.battleId().equals(round) || !("WITHDRAW".equals(menu) || "PURSUE".equals(menu))
                || pendingPatrolMenus.size() >= 64 && !pendingPatrolMenus.containsKey(round)) return;
        var prior = pendingPatrolMenus.get(round);
        if (menu.equals(prior) || "WITHDRAW".equals(prior)) return;
        pendingPatrolMenus.put(round, menu);
        sendPatrolMenu(round, menu);
    }

    private void sendPatrolMenu(String round, String menu) {
        var message = fields("PATROL_VICTORY_MENU", round);
        message.put("lease", session.peerSessionId());
        message.put("menu", menu);
        send("", message);
    }

    void reportPatrolDamage(String round, String damage) {
        if (damage.isEmpty() || damage.length() > 100_000 || !authority() || !local.battleId().equals(round)
                || pendingPatrolDamage.size() >= 64 && !pendingPatrolDamage.containsKey(round)) return;
        if (pendingPatrolDamage.putIfAbsent(round,damage) == null) sendPatrolDamage(round,damage);
    }
    private void sendPatrolDamage(String round, String damage) {
        var request = fields("PATROL_DAMAGE", round);
        request.put("lease",session.peerSessionId());
        request.put("damage",damage);
        send("",request);
    }

    void requestNativeAlly(String battle, String ally) {
        if (!authority() || !localReady() || !local.battleId().equals(battle)
                || !CoopEncounterTargetHolds.validId(ally) || local.target().equals(ally)) return;
        var request = fields("NATIVE_ALLY_PREPARE", battle);
        request.put("lease", session.peerSessionId());
        request.put("ally", ally);
        send("", request);
    }

    void requestRestoredNativeAlly(CoopNativeAllyPreparation.RestoredQuery query) {
        if (roomHost() || !session.handshakeValidated() || session.peerSessionId() == null) return;
        send("", restoredNativeAllyFields("RESTORED_NATIVE_ALLY_PREPARE", query, session.peerSessionId()));
    }

    private static Map<String, String> restoredNativeAllyFields(String action, CoopNativeAllyPreparation.RestoredQuery query, String lease) {
        var message = fields(action, query.round());
        message.put("lease", lease);
        message.put("proof", query.proof());
        message.put("target", query.target());
        message.put("ally", query.ally());
        message.put("nonce", query.nonce());
        return message;
    }

    private static CoopNativeAllyPreparation.RestoredQuery restoredNativeAllyQuery(String round, CoopMessages.Payload payload) {
        return new CoopNativeAllyPreparation.RestoredQuery(round, required(payload, "proof"),
                required(payload, "target"), required(payload, "ally"), required(payload, "nonce"));
    }

    void reportNativeAlly(String battle, String ally, String baseline) {
        if (!authority() || !local.battleId().equals(battle) || !CoopEncounterTargetHolds.validId(ally)
                || local.target().equals(ally) || !baseline.matches("[0-9a-f]{64}")) return;
        var report = fields("NATIVE_ALLY_BASELINE", battle);
        report.put("lease", session.peerSessionId());
        report.put("ally", ally);
        report.put("baseline", baseline);
        send("", report);
    }

    boolean reportNativeAllyOutcome(String battle, String ally, CoopNativeAllyLoss.Outcome outcome) {
        if (!authority() || !local.battleId().equals(battle)
                || pendingNativeAllyOutcomes.size() >= CoopEncounterTargetHolds.MAX_SUPPORTING) return false;
        var key = new RoundTarget(battle, ally);
        String encoded = outcome.wire();
        String prior = pendingNativeAllyOutcomes.putIfAbsent(key, encoded);
        if (prior == null) sendNativeAllyOutcome(key, encoded);
        return prior == null || prior.equals(encoded);
    }

    private void sendNativeAllyOutcome(RoundTarget key, String encoded) {
        if (!service.isConnected() || session.peerSessionId() == null) return;
        var report = fields("NATIVE_ALLY_OUTCOME", key.battle());
        report.put("lease", session.peerSessionId());
        report.put("ally", key.target());
        report.put("outcome", encoded);
        send("", report);
    }

    void reportNativeWing(String battle, String wing) {
        reportNativeWings(battle, Set.of(wing));
    }

    // The original roster is sampled before the first combat frame. A host may
    // still be moving from scene readiness or may lose the first message.
    // Retry that exact set, never infer supporting fleets from a result.
    private String wingRound="", wingRoster="";
    private long nextWingReport;
    private boolean wingConfirmed;
    private void repeatWings(long now) {
        if (wingRound.isEmpty() || wingConfirmed || now<nextWingReport || localClosed
                || !authority() || !local.battleId().equals(wingRound)
                || !session.handshakeValidated() || session.peerSessionId()==null
                || !local.usesLease(session.localPlayerId(),session.peerSessionId())) return;
        var report=fields("NATIVE_PURSUIT_WING",wingRound);
        report.put("lease",session.peerSessionId());
        report.put("wings",wingRoster);
        nextWingReport=deadline(now,2000);
        send("",report);
    }
    void reportNativeWings(String battle, Set<String> wings) {
        if (!authority() || !local.battleId().equals(battle) || wings.isEmpty()
                || wings.size() > CoopEncounterTargetHolds.MAX_SUPPORTING || wings.contains(local.target())
                || wings.stream().anyMatch(id -> !CoopEncounterTargetHolds.validId(id))) return;
        String roster=CoopCombatStringListCodec.pack(new TreeSet<>(wings));
        if (battle.equals(wingRound) && (!wingRoster.equals(roster) || wingConfirmed)) return;
        wingRound=battle;
        wingRoster=roster;
        wingConfirmed=false;
        nextWingReport=0;
        repeatWings(clock.getAsLong());
    }

    void reportWingCasualties(String battle, String target, Set<String> members) {
        if (!authority() || !local.battleId().equals(battle) || target.equals(local.target())
                || members.isEmpty() || members.stream().anyMatch(id -> !CoopPursuitDamage.validId(id))
                || pendingWingLosses.size() >= CoopEncounterTargetHolds.MAX_SUPPORTING) return;
        var loss = new RoundTarget(battle, target);
        var proof = Set.copyOf(members);
        if (pendingWingLosses.putIfAbsent(loss, proof) == null) sendWingLoss(loss, proof);
    }

    private void sendWingLoss(RoundTarget loss, Set<String> members) {
        if (!service.isConnected() || session.peerSessionId() == null) return;
        String roster = CoopCombatStringListCodec.pack(new TreeSet<>(members));
        if (roster.length() > ROUND_CASUALTY_CHARS) return;
        var fields = fields("PURSUIT_WING_CASUALTIES", loss.battle());
        fields.put("lease", session.peerSessionId());
        fields.put("wing", loss.target());
        fields.put("losses", roster);
        send("", fields);
    }

    void reportPursuitPair(String battle, CoopPursuitPair pair) {
        if (!authority() || !local.battleId().equals(battle) || pendingPursuitPairs.size() >= 64) return;
        String encoded = pair.wire();
        if (pendingPursuitPairs.putIfAbsent(battle, encoded) == null) sendPursuitPair(battle, encoded);
    }

    private void sendPursuitPair(String battle, String encoded) {
        if (!service.isConnected() || session.peerSessionId() == null) return;
        var report = fields("PURSUIT_PAIR", battle);
        report.put("lease", session.peerSessionId());
        report.put("pair", encoded);
        send("", report);
    }

    void reportPartialSurvivor(String battle, CoopPursuitDamage damage) {
        if (!authority() || !local.battleId().equals(battle) || pendingPartialSurvivors.size() >= 64) return;
        String encoded = damage.wire();
        if (pendingPartialSurvivors.putIfAbsent(battle, encoded) == null) sendPartialSurvivor(battle, encoded);
    }

    private void sendPartialSurvivor(String battle, String encoded) {
        if (!service.isConnected() || session.peerSessionId() == null) return;
        var report = fields("PARTIAL_SURVIVOR", battle);
        report.put("lease", session.peerSessionId());
        report.put("damage", encoded);
        send("", report);
    }

    void reportUnchangedSurvivor(String battle, Set<String> roster) {
        if(!authority()||!local.battleId().equals(battle)||roster.isEmpty()||roster.size()>CoopPursuitDamage.MAX_SHIPS
                ||pendingSurvivors.size()>=64)return;
        if(pendingSurvivors.putIfAbsent(battle,Set.copyOf(roster))==null)sendSurvivor(battle,roster);
    }

    private void sendSurvivor(String battle,Set<String> roster){
        if(!service.isConnected()||session.peerSessionId()==null)return;
        var report=fields("UNCHANGED_SURVIVOR",battle);
        report.put("lease",session.peerSessionId());
        String encoded=CoopCombatEngineReplica.pack(new TreeSet<>(roster));
        if (encoded.length()>ROUND_CASUALTY_CHARS) return;
        report.put("roster",encoded);
        send("",report);
    }
    private record PursuitRequest(String parent, String target, long expiresAt, long retryAt,
                                  boolean awaitingConfiguration,String charge,boolean sent) {
        PursuitRequest afterSend(long now) {
            return new PursuitRequest(parent, target, expiresAt, now + 1000L, false,charge,true);
        }

        PursuitRequest awaitingConfigurationUntil(long deadline) {
            return new PursuitRequest(parent, target, deadline, retryAt, true,charge,sent);
        }
    }

    private PursuitRequest pursuit;
    private boolean inheritedScene;
    private String localParent="";
    private String restoredParent="";
    private final Set<String> localEncounterTargets=new LinkedHashSet<>();
    void rememberEncounterTargets(String actor,String battle,Collection<String> ids){
        if(local==null || !local.battleId().equals(battle) || !local.authority().equals(actor))return;
        for(String id:ids)if(id!=null&&!id.isBlank()&&id.length()<=512&&localEncounterTargets.size()<256)localEncounterTargets.add(id);
    }
    boolean inheritedScene(){return inheritedScene;}
    String parentBattle(){return active()?localParent:"";}
    String restoredParent(){return active()?restoredParent:"";}
    // RETURN_COMMIT retains the binding for receipts and possible pursuit. It cannot by itself
    // authorize a cut. A probe can attest exactly one player's most recent applied round.
    private static String returnProof(String binding,Binding b,String digest) {
        return digest+coop.handshake.CoopChecksum.sha256Text(coop.compat.CoopNexCommandLedger.json(
                List.of(binding,b.battleId(),b.authority(),digest)));
    }

    private String cancelledReturn="";
    private static String cancellationDigest(Binding round,String owner,String lease) {
        return coop.handshake.CoopChecksum.sha256Text(coop.compat.CoopNexCommandLedger.json(
                List.of("NATIVE_CANCELLED",round.battleId(),round.authority(),round.permit(),round.target(),owner,lease)));
    }

    // The host may end a prepared encounter without ever committing combat.
    // FAULT alone proves neither that a replica left the engine nor that it
    // has returned on its current connection. Ask for its native exit receipt.
    private static boolean terminatedEntry(Room room) {
        return room.campaignEnded && canCancelReplica(room);
    }
    // A held target receipt must not keep B in an aborted native scene.
    // Only terminatedEntry may certify this cancellation for a shared save.
    private static boolean canCancelReplica(Room room) {
        if ((!room.campaignEnded && !room.pendingRelease) || room.binding == null || room.model == null
                || !room.next.isEmpty() || !room.returnBegin.isEmpty() || !room.returnCommit.isEmpty()
                || !room.losses.isEmpty() || room.model.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)
                || !room.model.committedParticipantPlayerIds().isEmpty()) return false;
        var phase = room.model.phase();
        return phase == CoopBattleTransition.Phase.ABORTED || (phase.entryPending() && !room.fault.isEmpty());
    }

    // Keep the public wire value unchanged. An empty response does not tell
    // the two guests whether it was a parent, successor, or world receipt
    // that kept the host from attesting the return.
    private String missingReturn(String player,Room room,String reason) {
        if (Boolean.getBoolean("coop.cutAudit")) {
            String facts="";
            if(room!=null) {
                facts=" battle="+room.id+" phase="+(room.model==null?"NONE":room.model.phase())
                        +" begin="+!room.returnBegin.isEmpty()+" commit="+!room.returnCommit.isEmpty()
                        +" lossOwners="+room.losses.size()+" ended="+room.campaignEnded
                        +" fault="+!room.fault.isEmpty()+" hasNext="+!room.next.isEmpty();
                try {
                    var data=CoopPursuitOrders.data();
                    var row=CoopWorldEvidence.read(data,room.id);
                    facts+=" known="+!row.isEmpty()+" report="+row.containsKey("digest")
                            +" worldDone="+CoopWorldEvidence.DONE.equals(row.get("state"))
                            +" released="+"RELEASED".equals(row.get("awards"));
                } catch(RuntimeException | LinkageError unreadable) {
                    facts+=" auditReadError="+unreadable.getClass().getSimpleName();
                }
            }
            CoopLog.info(getClass(),"Coop cut RETURN_MISSING seat="+player+" reason="+reason+facts);
        }
        return "";
    }

    String saveProof(String player,String binding) {
        if(!roomHost() || binding.isEmpty())return missingReturn(player,null,"NOT_BOUND");
        Room last=null;
        for(var r:rooms.values()) if(r.binding!=null && r.binding.players().contains(player))last=r;
        // This is evidence of leaving a cancelled replica only. No authority,
        // settlement, damage or rewards are inferred from a withdrawal receipt.
        if (last!=null && last.binding.replicas().contains(player) && !last.cancelledLeases.isEmpty()
                && (terminatedEntry(last)
                    || last.authorityExpiredInCombat && last.campaignEnded && last.returnBegin.isEmpty()
                    || last.withdrawn.contains(player) && !last.model.committedParticipantPlayerIds().contains(player))) {
            var peer=ready(player);
            if (peer!=null && peer.peerSessionId().equals(last.cancelledLeases.get(player)))
                return returnProof(binding,last.binding,cancellationDigest(last.binding,player,peer.peerSessionId()));
        }
        if(last==null)return missingReturn(player,null,"NO_ROUND");
        if(!last.campaignEnded)return missingReturn(player,last,"CAMPAIGN_OPEN");
        if(last.model==null || !last.fault.isEmpty())return missingReturn(player,last,"ROUND_UNAVAILABLE");
        if(last.pursuitTarget!=null && last.next.isEmpty())return missingReturn(player,last,"PURSUIT_OPEN");
        if(!sealedReturn(last))return missingReturn(player,last,"RETURN_INCOMPLETE");
        if(!last.authority.equals(player) && !last.model.committedParticipantPlayerIds().contains(player))
            return missingReturn(player,last,"SEAT_NOT_COMMITTED");
        var data=CoopPursuitOrders.data();
        if(data==null || !(data.get(JOURNAL) instanceof Map<?,?> j))return missingReturn(player,last,"NO_JOURNAL");
        if(!"READY".equals(j.get(last.id+":settlement")) || j.containsKey(last.id+":fault"))
            return missingReturn(player,last,"SETTLEMENT_NOT_READY");
        if(!CoopWorldEvidence.known(data,last.id))return missingReturn(player,last,"NO_WORLD_EVIDENCE");
        var seat=last;
        var chain=new LinkedHashSet<String>();
        while (!last.next.isEmpty()) {
            if (!chain.add(last.id) || seat.authority.equals(player)) return missingReturn(player,last,"INVALID_CHAIN");
            var child=rooms.get(last.next);
            if (child==null || !last.id.equals(child.previous) || !child.encounter.equals(seat.encounter)
                    || !child.authority.equals(seat.authority)) return missingReturn(player,last,"CHILD_IDENTITY");
            if (!child.campaignEnded || !child.fault.isEmpty()
                    || child.binding==null || child.model==null || !sealedReturn(child))
                return missingReturn(player,child,"CHILD_RETURN");
            if (!CoopWorldEvidence.known(data,child.id) || !"READY".equals(j.get(child.id+":settlement"))
                    || j.containsKey(child.id+":fault") || !last.id.equals(j.get(child.id+":committedParent")))
                return missingReturn(player,child,"CHILD_JOURNAL");
            last=child;
        }
        if (last.pursuitTarget!=null) return missingReturn(player,last,"TAIL_PURSUIT");
        for(String parent:chain) {
            var step=CoopWorldEvidence.read(data,parent);
            if (!last.id.equals(step.get("confirmedBy")) || !"RELEASED".equals(step.get("awards"))
                    || !rooms.get(parent).next.equals(step.get("child")) || !CoopWorldEvidence.sameRound(data,step)
                    || !CoopWorldEvidence.DONE.equals(step.get("state"))) return missingReturn(player,rooms.get(parent),"PARENT_UNCONFIRMED");
        }
        var row=CoopWorldEvidence.read(data,last.id);
        if(!session.sessionId().equals(row.get("session")) || !"RELEASED".equals(row.get("awards"))
                || !last.authority.equals(row.get("actor")))return missingReturn(player,last,"WORLD_RELEASE");
        if(CoopWorldEvidence.sealedResult(data,last.id,row)==null)
            return missingReturn(player,last,"WORLD_RECEIPT");
        return returnProof(binding,seat.binding,(String)row.get("digest"));
    }

    private boolean returnedForSave(String binding,String proof) {
        // A sealed return has no live tactical lease to renew. The save probe is bound
        // to the current connection and cut. Never revive the old controls on this path.
        if(!localClosed || local==null || session.peerSessionId()==null
                || !local.players().contains(session.localPlayerId()) || binding.isEmpty() || proof.length()!=128
                || invitation!=null || !offers.isEmpty() || !waiting.isEmpty() || !pendingPatrolMenus.isEmpty()
                || !pendingPatrolDamage.isEmpty() || !pendingDefeats.isEmpty() || !pendingSurvivors.isEmpty()
                || !pendingPartialSurvivors.isEmpty() || !pendingPursuitPairs.isEmpty()
                || !pendingWingLosses.isEmpty() || !pendingNativeAllyOutcomes.isEmpty()
                || !pendingMilestoneLosses.isEmpty())return false;
        var digest=proof.substring(0,64);
        if(!returnProof(binding,local,digest).equals(proof))return false;
        if (cancelledReturn.equals(local.battleId()) && local.replicas().contains(session.localPlayerId())
                && (localFault || localWithdrawn.contains(session.localPlayerId()))
                && digest.equals(cancellationDigest(local,session.localPlayerId(),session.peerSessionId()))) return true;
        if (localFault) return false;
        if(replica())return true; // The tactical author alone files a world result.
        var data=CoopPursuitOrders.data();
        return authority() && data!=null && data.get(CoopDelegatedReceipt.GOT) instanceof Map<?,?> done
                && CoopDelegatedReceipt.fact(local.authority(),local.battleId(),digest).equals(done.get(local.battleId()))
                && !(data.get(CoopDelegatedReceipt.WAIT) instanceof Map<?,?> q && q.containsKey(local.battleId()));
    }
    boolean needsOriginalScene() {return needsOriginalScene("","");}
    boolean needsOriginalScene(String binding,String proof) {
        if (!offers.isEmpty() || !waiting.isEmpty() || pursuit!=null || (local!=null && !returnedForSave(binding,proof))) return true;
        for (var room:rooms.values()) {
            if (!room.fault.isEmpty()) continue;
            if (!room.campaignEnded && (room.model==null
                    || room.model.phase()!=CoopBattleTransition.Phase.ABORTED
                    && room.model.phase()!=CoopBattleTransition.Phase.CLOSED || room.pursuitTarget!=null))
                return true;
            // A CLOSED tactical scene can still be the only authority for the
            // first authenticated report. A cold read cannot recreate its lease.
            if (roomHost() && (!room.campaignEnded || room.closedReturnExpired)
                    && room.next.isEmpty() && room.model!=null && room.binding!=null && sealedReturn(room)) {
                var row=CoopWorldEvidence.read(CoopPursuitOrders.data(),room.id);
                if ("RETURNED".equals(row.get("state")) && "RESERVED".equals(row.get("awards"))
                        && !row.containsKey("digest") && room.encounter.equals(row.get("encounter"))) return true;
            }
        }
        return false;
    }
    boolean pursuitPending(){return pursuit!=null;}
    boolean requestPursuit(){return authority()&&requestPursuit(local.target());}
    boolean requestPursuit(String target){return requestPursuit(target,()->{});}
    boolean requestPursuit(String target,Runnable beforeSend){return requestPursuit(target,beforeSend,"");}
    boolean requestPursuit(String target,Runnable beforeSend,String charge){
        if(!authority() || !knownEncounterTarget(target,local.target(),localEncounterTargets))return false;
        if(pursuit!=null) return pursuit.parent().equals(local.battleId()) && pursuit.target().equals(target)
                && pursuit.charge().equals(charge);
        {
            var origin=local;
            String parent=origin.battleId();
            beforeSend.run();
            if(!authority()||!origin.equals(local)||pursuit!=null)return false;
            long now=clock.getAsLong();
            pursuit=new PursuitRequest(parent,target,now+PREPARE_MILLIS,now,false,charge,false);
            retryPursuit(now);
        }
        return true;
    }
    private static boolean knownEncounterTarget(String target, String primary, Set<String> discovered) {
        return target != null && (target.equals(primary) || discovered.contains(target));
    }
    private void retryPursuit(long now){
        var pending=pursuit;
        if(pending==null||pending.awaitingConfiguration()||now<pending.retryAt()
                ||!authority()||!pending.parent().equals(local.battleId())||!service.isConnected())return;
        var request=fields("PURSUIT",pending.parent());
        if (!pending.charge().isEmpty()) {
            if(pending.sent()) hooks.retryPayment(pending.parent(),pending.charge());
            if(pending!=pursuit || !authority() || !pending.parent().equals(local.battleId()))return;
            request.put("forceId",pending.charge());
        }
        request.put("target",pending.target());
        request.put("lease",session.peerSessionId());
        send("",request);
        if(pursuit==pending)pursuit=pending.afterSend(now);
    }
    CoopDelegatedBattleCoordinator(CoopMessageTransport service,CoopSessionState session,LongSupplier clock,Hooks hooks){this.service=service;this.session=session;this.clock=clock;this.hooks=hooks;}
    private boolean roomHost(){return service.role()==CoopConnectionRole.HOST;}
    public Binding binding(){return local;}
    public boolean active(){return local!=null&&!localFault;}
    public boolean authority(){return active()&&local.authority().equals(session.localPlayerId());}
    public boolean replica(){return active()&&!local.authority().equals(session.localPlayerId());}
    public boolean faulted(){return local!=null&&localFault;}
    public boolean trustedActor(String id){return active()&&local.players().contains(id);}
    public Map<String,String> replicaLeases(){if(!active())return Map.of();var copy=new LinkedHashMap<>(local.leases());copy.remove(local.authority());copy.keySet().retainAll(localAvailable);copy.keySet().removeAll(localWithdrawn);if(!localReady())copy.clear();return Map.copyOf(copy);}
    private CoopPeerSessionRegistry.PeerSnapshot ready(String id){return session.peerRegistry().find(id).filter(p->p.status()==CoopPeerSessionRegistry.Status.CONNECTED&&p.handshakeValidated()&&p.seedLocked()&&session.sessionId().equals(p.sessionId())&&p.peerSessionId()!=null&&!p.peerSessionId().isBlank()&&service.isPeerConnected(id)).orElse(null);}
    private static Map<String,String> fields(String action,String battle){var m=new LinkedHashMap<String,String>();m.put("action",action);m.put("battle",battle);return m;}
    private static Map<String,String> derelictFields(String action, coop.campaign.CoopStockDerelictWake.DelegatedReceipt proof, String lease) {
        var body = fields(action, proof.round());
        body.put("host", proof.host()); body.put("actor", proof.actor()); body.put("target", proof.target());
        body.put("roster", proof.roster()); body.put("lease", lease);
        return body;
    }

    private static coop.campaign.CoopStockDerelictWake.DelegatedReceipt derelictProof(String round, CoopMessages.Payload body) {
        return new coop.campaign.CoopStockDerelictWake.DelegatedReceipt(required(body, "host"), required(body, "actor"),
                round, required(body, "target"), required(body, "roster"));
    }

    void requestNativeDerelictTerminal(coop.campaign.CoopStockDerelictWake.DelegatedReceipt proof) {
        if (!roomHost() && session.handshakeValidated() && session.peerSessionId() != null)
            send("", derelictFields("NATIVE_DERELICT_TERMINAL_QUERY", proof, session.peerSessionId()));
    }
    private boolean send(String to,Map<String,String> body){var message=new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,session.sessionId(),service.nextSeq(),clock.getAsLong(),new org.json.JSONObject(body).toString());if(roomHost())return service.sendToPeerIfConnected(to,message);service.send(message);return true;}
    @SuppressWarnings("unchecked") private Map<String,String> journal(){var data=Global.getSector().getPersistentData();Object old=data.get(JOURNAL);if(old instanceof Map<?,?>)return (Map<String,String>)old;var created=new LinkedHashMap<String,String>();data.put(JOURNAL,created);return created;}

    /** Exact loss evidence for owner delivery. This lookup never creates a room or a native encounter. */
    public static String settledLossPayload(Map<String,Object> data,String battle,String producer,
                                            Set<String> players,String owner){
        if(data==null||!(data.get(JOURNAL) instanceof Map<?,?> journal)
                ||!"CLOSED".equals(journal.get(battle+":phase"))
                ||!"READY".equals(journal.get(battle+":settlement"))
                ||journal.containsKey(battle+":fault")
                ||!(journal.get(battle+":loss:"+owner) instanceof String payload))return null;
        var round=coop.career.CoopEncounterRounds.get(data,battle);
        return round!=null&&round.authority().equals(producer)&&round.players().equals(players)
                &&round.players().contains(owner)?payload:null;
    }
    static boolean hasSettledSurvivorRound(Map<String,Object> data,String battle) {
        return data.get(JOURNAL) instanceof Map<?,?> journal&&"CLOSED".equals(journal.get(battle+":phase"))
                &&"READY".equals(journal.get(battle+":settlement"))&&!journal.containsKey(battle+":fault")
                &&!journal.containsKey(battle+":targetDefeated");
    }

    static Set<String> restoredPursuitPlayers(Map<String,Object> data,String battle) {
        if(!hasSettledSurvivorRound(data,battle)||!(data.get(JOURNAL) instanceof Map<?,?> journal)
                ||!"WIN".equals(journal.get(battle+":outcome"))
                ||!(journal.get(battle+":restorablePlayers") instanceof String roster)||roster.length()>2048)return Set.of();
        try{return Set.copyOf(CoopCombatEngineReplica.unpack(roster));}
        catch(IllegalArgumentException malformed){return Set.of();}
    }

    public static boolean settledVictory(Map<String, Object> data, String battle, String authority, String target) {
        return settledVictory(data, battle, authority, target, true);
    }

    public static boolean settledTargetWin(Map<String, Object> data, String battle, String authority, String target) {
        return settledVictory(data, battle, authority, target, false);
    }

    private static boolean settledVictory(Map<String, Object> data, String battle, String authority, String target,
                                          boolean entireTargetLost) {
        if (data == null || !(data.get(JOURNAL) instanceof Map<?, ?> journal)
                || !"CLOSED".equals(journal.get(battle + ":phase"))
                || !"READY".equals(journal.get(battle + ":settlement"))
                || !"WIN".equals(journal.get(battle + ":outcome"))
                || entireTargetLost && !target.equals(journal.get(battle + ":targetDefeated"))
                || journal.containsKey(battle + ":fault")) return false;
        var round = coop.career.CoopEncounterRounds.get(data, battle);
        return round != null && round.authority().equals(authority) && round.targets().contains(target);
    }
    private void record(Room r,String event,String detail){journal().put(r.id+":"+event,detail);}
    /** Called only after the room host explicitly chose to stay in campaign. */
    boolean offer(String target,String initiator,long request,String enemy,String location){
        if(!roomHost()||ready(initiator)==null)return false;
        Set<String> others=new LinkedHashSet<>();for(var p:session.peerRegistry().snapshot())if(!p.playerId().equals(initiator)&&ready(p.playerId())!=null&&!seatOccupied(p.playerId()))others.add(p.playerId());
        if(others.isEmpty() && !hooks.requiresPatrolOrder(target))return false;
        return beginOffer(target,initiator,request,enemy,location,others,null,false);
    }

    boolean offerPersonalEncounter(String target, String initiator, long request, String enemy, String location) {
        if (!roomHost() || ready(initiator) == null || engaged(initiator) || rooms.size() >= 64) return false;
        return beginOffer(target, initiator, request, enemy, location, Set.of(), null, true);
    }

    boolean hasPersonalOffer(String target, String initiator, long request) {
        return rooms.values().stream().anyMatch(room -> room.personalEncounter && !room.campaignEnded && room.fault.isEmpty()
                && room.target.equals(target) && room.authority.equals(initiator) && room.request == request);
    }
    boolean offerRestored(CoopEncounterTargetHolds.PursuitOption option,String initiator,long request,String location){
        if(!roomHost()||!option.owner().equals(initiator)||!option.players().contains(initiator)||option.players().contains(session.localPlayerId())
                ||option.players().size()<2||clock.getAsLong()>=option.expires())return false;
        for(var room:rooms.values()){
            if(room.restored!=null&&room.restored.id().equals(option.id())&&room.fault.isEmpty()&&!room.campaignEnded)
                return room.authority.equals(initiator)&&room.request==request;
        }
        if(option.players().stream().anyMatch(id->ready(id)==null||engaged(id)))return false;
        var others=new LinkedHashSet<>(option.players());others.remove(initiator);
        return beginOffer(option.target(),initiator,request,Objects.toString(option.label(),"原目标舰队"),location,others,option,false);
    }
    private boolean beginOffer(String target,String initiator,long request,String enemy,String location,Set<String> others,
                               CoopEncounterTargetHolds.PursuitOption restored, boolean personal){
        if ((restored!=null || personal ? engaged(initiator) : seatOccupied(initiator))
                || rooms.size()>=64 || hooks.conflictsWithHost(target,Set.of(initiator))) return false;
        if (!others.isEmpty()) {
            others=new LinkedHashSet<>(others);
            others.removeIf(id->hooks.conflictsWithHost(target,Set.of(id))
                    && (restored!=null || !hooks.provisionalHostSeat(id)));
            if (others.isEmpty() && !personal && !hooks.requiresPatrolOrder(target)) return false;
        }
        if (CoopWorldEvidence.blocked(CoopPursuitOrders.data(),target)
                || CoopPursuitOrders.blocked(CoopPursuitOrders.data(),target)
                || elsewhere(null,target)) return false;
        Room r=new Room();r.id=CoopBattleIdentity.createId(session.sessionId(),initiator,service.nextSeq());r.encounter=restored==null?r.id:restored.encounter();r.authority=initiator;r.target=target;r.encounterTargets.add(target);r.request=request;r.enemy=enemy;r.location=location;r.created=r.lastProgress=clock.getAsLong();r.invited.addAll(others);r.restored=restored;
        var requestingPeer=ready(initiator);
        if (requestingPeer==null) return false;
        r.requestLease=requestingPeer.peerSessionId();
        for(String id:others){
            var peer=ready(id);
            if(peer==null)return false;
            r.invitationLeases.put(id,peer.peerSessionId());
        }
        if (restored==null) {
            if (!hooks.holdTarget(r.encounter,r.target)) return false;
            r.targetReserved=true;
        }
        r.competing=hooks.provisionalHostSeat(initiator) || others.stream().anyMatch(hooks::provisionalHostSeat);
        for (var prior:rooms.values()) {
            if (prior.campaignEnded || !prior.fault.isEmpty() || prior.binding!=null) continue;
            if (prior.invited.contains(initiator) || !Collections.disjoint(prior.invited,others))
                r.competing=prior.competing=true;
        }
        rooms.put(r.id,r);record(r,"phase","INVITING");
        r.personalEncounter = personal;
        var pending=fields("PENDING",r.id);pending.put("target",target);
        if(session.remoteControlEnabled()){
            pending.put("lease",r.requestLease);pending.put("requestSeq",Long.toString(request));
        }
        send(initiator,pending);
        for(String id:others){var invite=fields("INVITE",r.id);invite.put("authority",initiator);invite.put("name",session.peerRegistry().find(initiator).orElseThrow().name());invite.put("target",target);invite.put("enemy",enemy);invite.put("location",location);send(id,invite);}
        if(others.isEmpty())finishInvites(r,null);
        return true;
    }
    // The immutable COMMIT roster survives a disconnect, a fault and a cold room.
    static boolean pendingCommit(Map<String,Object> data,String target,Set<String> seats) {
        if(data==null || !(data.get(JOURNAL) instanceof Map<?,?> log))return false;
        for(var item:log.entrySet()){
            if(!(item.getKey() instanceof String key) || !key.endsWith(":phase"))continue;
            String id=key.substring(0,key.length()-6);
            Object phase=item.getValue();
            if(!"ACTIVE".equals(phase) && !"RETURNING".equals(phase) && !"RETURN_READY".equals(phase)
                    && !("CLOSED".equals(phase) && (log.containsKey(id+":fault")
                        || !"READY".equals(log.get(id+":settlement")))))continue;
            var round=coop.career.CoopEncounterRounds.get(data,id);
            if(round!=null && (target!=null && round.targets().contains(target)
                    || !Collections.disjoint(seats,round.players())))return true;
        }
        return false;
    }
    private boolean unsettled(String target,Set<String> seats) {
        if(!roomHost())return false;
        for(var room:rooms.values()){
            if(room.model==null || !room.model.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT))continue;
            if(!room.model.phase().committedOpen() && !(room.model.phase()==CoopBattleTransition.Phase.CLOSED
                    && !room.fault.isEmpty() && !"READY".equals(journal().get(room.id+":settlement"))))continue;
            if(target!=null && ownsFleet(room,target) || !Collections.disjoint(seats,committedPlayers(room)))return true;
        }
        return Global.getSector()!=null && pendingCommit(CoopPursuitOrders.data(),target,seats);
    }
    boolean seatOccupied(String id){
        return unsettled(null,Set.of(id)) || roomHost() && Global.getSector()!=null && CoopPursuitOrders.preparing(CoopPursuitOrders.data(),id)
                || rooms.values().stream().anyMatch(r->r.fault.isEmpty() && !r.campaignEnded
                && (r.model==null || !r.model.phase().terminal())
                && (r.authority.equals(id) || r.binding!=null && r.binding.players().contains(id)
                || (r.restored!=null || !r.previous.isEmpty()) && r.invited.contains(id)));
    }
    boolean engaged(String id){return unsettled(null,Set.of(id)) || roomHost() && Global.getSector()!=null && CoopPursuitOrders.preparing(CoopPursuitOrders.data(),id)
            || rooms.values().stream().anyMatch(r->r.fault.isEmpty()&&(r.model==null||r.model.phase()!=CoopBattleTransition.Phase.CLOSED&&r.model.phase()!=CoopBattleTransition.Phase.ABORTED)&&(r.authority.equals(id)||r.binding!=null&&r.binding.players().contains(id)||r.invited.contains(id)&&!Boolean.FALSE.equals(r.decisions.get(id))));}
    private static boolean ownsFleet(Room room,String id) {
        return room.encounterTargets.contains(id) || room.nativeAllyBaselines.containsKey(id)
                || !room.preparedNativeAllies.getOrDefault(id,"").isEmpty();
    }
    /** Releasing the native holds ends simulation, not the ownership dispute.
     * Keep the exact admitted targets/wings fenced on H's direct invitation
     * path too. Never infer a new result from an authority that has timed out. */
    private static boolean unresolvedFleet(Room room,String id) {
        return !room.fault.isEmpty() && room.model!=null
                && room.model.phase()!=CoopBattleTransition.Phase.CLOSED
                && room.model.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)
                && ownsFleet(room,id);
    }
    private boolean elsewhere(Room current,String id) {
        if (hooks.conflictsWithHost(id,Set.of())) return true;
        for (var r:rooms.values()) {
            if (unresolvedFleet(r,id)) return true;
            if (current!=null && current.encounter.equals(r.encounter)) continue;
            if (!r.fault.isEmpty() || r.campaignEnded || r.model!=null && r.model.phase()==CoopBattleTransition.Phase.ABORTED) continue;
            if (ownsFleet(r,id)) return true;
        }
        return false;
    }
    private boolean contested(Room room,String id) {
        return elsewhere(room,id) || CoopWorldEvidence.blocked(CoopPursuitOrders.data(),id)
                || CoopPursuitOrders.blocked(CoopPursuitOrders.data(),id);
    }

    boolean preparingOther(Set<String> seats) {
        for(var r:rooms.values()) {
            if(r.binding==null || !r.fault.isEmpty() || r.campaignEnded || r.model==null
                    || !r.model.phase().entryPending() || r.restored!=null || !r.previous.isEmpty())continue;
            if(!Collections.disjoint(seats,r.binding.players()))return true;
        }
        return false;
    }
    boolean conflictsWithDelegation(String target,Set<String> entrants) {
        if(unsettled(target,entrants))return true;
        for (var room:rooms.values()) {
            if (unresolvedFleet(room,target)) return true;
            if (!room.fault.isEmpty() || room.campaignEnded || room.model!=null
                    && room.model.phase()==CoopBattleTransition.Phase.ABORTED) continue;
            if (ownsFleet(room,target)) return true;
            if (room.model!=null && room.model.phase().terminal()) continue;
            if (entrants.contains(room.authority) && (room.binding!=null || !room.competing
                    || room.restored!=null || !room.previous.isEmpty())) return true;
            for (var id:entrants) {
                if (room.binding!=null && room.binding.players().contains(id)
                        || (room.restored!=null || !room.previous.isEmpty()) && room.invited.contains(id)
                        && !Boolean.FALSE.equals(room.decisions.get(id))) return true;
            }
        }
        return false;
    }
    private static String required(CoopMessages.Payload p,String name){return p.requiredString(name);}
    void handle(CoopMessages.Message message) {
        if (!service.isConnected() || !Objects.equals(session.sessionId(), message.sessionId())) return;
        var payload = CoopMessages.payload(message);
        String action = required(payload, "action");
        String battle = required(payload, "battle");
        if (roomHost()) {
            receiveGuestCommand(message.senderId(), action, battle, payload);
        } else if (session.remotePlayerId().equals(message.senderId())) {
            receiveHostCommand(message, action, battle, payload);
        }
    }

    private final CoopCasualtyNotices.HudLabels casualtyLabels=new CoopCasualtyNotices.HudLabels();
    private final Map<String,String> shownCasualties=new LinkedHashMap<>();
    void reportCasualty(CoopCasualtyNotices.Status row){
        if(!authority() || localClosed || !service.isConnected())return;
        var data=fields("HULL_NOTICE",local.battleId());
        data.put("member",row.id());data.put("side",Integer.toString(row.side()));
        data.put("name",row.name());data.put("state",row.state().name());
        data.put("lease",session.peerSessionId());
        send("",data);
    }
    private void hullNotice(String battle,CoopMessages.Payload payload,String actor,String lease){
        if(!Objects.equals(lease,required(payload,"lease")))return;
        String member=required(payload,"member"),name=required(payload,"name"),state=required(payload,"state");
        String side=required(payload,"side");
        if(!Set.of("0","1").contains(side)||!Set.of("DISABLED","DESTROYED").contains(state)
                ||member.length()>128||name.length()>128||member.isBlank()||name.isBlank()
                ||member.chars().anyMatch(Character::isISOControl)||name.chars().anyMatch(Character::isISOControl))return;
        var row=new CoopCasualtyNotices.Status(Integer.parseInt(side),member,name,CoopBattleStatus.ShipState.valueOf(state));
        Room r=rooms.get(battle);
        if(roomHost()){
            if(r==null||r.binding==null||!r.authority.equals(actor)||!r.fault.isEmpty()||!r.model.phase().committedOpen()
                    ||!r.binding.usesLease(actor,lease)||!r.available.contains(actor)||r.missingUntil.containsKey(actor))return;
        }else if(!replica() || localClosed || !local.battleId().equals(battle) || !local.usesLease(session.localPlayerId(),lease))return;
        if(shownCasualties.putIfAbsent(battle+"/"+row.key(),state)!=null)return;
        if(shownCasualties.size()>1024)shownCasualties.remove(shownCasualties.keySet().iterator().next());
        CoopLog.info(getClass(),"Coop authority casualty battle="+battle+" member="+row.key()+" state="+state);
        if(roomHost()){
            for(String id:r.binding.replicas())if(r.available.contains(id)&&!r.withdrawn.contains(id)){
                var data=fields("HULL_NOTICE",battle);
                data.put("member",member);data.put("name",name);data.put("side",side);data.put("state",state);
                data.put("lease",r.binding.leases().get(id));send(id,data);
            }
        }else hooks.notice("权威战损 "+casualtyLabels.render(battle,row.display()));
    }

    // A nested result never inherits the identity or sequence of the relay.
    // An invalid attachment cannot be downgraded to a digest-only request.
    static CoopMessages.Message nestedReport(String sid,String actor,String battle,CoopMessages.Payload body) {
        if(!(body.raw().get("report") instanceof String raw) || raw.isBlank() || raw.length()>120000
                || !(body.raw().get("sequence") instanceof String text) || text.isEmpty() || text.length()>19)return null;
        try {
            long seq=Long.parseLong(text);
            if(seq<=0 || !text.equals(Long.toString(seq)))return null;
            var report=new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,sid,seq,0,raw,actor);
            return battle.equals(CoopDelegatedReceipt.id(report))
                    && actor.equals(CoopMessages.payload(report).raw().get("engagingPlayerId")) ? report : null;
        } catch(IllegalArgumentException | IllegalStateException malformed) {
            CoopLog.warn(CoopDelegatedBattleCoordinator.class,"Invalid delegated result envelope",malformed);
            return null;
        }
    }

    private void receiveGuestCommand(String sender, String action, String battle, CoopMessages.Payload payload) {
        var peer = ready(sender);
        if ("WORLD_PREPARE".equals(action) || "WORLD_REVIEW".equals(action)) {
            var presented=payload.raw().get("lease");
            var seq=payload.raw().get("sequence");
            CoopCutTrace.change("HOST_ENVELOPE",battle,()->"action="+action+" actor="+CoopCutTrace.tag(sender)
                    +" ready="+(peer!=null)+" leaseMatch="+(peer!=null && peer.peerSessionId().equals(presented))
                    +" seq="+(seq instanceof String n && n.matches("[0-9]{1,19}")?n:"-")
                    +" report="+payload.raw().containsKey("report"));
        }
        if (peer == null) return;
        switch (action) {
            case "HULL_NOTICE" -> hullNotice(battle,payload,sender,peer.peerSessionId());
            case "WORLD_PREPARE" -> {
                if (!peer.peerSessionId().equals(required(payload,"lease"))) {
                    CoopCutTrace.change("PREPARE_REJECTED",battle,()->"cause=inactive_lease");
                    return;
                }
                var report=nestedReport(session.sessionId(),sender,battle,payload);
                if(report!=null)admitWorldEvidence(report,false);
                else CoopCutTrace.change("PREPARE_REJECTED",battle,()->"cause=envelope");
            }
            case "WORLD_REVIEW" -> {
                if (!peer.peerSessionId().equals(required(payload,"lease"))) {
                    CoopCutTrace.change("REVIEW_REJECTED",battle,()->"cause=inactive_lease");
                    return;
                }
                var digest=required(payload,"digest");
                if(payload.raw().containsKey("report") || payload.raw().containsKey("sequence")){
                    var report=nestedReport(session.sessionId(),sender,battle,payload);
                    if(report==null || !digest.equals(CoopDelegatedReceipt.signature(report))){
                        CoopCutTrace.change("REVIEW_REJECTED",battle,()->"cause=envelope");
                        return;
                    }
                    var data=CoopPursuitOrders.data();
                    var stored=CoopWorldEvidence.read(data,battle);
                    if(stored.containsKey("digest") && !digest.equals(stored.get("digest"))){
                        // A resubmission cannot hide a conflicting original behind a digest-only query.
                        // Reuse the initial admission checks before recording any dispute.
                        if(openForConflict(stored.get("state")))admitWorldEvidence(report,false);
                        CoopCutTrace.change("REVIEW_CONFLICT",battle,()->"state="+stored.get("state")+" digest="+digest);
                        return;
                    }
                    if(CoopWorldEvidence.known(data,battle) && !stored.containsKey("digest")){
                        var prior=rooms.get(battle);
                        if(prior!=null && prior.closedReturnExpired)
                            reviewExpiredSubmission(prior,report,peer.peerSessionId(),digest);
                        else admitWorldEvidence(report,true);
                        return;
                    }
                }
                reviewOriginal(sender,battle,digest);
            }
            case "WORLD_QUERY" -> {
                if (peer.peerSessionId().equals(required(payload,"lease")))
                    sendWorldReceipt(sender,battle,required(payload,"digest"));
            }
            case "NEX_MILESTONE_LOSSES" -> acceptMilestoneLosses(sender,peer.peerSessionId(),battle,payload);
            case "NATIVE_DERELICT_TERMINAL_QUERY" -> {
                if (!peer.peerSessionId().equals(required(payload, "lease"))) return;
                var proof = derelictProof(battle, payload);
                if (session.localPlayerId().equals(proof.host()) && sender.equals(proof.actor())
                        && hooks.nativeDerelictProof(proof)) {
                    send(sender, derelictFields("NATIVE_DERELICT_TERMINAL", proof, peer.peerSessionId()));
                }
            }
            case "RESTORED_NATIVE_ALLY_PREPARE" -> {
                if (!peer.peerSessionId().equals(required(payload, "lease"))) return;
                var query = restoredNativeAllyQuery(battle, payload);
                var state = hooks.readRestoredNativeAlly(sender, query);
                var response = restoredNativeAllyFields("RESTORED_NATIVE_ALLY_PREPARED", query, peer.peerSessionId());
                if (state != null) response.put("state", new CoopNativeAllyLoss.Outcome(state, Set.of()).wire());
                send(sender, response);
            }
            default -> {
                Room room = rooms.get(battle);
                if (room == null) return;
                if (replayClosedReceipt(room,sender,peer.peerSessionId(),action,payload)) return;
                if (room.binding != null && room.binding.players().contains(sender)
                        && !action.equals("WITHDRAW_ACK") && !action.equals("PURSUIT")
                        && (room.missingUntil.containsKey(sender) || !room.binding.usesLease(sender, peer.peerSessionId()))) return;
                receiveRoundCommand(room, sender, peer.peerSessionId(), action, payload);
            }
        }
    }

    // A closed parent never grants a tactical lease again. If the caller has
    // rotated, it may still recover a lost receipt for an identical, witnessed
    // fact. A first report or a different roster must never look acknowledged.
    private boolean replayClosedReceipt(Room room,String sender,String lease,String action,CoopMessages.Payload p) {
        if (room.binding==null || room.model==null || !room.authority.equals(sender) || !room.fault.isEmpty()
                || !sealedReturn(room) || !room.campaignEnded && mayKeepSavedSurvivor(room)) return false;
        switch(action) {
            case "UNCHANGED_SURVIVOR","ROUND_DEFEAT","ROUND_CASUALTIES","PARTIAL_SURVIVOR",
                    "PURSUIT_PAIR","PURSUIT_WING_CASUALTIES","NATIVE_ALLY_OUTCOME" -> {}
            default -> {return false;}
        }
        if (!lease.equals(required(p,"lease")) || !room.binding.players().contains(sender))return true;
        switch(action) {
            case "UNCHANGED_SURVIVOR" -> {
                if(!room.unchangedSurvivor.isEmpty() && CoopCombatEngineReplica.pack(new TreeSet<>(room.unchangedSurvivor))
                        .equals(required(p,"roster")))send(sender,fields("UNCHANGED_SURVIVOR_ACK",room.id));
            }
            case "ROUND_DEFEAT","ROUND_CASUALTIES" -> {
                if(room.targetDefeatReceived && room.primaryTargetDestroyed==action.equals("ROUND_DEFEAT")
                        && room.target.equals(required(p,"target")) && sameCasualties(room,p))acknowledgeDefeat(room,sender);
            }
            case "PARTIAL_SURVIVOR" -> {
                if(room.partialSaved && room.partialSurvivor!=null && room.partialSurvivor.wire().equals(required(p,"damage")))
                    send(sender,fields("PARTIAL_SURVIVOR_ACK",room.id));
            }
            case "PURSUIT_PAIR" -> {
                if(room.pairSaved && room.pursuitPair!=null && room.pursuitPair.wire().equals(required(p,"pair")))
                    send(sender,fields("PURSUIT_PAIR_ACK",room.id));
            }
            case "PURSUIT_WING_CASUALTIES" -> {
                String wing=required(p,"wing");
                var lost=room.wingCasualties.get(wing);
                if(lost!=null && CoopCombatStringListCodec.pack(new TreeSet<>(lost)).equals(required(p,"losses"))) {
                    var ack=fields("PURSUIT_WING_CASUALTIES_ACK",room.id);
                    ack.put("wing",wing);send(sender,ack);
                }
            }
            case "NATIVE_ALLY_OUTCOME" -> {
                String ally=required(p,"ally");
                var original=room.nativeAllyOutcomes.get(ally);
                if(original!=null && room.nativeAllySettled.contains(ally)
                        && original.wire().equals(required(p,"outcome")))acknowledgeNativeAlly(room,ally);
            }
        }
        return true;
    }

    private static boolean sameCasualties(Room room,CoopMessages.Payload p) {
        String encoded=p.optionalString("casualties","");
        if(encoded.length()>ROUND_CASUALTY_CHARS || !room.originalKillClaims.equals(p.optionalString("killClaims","")))return false;
        var list=CoopCombatEngineReplica.unpack(encoded);
        return list.size()==room.targetCasualties.size() && room.targetCasualties.equals(Set.copyOf(list));
    }

    private void acceptMilestoneLosses(String sender,String lease,String battle,CoopMessages.Payload payload) {
        if (!lease.equals(required(payload,"lease")) || !CoopBattleIdentity.belongsTo(battle,session.sessionId(),sender)) return;
        String target=required(payload,"target");
        if (!CoopEncounterTargetHolds.validId(target)) return;
        var saved=journal();
        boolean sealed="READY".equals(saved.get(battle+":settlement"));
        if (!sealed && !saved.containsKey(battle+":fault")) return;
        if (sealed && "LOSS".equals(saved.get(battle+":outcome"))) {
            String packed=required(payload,"losses");
            if (packed.length()>ROUND_CASUALTY_CHARS) return;
            var decoded=CoopCombatStringListCodec.unpack(packed);
            var members=Set.copyOf(decoded);
            if (members.isEmpty() || members.size()!=decoded.size()
                    || members.stream().anyMatch(id->id.isBlank() || id.length()>256)) return;
            hooks.roundMilestoneLosses(battle,sender,target,members);
        }
        var ack=fields("NEX_MILESTONE_LOSSES_ACK",battle);
        ack.put("target",target);
        ack.put("lease",lease);
        send(sender,ack);
    }

    private void receiveRoundCommand(Room room, String sender, String currentLease, String action,
                                     CoopMessages.Payload payload) {
        switch (action) {
            case "ROUND_DEFEAT", "ROUND_CASUALTIES" -> acceptDefeat(room, sender, payload, action.equals("ROUND_DEFEAT"));
            case "NATIVE_PURSUIT_WING" -> acceptNativeWing(room, sender, payload);
            case "NATIVE_ALLY_BASELINE" -> acceptNativeAllyBaseline(room, sender, payload);
            case "NATIVE_ALLY_PREPARE" -> prepareNativeAlly(room, sender, payload);
            case "NATIVE_ALLY_OUTCOME" -> acceptNativeAllyOutcome(room, sender, payload);
            case "PURSUIT_WING_CASUALTIES" -> acceptWingCasualties(room, sender, payload);
            case "PURSUIT_PAIR" -> acceptPursuitPair(room, sender, payload);
            case "PATROL_VICTORY_MENU" -> receivePatrolMenu(room, sender, payload);
            case "PATROL_DAMAGE" -> {
                if (room.preparedPatrol && originalAuthority(room, sender, payload) && sealedReturn(room)
                        && room.fault.isEmpty() && hooks.acceptPatrolDamage(room.binding, room.encounter,
                        required(payload, "damage"))) {
                    send(sender, fields("PATROL_DAMAGE_ACK", room.id));
                }
            }
            case "PARTIAL_SURVIVOR" -> acceptPartialSurvivor(room, sender, payload);
            case "UNCHANGED_SURVIVOR" -> acceptUnchangedSurvivor(room, sender, payload);
            case "WITHDRAW_ACK" -> {
                if (room.binding == null) return;
                boolean committed = room.model.committedParticipantPlayerIds().contains(sender);
                boolean expected = committed ? room.authorityExpiredInCombat && room.binding.replicas().contains(sender)
                        : room.withdrawn.contains(sender)
                            || canCancelReplica(room) && room.binding.replicas().contains(sender)
                                && currentLease.equals(room.returnReplayLeases.get(sender));
                String lease = required(payload, "lease");
                if (expected && lease.equals(currentLease) && !lease.equals(room.cancelledLeases.get(sender))) {
                    room.cancelledLeases.put(sender, lease);
                    hooks.cancelledPeer(room.id, sender);
                    if (terminatedEntry(room)) CoopLog.info(getClass(),
                            "Coop confirmed cancelled entry return battle="+room.id+" player="+sender);
                }
            }
            case "FORCE_DISPATCHED" -> {
                if (room.binding!=null && !room.previous.isEmpty() && room.boundHandoff() && room.authority.equals(sender)
                        && currentLease.equals(required(payload,"lease")) && room.binding.usesLease(sender,currentLease)
                        && room.model!=null && (room.model.phase()==CoopBattleTransition.Phase.STARTING
                            || room.model.phase()==CoopBattleTransition.Phase.SCENE_READY))
                    CoopPursuitOrders.guestDispatched(CoopPursuitOrders.data(),session.sessionId(),room.previous,
                            room.target,room.id,sender,currentLease,required(payload,"forceId"));
            }
            case "PURSUIT" -> receivePursuitRequest(room, sender, payload);
            case "DECISION" -> recordInvitationDecision(room, sender, currentLease, payload);
            case "ANCHOR" -> {
                if (room.binding == null || !room.binding.players().contains(sender)) return;
                String anchor = required(payload, "anchor");
                if (anchor.length() > 2048) throw new IllegalArgumentException("anchor size");
                record(room, "anchor:" + sender, anchor);
            }
            case "FAULT" -> {
                boolean open = room.model == null || room.model.phase() != CoopBattleTransition.Phase.CLOSED
                        && room.model.phase() != CoopBattleTransition.Phase.ABORTED;
                if (open && (room.authority.equals(sender) || room.binding != null && room.binding.players().contains(sender))) {
                    fail(room, required(payload, "reason"));
                }
            }
            default -> { }
        }
    }

    static boolean mayDecide(long created,long now,String lease,String expected,String choice){
        return now>=created && now-created<INVITE_MILLIS && lease!=null && !lease.isBlank()
                && lease.equals(expected) && ("0".equals(choice)||"1".equals(choice));
    }
    private void recordInvitationDecision(Room room,String sender,String lease,CoopMessages.Payload payload) {
        if(!room.fault.isEmpty() || room.binding!=null || !room.invited.contains(sender)
                || !room.previous.isEmpty() || room.waitingForPatrol)return;
        String vote=required(payload,"accept");
        long now=clock.getAsLong();
        if("BUSY".equals(vote) && !room.decisions.containsKey(sender)
                && mayDecide(room.created,now,lease,room.invitationLeases.get(sender),"0")){
            fail(room,"受邀舰队暂时无法入场，已取消整份准备");
            return;
        }
        if(!mayDecide(room.created,now,lease,room.invitationLeases.get(sender),vote)){
            if(now-room.created>=INVITE_MILLIS)fail(room,"invitation timed out before decision");
            return;
        }
        boolean accepted="1".equals(vote);
        Boolean prior = room.decisions.putIfAbsent(sender, accepted);
        if (prior != null && prior != accepted) throw new IllegalArgumentException("delegated consent sealed");
        if(prior!=null)return;
        if (room.decisions.keySet().containsAll(room.invited)) {
            finishInvites(room, room.previous.isEmpty() ? null : rooms.get(room.previous));
        }
    }

    private void receivePatrolMenu(Room room, String sender, CoopMessages.Payload payload) {
        String menu = required(payload, "menu");
        if (!(menu.equals("WITHDRAW") || menu.equals("PURSUE")) || !room.next.isEmpty() || !room.preparedPatrol
                || !originalAuthority(room, sender, payload) || !sealedReturn(room)
                || !"WIN".equals(room.model.outcome()) || !room.fault.isEmpty()
                || !hooks.acceptPatrolMenu(room.binding, room.encounter, menu)) return;
        if (menu.equals("WITHDRAW")) {
            room.patrolWithdrew = true;
            hooks.abandonSavedSurvivor(room.encounter);
            if (room.pursuitTarget != null) cancelPursuit(room, "狮卫已按剧情撤离，本次追击已结束。");
        } else {
            finishRoundOutcome(room);
        }
        var ack = fields("PATROL_VICTORY_MENU_ACK", room.id);
        ack.put("menu", menu);
        send(sender, ack);
    }

    private void receiveHostCommand(CoopMessages.Message message, String action, String battle, CoopMessages.Payload payload) {
        switch (action) {
            case "HULL_NOTICE" -> hullNotice(battle,payload,message.senderId(),session.peerSessionId());
            case "WORLD_RECEIPT" -> {
                if (Objects.equals(session.peerSessionId(),required(payload,"lease")))
                    CoopDelegatedReceipt.received(CoopPursuitOrders.data(),session.localPlayerId(),battle,required(payload,"digest"));
                CoopCutTrace.change("RETURN_ACK",battle,()->"digest="+required(payload,"digest")
                        +" leaseMatch="+Objects.equals(session.peerSessionId(),required(payload,"lease"))
                        +" received="+(CoopPursuitOrders.data().get(CoopDelegatedReceipt.GOT) instanceof Map<?,?> done
                        && CoopDelegatedReceipt.fact(session.localPlayerId(),battle,required(payload,"digest")).equals(done.get(battle))));
            }
            case "FORWARD" -> receiveForwardedControl(message, battle, payload);
            case "CONFIG" -> acceptConfiguration(battle, payload);
            case "LEASES" -> acceptLeases(payload, battle);
            case "INVITE" -> receiveInvitation(battle, payload);
            case "PENDING" -> {
                receivePending(battle,payload);
            }
            case "CANCEL_SCENE" -> receiveSceneCancellation(battle, payload);
            case "FAULT" -> receiveFault(battle, payload);
            case "CANCEL" -> clearInvitation(battle);
            case "PURSUIT_WAIT" -> receivePursuitWait(battle, payload);
            case "PURSUIT_CANCEL" -> {
                if (matchesLocalRound(battle) && (localClosed || pursuitPending())) {
                    pursuit = null;
                    hooks.notice(required(payload, "reason"));
                }
            }
            default -> receiveProofReply(action, battle, payload);
        }
    }

    private boolean matchesLocalRound(String battle) {
        return local != null && local.battleId().equals(battle);
    }

    private void receiveProofReply(String action, String battle, CoopMessages.Payload payload) {
        switch (action) {
            case "NATIVE_DERELICT_TERMINAL" -> {
                if (!currentHostLease(payload)) return;
                var proof = derelictProof(battle, payload);
                if (session.remotePlayerId().equals(proof.host()) && session.localPlayerId().equals(proof.actor()))
                    hooks.nativeDerelictSettled(proof);
            }
            case "RESTORED_NATIVE_ALLY_PREPARED" -> {
                if (!currentHostLease(payload)) return;
                var query = restoredNativeAllyQuery(battle, payload);
                var state = nativeAllyBaseline(payload, "state");
                if (state == null || state.lost().isEmpty())
                    hooks.restoredNativeAllyReceived(query, state == null ? null : state.survivors());
            }
            case "PATROL_RELEASE" -> {
                if (matchesLocalRound(battle) && local.target().equals(required(payload, "target"))
                        && currentHostLease(payload)) hooks.releasePatrol(battle);
            }
            case "NATIVE_PURSUIT_WING_ACK" -> {
                if (battle.equals(wingRound) && currentHostLease(payload)
                        && wingRoster.equals(required(payload,"wings"))) wingConfirmed=true;
            }
            case "NATIVE_ALLY_PREPARED" -> receiveNativeAllyBaseline(battle, payload);
            case "UNCHANGED_SURVIVOR_ACK" -> pendingSurvivors.remove(battle);
            case "PATROL_VICTORY_MENU_ACK" -> pendingPatrolMenus.remove(battle, required(payload, "menu"));
            case "PATROL_DAMAGE_ACK" -> pendingPatrolDamage.remove(battle);
            case "PARTIAL_SURVIVOR_ACK" -> pendingPartialSurvivors.remove(battle);
            case "PURSUIT_PAIR_ACK" -> pendingPursuitPairs.remove(battle);
            case "NEX_MILESTONE_LOSSES_ACK" -> {
                if (currentHostLease(payload)) pendingMilestoneLosses.remove(new RoundTarget(battle,required(payload,"target")));
            }
            case "PURSUIT_WING_CASUALTIES_ACK" -> pendingWingLosses.remove(new RoundTarget(battle, required(payload, "wing")));
            case "NATIVE_ALLY_OUTCOME_ACK" -> pendingNativeAllyOutcomes.remove(new RoundTarget(battle, required(payload, "ally")));
            case "ROUND_DEFEAT_ACK" -> {
                String target = required(payload, "target");
                pendingDefeats.computeIfPresent(battle, (id, report) -> report.target().equals(target) ? null : report);
            }
            default -> throw new IllegalArgumentException("delegated action");
        }
    }

    private boolean currentHostLease(CoopMessages.Payload payload) {
        return session.handshakeValidated() && Objects.equals(session.peerSessionId(), required(payload, "lease"));
    }

    private static CoopNativeAllyLoss.Outcome nativeAllyBaseline(CoopMessages.Payload payload, String field) {
        String raw = payload.optionalString(field, "");
        return raw.isEmpty() ? null : CoopNativeAllyLoss.Outcome.parse(raw);
    }

    private void receiveNativeAllyBaseline(String battle, CoopMessages.Payload payload) {
        if (!authority() || !localReady() || localClosed || !matchesLocalRound(battle) || !currentHostLease(payload)) return;
        String ally = required(payload, "ally");
        if (!CoopEncounterTargetHolds.validId(ally) || local.target().equals(ally)) return;
        var baseline = nativeAllyBaseline(payload, "baseline");
        if (baseline == null || baseline.lost().isEmpty())
            hooks.nativeAllyPrepared(local, ally, baseline == null ? null : baseline.survivors());
    }

    private void receiveInvitation(String battle, CoopMessages.Payload payload) {
        if (retiredOffers.contains(battle) || invitationMatches(battle)) return;
        boolean trading=coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation();
        if (trading || hooks.busy() && !hooks.collectingHostVote()
                || offers.size()>=64 || active() && !localClosed) {
            retiredOffers.add(battle);
            var decline = fields("DECISION", battle);
            decline.put("accept", trading?"0":"BUSY");
            send("", decline);
            return;
        }
        var offer = fields("INVITE", battle);
        offer.put("name", payload.optionalString("name", required(payload, "authority")));
        for (String key : List.of("authority", "target", "enemy", "location")) offer.put(key, required(payload, key));
        offer.put("lease",session.peerSessionId());offers.put(battle,offer);
        if(invitation==null)showNextOffer();
    }

    private boolean invitationMatches(String battle) {
        return offers.containsKey(battle) || invitation!=null && battle.equals(invitation.get("battle"));
    }

    private void clearInvitation(String battle) {
        retiredOffers.add(battle);
        offers.remove(battle);
        if (invitation!=null && battle.equals(invitation.get("battle"))) showNextOffer();
        if (battle.equals(waiting)) waiting = "";
    }

    private void receiveFault(String battle, CoopMessages.Payload payload) {
        boolean current = matchesLocalRound(battle);
        boolean matched = current || battle.equals(waiting) || invitationMatches(battle);
        if (current) {
            hooks.releasePatrol(battle);
            localFault = true;
            pursuit = null;
        }
        if (current || ownsWaiting(battle)) hooks.fault(battle, required(payload, "reason"));
        else if(matched)hooks.notice(required(payload,"reason"));
        clearInvitation(battle);
    }

    private void receiveSceneCancellation(String battle, CoopMessages.Payload payload) {
        if (!matchesLocalRound(battle) || !CoopDelegatedControlRoute.cancellationMatches(local, payload,
                session.localPlayerId(), session.peerSessionId()) || local.authority().equals(session.localPlayerId())) return;
        if ("AUTHORITY_EXPIRED".equals(payload.optionalString("cause", ""))) {
            if (hooks.leaveAfterAuthorityExpiry(local)) {
                localFault = true;
                localClosed = true;
                pursuit = null;
            }
            return;
        }
        if (!hooks.cancelScene(local)) return;
        var withdrawn = new LinkedHashSet<>(localWithdrawn);
        var available = new LinkedHashSet<>(localAvailable);
        withdrawn.add(session.localPlayerId());
        available.remove(session.localPlayerId());
        localWithdrawn = Set.copyOf(withdrawn);
        localAvailable = Set.copyOf(available);
        localClosed = true;
    }

    private void receiveForwardedControl(CoopMessages.Message message, String battle, CoopMessages.Payload payload) {
        if (!active() || !matchesLocalRound(battle)) return;
        var forwarded = CoopDelegatedControlRoute.unwrap(message, payload, local);
        switch (forwarded.type()) {
            case COMBAT_PAUSE -> CoopDelegatedControlRoute.checkForwardedPause(
                    forwarded, local, session.localPlayerId(), session.peerSessionId());
            case BATTLE_TRANSITION -> {
                if ("1".equals(payload.optionalString("terminal", ""))) {
                    var withdrawn = CoopDelegatedControlRoute.terminalWithdrawals(forwarded, payload, local);
                    withdrawn.remove(session.localPlayerId());
                    hooks.returningWithdrawn(Set.copyOf(withdrawn));
                }
            }
            default -> { }
        }
        hooks.control(forwarded);
    }

    private record GuestConfiguration(Binding binding, String previous, String restored, String patrol,
                                      CoopStationAuthorityState.State station) {
        boolean inherited() { return !previous.isEmpty(); }
    }

    private void acceptConfiguration(String battle, CoopMessages.Payload payload) {
        if (local != null && local.battleId().equals(battle)) return;
        if (retiredOffers.contains(battle)) throw new IllegalArgumentException("configuration for a retired invitation");
        if(active() && !localClosed)throw new IllegalArgumentException("overlapping delegated scene");
        String previous = payload.optionalString("previous", "");
        requireExpectedRound(battle, previous);
        Binding next = Binding.read(battle, payload, "delegated");
        String patrol = payload.optionalString("patrolBaselineV1", "");
        requireLocalRoster(next, previous, patrol, payload);
        var config = readEncounterConfiguration(next, previous, patrol, payload);
        installGuestConfiguration(config);
    }

    private void requireExpectedRound(String battle, String previous) {
        if (!previous.isEmpty()) {
            if (local == null || !localClosed || localFault || !previous.equals(local.battleId()))
                throw new IllegalArgumentException("pursuit does not follow the previous local battle");
            return;
        }
        if (ownsWaiting(battle)) return;
        var vote=offers.get(battle);
        if (vote==null || !"1".equals(vote.get("accepted")))
            throw new IllegalArgumentException("unsolicited delegated scene");
    }

    private void requireLocalRoster(Binding next, String previous, String patrol, CoopMessages.Payload payload) {
        var players = next.players();
        String player = session.localPlayerId();
        if(previous.isEmpty()){
            if(next.authority().equals(player)){
                if(!ownsWaiting(next.battleId()) || !waitingTarget.equals(next.target()))
                    throw new IllegalArgumentException("configuration changed the original request");
            }else{
                var vote=offers.get(next.battleId());
                if(vote==null || !"1".equals(vote.get("accepted")) || !next.target().equals(vote.get("target"))
                        || !next.authority().equals(vote.get("authority"))
                        || !Objects.equals(vote.get("lease"),session.peerSessionId()))
                    throw new IllegalArgumentException("configuration changed the accepted invitation");
            }
        }
        if (players.size() == 1 && previous.isEmpty()) {
            String requestField = patrol.isEmpty() ? "personalRequest" : "patrolRequest";
            boolean requested = next.authority().equals(player)
                    && hooks.requestedSoloEncounter(next.target(), Long.parseLong(payload.optionalString(requestField, "-1")));
            if (!requested) throw new IllegalArgumentException("delegated config identity/lease");
        }
        if (!players.contains(player) || players.contains(session.remotePlayerId())
                || !CoopBattleIdentity.belongsTo(next.battleId(), session.sessionId(), next.authority())
                || !next.usesLease(player, session.peerSessionId())) {
            throw new IllegalArgumentException("delegated config identity/lease");
        }
        if (!previous.isEmpty() && !matchesInheritedRound(next, payload))
            throw new IllegalArgumentException("pursuit changed encounter roster");
    }

    private GuestConfiguration readEncounterConfiguration(Binding next, String previous, String patrol, CoopMessages.Payload payload) {
        String restored = payload.optionalString("restoredParent", "");
        if (!restored.isEmpty() && (!previous.isEmpty() || restored.equals(next.battleId()) || restored.length() > 512))
            throw new IllegalArgumentException("invalid restored pursuit parent");
        String station = payload.optionalString("stationBaselineV1", "");
        var baseline = station.isEmpty() ? null : CoopStationAuthorityState.State.parse(station);
        if (baseline != null && (!next.authority().equals(session.localPlayerId()) || !next.target().equals(baseline.target())))
            throw new IllegalArgumentException("delegated station baseline scene");
        return new GuestConfiguration(next, previous, restored, patrol, baseline);
    }

    private void installGuestConfiguration(GuestConfiguration config) {
        var next = config.binding();
        if (local != null && (!config.inherited() || !next.target().equals(local.target()) || config.patrol().isEmpty())) {
            hooks.releasePatrol(local.battleId());
        }
        localStationBaseline = config.station();
        inheritedScene = config.inherited();
        localParent = config.previous();
        restoredParent = config.restored();
        local = config.binding();
        offers.remove(next.battleId());
        retiredOffers.add(next.battleId());
        localLeaseRevision = 0;
        localAvailable = local.players();
        localWithdrawn = Set.of();
        localEncounterTargets.clear();
        localEncounterTargets.add(local.target());
        localFault = false;
        localClosed = false;
        cancelledReturn="";
        pursuit = null;
        waiting = "";
        invitation = null;
        if (!config.patrol().isEmpty() && !hooks.installPatrol(next, config.patrol())) {
            reportFault("native patrol did not match the frozen encounter");
            return;
        }
        hooks.activate(next);
    }

    private boolean matchesInheritedRound(Binding next, CoopMessages.Payload payload) {
        return next.authority().equals(local.authority()) && next.players().equals(inheritedPlayers(payload))
                && next.leases().entrySet().stream().allMatch(entry -> local.usesLease(entry.getKey(), entry.getValue()))
                && knownEncounterTarget(next.target(), local.target(), localEncounterTargets)
                && next.location().equals(local.location());
    }

    private void receivePursuitWait(String battle, CoopMessages.Payload payload) {
        var pending=pursuit;
        if(pending==null||!pending.parent().equals(battle)||pending.awaitingConfiguration())return;
        long millis=Long.parseLong(required(payload,"millis"));
        if(millis<PREPARE_MILLIS||millis>7_200_000L)throw new IllegalArgumentException("pursuit wait bound");
        pursuit=pending.awaitingConfigurationUntil(clock.getAsLong()+millis);
    }
    boolean cancelInvitationRequest(String player,String target,long request){
        if(!roomHost())return false;
        for(Room room:rooms.values())if(room.fault.isEmpty()&&room.previous.isEmpty()
                &&room.authority.equals(player)&&room.target.equals(target)&&room.request==request
                &&ready(player)!=null && room.requestLease.equals(ready(player).peerSessionId())
                &&(room.model==null||room.model.phase()==CoopBattleTransition.Phase.OFFERED
                    ||room.model.phase()==CoopBattleTransition.Phase.ACCEPTED)){
            fail(room,"encounter initiator cancelled its invitation");return true;
        }
        return false;
    }
    private void acceptDefeat(Room room,String sender,CoopMessages.Payload message,boolean fleetLost){
        if(room.binding==null||!room.authority.equals(sender))return;
        if(!room.target.equals(required(message,"target")))return;
        var peer=ready(sender);
        if(peer==null||!peer.peerSessionId().equals(required(message,"lease")))return;
        if(room.targetDefeatReceived && (fleetLost!=room.primaryTargetDestroyed || !sameCasualties(room,message)))return;
        if(!room.fault.isEmpty()||rooms.values().stream().anyMatch(
                related->related.encounter.equals(room.encounter)&&related.campaignEnded)){
            if(room.targetDefeatReceived) acknowledgeDefeat(room,sender);
            return;
        }
        var phase=room.model.phase();
        boolean returned=sealedReturn(room);
        if(!phase.committedOpen()&&!returned)return;
        if(!returned&&!peer.peerSessionId().equals(room.binding.leases().get(sender)))return;
        if(!room.targetDefeatReceived){
            String encoded=message.optionalString("casualties","");
            if(encoded.length()>ROUND_CASUALTY_CHARS)throw new IllegalArgumentException("round casualty data size");
            var members=CoopCombatEngineReplica.unpack(encoded);
            var unique=Set.copyOf(members);
            if(!fleetLost&&unique.isEmpty()||unique.size()!=members.size()
                    ||unique.stream().anyMatch(member->member.isBlank()||member.length()>256))
                throw new IllegalArgumentException("round casualty member IDs");
            if(fleetLost){
                hooks.roundTargetDefeated(room.binding);
                room.primaryTargetDestroyed=true;
                record(room,"targetDefeated",room.target);
            }
            if(!unique.isEmpty())hooks.roundTargetCasualties(room.binding,unique);
            room.pendingKills = unpackKillClaims(message.optionalString("killClaims", ""), unique, room.killSourceRosters);
            room.targetDefeatReceived=true;
            room.targetCasualties=unique;
            room.originalKillClaims=message.optionalString("killClaims","");
            hooks.abandonSavedSurvivor(room.encounter);
        }
        if(returned) finishRoundOutcome(room);
        acknowledgeDefeat(room,sender);
    }

    private void finishRoundOutcome(Room room) {
        CoopWorldEvidence.reserveWings(CoopPursuitOrders.data(),room.id,room.wingCasualties.keySet());
        if (CoopWorldEvidence.awaitWorld(CoopPursuitOrders.data(),room.id)) {
            if (!room.pendingKills.isEmpty()) CoopWorldEvidence.reserveAwards(CoopPursuitOrders.data(),room.binding,room.pendingKills);
            return;
        }
        deliverRoundOutcome(room);
    }

    private void deliverRoundOutcome(Room room) {
        var evidence = room.pendingKills;
        if (!"WIN".equals(room.model.outcome()) || evidence.isEmpty() || dispatchKills(room.binding,evidence))
            room.pendingKills = Map.of();
        deliverReturnEffects(room.binding,"WIN".equals(room.model.outcome()));
        if (sealedReturn(room) && "WIN".equals(room.model.outcome()) && room.primaryTargetDestroyed
                && room.targetDefeatReceived && !room.targetCasualties.isEmpty()) {
            try {
                var proof = hooks.nativeDerelictTerminal(room.binding, room.targetCasualties);
                var peer = ready(room.authority);
                if (proof != null && peer != null && peer.peerSessionId().equals(room.binding.leases().get(room.authority)))
                    send(room.authority, derelictFields("NATIVE_DERELICT_TERMINAL", proof, peer.peerSessionId()));
            } catch (RuntimeException | LinkageError unreadable) {
                CoopLog.warn(getClass(), "Coop could not seal the original Derelict outcome", unreadable);
            }
        }
        if ("WIN".equals(room.model.outcome()))
            room.wingCasualties.keySet().forEach(wing -> disposition(room.id,"wing/"+wing,
                    ()->hooks.roundPursuitWingSettlement(room.binding, wing)));
        if ("WIN".equals(room.model.outcome()) || "LOSS".equals(room.model.outcome()))
            disposition(room.id,"milestones",()->hooks.roundMilestonesReady(room.binding,"WIN".equals(room.model.outcome())));
        if (sealedReturn(room)) room.nativeAllyOutcomes.keySet().forEach(ally -> settleNativeAlly(room, ally));
        persistSurvivor(room);
    }

    private void prepareNativeAlly(Room room, String sender, CoopMessages.Payload message) {
        if (!originalAuthority(room, sender, message) || room.campaignEnded || !room.fault.isEmpty()
                || !room.nativeOpponents.isEmpty()) return;
        var phase = room.model.phase();
        if (phase != CoopBattleTransition.Phase.STARTING && phase != CoopBattleTransition.Phase.SCENE_READY) return;
        String ally = required(message, "ally");
        if (!CoopEncounterTargetHolds.validId(ally) || room.target.equals(ally) || room.encounterTargets.contains(ally)
                || contested(room,ally)) return;
        String baseline = room.preparedNativeAllies.get(ally);
        if (baseline == null && room.preparedNativeAllies.size() < CoopEncounterTargetHolds.MAX_SUPPORTING) {
            var fleet = hooks.prepareNativeAlly(room.binding, ally);
            baseline = fleet == null ? "" : new CoopNativeAllyLoss.Outcome(fleet, Set.of()).wire();
            room.preparedNativeAllies.put(ally, baseline);
        }
        var response = fields("NATIVE_ALLY_PREPARED", room.id);
        response.put("lease", room.binding.leases().get(sender));
        response.put("ally", ally);
        response.put("baseline", baseline == null ? "" : baseline);
        send(sender, response);
    }

    private void acceptNativeAllyBaseline(Room room, String sender, CoopMessages.Payload message) {
        if (!originalAuthority(room, sender, message) || room.campaignEnded || !room.fault.isEmpty()) return;
        var phase = room.model.phase();
        if (!phase.committedOpen() && phase != CoopBattleTransition.Phase.STARTING
                && phase != CoopBattleTransition.Phase.SCENE_READY) return;
        String ally = required(message, "ally");
        String baseline = required(message, "baseline");
        if (!CoopEncounterTargetHolds.validId(ally) || !baseline.matches("[0-9a-f]{64}")
                || room.encounterTargets.contains(ally) || room.nativeAllyBaselines.containsKey(ally)
                || contested(room,ally)
                || !room.nativeOpponents.contains(room.target)
                || room.nativeAllyBaselines.size() >= CoopEncounterTargetHolds.MAX_SUPPORTING) return;
        if (hooks.holdNativeAlly(room.binding, ally, baseline)) room.nativeAllyBaselines.put(ally, baseline);
    }

    private void acceptNativeAllyOutcome(Room room, String sender, CoopMessages.Payload message) {
        if (!originalAuthority(room, sender, message)) return;
        String ally = required(message, "ally");
        if (!room.nativeAllyBaselines.containsKey(ally) || room.nativeAllySettled.contains(ally)
                || room.campaignEnded || !room.fault.isEmpty()) {
            var applied=room.nativeAllyOutcomes.get(ally);
            if(applied!=null && room.nativeAllySettled.contains(ally)
                    && applied.wire().equals(required(message,"outcome")))acknowledgeNativeAlly(room,ally);
            return;
        }
        if (!room.model.phase().committedOpen() && !sealedReturn(room)) return;
        if (room.encounterTargets.contains(ally)) return;
        var outcome = CoopNativeAllyLoss.Outcome.parse(required(message, "outcome"));
        var prior = room.nativeAllyOutcomes.putIfAbsent(ally, outcome);
        if (prior != null && !prior.equals(outcome)) return;
        if (sealedReturn(room)) {
            settleNativeAlly(room, ally);
            persistSurvivor(room);
        }
    }

    private void settleNativeAlly(Room room, String ally) {
        if (room.nativeAllySettled.contains(ally) || room.encounterTargets.contains(ally)
                || !hooks.applyNativeAlly(room.binding, ally, room.nativeAllyOutcomes.get(ally))) return;
        room.nativeAllySettled.add(ally);
        acknowledgeNativeAlly(room, ally);
    }

    private void acknowledgeNativeAlly(Room room, String ally) {
        var ack = fields("NATIVE_ALLY_OUTCOME_ACK", room.id);
        ack.put("ally", ally);
        send(room.authority, ack);
    }

    private void acceptUnchangedSurvivor(Room room,String sender,CoopMessages.Payload message) {
        var peer=ready(sender);
        if(room.binding==null||!room.authority.equals(sender)||peer==null
                ||!peer.peerSessionId().equals(required(message,"lease"))
                ||!peer.peerSessionId().equals(room.binding.leases().get(sender))
                ||!room.fault.isEmpty()||room.campaignEnded||room.targetDefeatReceived||!mayKeepSavedSurvivor(room)
                ||!room.model.phase().committedOpen()&&!sealedReturn(room))return;
        String packed=required(message,"roster");
        if(packed.length()>ROUND_CASUALTY_CHARS)return;
        var members=CoopCombatEngineReplica.unpack(packed);
        var roster=Set.copyOf(members);
        if(roster.isEmpty()||roster.size()>CoopPursuitDamage.MAX_SHIPS||roster.size()!=members.size()
                ||roster.stream().anyMatch(id->id.isBlank()||id.length()>256))return;
        if(!room.unchangedSurvivor.isEmpty()&&!room.unchangedSurvivor.equals(roster))return;
        room.unchangedSurvivor=roster;
        persistSurvivor(room);
        send(sender,fields("UNCHANGED_SURVIVOR_ACK",room.id));
    }

    private Map<String,String> wingVersions(Room room,Set<String> ids) {
        var versions=new TreeMap<String,String>();
        for (var id:ids) versions.put(id,Objects.toString(hooks.worldVersion(id,room.encounter),""));
        return versions;
    }
    private void acknowledgeWings(Room room, String sender, String group) {
        var ack=fields("NATIVE_PURSUIT_WING_ACK",room.id);
        ack.put("lease",room.binding.leases().get(sender));
        ack.put("wings",group);
        send(sender,ack);
    }
    private void acceptNativeWing(Room room, String sender, CoopMessages.Payload message) {
        if (!originalAuthority(room, sender, message) || !room.fault.isEmpty() || room.campaignEnded) return;
        if (!room.frozenWings.isEmpty()) {
            String original=CoopCombatStringListCodec.pack(new TreeSet<>(room.frozenWings));
            if (original.equals(required(message,"wings"))) acknowledgeWings(room,sender,original);
            return;
        }
        var phase = room.model.phase();
        if (phase != CoopBattleTransition.Phase.STARTING && phase != CoopBattleTransition.Phase.SCENE_READY
                && phase != CoopBattleTransition.Phase.ACTIVE) return;
        String packed = required(message, "wings");
        if (packed.length() > MAX_WING_REPORT) return;
        var decoded = CoopCombatStringListCodec.unpack(packed);
        var wings = Set.copyOf(decoded);
        if (wings.isEmpty() || wings.size() > CoopEncounterTargetHolds.MAX_SUPPORTING || wings.size() != decoded.size()
                || wings.contains(room.target) || wings.stream().anyMatch(id -> !CoopEncounterTargetHolds.validId(id))
                || wings.stream().anyMatch(id->room.nativeAllyBaselines.containsKey(id)
                    || !room.preparedNativeAllies.getOrDefault(id,"").isEmpty())) return;
        String group=CoopCombatStringListCodec.pack(new ArrayList<>(new TreeSet<>(wings)));
        if (!group.equals(journal().getOrDefault(room.id+":heldWingConflict",group))) return;
        if (wings.stream().anyMatch(id->contested(room,id))) {
            // No partial acquisition and no release of another scene's fleet. An identical full report can retry.
            record(room,"heldWingConflict",group);
            return;
        }
        if (!hooks.holdPursuitWings(room.binding, room.encounter, wings)) return;
        if (phase == CoopBattleTransition.Phase.ACTIVE && !hooks.attachActivePursuitWings(room.binding, wings)) return;
        if (CoopWorldEvidence.known(CoopPursuitOrders.data(),room.id))
            CoopWorldEvidence.attach(CoopPursuitOrders.data(),room.id,wingVersions(room,wings));
        journal().remove(room.id+":heldWingConflict");
        room.frozenWings = wings;
        room.encounterTargets.addAll(wings);
        CoopLog.info(getClass(),"Coop delegated native wings round="+room.id+" phase="+phase+" count="+wings.size());
        acknowledgeWings(room,sender,group);
    }

    private void acceptWingCasualties(Room room, String sender, CoopMessages.Payload message) {
        if (!originalAuthority(room, sender, message)) return;
        String wing = required(message, "wing");
        if (!room.frozenWings.contains(wing)) return;
        if (room.fault.isEmpty() && !room.campaignEnded
                && (room.model.phase().committedOpen() || sealedReturn(room))) {
            String packed = required(message, "losses");
            if (packed.length() > ROUND_CASUALTY_CHARS) return;
            var decoded = CoopCombatStringListCodec.unpack(packed);
            var members = Set.copyOf(decoded);
            if (members.isEmpty() || members.size() != decoded.size()
                    || members.stream().anyMatch(id -> !CoopPursuitDamage.validId(id))) return;
            var prior = room.wingCasualties.get(wing);
            if (prior != null && !prior.equals(members)) return;
            if (prior == null) {
                hooks.roundPursuitWingCasualties(room.binding, wing, members);
                room.wingCasualties.put(wing, members);
                hooks.abandonSavedSurvivor(room.encounter);
            }
            if (sealedReturn(room)) finishRoundOutcome(room);
        } else {
            var prior=room.wingCasualties.get(wing);
            if(prior==null || !CoopCombatStringListCodec.pack(new TreeSet<>(prior)).equals(required(message,"losses")))return;
        }
        var ack = fields("PURSUIT_WING_CASUALTIES_ACK", room.id);
        ack.put("wing", wing);
        send(sender, ack);
    }

    private void acceptPursuitPair(Room room, String sender, CoopMessages.Payload message) {
        if (!originalAuthority(room, sender, message)) return;
        if (!room.fault.isEmpty() || room.campaignEnded || room.primaryTargetDestroyed || !mayKeepSavedSurvivor(room)) {
            if(room.pairSaved && room.pursuitPair.wire().equals(required(message,"pair")))
                send(sender, fields("PURSUIT_PAIR_ACK", room.id));
            return;
        }
        if (!room.model.phase().committedOpen() && !sealedReturn(room)) return;
        var pair = CoopPursuitPair.parse(required(message, "pair"));
        var ids = pair.wings().stream().map(CoopEncounterTargetHolds.PursuitWing::target)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (ids.isEmpty() && (room.partialSurvivor != null || !room.unchangedSurvivor.isEmpty()
                || !room.nativeOpponents.equals(Set.of(room.target)) || pair.allies().containsKey(room.target))) return;
        if (!room.frozenWings.equals(ids)) return;
        if (room.pursuitPair != null && !room.pursuitPair.equals(pair)) return;
        room.pursuitPair = pair;
        persistSurvivor(room);
    }

    private boolean originalAuthority(Room room, String sender, CoopMessages.Payload message) {
        var peer = ready(sender);
        return room.binding != null && room.authority.equals(sender) && peer != null
                && peer.peerSessionId().equals(required(message, "lease"))
                && peer.peerSessionId().equals(room.binding.leases().get(sender));
    }

    private void acceptPartialSurvivor(Room room, String sender, CoopMessages.Payload message) {
        var peer = ready(sender);
        if (room.binding == null || !room.authority.equals(sender) || peer == null
                || !peer.peerSessionId().equals(required(message, "lease"))
                || !peer.peerSessionId().equals(room.binding.leases().get(sender))) return;
        if (!room.fault.isEmpty() || room.campaignEnded || room.primaryTargetDestroyed || !mayKeepSavedSurvivor(room)) {
            if(room.partialSaved && room.partialSurvivor.wire().equals(required(message,"damage")))
                send(sender, fields("PARTIAL_SURVIVOR_ACK", room.id));
            return;
        }
        if (!room.model.phase().committedOpen() && !sealedReturn(room)) return;
        var damage = CoopPursuitDamage.parse(required(message, "damage"));
        if (room.partialSurvivor != null && !room.partialSurvivor.equals(damage)) return;
        room.partialSurvivor = damage;
        persistSurvivor(room);
    }

    private void persistSurvivor(Room room) {
        long grace=hooks.reconnectGraceMillis();
        boolean pair = room.pursuitPair != null && (room.pursuitPair.singletonState().isEmpty()
                || room.nativeOpponents.equals(Set.of(room.target))) && (room.pursuitPair.primaryDamage() == null
                ? !room.targetDefeatReceived : room.targetDefeatReceived
                    && room.pursuitPair.primaryDamage().lost().equals(room.targetCasualties))
                && room.pursuitPair.supportingDamage().size() == room.wingCasualties.size()
                && room.pursuitPair.supportingDamage().entrySet().stream().allMatch(entry ->
                    entry.getValue().lost().equals(room.wingCasualties.get(entry.getKey())))
                && room.pursuitPair.allies().entrySet().stream().allMatch(entry ->
                    settledNativeAllyMatches(room, entry.getKey(), entry.getValue()));
        boolean partial = room.pursuitPair == null && room.frozenWings.isEmpty() && room.partialSurvivor != null && room.targetDefeatReceived
                && room.partialSurvivor.lost().equals(room.targetCasualties);
        boolean unchanged = room.pursuitPair == null && room.frozenWings.isEmpty()
                && !room.targetDefeatReceived && !room.unchangedSurvivor.isEmpty();
        if (room.pilotUnused || room.campaignEnded || room.patrolWithdrew || room.primaryTargetDestroyed || !mayKeepSavedSurvivor(room) || !pair && !partial && !unchanged
                || !"WIN".equals(room.model.outcome()) || !sealedReturn(room) || grace <= 0) return;
        long now=clock.getAsLong();
        Long currentDeadline=room.missingUntil.get(room.authority);
        if(room.survivorDeadline==0)room.survivorDeadline=deadline(now,grace);
        if(currentDeadline!=null)room.survivorDeadline=Math.min(room.survivorDeadline,currentDeadline);
        if(now>=room.survivorDeadline)return;
        var players=committedPlayers(room);players.removeAll(room.withdrawn);
        record(room,"restorablePlayers",CoopCombatEngineReplica.pack(new TreeSet<>(players)));
        if (pair) {
            if (hooks.recoverablePair(room.binding, room.encounter, room.pursuitPair, room.survivorDeadline)) {
                room.pairSaved=true;
                send(room.authority, fields("PURSUIT_PAIR_ACK", room.id));
            }
        } else if (partial) {
            if (hooks.recoverablePartialSurvivor(room.binding, room.encounter, room.partialSurvivor,
                    room.survivorDeadline)) {
                room.partialSaved=true;
                send(room.authority, fields("PARTIAL_SURVIVOR_ACK", room.id));
            }
        } else {
            hooks.recoverableSurvivor(room.binding,room.encounter,room.unchangedSurvivor,room.survivorDeadline);
        }
    }

    private static boolean settledNativeAllyMatches(Room room, String ally, String state) {
        boolean terminal = CoopNativeAllyLoss.isTerminalFingerprint(state);
        if (!terminal && !CoopNativeAllyLoss.isFingerprint(state)) return true;
        var outcome = room.nativeAllyOutcomes.get(ally);
        return room.nativeAllySettled.contains(ally) && outcome != null && terminal == outcome.destroyed()
                && state.equals(terminal ? CoopNativeAllyLoss.terminalFingerprint(outcome.survivors())
                        : outcome.survivors().fingerprint());
    }

    private boolean mayKeepSavedSurvivor(Room room) {
        if (room.pursuitTarget != null && !room.target.equals(room.pursuitTarget)) return false;
        Room successor = rooms.get(room.next);
        return successor == null || successor.model == null
                || !successor.model.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT);
    }

    private static String packKillClaims(Set<String> casualties, Map<String, CoopBattleEntityId> evidence) {
        if (evidence.isEmpty() || !casualties.containsAll(evidence.keySet())) return "";
        var fields = new ArrayList<String>(evidence.size() * 2);
        for (var entry : new TreeMap<>(evidence).entrySet()) {
            fields.add(entry.getKey());
            fields.add(entry.getValue().wireKey());
        }
        String encoded = CoopCombatEngineReplica.pack(fields);
        return encoded.length() <= ROUND_KILL_CLAIM_CHARS ? encoded : "";
    }

    private static Map<String, CoopBattleEntityId> unpackKillClaims(String encoded, Set<String> casualties,
                                                                      Map<String, Set<String>> rosters) {
        if (encoded.isEmpty() || encoded.length() > ROUND_KILL_CLAIM_CHARS || rosters.isEmpty()) return Map.of();
        try {
            var fields = CoopCombatEngineReplica.unpack(encoded);
            if (fields.size() % 2 != 0) return Map.of();
            var accepted = new LinkedHashMap<String, CoopBattleEntityId>();
            var claimed = new HashSet<String>();
            for (int index = 0; index < fields.size(); index += 2) {
                String victim = fields.get(index);
                if (!casualties.contains(victim) || !claimed.add(victim)) return Map.of();
                var source = CoopBattleEntityId.fromWireKey(fields.get(index + 1));
                if (rosters.getOrDefault(source.playerId(), Set.of()).contains(source.localEntityId())) {
                    accepted.put(victim, source);
                }
            }
            return Map.copyOf(accepted);
        } catch (IllegalArgumentException malformed) {
            // Optional attribution never invalidates an otherwise valid native casualty report.
            return Map.of();
        }
    }

    private void acknowledgeDefeat(Room room,String sender){
        var ack=fields("ROUND_DEFEAT_ACK",room.id);
        ack.put("target",room.target);
        send(sender,ack);
    }
    private boolean recheckInitial(Room r) {
        if (!r.targetReserved || !r.previous.isEmpty() || r.restored!=null) return true;
        try { if (hooks.validInitialTarget(r.encounter,r.target)) return true; }
        catch (RuntimeException | LinkageError unavailable) {
            CoopLog.warn(getClass(),"Cannot verify reserved fleet",unavailable);
        }
        fail(r,"原目标或舰队已经改变，已取消本次临时准备");
        return false;
    }
    private void finishInvites(Room r, Room prior){
        long now=clock.getAsLong();
        if(r.waitingForPatrol?now>=r.patrolDeadline:r.previous.isEmpty() && now-r.created>=INVITE_MILLIS){
            fail(r,"original preparation deadline expired");
            return;
        }
        var players = confirmedInvitees(r);
        if (players == null) return;
        if (!recheckInitial(r)) return;
        r.queuedAdmission=false;
        if(r.previous.isEmpty() && r.restored==null){
            if(!hooks.conflictsWithHost(r.target,Set.of()) && players.stream().anyMatch(hooks::hostPreparing)){
                r.queuedAdmission=true;
                return;
            }
            for(var other:rooms.values()){
                if(other==r || other.campaignEnded || !other.fault.isEmpty() || other.binding==null
                        || other.model==null || other.model.phase().terminal()
                        || Collections.disjoint(other.binding.players(),players))continue;
                if(other.model.phase().entryPending()){
                    r.queuedAdmission=true;
                    return;
                }
                fail(r,"参战舰队已由另一场接管");
                return;
            }
        }
        if (hooks.conflictsWithHost(r.target,players)) {
            fail(r,"目标或参战舰队已由房主场次占用");
            return;
        }
        boolean solo = players.size() == 1 && r.previous.isEmpty();
        boolean solePatrol = solo && hooks.requiresPatrolOrder(r.target);
        if (solo && !solePatrol && !r.personalEncounter) {
            if(r.competing){fail(r,"竞争邀请未取得本人同意，禁止改为单人");return;}
            if (r.targetReserved) releaseEncounter(r);
            hooks.solo(r.target, r.authority, r.request);
            r.fault = "no supporting participant";
            record(r, "phase", "SOLO_RELEASED");
            send(r.authority, fields("CANCEL", r.id));
            return;
        }
        var leases = configurationLeases(r, players);
        if (leases == null) return;
        String patrol;
        try {
            boolean held=r.targetReserved || r.waitingForPatrol || (r.restored==null?hooks.holdTarget(r.encounter,r.target):hooks.holdRestoredTarget(r.restored,r.authority));
            if(!held){fail(r,"encounter target is unavailable or already held");return;}
            patrol = hooks.preparePatrol(r.encounter, r.id, r.authority, r.target);
            if (patrol == null) {
                if (!r.waitingForPatrol) r.patrolDeadline = clock.getAsLong() + PREPARE_MILLIS;
                r.waitingForPatrol = true;
                return;
            }
            r.waitingForPatrol = false;
            if (solePatrol && patrol.isEmpty()) { fail(r,"protected patrol no longer has its original roster"); return; }
            r.stationBaseline = hooks.captureStationBaseline(r.encounter, r.target);
            if (r.stationBaseline!=null && hooks.stationJournal()) {
                r.stationVersion=CoopStationProof.arm(r.stationBaseline);
                if (r.stationVersion.isEmpty()) throw new IllegalStateException("missing station proof");
            }
            if (r.personalEncounter && !patrol.isEmpty()) throw new IllegalStateException("ambiguous original mission");
            if (r.personalEncounter || !patrol.isEmpty() && hooks.missionJournal()) {
                r.missionKind=r.personalEncounter?"ARCHIVE":"DIKTAT";
                r.missionVersion=hooks.missionVersion(r.missionKind,r.target,r.encounter,r.id,r.authority,true);
                if (r.missionVersion.isBlank() || r.stationBaseline!=null)
                    throw new IllegalStateException("cannot bind the original mission fleet");
            }
            r.permit=hooks.authorize(r.target,r.authority,players,r.id);
        } catch (RuntimeException | LinkageError ex) {
            fail(r,"could not hold or authorize the encounter target");
            CoopLog.warn(getClass(),"Coop delegated encounter admission failed",ex);
            return;
        }
        long configured=clock.getAsLong();
        if(r.waitingForPatrol || r.patrolDeadline!=0 && configured>=r.patrolDeadline
                || r.patrolDeadline==0 && r.previous.isEmpty() && configured-r.created>=INVITE_MILLIS){
            fail(r,"原准备时限已到，未发布配置");
            return;
        }
        r.entryDeadline=r.patrolDeadline!=0?r.patrolDeadline:deadline(configured,PREPARE_MILLIS);
        r.binding = new Binding(r.id, r.authority, players, leases, r.target, r.enemy, r.location, r.permit);
        r.model = new CoopBattleTransition(session.sessionId(), "st1." + r.id, r.id, r.authority,
                r.binding.replicas(), clock.getAsLong());
        r.model.apply(CoopBattleTransition.Action.OFFER, r.authority, "room host delegated authority", clock.getAsLong());
        r.available.addAll(players);
        r.lastProgress = clock.getAsLong();
        publishInviteConfiguration(r, prior, players, leases, patrol, solePatrol);
    }

    private void publishInviteConfiguration(Room r, Room prior, Set<String> players, Map<String, String> leases,
            String patrol, boolean solePatrol) {
        var config = fields("CONFIG", r.id);
        r.binding.writeRoster(config, players, leases);
        r.binding.writeEncounter(config);
        if(prior!=null){
            // Carry the host's sealed roster with CONFIG so it can be checked before activation.
            var committed=committedPlayers(prior);
            var withdrawn=new LinkedHashSet<>(prior.withdrawn);
            withdrawn.retainAll(committed);
            config.put("previous",prior.id);
            config.put("previousCommittedPlayers",CoopCombatEngineReplica.pack(committed));
            config.put("previousWithdrawnPlayers",CoopCombatEngineReplica.pack(withdrawn));
        }
        if(r.restored!=null)config.put("restoredParent",r.restored.round());
        if (r.personalEncounter) config.put("personalRequest", Long.toString(r.request));
        if (!patrol.isEmpty()) {
            r.preparedPatrol = true;
            config.put("patrolBaselineV1", patrol);
            if (solePatrol) config.put("patrolRequest",Long.toString(r.request));
        }
        record(r,"config",new org.json.JSONObject(config).toString());record(r,"phase","OFFERED");
        for (String id : players) {
            if (r.stationBaseline == null || !id.equals(r.authority)) {
                send(id, config);
            } else {
                var authorityConfig = new LinkedHashMap<>(config);
                authorityConfig.put("stationBaselineV1", r.stationBaseline.state().wire());
                send(id, authorityConfig);
            }
        }
    }
    private Set<String> confirmedInvitees(Room room) {
        if (room.previous.isEmpty() && (ready(room.authority)==null
                || !room.requestLease.equals(ready(room.authority).peerSessionId()))) {
            fail(room,"inviter connection changed before configuration");
            return null;
        }
        if (!room.decisions.keySet().containsAll(room.invited)) {
            fail(room, "invitation timed out without explicit responses");
            return null;
        }
        for (String id : room.invited) {
            var invitedPeer=ready(id);
            if (Boolean.TRUE.equals(room.decisions.get(id)) && (invitedPeer==null || room.previous.isEmpty()
                    && !invitedPeer.peerSessionId().equals(room.invitationLeases.get(id)))) {
                fail(room, "accepted participant disconnected before configuration");
                return null;
            }
        }
        Set<String> players = new LinkedHashSet<>();
        players.add(room.authority);
        for(String id:room.invited)if(Boolean.TRUE.equals(room.decisions.get(id)))players.add(id);
        if (!room.waitingForPatrol && !room.queuedAdmission) {
            for (String id : room.invited) {
                if (!players.contains(id)) send(id, fields("CANCEL", room.id));
            }
        }
        if (room.restored == null || players.equals(room.restored.players())) return players;
        fail(room, "original pursuit participants did not all confirm");
        return null;
    }

    private Map<String, String> configurationLeases(Room room, Set<String> players) {
        Map<String, String> leases = new LinkedHashMap<>();
        for (String id : players) {
            var peer = ready(id);
            if (peer==null || room.previous.isEmpty() && !peer.peerSessionId().equals(
                    id.equals(room.authority)?room.requestLease:room.invitationLeases.get(id))) {
                fail(room, "participant disconnected before configuration");
                return null;
            }
            leases.put(id, peer.peerSessionId());
        }
        return leases;
    }

    private static Set<String> committedPlayers(Room room){
        var committed=new LinkedHashSet<>(room.model.committedParticipantPlayerIds());
        committed.add(room.authority);
        return committed;
    }
    private Set<String> inheritedPlayers(CoopMessages.Payload config){
        var committed=new LinkedHashSet<>(CoopCombatEngineReplica.unpack(required(config,"previousCommittedPlayers")));
        var withdrawn=Set.copyOf(CoopCombatEngineReplica.unpack(required(config,"previousWithdrawnPlayers")));
        if(!local.players().containsAll(committed)||!committed.contains(local.authority())
                ||!committed.containsAll(withdrawn)||withdrawn.contains(local.authority()))
            throw new IllegalArgumentException("invalid previous pursuit roster");
        committed.removeAll(withdrawn);
        if(!Collections.disjoint(committed,localWithdrawn))
            throw new IllegalArgumentException("pursuit restored a withdrawn participant");
        return committed;
    }
    void notifyForceDispatch(String operation) {
        if (!authority() || !inheritedScene || localParent.isEmpty() || operation.isBlank()) return;
        var msg=fields("FORCE_DISPATCHED",local.battleId());
        msg.put("lease",session.peerSessionId());msg.put("forceId",operation);send("",msg);
    }
    boolean observeForce(String actor,String lease,String battle,String binding,String operation,String stage,
                         coop.save.CoopGuestFleetImage.ForceImage image,long sequence) {
        if (!roomHost() || image==null || !Set.of("BEFORE","AFTER").contains(stage)) return false;
        var room=rooms.get(battle);
        var current=ready(actor);
        if (room==null || room.binding==null || !room.authority.equals(actor) || current==null
                || !current.peerSessionId().equals(lease) || !room.binding.usesLease(actor,lease)
                || room.primaryTargetDestroyed || room.pursuitTarget!=null || room.campaignEnded || !room.next.isEmpty()
                || !room.fault.isEmpty() || room.missingUntil.containsKey(actor) || !room.available.contains(actor)
                || room.model==null || !room.model.phase().hasReturnMenu() || !"WIN".equals(room.model.outcome())) return false;
        var scope=CoopGuestForce.scope(session.sessionId(),room.binding);
        return scope.binding().equals(binding) && CoopGuestForce.record(CoopPursuitOrders.data(),scope,operation,
                "AFTER".equals(stage),image,sequence);
    }

    private void receivePursuitRequest(Room room, String sender, CoopMessages.Payload message) {
        var current=ready(sender);
        if (room.binding == null || !room.authority.equals(sender) || current==null
                || !current.peerSessionId().equals(message.optionalString("lease",""))) return;
        long now = clock.getAsLong();
        if (!mayRequestPursuit(room, now)) return;
        var pendingWorld=CoopWorldEvidence.read(CoopPursuitOrders.data(),room.id);
        if (pendingWorld.containsKey("awards") && !"RETURNED".equals(pendingWorld.get("state"))) return;

        refreshLeases(room, now);
        publishLeases(room);
        // Refresh can end the encounter or change the authority's lease.
        if (room.campaignEnded || !room.fault.isEmpty() || !room.model.phase().hasReturnMenu()) return;
        var peer = ready(sender);
        if (peer == null || !room.available.contains(sender) || !room.binding.usesLease(sender, peer.peerSessionId())) return;

        String target=message.optionalString("target",room.target);
        String fee=message.optionalString("forceId","");
        var data=CoopPursuitOrders.data();
        Map<String,Object> receipt=null;
        if (!fee.isEmpty() || CoopGuestForce.exists(data,room.id)) {
            if (fee.isEmpty() || !room.target.equals(target)
                    || !CoopGuestForce.paid(data,CoopGuestForce.scope(session.sessionId(),room.binding),fee)) return;
            receipt=CoopGuestForce.read(data,room.id);
        }
        if (sealPursuitTarget(room,target,receipt)) sendPursuitWait(room);
    }

    private boolean mayRequestPursuit(Room room, long now) {
        if (!room.next.isEmpty()) return false;
        if (room.pendingCancellation!=null || room.pendingRelease)return false;
        if (room.campaignEnded) {
            cancelPursuit(room, "本次遭遇已结束。");
            return false;
        }
        if (room.model.phase() == CoopBattleTransition.Phase.CLOSED) {
            expireClosedTarget(room, now);
            if (room.campaignEnded) return false;
        }
        if (!room.fault.isEmpty() || !room.model.phase().hasReturnMenu()) return false;
        if (room.model.returnedVictory()) return true;
        cancelPursuit(room, "本轮没有确认胜利，无法发起继承追击。");
        return false;
    }

    private boolean sealPursuitTarget(Room room, String target,Map<String,Object> receipt) {
        if (!knownEncounterTarget(target, room.target, room.encounterTargets))
            throw new IllegalArgumentException("pursuit target was not in the authenticated encounter");
        if (room.primaryTargetDestroyed && target.equals(room.target)) {
            cancelPursuit(room, "追击目标已被击毁。");
            return false;
        }
        if (room.pursuitTarget != null) {
            if (!room.pursuitTarget.equals(target)) throw new IllegalArgumentException("pursuit target already sealed");
            return true;
        }
        if (room.pilotUnused || !room.boundHandoff()) return false;
        var eligible=committedPlayers(room);
        eligible.removeAll(room.withdrawn);
        String child=CoopBattleIdentity.createId(session.sessionId(),room.authority,service.nextSeq());
        var campaign=CoopPursuitOrders.data();
        if (!CoopPursuitOrders.select(campaign,session.sessionId(),room.id,room.authority,target,
                child,room.binding.leases().get(room.authority),eligible,clock.getAsLong(),"DELEGATED",receipt)) return false;
        room.outgoing=new CoopPursuitOrders.LiveOrder(campaign,target,room.id);
        room.preparedChild=child;
        if (!room.target.equals(target)) hooks.abandonSavedSurvivor(room.encounter);
        record(room, "selectedPursuitTarget", target);
        room.pursuitTarget = target;
        return true;
    }

    private void sendPursuitWait(Room room) {
        long now = clock.getAsLong();
        long remaining = committedPlayers(room).stream().map(room.missingUntil::get).filter(Objects::nonNull)
                .mapToLong(until -> Math.max(0, until - now)).max().orElse(0);
        var wait = fields("PURSUIT_WAIT", room.id);
        wait.put("millis", Long.toString(Math.min(7_200_000L, remaining + PREPARE_MILLIS)));
        send(room.authority, wait);
    }

    private void cancelPursuit(Room room,String reason){
        if (room.pursuitTarget!=null && room.next.isEmpty()) {
            room.pendingCancellation=reason;
            if(room.outgoing.cancel(CoopPursuitOrders.data(),session.sessionId(),reason))room.pendingCancellation=null;
        }
        room.pursuitTarget=null;
        var body=fields("PURSUIT_CANCEL",room.id);
        body.put("reason",reason);
        send(room.authority,body);
    }

    private Set<String> returnedPursuitPlayers(Room parent) {
        if (parent.pilotUnused) return Set.of();
        var players=committedPlayers(parent);
        players.removeAll(parent.withdrawn);
        if(!parent.available.containsAll(players))return Set.of();
        var leases=new LinkedHashMap<String,String>();
        for(String id:players){
            var peer=ready(id);
            if(peer==null||!Objects.equals(peer.peerSessionId(),parent.binding.leases().get(id)))return Set.of();
            leases.put(id,peer.peerSessionId());
        }
        for(var entry:leases.entrySet()){
            String id=entry.getKey(),lease=entry.getValue();
            if(id.equals(parent.authority)||lease.equals(parent.returnAckLeases.get(id)))continue;
            if(!lease.equals(parent.returnedLeases.get(id))||!sendClosedReturn(parent,id,true))return Set.of();
            parent.returnAckLeases.put(id,lease);
        }
        return players;
    }

    private void startPursuit(Room prior) {
        if (prior.pursuitTarget == null) return;
        if (!prior.outgoing.matches(CoopPursuitOrders.data())
                || !CoopPursuitOrders.ready(CoopPursuitOrders.data(),session.sessionId(),prior.id,prior.pursuitTarget,
                prior.preparedChild,prior.authority,Set.of(prior.authority),clock.getAsLong())) {
            cancelPursuit(prior,"追击准备已过期或凭据不符。首轮结算保留，原目标待核。");
            releaseEncounter(prior);
            return;
        }
        if (prior.patrolWithdrew) {
            cancelPursuit(prior, "狮卫已按剧情撤离，本次追击已结束。");
            return;
        }
        if (prior.campaignEnded || !prior.next.isEmpty()) return;
        if (!"WIN".equals(prior.model.outcome())) {
            cancelPursuit(prior, "本轮没有确认胜利，无法发起继承追击。");
            return;
        }
        if (prior.primaryTargetDestroyed && prior.pursuitTarget.equals(prior.target)) {
            cancelPursuit(prior, "追击目标已被击毁。");
            return;
        }
        var players = returnedPursuitPlayers(prior);
        if (!players.contains(prior.authority) || waitingForPatrolDamage(prior)) return;
        if (rooms.size() >= 64) {
            cancelPursuit(prior, "追击协调记录已满，请先返回大地图并保留日志。");
            return;
        }
        openPursuitRound(prior, players);
    }

    private boolean waitingForPatrolDamage(Room prior) {
        if (!prior.preparedPatrol || hooks.patrolRoundApplied(prior.binding)) return false;
        long now = clock.getAsLong();
        if (prior.patrolPursuitUntil == 0)
            prior.patrolPursuitUntil = now + Math.max(PREPARE_MILLIS, hooks.reconnectGraceMillis());
        if (now >= prior.patrolPursuitUntil) {
            cancelPursuit(prior, "舰主未确认上一轮的巡逻队战损，本次追击已取消。");
            releaseEncounter(prior);
        }
        return true;
    }

    private void openPursuitRound(Room prior, Set<String> players) {
        var next = new Room();
        next.id = prior.preparedChild;
        next.personalEncounter=prior.personalEncounter;
        next.previous = prior.id;
        next.incoming = prior.outgoing;
        next.encounter = prior.encounter;
        next.authority = prior.authority;
        next.target = prior.pursuitTarget;
        next.encounterTargets.addAll(prior.encounterTargets);
        next.enemy = prior.enemy;
        next.location = prior.location;
        next.created = next.lastProgress = clock.getAsLong();
        next.invited.addAll(players);
        next.invited.remove(prior.authority);
        for (String player : next.invited) next.decisions.put(player, true);

        record(prior, "preparedPursuitRound", next.id);
        prior.next = next.id;
        rooms.put(next.id, next);
        finishInvites(next, prior);
        CoopLog.info(CoopDelegatedBattleCoordinator.class, "Coop delegated pursuit inherited previous=" + prior.id
                + " next=" + next.id + " players=" + players);
    }

    // A handled control packet can mean "staged pending RETURN_BEGIN".
    // Only an immutable final entry may cause a second, durable delivery to its owner.
    boolean authorizeLossDelivery(CoopMessages.Message message) {
        if (!roomHost() || message.type()!=CoopMessages.Type.ALLY_BATTLE_RESULT
                || !Objects.equals(message.sessionId(), session.sessionId())) return false;
        var result = CoopMessages.parseAllyBattleResult(message);
        String owner = result.outcome().ownerPlayerId();
        Room room = rooms.get(CoopDelegatedControlRoute.lossRound(result.ledgerId(), owner));
        if (room == null || room.binding == null || !room.fault.isEmpty()) return false;
        return relayFinalLoss(message) && message.payloadJson().equals(room.losses.get(owner));
    }

    boolean relayControl(CoopMessages.Message message) {
        if (!roomHost() || !Objects.equals(message.sessionId(), session.sessionId())) return false;
        if (message.type() == CoopMessages.Type.ALLY_BATTLE_RESULT) return relayFinalLoss(message);
        if (!CoopDelegatedControlRoute.handles(message.type())) return false;
        var payload = CoopMessages.payload(message);
        Room room = rooms.get(payload.optionalString("battleId", ""));
        if (room == null || room.binding == null) return false;
        if (!room.fault.isEmpty()) return true;

        String sender = message.senderId();
        var peer = ready(sender);
        if (peer == null) return true;
        if (replayClosedReturnReady(room, message, peer.peerSessionId())) return true;
        if (room.missingUntil.containsKey(sender) || !room.available.contains(sender) || !room.binding.players().contains(sender)
                || !room.binding.usesLease(sender, peer.peerSessionId())) return true;

        if (message.type() == CoopMessages.Type.BATTLE_TRANSITION) {
            if (!applyRelayedTransition(room, message, peer.peerSessionId())) return true;
        } else if (!CoopDelegatedControlRoute.checkTacticalControl(message, payload, room.binding, room.model.phase())) {
            return true;
        }
        forwardControl(room, message, payload);
        return true;
    }

    private boolean relayFinalLoss(CoopMessages.Message message) {
        var result = CoopMessages.parseAllyBattleResult(message);
        String owner = result.outcome().ownerPlayerId();
        Room room = rooms.get(CoopDelegatedControlRoute.lossRound(result.ledgerId(), owner));
        if (room == null || room.binding == null) return false;

        var peer = ready(room.authority);
        if (!room.fault.isEmpty() || !room.authority.equals(message.senderId()) || peer == null
                || !room.available.contains(room.authority) || room.missingUntil.containsKey(room.authority)
                || !room.binding.usesLease(room.authority, peer.peerSessionId())
                || !room.authority.equals(result.pilotPlayerId()) || !room.model.committedParticipantPlayerIds().contains(owner))
            throw new IllegalArgumentException("delegated loss owner/authority/phase");
        String payload = message.payloadJson();
        String previous = room.losses.get(owner);
        if (journal().containsKey(room.id+":earlyLossConflict:"+owner))
            throw new IllegalArgumentException("unresolved pre-return loss conflict");
        if (room.model.phase()==CoopBattleTransition.Phase.ACTIVE && room.replicaIds.containsKey(owner)) {
            // RC8 reports casualties just before RETURN_BEGIN. Hold only the authenticated
            // authority's immutable envelope. No write, forwarding or transfer in ACTIVE.
            if(!peer.peerSessionId().equals(room.beforeLease)){
                room.beforeReturn.clear();room.beforeLease=peer.peerSessionId();
            }
            var prior=room.beforeReturn.putIfAbsent(owner,message);
            if(prior!=null && !payload.equals(prior.payloadJson())){
                record(room,"earlyLossOriginal:"+owner,prior.payloadJson());
                record(room,"earlyLossConflict:"+owner,payload);
                room.beforeReturn.remove(owner);
                CoopLog.warn(getClass(),"Coop early loss conflict round="+room.id+" owner="+owner+" writes=0");
                throw new IllegalArgumentException("conflicting pre-return loss");
            }
            if(prior==null)CoopLog.info(getClass(),"Coop final loss staged round="+room.id+" owner="+owner+" writes=0");
            return true;
        }
        CoopDelegatedControlRoute.checkFinalLoss(room.model.phase(), previous, payload);
        if (previous == null) {
            record(room, "loss:" + owner, payload);
            room.losses.put(owner, payload);
        }
        CoopLog.info(getClass(),"Coop final loss round="+room.id+" owner="+owner+" writes="+(previous==null?1:0)
                +" digest="+coop.handshake.CoopChecksum.sha256Text(payload));
        // A receiver may have missed the first delivery even though the host sealed the contents.
        sendFinalLoss(owner, payload);
        var commit=room.pendingCommit;
        if(commit!=null && room.losses.keySet().containsAll(room.model.committedParticipantPlayerIds())){
            room.pendingCommit=null;
            if(room.pendingLease.equals(peer.peerSessionId()) && applyRelayedTransition(room,commit,room.pendingLease))
                forwardControl(room,commit,CoopMessages.payload(commit));
        }
        return true;
    }

    private boolean sendFinalLoss(String owner, String payload) {
        return service.sendToPeerIfConnected(owner, new CoopMessages.Message(CoopMessages.Type.ALLY_BATTLE_RESULT,
                session.sessionId(), service.nextSeq(), clock.getAsLong(), payload, session.localPlayerId()));
    }

    private boolean replayClosedReturnReady(Room room, CoopMessages.Message message, String lease) {
        if (message.type() != CoopMessages.Type.BATTLE_TRANSITION || room.model.phase() != CoopBattleTransition.Phase.CLOSED
                || !room.model.committedParticipantPlayerIds().contains(message.senderId())) return false;
        var transition = CoopMessages.parseBattleTransition(message);
        if (transition.action() != CoopMessages.BattleTransitionAction.RETURN_READY
                || !transition.transitionId().equals("st1." + room.id) || !sealedReturn(room)) return false;
        if (sendClosedReturn(room, message.senderId(), true)) {
            // Receipt replay remains available after expiry. It must not reopen a past round.
            room.returnAckLeases.put(message.senderId(), lease);
            if (!room.campaignEnded && room.next.isEmpty() && !room.withdrawn.contains(message.senderId()))
                refreshLeases(room, clock.getAsLong());
        }
        return true;
    }

    static boolean originalPreparation(Set<String> replicas,Set<String> current,Set<String> withdrawn,
                                       long until,long now) {
        return (until==0 || now<until) && withdrawn.isEmpty() && replicas.equals(current);
    }
    private boolean preparationValid(Room room,long now) {
        if(!room.model.phase().entryPending())return true;
        // Legacy replica rooms support explicit opt-out. Never shrink a competing
        // or controlled reservation while waiting for the original participants.
        if(!session.remoteControlEnabled() && !room.competing && (room.entryDeadline==0 || now<room.entryDeadline))
            return true;
        if(originalPreparation(room.binding.replicas(),room.model.participantPlayerIds(),room.withdrawn,
                room.entryDeadline,now))return true;
        fail(room,"原入场名单不完整或准备已过期，本次准备已取消");
        return false;
    }

    private boolean applyRelayedTransition(Room room, CoopMessages.Message message, String lease) {
        var transition = CoopMessages.parseBattleTransition(message);
        if (!transition.transitionId().equals("st1." + room.id)) throw new IllegalArgumentException("delegated transition id");
        var action = CoopBattleTransition.Action.valueOf(transition.action().name());
        long now=clock.getAsLong();
        if (action==CoopBattleTransition.Action.COMMIT) {
            if (!room.authority.equals(message.senderId()) || !room.boundHandoff()) return false;
            // Only a renewal can race a previously legal COMMIT. A premature
            // first COMMIT must still fail the normal transition validation.
            if (room.model.waitingForScene().stream().anyMatch(room.retiredLeases::containsKey))return false;
            if (room.model.acceptedActions().containsKey(action))
                return room.model.phase()==CoopBattleTransition.Phase.ACTIVE
                        && (room.incoming==null || room.incoming.at(CoopPursuitOrders.data(),CoopPursuitOrders.ENTERED));
            if(!preparationValid(room,now))return false;
            // A disconnect or a completed handshake can arrive before the health
            // poll. A previous lease's SCENE_READY cannot carry its replacement.
            for(String id:room.model.participantPlayerIds()){
                var live=ready(id);
                if(live==null || !room.available.contains(id) || room.missingUntil.containsKey(id)
                        || !room.binding.usesLease(id,live.peerSessionId()))return false;
            }
            if (!recheckInitial(room)) return false;
            if (!room.missionKind.isEmpty() && !room.missionVersion.equals(
                    hooks.missionVersion(room.missionKind,room.target,room.encounter,room.id,room.authority,false))) {
                fail(room,"原任务、操作人或目标已变更，已取消入场");
                return false;
            }
            var seats=new LinkedHashSet<>(room.model.participantPlayerIds());
            seats.add(room.authority);
            for(var other:rooms.values()){
                if(other==room || room.encounter.equals(other.encounter) || other.binding==null || other.model==null
                        || other.model.phase().terminal() || !other.model.acceptedActions().containsKey(action))continue;
                if(!Collections.disjoint(other.binding.players(),seats)){
                    fail(room,"同一舰队已由另一场正式接管");
                    return false;
                }
            }
            if (hooks.conflictsWithHost(room.target,seats)) {
                fail(room,"参战舰队已转入房主场次");
                return false;
            }
        }
        boolean handover=!room.previous.isEmpty() && action==CoopBattleTransition.Action.COMMIT;
        if (handover) {
            var players=new LinkedHashSet<>(room.model.participantPlayerIds());
            players.add(room.authority);
            if (!room.authority.equals(message.senderId()) || !room.boundHandoff() || !room.available.containsAll(players)
                    || players.stream().anyMatch(room.missingUntil::containsKey)) return false;
            var charged=CoopPursuitOrders.read(CoopPursuitOrders.data(),room.target,room.previous);
            var proof=CoopMessages.payload(message);
            String operation=proof.optionalString("forceId","");
            if (!operation.isEmpty()) {
                var data=CoopPursuitOrders.data();
                if (!CoopPursuitOrders.guestPaid(charged) || !room.previous.equals(proof.optionalString("forceParent",""))
                        || !room.binding.usesLease(room.authority,lease)
                        || !proof.optionalString("forceBinding","").equals(CoopGuestForce.read(data,room.previous).get("bind"))
                        || room.model.phase()!=CoopBattleTransition.Phase.SCENE_READY
                        || !CoopPursuitOrders.guestDispatched(data,session.sessionId(),room.previous,room.target,room.id,
                                room.authority,lease,operation)) return false;
                charged=CoopPursuitOrders.read(data,room.target,room.previous);
            }
            if (CoopPursuitOrders.guestPaid(charged)
                    && (!"CONFIRMED_PAID".equals(charged.get("nativeDispatch"))
                    || !room.binding.usesLease(room.authority,(String)charged.get("version")))) return false;
            if (!CoopPursuitOrders.ready(CoopPursuitOrders.data(),session.sessionId(),room.previous,room.target,
                    room.id,room.authority,players,now)) {
                fail(room,"未能核实追击交接，原目标待核。");
                return false;
            }
        }
        // The pilot reports the same first deployed hull at both return boundaries.
        // An explicit empty string is a zero-deployment observation, not a missing field.
        if ((action==CoopBattleTransition.Action.RETURN_BEGIN || action==CoopBattleTransition.Action.RETURN_COMMIT)
                && room.authority.equals(message.senderId())) {
            var incoming=CoopJson.parseObject(message.payloadJson());
            var begin=room.returnBegin.isEmpty()?Map.of():CoopJson.parseObject(room.returnBegin);
            var value=incoming.get("pilotMember");
            if (incoming.containsKey("pilotMember") && (!(value instanceof String id)
                    || id.length()>512 || !id.isEmpty() && id.isBlank() || id.chars().anyMatch(Character::isISOControl))
                    || begin.containsKey("pilotMember") && !Objects.equals(begin.get("pilotMember"),value)) {
                // Keep the original, allow only its matching retry. No ACK, world effects or pool.
                record(room,"conflictingPilot",coop.handshake.CoopChecksum.sha256Text(message.payloadJson()));
                CoopLog.warn(getClass(),"Coop conflicting deployment evidence round="+room.id+" action="+action+" writes=0");
                return false;
            }
        }
        if(action==CoopBattleTransition.Action.RETURN_BEGIN && !room.returnBegin.isEmpty()
                && !room.model.outcome().equals(transition.reason()))
            throw new IllegalArgumentException("conflicting original outcome");
        if(action==CoopBattleTransition.Action.RETURN_COMMIT && room.model.phase()==CoopBattleTransition.Phase.RETURN_READY){
            if(!room.authority.equals(message.senderId()))throw new IllegalArgumentException("foreign return commit");
            if(room.pendingCommit!=null&&!room.pendingCommit.payloadJson().equals(message.payloadJson()))
                throw new IllegalArgumentException("conflicting return commit");
            if(!room.losses.keySet().containsAll(room.model.committedParticipantPlayerIds())){
                if(room.pendingCommit==null || !room.pendingLease.equals(lease)){
                    room.pendingCommit=message;room.pendingLease=lease;
                    record(room,"returnWaiting","LOSS_PENDING");
                }
                return false; // no CLOSED phase, forwarding or settlement without exact loss receipts
            }
            room.pendingCommit=null;
        }
        if (handover) {
            var seats=new LinkedHashSet<>(room.model.participantPlayerIds());
            seats.add(room.authority);
            // false prevents forwarding to the support seat. Do not publish a
            // child until H reads back the same handover on the original order.
            if (!room.model.commitPursuit(message.senderId(),transition.reason(),now,
                    ()->room.boundHandoff() && CoopPursuitOrders.transfer(CoopPursuitOrders.data(),session.sessionId(),room.previous,room.target,
                            room.id,room.authority,seats,now))) return false;
        } else if (!room.model.apply(action, message.senderId(), transition.reason(), now)) return true;
        room.lastProgress = clock.getAsLong();
        record(room, "phase", room.model.phase().name());
        switch (action) {
            case COMMIT -> commitRound(room);
            case RETURN_BEGIN -> {
                room.returnBegin=message.payloadJson();
                var early=List.copyOf(room.beforeReturn.values());room.beforeReturn.clear();
                if(room.beforeLease.equals(lease))for(var pending:early)relayFinalLoss(pending);
                if(room.streamWaiting){room.streamWaiting=false;record(room,"stream","RETURNING");}
            }
            case RETURN_READY -> {
                room.returnReady.put(message.senderId(), message.payloadJson());
                room.returnedLeases.put(message.senderId(), lease);
            }
            case RETURN_COMMIT -> {
                room.returnCommit=message.payloadJson();
                record(room,"returnWaiting","LOSS_VERIFIED");
            }
            default -> { }
        }
        return room.model.phase() != CoopBattleTransition.Phase.CLOSED || settleRelayedRound(room);
    }

    void cancelCompeting(String winner,Set<String> seats){
        for(var candidate:List.copyOf(rooms.values())){
            if(candidate.id.equals(winner) || candidate.binding!=null || !candidate.previous.isEmpty()
                    || candidate.restored!=null || candidate.campaignEnded || !candidate.fault.isEmpty())continue;
            if(!seats.contains(candidate.authority) && candidate.invited.stream().noneMatch(
                    id->seats.contains(id) && !Boolean.FALSE.equals(candidate.decisions.get(id))))continue;
            try { fail(candidate,"同一舰队已提交其他场次，本次准备已撤销"); }
            catch(RuntimeException | LinkageError failure){
                // A competing notice cannot roll back an already issued native COMMIT.
                if(!candidate.campaignEnded)candidate.pendingRelease=true;
                CoopLog.warn(getClass(),"Competing invitation requires cancellation "+candidate.id,failure);
            }
        }
    }

    private void commitRound(Room room) {
        cancelCompeting(room.id,room.binding.players());
        if (!room.previous.isEmpty()) {
            record(room, "committedParent", room.previous);
            var parent=rooms.get(room.previous);
            if (parent!=null) {
                parent.campaignEnded=true;
                hooks.releaseNativeAllies(parent.binding);
            }
            hooks.abandonSavedSurvivor(room.encounter);
        }
        if (room.restored != null) hooks.commitRestoredTarget(room.restored);
        var players = Set.copyOf(committedPlayers(room));
        for (String player : players) {
            try {
                var roster = hooks.commissionRoster(player);
                if (roster != null && roster.size() <= CoopPursuitDamage.MAX_SHIPS) room.killSourceRosters.put(player, Set.copyOf(roster));
            } catch (RuntimeException | LinkageError unavailable) {
                CoopLog.warn(getClass(), "Coop could not freeze a delegated commission source roster", unavailable);
            }
        }
        if (!room.missionKind.isEmpty()) {
            var data=CoopPursuitOrders.data();
            CoopWorldEvidence.grant(data,session.sessionId(),room.authority,room.binding.leases().get(room.authority),
                    room.encounter,room.id,players,room.target,room.missionVersion,room.permit);
            CoopWorldEvidence.mission(data,room.id,room.missionKind);
            CoopWorldEvidence.attach(data,room.id,wingVersions(room,room.frozenWings));
        }
        if (room.stationBaseline!=null && !room.stationVersion.isEmpty()) {
            var data=CoopPursuitOrders.data();
            CoopWorldEvidence.grant(data,session.sessionId(),room.authority,room.binding.leases().get(room.authority),
                    room.encounter,room.id,players,room.target,room.stationVersion,room.permit);
            CoopWorldEvidence.station(data,room.id,room.stationBaseline.state().wire());
            CoopWorldEvidence.attach(data,room.id,wingVersions(room,room.frozenWings));
        }
        if ((room.previous.isEmpty() || CoopWorldEvidence.known(CoopPursuitOrders.data(),room.previous))
                && room.restored==null
                && room.stationBaseline==null && !room.preparedPatrol && !room.personalEncounter) {
            String version=hooks.worldVersion(room.target,room.encounter);
            if (version!=null && version.isEmpty() && !room.previous.isEmpty()) {
                var pin=hooks.pinned(room.target,room.encounter);
                var parent=CoopWorldEvidence.read(CoopPursuitOrders.data(),room.previous);
                if (pin!=null && room.target.equals(parent.get("target")) && room.authority.equals(parent.get("actor"))
                        && room.encounter.equals(parent.get("encounter")) && pin.version().equals(parent.get("version")))
                    version=pin.version(); // escrow only. The writer still requires a fresh, readable version.
            }
            if (version!=null && !version.isBlank()) CoopWorldEvidence.grant(CoopPursuitOrders.data(),session.sessionId(),
                    room.authority,room.binding.leases().get(room.authority),room.encounter,room.id,players,room.target,version,room.permit);
            if (CoopWorldEvidence.known(CoopPursuitOrders.data(),room.id))
                CoopWorldEvidence.attach(CoopPursuitOrders.data(),room.id,wingVersions(room,room.frozenWings));
        }
        hooks.committed(room.permit, players);
        hooks.roundCommitted(room.binding, room.restored == null ? room.previous : room.restored.round(),
                players, room.frozenWings);
    }

    /** Empty final loss reports close the barrier but prove no deployment.
     * Parse only immutable reports already authenticated against pilot, lease, round and owner. */
    static Map<String,String> witnessedShips(String battle,String pilot,String own,Map<String,String> losses) {
        var evidence=new TreeMap<String,String>();
        if (!own.isBlank() && own.length()<=512) evidence.put(pilot,own);
        for (var row:losses.entrySet()) {
            var msg=new CoopMessages.Message(CoopMessages.Type.ALLY_BATTLE_RESULT,"",1,1,row.getValue(),pilot);
            var report=CoopMessages.parseAllyBattleResult(msg);
            var outcome=report.outcome();
            String id=row.getKey();
            if (pilot.equals(id) || !id.equals(outcome.ownerPlayerId()) || !pilot.equals(report.pilotPlayerId())
                    || !battle.equals(CoopDelegatedControlRoute.lossRound(report.ledgerId(),id)))
                throw new IllegalArgumentException("foreign deployment report");
            String member=!outcome.destroyedMemberIds().isEmpty()?outcome.destroyedMemberIds().get(0)
                    :outcome.survivors().isEmpty()?"":outcome.survivors().get(0).memberId();
            if (!member.isBlank()) evidence.put(id,member);
        }
        return Map.copyOf(evidence);
    }

    private void freezeParticipation(Room room) {
        var terminal=CoopJson.parseObject(room.returnCommit);
        if (!terminal.containsKey("pilotMember") && !CoopJson.parseObject(room.returnBegin).containsKey("pilotMember")) {
            // Old or incomplete return. It can close the world but cannot mint new rewards.
            record(room,"participation","UNVERIFIED");
            return;
        }
        String own=(String)terminal.getOrDefault("pilotMember",CoopJson.parseObject(room.returnBegin).get("pilotMember"));
        var ships=witnessedShips(room.id,room.authority,own,room.losses);
        hooks.participation(room.permit,room.id,ships);
        // Admission is immutable. A non-deployer may still authenticate to finish the return,
        // but cannot simultaneously be advertised as available for a child and withdrawn.
        boolean changed=false;
        for(String id:room.model.committedParticipantPlayerIds()) {
            // Authority remains the authenticated courier even if only the ally deployed.
            // pilotUnused independently denies pursuit and ships is the only payment proof.
            if (id.equals(room.authority) || ships.containsKey(id)) continue;
            changed |= room.withdrawn.add(id);
            changed |= room.available.remove(id);
            room.missingUntil.remove(id);
        }
        if (changed) {
            room.leaseRevision++;
            record(room,"leases",Long.toString(room.leaseRevision));
        }
        room.pilotUnused=!ships.containsKey(room.authority);
        record(room,"participation",coop.compat.CoopNexCommandLedger.json(new TreeMap<>(ships)));
        CoopLog.info(getClass(),"Coop deployment evidence round="+room.id+" effective="+ships.keySet()+" committed="+committedPlayers(room));
    }

    private boolean settleRelayedRound(Room room) {
        if (journal().containsKey(room.id+":heldWingConflict")) {
            record(room,"settlement","WING_RECONCILING");
            CoopWorldEvidence.isolateOverlap(CoopPursuitOrders.data(),room.id);
            return false;
        }
        if (!room.losses.keySet().containsAll(room.model.committedParticipantPlayerIds())) {
            fail(room, "missing final participant loss journal");
            return false;
        }
        var data=CoopPursuitOrders.data();
        if (CoopWorldEvidence.known(data,room.id) && !sealedReturn(room)) return false;
        if (sealedReturn(room)) {
            freezeParticipation(room);
            record(room,"outcome",room.model.outcome());
            if (CoopWorldEvidence.known(data,room.id)) {
                var prior=CoopWorldEvidence.read(data,room.id);
                if (prior.containsKey("awards")) return true;
                CoopWorldEvidence.returned(data,room.id,room.authority,room.model.outcome(),
                        room.binding.leases().get(room.authority),room.losses,room.returnCommit);
                record(room,"settlement","WORLD_PENDING");
                if (CoopWorldEvidence.sameRound(data,CoopWorldEvidence.read(data,room.id))) {
                    CoopWorldEvidence.reserveAwards(data,room.binding,room.pendingKills);
                    CoopWorldEvidence.reserveWings(data,room.id,room.wingCasualties.keySet());
                    return true;
                }
                return false;
            }
        }
        hooks.settled(room.permit);
        record(room, "settlement", "READY");
        finishRoundOutcome(room);
        return true;
    }

    /** Scheduled only by a durably applied result. Never turn historical evidence into a live seat. */
    private void releaseWorldAwards(String terminal) {
        var chain=new LinkedHashSet<String>();
        String id=terminal;
        while (!id.isEmpty() && chain.add(id)) {
            id=CoopWorldEvidence.parentApplied(CoopPursuitOrders.data(),id,terminal);
        }
        var order=new ArrayList<>(chain);
        Collections.reverse(order);
        for (String battle:order) releaseRoundAward(battle);
        var data=CoopPursuitOrders.data();
        var sealed=CoopWorldEvidence.read(data,terminal);
        if (CoopWorldEvidence.DONE.equals(sealed.get("state")) && CoopDelegatedReceipt.has(data,terminal)) {
            var live=rooms.get(terminal);
            if(live!=null && !live.boundHandoff())return;
            CoopPursuitOrders.closeWitnessedTarget(data,(String)sealed.get("session"),terminal,(String)sealed.get("target"));
            if ("DIKTAT".equals(sealed.get("mission")) && !rooms.containsKey(terminal))
                hooks.finishPatrol((String)sealed.get("encounter"));
            campaignResultApplied(terminal);
        }
    }

    private boolean dispatchKills(Binding b,Map<String,CoopBattleEntityId> proof) {
        return CoopWorldEvidence.step(CoopPursuitOrders.data(),b.battleId(),"kills",()->hooks.killTermsReady(b),
                ()->hooks.roundTargetKills(b,proof));
    }
    private void disposition(String battle,String part,Runnable action) {
        CoopWorldEvidence.step(CoopPursuitOrders.data(),battle,part,action);
    }

    private void deliverReturnEffects(Binding b,boolean win) {
        var data=CoopPursuitOrders.data();
        if (CoopWorldEvidence.known(data,b.battleId())
                && "1".equals(CoopWorldEvidence.read(data,b.battleId()).get("splitWriter"))) {
            hooks.returnEffects(b,win).forEach((part,action)->disposition(b.battleId(),part,action));
        } else {
            disposition(b.battleId(),"settlement",()->hooks.roundSettlementReady(b));
            if (win) disposition(b.battleId(),"bounty",()->hooks.roundNativeBountyWin(b));
        }
    }

    private void releaseRoundAward(String battle) {
        var data=CoopPursuitOrders.data();
        if (!CoopWorldEvidence.known(data,battle)) return;
        var row=CoopWorldEvidence.read(data,battle);
        boolean resuming="RELEASING".equals(row.get("awards"));
        if (!CoopWorldEvidence.DONE.equals(row.get("state")) || !CoopWorldEvidence.sameRound(data,row)
                || !("WORLD_PENDING".equals(journal().get(battle+":settlement"))
                    || resuming && "READY".equals(journal().get(battle+":settlement"))
                    && ("1".equals(row.get("splitWriter"))
                        || row.keySet().stream().anyMatch(k->k.startsWith("step/"))))) return;
        if (!resuming && !"RESERVED".equals(row.get("awards"))) return;
        var b=historicalAward(battle,row);
        if (b==null || !hooks.permitMatches(b,resuming)) return;
        CoopBattleResult sealed=null;
        if ("1".equals(row.get("splitWriter"))) {
            sealed=CoopWorldEvidence.sealedResult(data,battle,row);
            if (sealed==null) return;
        }
        var kills=new TreeMap<String,CoopBattleEntityId>();
        ((Map<?,?>)row.get("kills")).forEach((k,v)->kills.put((String)k,CoopBattleEntityId.fromWireKey((String)v)));
        if (!resuming) {
            if (!CoopWorldEvidence.release(data,battle,"RELEASING")) return;
            hooks.settled(b.permit());
            if (!hooks.permitMatches(b,true)) return;
        }
        journal().put(battle+":settlement","READY");
        if (sealed!=null) hooks.witnessedEffects(sealed).forEach((part,action)->disposition(battle,"native/"+part,action));
        var current=rooms.get(battle);
        if (current!=null && current.binding!=null) {
            deliverRoundOutcome(current);
        } else {
            boolean win="WIN".equals(row.get("outcome"));
            if (win && !kills.isEmpty()) dispatchKills(b,kills);
            deliverReturnEffects(b,win);
            if (win && row.get("wingDue") instanceof List<?> wings)
                for (var wing:wings) disposition(battle,"wing/"+wing,()->hooks.roundPursuitWingSettlement(b,(String)wing));
            if (win || "LOSS".equals(row.get("outcome"))) disposition(battle,"milestones",()->hooks.roundMilestonesReady(b,win));
        }
        if (!CoopWorldEvidence.completeSteps(data,battle)) {
            // Reached the end of the callback list. Park ambiguous effects for evidence, do not poll them forever.
            var now=CoopWorldEvidence.read(data,battle);
            if (now.entrySet().stream().noneMatch(e->e.getKey().startsWith("step/") &&
                    ("WAITING_SOURCE".equals(e.getValue()) || "CALLING".equals(e.getValue())))
                    && data.get(CoopWorldEvidence.WAITING) instanceof Map<?,?> waiting)
                waiting.remove(battle,now.get("operation"));
            return;
        }
        if (!CoopWorldEvidence.release(data,battle,"RELEASED"))
            throw new IllegalStateException("委托结算回读冲突，请按原单核对");
    }

    private static Binding historicalAward(String battle,Map<String,Object> row) {
        if (!(row.get("seats") instanceof Map<?,?>)) return null;
        var leases=new TreeMap<String,String>();
        ((Map<?,?>)row.get("seats")).forEach((k,v)->leases.put((String)k,(String)v));
        var b=new Binding(battle,(String)row.get("actor"),leases.keySet(),leases,(String)row.get("target"),
                (String)row.get("enemy"),(String)row.get("location"),(String)row.get("permit"));
        return b.players().equals(new HashSet<>((List<?>)row.get("players")))
                && b.usesLease(b.authority(),(String)row.get("returnLease")) ? b : null;
    }

    private void forwardControl(Room room, CoopMessages.Message message, CoopMessages.Payload payload) {
        var body = fields("FORWARD", room.id);
        body.put("actor", message.senderId());
        body.put("type", message.type().name());
        body.put("payload", message.payloadJson());
        if (CoopDelegatedControlRoute.directed(message.type())) {
            String target = CoopDelegatedControlRoute.directedRecipient(message, payload, room.binding);
            if (room.available.contains(target) && !room.withdrawn.contains(target)) send(target, body);
            return;
        }
        boolean terminal=message.type()==CoopMessages.Type.BATTLE_TRANSITION && sealedReturn(room)
                && room.returnCommit.equals(message.payloadJson());
        for (String player : room.binding.players()) {
            if (player.equals(message.senderId())) continue;
            if (room.withdrawn.contains(player)) {
                // freezeParticipation removes non-deployers from available. Their verified
                // READY still needs COMMIT on that same lease; never renew combat rights.
                if (!terminal || !room.returnReady.containsKey(player)) continue;
                var peer = ready(player);
                if (peer == null || !room.binding.usesLease(player, peer.peerSessionId())
                        || !peer.peerSessionId().equals(room.returnedLeases.get(player))) continue;
            } else if (!room.available.contains(player)) continue;
            send(player, body);
        }
    }

    boolean relayDatagram(String sender, CoopMessages.Datagram datagram) {
        var type = datagram.type();
        if (type != CoopMessages.Type.COMBAT_INPUT && type != CoopMessages.Type.COMBAT_AUTHORITY_FRAME) return false;
        if (!roomHost()) return false;

        boolean consumed = false;
        for (var section : datagram.sections()) {
            if (relayTacticalSection(sender, type, section)) consumed = true;
        }
        return consumed;
    }

    private boolean relayTacticalSection(String sender, CoopMessages.Type type, CoopMessages.DatagramSection section) {
        var input = type == CoopMessages.Type.COMBAT_INPUT ? CoopCombatInputCommand.decodeBody(section.body()) : null;
        String battle = input == null ? CoopDelegatedDatagramRoute.frameBattle(section) : input.battleId();
        Room room = rooms.get(battle);
        if (room == null || room.binding == null) return false;

        // A known delegated round consumes even rejected packets. They must never fall through to a local battle.
        var peer = ready(sender);
        if (!mayRelayTacticalSection(room, sender, peer)) return true;
        Set<String> recipients;
        if (input != null) {
            if (room.model.phase()!=CoopBattleTransition.Phase.ACTIVE || sender.equals(room.authority)
                    || !CoopDelegatedDatagramRoute.ownsInput(input, sender, session.sessionId(), peer.peerSessionId())) return true;
            recipients = Set.of(room.authority);
        } else {
            if (!sender.equals(room.authority)) return true;
            if(room.streamWaiting){room.streamWaiting=false;record(room,"stream","RESUMED");}
            room.lastFrame = clock.getAsLong();
            recipients = CoopDelegatedDatagramRoute.frameRecipients(room.binding, room.available, room.withdrawn, section);
        }
        String packet = CoopDelegatedDatagramRoute.forwardedPacket(session.sessionId(), session.localPlayerId(), type, section);
        for (String recipient : recipients) service.sendDatagramToPeerIfConnected(recipient, packet);
        return true;
    }

    private boolean mayRelayTacticalSection(Room room, String sender, CoopPeerSessionRegistry.PeerSnapshot peer) {
        if (!room.fault.isEmpty() || peer == null) return false;
        if (room.missingUntil.containsKey(sender) || room.missingUntil.containsKey(room.authority)
                || !room.available.contains(sender) || !room.available.contains(room.authority)) return false;
        if (!room.binding.players().contains(sender) || !room.binding.usesLease(sender, peer.peerSessionId())) return false;
        var phase = room.model.phase();
        return phase == CoopBattleTransition.Phase.ACTIVE || phase == CoopBattleTransition.Phase.RETURNING;
    }

    void tick(SectorAPI sector) {
        if (!roomHost() && !service.isConnected()) return;
        long now = clock.getAsLong();
        if (roomHost()) tickRoomHost(now);
        else tickGuest(sector, now);
    }

    private void tickRoomHost(long now) {
        if (now < nextHealth) return;
        // A sleeping host could neither drain nor relay authority frames. Only the frame watchdog
        // gets a fresh observation window. Invitations and per-player grace still use wall time.
        if (nextHealth != 0 && now - (nextHealth - 1000) >= CoopLinkQuality.LOCAL_STALL_FRAME_GAP_MILLIS) {
            hostFrameWatchResumedAt = now;
        }
        nextHealth = now + 1000;
        for (Room room : new ArrayList<>(rooms.values())) tickHostRoom(room, now);
    }

    private void tickGuest(SectorAPI sector, long now) {
        discardOldWaiting();
        repeatWings(now);
        replayDefeats(now);
        if (pursuit != null && now >= pursuit.expiresAt()) {
            pursuit = null;
            reportFault("pursuit configuration timed out; no independent scene was started");
            return;
        }
        retryPursuit(now);
        updateGuestInvitation(sector);
    }

    private void updateGuestInvitation(SectorAPI sector) {
        if(active() && !localClosed)return;
        if(invitation==null)showNextOffer();
        var offer = invitation;
        if (offer == null) return;
        String battle = offer.get("battle");
        if (!"1".equals(offer.get("accepted")) && coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation()) {
            decide(battle, false);
            return;
        }
        if (offer.containsKey("accepted") || offer.containsKey("shown") || sector == null) return;
        var ui = sector.getCampaignUI();
        if (ui == null || ui.isShowingDialog() || ui.getCurrentInteractionDialog()!=null) return;
        if (Global.getSettings() != null && Global.getSettings().getCurrentState() == com.fs.starfarer.api.GameState.COMBAT) return;
        var dialog = new CoopBattleJoinDialog(offer.get("name"), offer.get("enemy"),
                () -> decide(battle, true), () -> decide(battle, false), () -> invitation == offer);
        if(ui.showInteractionDialog(dialog,null))offer.put("shown","1");
    }

    private void tickHostRoom(Room room, long now) {
        if (room.pendingCancellation!=null) {
            if (!room.outgoing.cancel(CoopPursuitOrders.data(),session.sessionId(),room.pendingCancellation))return;
            room.pendingCancellation=null;
            if(room.pendingRelease)releaseEncounter(room);
        }
        if (room.pendingRelease) {
            if(room.model!=null && room.model.phase()==CoopBattleTransition.Phase.CLOSED) campaignResultApplied(room.id);
            else releaseEncounter(room);
            if(room.pendingRelease){
                if(canCancelReplica(room))publishCancellations(room);
                return;
            }
        }
        if (!room.fault.isEmpty()) {
            if (room.authorityExpiredInCombat || terminatedEntry(room)) publishCancellations(room);
            return;
        }
        if (room.binding == null) {
            tickUnconfiguredRoom(room, now);
            return;
        }
        switch (room.model.phase()) {
            case ABORTED -> {
                releaseEncounter(room);
                publishCancellations(room);
                publishLeases(room);
            }
            case CLOSED -> tickClosedRoom(room, now);
            default -> tickLiveRoom(room, now);
        }
    }

    private void tickUnconfiguredRoom(Room room, long now) {
        if (ready(room.authority) == null) {
            fail(room, "initiator disconnected");
            return;
        }
        if(room.queuedAdmission){
            finishInvites(room,null);
            return;
        }
        if (!room.waitingForPatrol) {
            if (now - room.created >= INVITE_MILLIS) fail(room, "invitation timed out without explicit responses");
            return;
        }
        if (now >= room.patrolDeadline) {
            fail(room, "native patrol preparation timed out");
            return;
        }
        finishInvites(room, room.previous.isEmpty() ? null : rooms.get(room.previous));
    }

    private void tickLiveRoom(Room room, long now) {
        // A missing authority must retire through expireAuthority so that every
        // original replica receives its cancellation. COMMIT still checks the deadline.
        if(!room.missingUntil.containsKey(room.authority) && !preparationValid(room,now))return;
        if (!room.previous.isEmpty() && !room.model.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)
                && (!room.boundHandoff() || !CoopPursuitOrders.ready(CoopPursuitOrders.data(),session.sessionId(),room.previous,room.target,
                        room.id,room.authority,Set.of(room.authority),now))) {
            fail(room,"追击准备到期。保留首轮结算，原目标待核。");
            return;
        }
        refreshLeases(room, now);
        publishCancellations(room);
        if (!room.fault.isEmpty()) return;
        if (authorityFramesOverdue(room, now)) {
            // UDP starvation must not free this encounter, replace the pilot or kill the TCP
            // return barrier. Replicas already pause on loss of their authority stream.
            if(!room.streamWaiting){
                room.streamWaiting=true;
                record(room,"stream","WAITING");
                CoopLog.warn(getClass(),"Coop "+FRAME_STREAM_STALLED+"; keeping original return battle="+room.id);
            }
        } else if (room.missingUntil.isEmpty() && room.model.phase() != CoopBattleTransition.Phase.ACTIVE
                && now - room.lastProgress > PREPARE_MILLIS) {
            fail(room, "scene/return barrier timed out");
        }
        publishLeases(room);
    }

    private void tickClosedRoom(Room room,long now) {
        if (!room.committedProof.isEmpty() && !room.campaignEnded && room.next.isEmpty() && sealedReturn(room)) {
            var row=CoopWorldEvidence.read(CoopPursuitOrders.data(),room.id);
            // A repeated PREPARE can restore the version while an earlier commit is waiting.
            // Only the already committed digest may advance on a host tick.
            if (("AWAIT_TARGET_PROOF".equals(row.get("state")) || CoopWorldEvidence.PENDING.equals(row.get("state")))
                    && room.committedProof.equals(row.get("digest"))) {
                if (!receiptVersion(row,room.encounter).isEmpty()) reviewOriginal(room.authority,room.id,room.committedProof);
            } else room.committedProof="";
        }
        publishCancellations(room);
        replayClosedReturns(room,now);
        expireClosedTarget(room,now);
        if(room.campaignEnded||!room.next.isEmpty())return;
        refreshLeases(room,now);
        publishLeases(room);
        startPursuit(room);
    }



    private static long deadline(long now, long grace) {
        if (grace <= 0) return now;
        return now > Long.MAX_VALUE - grace ? Long.MAX_VALUE : now + grace;
    }

    // Take the first observed transport edge, even between two health polls.
    void observeDrop(String sourceSession, String player, String lease, long until) {
        if (!roomHost() || lease == null || lease.isBlank() || player == null
                || !Objects.equals(session.sessionId(), sourceSession)) return;
        for (Room room : rooms.values()) {
            if (room.binding == null || room.campaignEnded || !room.next.isEmpty()
                    || room.withdrawn.contains(player) || !room.binding.usesLease(player, lease)) continue;
            room.missingUntil.merge(player, until, Math::min);
        }
    }

    private void expireClosedTarget(Room room, long now) {
        if (room.campaignEnded || !room.next.isEmpty()) return;
        if (ready(room.authority) == null)
            room.missingUntil.computeIfAbsent(room.authority, k -> deadline(now, hooks.reconnectGraceMillis()));
        Long until = room.missingUntil.get(room.authority);
        if (until != null && now >= until) expireAuthority(room);
    }

    private void releaseEncounter(Room r){
        if(r.campaignEnded||!r.next.isEmpty())return;
        if(r.pendingCancellation!=null){r.pendingRelease=true;return;}
        if (!r.previous.isEmpty() && (r.model==null || !r.model.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT))) {
            r.pendingRelease=true;
            if (!r.incoming.cancel(CoopPursuitOrders.data(),session.sessionId(),"CHILD_NOT_COMMITTED"))return;
            var prior=rooms.get(r.previous);
            if (prior!=null && !prior.campaignEnded) {
                prior.campaignEnded=true;
                hooks.releaseNativeAllies(prior.binding);
            }
        }
        r.pendingRelease=false;
        if(r.binding!=null)hooks.releaseNativeAllies(r.binding);
        hooks.releaseTargets(r.encounter);
        r.campaignEnded=true;
        if (r.preparedPatrol && r.binding != null) r.binding.players().forEach(player -> sendPatrolRelease(r,player));
    }

    private void sendPatrolRelease(Room room, String player) {
        var peer = ready(player);
        if (!room.preparedPatrol || !room.campaignEnded || peer == null || !room.binding.players().contains(player)) return;
        var body = fields("PATROL_RELEASE", room.id);
        body.put("target",room.target);
        body.put("lease",peer.peerSessionId());
        send(player,body);
    }

    CoopStationAuthorityState.State localStationBaseline() { return localStationBaseline; }

    CoopStationAuthorityState.Anchor hostStationBaseline(String battle) {
        var room = rooms.get(battle);
        return room == null ? null : room.stationBaseline;
    }

    String preparedPatrolTarget(String battle) {
        var room = rooms.get(battle);
        return room != null && room.preparedPatrol ? room.target : "";
    }

    boolean acceptsPatrolReturn(CoopBattleResult result, String target) {
        if (!roomHost()) return false;
        var room = rooms.get(result.battleId());
        var peer = ready(result.engagingPlayerId());
        return room != null && room.preparedPatrol && room.target.equals(target) && room.binding != null
                && room.fault.isEmpty() && !room.campaignEnded && room.next.isEmpty() && peer != null
                && room.authority.equals(result.engagingPlayerId()) && room.binding.players().contains(room.authority)
                && Objects.equals(room.binding.leases().get(room.authority), peer.peerSessionId())
                && !room.retiredLeases.getOrDefault(room.authority, Set.of()).contains(peer.peerSessionId())
                && !room.missingUntil.containsKey(room.authority) && room.available.contains(room.authority)
                && sealedReturn(room) && room.model.outcome().equals(result.outcome());
    }

    boolean acceptsStationReturn(CoopBattleResult result, String lease) {
        if (!roomHost()) return false;
        var room = rooms.get(result.battleId());
        var peer = ready(result.engagingPlayerId());
        return room != null && room.stationBaseline != null && room.binding != null
                && room.fault.isEmpty() && !room.campaignEnded && room.next.isEmpty()
                && room.authority.equals(result.engagingPlayerId())
                && peer != null && lease.equals(peer.peerSessionId()) && room.binding.usesLease(room.authority, lease)
                && !room.retiredLeases.getOrDefault(room.authority, Set.of()).contains(lease)
                && !room.missingUntil.containsKey(room.authority) && room.available.contains(room.authority)
                && sealedReturn(room) && room.model.outcome().equals(result.outcome());
    }

    void campaignResultApplied(String battle){
        var room=rooms.get(battle);
        if (room==null || room.model==null || room.model.phase()!=CoopBattleTransition.Phase.CLOSED
                || !room.next.isEmpty() || room.pursuitTarget!=null || !room.fault.isEmpty()) return;
        if (!room.previous.isEmpty()) {
            if(room.campaignEnded || !room.boundHandoff())return;
            room.pendingRelease=true;
            var data=CoopPursuitOrders.data();
            CoopPursuitOrders.settled(data,session.sessionId(),room.target,room.previous,room.id);
            if(!room.incoming.at(data,CoopPursuitOrders.END))return;
        }
        releaseEncounter(room);
    }

    String encounterFor(String battle){
        var room=rooms.get(battle);
        return room==null?"":room.encounter;
    }

    private void publishCancellations(Room room) {
        var committed = room.model.committedParticipantPlayerIds();
        for (String player : room.binding.replicas()) {
            boolean expired = room.authorityExpiredInCombat && committed.contains(player);
            boolean cancelledEntry = canCancelReplica(room);
            if (!expired && !cancelledEntry && (!room.withdrawn.contains(player) || committed.contains(player))) continue;
            var peer = ready(player);
            if (peer == null || peer.peerSessionId().equals(room.cancelledLeases.get(player))) continue;
            if ((expired || cancelledEntry) && !terminalReplayDue(room, player, peer.peerSessionId(), clock.getAsLong())) continue;
            sendSceneCancellation(room, player, peer.peerSessionId(), expired);
        }
    }

    // Background replays have a finite budget. A later host save may solicit
    // one more receipt, but it must not mint an exit or reset the timer loop.
    void retryCancelledEntriesForSave(long now) {
        if (!roomHost()) return;
        var latest = new LinkedHashMap<String,Room>();
        for (var room : rooms.values()) if (room.binding != null) {
            for (String player : room.binding.players()) latest.put(player,room);
        }
        latest.forEach((player,room) -> {
            boolean expired=room.authorityExpiredInCombat && room.campaignEnded && room.returnBegin.isEmpty()
                    && room.model!=null && room.model.committedParticipantPlayerIds().contains(player);
            if ((!expired && !terminatedEntry(room)) || !room.binding.replicas().contains(player)
                    || room.returnReplayAttempts.getOrDefault(player,0) < MAX_TERMINAL_REPLAYS
                    || now < room.nextReturnReplay.getOrDefault(player,0L)) return;
            var peer = ready(player);
            if (peer == null || !peer.peerSessionId().equals(room.returnReplayLeases.get(player))
                    || peer.peerSessionId().equals(room.cancelledLeases.get(player))) return;
            room.nextReturnReplay.put(player, now + TERMINAL_REPLAY_INTERVAL);
            sendSceneCancellation(room, player, peer.peerSessionId(), expired);
        });
    }

    private void sendSceneCancellation(Room room, String player, String lease, boolean expired) {
        var body = fields("CANCEL_SCENE", room.id);
        body.put("targetPlayer", player);
        body.put("lease", lease);
        body.put("authority", room.authority);
        body.put("permit", room.permit);
        body.put("target", room.target);
        body.put("location", room.location);
        body.put("players", CoopCombatEngineReplica.pack(room.binding.players()));
        if (expired) body.put("cause", "AUTHORITY_EXPIRED");
        send(player, body);
    }
    void cancelledSceneReturned(String battle){
        if(local==null || !local.battleId().equals(battle) || session.sessionId()==null
                || session.localPlayerId()==null || session.peerSessionId()==null
                || !local.replicas().contains(session.localPlayerId())) return;
        cancelledReturn=battle;
        var body=fields("WITHDRAW_ACK",battle);
        body.put("lease",session.peerSessionId());send("",body);
    }
    private boolean sealedReturn(Room r){return r.model.phase()==CoopBattleTransition.Phase.CLOSED&&!r.returnBegin.isEmpty()&&!r.returnCommit.isEmpty()&&r.losses.keySet().containsAll(r.model.committedParticipantPlayerIds());}
    private static final int MAX_TERMINAL_REPLAYS=32;
    private static final long TERMINAL_REPLAY_INTERVAL=2000;
    private static boolean terminalReplayDue(Room room, String player, String lease, long now) {
        if (!lease.equals(room.returnReplayLeases.get(player))) {
            room.returnReplayLeases.put(player, lease);
            room.returnReplayAttempts.remove(player);
            room.nextReturnReplay.remove(player);
        }
        int attempts = room.returnReplayAttempts.getOrDefault(player, 0);
        if (attempts >= MAX_TERMINAL_REPLAYS || now < room.nextReturnReplay.getOrDefault(player, 0L)) return false;
        room.returnReplayAttempts.put(player, attempts + 1);
        room.nextReturnReplay.put(player, now + TERMINAL_REPLAY_INTERVAL);
        return true;
    }
    private void replayClosedReturns(Room r,long now){
        if(!sealedReturn(r))return;
        for (String player : r.model.committedParticipantPlayerIds()) {
            var peer = ready(player);
            if (peer != null && !peer.peerSessionId().equals(r.returnAckLeases.get(player))
                    && terminalReplayDue(r, player, peer.peerSessionId(), now)) sendClosedReturn(r, player, false);
        }
    }
    void replayConfirmedReturn(String player){if(!roomHost()||ready(player)==null)return;for(Room r:rooms.values())if(r.binding!=null&&r.model.committedParticipantPlayerIds().contains(player)&&sealedReturn(r)){ sendClosedReturn(r,player,false); sendPatrolRelease(r,player); }}
    private boolean forwardReturn(Room r,String player,String actor,String payload,boolean begin){var body=fields("FORWARD",r.id);body.put("actor",actor);body.put("type",CoopMessages.Type.BATTLE_TRANSITION.name());body.put("payload",payload);if(begin){body.put("terminal","1");body.put("withdrawn",CoopCombatEngineReplica.pack(r.withdrawn));}return send(player,body);}
    private boolean sendClosedReturn(Room r,String player,boolean returned){
        if(!sealedReturn(r))return false;boolean queued=true;
        if(!returned)queued=forwardReturn(r,player,r.authority,r.returnBegin,true);
        String loss=r.losses.get(player);if(loss!=null)queued&=sendFinalLoss(player,loss);
        if(returned){for(var row:r.returnReady.entrySet())if(!row.getKey().equals(player)&&!r.withdrawn.contains(row.getKey()))queued&=forwardReturn(r,player,row.getKey(),row.getValue(),false);queued&=forwardReturn(r,player,r.authority,r.returnCommit,false);}return queued;
    }
    /** Only an authenticated room-host snapshot may renew leases of an existing native scene. */
    private void acceptLeases(CoopMessages.Payload p,String battle){
        if(local==null||localFault||!local.battleId().equals(battle))return;
        long revision=Long.parseLong(required(p,"revision"));if(revision<localLeaseRevision)return;
        Binding next = Binding.read(battle, p, "renewal");
        Set<String> players = next.players();
        var available = Set.copyOf(CoopCombatEngineReplica.unpack(required(p, "available")));
        var withdrawn = Set.copyOf(CoopCombatEngineReplica.unpack(required(p, "withdrawn")));
        if (revision < 0 || !local.sameEncounter(next) || !players.containsAll(available)
                || !players.containsAll(withdrawn) || withdrawn.contains(next.authority())
                || !Collections.disjoint(available, withdrawn) || !withdrawn.containsAll(localWithdrawn)
                || !next.usesLease(session.localPlayerId(), session.peerSessionId())) {
            throw new IllegalArgumentException("renewal changed scene identity/roster");
        }
        if(revision==localLeaseRevision){if(!next.equals(local)||!available.equals(localAvailable)||!withdrawn.equals(localWithdrawn))throw new IllegalArgumentException("conflicting renewal revision");return;}
        Binding prior=local;local=next;localLeaseRevision=revision;localAvailable=available;localWithdrawn=withdrawn;hooks.leasesChanged(prior,next,available,withdrawn);
    }
    private void refreshLeases(Room room, long now) {
        boolean changed = false;
        var leases = new LinkedHashMap<>(room.binding.leases());
        for (String id : room.binding.players()) {
            if (room.withdrawn.contains(id)) continue;
            var peer = ready(id);
            Long deadline = room.missingUntil.get(id);
            boolean expired = deadline != null && now >= deadline;
            String lease = peer == null ? null : peer.peerSessionId();
            boolean renewed = peer != null && !room.binding.usesLease(id, lease);
            boolean proof = room.model.phase() != CoopBattleTransition.Phase.CLOSED || id.equals(room.authority)
                    || !renewed || lease.equals(room.returnAckLeases.get(id)) || lease.equals(room.returnedLeases.get(id));
            if (!expired && peer != null && (deadline == null || renewed) && proof
                    && !room.retiredLeases.getOrDefault(id, Set.of()).contains(lease)) {
                changed |= refreshConnectedPlayer(room, id, leases, peer.peerSessionId(), now);
                continue;
            }
            changed |= room.available.remove(id);
            long until = room.missingUntil.computeIfAbsent(id, k -> deadline(now, hooks.reconnectGraceMillis()));
            var known = session.peerRegistry().find(id).orElse(null);
            if (now < until && known != null) continue;
            if (id.equals(room.authority)) {
                expireAuthority(room);
                return;
            }
            if(room.model.phase().entryPending() && (session.remoteControlEnabled() || room.competing)){
                fail(room,"受邀舰队在入场前超过重连期限，整场准备已取消");
                return;
            }
            room.withdrawn.add(id);
            if (room.model.phase() == CoopBattleTransition.Phase.CLOSED) {
                record(room, "expiredPursuitSeat:" + id, "1");
                var players = committedPlayers(room);
                players.removeAll(room.withdrawn);
                record(room, "restorablePlayers", CoopCombatEngineReplica.pack(new TreeSet<>(players)));
            }
            room.missingUntil.remove(id);
            room.model.withdrawParticipant(id, now);
            room.lastProgress = now;
            changed = true;
        }
        if (!changed) return;
        if (sealedReturn(room) && !room.campaignEnded && room.next.isEmpty() && room.fault.isEmpty()
                && room.available.contains(room.authority) && !room.binding.usesLease(room.authority,leases.get(room.authority))) {
            CoopWorldEvidence.renewSource(CoopPursuitOrders.data(),session.sessionId(),room.binding,
                    leases.get(room.authority),room.returnCommit);
        }
        if (room.model.phase() != CoopBattleTransition.Phase.CLOSED && !room.model.committedParticipantPlayerIds().isEmpty())
            hooks.committed(room.permit, Set.copyOf(committedPlayers(room)));
        room.binding = new Binding(room.id, room.authority, room.binding.players(), leases, room.target, room.enemy,
                room.location, room.permit);
        room.leaseRevision++;
        record(room, "leases", Long.toString(room.leaseRevision));
    }

    private static boolean refreshConnectedPlayer(Room room, String id, Map<String, String> leases,
            String peerLease, long now) {
        boolean rotated = !Objects.equals(leases.get(id), peerLease);
        if (rotated) {
            room.model.requireCurrentScene(id);
            var retired = room.retiredLeases.computeIfAbsent(id, key -> new LinkedHashSet<>());
            retired.add(leases.get(id));
            while (retired.size() > 64) retired.remove(retired.iterator().next());
            leases.put(id, peerLease);
        }
        boolean newlyAvailable = room.available.add(id);
        if (room.missingUntil.remove(id) != null) {
            room.lastProgress = now;
            room.lastFrame = now;
        }
        return rotated || newlyAvailable;
    }

    private void expireAuthority(Room room) {
        if (room.model.phase() == CoopBattleTransition.Phase.CLOSED) {
            if (room.campaignEnded || !room.next.isEmpty()) return;
            if (!room.primaryTargetDestroyed && room.pursuitTarget==null)
                CoopPursuitOrders.isolate(CoopPursuitOrders.data(),session.sessionId(),room.id,room.target,"AUTHORITY_OFFLINE");
            record(room, "pursuitClosed", room.pursuitTarget == null ? "BEFORE_CHOICE" : "AFTER_CHOICE");
            room.closedReturnExpired=room.binding!=null && room.fault.isEmpty()
                    && room.pursuitTarget==null && sealedReturn(room);
            if (room.closedReturnExpired && room.targetDefeatReceived && !room.targetCasualties.isEmpty()) {
                var pin=hooks.pinned(room.target,room.encounter);
                if (pin!=null) room.closedTargetProof=new CoopWorldEvidence.Observation(
                        pin.version(),pin.detail(),pin.structure(),Set.copyOf(pin.members()));
            }
            hooks.abandonSavedSurvivor(room.encounter);
            cancelPursuit(room, "发起玩家的重连等待已结束，本次追击已取消。");
            releaseEncounter(room);
            return;
        }
        room.authorityExpiredInCombat = room.model.phase() == CoopBattleTransition.Phase.ACTIVE
                && room.returnBegin.isEmpty();
        if (room.model.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT))
            CoopPursuitOrders.isolate(CoopPursuitOrders.data(),session.sessionId(),room.id,room.target,"AUTHORITY_EXPIRED_IN_SCENE");
        fail(room, "authority reconnect grace expired; no automatic authority promotion");
        if (room.authorityExpiredInCombat) publishCancellations(room);
    }

    private void publishLeases(Room r){
        if(r.leaseRevision==0)return;
        var body = fields("LEASES", r.id);
        body.put("revision", Long.toString(r.leaseRevision));
        r.binding.writeRoster(body, r.binding.players(), r.binding.leases());
        body.put("available", CoopCombatEngineReplica.pack(r.available));
        body.put("withdrawn", CoopCombatEngineReplica.pack(r.withdrawn));
        r.binding.writeEncounter(body);
        for (String id : r.binding.players()) {
            var peer = ready(id);
            if (!r.withdrawn.contains(id) && peer != null && r.binding.usesLease(id, peer.peerSessionId()))
                send(id, body);
        }
    }
    void decide(String battle, boolean accept) {
        if (invitation == null || !battle.equals(invitation.get("battle")) || invitation.containsKey("accepted")) return;
        if (accept && coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation()) accept = false;
        String choice = accept ? "1" : "0";
        invitation.put("accepted", choice);
        var body = fields("DECISION", battle);
        body.put("accept", choice);
        send("", body);
        if (!accept) clearInvitation(battle);
        else if(invitation!=null && battle.equals(invitation.get("battle")))showNextOffer();
    }
    private void fail(Room r,String reason){if(!r.fault.isEmpty())return;r.fault=reason;releaseEncounter(r);record(r,"fault",reason);var body=fields("FAULT",r.id);body.put("reason",reason);Set<String> ids=r.binding==null?new LinkedHashSet<>(r.invited):r.binding.players();ids=new LinkedHashSet<>(ids);ids.add(r.authority);for(String id:ids)send(id,body);CoopLog.warn(CoopDelegatedBattleCoordinator.class,"Coop delegated battle blocked battle="+r.id+" reason="+reason);}
    void anchor(String description){if(local==null)return;var body=fields("ANCHOR",local.battleId());body.put("anchor",description);send("",body);}
    private long nextWorldQuery;
    private int worldQueryIndex,sourceIndex;
    private long nextSourceCheck;
    // The guest may already have confirmed the world receipt. The host owns the remaining task.
    void resumeMissingSources(long now) {
        if (!roomHost() || now<nextSourceCheck || Global.getSector()==null) return;
        nextSourceCheck=now+3500;
        var data=CoopPursuitOrders.data();
        if (!(data.get(CoopWorldEvidence.WAITING) instanceof Map<?,?> waiting) || waiting.isEmpty()) return;
        var ids=new ArrayList<>(waiting.keySet());
        for (int i=0;i<Math.min(ids.size(),4);i++) {
            if (!(ids.get(Math.floorMod(sourceIndex++,ids.size())) instanceof String battle)) continue;
            try {
                var row=CoopWorldEvidence.read(data,battle);
                if (CoopWorldEvidence.APPLYING.equals(row.get("state")) && row.containsKey("patrolWriter")
                        && Objects.equals(row.get("operation"),waiting.get(battle))) {
                    reviewOriginal((String)row.get("actor"),battle,(String)row.get("digest"));
                    continue;
                }
                if (!CoopWorldEvidence.DONE.equals(row.get("state"))
                        || !Objects.equals(row.get("operation"),waiting.get(battle))) continue;
                if ("1".equals(row.get("splitWriter"))) {
                    if (CoopWorldEvidence.sealedResult(data,battle,row)!=null) releaseWorldAwards(battle);
                } else if ("WAITING_SOURCE".equals(row.get("step/kills")) && "RELEASING".equals(row.get("awards"))) {
                    var binding=historicalAward(battle,row);
                    if (binding!=null && hooks.killTermsReady(binding)) releaseRoundAward(battle);
                }
            } catch (RuntimeException | LinkageError fault) {
                CoopLog.warn(getClass(),"Delegated award source remains unresolved",fault);
            }
        }
    }
    // The exact envelope may be generated just before a journal write fails
    // and the connection is reset. This is a local retry only. It does not
    // restore a binding, accept a command or emit a message on a retired link.
    private record Filing(SectorAPI sector, Map<String,Object> data, String owner, CoopMessages.Message report) {}
    private Filing filing;
    private boolean writingFiling;
    private void writeFiling(Filing item){
        if(writingFiling)throw new IllegalStateException("delegated journal is already being written");
        writingFiling=true;
        try {
            CoopDelegatedReceipt.await(item.data,item.report,item.owner);
            if(filing==item)filing=null;
        } finally {
            writingFiling=false;
        }
    }
    private long nextFiling;
    boolean filingPending(){return filing!=null;}
    void retryFiling(SectorAPI sector,long now,boolean ending) {
        var f=filing;
        if(f==null || writingFiling || sector==null || sector!=f.sector || sector!=Global.getSector() || (!ending && now<nextFiling))return;
        nextFiling=deadline(now,1000);
        try {
            if(sector.getPersistentData()!=f.data)return;
            if(session.handshakeValidated() && (!f.owner.equals(session.localPlayerId())
                    || !f.report.sessionId().equals(session.sessionId())))return;
            writeFiling(f);
            CoopCutTrace.change("LOCAL_REFILE",CoopDelegatedReceipt.id(f.report),()->"seq="+f.report.seq()+" stored=true");
        }catch(RuntimeException | LinkageError failure){
            if(ending)CoopLog.warn(getClass(),"Original return remains pending after disconnect",failure);
            else CoopCutTrace.change("LOCAL_REFILE",CoopDelegatedReceipt.id(f.report),()->"held="+failure.getClass().getSimpleName());
        }
    }
    void rememberReport(CoopMessages.Message m) {
        if (roomHost() || local==null || !local.authority().equals(session.localPlayerId())
                || m.type()!=CoopMessages.Type.BATTLE_RESULT || !session.sessionId().equals(m.sessionId())
                || m.senderId()!=null && !session.localPlayerId().equals(m.senderId())
                || !local.battleId().equals(CoopDelegatedReceipt.id(m))) return;
        var data=CoopPursuitOrders.data();
        String actor=session.localPlayerId();
        if(filing!=null && (filing.sector!=Global.getSector() || filing.data!=data || !actor.equals(filing.owner)
                || !m.sessionId().equals(filing.report.sessionId())
                || !CoopDelegatedReceipt.signature(filing.report).equals(CoopDelegatedReceipt.signature(m))))
            throw new IllegalStateException("原委托战果尚未登记，不允许替换原件");
        var original=filing==null?m:filing.report;
        String id=local.battleId();
        var scene=local;
        var sector=Global.getSector();
        // Hold only the validated envelope before entering a potentially reentrant campaign write.
        if(filing==null && data!=null && sector!=null && original.seq()>0 && original.payloadJson().length()<=120000
                && actor.equals(CoopMessages.payload(original).raw().get("engagingPlayerId")))
            filing=new Filing(sector,data,actor,original);
        if(filing!=null)writeFiling(filing);
        else CoopDelegatedReceipt.await(data,original,actor);
        if(local!=scene || sector==null || sector!=Global.getSector() || sector.getPersistentData()!=data
                || !actor.equals(session.localPlayerId()) || !original.sessionId().equals(session.sessionId()))return;
        String digest=CoopDelegatedReceipt.signature(original);
        CoopCutTrace.change("LOCAL_RECORD",id,()->"seq="+original.seq()+" digest="+digest
                +" lease="+CoopCutTrace.tag(session.peerSessionId())+" size="+original.payloadJson().length());
        if(session.peerSessionId()==null || original.payloadJson().length()>120000)return;
        var first=fields("WORLD_PREPARE",id);
        // Never pair an older journal entry with a regenerated envelope's sequence.
        CoopDelegatedReceipt.attach(data,actor,id,digest,session.sessionId(),first);
        if(!first.containsKey("report")){
            boolean sealed=data.get(CoopDelegatedReceipt.GOT) instanceof Map<?,?> replies
                    && CoopDelegatedReceipt.fact(actor,id,digest).equals(replies.get(id));
            CoopCutTrace.change(sealed?"PREPARE_ALREADY_ACKED":"PREPARE_HELD",id,()->"outbox=false");
            return;
        }
        first.put("lease",session.peerSessionId());
        send("",first);
        CoopCutTrace.change("PREPARE_DISPATCH",id,()->"seq="+first.get("sequence")+" sendReturned=true");
    }
    void queryWorldReceipts(long now) {
        if (roomHost() || now<nextWorldQuery || !service.isConnected() || !session.handshakeValidated()
                || session.peerSessionId()==null || Global.getSector()==null) return;
        nextWorldQuery=now+3500;
        CoopDelegatedReceipt.recoverAcknowledged(CoopPursuitOrders.data(),session.localPlayerId());
        if (!(CoopPursuitOrders.data().get(CoopDelegatedReceipt.WAIT) instanceof Map<?,?> requests)
                || requests.isEmpty()) return;
        var pending=new ArrayList<>(requests.entrySet());
        for (int n=0;n<Math.min(pending.size(),4);n++) {
            var entry=pending.get(Math.floorMod(worldQueryIndex++,pending.size()));
            try {
                String digest=CoopDelegatedReceipt.queryDigest(entry.getKey(),entry.getValue(),session.localPlayerId());
                if(digest.isEmpty())continue;
                String id=(String)entry.getKey();
                var query=fields("WORLD_REVIEW",id);
                query.put("lease",session.peerSessionId());
                query.put("digest",digest);
                CoopDelegatedReceipt.attach(CoopPursuitOrders.data(),session.localPlayerId(),id,digest,session.sessionId(),query);
                send("",query);
                CoopCutTrace.change("REVIEW_DISPATCH",id,()->"attached="+query.containsKey("report")
                        +" seq="+query.getOrDefault("sequence","-")+" digest="+digest+" sendReturned=true");
            } catch(RuntimeException | LinkageError failure) {
                // Preserve the original outbox row and continue this batch.
                CoopLog.warn(getClass(),"Unable to query one delegated receipt, retaining original",failure);
            }
        }
    }
    static boolean openForConflict(Object state){
        return CoopWorldEvidence.PENDING.equals(state) || "AWAIT_TARGET_PROOF".equals(state);
    }
    // Returns true when this result belongs to the durable path. No fall-through to legacy writes.
    boolean admitWorldEvidence(CoopMessages.Message report,boolean commit) {
        String battle=CoopDelegatedReceipt.id(report);
        var data=CoopPursuitOrders.data();
        if (!CoopWorldEvidence.known(data,battle)) return false;
        var r=rooms.get(battle);
        String actor=report.senderId(),digest=CoopDelegatedReceipt.signature(report);
        CoopCutTrace.change("HOST_RECEIVE",battle,()->"actor="+CoopCutTrace.tag(actor)+" commit="+commit
                +" seq="+report.seq()+" digest="+digest+" sameSession="+Objects.equals(session.sessionId(),report.sessionId()));
        if (!Objects.equals(session.sessionId(),report.sessionId())) return true;
        if (CoopDelegatedReceipt.confirmed(data,actor,battle,digest)) {
            reviewOriginal(actor,battle,digest);
            return true;
        }
        var peer=ready(actor);
        if (peer==null || r==null || r.binding==null || !r.authority.equals(actor)
                || !r.binding.usesLease(actor,peer.peerSessionId()) || r.missingUntil.containsKey(actor)
                || !r.fault.isEmpty() || !r.next.isEmpty() || r.pursuitTarget!=null
                || !sealedReturn(r) || !r.available.contains(actor)) {
            CoopCutTrace.change("HOST_HELD",battle,()->"ready="+(peer!=null)+" bound="+(r!=null && r.binding!=null)
                    +" writer="+(r!=null && r.authority.equals(actor))+" lease="+(peer!=null && r!=null && r.binding!=null
                    && r.binding.usesLease(actor,peer.peerSessionId()))+" absent="+(r!=null && r.missingUntil.containsKey(actor))
                    +" fault="+(r!=null && !r.fault.isEmpty())+" next="+(r!=null && !r.next.isEmpty())
                    +" pursuing="+(r!=null && r.pursuitTarget!=null)+" sealed="+(r!=null && r.binding!=null && sealedReturn(r))
                    +" available="+(r!=null && r.available.contains(actor)));
            return true;
        }
        var row=CoopWorldEvidence.read(data,battle);
        if (!r.encounter.equals(row.get("encounter"))) return true;
        if (r.campaignEnded && !CoopDelegatedReceipt.has(data,battle)) {
            CoopLog.info(getClass(),"Coop world return held round="+battle+" reason=closed without receipt");
            return true;
        }
        if (!CoopWorldEvidence.sameRound(data,row)) {
            CoopLog.info(getClass(),"Coop world return held round="+battle+" reason=round state="+row.get("state"));
            return true;
        }
        if ("DIKTAT".equals(row.get("mission")) && !row.containsKey("digest")
                && !validPatrol(row,report)) return true;
        // A live authenticated conflicting original still needs the durable
        // dispute record, even after an earlier result was applied.
        String observed=receiptVersion(row,r.encounter);
        boolean ok=CoopWorldEvidence.witness(data,report,peer.peerSessionId(),observed);
        if (commit && ok) reviewOriginal(actor,battle,digest);
        if (commit && !ok) {
            var wait=CoopWorldEvidence.read(data,battle);
            if ("AWAIT_TARGET_PROOF".equals(wait.get("state")) && digest.equals(wait.get("digest")))
                r.committedProof=digest;
        }
        var result=CoopWorldEvidence.read(data,battle);
        CoopLog.info(getClass(),"Coop world witness round="+battle+" commit="+commit+" admitted="+ok
                +" sealedOutcome="+result.get("outcome")+" submittedOutcome="+CoopWorldEvidence.result(report).outcome()
                +" state="+result.get("state")+" awards="+result.get("awards")+" targets="+CoopWorldEvidence.targets(result).size()
                +" reported="+CoopWorldEvidence.result(report).involvedFleetIds().size()
                +" version="+(!observed.isEmpty() && observed.equals(row.get("version")))
                +" readable="+!observed.isEmpty()+" leaseMatch="+CoopWorldEvidence.currentSource(row,peer.peerSessionId())
                +" permit="+row.get("permit")+" seq="+report.seq());
        return true;
    }

    // An expired player may submit the sealed result only through the authenticated
    // original-report outbox. No lease is installed on the room or passed to control.
    private void reviewExpiredSubmission(Room room, CoopMessages.Message report,String lease,String digest) {
        String actor=report.senderId(), battle=room.id;
        if (!room.campaignEnded || !room.closedReturnExpired || room.binding==null || !sealedReturn(room)
                || !room.authority.equals(actor) || !room.next.isEmpty() || !room.fault.isEmpty()
                || room.pursuitTarget!=null || room.binding.usesLease(actor,lease)
                || room.retiredLeases.getOrDefault(actor,Set.of()).contains(lease)) return;
        var data=CoopPursuitOrders.data();
        var row=CoopWorldEvidence.read(data,battle);
        if (!"RETURNED".equals(row.get("state")) || row.containsKey("digest")
                || !room.encounter.equals(row.get("encounter")) || !CoopWorldEvidence.sameRound(data,row)
                || !CoopWorldEvidence.matchesSource(row,report)
                || CoopDelegatedReceipt.has(data,battle)) return;
        if ("DIKTAT".equals(row.get("mission")) && !validPatrol(row,report)) return;
        var award=historicalAward(battle,row);
        if (award==null || !hooks.permitMatches(award,false)) return;
        String observed=receiptVersion(row,room.encounter);
        CoopWorldEvidence.renewSource(data,session.sessionId(),room.binding,lease,room.returnCommit);
        if (!CoopWorldEvidence.currentSource(CoopWorldEvidence.read(data,battle),lease)) return;
        if (CoopWorldEvidence.witness(data,report,lease,observed))
            reviewOriginal(actor,battle,digest);
    }

    private boolean validPatrol(Map<String,Object> row,CoopMessages.Message report) {
        try {
            return hooks.verifyPatrol(CoopWorldEvidence.result(report),(String)row.get("target"),
                    (String)row.get("encounter"),CoopMessages.payload(report).optionalString("patrolReceiptV1",""));
        } catch(RuntimeException | LinkageError invalid) {return false;}
    }
    private String receiptVersion(Map<String,Object> row,String encounter) {
        return CoopWorldEvidence.checkTargets(row,id->{
            if (id.equals(row.get("target")) && row.get("mission") instanceof String kind)
                return hooks.missionVersion(kind,id,encounter,(String)row.get("battle"),(String)row.get("actor"),false);
            return hooks.worldVersion(id,encounter);
        });
    }

    private void reviewOriginal(String actor,String battle,String digest) {
        try {
            reviewOriginalWrite(actor,battle,digest);
        } catch (CoopWorldEvidence.DeferredWrite unavailable) {
            CoopLog.warn(CoopDelegatedBattleCoordinator.class,"Holding original battle pending durable evidence",unavailable);
        }
    }

    private void reviewOriginalWrite(String actor,String battle,String digest) {
        var data=CoopPursuitOrders.data();
        if (CoopWorldEvidence.known(data,battle)) {
            var pending=CoopWorldEvidence.read(data,battle);
            if (CoopWorldEvidence.APPLYING.equals(pending.get("state"))) {
                var grant=historicalAward(battle,pending);
                if (grant==null || !hooks.permitMatches(grant,false)) return;
                if (!CoopWorldEvidence.finishOriginal(data,battle,actor,digest)) {
                    CoopMessages.Message replay;
                    if(pending.containsKey("patrolWriter")){
                        replay=CoopWorldEvidence.resumePatrol(data,battle,actor,digest,
                                receiptVersion(pending,(String)pending.get("encounter")));
                        if(replay==null||!validPatrol(pending,replay)
                                || !hooks.resumeOriginalPatrol(CoopWorldEvidence.result(replay),(String)pending.get("target")))return;
                    }else{
                        replay=CoopWorldEvidence.resumeEdits(data,battle,actor,digest,
                                id->hooks.worldVersion(id,(String)pending.get("encounter")));
                        if (replay==null) return;
                        if (!CoopWorldEvidence.editsComplete(data,battle)
                                && !hooks.applyWitnessed(CoopWorldEvidence.nativeResult(pending,CoopWorldEvidence.result(replay)))) return;
                    }
                    CoopWorldEvidence.writeFinished(data,replay);
                    CoopWorldEvidence.applied(data,replay);
                }
            }
        }
        if (CoopDelegatedReceipt.has(data,battle)) {
            if (CoopDelegatedReceipt.confirmed(data,actor,battle,digest)) releaseWorldAwards(battle);
            sendWorldReceipt(actor,battle,digest);return;
        }
        if (!CoopWorldEvidence.known(data,battle)) return;
        var row=CoopWorldEvidence.read(data,battle);
        if (!actor.equals(row.get("actor")) || !digest.equals(row.get("digest"))) return;
        String target=(String)row.get("target"),encounter=(String)row.get("encounter");
        if (rooms.values().stream().anyMatch(x->!battle.equals(x.id) && !x.campaignEnded
                && x.fault.isEmpty() && CoopWorldEvidence.targets(row).stream().anyMatch(x.encounterTargets::contains))) return;
        var award=historicalAward(battle,row);
        if (award==null || !hooks.permitMatches(award,false)) return;
        if ("DIKTAT".equals(row.get("mission")) && (!CoopWorldEvidence.PENDING.equals(row.get("state"))
                || !validPatrol(row,new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,(String)row.get("session"),
                Long.parseLong((String)row.get("sequence")),0,(String)row.get("payload"),actor)))) return;
        var live=rooms.get(battle);
        if (live!=null && live.targetDefeatReceived && !live.targetCasualties.isEmpty()
                && !row.containsKey("mission") && !row.containsKey("station") && "WIN".equals(row.get("outcome"))
                && !CoopWorldEvidence.bindDefeat(data,battle,digest,
                        live.closedReturnExpired ? live.closedTargetProof : hooks.pinned(target,encounter),
                        live.targetCasualties,live.primaryTargetDestroyed)) return;
        var original=CoopWorldEvidence.begin(data,battle,actor,digest,
                receiptVersion(row,encounter));
        if (original==null) {
            // WORLD_REVIEW can be the only surviving authenticated commit. PREPARE
            // alone cannot enter this path. Do not recreate authority after expiry.
            if (live!=null && !live.campaignEnded && live.next.isEmpty() && sealedReturn(live)
                    && actor.equals(live.authority) && encounter.equals(live.encounter)
                    && "AWAIT_TARGET_PROOF".equals(CoopWorldEvidence.read(data,battle).get("state")))
                live.committedProof=digest;
            return;
        }
        // Any uncertain partial native write leaves APPLYING isolated. Never guess which side effects ran.
        if (!hooks.applyWitnessed(CoopWorldEvidence.nativeResult(CoopWorldEvidence.read(data,battle),CoopWorldEvidence.result(original)))) return;
        CoopCutTrace.change("HOST_WRITE",battle,()->"applied=true digest="+digest);
        CoopWorldEvidence.writeFinished(data,original);
        CoopWorldEvidence.applied(data,original);
        releaseWorldAwards(battle);
        sendWorldReceipt(actor,battle,digest);
    }

    private void sendWorldReceipt(String actor,String battle,String digest) {
        var peer=ready(actor);
        var data=CoopPursuitOrders.data();
        if (peer==null || !CoopDelegatedReceipt.confirmed(data,actor,battle,digest)) return;
        if (CoopWorldEvidence.known(data,battle)
                && !CoopWorldEvidence.DONE.equals(CoopWorldEvidence.read(data,battle).get("state"))) return;
        CoopCutTrace.change("HOST_SEALED",battle,()->"actor="+CoopCutTrace.tag(actor)+" digest="+digest
                +" lease="+CoopCutTrace.tag(peer.peerSessionId()));
        var body=fields("WORLD_RECEIPT",battle);
        body.put("lease",peer.peerSessionId());
        body.put("digest",digest);
        boolean queued=send(actor,body);
        CoopCutTrace.change("HOST_REPLY",battle,()->"queued="+queued+" digest="+digest);
    }
    static boolean recorded(Map<String,Object> data,String battle) {
        return data!=null && (CoopDelegatedReceipt.has(data,battle)
                || data.get(JOURNAL) instanceof Map<?,?> old && old.containsKey(battle+":phase"));
    }
    boolean campaignResultAllowed(CoopMessages.Message message) {
        if (!roomHost()) return true;
        var payload=CoopMessages.payload(message);
        String battle=payload.requiredString("battleId");
        if (!Objects.equals(message.sessionId(),session.sessionId())
                || !payload.requiredString("engagingPlayerId").equals(message.senderId())) return false;
        var sector=Global.getSector();
        var data=sector==null ? null : sector.getPersistentData();
        if (CoopDelegatedReceipt.has(data,battle)) {
            sendWorldReceipt(message.senderId(),battle,CoopDelegatedReceipt.signature(message));
            return false;
        }
        Room r=rooms.get(battle);
        if (r==null) return !recorded(data,battle);
        if (data==null) return false;
        var peer=ready(message.senderId());
        return r.binding!=null && peer!=null && r.fault.isEmpty() && !r.campaignEnded && r.next.isEmpty()
                && r.authority.equals(message.senderId()) && r.binding.usesLease(r.authority,peer.peerSessionId())
                && !r.missingUntil.containsKey(r.authority) && sealedReturn(r)
                && "READY".equals(journal().get(battle+":settlement"))
                && r.model.outcome().equals(payload.requiredString("outcome"));
    }
    void worldApplied(CoopMessages.Message msg) {
        String battle=CoopDelegatedReceipt.id(msg);
        var room=rooms.get(battle);
        if (room==null || room.binding==null || !room.authority.equals(msg.senderId())
                || !sealedReturn(room) || !room.model.outcome().equals(CoopMessages.payload(msg).requiredString("outcome"))) return;
        CoopDelegatedReceipt.seal(CoopPursuitOrders.data(),msg);
        releaseWorldAwards(battle);
        campaignResultApplied(battle);
        sendWorldReceipt(msg.senderId(),battle,CoopDelegatedReceipt.signature(msg));
    }
    /** UI classification only; authenticated BEGIN/END handling still owns all bookkeeping. */
    boolean replicaBattleNotice(CoopMessages.Message message){
        if(!roomHost()||message.type()!=CoopMessages.Type.BATTLE_BEGIN
                ||!session.sessionId().equals(message.sessionId()))return false;
        var p=CoopMessages.payload(message);String owner=p.requiredString("playerId");
        var peer=ready(owner);if(peer==null||!owner.equals(message.senderId()))return false;
        var targets=Arrays.asList(p.requiredString("npcFleetIds").split(","));
        for(Room r:rooms.values())if(r.binding!=null&&r.fault.isEmpty()
                &&r.model.phase()!=CoopBattleTransition.Phase.CLOSED
                &&r.model.phase()!=CoopBattleTransition.Phase.ABORTED
                &&r.binding.replicas().contains(owner)
                &&Objects.equals(peer.peerSessionId(),r.binding.leases().get(owner))
                &&r.location!=null&&!r.location.isBlank()&&r.location.equals(p.requiredString("locationName"))
                &&targets.stream().anyMatch(id->id.equals(r.target)||r.encounterTargets.contains(id))){
            String id=p.requiredString("battleId");
            if(CoopBattleIdentity.belongsTo(id,message.sessionId(),owner)&&!r.withdrawn.contains(owner))
                r.replicaIds.putIfAbsent(owner,id);
            return true;
        }
        return false;
    }
    CoopMessages.Message presence(CoopMessages.Message message){if(!roomHost()||message.type()!=CoopMessages.Type.BATTLE_BEGIN)return message;
        var notice=CoopMessages.payload(message);Room room=rooms.get(notice.requiredString("battleId"));
        if(room!=null&&room.binding!=null&&room.fault.isEmpty()&&room.authority.equals(message.senderId())
                &&room.authority.equals(notice.requiredString("playerId"))&&ready(room.authority)!=null
                &&Objects.equals(ready(room.authority).peerSessionId(),room.binding.leases().get(room.authority))
                &&room.model.phase()!=CoopBattleTransition.Phase.CLOSED) {
            var announced=Arrays.asList(notice.requiredString("npcFleetIds").split(","));
            if (announced.stream().anyMatch(id->!CoopEncounterTargetHolds.validId(id)
                    || !room.target.equals(id) && (contested(room,id) || room.nativeAllyBaselines.containsKey(id)
                       || !room.preparedNativeAllies.getOrDefault(id,"").isEmpty())))
                return CoopMessages.battleBegin(message.sessionId(),message.seq(),message.sentAtMillis(),room.id,
                    room.authority,notice.requiredString("locationName"),notice.requiredString("enemySummary"),"",
                    CoopMessages.BattleKind.valueOf(notice.requiredString("kind"))).withSenderId(message.senderId());
            for (String id : announced) {
                if (room.encounterTargets.size() < 256) room.encounterTargets.add(id);
                if (room.nativeOpponents.size() < 2) room.nativeOpponents.add(id);
            }
        }
for(Room r:rooms.values())if(r.binding!=null&&r.binding.replicas().contains(message.senderId())&&r.fault.isEmpty()&&r.model.phase()!=CoopBattleTransition.Phase.CLOSED){var p=CoopMessages.payload(message);return CoopMessages.battleBegin(message.sessionId(),message.seq(),message.sentAtMillis(),p.requiredString("battleId"),message.senderId(),p.requiredString("locationName"),p.requiredString("enemySummary"),"",CoopMessages.BattleKind.valueOf(p.requiredString("kind"))).withSenderId(message.senderId());}return message;}
    void retireLocal(){if(local==null)return;if(!localClosed)throw new IllegalStateException("previous delegated return not closed");local=null;localStationBaseline=null;localParent="";restoredParent="";localFault=false;pursuit=null;}
    void localClosed(){localClosed=true;}
    void reportFault(String reason){if(local==null)return;localFault=true;pursuit=null;var body=fields("FAULT",local.battleId());body.put("reason",reason);send("",body);hooks.fault(reason);}
    void clear(){offers.clear();retiredOffers.clear();cancelledReturn="";shownCasualties.clear();if(local!=null)hooks.releasePatrol(local.battleId());rooms.values().forEach(room->{if(room.binding!=null)hooks.releaseNativeAllies(room.binding);});rooms.clear();nextHealth=0;hostFrameWatchResumedAt=0;pendingPatrolMenus.clear();pendingPatrolDamage.clear();pendingDefeats.clear();pendingSurvivors.clear();pendingPartialSurvivors.clear();pendingPursuitPairs.clear();pendingWingLosses.clear();pendingNativeAllyOutcomes.clear();pendingMilestoneLosses.clear();nextDefeatRetry=0;wingRound=wingRoster="";wingConfirmed=false;nextWingReport=0;localEncounterTargets.clear();local=null;localStationBaseline=null;localParent="";restoredParent="";localFault=false;localClosed=false;pursuit=null;invitation=null;waiting="";}
}
