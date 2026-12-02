package coop.combat;

import coop.campaign.CoopDelimited;

import java.util.List;
import java.util.Objects;
import java.util.ArrayList;
import java.util.Base64;
import java.nio.charset.StandardCharsets;

/** Versioned, authenticated fleet-command request/result model for future co-op AI command UI. */
public final class CoopFleetCommand {
    private CoopFleetCommand() { }

    public static final int WIRE_VERSION = 1;
    public static final int MAX_BODY_CHARS = 8192;
    public static final int MAX_ID_CHARS = 160;
    public static final int MAX_REASON_CHARS = 256;
    public static final int RESULT_WIRE_VERSION = 2;
    public static final int MAX_MEMBER_DETAILS = 6;

    public enum Action { FULL_ASSAULT, FULL_RETREAT, SEARCH_AND_DESTROY, ENGAGE_TARGET }
    public enum Code { QUEUED, PARTIAL_APPLIED, ENGINE_UNCERTAIN, NO_COMMAND_POINTS, APPLIED, BAD_REQUEST, UNAUTHORIZED, WRONG_SESSION, WRONG_BATTLE, STALE_REVISION,
        OUT_OF_ORDER, BUSY, TARGET_NOT_FOUND, TARGET_NOT_FRIENDLY, TARGET_NOT_HOSTILE,
        PLAYER_SHIP_LOCKED, ENGINE_REJECTED, INTERNAL_ERROR }

    public record Request(String sessionId, String battleId, String playerId, long sequence,
                          long baseRevision, Action action, String controlledEntityId, String targetEntityId) {
        public Request {
            sessionId = id(sessionId, "sessionId");
            battleId = id(battleId, "battleId");
            playerId = id(playerId, "playerId");
            Objects.requireNonNull(action, "action");
            controlledEntityId = optionalId(controlledEntityId, "controlledEntityId");
            targetEntityId = optionalId(targetEntityId, "targetEntityId");
            if (sequence < 1 || baseRevision < 0) throw new IllegalArgumentException("invalid sequence/revision");
            if (action == Action.ENGAGE_TARGET && (controlledEntityId.isBlank() || targetEntityId.isBlank())) {
                throw new IllegalArgumentException("ENGAGE_TARGET requires controlled and target entity ids");
            }
            if (action != Action.ENGAGE_TARGET && (!controlledEntityId.isBlank() || !targetEntityId.isBlank())) {
                throw new IllegalArgumentException("global action must not carry target ids");
            }
        }
        public String encodeBody() {
            return String.join("|", Integer.toString(WIRE_VERSION), CoopDelimited.field(sessionId),
                    CoopDelimited.field(battleId), CoopDelimited.field(playerId), Long.toString(sequence),
                    Long.toString(baseRevision), action.name(), CoopDelimited.field(controlledEntityId),
                    CoopDelimited.field(targetEntityId));
        }
        public static Request decodeBody(String body) {
            List<String> f = fields(body, 9);
            if (integer(f.get(0), "version") != WIRE_VERSION) throw new IllegalArgumentException("unsupported fleet command version");
            return new Request(f.get(1), f.get(2), f.get(3), number(f.get(4), "sequence"),
                    number(f.get(5), "baseRevision"), enumValue(Action.class, f.get(6)), f.get(7), f.get(8));
        }
    }

    public enum MemberCode { APPLIED, NO_COMMAND_POINTS, PAUSED_NOT_EXECUTED, UNCERTAIN }
    public record MemberResult(String entityId, MemberCode code, String reason) {
        public MemberResult {
            entityId = id(entityId, "entityId"); Objects.requireNonNull(code, "code");
            reason = reason == null ? "" : reason;
            if (reason.length() > 96) reason = reason.substring(0, 96);
        }
    }
    public record Result(String sessionId, String battleId, String playerId, long sequence,
                         long revision, Code code, String reason, int totalCount,
                         int appliedCount, int failedCount, List<MemberResult> members) {
        public Result(String sessionId, String battleId, String playerId, long sequence,
                      long revision, Code code, String reason) {
            this(sessionId, battleId, playerId, sequence, revision, code, reason, 0, 0, 0, List.of());
        }
        public Result {
            sessionId = id(sessionId, "sessionId"); battleId = id(battleId, "battleId");
            playerId = id(playerId, "playerId"); Objects.requireNonNull(code, "code");
            reason = reason == null ? "" : reason;
            if (reason.length() > MAX_REASON_CHARS) reason = reason.substring(0, MAX_REASON_CHARS);
            if (sequence < 1 || revision < 0 || totalCount < 0 || totalCount > 4096
                    || appliedCount < 0 || failedCount < 0
                    || (long) appliedCount + failedCount > totalCount)
                throw new IllegalArgumentException("invalid result counts/sequence/revision");
            members = List.copyOf(Objects.requireNonNull(members, "members"));
            if (members.size() > MAX_MEMBER_DETAILS || members.size() > totalCount)
                throw new IllegalArgumentException("too many member results");
            if (code == Code.QUEUED && (appliedCount != 0 || failedCount != 0 || !members.isEmpty()))
                throw new IllegalArgumentException("queued result cannot claim execution");
            if (code != Code.QUEUED && totalCount > 0 && appliedCount + failedCount != totalCount)
                throw new IllegalArgumentException("terminal result counts must sum to total");
            if (code == Code.APPLIED && failedCount != 0)
                throw new IllegalArgumentException("applied result cannot contain failures");
            if (code == Code.PARTIAL_APPLIED && (appliedCount == 0 || failedCount == 0))
                throw new IllegalArgumentException("partial result must contain both success and failure");
            if (code == Code.ENGINE_UNCERTAIN && (appliedCount != 0 || failedCount == 0))
                throw new IllegalArgumentException("uncertain result must contain failures");
        }
        public boolean applied() { return code == Code.APPLIED; }
        public boolean terminal() { return code != Code.QUEUED; }
        public boolean advancesRevision() {
            return code == Code.APPLIED || code == Code.PARTIAL_APPLIED || code == Code.ENGINE_UNCERTAIN;
        }
        public String encodeBody() {
            List<String> details = new ArrayList<>();
            for (MemberResult member : members) details.add(b64(member.entityId()) + "," + member.code().name()
                    + "," + b64(member.reason()));
            return String.join("|", Integer.toString(RESULT_WIRE_VERSION), CoopDelimited.field(sessionId),
                    CoopDelimited.field(battleId), CoopDelimited.field(playerId), Long.toString(sequence),
                    Long.toString(revision), code.name(), CoopDelimited.field(reason), Integer.toString(totalCount),
                    Integer.toString(appliedCount), Integer.toString(failedCount), String.join(";", details));
        }
        public static Result decodeBody(String body) {
            if (body == null || body.length() > MAX_BODY_CHARS) throw new IllegalArgumentException("fleet result too large");
            List<String> f = CoopDelimited.split(body);
            int version = f.isEmpty() ? -1 : integer(f.get(0), "version");
            if (version == WIRE_VERSION && f.size() == 8)
                return new Result(f.get(1), f.get(2), f.get(3), number(f.get(4), "sequence"),
                        number(f.get(5), "revision"), enumValue(Code.class, f.get(6)), f.get(7));
            if (version != RESULT_WIRE_VERSION || f.size() != 12)
                throw new IllegalArgumentException("unsupported fleet result format");
            List<MemberResult> details = new ArrayList<>();
            if (!f.get(11).isEmpty()) {
                String[] entries = f.get(11).split(";", -1);
                if (entries.length > MAX_MEMBER_DETAILS) throw new IllegalArgumentException("too many member details");
                for (String entry : entries) {
                    String[] parts = entry.split(",", -1);
                    if (parts.length != 3) throw new IllegalArgumentException("malformed member detail");
                    details.add(new MemberResult(unb64(parts[0]), enumValue(MemberCode.class, parts[1]), unb64(parts[2])));
                }
            }
            return new Result(f.get(1), f.get(2), f.get(3), number(f.get(4), "sequence"), number(f.get(5), "revision"),
                    enumValue(Code.class, f.get(6)), f.get(7), integer(f.get(8), "total"),
                    integer(f.get(9), "applied"), integer(f.get(10), "failed"), details);
        }
    }
    private static String b64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
    private static String unb64(String text) {
        return new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
    }

    private static List<String> fields(String body, int expected) {
        if (body == null || body.length() > MAX_BODY_CHARS) throw new IllegalArgumentException("fleet command body out of bounds");
        List<String> fields = CoopDelimited.split(body);
        if (fields.size() != expected) throw new IllegalArgumentException("malformed fleet command body");
        return fields;
    }
    private static String id(String raw, String name) {
        if (raw == null || raw.isBlank() || raw.length() > MAX_ID_CHARS || raw.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("invalid " + name);
        }
        return raw;
    }
    private static String optionalId(String raw, String name) {
        String value = raw == null ? "" : raw;
        if (value.length() > MAX_ID_CHARS || value.indexOf('\0') >= 0) throw new IllegalArgumentException("invalid " + name);
        return value;
    }
    private static long number(String raw, String name) {
        try { long n = Long.parseLong(raw); if (n < 0) throw new IllegalArgumentException("negative " + name); return n; }
        catch (NumberFormatException ex) { throw new IllegalArgumentException("invalid " + name, ex); }
    }
    private static int integer(String raw, String name) {
        try { return Integer.parseInt(raw); } catch (NumberFormatException ex) { throw new IllegalArgumentException("invalid " + name, ex); }
    }
    private static <E extends Enum<E>> E enumValue(Class<E> type, String raw) {
        try { return Enum.valueOf(type, raw); } catch (RuntimeException ex) { throw new IllegalArgumentException("invalid " + type.getSimpleName(), ex); }
    }
}
