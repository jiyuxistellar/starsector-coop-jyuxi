package coop.compat;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Strict, bounded wire schema for read-only Nexerelin ground-battle summaries. */
public final class CoopNexerelinGroundBattleCodec {
    private static final int MAGIC = 0x4e584742; // NXGB
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_BODY_BYTES = 16 * 1024;
    public static final int MAX_ENCODED_CHARS = 22 * 1024;

    private CoopNexerelinGroundBattleCodec() { }

    public static String encode(CoopNexerelinGroundBattleSnapshot snapshot) {
        if (snapshot == null) throw new IllegalArgumentException("snapshot is null");
        {
            coop.net.CoopBinaryBuffer.Writer bytes = new coop.net.CoopBinaryBuffer.Writer(MAX_BODY_BYTES);
            try (coop.net.CoopBinaryBuffer.Writer out = bytes) {
                out.writeInt(MAGIC);
                out.writeShort(SCHEMA_VERSION);
                out.writeLong(snapshot.authorityTick());
                out.writeShort(snapshot.battles().size());
                for (CoopNexerelinGroundBattleSnapshot.Battle battle : snapshot.battles()) {
                    out.writeUTF(battle.eventId());
                    out.writeUTF(battle.marketId());
                    out.writeUTF(battle.marketName());
                    out.writeUTF(battle.attackerFactionId());
                    out.writeUTF(battle.attackerFactionName());
                    out.writeUTF(battle.defenderFactionId());
                    out.writeUTF(battle.defenderFactionName());
                    out.writeByte(battle.status().ordinal());
                    out.writeUTF(battle.outcome());
                    out.writeInt(battle.turnNumber());
                    out.writeBoolean(battle.resolving());
                    out.writeInt(battle.attackerUnitCount());
                    out.writeInt(battle.attackerDeployedUnitCount());
                    out.writeInt(battle.defenderUnitCount());
                    out.writeInt(battle.defenderDeployedUnitCount());
                    out.writeBoolean(battle.attackerStrength() != null);
                    if (battle.attackerStrength() != null) out.writeFloat(battle.attackerStrength());
                    out.writeBoolean(battle.defenderStrength() != null);
                    if (battle.defenderStrength() != null) out.writeFloat(battle.defenderStrength());
                }
            }
            byte[] raw = bytes.toByteArray();
            if (raw.length > MAX_BODY_BYTES) throw new IllegalArgumentException("ground battle snapshot exceeds byte cap");
            String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            if (encoded.length() > MAX_ENCODED_CHARS) throw new IllegalArgumentException("ground battle snapshot exceeds wire cap");
            return encoded;
        }
    }

    public static CoopNexerelinGroundBattleSnapshot decode(String encoded) {
        if (encoded == null || encoded.isBlank() || encoded.length() > MAX_ENCODED_CHARS) {
            throw new IllegalArgumentException("ground battle snapshot body is blank or too large");
        }
        final byte[] raw;
        try { raw = Base64.getUrlDecoder().decode(encoded); }
        catch (IllegalArgumentException ex) { throw new IllegalArgumentException("not base64url", ex); }
        if (raw.length == 0 || raw.length > MAX_BODY_BYTES) throw new IllegalArgumentException("ground battle snapshot exceeds byte cap");
        try (coop.net.CoopBinaryBuffer.Reader in = new coop.net.CoopBinaryBuffer.Reader(raw)) {
            if (in.readInt() != MAGIC) throw new IllegalArgumentException("wrong ground battle snapshot magic");
            int schema = in.readUnsignedShort();
            if (schema != SCHEMA_VERSION) throw new IllegalArgumentException("unsupported ground battle schema " + schema);
            long tick = in.readLong();
            if (tick < 0) throw new IllegalArgumentException("negative authority tick");
            int count = in.readUnsignedShort();
            if (count > CoopNexerelinGroundBattleSnapshot.MAX_BATTLES) throw new IllegalArgumentException("too many ground battles");
            List<CoopNexerelinGroundBattleSnapshot.Battle> battles = new ArrayList<>(count);
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < count; i++) {
                String eventId = in.readUTF();
                String marketId = in.readUTF();
                String marketName = in.readUTF();
                String attackerFactionId = in.readUTF();
                String attackerFactionName = in.readUTF();
                String defenderFactionId = in.readUTF();
                String defenderFactionName = in.readUTF();
                int statusOrdinal = in.readUnsignedByte();
                if (statusOrdinal >= CoopNexerelinGroundBattleSnapshot.Status.values().length) {
                    throw new IllegalArgumentException("invalid ground battle status");
                }
                String outcome = in.readUTF();
                int turnNumber = in.readInt();
                boolean resolving = in.readBoolean();
                int attackerUnits = in.readInt();
                int attackerDeployed = in.readInt();
                int defenderUnits = in.readInt();
                int defenderDeployed = in.readInt();
                Float attackerStrength = in.readBoolean() ? in.readFloat() : null;
                Float defenderStrength = in.readBoolean() ? in.readFloat() : null;
                if (!ids.add(eventId)) throw new IllegalArgumentException("duplicate ground battle event id");
                battles.add(new CoopNexerelinGroundBattleSnapshot.Battle(eventId, marketId, marketName,
                        attackerFactionId, attackerFactionName, defenderFactionId, defenderFactionName,
                        CoopNexerelinGroundBattleSnapshot.Status.values()[statusOrdinal], outcome, turnNumber,
                        resolving, attackerUnits, attackerDeployed, defenderUnits, defenderDeployed,
                        attackerStrength, defenderStrength));
            }
            if (in.available() != 0) throw new IllegalArgumentException("trailing bytes");
            return new CoopNexerelinGroundBattleSnapshot(tick, battles);
        }
    }
}
