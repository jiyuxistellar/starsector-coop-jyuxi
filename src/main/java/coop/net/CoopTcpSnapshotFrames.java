package coop.net;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Splits a logical snapshot after wire IDs are assigned, without exposing pieces to routing. */
final class CoopTcpSnapshotFrames {
    static final int MAX_SNAPSHOT_BYTES = 8 * 1024 * 1024;
    static final int PART_BYTES = 180 * 1024;
    private static final String PREFIX = "@coop-snapshot/1 ";

    private CoopTcpSnapshotFrames() {}

    static boolean supports(CoopMessages.Type type) {
        return type == CoopMessages.Type.NPC_FLEET_SET || type == CoopMessages.Type.BATTLE_ENTRY
                || type == CoopMessages.Type.GUEST_SNAPSHOT;
    }

    static boolean isPart(String frame) {
        return frame.startsWith(PREFIX);
    }

    static byte[] split(long seq, byte[] frame) {
        String headerPrefix = PREFIX + seq + ' ' + frame.length + ' ';
        int wireLength = 0;
        for (int offset = 0; offset < frame.length; offset += PART_BYTES) {
            int length = Math.min(PART_BYTES, frame.length - offset);
            // ASCII header plus the separator after the offset and the final newline.
            wireLength += headerPrefix.length() + Integer.toString(offset).length() + 2 + base64Length(length);
        }
        ByteBuffer wire = ByteBuffer.allocate(wireLength);
        Base64.Encoder encoder = Base64.getEncoder();
        for (int offset = 0; offset < frame.length; offset += PART_BYTES) {
            int length = Math.min(PART_BYTES, frame.length - offset);
            wire.put((headerPrefix + offset + ' ').getBytes(StandardCharsets.US_ASCII));
            wire.put(encoder.encode(ByteBuffer.wrap(frame, offset, length)));
            wire.put((byte) '\n');
        }
        return wire.array();
    }

    private static int base64Length(int bytes) {
        return ((bytes + 2) / 3) * 4;
    }

    /** One assembly per attached host socket. TCP preserves the order of its pieces. */
    static final class Assembly {
        private long seq;
        private int received;
        private byte[] data;

        CoopMessages.Message accept(String frame) {
            try {
                return append(frame);
            } catch (RuntimeException malformed) {
                clear();
                throw malformed;
            }
        }

        private CoopMessages.Message append(String frame) {
            String[] fields = frame.split(" ", 5);
            if (fields.length != 5) {
                throw new IllegalArgumentException("Missing snapshot frame fields");
            }
            long incomingSeq = Long.parseLong(fields[1]);
            int size = Integer.parseInt(fields[2]);
            int offset = Integer.parseInt(fields[3]);
            if (size <= CoopNetService.MAX_FRAME_BYTES || size > MAX_SNAPSHOT_BYTES
                    || offset < 0 || offset >= size || offset % PART_BYTES != 0) {
                throw new IllegalArgumentException("Invalid snapshot frame size or offset");
            }
            int length = Math.min(PART_BYTES, size - offset);
            if (fields[4].length() != base64Length(length)) {
                throw new IllegalArgumentException("Invalid snapshot frame payload length");
            }
            if (offset != 0 && (data == null || incomingSeq != seq || size != data.length || offset != received)) {
                throw new IllegalArgumentException("Snapshot frame outside its assembly order");
            }
            byte[] bytes = Base64.getDecoder().decode(fields[4]);
            if (bytes.length != length) {
                throw new IllegalArgumentException("Invalid decoded snapshot frame length");
            }
            if (offset == 0) {
                data = new byte[size];
                seq = incomingSeq;
            }
            System.arraycopy(bytes, 0, data, offset, length);
            received = offset + length;
            if (received != size) {
                return null;
            }
            CoopMessages.Message result = CoopMessages.decode(new String(data, StandardCharsets.UTF_8));
            clear();
            if (!supports(result.type()) || result.seq() != incomingSeq) {
                throw new IllegalArgumentException("Unexpected message in snapshot frames");
            }
            return result;
        }

        void clear() {
            data = null;
            received = 0;
        }
    }
}
