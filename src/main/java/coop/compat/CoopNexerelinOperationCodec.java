package coop.compat;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Strict, bounded schema for selected Nexerelin invasion/raid Intel read-only snapshots. */
public final class CoopNexerelinOperationCodec {
    private static final int MAGIC = 0x4e584f31; // "NXO1"
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_BODY_BYTES = 32 * 1024;
    public static final int MAX_ENCODED_CHARS = 44 * 1024;

    private CoopNexerelinOperationCodec() { }

    public static String encode(CoopNexerelinOperationSnapshot snapshot) {
        if (snapshot == null) throw new IllegalArgumentException("snapshot is null");
        {
            coop.net.CoopBinaryBuffer.Writer bytes = new coop.net.CoopBinaryBuffer.Writer(MAX_BODY_BYTES);
            try (coop.net.CoopBinaryBuffer.Writer out = bytes) {
                out.writeInt(MAGIC);
                out.writeShort(SCHEMA_VERSION);
                out.writeLong(snapshot.authorityTick());
                out.writeShort(snapshot.operations().size());
                for (CoopNexerelinOperationSnapshot.Operation operation : snapshot.operations()) {
                    out.writeUTF(operation.eventId());
                    out.writeByte(operation.kind().ordinal());
                    out.writeUTF(operation.operationType());
                    out.writeUTF(operation.name());
                    out.writeUTF(operation.factionId());
                    out.writeUTF(operation.targetFactionId());
                    out.writeUTF(operation.sourceMarketId());
                    out.writeUTF(operation.sourceMarketName());
                    out.writeUTF(operation.targetMarketId());
                    out.writeUTF(operation.targetMarketName());
                    out.writeByte(operation.status().ordinal());
                    out.writeUTF(operation.outcome());
                    out.writeInt(operation.currentStage());
                    out.writeBoolean(operation.etaDays() != null);
                    if (operation.etaDays() != null) out.writeFloat(operation.etaDays());
                    out.writeBoolean(operation.raidStrength() != null);
                    if (operation.raidStrength() != null) out.writeFloat(operation.raidStrength());
                }
            }
            byte[] raw = bytes.toByteArray();
            if (raw.length > MAX_BODY_BYTES) throw new IllegalArgumentException("encoded operation snapshot exceeds size cap");
            String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            if (encoded.length() > MAX_ENCODED_CHARS) throw new IllegalArgumentException("encoded operation snapshot exceeds wire cap");
            return encoded;
        }
    }

    public static CoopNexerelinOperationSnapshot decode(String encoded) {
        if (encoded == null || encoded.isEmpty() || encoded.length() > MAX_ENCODED_CHARS) {
            throw new IllegalArgumentException("operation snapshot body is blank or too large");
        }
        final byte[] raw;
        try {
            raw = Base64.getUrlDecoder().decode(encoded);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("operation snapshot body is not base64url", ex);
        }
        if (raw.length == 0 || raw.length > MAX_BODY_BYTES) throw new IllegalArgumentException("operation snapshot exceeds byte cap");
        try (coop.net.CoopBinaryBuffer.Reader in = new coop.net.CoopBinaryBuffer.Reader(raw)) {
            if (in.readInt() != MAGIC) throw new IllegalArgumentException("wrong operation snapshot magic");
            int schema = in.readUnsignedShort();
            if (schema != SCHEMA_VERSION) throw new IllegalArgumentException("unsupported operation schema " + schema);
            long tick = in.readLong();
            if (tick < 0) throw new IllegalArgumentException("negative authority tick");
            int count = in.readUnsignedShort();
            if (count > CoopNexerelinOperationSnapshot.MAX_OPERATIONS) throw new IllegalArgumentException("too many operations");
            List<CoopNexerelinOperationSnapshot.Operation> operations = new ArrayList<>(count);
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < count; i++) {
                String eventId = in.readUTF();
                int kindOrdinal = in.readUnsignedByte();
                if (kindOrdinal >= CoopNexerelinOperationSnapshot.Kind.values().length) {
                    throw new IllegalArgumentException("invalid operation kind");
                }
                String operationType = in.readUTF();
                String name = in.readUTF();
                String factionId = in.readUTF();
                String targetFactionId = in.readUTF();
                String sourceMarketId = in.readUTF();
                String sourceMarketName = in.readUTF();
                String targetMarketId = in.readUTF();
                String targetMarketName = in.readUTF();
                int statusOrdinal = in.readUnsignedByte();
                if (statusOrdinal >= CoopNexerelinOperationSnapshot.Status.values().length) {
                    throw new IllegalArgumentException("invalid operation status");
                }
                String outcome = in.readUTF();
                int currentStage = in.readInt();
                Float etaDays = in.readBoolean() ? in.readFloat() : null;
                Float raidStrength = in.readBoolean() ? in.readFloat() : null;
                if (!ids.add(eventId)) throw new IllegalArgumentException("duplicate operation event id");
                operations.add(new CoopNexerelinOperationSnapshot.Operation(eventId,
                        CoopNexerelinOperationSnapshot.Kind.values()[kindOrdinal], operationType, name,
                        factionId, targetFactionId, sourceMarketId, sourceMarketName, targetMarketId,
                        targetMarketName, CoopNexerelinOperationSnapshot.Status.values()[statusOrdinal],
                        outcome, currentStage, etaDays, raidStrength));
            }
            if (in.available() != 0) throw new IllegalArgumentException("trailing bytes in operation snapshot");
            return new CoopNexerelinOperationSnapshot(tick, operations);
        }
    }
}
