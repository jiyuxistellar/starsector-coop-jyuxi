package coop.net;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** Socket-local flow control for large authoritative NPC rosters. Credits refer to logical bytes. */
final class CoopTcpRosterStream {
    static final String PART = "@coop-roster/2 ";
    static final String CREDIT = "@coop-roster-credit/2 ";
    static final int PART_BYTES = 64 * 1024;
    static final int MIN_BYTES = 2 * PART_BYTES;
    private static final int WINDOW_BYTES = 2 * PART_BYTES;
    private static final long CREDIT_TIMEOUT_MS = 10_000;

    private boolean supported;
    private CoopMessages.Message sending;
    private byte[] outbound;
    private int sent;
    private int acknowledged;
    private long lastProgress;
    private byte[] inbound;
    private int received;
    private long inboundSeq;
    private ByteBuffer receipt;

    void enable() { supported = true; }
    boolean sending() { return sending != null; }
    boolean busy() { return sending() || receipt != null; }
    long bytesLeft() { return sending() ? outbound.length - acknowledged : 0; }

    boolean start(CoopMessages.Message message, byte[] frame, long now) {
        if (!supported || message.type() != CoopMessages.Type.NPC_FLEET_SET || sending()
                || frame.length < MIN_BYTES || frame.length > CoopTcpSnapshotFrames.MAX_SNAPSHOT_BYTES) return false;
        sending = message;
        outbound = frame;
        sent = acknowledged = 0;
        lastProgress = now;
        return true;
    }

    ByteBuffer takeNext(boolean allowData, long now) {
        if (receipt != null) {
            ByteBuffer next = receipt;
            receipt = null;
            return next;
        }
        if (!allowData || !sending() || sent == outbound.length || sent - acknowledged >= WINDOW_BYTES) return null;
        int length = Math.min(PART_BYTES, outbound.length - sent);
        ByteBuffer wire = encodePart(sending.seq(), outbound, sent, length);
        if (sent == acknowledged) lastProgress = now;
        sent += length;
        return wire;
    }

    void credit(String line, long now) {
        if (!sending()) return;
        String[] fields = line.split(" ", 3);
        if (fields.length != 3 || Long.parseLong(fields[1]) != sending.seq()) return;
        int offset = Integer.parseInt(fields[2]);
        if (offset <= acknowledged || offset > sent || (offset != outbound.length && offset % PART_BYTES != 0)) return;
        acknowledged = offset;
        lastProgress = now;
        if (offset == outbound.length) clearSender();
    }

    /** If a peer ceases to grant credit, send one complete legacy frame on the same connection. */
    CoopMessages.Message fallbackIfStalled(long now) {
        if (!sending() || sent == acknowledged || now - lastProgress < CREDIT_TIMEOUT_MS) return null;
        supported = false;
        return clearSender();
    }

    private CoopMessages.Message clearSender() {
        var previous = sending;
        sending = null;
        outbound = null;
        return previous;
    }

    CoopMessages.Message reset() {
        supported = false;
        clearReceiver();
        return clearSender();
    }

    void clearReceiver() {
        inbound = null;
        received = 0;
        receipt = null;
    }

    CoopMessages.Message accept(String line) {
        try {
            return acceptPart(line);
        } catch (RuntimeException invalid) {
            clearReceiver();
            throw invalid;
        }
    }

    private CoopMessages.Message acceptPart(String line) {
        String[] fields = line.split(" ", 6);
        if (fields.length != 6) throw new IllegalArgumentException("Incomplete roster frame");
        long seq = Long.parseLong(fields[1]);
        int size = Integer.parseInt(fields[2]);
        int offset = Integer.parseInt(fields[3]);
        if (size < MIN_BYTES || size > CoopTcpSnapshotFrames.MAX_SNAPSHOT_BYTES || offset < 0
                || offset >= size || offset % PART_BYTES != 0) throw new IllegalArgumentException("Invalid roster bounds");
        if (offset != 0 && (inbound == null || seq != inboundSeq || size != inbound.length || offset != received))
            throw new IllegalArgumentException("Roster part out of sequence");
        int length = Math.min(PART_BYTES, size - offset);
        if (fields[5].length() > (length + 2) / 3 * 4) throw new IllegalArgumentException("Roster part too long");
        byte[] bytes = Base64.getDecoder().decode(fields[5]);
        byte[] part = switch (fields[4]) {
            case "z" -> inflatePart(bytes, length);
            case "r" -> bytes;
            default -> throw new IllegalArgumentException("Unknown roster encoding");
        };
        if (part.length != length) throw new IllegalArgumentException("Invalid roster part length");
        if (offset == 0) {
            inbound = new byte[size];
            inboundSeq = seq;
        }
        System.arraycopy(part, 0, inbound, offset, length);
        received = offset + length;
        CoopMessages.Message message = null;
        if (received == size) {
            message = CoopMessages.decode(new String(inbound, StandardCharsets.UTF_8));
            if (message.type() != CoopMessages.Type.NPC_FLEET_SET || message.seq() != seq)
                throw new IllegalArgumentException("Unexpected roster envelope");
            inbound = null;
        }
        receipt = ascii(CREDIT + seq + " " + received + "\n");
        return message;
    }

    private static ByteBuffer encodePart(long seq, byte[] frame, int offset, int length) {
        // One bounded attempt per piece. High-entropy parts use raw bytes if compression saves little.
        byte[] compressed = new byte[length - length / 16];
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            deflater.setInput(frame, offset, length);
            deflater.finish();
            int count = deflater.deflate(compressed);
            boolean zipped = deflater.finished();
            ByteBuffer data = zipped ? ByteBuffer.wrap(compressed, 0, count) : ByteBuffer.wrap(frame, offset, length);
            ByteBuffer header = ascii(PART + seq + " " + frame.length + " " + offset + (zipped ? " z " : " r "));
            ByteBuffer body = Base64.getEncoder().encode(data);
            ByteBuffer line = ByteBuffer.allocate(header.remaining() + body.remaining() + 1);
            return line.put(header).put(body).put((byte)'\n').flip();
        } finally {
            deflater.end();
        }
    }

    private static byte[] inflatePart(byte[] bytes, int length) {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(bytes);
            byte[] output = new byte[length];
            int written = inflater.inflate(output);
            if (written != length || !inflater.finished() || inflater.getRemaining() != 0)
                throw new IllegalArgumentException("Invalid compressed roster part");
            return output;
        } catch (DataFormatException ex) {
            throw new IllegalArgumentException("Invalid roster data", ex);
        } finally {
            inflater.end();
        }
    }

    private static ByteBuffer ascii(String text) {
        return ByteBuffer.wrap(text.getBytes(StandardCharsets.US_ASCII));
    }
}
