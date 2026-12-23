package coop.net;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.zip.CRC32;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Fragments complete reliable snapshots without exposing intermediate state to their readers. */
public final class CoopReliableTextParts {
    private static final int RAW_PAYLOAD_BYTES = 64 * 1024 * 1024;
    public static final int MAX_PAYLOAD_BYTES = 128 * 1024 * 1024;
    private static final int PART_BYTES = 384 * 1024;
    private static final String PART_PREFIX = "{\"snapshotPart\":";
    private static final long IDLE_MILLIS = 180_000L;

    private static final class Transfer {
        final long batch;
        final int total;
        final long checksum;
        final int expanded;
        final coop.util.CoopMemoryBuffer bytes = new coop.util.CoopMemoryBuffer(coop.net.CoopReliableTextParts.MAX_PAYLOAD_BYTES+1024*1024);
        long receivedAt;

        Transfer(long batch, int total, long checksum, int expanded, long receivedAt) {
            this.batch = batch;
            this.total = total;
            this.checksum = checksum;
            this.expanded = expanded;
            this.receivedAt = receivedAt;
        }
    }

    private final Map<String, Transfer> pending = new HashMap<>();
    private final Map<String, Long> latest = new HashMap<>();

    public void clear() {
        pending.clear();
        latest.clear();
    }

    public static boolean send(CoopMessages.Message snapshot, LongSupplier nextSequence, Consumer<CoopMessages.Message> send) {
        if (snapshot.payloadJson().length() < 128 * 1024) {
            send.accept(snapshot);
            return true;
        }
        byte[] bytes = snapshot.payloadJson().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_PAYLOAD_BYTES) return false;
        int expanded = 0;
        if (bytes.length > RAW_PAYLOAD_BYTES) {
            var compressed = new coop.util.CoopMemoryBuffer(coop.net.CoopReliableTextParts.MAX_PAYLOAD_BYTES+1024*1024);
            try (var zip = new GZIPOutputStream(compressed)) {
                zip.write(bytes);
            } catch (IOException ex) {
                return false;
            }
            if (compressed.size() < bytes.length) {
                expanded = bytes.length;
                bytes = compressed.toByteArray();
            }
        }
        long checksum = checksum(bytes);
        for (int offset = 0; offset < bytes.length; offset += PART_BYTES) {
            int end = Math.min(offset + PART_BYTES, bytes.length);
            String part = Base64.getEncoder().encodeToString(Arrays.copyOfRange(bytes, offset, end));
            String payload = PART_PREFIX + offset + ",\"batch\":" + snapshot.seq() + ",\"total\":" + bytes.length
                    + ",\"checksum\":" + checksum + ",\"expanded\":" + expanded + ",\"data\":\"" + part + "\"}";
            send.accept(new CoopMessages.Message(snapshot.type(), snapshot.sessionId(),
                    offset == 0 ? snapshot.seq() : nextSequence.getAsLong(), snapshot.sentAtMillis(), payload, snapshot.senderId()));
        }
        return true;
    }

    public static boolean isPart(CoopMessages.Message message) {
        return message.payloadJson().startsWith(PART_PREFIX);
    }

    public CoopMessages.Message accept(String sender, CoopMessages.Message message, long now) {
        pending.values().removeIf(transfer -> now - transfer.receivedAt >= IDLE_MILLIS);
        var transfer = pending.get(sender);
        if (!isPart(message)) {
            // A delayed small snapshot can still be read without cancelling a newer batch.
            if (transfer != null && message.seq() >= transfer.batch) pending.remove(sender);
            latest.merge(sender, message.seq(), Math::max);
            return message;
        }
        var fields = CoopMessages.payload(message);
        long batch = fields.requiredLong("batch"), offset = fields.requiredLong("snapshotPart");
        long total = fields.requiredLong("total"), checksum = fields.requiredLong("checksum");
        long expanded = fields.optionalLong("expanded", 0);
        if (expanded!=0 && (expanded<=RAW_PAYLOAD_BYTES || expanded<=total || expanded>MAX_PAYLOAD_BYTES)) return null;
        if (batch < 0 || total <= 0 || total > MAX_PAYLOAD_BYTES || offset < 0 || offset >= total || offset % PART_BYTES != 0
                || checksum < 0 || checksum > 0xffffffffL || batch <= latest.getOrDefault(sender, -1L)) return null;
        if (offset == 0) {
            if (batch != message.seq() || transfer != null && batch < transfer.batch) return null;
            transfer = new Transfer(batch, (int) total, checksum, (int) expanded, now);
            pending.put(sender, transfer);
        }
        if (transfer == null || transfer.batch != batch || transfer.total != total || transfer.checksum != checksum || transfer.expanded != expanded
                || transfer.bytes.size() != offset) return null;
        String wire = fields.requiredString("data");
        int expected = Math.min(PART_BYTES, (int) (total - offset));
        if (wire.length() != 4 * ((expected + 2) / 3)) return null;
        byte[] part = Base64.getDecoder().decode(wire);
        if (part.length != expected) return null;
        transfer.bytes.writeBytes(part);
        transfer.receivedAt = now;
        if (transfer.bytes.size() != total) return null;
        pending.remove(sender);
        byte[] joined = transfer.bytes.toByteArray();
        if (checksum(joined) != checksum) return null;
        if (expanded!=0) {
            try (var zip = new GZIPInputStream(new ByteArrayInputStream(joined))) {
                joined=zip.readNBytes((int)expanded+1);
                if (joined.length!=expanded) return null;
            } catch (IOException invalid) {
                return null;
            }
        }
        latest.put(sender, batch);
        return new CoopMessages.Message(message.type(), message.sessionId(), batch, message.sentAtMillis(),
                new String(joined, StandardCharsets.UTF_8), message.senderId());
    }

    private static long checksum(byte[] bytes) {
        var sum = new CRC32();
        sum.update(bytes);
        return sum.getValue();
    }
}
