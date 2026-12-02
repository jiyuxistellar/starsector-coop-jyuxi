package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import coop.session.*;
import coop.util.CoopLog;
import java.util.*;
import java.util.function.LongSupplier;

/** Room-host coordination and bounded relay; it never runs a second combat simulation. */
public final class CoopDelegatedBattleCoordinator {
    private static final String JOURNAL = "coop.delegatedBattleJournal.v1";
    // Up to three UTF-8 bytes per UTF-16 code unit, encoded as four Base64 characters, plus a separator.
    private static final int MAX_WING_REPORT = CoopEncounterTargetHolds.MAX_SUPPORTING
            * (4 * CoopEncounterTargetHolds.MAX_FLEET_ID_LENGTH + 1);

    public record Binding(String battleId,String authority,Set<String> players,Map<String,String> leases,
                          String target,String enemy,String location,String permit){
        public Binding {
            players = Set.copyOf(players);
            leases = Map.copyOf(leases);
            if (players.isEmpty() || players.size() > 3 || !players.contains(authority) || !leases.keySet().containsAll(players))
                throw new IllegalArgumentException("delegated battle roster");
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
            var players = new LinkedHashSet<>(CoopCombatEngineReplica.unpack(required(payload, "players")));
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
        boolean busy();
        String authorize(String target,String producer,Set<String> players,String battle);
        void solo(String target,String player,long request);
        default boolean requiresPatrolOrder(String target) { return false; }
        default boolean requestedSoloPatrol(String target, long request) { return false; }
        void activate(Binding binding);
        void control(CoopMessages.Message message);
        void settled(String permit);
        void fault(String reason);
        default void fault(String battle,String reason){fault(reason);}
        default void leasesChanged(Binding previous,Binding current,Set<String> available,Set<String> withdrawn){}
        default void notice(String reason){}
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
        default void roundTargetKills(Binding binding, Map<String, CoopBattleEntityId> evidence) {}
        default void roundSettlementReady(Binding binding) {}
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
        boolean authorityExpiredInCombat;
        long patrolDeadline;
        long patrolPursuitUntil;
        boolean preparedPatrol;
        boolean patrolWithdrew;
        CoopEncounterTargetHolds.PursuitOption restored;
        CoopStationAuthorityState.Anchor stationBaseline;
        long request,created,lastProgress,lastFrame,postBattleMissingUntil;
        boolean campaignEnded,targetDefeatReceived,primaryTargetDestroyed;
        String pursuitTarget; // Only the confirmed target for this parent round.
        final Set<String> encounterTargets=new LinkedHashSet<>();
        final Set<String> nativeOpponents = new LinkedHashSet<>();
        final Map<String, String> preparedNativeAllies = new LinkedHashMap<>();
        final Map<String, String> nativeAllyBaselines = new LinkedHashMap<>();
        final Map<String, CoopNativeAllyLoss.Outcome> nativeAllyOutcomes = new LinkedHashMap<>();
        final Set<String> nativeAllySettled = new LinkedHashSet<>();
        Set<String> unchangedSurvivor=Set.of(), targetCasualties=Set.of();
        CoopPursuitDamage partialSurvivor;
        Set<String> frozenWings = Set.of();
        CoopPursuitPair pursuitPair;
        final Map<String, Set<String>> wingCasualties = new LinkedHashMap<>();
        long survivorDeadline;
        final Map<String, Set<String>> killSourceRosters = new LinkedHashMap<>();
        Map<String, CoopBattleEntityId> pendingKills = Map.of();
        final Set<String> invited=new LinkedHashSet<>();final Map<String,Boolean> decisions=new LinkedHashMap<>();
        final Map<String,String> cancelledLeases=new LinkedHashMap<>();String returnBegin="",returnCommit="";final Map<String,String> returnReady=new LinkedHashMap<>(),returnedLeases=new LinkedHashMap<>(),returnAckLeases=new LinkedHashMap<>();final Map<String,Long> nextReturnReplay=new LinkedHashMap<>();final Map<String,String> returnReplayLeases=new LinkedHashMap<>();final Map<String,Integer> returnReplayAttempts=new LinkedHashMap<>();
        long leaseRevision;final Set<String> available=new LinkedHashSet<>(),withdrawn=new LinkedHashSet<>();final Map<String,Long> missingUntil=new LinkedHashMap<>();final Map<String,Set<String>> retiredLeases=new LinkedHashMap<>();Binding binding;CoopBattleTransition model;final Map<String,String> losses=new HashMap<>();
    }
    private final Map<String,Room> rooms=new LinkedHashMap<>();
    private Binding local;private boolean localFault, localClosed;
    private CoopStationAuthorityState.State localStationBaseline;
    private long localLeaseRevision;private Set<String> localAvailable=Set.of(),localWithdrawn=Set.of();
    boolean localReady(){return active()&&localAvailable.contains(local.authority())&&localAvailable.contains(session.localPlayerId())&&!localWithdrawn.contains(session.localPlayerId())&&Objects.equals(local.leases().get(session.localPlayerId()),session.peerSessionId());}
    private Map<String,String> invitation;private String waiting="";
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
    private record WingLoss(String battle, String target) {}
    private final Map<WingLoss, Set<String>> pendingWingLosses = new LinkedHashMap<>();
    private final Map<WingLoss, String> pendingNativeAllyOutcomes = new LinkedHashMap<>();
    private final Map<String,String> pendingPursuitPairs = new LinkedHashMap<>();
    private final Map<String,String> pendingPartialSurvivors=new LinkedHashMap<>();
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
        if(!fleetLost&&(memberIds.isEmpty()||memberIds.size()>512))return;
        if(!pendingDefeats.containsKey(battle)&&pendingDefeats.size()>=64)return;
        Set<String> members = memberIds.size()>512 ? Set.of() : Set.copyOf(memberIds);
        var report=new TargetCasualties(target, fleetLost, members, packKillClaims(members, evidence));
        if(pendingDefeats.putIfAbsent(battle,report)==null)sendDefeat(battle,report);
    }
    private void sendDefeat(String battle,TargetCasualties report){
        var message=fields(report.fleetLost()?"ROUND_DEFEAT":"ROUND_CASUALTIES",battle);
        message.put("target",report.target());
        message.put("lease",session.peerSessionId());
        if(!report.memberIds().isEmpty()){
            String encoded=CoopCombatEngineReplica.pack(report.memberIds());
            if(encoded.length()<=64_000) {
                message.put("casualties",encoded);
                if (!report.killClaims().isEmpty() && encoded.length() + report.killClaims().length() <= 64_000)
                    message.put("killClaims", report.killClaims());
            }
            else if(!report.fleetLost())return;
        }
        send("",message);
    }
    private void replayDefeats(long now){
        if(now<nextDefeatRetry||session.peerSessionId()==null||pendingDefeats.isEmpty()&&pendingSurvivors.isEmpty()&&pendingPartialSurvivors.isEmpty()&&pendingPursuitPairs.isEmpty()&&pendingWingLosses.isEmpty()&&pendingNativeAllyOutcomes.isEmpty()&&pendingPatrolDamage.isEmpty()&&pendingPatrolMenus.isEmpty())return;
        nextDefeatRetry=now+1000;
        pendingPatrolDamage.forEach(this::sendPatrolDamage);
        pendingPatrolMenus.forEach(this::sendPatrolMenu);
        pendingDefeats.forEach(this::sendDefeat);
        pendingSurvivors.forEach(this::sendSurvivor);
        pendingPartialSurvivors.forEach(this::sendPartialSurvivor);
        pendingPursuitPairs.forEach(this::sendPursuitPair);
        pendingWingLosses.forEach(this::sendWingLoss);
        pendingNativeAllyOutcomes.forEach(this::sendNativeAllyOutcome);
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
        var key = new WingLoss(battle, ally);
        String encoded = outcome.wire();
        String prior = pendingNativeAllyOutcomes.putIfAbsent(key, encoded);
        if (prior == null) sendNativeAllyOutcome(key, encoded);
        return prior == null || prior.equals(encoded);
    }

    private void sendNativeAllyOutcome(WingLoss key, String encoded) {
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

    void reportNativeWings(String battle, Set<String> wings) {
        if (!authority() || !local.battleId().equals(battle) || wings.isEmpty()
                || wings.size() > CoopEncounterTargetHolds.MAX_SUPPORTING || wings.contains(local.target())
                || wings.stream().anyMatch(id -> !CoopEncounterTargetHolds.validId(id))) return;
        var report = fields("NATIVE_PURSUIT_WING", battle);
        report.put("lease", session.peerSessionId());
        report.put("wings", CoopCombatStringListCodec.pack(new TreeSet<>(wings)));
        send("", report);
    }

    void reportWingCasualties(String battle, String target, Set<String> members) {
        if (!authority() || !local.battleId().equals(battle) || target.equals(local.target())
                || members.isEmpty() || members.size() > 256
                || pendingWingLosses.size() >= CoopEncounterTargetHolds.MAX_SUPPORTING) return;
        var loss = new WingLoss(battle, target);
        var proof = Set.copyOf(members);
        if (pendingWingLosses.putIfAbsent(loss, proof) == null) sendWingLoss(loss, proof);
    }

    private void sendWingLoss(WingLoss loss, Set<String> members) {
        if (!service.isConnected() || session.peerSessionId() == null) return;
        String roster = CoopCombatStringListCodec.pack(new TreeSet<>(members));
        if (roster.length() > 60_000) return;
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
        if(!authority()||!local.battleId().equals(battle)||roster.isEmpty()||roster.size()>256
                ||pendingSurvivors.size()>=64)return;
        if(pendingSurvivors.putIfAbsent(battle,Set.copyOf(roster))==null)sendSurvivor(battle,roster);
    }

    private void sendSurvivor(String battle,Set<String> roster){
        if(!service.isConnected()||session.peerSessionId()==null)return;
        var report=fields("UNCHANGED_SURVIVOR",battle);
        report.put("lease",session.peerSessionId());
        report.put("roster",CoopCombatEngineReplica.pack(new TreeSet<>(roster)));
        send("",report);
    }
    private record PursuitRequest(String parent, String target, long expiresAt, long retryAt,
                                  boolean awaitingConfiguration) {
        PursuitRequest afterSend(long now) {
            return new PursuitRequest(parent, target, expiresAt, now + 1000L, false);
        }

        PursuitRequest awaitingConfigurationUntil(long deadline) {
            return new PursuitRequest(parent, target, deadline, retryAt, true);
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
    boolean pursuitPending(){return pursuit!=null;}
    boolean requestPursuit(){return authority()&&requestPursuit(local.target());}
    boolean requestPursuit(String target){return requestPursuit(target,()->{});}
    boolean requestPursuit(String target,Runnable beforeSend){
        if(!authority() || !knownEncounterTarget(target,local.target(),localEncounterTargets))return false;
        if(pursuit==null){
            String parent=local.battleId();
            beforeSend.run();
            if(!authority()||!parent.equals(local.battleId()))return false;
            long now=clock.getAsLong();
            pursuit=new PursuitRequest(parent,target,now+PREPARE_MILLIS,now,false);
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
        request.put("target",pending.target());send("",request);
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
        Set<String> others=new LinkedHashSet<>();for(var p:session.peerRegistry().snapshot())if(!p.playerId().equals(initiator)&&ready(p.playerId())!=null&&!engaged(p.playerId()))others.add(p.playerId());
        if(others.isEmpty() && !hooks.requiresPatrolOrder(target))return false;
        return beginOffer(target,initiator,request,enemy,location,others,null);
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
        return beginOffer(option.target(),initiator,request,Objects.toString(option.label(),"原目标舰队"),location,others,option);
    }
    private boolean beginOffer(String target,String initiator,long request,String enemy,String location,Set<String> others,
                               CoopEncounterTargetHolds.PursuitOption restored){
        if(engaged(initiator)||rooms.size()>=64)throw new IllegalStateException("delegated battle coordinator busy/full");
        Room r=new Room();r.id=CoopBattleIdentity.createId(session.sessionId(),initiator,service.nextSeq());r.encounter=restored==null?r.id:restored.encounter();r.authority=initiator;r.target=target;r.encounterTargets.add(target);r.request=request;r.enemy=enemy;r.location=location;r.created=r.lastProgress=clock.getAsLong();r.invited.addAll(others);r.restored=restored;rooms.put(r.id,r);record(r,"phase","INVITING");
        var pending=fields("PENDING",r.id);pending.put("target",target);send(initiator,pending);
        for(String id:others){var invite=fields("INVITE",r.id);invite.put("authority",initiator);invite.put("name",session.peerRegistry().find(initiator).orElseThrow().name());invite.put("target",target);invite.put("enemy",enemy);invite.put("location",location);send(id,invite);}
        if(others.isEmpty())finishInvites(r,null);
        return true;
    }
    boolean engaged(String id){return rooms.values().stream().anyMatch(r->r.fault.isEmpty()&&(r.model==null||r.model.phase()!=CoopBattleTransition.Phase.CLOSED&&r.model.phase()!=CoopBattleTransition.Phase.ABORTED)&&(r.authority.equals(id)||r.binding!=null&&r.binding.players().contains(id)||r.invited.contains(id)&&!Boolean.FALSE.equals(r.decisions.get(id))));}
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

    private void receiveGuestCommand(String sender, String action, String battle, CoopMessages.Payload payload) {
        var peer = ready(sender);
        if (peer == null) return;
        switch (action) {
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
                if (room != null) receiveRoundCommand(room, sender, peer.peerSessionId(), action, payload);
            }
        }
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
                        : room.withdrawn.contains(sender);
                String lease = required(payload, "lease");
                if (expected && lease.equals(currentLease)) {
                    room.cancelledLeases.put(sender, lease);
                    hooks.cancelledPeer(room.id, sender);
                }
            }
            case "PURSUIT" -> receivePursuitRequest(room, sender, payload);
            case "DECISION" -> recordInvitationDecision(room, sender, payload);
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

    private void recordInvitationDecision(Room room, String sender, CoopMessages.Payload payload) {
        if (!room.fault.isEmpty() || room.binding != null || !room.invited.contains(sender)) return;
        boolean accepted = required(payload, "accept").equals("1");
        Boolean prior = room.decisions.putIfAbsent(sender, accepted);
        if (prior != null && prior != accepted) throw new IllegalArgumentException("delegated consent sealed");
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
            case "FORWARD" -> receiveForwardedControl(message, battle, payload);
            case "CONFIG" -> acceptConfiguration(battle, payload);
            case "LEASES" -> acceptLeases(payload, battle);
            case "INVITE" -> receiveInvitation(battle, payload);
            case "PENDING" -> {
                if (!hooks.busy()) waiting = battle;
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
            case "NATIVE_ALLY_PREPARED" -> receiveNativeAllyBaseline(battle, payload);
            case "UNCHANGED_SURVIVOR_ACK" -> pendingSurvivors.remove(battle);
            case "PATROL_VICTORY_MENU_ACK" -> pendingPatrolMenus.remove(battle, required(payload, "menu"));
            case "PATROL_DAMAGE_ACK" -> pendingPatrolDamage.remove(battle);
            case "PARTIAL_SURVIVOR_ACK" -> pendingPartialSurvivors.remove(battle);
            case "PURSUIT_PAIR_ACK" -> pendingPursuitPairs.remove(battle);
            case "PURSUIT_WING_CASUALTIES_ACK" -> pendingWingLosses.remove(new WingLoss(battle, required(payload, "wing")));
            case "NATIVE_ALLY_OUTCOME_ACK" -> pendingNativeAllyOutcomes.remove(new WingLoss(battle, required(payload, "ally")));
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
        if (invitationMatches(battle)) return;
        if (coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation() || hooks.busy()
                || invitation != null || active() && !localClosed) {
            var decline = fields("DECISION", battle);
            decline.put("accept", "0");
            send("", decline);
            return;
        }
        var offer = fields("INVITE", battle);
        offer.put("name", payload.optionalString("name", required(payload, "authority")));
        for (String key : List.of("authority", "target", "enemy", "location")) offer.put(key, required(payload, key));
        invitation = offer;
    }

    private boolean invitationMatches(String battle) {
        return invitation != null && battle.equals(invitation.get("battle"));
    }

    private void clearInvitation(String battle) {
        if (invitationMatches(battle)) invitation = null;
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
        if (matched) hooks.fault(battle, required(payload, "reason"));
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
        if (battle.equals(waiting)) return;
        if (invitation == null || !battle.equals(invitation.get("battle")) || !"1".equals(invitation.get("accepted")))
            throw new IllegalArgumentException("unsolicited delegated scene");
    }

    private void requireLocalRoster(Binding next, String previous, String patrol, CoopMessages.Payload payload) {
        var players = next.players();
        String player = session.localPlayerId();
        if (players.size() == 1 && previous.isEmpty()) {
            boolean requested = next.authority().equals(player) && !patrol.isEmpty()
                    && hooks.requestedSoloPatrol(next.target(), Long.parseLong(payload.optionalString("patrolRequest", "-1")));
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
        localLeaseRevision = 0;
        localAvailable = local.players();
        localWithdrawn = Set.of();
        localEncounterTargets.clear();
        localEncounterTargets.add(local.target());
        localFault = false;
        localClosed = false;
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
        if(!room.fault.isEmpty()||rooms.values().stream().anyMatch(
                related->related.encounter.equals(room.encounter)&&related.campaignEnded)){
            acknowledgeDefeat(room,sender);
            return;
        }
        var phase=room.model.phase();
        boolean returned=sealedReturn(room);
        if(!phase.committedOpen()&&!returned)return;
        if(!returned&&!peer.peerSessionId().equals(room.binding.leases().get(sender)))return;
        if(!room.targetDefeatReceived){
            String encoded=message.optionalString("casualties","");
            if(encoded.length()>64_000)throw new IllegalArgumentException("round casualty data size");
            var members=CoopCombatEngineReplica.unpack(encoded);
            var unique=Set.copyOf(members);
            if(!fleetLost&&unique.isEmpty()||unique.size()>512||unique.size()!=members.size()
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
            hooks.abandonSavedSurvivor(room.encounter);
        }
        if(returned) finishRoundOutcome(room);
        acknowledgeDefeat(room,sender);
    }

    private void finishRoundOutcome(Room room) {
        var evidence = room.pendingKills;
        room.pendingKills = Map.of();
        if ("WIN".equals(room.model.outcome()) && !evidence.isEmpty()) {
            hooks.roundTargetKills(room.binding, evidence);
        }
        hooks.roundSettlementReady(room.binding);
        if ("WIN".equals(room.model.outcome())) hooks.roundNativeBountyWin(room.binding);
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
            room.wingCasualties.keySet().forEach(wing -> hooks.roundPursuitWingSettlement(room.binding, wing));
        if (sealedReturn(room)) room.nativeAllyOutcomes.keySet().forEach(ally -> settleNativeAlly(room, ally));
        persistSurvivor(room);
    }

    private void prepareNativeAlly(Room room, String sender, CoopMessages.Payload message) {
        if (!originalAuthority(room, sender, message) || room.campaignEnded || !room.fault.isEmpty()
                || !room.nativeOpponents.isEmpty()) return;
        var phase = room.model.phase();
        if (phase != CoopBattleTransition.Phase.STARTING && phase != CoopBattleTransition.Phase.SCENE_READY) return;
        String ally = required(message, "ally");
        if (!CoopEncounterTargetHolds.validId(ally) || room.target.equals(ally) || room.encounterTargets.contains(ally)) return;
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
                || !room.nativeOpponents.contains(room.target)
                || room.nativeAllyBaselines.size() >= CoopEncounterTargetHolds.MAX_SUPPORTING) return;
        if (hooks.holdNativeAlly(room.binding, ally, baseline)) room.nativeAllyBaselines.put(ally, baseline);
    }

    private void acceptNativeAllyOutcome(Room room, String sender, CoopMessages.Payload message) {
        if (!originalAuthority(room, sender, message)) return;
        String ally = required(message, "ally");
        if (!room.nativeAllyBaselines.containsKey(ally) || room.nativeAllySettled.contains(ally)
                || room.campaignEnded || !room.fault.isEmpty()) {
            acknowledgeNativeAlly(room, ally);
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
        if(packed.length()>65_536)return;
        var members=CoopCombatEngineReplica.unpack(packed);
        var roster=Set.copyOf(members);
        if(roster.isEmpty()||roster.size()>256||roster.size()!=members.size()
                ||roster.stream().anyMatch(id->id.isBlank()||id.length()>256))return;
        if(!room.unchangedSurvivor.isEmpty()&&!room.unchangedSurvivor.equals(roster))return;
        room.unchangedSurvivor=roster;
        persistSurvivor(room);
        send(sender,fields("UNCHANGED_SURVIVOR_ACK",room.id));
    }

    private void acceptNativeWing(Room room, String sender, CoopMessages.Payload message) {
        if (!originalAuthority(room, sender, message) || !room.fault.isEmpty() || room.campaignEnded
                || !room.frozenWings.isEmpty()) return;
        var phase = room.model.phase();
        if (phase != CoopBattleTransition.Phase.STARTING && phase != CoopBattleTransition.Phase.SCENE_READY
                && phase != CoopBattleTransition.Phase.ACTIVE) return;
        String packed = required(message, "wings");
        if (packed.length() > MAX_WING_REPORT) return;
        var decoded = CoopCombatStringListCodec.unpack(packed);
        var wings = Set.copyOf(decoded);
        if (wings.isEmpty() || wings.size() > CoopEncounterTargetHolds.MAX_SUPPORTING || wings.size() != decoded.size()
                || wings.contains(room.target) || wings.stream().anyMatch(id -> !CoopEncounterTargetHolds.validId(id))
                || !hooks.holdPursuitWings(room.binding, room.encounter, wings)) return;
        if (phase == CoopBattleTransition.Phase.ACTIVE && !hooks.attachActivePursuitWings(room.binding, wings)) return;
        room.frozenWings = wings;
        room.encounterTargets.addAll(wings);
    }

    private void acceptWingCasualties(Room room, String sender, CoopMessages.Payload message) {
        if (!originalAuthority(room, sender, message)) return;
        String wing = required(message, "wing");
        if (!room.frozenWings.contains(wing)) return;
        if (room.fault.isEmpty() && !room.campaignEnded
                && (room.model.phase().committedOpen() || sealedReturn(room))) {
            String packed = required(message, "losses");
            if (packed.length() > 60_000) return;
            var decoded = CoopCombatStringListCodec.unpack(packed);
            var members = Set.copyOf(decoded);
            if (members.isEmpty() || members.size() > 256 || members.size() != decoded.size()
                    || members.stream().anyMatch(id -> !CoopPursuitDamage.validId(id))) return;
            var prior = room.wingCasualties.get(wing);
            if (prior != null && !prior.equals(members)) return;
            if (prior == null) {
                hooks.roundPursuitWingCasualties(room.binding, wing, members);
                room.wingCasualties.put(wing, members);
                hooks.abandonSavedSurvivor(room.encounter);
            }
            if (sealedReturn(room)) finishRoundOutcome(room);
        }
        var ack = fields("PURSUIT_WING_CASUALTIES_ACK", room.id);
        ack.put("wing", wing);
        send(sender, ack);
    }

    private void acceptPursuitPair(Room room, String sender, CoopMessages.Payload message) {
        if (!originalAuthority(room, sender, message)) return;
        if (!room.fault.isEmpty() || room.campaignEnded || room.primaryTargetDestroyed || !mayKeepSavedSurvivor(room)) {
            send(sender, fields("PURSUIT_PAIR_ACK", room.id));
            return;
        }
        if (!room.model.phase().committedOpen() && !sealedReturn(room)) return;
        var pair = CoopPursuitPair.parse(required(message, "pair"));
        var ids = pair.wings().stream().map(CoopEncounterTargetHolds.PursuitWing::target)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (ids.isEmpty() && (room.partialSurvivor != null || !room.unchangedSurvivor.isEmpty()
                || !room.nativeOpponents.equals(Set.of(room.target)) || pair.allies().containsKey(room.target))) return;
        if (!room.frozenWings.equals(ids)) {
            if (room.frozenWings.isEmpty()) send(sender, fields("PURSUIT_PAIR_ACK", room.id));
            return;
        }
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
        if (room.campaignEnded || room.patrolWithdrew || room.primaryTargetDestroyed || !mayKeepSavedSurvivor(room) || !pair && !partial && !unchanged
                || !"WIN".equals(room.model.outcome()) || !sealedReturn(room) || grace <= 0) return;
        long now=clock.getAsLong();
        long currentDeadline=room.postBattleMissingUntil==0
                ?room.missingUntil.getOrDefault(room.authority,0L):room.postBattleMissingUntil;
        if(room.survivorDeadline==0)room.survivorDeadline=now+grace;
        if(currentDeadline!=0)room.survivorDeadline=Math.min(room.survivorDeadline,currentDeadline);
        if(now>=room.survivorDeadline)return;
        var players=committedPlayers(room);players.removeAll(room.withdrawn);
        record(room,"restorablePlayers",CoopCombatEngineReplica.pack(new TreeSet<>(players)));
        if (pair) {
            if (hooks.recoverablePair(room.binding, room.encounter, room.pursuitPair, room.survivorDeadline))
                send(room.authority, fields("PURSUIT_PAIR_ACK", room.id));
        } else if (partial) {
            if (hooks.recoverablePartialSurvivor(room.binding, room.encounter, room.partialSurvivor,
                    room.survivorDeadline)) send(room.authority, fields("PARTIAL_SURVIVOR_ACK", room.id));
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
        if (evidence.isEmpty() || evidence.size() > 512 || !casualties.containsAll(evidence.keySet())) return "";
        var fields = new ArrayList<String>(evidence.size() * 2);
        for (var entry : new TreeMap<>(evidence).entrySet()) {
            fields.add(entry.getKey());
            fields.add(entry.getValue().wireKey());
        }
        String encoded = CoopCombatEngineReplica.pack(fields);
        return encoded.length() <= 32_000 ? encoded : "";
    }

    private static Map<String, CoopBattleEntityId> unpackKillClaims(String encoded, Set<String> casualties,
                                                                      Map<String, Set<String>> rosters) {
        if (encoded.isEmpty() || encoded.length() > 32_000 || rosters.isEmpty()) return Map.of();
        try {
            var fields = CoopCombatEngineReplica.unpack(encoded);
            if (fields.size() % 2 != 0 || fields.size() > 1024) return Map.of();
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
    private void finishInvites(Room r, Room prior){
        var players = confirmedInvitees(r);
        if (players == null) return;
        boolean solo = players.size() == 1 && r.previous.isEmpty();
        boolean solePatrol = solo && hooks.requiresPatrolOrder(r.target);
        if (solo && !solePatrol) {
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
            boolean held=r.waitingForPatrol || (r.restored==null?hooks.holdTarget(r.encounter,r.target):hooks.holdRestoredTarget(r.restored,r.authority));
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
            r.permit=hooks.authorize(r.target,r.authority,players,r.id);
        } catch (RuntimeException | LinkageError ex) {
            fail(r,"could not hold or authorize the encounter target");
            CoopLog.warn(getClass(),"Coop delegated encounter admission failed",ex);
            return;
        }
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
        if (!room.decisions.keySet().containsAll(room.invited)) {
            fail(room, "invitation timed out without explicit responses");
            return null;
        }
        for (String id : room.invited) {
            if (Boolean.TRUE.equals(room.decisions.get(id)) && ready(id) == null) {
                fail(room, "accepted participant disconnected before configuration");
                return null;
            }
        }
        Set<String> players = new LinkedHashSet<>();
        players.add(room.authority);
        for (String id : room.invited) {
            if (Boolean.TRUE.equals(room.decisions.get(id)) && ready(id) != null) players.add(id);
        }
        if (!room.waitingForPatrol) {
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
            if (peer == null) {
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
    private void receivePursuitRequest(Room room, String sender, CoopMessages.Payload message) {
        if (room.binding == null || !room.authority.equals(sender)) return;
        long now = clock.getAsLong();
        if (!mayRequestPursuit(room, now)) return;

        refreshLeases(room, now);
        publishLeases(room);
        // Refresh can end the encounter or change the authority's lease.
        if (room.campaignEnded || !room.fault.isEmpty() || !room.model.phase().hasReturnMenu()) return;
        var peer = ready(sender);
        if (peer == null || !room.binding.usesLease(sender, peer.peerSessionId())) return;

        if (sealPursuitTarget(room, message.optionalString("target", room.target))) sendPursuitWait(room);
    }

    private boolean mayRequestPursuit(Room room, long now) {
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

    private boolean sealPursuitTarget(Room room, String target) {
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
        if (!room.target.equals(target)) hooks.abandonSavedSurvivor(room.encounter);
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
        room.pursuitTarget=null;
        var body=fields("PURSUIT_CANCEL",room.id);
        body.put("reason",reason);
        send(room.authority,body);
    }

    private Set<String> returnedPursuitPlayers(Room parent) {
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
        hooks.releaseNativeAllies(prior.binding);
        var next = new Room();
        next.id = CoopBattleIdentity.createId(session.sessionId(), prior.authority, service.nextSeq());
        next.previous = prior.id;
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

        prior.next = next.id;
        rooms.put(next.id, next);
        finishInvites(next, prior);
        CoopLog.info(CoopDelegatedBattleCoordinator.class, "Coop delegated pursuit inherited previous=" + prior.id
                + " next=" + next.id + " players=" + players);
    }

    boolean relayControl(CoopMessages.Message message) {
        if (!roomHost() || !Objects.equals(message.sessionId(), session.sessionId())) return false;
        if (message.type() == CoopMessages.Type.ALLY_BATTLE_RESULT) return relayFinalLoss(message);
        if (!CoopDelegatedControlRoute.handles(message.type())) return false;
        var payload = CoopMessages.payload(message);
        Room room = rooms.get(payload.requiredString("battleId"));
        if (room == null || room.binding == null) return false;
        if (!room.fault.isEmpty()) return true;

        String sender = message.senderId();
        var peer = ready(sender);
        if (peer == null) return true;
        if (replayClosedReturnReady(room, message, peer.peerSessionId())) return true;
        if (!room.available.contains(sender) || !room.binding.players().contains(sender)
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

        if (!room.fault.isEmpty() || !room.authority.equals(message.senderId()) || ready(room.authority) == null
                || !room.authority.equals(result.pilotPlayerId()) || !room.model.committedParticipantPlayerIds().contains(owner))
            throw new IllegalArgumentException("delegated loss owner/authority/phase");
        String payload = message.payloadJson();
        String previous = room.losses.get(owner);
        CoopDelegatedControlRoute.checkFinalLoss(room.model.phase(), previous, payload);
        if (previous == null) {
            record(room, "loss:" + owner, payload);
            room.losses.put(owner, payload);
        }
        // A receiver may have missed the first delivery even though the host sealed the contents.
        sendFinalLoss(owner, payload);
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
        if (sendClosedReturn(room, message.senderId(), true)) room.returnAckLeases.put(message.senderId(), lease);
        return true;
    }

    private boolean applyRelayedTransition(Room room, CoopMessages.Message message, String lease) {
        var transition = CoopMessages.parseBattleTransition(message);
        if (!transition.transitionId().equals("st1." + room.id)) throw new IllegalArgumentException("delegated transition id");
        var action = CoopBattleTransition.Action.valueOf(transition.action().name());
        if (!room.model.apply(action, message.senderId(), transition.reason(), clock.getAsLong())) return true;
        room.lastProgress = clock.getAsLong();
        record(room, "phase", room.model.phase().name());
        switch (action) {
            case COMMIT -> commitRound(room);
            case RETURN_BEGIN -> room.returnBegin = message.payloadJson();
            case RETURN_READY -> {
                room.returnReady.put(message.senderId(), message.payloadJson());
                room.returnedLeases.put(message.senderId(), lease);
            }
            case RETURN_COMMIT -> room.returnCommit = message.payloadJson();
            default -> { }
        }
        return room.model.phase() != CoopBattleTransition.Phase.CLOSED || settleRelayedRound(room);
    }

    private void commitRound(Room room) {
        if (!room.previous.isEmpty()) hooks.abandonSavedSurvivor(room.encounter);
        if (room.restored != null) hooks.commitRestoredTarget(room.restored);
        var players = Set.copyOf(committedPlayers(room));
        for (String player : players) {
            try {
                var roster = hooks.commissionRoster(player);
                if (roster != null && roster.size() <= 512) room.killSourceRosters.put(player, Set.copyOf(roster));
            } catch (RuntimeException | LinkageError unavailable) {
                CoopLog.warn(getClass(), "Coop could not freeze a delegated commission source roster", unavailable);
            }
        }
        hooks.committed(room.permit, players);
        hooks.roundCommitted(room.binding, room.restored == null ? room.previous : room.restored.round(),
                players, room.frozenWings);
    }

    private boolean settleRelayedRound(Room room) {
        if (!room.losses.keySet().containsAll(room.model.committedParticipantPlayerIds())) {
            fail(room, "missing final participant loss journal");
            return false;
        }
        hooks.settled(room.permit);
        record(room, "settlement", "READY");
        if (sealedReturn(room)) record(room, "outcome", room.model.outcome());
        finishRoundOutcome(room);
        return true;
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
        for (String player : room.binding.players()) {
            if (!player.equals(message.senderId()) && room.available.contains(player) && !room.withdrawn.contains(player))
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
            if (sender.equals(room.authority) || !CoopDelegatedDatagramRoute.ownsInput(input, sender, session.sessionId(), peer.peerSessionId())) return true;
            recipients = Set.of(room.authority);
        } else {
            if (!sender.equals(room.authority)) return true;
            room.lastFrame = clock.getAsLong();
            recipients = CoopDelegatedDatagramRoute.frameRecipients(room.binding, room.available, room.withdrawn, section);
        }
        String packet = CoopDelegatedDatagramRoute.forwardedPacket(session.sessionId(), session.localPlayerId(), type, section);
        for (String recipient : recipients) service.sendDatagramToPeerIfConnected(recipient, packet);
        return true;
    }

    private boolean mayRelayTacticalSection(Room room, String sender, CoopPeerSessionRegistry.PeerSnapshot peer) {
        if (!room.fault.isEmpty() || peer == null) return false;
        if (!room.available.contains(sender) || !room.available.contains(room.authority)) return false;
        if (!room.binding.players().contains(sender) || !room.binding.usesLease(sender, peer.peerSessionId())) return false;
        var phase = room.model.phase();
        return phase == CoopBattleTransition.Phase.ACTIVE || phase == CoopBattleTransition.Phase.RETURNING;
    }

    void tick(SectorAPI sector) {
        if (!service.isConnected()) return;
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
        var offer = invitation;
        if (offer == null) return;
        String battle = offer.get("battle");
        if (!"1".equals(offer.get("accepted")) && coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation()) {
            decide(battle, false);
            return;
        }
        if (offer.containsKey("shown") || offer.containsKey("accepted") || sector == null) return;
        var ui = sector.getCampaignUI();
        if (ui == null || ui.isShowingDialog()) return;
        if (Global.getSettings() != null && Global.getSettings().getCurrentState() == com.fs.starfarer.api.GameState.COMBAT) return;
        var dialog = new CoopBattleJoinDialog(offer.get("name"), offer.get("enemy"),
                () -> decide(battle, true), () -> decide(battle, false), () -> invitation == offer);
        if (ui.showInteractionDialog(dialog, null)) offer.put("shown", "1");
    }

    private void tickHostRoom(Room room, long now) {
        if (!room.fault.isEmpty()) {
            // The original authority can still disconnect after a terminal frame fault.
            if (FRAME_STREAM_STALLED.equals(room.fault) && !room.authorityExpiredInCombat) refreshLeases(room, now);
            if (room.authorityExpiredInCombat) publishCancellations(room);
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
        refreshLeases(room, now);
        publishCancellations(room);
        if (!room.fault.isEmpty()) return;
        if (authorityFramesOverdue(room, now)) {
            fail(room, FRAME_STREAM_STALLED);
        } else if (room.missingUntil.isEmpty() && room.model.phase() != CoopBattleTransition.Phase.ACTIVE
                && now - room.lastProgress > PREPARE_MILLIS) {
            fail(room, "scene/return barrier timed out");
        }
        publishLeases(room);
    }

    private void tickClosedRoom(Room room,long now) {
        publishCancellations(room);
        replayClosedReturns(room,now);
        expireClosedTarget(room,now);
        if(room.campaignEnded||room.pursuitTarget==null)return;
        refreshLeases(room,now);
        publishLeases(room);
        startPursuit(room);
    }



    private void expireClosedTarget(Room r,long now){
        if(r.campaignEnded||!r.next.isEmpty())return;
        if(r.postBattleMissingUntil==0){
            Long earlier=r.missingUntil.get(r.authority);
            if(earlier!=null)r.postBattleMissingUntil=earlier;
            else if(ready(r.authority)==null)r.postBattleMissingUntil=now+Math.max(0,hooks.reconnectGraceMillis());
        }
        if(r.postBattleMissingUntil==0)return;
        if(now>=r.postBattleMissingUntil){
            cancelPursuit(r,"发起玩家的重连等待已结束，本次遭遇已收尾。");
            releaseEncounter(r);
        }else if(ready(r.authority)!=null){
            r.postBattleMissingUntil=0;
            r.missingUntil.remove(r.authority);
        }
    }

    private void releaseEncounter(Room r){
        if(r.campaignEnded||!r.next.isEmpty())return;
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
                && (room.postBattleMissingUntil == 0 || clock.getAsLong() < room.postBattleMissingUntil)
                && sealedReturn(room) && room.model.outcome().equals(result.outcome());
    }

    boolean acceptsStationReturn(CoopBattleResult result, String lease) {
        if (!roomHost()) return false;
        var room = rooms.get(result.battleId());
        var peer = ready(result.engagingPlayerId());
        return room != null && room.stationBaseline != null && room.binding != null
                && room.fault.isEmpty() && !room.campaignEnded && room.next.isEmpty()
                && room.authority.equals(result.engagingPlayerId())
                && peer != null && lease.equals(peer.peerSessionId())
                && !room.retiredLeases.getOrDefault(room.authority, Set.of()).contains(lease)
                && (room.postBattleMissingUntil == 0 || clock.getAsLong() < room.postBattleMissingUntil)
                && sealedReturn(room) && room.model.outcome().equals(result.outcome());
    }

    void campaignResultApplied(String battle){
        var room=rooms.get(battle);
        if(room!=null&&room.model!=null&&room.model.phase()==CoopBattleTransition.Phase.CLOSED)releaseEncounter(room);
    }

    String encounterFor(String battle){
        var room=rooms.get(battle);
        return room==null?"":room.encounter;
    }

    private void publishCancellations(Room room) {
        var committed = room.model.committedParticipantPlayerIds();
        for (String player : room.binding.replicas()) {
            boolean expired = room.authorityExpiredInCombat && committed.contains(player);
            if (!expired && (!room.withdrawn.contains(player) || committed.contains(player))) continue;
            var peer = ready(player);
            if (peer == null || peer.peerSessionId().equals(room.cancelledLeases.get(player))) continue;
            if (expired && !terminalReplayDue(room, player, peer.peerSessionId(), clock.getAsLong())) continue;
            var body = fields("CANCEL_SCENE", room.id);
            body.put("targetPlayer", player);
            body.put("lease", peer.peerSessionId());
            body.put("authority", room.authority);
            body.put("permit", room.permit);
            body.put("target", room.target);
            body.put("location", room.location);
            body.put("players", CoopCombatEngineReplica.pack(room.binding.players()));
            if (expired) body.put("cause", "AUTHORITY_EXPIRED");
            send(player, body);
        }
    }
    void cancelledSceneReturned(String battle){if(local==null||!local.battleId().equals(battle))return;var body=fields("WITHDRAW_ACK",battle);body.put("lease",session.peerSessionId());send("",body);}
    private boolean sealedReturn(Room r){return r.model.phase()==CoopBattleTransition.Phase.CLOSED&&!r.returnBegin.isEmpty()&&!r.returnCommit.isEmpty()&&r.losses.keySet().containsAll(r.model.committedParticipantPlayerIds());}
    private static boolean terminalReplayDue(Room room, String player, String lease, long now) {
        if (!lease.equals(room.returnReplayLeases.get(player))) {
            room.returnReplayLeases.put(player, lease);
            room.returnReplayAttempts.remove(player);
            room.nextReturnReplay.remove(player);
        }
        int attempts = room.returnReplayAttempts.getOrDefault(player, 0);
        if (attempts >= 32 || now < room.nextReturnReplay.getOrDefault(player, 0L)) return false;
        room.returnReplayAttempts.put(player, attempts + 1);
        room.nextReturnReplay.put(player, now + 2000);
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
            if (!expired && peer != null && !room.retiredLeases.getOrDefault(id, Set.of()).contains(peer.peerSessionId())) {
                changed |= refreshConnectedPlayer(room, id, leases, peer.peerSessionId(), now);
                continue;
            }
            changed |= room.available.remove(id);
            long until = room.missingUntil.computeIfAbsent(id, k -> now + Math.max(0, hooks.reconnectGraceMillis()));
            var known = session.peerRegistry().find(id).orElse(null);
            if (now < until && known != null && known.status() != CoopPeerSessionRegistry.Status.DISCONNECTED) continue;
            if (id.equals(room.authority)) {
                expireAuthority(room);
                return;
            }
            room.withdrawn.add(id);
            room.missingUntil.remove(id);
            room.model.withdrawParticipant(id, now);
            room.lastProgress = now;
            changed = true;
        }
        if (!changed) return;
        if (!room.model.committedParticipantPlayerIds().isEmpty()) hooks.committed(room.permit, Set.copyOf(committedPlayers(room)));
        room.binding = new Binding(room.id, room.authority, room.binding.players(), leases, room.target, room.enemy,
                room.location, room.permit);
        room.leaseRevision++;
        record(room, "leases", Long.toString(room.leaseRevision));
    }

    private static boolean refreshConnectedPlayer(Room room, String id, Map<String, String> leases,
            String peerLease, long now) {
        boolean rotated = !Objects.equals(leases.get(id), peerLease);
        if (rotated) {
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
            cancelPursuit(room, "发起玩家的重连等待已结束，本次追击已取消。");
            return;
        }
        room.authorityExpiredInCombat = room.model.phase() == CoopBattleTransition.Phase.ACTIVE
                && room.returnBegin.isEmpty();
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
        for(String id:r.binding.players())if(!r.withdrawn.contains(id)&&ready(id)!=null)send(id,body);
    }
    void decide(String battle, boolean accept) {
        if (invitation == null || !battle.equals(invitation.get("battle")) || invitation.containsKey("accepted")) return;
        if (accept && coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation()) accept = false;
        String choice = accept ? "1" : "0";
        invitation.put("accepted", choice);
        var body = fields("DECISION", battle);
        body.put("accept", choice);
        send("", body);
        if (!accept) invitation = null;
    }
    private void fail(Room r,String reason){if(!r.fault.isEmpty())return;r.fault=reason;releaseEncounter(r);record(r,"fault",reason);var body=fields("FAULT",r.id);body.put("reason",reason);Set<String> ids=r.binding==null?new LinkedHashSet<>(r.invited):r.binding.players();ids=new LinkedHashSet<>(ids);ids.add(r.authority);for(String id:ids)send(id,body);CoopLog.warn(CoopDelegatedBattleCoordinator.class,"Coop delegated battle blocked battle="+r.id+" reason="+reason);}
    void anchor(String description){if(local==null)return;var body=fields("ANCHOR",local.battleId());body.put("anchor",description);send("",body);}
    boolean campaignResultAllowed(CoopMessages.Message message){if(!roomHost())return true;String battle=CoopMessages.payload(message).requiredString("battleId");Room r=rooms.get(battle);if(r==null)return true;return r.binding!=null&&r.fault.isEmpty()&&!r.campaignEnded&&r.next.isEmpty()&&r.authority.equals(message.senderId())&&r.model.phase()==CoopBattleTransition.Phase.CLOSED;}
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
                &&targets.stream().anyMatch(id->id.equals(r.target)||r.encounterTargets.contains(id)))return true;
        return false;
    }
    CoopMessages.Message presence(CoopMessages.Message message){if(!roomHost()||message.type()!=CoopMessages.Type.BATTLE_BEGIN)return message;
        var notice=CoopMessages.payload(message);Room room=rooms.get(notice.requiredString("battleId"));
        if(room!=null&&room.binding!=null&&room.fault.isEmpty()&&room.authority.equals(message.senderId())
                &&room.authority.equals(notice.requiredString("playerId"))&&ready(room.authority)!=null
                &&Objects.equals(ready(room.authority).peerSessionId(),room.binding.leases().get(room.authority))
                &&room.model.phase()!=CoopBattleTransition.Phase.CLOSED) {
            for (String id : notice.requiredString("npcFleetIds").split(",")) {
                if (!CoopEncounterTargetHolds.validId(id)) continue;
                if (room.encounterTargets.size() < 256) room.encounterTargets.add(id);
                if (room.nativeOpponents.size() < 2) room.nativeOpponents.add(id);
            }
        }
for(Room r:rooms.values())if(r.binding!=null&&r.binding.replicas().contains(message.senderId())&&r.fault.isEmpty()&&r.model.phase()!=CoopBattleTransition.Phase.CLOSED){var p=CoopMessages.payload(message);return CoopMessages.battleBegin(message.sessionId(),message.seq(),message.sentAtMillis(),p.requiredString("battleId"),message.senderId(),p.requiredString("locationName"),p.requiredString("enemySummary"),"",CoopMessages.BattleKind.valueOf(p.requiredString("kind"))).withSenderId(message.senderId());}return message;}
    void retireLocal(){if(local==null)return;if(!localClosed)throw new IllegalStateException("previous delegated return not closed");local=null;localStationBaseline=null;localParent="";restoredParent="";localFault=false;pursuit=null;}
    void localClosed(){localClosed=true;}
    void reportFault(String reason){if(local==null)return;localFault=true;pursuit=null;var body=fields("FAULT",local.battleId());body.put("reason",reason);send("",body);hooks.fault(reason);}
    void clear(){if(local!=null)hooks.releasePatrol(local.battleId());rooms.values().forEach(room->{if(room.binding!=null)hooks.releaseNativeAllies(room.binding);});rooms.clear();nextHealth=0;hostFrameWatchResumedAt=0;pendingPatrolMenus.clear();pendingPatrolDamage.clear();pendingDefeats.clear();pendingSurvivors.clear();pendingPartialSurvivors.clear();pendingPursuitPairs.clear();pendingWingLosses.clear();pendingNativeAllyOutcomes.clear();nextDefeatRetry=0;localEncounterTargets.clear();local=null;localStationBaseline=null;localParent="";restoredParent="";localFault=false;localClosed=false;pursuit=null;invitation=null;waiting="";}
}
