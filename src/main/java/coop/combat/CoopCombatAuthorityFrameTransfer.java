package coop.combat;

import coop.net.CoopMessages;
import coop.net.CoopNetService;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import java.util.zip.DataFormatException;
import java.util.Arrays;

/** Bounded compression and MTU-safe fragmentation for host-authoritative combat snapshots. */
public final class CoopCombatAuthorityFrameTransfer {
    private static final String PREFIX = "CAF1";
    /** 700 raw bytes -> at most 936 Base64 characters, leaving room for the envelope. */
    public static final int BINARY_CHUNK_BYTES = 700;
    public static final int MAX_COMPRESSED_BYTES = BINARY_CHUNK_BYTES * CoopMessages.MAX_DATAGRAM_CHUNKS;

    private CoopCombatAuthorityFrameTransfer() { }

    public record Chunk(String battleToken, long authorityTick, int index, int count,
                        long checksum, byte[] bytes) {
        public Chunk {
            battleToken = requireText(battleToken, "battleToken");
            if (authorityTick < 0 || index < 0 || count < 1 || count > CoopMessages.MAX_DATAGRAM_CHUNKS
                    || index >= count || checksum < 0) {
                throw new IllegalArgumentException("invalid combat frame chunk metadata");
            }
            bytes = bytes == null ? new byte[0] : bytes.clone();
            if (bytes.length > BINARY_CHUNK_BYTES) throw new IllegalArgumentException("combat frame chunk too large");
        }
        @Override public byte[] bytes() { return bytes.clone(); }
    }

    public static List<String> encodeDatagrams(CoopCombatAuthorityFrame frame, String sessionToken,
                                                String senderToken, long sentAtMillis) {
        return encodeDatagrams(frame,sessionToken,senderToken,sentAtMillis,true);
    }

    static List<String> encodeDatagrams(CoopCombatAuthorityFrame frame,String sessionToken,
            String senderToken,long sentAtMillis,boolean binary) {
        Objects.requireNonNull(frame, "frame");
        if (sentAtMillis < 0) throw new IllegalArgumentException("sentAtMillis must be non-negative");
        byte[] compressed = compress(binary?CoopCombatAuthorityFrameBinary.encode(frame):frame.encodeBody().getBytes(StandardCharsets.UTF_8));
        if (compressed.length == 0 || compressed.length > MAX_COMPRESSED_BYTES) {
            throw new IllegalArgumentException("compressed combat frame exceeds transfer budget: " + compressed.length);
        }
        int count = (compressed.length + BINARY_CHUNK_BYTES - 1) / BINARY_CHUNK_BYTES;
        if (count > CoopMessages.MAX_DATAGRAM_CHUNKS) throw new IllegalArgumentException("combat frame needs too many datagrams");
        long checksum = checksum(compressed);
        String battleToken = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(frame.battleId().getBytes(StandardCharsets.UTF_8));
        List<String> result = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            int start = index * BINARY_CHUNK_BYTES;
            int end = Math.min(compressed.length, start + BINARY_CHUNK_BYTES);
            byte[] part = java.util.Arrays.copyOfRange(compressed, start, end);
            String body = PREFIX + '|' + battleToken + '|' + frame.authorityTick() + '|' + index + '|'
                    + count + '|' + Long.toHexString(checksum) + '|'
                    + Base64.getEncoder().withoutPadding().encodeToString(part);
            String datagram = CoopMessages.datagram(sessionToken, senderToken,
                    CoopMessages.Type.COMBAT_AUTHORITY_FRAME, frame.authorityTick(), sentAtMillis, index, body);
            if (CoopMessages.utf8Length(datagram) > CoopNetService.MAX_DATAGRAM_BYTES) {
                throw new IllegalArgumentException("combat authority chunk exceeds UDP datagram cap");
            }
            result.add(datagram);
        }
        return List.copyOf(result);
    }

    public static Chunk decodeChunk(String body, int envelopeChunk) {
        if (body == null || body.length() > 2_000) throw new IllegalArgumentException("invalid combat frame chunk body size");
        String[] fields = body.split("\\|", 7);
        if (fields.length != 7 || !PREFIX.equals(fields[0])) throw new IllegalArgumentException("invalid combat frame chunk header");
        try {
            String battleToken = fields[1];
            long tick = Long.parseLong(fields[2]);
            int index = Integer.parseInt(fields[3]);
            int count = Integer.parseInt(fields[4]);
            long checksum = Long.parseUnsignedLong(fields[5], 16);
            if (index != envelopeChunk) throw new IllegalArgumentException("combat chunk index/envelope mismatch");
            byte[] part = Base64.getDecoder().decode(fields[6]);
            return new Chunk(battleToken, tick, index, count, checksum, part);
        } catch (RuntimeException ex) {
            if (ex instanceof IllegalArgumentException && "combat chunk index/envelope mismatch".equals(ex.getMessage())) throw ex;
            throw new IllegalArgumentException("malformed combat frame chunk", ex);
        }
    }

    static byte[] decompress(byte[] compressed, int maxOutputBytes) {
        Objects.requireNonNull(compressed, "compressed");
        if (compressed.length == 0 || compressed.length > MAX_COMPRESSED_BYTES) {
            throw new IllegalArgumentException("compressed combat frame outside safe bounds");
        }
        if (maxOutputBytes <= 0 || maxOutputBytes > CoopCombatAuthorityFrame.MAX_BODY_CHARS * 4)
            throw new IllegalArgumentException("invalid decompression cap");
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed);
            byte[] output = new byte[Math.min(maxOutputBytes + 1,8192)];
            int size = 0;
            while (!inflater.finished()) {
                if(size==output.length) {
                    if(size>maxOutputBytes)throw new IllegalArgumentException("decompressed combat frame exceeds cap");
                    output=Arrays.copyOf(output,Math.min(maxOutputBytes+1,output.length*2));
                }
                int n = inflater.inflate(output, size, output.length - size);
                size += n;
                if (size > maxOutputBytes) throw new IllegalArgumentException("decompressed combat frame exceeds cap");
                if (n == 0 && !inflater.finished()) throw new IllegalArgumentException("truncated or dictionary combat frame");
            }
            if (inflater.getRemaining() != 0) throw new IllegalArgumentException("trailing compressed data");
            return Arrays.copyOf(output, size);
        } catch (DataFormatException ex) {
            throw new IllegalArgumentException("invalid compressed combat frame", ex);
        } finally { inflater.end(); }
    }

    static long checksum(byte[] bytes) {
        CRC32 crc = new CRC32();
        crc.update(bytes);
        return crc.getValue();
    }

    static byte[] compress(byte[] body) {
        Objects.requireNonNull(body, "body");
        if (body.length > CoopCombatAuthorityFrame.MAX_BODY_CHARS*4)
            throw new IllegalArgumentException("combat frame body exceeds model cap");
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            deflater.setInput(body);
            deflater.finish();
            byte[] output = new byte[MAX_COMPRESSED_BYTES + 1];
            int size = 0;
            while (!deflater.finished()) {
                int n = deflater.deflate(output, size, output.length - size);
                size += n;
                if (size > MAX_COMPRESSED_BYTES || (n == 0 && !deflater.finished()))
                    throw new IllegalArgumentException("compressed combat frame exceeds cap");
            }
            return Arrays.copyOf(output, size);
        } finally { deflater.end(); }
    }

    static String decodeBattleToken(String token) {
        try {
            String battle = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            return requireText(battle, "battleId");
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("invalid battle token in combat chunk", ex);
        }
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        String trimmed = value.trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException(name + " must not be blank");
        return trimmed;
    }
}
