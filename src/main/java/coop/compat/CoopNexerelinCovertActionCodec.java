package coop.compat;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Strict bounded wire schema for read-only Nexerelin covert-action snapshots. */
public final class CoopNexerelinCovertActionCodec {
    private static final int MAGIC = 0x4e584341; // NXCA
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_BODY_BYTES = 24 * 1024;
    public static final int MAX_ENCODED_CHARS = 33 * 1024;

    private CoopNexerelinCovertActionCodec() { }

    public static String encode(CoopNexerelinCovertActionSnapshot snapshot) {
        if (snapshot == null) throw new IllegalArgumentException("snapshot is null");
        {
            coop.net.CoopBinaryBuffer.Writer bytes = new coop.net.CoopBinaryBuffer.Writer(MAX_BODY_BYTES);
            try (coop.net.CoopBinaryBuffer.Writer out = bytes) {
                out.writeInt(MAGIC);
                out.writeShort(SCHEMA_VERSION);
                out.writeLong(snapshot.authorityTick());
                out.writeShort(snapshot.actions().size());
                for (CoopNexerelinCovertActionSnapshot.Action action : snapshot.actions()) {
                    out.writeUTF(action.eventId());
                    out.writeUTF(action.definitionId());
                    out.writeUTF(action.actionName());
                    out.writeUTF(action.displayName());
                    out.writeUTF(action.marketId());
                    out.writeUTF(action.marketName());
                    out.writeUTF(action.agentFactionId());
                    out.writeUTF(action.agentFactionName());
                    out.writeUTF(action.targetFactionId());
                    out.writeUTF(action.targetFactionName());
                    out.writeUTF(action.thirdFactionId());
                    out.writeUTF(action.thirdFactionName());
                    out.writeByte(action.lifecycle().ordinal());
                    out.writeUTF(action.actionStatus());
                    out.writeUTF(action.result());
                    out.writeInt(action.level());
                    out.writeInt(action.cost());
                    out.writeFloat(action.timeNeededDays());
                    out.writeFloat(action.remainingDays());
                    out.writeBoolean(action.playerInvolved());
                }
            }
            byte[] raw = bytes.toByteArray();
            if (raw.length > MAX_BODY_BYTES) throw new IllegalArgumentException("covert action snapshot exceeds byte cap");
            String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            if (encoded.length() > MAX_ENCODED_CHARS) throw new IllegalArgumentException("covert action snapshot exceeds wire cap");
            return encoded;
        }
    }

    public static CoopNexerelinCovertActionSnapshot decode(String encoded) {
        if (encoded == null || encoded.isBlank() || encoded.length() > MAX_ENCODED_CHARS) {
            throw new IllegalArgumentException("covert action snapshot body is blank or too large");
        }
        final byte[] raw;
        try { raw = Base64.getUrlDecoder().decode(encoded); }
        catch (IllegalArgumentException ex) { throw new IllegalArgumentException("not base64url", ex); }
        if (raw.length == 0 || raw.length > MAX_BODY_BYTES) throw new IllegalArgumentException("covert action snapshot exceeds byte cap");
        try (coop.net.CoopBinaryBuffer.Reader in = new coop.net.CoopBinaryBuffer.Reader(raw)) {
            if (in.readInt() != MAGIC) throw new IllegalArgumentException("wrong covert action snapshot magic");
            int schema = in.readUnsignedShort();
            if (schema != SCHEMA_VERSION) throw new IllegalArgumentException("unsupported covert action schema " + schema);
            long tick = in.readLong();
            if (tick < 0) throw new IllegalArgumentException("negative authority tick");
            int count = in.readUnsignedShort();
            if (count > CoopNexerelinCovertActionSnapshot.MAX_ACTIONS) throw new IllegalArgumentException("too many covert actions");
            List<CoopNexerelinCovertActionSnapshot.Action> actions = new ArrayList<>(count);
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < count; i++) {
                String eventId = in.readUTF();
                String definitionId = in.readUTF();
                String actionName = in.readUTF();
                String displayName = in.readUTF();
                String marketId = in.readUTF();
                String marketName = in.readUTF();
                String agentFactionId = in.readUTF();
                String agentFactionName = in.readUTF();
                String targetFactionId = in.readUTF();
                String targetFactionName = in.readUTF();
                String thirdFactionId = in.readUTF();
                String thirdFactionName = in.readUTF();
                int lifecycle = in.readUnsignedByte();
                if (lifecycle >= CoopNexerelinCovertActionSnapshot.Lifecycle.values().length) {
                    throw new IllegalArgumentException("invalid covert action lifecycle");
                }
                String actionStatus = in.readUTF();
                String result = in.readUTF();
                int level = in.readInt();
                int cost = in.readInt();
                float timeNeededDays = in.readFloat();
                float remainingDays = in.readFloat();
                boolean playerInvolved = in.readBoolean();
                if (!ids.add(eventId)) throw new IllegalArgumentException("duplicate covert action event id");
                actions.add(new CoopNexerelinCovertActionSnapshot.Action(eventId, definitionId, actionName,
                        displayName, marketId, marketName, agentFactionId, agentFactionName,
                        targetFactionId, targetFactionName, thirdFactionId, thirdFactionName,
                        CoopNexerelinCovertActionSnapshot.Lifecycle.values()[lifecycle], actionStatus,
                        result, level, cost, timeNeededDays, remainingDays, playerInvolved));
            }
            if (in.available() != 0) throw new IllegalArgumentException("trailing bytes");
            return new CoopNexerelinCovertActionSnapshot(tick, actions);
        }
    }
}
