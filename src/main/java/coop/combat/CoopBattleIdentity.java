package coop.combat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;

/** Creates session-scoped, player-owned identifiers for concurrent future multiplayer battles. */
public final class CoopBattleIdentity {
    private CoopBattleIdentity() {
    }

    /**
     * Builds a battle id that cannot collide merely because two peers happen to have the same local
     * message sequence number. Existing battle messages already carry playerId separately; placing
     * the owner in the id also protects result deduplication and status correlation from cross-player
     * collisions as the session grows beyond one remote player.
     */
    public static String createId(String sessionId, String playerId, long localSequence) {
        String session = requireText(sessionId, "sessionId");
        String player = requireText(playerId, "playerId");
        if (localSequence < 0L) {
            throw new IllegalArgumentException("localSequence must be non-negative");
        }
        return "cb1." + encode(session) + "." + encode(player) + "." + Long.toUnsignedString(localSequence);
    }


    /** Parsed form of a {@code cb1} battle id. */
    public record ParsedId(String sessionId, String playerId, long localSequence) {
        public ParsedId {
            sessionId = requireText(sessionId, "sessionId");
            playerId = requireText(playerId, "playerId");
            if (localSequence < 0L) {
                throw new IllegalArgumentException("localSequence must be non-negative");
            }
        }
    }

    /** True only for ids minted by {@link #createId}; older opaque IDs remain recognizable as legacy. */
    public static boolean isNamespacedId(String battleId) {
        return battleId != null && battleId.startsWith("cb1.");
    }

    /**
     * Parses the identity embedded in a namespaced battle id. Legacy ids are rejected instead of
     * guessed, because guessing an owner would make the namespace useless at a multi-peer boundary.
     */
    public static ParsedId parseId(String battleId) {
        if (battleId == null) {
            throw new IllegalArgumentException("battleId must not be null");
        }
        String[] parts = battleId.split("\\.", -1);
        if (parts.length != 4 || !"cb1".equals(parts[0])) {
            throw new IllegalArgumentException("unsupported battle id format");
        }
        try {
            String session = decode(parts[1]);
            String player = decode(parts[2]);
            long sequence = Long.parseLong(parts[3]);
            return new ParsedId(session, player, sequence);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("malformed battle id", ex);
        }
    }

    /** Whether a namespaced battle id matches both its expected session and authenticated owner. */
    public static boolean belongsTo(String battleId, String expectedSessionId, String expectedPlayerId) {
        try {
            ParsedId parsed = parseId(battleId);
            return parsed.sessionId().equals(expectedSessionId)
                    && parsed.playerId().equals(expectedPlayerId);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String value) {
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field);
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return trimmed;
    }
}
