package coop.compat;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Bounded deterministic binary codec for the low-rate D11 diplomacy snapshot carried inside JSON. */
public final class CoopNexerelinDiplomacyCodec {
    private static final int MAGIC = 0x4e584431; // "NXD1"
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_BODY_BYTES = 32 * 1024;
    public static final int MAX_ENCODED_CHARS = 44 * 1024;

    private CoopNexerelinDiplomacyCodec() { }

    public static String encode(CoopNexerelinDiplomacySnapshot snapshot) {
        if (snapshot == null) throw new IllegalArgumentException("snapshot is null");
        {
            coop.net.CoopBinaryBuffer.Writer bytes = new coop.net.CoopBinaryBuffer.Writer(MAX_BODY_BYTES);
            try (coop.net.CoopBinaryBuffer.Writer out = bytes) {
                out.writeInt(MAGIC);
                out.writeShort(SCHEMA_VERSION);
                out.writeLong(snapshot.authorityTick());
                out.writeShort(snapshot.alliances().size());
                for (CoopNexerelinDiplomacySnapshot.Alliance alliance : snapshot.alliances()) {
                    out.writeUTF(alliance.id());
                    out.writeUTF(alliance.name());
                    out.writeUTF(alliance.alignment());
                    out.writeShort(alliance.members().size());
                    for (String member : alliance.members()) out.writeUTF(member);
                }
                out.writeShort(snapshot.factions().size());
                for (CoopNexerelinDiplomacySnapshot.FactionMetrics metrics : snapshot.factions().values()) {
                    out.writeUTF(metrics.factionId());
                    out.writeBoolean(metrics.warWeariness() != null);
                    if (metrics.warWeariness() != null) out.writeFloat(metrics.warWeariness());
                    out.writeBoolean(metrics.badboy() != null);
                    if (metrics.badboy() != null) out.writeFloat(metrics.badboy());
                }
            }
            byte[] raw = bytes.toByteArray();
            if (raw.length > MAX_BODY_BYTES) throw new IllegalArgumentException("encoded snapshot exceeds size cap");
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        }
    }

    public static CoopNexerelinDiplomacySnapshot decode(String encoded) {
        if (encoded == null || encoded.isEmpty() || encoded.length() > MAX_ENCODED_CHARS) {
            throw new IllegalArgumentException("snapshot body is blank or too large");
        }
        final byte[] raw;
        try {
            raw = Base64.getUrlDecoder().decode(encoded);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("snapshot body is not base64url", ex);
        }
        if (raw.length == 0 || raw.length > MAX_BODY_BYTES) {
            throw new IllegalArgumentException("snapshot body exceeds byte cap");
        }
        try (coop.net.CoopBinaryBuffer.Reader in = new coop.net.CoopBinaryBuffer.Reader(raw)) {
            if (in.readInt() != MAGIC) throw new IllegalArgumentException("wrong diplomacy snapshot magic");
            int schema = in.readUnsignedShort();
            if (schema != SCHEMA_VERSION) throw new IllegalArgumentException("unsupported diplomacy schema " + schema);
            long tick = in.readLong();
            if (tick < 0) throw new IllegalArgumentException("negative authority tick");

            int allianceCount = in.readUnsignedShort();
            if (allianceCount > CoopNexerelinDiplomacySnapshot.MAX_ALLIANCES) {
                throw new IllegalArgumentException("too many alliances");
            }
            var alliances = new java.util.ArrayList<CoopNexerelinDiplomacySnapshot.Alliance>(allianceCount);
            Set<String> allianceIds = new LinkedHashSet<>();
            for (int i = 0; i < allianceCount; i++) {
                String id = in.readUTF();
                String name = in.readUTF();
                String alignment = in.readUTF();
                int memberCount = in.readUnsignedShort();
                if (memberCount > CoopNexerelinDiplomacySnapshot.MAX_MEMBERS_PER_ALLIANCE) {
                    throw new IllegalArgumentException("too many members in alliance");
                }
                var members = new java.util.ArrayList<String>(memberCount);
                Set<String> seenMembers = new LinkedHashSet<>();
                for (int j = 0; j < memberCount; j++) {
                    String member = in.readUTF();
                    if (!seenMembers.add(member)) throw new IllegalArgumentException("duplicate alliance member");
                    members.add(member);
                }
                if (!allianceIds.add(id)) throw new IllegalArgumentException("duplicate alliance id");
                alliances.add(new CoopNexerelinDiplomacySnapshot.Alliance(id, name, alignment, members));
            }

            int factionCount = in.readUnsignedShort();
            if (factionCount > CoopNexerelinDiplomacySnapshot.MAX_FACTIONS) {
                throw new IllegalArgumentException("too many factions");
            }
            Map<String, CoopNexerelinDiplomacySnapshot.FactionMetrics> factions = new LinkedHashMap<>();
            for (int i = 0; i < factionCount; i++) {
                String id = in.readUTF();
                Float weariness = in.readBoolean() ? in.readFloat() : null;
                Float badboy = in.readBoolean() ? in.readFloat() : null;
                if (factions.putIfAbsent(id,
                        new CoopNexerelinDiplomacySnapshot.FactionMetrics(id, weariness, badboy)) != null) {
                    throw new IllegalArgumentException("duplicate faction id");
                }
            }
            if (in.available() != 0) throw new IllegalArgumentException("trailing bytes in diplomacy snapshot");
            return new CoopNexerelinDiplomacySnapshot(tick, alliances, factions);
        }
    }
}
