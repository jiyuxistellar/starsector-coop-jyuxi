package coop.net;

/**
 * Pure message classifications shared by the pump's dispatch and logging edges.
 *
 * <p>This class only interprets protocol message types. It does not inspect a
 * connection, session, clock or game engine, and does not decide whether a sender
 * is authenticated. The pump continues to own those stateful checks and queues.
 */
public final class CoopMessageRoutingPolicy {
    private CoopMessageRoutingPolicy() { }

    /** Verdicts which must be dispatched before a drop tears down the session correlation. */
    public static boolean isTerminalRejectType(CoopMessages.Type type) {
        return type == CoopMessages.Type.SEED_LOCK_REJECT
                || type == CoopMessages.Type.HANDSHAKE_RESULT;
    }

    /** Messages whose existing handlers are safe while the engine is in combat. */
    private static final java.util.Set<CoopMessages.Type> COMBAT_INBOUND_TYPES = java.util.Set.of(
            CoopMessages.Type.SESSION_RESUME_REQUEST,
            CoopMessages.Type.SESSION_RESUME_ACCEPT,
            CoopMessages.Type.SESSION_RESUME_REJECT,
            CoopMessages.Type.LOBBY_CHALLENGE,
            CoopMessages.Type.SESSION_LEAVE,
            CoopMessages.Type.REWARD_POOL,
            CoopMessages.Type.PING,
            CoopMessages.Type.PONG,
            CoopMessages.Type.LINK_STATUS,
            CoopMessages.Type.RELIABLE_ACK,
            CoopMessages.Type.BATTLE_BEGIN,
            CoopMessages.Type.BATTLE_STATUS,
            CoopMessages.Type.BATTLE_END,
            CoopMessages.Type.ENCOUNTER_CONTINUATION,
            CoopMessages.Type.DELEGATED_BATTLE,
            CoopMessages.Type.STATION_STATE,
            CoopMessages.Type.BATTLE_TRANSITION,
            CoopMessages.Type.BATTLE_ENTRY,
            CoopMessages.Type.REMOTE_CONTROL,
            CoopMessages.Type.FLEET_COMMAND_REQUEST,
            CoopMessages.Type.FLEET_COMMAND_RESULT,
            CoopMessages.Type.BATTLE_INVITE_REQUEST,
            CoopMessages.Type.BATTLE_INVITE_DECLINE,
            CoopMessages.Type.COMBAT_SYNC,
            CoopMessages.Type.COMBAT_ENTITY_REQUEST,
            CoopMessages.Type.COMBAT_ENTITY_ACK,
            CoopMessages.Type.DEPLOYMENT_POOL,
            CoopMessages.Type.COMBAT_PAUSE,
            CoopMessages.Type.COMBAT_VIDEO_CONTROL,
            CoopMessages.Type.COMBAT_VIDEO_FRAME);

    public static boolean isCombatInboundType(CoopMessages.Type type) {
        return type != null && COMBAT_INBOUND_TYPES.contains(type);
    }

    /** Pre-session lobby, handshake, seed-lock and resume protocol messages. */
    public static boolean isControlPlane(CoopMessages.Type type) {
        return switch (type) {
            case LOBBY_HELLO, LOBBY_CHALLENGE, LOBBY_ACCEPT, LOBBY_REJECT,
                 HANDSHAKE_MANIFEST, HANDSHAKE_RESULT,
                 SEED_LOCK_REQUEST, SEED_LOCK_ACK, SEED_LOCK_REJECT,
                 SESSION_RESUME_REQUEST, SESSION_RESUME_ACCEPT,
                 SESSION_RESUME_REJECT -> true;
            default -> false;
        };
    }

    /** Routine heartbeat/state traffic whose log records belong at DEBUG level. */
    public static boolean isHighFrequency(CoopMessages.Type type) {
        return type == CoopMessages.Type.PING
                || type == CoopMessages.Type.PONG
                || type == CoopMessages.Type.LINK_STATUS
                || type == CoopMessages.Type.STATE_DATAGRAM
                || type == CoopMessages.Type.TIME_SNAPSHOT
                || type == CoopMessages.Type.FLEET_SNAPSHOT
                || type == CoopMessages.Type.PLAYER_FLEET_RELAY
                || type == CoopMessages.Type.NPC_FLEET_MOTION
                || type == CoopMessages.Type.BATTLE_STATUS
                || type == CoopMessages.Type.COMBAT_INPUT
                || type == CoopMessages.Type.COMBAT_AUTHORITY_FRAME
                || type == CoopMessages.Type.COMBAT_SYNC
                || type == CoopMessages.Type.COMBAT_ENTITY_REQUEST
                || type == CoopMessages.Type.COMBAT_ENTITY_ACK
                || type == CoopMessages.Type.COMBAT_VIDEO_CONTROL
                || type == CoopMessages.Type.COMBAT_VIDEO_FRAME;
    }
}
