package coop.combat;

import coop.net.CoopMessages;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Reassembles bounded authority-frame chunks; incomplete, stale, mixed, or unauthenticated frames fail closed. */
public final class CoopCombatAuthorityFrameAssembler {
    public static final long MAX_ASSEMBLY_AGE_MILLIS = 1_500L;
    public static final int MAX_PENDING_FRAMES = 3;
    private static final int MAX_ASSEMBLED_COMPRESSED_BYTES = CoopCombatAuthorityFrameTransfer.MAX_COMPRESSED_BYTES;

    private record Key(String sender, String battleId, long tick) { }
    private static final class Pending {
        final int count;
        final long checksum;
        final long startedAt;
        final byte[][] chunks;
        int received;
        int bytes;
        Pending(CoopCombatAuthorityFrameTransfer.Chunk first, long now) {
            count = first.count(); checksum = first.checksum(); startedAt = now;
            chunks = new byte[count][];
        }
    }

    private final String sessionId;
    private final String battleId;
    private final String expectedAuthorityPlayerId;
    private final LinkedHashMap<Key, Pending> pending = new LinkedHashMap<>();
    private long rejectedChunks;
    private long completedFrames;
    private long lastDecodeMicros;
    private int lastCompressedBytes;
    private boolean lastBinary;

    public CoopCombatAuthorityFrameAssembler(String sessionId, String battleId, String expectedAuthorityPlayerId) {
        this.sessionId = requireText(sessionId, "sessionId");
        this.battleId = requireText(battleId, "battleId");
        this.expectedAuthorityPlayerId = requireText(expectedAuthorityPlayerId, "expectedAuthorityPlayerId");
    }

    public synchronized Optional<CoopCombatAuthorityFrame> accept(String authenticatedSenderId,
                                                                  String body, int envelopeChunk,
                                                                  long receivedAtMillis) {
        return accept(authenticatedSenderId, body, envelopeChunk, -1L, receivedAtMillis);
    }

    public synchronized Optional<CoopCombatAuthorityFrame> accept(String authenticatedSenderId,
                                                                  String body, int envelopeChunk,
                                                                  long envelopeEpoch, long receivedAtMillis) {
        expire(receivedAtMillis);
        if (receivedAtMillis < 0 || !expectedAuthorityPlayerId.equals(authenticatedSenderId)) return reject();
        final CoopCombatAuthorityFrameTransfer.Chunk chunk;
        final String decodedBattle;
        try {
            chunk = CoopCombatAuthorityFrameTransfer.decodeChunk(body, envelopeChunk);
            decodedBattle = CoopCombatAuthorityFrameTransfer.decodeBattleToken(chunk.battleToken());
        } catch (RuntimeException ex) {
            return reject();
        }
        if (!battleId.equals(decodedBattle) || chunk.index() != envelopeChunk
                || (envelopeEpoch >= 0L && chunk.authorityTick() != envelopeEpoch)) return reject();
        Key key = new Key(authenticatedSenderId, decodedBattle, chunk.authorityTick());
        Pending assembly = pending.get(key);
        if (assembly == null) {
            if (pending.size() >= MAX_PENDING_FRAMES) {
                Iterator<Key> iterator = pending.keySet().iterator();
                if (iterator.hasNext()) { iterator.next(); iterator.remove(); }
            }
            assembly = new Pending(chunk, receivedAtMillis);
            pending.put(key, assembly);
        }
        if (assembly.count != chunk.count() || assembly.checksum != chunk.checksum()) {
            pending.remove(key);
            return reject();
        }
        byte[] part = chunk.bytes();
        byte[] previous = assembly.chunks[chunk.index()];
        if (previous != null) {
            if (!Arrays.equals(previous, part)) {
                pending.remove(key);
                return reject();
            }
            return Optional.empty();
        }
        if (assembly.bytes + part.length > MAX_ASSEMBLED_COMPRESSED_BYTES) {
            pending.remove(key);
            return reject();
        }
        assembly.chunks[chunk.index()] = part;
        assembly.bytes += part.length;
        assembly.received++;
        if (assembly.received < assembly.count) return Optional.empty();
        pending.remove(key);

        byte[] compressed = join(assembly);
        if (CoopCombatAuthorityFrameTransfer.checksum(compressed) != assembly.checksum) return reject();
        try {
            long decodeStarted=System.nanoTime();
            byte[] decoded = CoopCombatAuthorityFrameTransfer.decompress(compressed,
                    CoopCombatAuthorityFrame.MAX_BODY_CHARS * 4);
            CoopCombatAuthorityFrame frame = CoopCombatAuthorityFrameBinary.matches(decoded) ? CoopCombatAuthorityFrameBinary.decode(decoded)
                    : CoopCombatAuthorityFrame.decodeBody(new String(decoded, StandardCharsets.UTF_8));
            if (!frame.belongsTo(sessionId, battleId, expectedAuthorityPlayerId)
                    || frame.authorityTick() != chunk.authorityTick()) return reject();
            lastDecodeMicros=(System.nanoTime()-decodeStarted)/1000;
            lastCompressedBytes=compressed.length;lastBinary=CoopCombatAuthorityFrameBinary.matches(decoded);
            completedFrames++;
            return Optional.of(frame);
        } catch (RuntimeException ex) {
            return reject();
        }
    }

    public synchronized void clear() { pending.clear(); }
    public synchronized int pendingFrameCount() { return pending.size(); }
    public synchronized long rejectedChunkCount() { return rejectedChunks; }
    public synchronized String decodeStatistics(){return "decodeUs="+lastDecodeMicros+" compressedBytes="+lastCompressedBytes+" binaryFrame="+lastBinary;}
    public synchronized long completedFrameCount() { return completedFrames; }

    private Optional<CoopCombatAuthorityFrame> reject() { rejectedChunks++; return Optional.empty(); }

    private void expire(long now) {
        if (now < 0) return;
        pending.entrySet().removeIf(entry -> now - entry.getValue().startedAt > MAX_ASSEMBLY_AGE_MILLIS);
    }

    private static byte[] join(Pending pending) {
        byte[] output = new byte[pending.bytes];
        int offset = 0;
        for (byte[] chunk : pending.chunks) {
            if (chunk == null) throw new IllegalStateException("missing combat frame chunk");
            System.arraycopy(chunk, 0, output, offset, chunk.length);
            offset += chunk.length;
        }
        return output;
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        String text = value.trim();
        if (text.isEmpty()) throw new IllegalArgumentException(name + " must not be blank");
        return text;
    }
}
