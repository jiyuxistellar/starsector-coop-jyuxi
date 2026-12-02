package coop.combat;

import coop.campaign.CoopDelimited;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Versioned entity-state frame for the future shared tactical combat stream (Phase 34A).
 *
 * <p>This is intentionally distinct from {@link CoopBattleStatus}: BATTLE_STATUS is a low-rate,
 * reliable spectator summary, while this frame is a latest-wins state snapshot intended for the
 * real-time combat transport. It carries transforms as well as health/flux, and scopes engine-local
 * entity IDs to the authenticated reporting player. The current slice defines and tests the wire
 * contract; the combat plugin/UDP application loop must be connected before this can drive a battle.
 */
public record CoopSharedCombatFrame(String sessionId, String battleId, String sourcePlayerId,
                                    long frameSequence, long simulationMillis,
                                    List<EntityState> entities) {

    public static final int VERSION = 3;
    public static final int MAX_ENTITIES = 512;
    public static final int MAX_BODY_CHARS = 64 * 1024;
    private static final String HEADER = "F";
    private static final String ENTITY = "E";

    public enum EntityKind {
        SHIP,
        FIGHTER,
        MISSILE,
        PROJECTILE,
        DRONE
    }

    public enum Side {
        FRIENDLY,
        HOSTILE,
        NEUTRAL
    }

    /** Entity ID is local to {@code sourcePlayerId}; {@link #wireEntityId()} provides global scope. */
    public record EntityState(String localEntityId, EntityKind kind, Side side, String specId,
                              String displayName, float x, float y, float velocityX, float velocityY,
                              float facing, float angularVelocity, float hullFraction, float fluxLevel,
                              boolean shieldPresent, boolean shieldActive, CoopShieldType shieldType,
                              float shieldFacing, float shieldRadius, float shieldArc, boolean alive) {
        public EntityState {
            localEntityId = requireText(localEntityId, "localEntityId");
            kind = Objects.requireNonNull(kind, "kind");
            side = Objects.requireNonNull(side, "side");
            shieldType = Objects.requireNonNull(shieldType, "shieldType");
            specId = CoopDelimited.normalize(specId);
            displayName = CoopDelimited.normalize(displayName);
            x = finite(x, "x"); y = finite(y, "y");
            velocityX = finite(velocityX, "velocityX"); velocityY = finite(velocityY, "velocityY");
            facing = normalizeAngle(finite(facing, "facing"));
            angularVelocity = finite(angularVelocity, "angularVelocity");
            hullFraction = clampFraction(hullFraction, "hullFraction");
            fluxLevel = clampFraction(fluxLevel, "fluxLevel");
            shieldFacing = normalizeAngle(finite(shieldFacing, "shieldFacing"));
            shieldRadius = finite(shieldRadius, "shieldRadius");
            if (shieldRadius < 0f || shieldRadius > 2_000f) throw new IllegalArgumentException("shieldRadius out of bounds");
            shieldArc = finite(shieldArc, "shieldArc");
            if (shieldArc < 0f || shieldArc > 360f) throw new IllegalArgumentException("shieldArc out of bounds");
            if (shieldActive && !shieldPresent) throw new IllegalArgumentException("active shield must be present");
            if (!shieldPresent && shieldType != CoopShieldType.NONE) throw new IllegalArgumentException("absent shield must use NONE type");
            if (shieldPresent && shieldType == CoopShieldType.NONE) throw new IllegalArgumentException("present shield must have a non-NONE type");
            if (!shieldPresent && (shieldRadius != 0f || shieldArc != 0f)) throw new IllegalArgumentException("absent shield must have zero geometry");
        }

        /** Compatibility constructor for v1/v2 frames using the old 0/1 shieldOn field. */
        public EntityState(String localEntityId, EntityKind kind, Side side, String specId,
                           String displayName, float x, float y, float velocityX, float velocityY,
                           float facing, float angularVelocity, float hullFraction, float fluxLevel,
                           float legacyShieldOn, float shieldFacing, float shieldRadius, float shieldArc, boolean alive) {
            this(localEntityId, kind, side, specId, displayName, x, y, velocityX, velocityY, facing,
                    angularVelocity, hullFraction, fluxLevel,
                    legacyShieldPresent(legacyShieldOn, shieldRadius, shieldArc), legacyShieldOn(legacyShieldOn),
                    legacyShieldPresent(legacyShieldOn, shieldRadius, shieldArc) ? CoopShieldType.UNKNOWN : CoopShieldType.NONE,
                    shieldFacing, shieldRadius, shieldArc, alive);
        }

        public EntityState(String localEntityId, EntityKind kind, Side side, String specId,
                           String displayName, float x, float y, float velocityX, float velocityY,
                           float facing, float angularVelocity, float hullFraction, float fluxLevel, boolean alive) {
            this(localEntityId, kind, side, specId, displayName, x, y, velocityX, velocityY, facing,
                    angularVelocity, hullFraction, fluxLevel, false, false, CoopShieldType.NONE, facing, 0f, 0f, alive);
        }

        /** @deprecated Compatibility projection only: this is on/off, not shield strength. */
        @Deprecated
        public float shieldFraction() { return shieldActive ? 1f : 0f; }

        public String wireEntityId(String sourcePlayerId) {
            return new CoopBattleEntityId(sourcePlayerId, localEntityId).wireKey();
        }

        private static boolean legacyShieldOn(float value) {
            if (!Float.isFinite(value)) throw new IllegalArgumentException("legacy shieldOn must be finite");
            return value > 0f;
        }
        private static boolean legacyShieldPresent(float on, float radius, float arc) {
            if (!Float.isFinite(on) || !Float.isFinite(radius) || !Float.isFinite(arc))
                throw new IllegalArgumentException("legacy shield values must be finite");
            return on > 0f || radius > 0f || arc > 0f;
        }
    }

    public CoopSharedCombatFrame {
        sessionId = requireText(sessionId, "sessionId");
        battleId = requireText(battleId, "battleId");
        sourcePlayerId = requireText(sourcePlayerId, "sourcePlayerId");
        if (frameSequence < 0L) {
            throw new IllegalArgumentException("frameSequence must be non-negative");
        }
        if (simulationMillis < 0L) {
            throw new IllegalArgumentException("simulationMillis must be non-negative");
        }
        List<EntityState> safe = entities == null ? List.of() : new ArrayList<>(entities);
        if (safe.size() > MAX_ENTITIES) {
            throw new IllegalArgumentException("too many combat entities: " + safe.size());
        }
        Set<String> keys = new HashSet<>();
        for (EntityState entity : safe) {
            Objects.requireNonNull(entity, "entity");
            if (!keys.add(entity.localEntityId())) {
                throw new IllegalArgumentException("duplicate entity id in combat frame: "
                        + entity.localEntityId());
            }
        }
        entities = Collections.unmodifiableList(safe);
    }

    /** Whether this frame matches the battle/session envelope and authenticated sender. */
    public boolean belongsTo(String expectedSessionId, String expectedBattleId, String authenticatedSenderId) {
        return sessionId.equals(expectedSessionId) && battleId.equals(expectedBattleId)
                && sourcePlayerId.equals(authenticatedSenderId);
    }

    /** Latest-wins by sequence, but only within the exact same logical battle and source peer. */
    public boolean isNewerThan(CoopSharedCombatFrame previous) {
        if (previous == null) {
            return true;
        }
        if (!sessionId.equals(previous.sessionId) || !battleId.equals(previous.battleId)
                || !sourcePlayerId.equals(previous.sourcePlayerId)) {
            return false;
        }
        return frameSequence > previous.frameSequence;
    }

    /** Compact newline/pipe frame body suitable for UDP datagram sections after chunking. */
    public String encodeBody() {
        StringBuilder out = new StringBuilder(128 + entities.size() * 100);
        out.append(HEADER).append('|').append(VERSION)
                .append('|').append(CoopDelimited.field(sessionId))
                .append('|').append(CoopDelimited.field(battleId))
                .append('|').append(CoopDelimited.field(sourcePlayerId))
                .append('|').append(frameSequence)
                .append('|').append(simulationMillis)
                .append('|').append(entities.size());
        for (EntityState entity : entities) {
            out.append('\n').append(ENTITY)
                    .append('|').append(CoopDelimited.field(entity.localEntityId()))
                    .append('|').append(entity.kind().name())
                    .append('|').append(entity.side().name())
                    .append('|').append(CoopDelimited.field(entity.specId()))
                    .append('|').append(CoopDelimited.field(entity.displayName()))
                    .append('|').append(Float.toString(entity.x()))
                    .append('|').append(Float.toString(entity.y()))
                    .append('|').append(Float.toString(entity.velocityX()))
                    .append('|').append(Float.toString(entity.velocityY()))
                    .append('|').append(Float.toString(entity.facing()))
                    .append('|').append(Float.toString(entity.angularVelocity()))
                    .append('|').append(Float.toString(entity.hullFraction()))
                    .append('|').append(Float.toString(entity.fluxLevel()))
                    .append('|').append(entity.shieldPresent() ? '1' : '0')
                    .append('|').append(entity.shieldActive() ? '1' : '0')
                    .append('|').append(entity.shieldType().name())
                    .append('|').append(Float.toString(entity.shieldFacing()))
                    .append('|').append(Float.toString(entity.shieldRadius()))
                    .append('|').append(Float.toString(entity.shieldArc()))
                    .append('|').append(entity.alive() ? '1' : '0');
        }
        String body = out.toString();
        if (body.length() > MAX_BODY_CHARS) {
            throw new IllegalArgumentException("combat frame body exceeds " + MAX_BODY_CHARS + " chars");
        }
        return body;
    }

    public static CoopSharedCombatFrame decodeBody(String body) {
        Objects.requireNonNull(body, "body");
        if (body.length() > MAX_BODY_CHARS) {
            throw new IllegalArgumentException("combat frame body exceeds " + MAX_BODY_CHARS + " chars");
        }
        String[] lines = body.split("\n", -1);
        List<String> header = CoopDelimited.split(lines[0]);
        if (header.size() != 8 || !HEADER.equals(header.get(0))) {
            throw new IllegalArgumentException("invalid shared combat frame header");
        }
        int version = parseInt(header.get(1), "version");
        if (version < 1 || version > VERSION) {
            throw new IllegalArgumentException("unsupported shared combat frame version: " + version);
        }
        String sessionId = requireText(header.get(2), "sessionId");
        String battleId = requireText(header.get(3), "battleId");
        String sourcePlayerId = requireText(header.get(4), "sourcePlayerId");
        long sequence = parseLong(header.get(5), "frameSequence");
        long simulationMillis = parseLong(header.get(6), "simulationMillis");
        int count = parseInt(header.get(7), "entityCount");
        if (count < 0 || count > MAX_ENTITIES) {
            throw new IllegalArgumentException("invalid shared combat entity count: " + count);
        }
        if (lines.length != count + 1) {
            throw new IllegalArgumentException("shared combat entity count mismatch: header=" + count
                    + " actual=" + (lines.length - 1));
        }
        List<EntityState> entities = new ArrayList<>(count);
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isEmpty()) {
                throw new IllegalArgumentException("empty combat entity record at line " + i);
            }
            List<String> fields = CoopDelimited.split(lines[i]);
            int expectedFields = version == 1 ? 15 : (version == 2 ? 19 : 21);
            if (fields.size() != expectedFields || !ENTITY.equals(fields.get(0))) {
                throw new IllegalArgumentException("invalid combat entity record at line " + i + " for version " + version);
            }
            EntityKind kind = parseEnum(EntityKind.class, fields.get(2), "entity kind");
            Side side = parseEnum(Side.class, fields.get(3), "entity side");
            float x = parseFloat(fields.get(6), "x"), y = parseFloat(fields.get(7), "y");
            float vx = parseFloat(fields.get(8), "velocityX"), vy = parseFloat(fields.get(9), "velocityY");
            float facing = parseFloat(fields.get(10), "facing"), angular = parseFloat(fields.get(11), "angularVelocity");
            float hull = parseFloat(fields.get(12), "hullFraction"), flux = parseFloat(fields.get(13), "fluxLevel");
            if (version == 1) {
                entities.add(new EntityState(fields.get(1), kind, side, fields.get(4), fields.get(5),
                        x, y, vx, vy, facing, angular, hull, flux, false, false, CoopShieldType.NONE,
                        facing, 0f, 0f, parseBoolean(fields.get(14), "alive")));
            } else if (version == 2) {
                entities.add(new EntityState(fields.get(1), kind, side, fields.get(4), fields.get(5),
                        x, y, vx, vy, facing, angular, hull, flux, parseFloat(fields.get(14), "shieldFraction"),
                        parseFloat(fields.get(15), "shieldFacing"), parseFloat(fields.get(16), "shieldRadius"),
                        parseFloat(fields.get(17), "shieldArc"), parseBoolean(fields.get(18), "alive")));
            } else {
                entities.add(new EntityState(fields.get(1), kind, side, fields.get(4), fields.get(5),
                        x, y, vx, vy, facing, angular, hull, flux, parseBoolean(fields.get(14), "shieldPresent"),
                        parseBoolean(fields.get(15), "shieldActive"), parseEnum(CoopShieldType.class, fields.get(16), "shield type"),
                        parseFloat(fields.get(17), "shieldFacing"), parseFloat(fields.get(18), "shieldRadius"),
                        parseFloat(fields.get(19), "shieldArc"), parseBoolean(fields.get(20), "alive")));
            }
        }
        return new CoopSharedCombatFrame(sessionId, battleId, sourcePlayerId,
                sequence, simulationMillis, entities);
    }

    private static float finite(float value, String name) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
        return value;
    }

    private static float clampFraction(float value, String name) {
        finite(value, name);
        return Math.max(0f, Math.min(1f, value));
    }

    private static float normalizeAngle(float value) {
        float normalized = value % 360f;
        return normalized < 0f ? normalized + 360f : normalized;
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return normalized;
    }

    private static float parseFloat(String raw, String field) {
        try {
            return Float.parseFloat(raw.trim());
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("invalid combat " + field + ": " + raw, ex);
        }
    }

    private static long parseLong(String raw, String field) {
        try {
            return Long.parseLong(raw.trim());
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("invalid combat " + field + ": " + raw, ex);
        }
    }

    private static int parseInt(String raw, String field) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("invalid combat " + field + ": " + raw, ex);
        }
    }

    private static boolean parseBoolean(String raw, String field) {
        if ("1".equals(raw)) {
            return true;
        }
        if ("0".equals(raw)) {
            return false;
        }
        throw new IllegalArgumentException("invalid combat " + field + ": " + raw);
    }

    private static <T extends Enum<T>> T parseEnum(Class<T> type, String raw, String field) {
        try {
            return Enum.valueOf(type, raw.trim());
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("invalid " + field + ": " + raw, ex);
        }
    }
}
