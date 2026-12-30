package coop.combat;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Headless authority-side contract for shared tactical combat.
 *
 * <p>Only the authority may publish resolved state. Other participants submit control intent for
 * entity IDs explicitly assigned to them; they cannot author transforms, damage, entity creation,
 * or battle outcomes. This class does not simulate Starsector physics itself. The game-facing
 * adapter consumes accepted inputs, applies them to the authority's CombatEngine, extracts a frame,
 * and then calls {@link #publishResolvedFrame(CoopCombatAuthorityFrame, String)}.
 */
public final class CoopCombatAuthorityModel {
    public enum InputStatus {
        ACCEPTED,
        DUPLICATE,
        STALE,
        WRONG_SESSION,
        WRONG_BATTLE,
        SENDER_MISMATCH,
        UNKNOWN_ENTITY,
        NOT_ENTITY_OWNER,
        CLIENT_TIME_REVERSED,
        UNKNOWN_PEER,
        PEER_SESSION_MISMATCH,
        PEER_NOT_READY,
        ENTITY_IDENTITY_MISMATCH
    }

    public enum SnapshotStatus {
        ACCEPTED,
        WRONG_AUTHORITY,
        WRONG_SESSION,
        WRONG_BATTLE,
        STALE_TICK,
        OWNER_MISMATCH
    }

    public record InputResult(InputStatus status, String detail) {
        public boolean accepted() { return status == InputStatus.ACCEPTED; }
    }

    public record SnapshotResult(SnapshotStatus status, String detail) {
        public boolean accepted() { return status == SnapshotStatus.ACCEPTED; }
    }

    private record ReceivedInput(CoopCombatInputCommand command, long receivedAtMillis) { }
    static final int MAX_PENDING_ACTIONS_PER_PLAYER = 16;
    private final Map<String,java.util.ArrayDeque<ReceivedInput>> pendingActions=new LinkedHashMap<>();
    private long droppedActions;private boolean reliableActions,inputsPaused;
    private final Map<String,java.util.LinkedHashSet<Long>> reliableReceived=new LinkedHashMap<>();
    void reliableActions(){reliableActions=true;}

    private record PeerBinding(String peerSessionId, boolean active) { }

    private final String sessionId;
    private final String battleId;
    private final String authorityPlayerId;
    /** Logical ship/entity ownership established by the authority before accepting controls. */
    private final Map<String, String> entityOwners;
    private final Map<String, Long> lastInputSequenceByPlayer = new LinkedHashMap<>();
    // A reliable edge can arrive on either side of an automatic or spectator
    // snapshot. Only older edges retire. New manual actions may already be here.
    private final Map<String, Long> retiredManualThrough = new LinkedHashMap<>();
    private final Map<String, Long> lastClientTimeByPlayer = new LinkedHashMap<>();
    private final Map<String, ReceivedInput> latestInputByEntity = new LinkedHashMap<>();
    /** Connection lease is independent for every visitor even though all players share a campaign session. */
    private final Map<String, PeerBinding> peerBindings = new LinkedHashMap<>();
    private boolean requirePeerSessionAuthorization;
    private boolean requireNamespacedPlayerEntities;
    private CoopCombatAuthorityFrame latestResolvedFrame;

    public CoopCombatAuthorityModel(String sessionId, String battleId, String authorityPlayerId,
                                    Map<String, String> controlledEntityOwners) {
        this.sessionId = requireText(sessionId, "sessionId");
        this.battleId = requireText(battleId, "battleId");
        this.authorityPlayerId = requireText(authorityPlayerId, "authorityPlayerId");
        LinkedHashMap<String, String> owners = new LinkedHashMap<>();
        if (controlledEntityOwners != null) {
            for (Map.Entry<String, String> entry : controlledEntityOwners.entrySet()) {
                String entity = requireText(entry.getKey(), "controlled entity id");
                String owner = requireText(entry.getValue(), "entity owner id");
                if (owners.putIfAbsent(entity, owner) != null) {
                    throw new IllegalArgumentException("duplicate controlled entity: " + entity);
                }
            }
        }
        this.entityOwners = owners;
    }

    public String sessionId() { return sessionId; }
    public String battleId() { return battleId; }
    public String authorityPlayerId() { return authorityPlayerId; }
    public synchronized Map<String, String> entityOwners() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(entityOwners));
    }

    /** Makes the runtime authority reject every input without an active per-peer session lease. */
    public synchronized void requirePeerSessionAuthorization() {
        requirePeerSessionAuthorization = true;
    }

    /** Requires player-owned ship IDs and frame owner labels to agree on their namespaced player ID. */
    public synchronized void requireNamespacedPlayerEntities() {
        requireNamespacedPlayerEntities = true;
    }

    /**
     * Atomically replaces the active peer-session view. Missing peers are marked inactive, while a
     * changed lease resets that player's input sequence/time watermarks and drops queued pilot intent.
     */
    public synchronized void syncPeerSessionBindings(Map<String, String> activePeerSessions) {
        Map<String, String> active = activePeerSessions == null ? Map.of() : activePeerSessions;
        for (Map.Entry<String, PeerBinding> entry : new LinkedHashMap<>(peerBindings).entrySet()) {
            String nextToken = active.get(entry.getKey());
            PeerBinding old = entry.getValue();
            if (nextToken == null || nextToken.isBlank()) {
                peerBindings.put(entry.getKey(), new PeerBinding(old.peerSessionId(), false));
                removeLatestInputsForPlayer(entry.getKey());
            } else if (!old.peerSessionId().equals(nextToken)) {
                peerBindings.put(entry.getKey(), new PeerBinding(requireText(nextToken, "peerSessionId"), true));
                reliableReceived.remove(entry.getKey());
                retiredManualThrough.remove(entry.getKey());
                lastInputSequenceByPlayer.remove(entry.getKey());
                lastClientTimeByPlayer.remove(entry.getKey());
                removeLatestInputsForPlayer(entry.getKey());
            } else if (!old.active()) {
                peerBindings.put(entry.getKey(), new PeerBinding(old.peerSessionId(), true));
            }
        }
        for (Map.Entry<String, String> entry : active.entrySet()) {
            String playerId = requireText(entry.getKey(), "playerId");
            String token = requireText(entry.getValue(), "peerSessionId");
            PeerBinding previous = peerBindings.get(playerId);
            if (previous == null) {
                peerBindings.put(playerId, new PeerBinding(token, true));
            }
        }
    }

    /** Whether a peer has a live lease in this battle authority. */
    public synchronized boolean hasActivePeerSession(String playerId) {
        PeerBinding binding = peerBindings.get(playerId);
        return binding != null && binding.active();
    }

    /** Suppress paused intent without forgetting authenticated sequence/time/reliable-action watermarks. */
    synchronized void pauseInputs(boolean paused){inputsPaused=paused;if(paused){latestInputByEntity.clear();pendingActions.clear();}}
    synchronized boolean inputsPaused(){return inputsPaused;}

    synchronized void discardAmbiguousInput(String entityId) {
        // Preserve both sequence watermarks. Losing the duplicate wrapper must not reanimate a held turn or vent.
        latestInputByEntity.remove(entityId);
        var actions=pendingActions.get(entityOwners.get(entityId));
        if(actions!=null)actions.removeIf(i->entityId.equals(i.command().controlledEntityId()));
    }

    private void removeLatestInputsForPlayer(String playerId) {
        pendingActions.remove(playerId);
        latestInputByEntity.entrySet().removeIf(entry -> playerId.equals(entry.getValue().command().playerId()));
    }

    /** Registers a newly deployed remote-owned ship discovered in the active authority engine. */
    public synchronized void registerControlledEntity(String entityId, String ownerPlayerId) {
        String entity = requireText(entityId, "controlled entity id");
        String owner = requireText(ownerPlayerId, "ownerPlayerId");
        if (requireNamespacedPlayerEntities && !CoopBattleEntityId.belongsToPlayer(entity, owner)) {
            throw new IllegalArgumentException("player-owned entity ID does not match its owner: " + entity);
        }
        String existing = entityOwners.get(entity);
        if (existing != null && !existing.equals(owner)) {
            throw new IllegalArgumentException("controlled entity owner cannot change: " + entity);
        }
        entityOwners.putIfAbsent(entity, owner);
    }

    /**
     * Accepts input intent only when envelope authentication, player identity, battle identity and
     * explicit entity ownership all agree. {@code receivedAtMillis} is local authority wall time and
     * is used only for stale-input detection; client clocks are not compared to it.
     */
    public synchronized InputResult submitInput(CoopCombatInputCommand command,
                                                String authenticatedSenderId,
                                                long receivedAtMillis) {
        Objects.requireNonNull(command, "command");
        if (receivedAtMillis < 0) throw new IllegalArgumentException("receivedAtMillis must be non-negative");
        if (!sessionId.equals(command.sessionId())) return rejected(InputStatus.WRONG_SESSION, "session mismatch");
        if (!battleId.equals(command.battleId())) return rejected(InputStatus.WRONG_BATTLE, "battle mismatch");
        if (authenticatedSenderId == null || !authenticatedSenderId.equals(command.playerId())) {
            return rejected(InputStatus.SENDER_MISMATCH, "payload player differs from authenticated sender");
        }
        PeerBinding binding = peerBindings.get(authenticatedSenderId);
        if (requirePeerSessionAuthorization && binding == null) {
            return rejected(InputStatus.UNKNOWN_PEER, "sender has no registered peer session");
        }
        if (binding != null) {
            if (!binding.active()) return rejected(InputStatus.PEER_NOT_READY, "peer session is not active");
            if (!binding.peerSessionId().equals(command.peerSessionId())) {
                return rejected(InputStatus.PEER_SESSION_MISMATCH, "combat input belongs to a stale or different peer session");
            }
        }
        if (requireNamespacedPlayerEntities
                && !CoopBattleEntityId.belongsToPlayer(command.controlledEntityId(), authenticatedSenderId)) {
            return rejected(InputStatus.ENTITY_IDENTITY_MISMATCH, "controlled entity namespace does not match authenticated player");
        }
        Long lastSequence = lastInputSequenceByPlayer.get(authenticatedSenderId);
        if (lastSequence != null && command.inputSequence() <= lastSequence) {
            return rejected(command.inputSequence() == lastSequence ? InputStatus.DUPLICATE : InputStatus.STALE,
                    "input sequence must strictly increase per player");
        }
        Long lastClientTime = lastClientTimeByPlayer.get(authenticatedSenderId);
        if (lastClientTime != null && command.clientSimulationMillis() < lastClientTime) {
            return rejected(InputStatus.CLIENT_TIME_REVERSED, "client simulation time moved backwards");
        }
        if(!command.deploymentOnly()){
            String expectedOwner = entityOwners.get(command.controlledEntityId());
            if (expectedOwner == null) return rejected(InputStatus.UNKNOWN_ENTITY, "entity is not a registered player-controlled ship");
            if (!expectedOwner.equals(authenticatedSenderId)) {
                return rejected(InputStatus.NOT_ENTITY_OWNER, "sender does not own the controlled entity");
            }
        }
        lastInputSequenceByPlayer.put(authenticatedSenderId, command.inputSequence());
        lastClientTimeByPlayer.put(authenticatedSenderId, command.clientSimulationMillis());
        if(command.autopilot() || command.deploymentOnly() || inputsPaused) {
            retiredManualThrough.put(authenticatedSenderId,command.inputSequence());
            var pending = pendingActions.get(authenticatedSenderId);
            if(pending!=null)pending.removeIf(i->i.command().inputSequence()<=command.inputSequence());
        }
        if(inputsPaused)return new InputResult(InputStatus.ACCEPTED,"paused intent discarded; watermark retained");
        if(command.deploymentOnly()){
            removeLatestInputsForPlayer(authenticatedSenderId);
            return new InputResult(InputStatus.ACCEPTED,"deployment only; native spectator retained");
        }
        var actions=pendingActions.get(authenticatedSenderId);
        if(actions!=null&&!actions.isEmpty()&&!actions.peekLast().command().controlledEntityId().equals(command.controlledEntityId()))actions.clear();
        var previous=latestInputByEntity.get(command.controlledEntityId());
        long priorMask=previous==null||previous.command().autopilot()||receivedAtMillis-previous.receivedAtMillis()>250?0:previous.command().weaponGroupMask();
        boolean fireEdge=(command.weaponGroupMask()&~priorMask)!=0;
        if(!command.autopilot() && (command.ventRequested()||command.systemActivationRequested()||fireEdge)){
            actions=pendingActions.computeIfAbsent(authenticatedSenderId,k->new java.util.ArrayDeque<>());
            if(actions.size()>=MAX_PENDING_ACTIONS_PER_PLAYER){actions.removeFirst();droppedActions++;}
            actions.addLast(new ReceivedInput(reliableActions?withoutDiscrete(command):command,receivedAtMillis));
        }
        latestInputByEntity.put(command.controlledEntityId(), new ReceivedInput(command, receivedAtMillis));
        return new InputResult(InputStatus.ACCEPTED, "validated control intent queued for authority adapter");
    }

    static CoopCombatInputCommand withoutDiscrete(CoopCombatInputCommand c){return new CoopCombatInputCommand(c.sessionId(),c.battleId(),c.playerId(),c.peerSessionId(),c.inputSequence(),c.clientSimulationMillis(),c.controlledEntityId(),c.throttle(),c.strafe(),c.turn(),c.weaponGroupMask(),c.shieldCommand(),false,false,c.targetEntityId(),c.hasAim(),c.aimX(),c.aimY(),c.deployedMembers(),c.turnToCursor(),c.autopilot(),c.autofireGroupMask(),c.selectedWeaponGroup());}
    synchronized InputResult submitReliableAction(CoopCombatInputCommand command,String authenticatedSenderId,long receivedAtMillis){
        Objects.requireNonNull(command, "command");
        if (receivedAtMillis < 0) throw new IllegalArgumentException("receivedAtMillis must be non-negative");
        if (!sessionId.equals(command.sessionId())) return rejected(InputStatus.WRONG_SESSION, "session mismatch");
        if (!battleId.equals(command.battleId())) return rejected(InputStatus.WRONG_BATTLE, "battle mismatch");
        if (authenticatedSenderId == null || !authenticatedSenderId.equals(command.playerId())) {
            return rejected(InputStatus.SENDER_MISMATCH, "payload player differs from authenticated sender");
        }
        PeerBinding binding = peerBindings.get(authenticatedSenderId);
        if (requirePeerSessionAuthorization && binding == null) {
            return rejected(InputStatus.UNKNOWN_PEER, "sender has no registered peer session");
        }
        if (binding != null) {
            if (!binding.active()) return rejected(InputStatus.PEER_NOT_READY, "peer session is not active");
            if (!binding.peerSessionId().equals(command.peerSessionId())) {
                return rejected(InputStatus.PEER_SESSION_MISMATCH, "combat input belongs to a stale or different peer session");
            }
        }
        if (requireNamespacedPlayerEntities
                && !CoopBattleEntityId.belongsToPlayer(command.controlledEntityId(), authenticatedSenderId)) {
            return rejected(InputStatus.ENTITY_IDENTITY_MISMATCH, "controlled entity namespace does not match authenticated player");
        }
        if(!command.deploymentOnly()){
            String expectedOwner = entityOwners.get(command.controlledEntityId());
            if (expectedOwner == null) return rejected(InputStatus.UNKNOWN_ENTITY, "entity is not a registered player-controlled ship");
            if (!expectedOwner.equals(authenticatedSenderId)) {
                return rejected(InputStatus.NOT_ENTITY_OWNER, "sender does not own the controlled entity");
            }
        }

        var seen=reliableReceived.computeIfAbsent(authenticatedSenderId,k->new java.util.LinkedHashSet<>());
        if(seen.contains(command.inputSequence()))return new InputResult(InputStatus.ACCEPTED,"already enqueued reliable action");
        if(command.autopilot() || command.inputSequence()<=retiredManualThrough.getOrDefault(authenticatedSenderId,Long.MIN_VALUE)) {
            seen.add(command.inputSequence());
            while(seen.size()>512)seen.remove(seen.iterator().next());
            return new InputResult(InputStatus.ACCEPTED,"retired manual impulse discarded; ACK retained");
        }
        if(inputsPaused){seen.add(command.inputSequence());while(seen.size()>512)seen.remove(seen.iterator().next());return new InputResult(InputStatus.ACCEPTED,"paused reliable intent discarded; ACK retained");}
        var actions=pendingActions.computeIfAbsent(authenticatedSenderId,k->new java.util.ArrayDeque<>());
        if(actions.size()>=MAX_PENDING_ACTIONS_PER_PLAYER)return rejected(InputStatus.STALE,"reliable action budget busy; retry without ACK");
        actions.addLast(new ReceivedInput(command,receivedAtMillis));seen.add(command.inputSequence());while(seen.size()>512)seen.remove(seen.iterator().next());
        return new InputResult(InputStatus.ACCEPTED,"reliable action queued");
    }

    /** Latest validated intent for an entity, or {@code null} when no input exists or it has gone stale. */
    public synchronized CoopCombatInputCommand latestFreshInput(String entityId, long nowMillis,
                                                                long staleAfterMillis) {
        if (nowMillis < 0 || staleAfterMillis < 0) throw new IllegalArgumentException("time values must be non-negative");
        ReceivedInput input = latestInputByEntity.get(entityId);
        if (input == null || nowMillis < input.receivedAtMillis()
                || nowMillis - input.receivedAtMillis() > staleAfterMillis) return null;
        return input.command();
    }

    /** Discrete intent must survive a later movement snapshot in the same authority frame. */
    public synchronized java.util.List<CoopCombatInputCommand> drainFreshActions(String entityId,long nowMillis,long staleAfterMillis){
        if(nowMillis<0||staleAfterMillis<0)throw new IllegalArgumentException("time values must be non-negative");
        String player=entityOwners.get(entityId);var queue=pendingActions.get(player);
        if(queue==null||queue.isEmpty())return java.util.List.of();var out=new java.util.ArrayList<CoopCombatInputCommand>();
        while(!queue.isEmpty()){
            var item=queue.removeFirst();
            if(item.command().controlledEntityId().equals(entityId)&&nowMillis>=item.receivedAtMillis()&&nowMillis-item.receivedAtMillis()<=staleAfterMillis)out.add(item.command());
        }
        return java.util.List.copyOf(out);
    }
    public synchronized long droppedActionCount(){return droppedActions;}

    /** Read-only diagnostic view of latest validated pilot intent by controlled entity. */
    public synchronized Map<String, CoopCombatInputCommand> latestInputs() {
        LinkedHashMap<String, CoopCombatInputCommand> copy = new LinkedHashMap<>();
        latestInputByEntity.forEach((entity, input) -> copy.put(entity, input.command()));
        return Collections.unmodifiableMap(copy);
    }

    /**
     * Publishes a snapshot extracted from the real authority-side engine. Guest-originated frames
     * are never accepted as resolved truth, even if they claim the right battle ID.
     */
    public synchronized SnapshotResult publishResolvedFrame(CoopCombatAuthorityFrame frame,
                                                             String authenticatedSenderId) {
        Objects.requireNonNull(frame, "frame");
        if (authenticatedSenderId == null || !authorityPlayerId.equals(authenticatedSenderId)
                || !authorityPlayerId.equals(frame.authorityPlayerId())) {
            return snapshotRejected(SnapshotStatus.WRONG_AUTHORITY, "only the authenticated authority may publish resolved state");
        }
        if (!sessionId.equals(frame.sessionId())) return snapshotRejected(SnapshotStatus.WRONG_SESSION, "session mismatch");
        if (!battleId.equals(frame.battleId())) return snapshotRejected(SnapshotStatus.WRONG_BATTLE, "battle mismatch");
        if (latestResolvedFrame != null && frame.authorityTick() <= latestResolvedFrame.authorityTick()) {
            return snapshotRejected(SnapshotStatus.STALE_TICK, "authority tick must strictly increase");
        }
        for (CoopCombatAuthorityFrame.EntityState entity : frame.entities()) {
            if (requireNamespacedPlayerEntities
                    && !CoopBattleEntityId.hasConsistentOwnerTag(entity.entityId(), entity.ownerPlayerId(), frame.authorityPlayerId())) {
                return snapshotRejected(SnapshotStatus.OWNER_MISMATCH,
                        "entity ID namespace and owner tag disagree for " + entity.entityId());
            }
            String expectedOwner = entityOwners.get(entity.entityId());
            if (expectedOwner != null && !expectedOwner.equals(entity.ownerPlayerId())) {
                return snapshotRejected(SnapshotStatus.OWNER_MISMATCH,
                        "controlled entity owner mismatch for " + entity.entityId());
            }
            if (!entity.ownerPlayerId().isEmpty()
                    && (expectedOwner == null || !entity.ownerPlayerId().equals(expectedOwner))) {
                return snapshotRejected(SnapshotStatus.OWNER_MISMATCH,
                        "unregistered or mismatched player-owned entity " + entity.entityId());
            }
        }
        latestResolvedFrame = frame;
        return new SnapshotResult(SnapshotStatus.ACCEPTED, "authority snapshot accepted");
    }

    public synchronized CoopCombatAuthorityFrame latestResolvedFrame() { return latestResolvedFrame; }

    private static InputResult rejected(InputStatus status, String detail) { return new InputResult(status, detail); }
    private static SnapshotResult snapshotRejected(SnapshotStatus status, String detail) { return new SnapshotResult(status, detail); }
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field); String text = value.trim();
        if (text.isEmpty()) throw new IllegalArgumentException(field + " must not be blank"); return text;
    }
}
