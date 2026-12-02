package coop.fleet;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.fleets.AutoDespawnScript;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantSeededFleetManager.RemnantFleetInteractionConfigGen;
import com.fs.starfarer.api.util.Misc;
import com.thoughtworks.xstream.XStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** The reproducible native salvage inputs of one original NPC fleet. */
public record CoopNativeFleetLoot(Kind kind, Long seed, Map<String, Officer> officers) {
    public enum Kind { STOCK, SEEDED_REMNANT, REMNANT_GHOST }

    private static final String ATTESTATION = "$coopNpcNativeLoot";
    private static final String RECOVERED_CORE = "$aiCoreIdForRecovery";
    private static final String POSSIBLE_CORE = "$aiCoreIdForPossibleRecovery";
    private static final String NO_CORE = "no_ai_core_drop";
    private static final int MAX_MEMBERS = 256;

    public record Officer(String core, String recovery, String possible, boolean unremovable, boolean noCore) {
        public Officer {
            if (!validCore(core) || !validCore(recovery) || !validCore(possible))
                throw new IllegalArgumentException("invalid native salvage officer");
        }
    }

    public CoopNativeFleetLoot {
        officers = Map.copyOf(officers);
        if (kind == null || kind != Kind.STOCK && seed == null || officers.size() > MAX_MEMBERS
                || officers.keySet().stream().anyMatch(id -> id.isBlank() || id.length() > 128))
            throw new IllegalArgumentException("invalid native fleet salvage inputs");
    }

    private static boolean validCore(String id) {
        return id != null && (id.isEmpty() || id.matches("[a-zA-Z0-9_.-]{1,80}"));
    }

    public Long remnantSeed() {
        return kind == Kind.STOCK ? null : seed;
    }

    static CoopNativeFleetLoot capture(CampaignFleetAPI fleet, String faction, List<CoopFleetSnapshot.Member> snapshot) {
        try {
            if (fleet.isPlayerFleet() || fleet.isStationMode() || !CoopSeededMobileRemnant.emptyContributions(fleet))
                return null;
            var memory = fleet.getMemoryWithoutUpdate();
            if (memory == null) return null;
            var rawSeed = memory.get(MemFlags.SALVAGE_SEED);
            if (rawSeed != null && !(rawSeed instanceof Long)) return null;
            var config = memory.get(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN);
            Kind kind;
            if (config == null) kind = Kind.STOCK;
            else if (!"remnant".equals(faction) || !(rawSeed instanceof Long)
                    || config.getClass() != RemnantFleetInteractionConfigGen.class) return null;
            else if (CoopSeededMobileRemnant.capture(fleet, faction) != null) kind = Kind.SEEDED_REMNANT;
            else if (Boolean.TRUE.equals(memory.get("$fromGhost")) && fleet.getScripts().stream().anyMatch(script ->
                    script != null && script.getClass() == AutoDespawnScript.class)) kind = Kind.REMNANT_GHOST;
            else return null;

            var canonical = fleet.getFleetData().getMembersListCopy();
            if (canonical.isEmpty() || canonical.size() > MAX_MEMBERS || canonical.size() != snapshot.size()) return null;
            var ids = new java.util.HashSet<String>();
            for (var member : snapshot) if (!ids.add(member.fleetMemberId())) return null;
            var officers = new LinkedHashMap<String, Officer>();
            for (var member : canonical) {
                if (!ids.remove(member.getId()) || member.getVariant() == null) return null;
                var captain = member.getCaptain();
                if (captain != null && Misc.isKeepOnShipRecovery(captain)) return null;
                var captainMemory = captain == null ? null : captain.getMemoryWithoutUpdate();
                String core = captain != null && captain.isAICore() ? captain.getAICoreId() : "";
                String recovery = coreFlag(captainMemory, RECOVERED_CORE);
                String possible = coreFlag(captainMemory, POSSIBLE_CORE);
                boolean noCore = member.getVariant().hasTag(NO_CORE);
                if (!core.isEmpty() || !recovery.isEmpty() || !possible.isEmpty() || noCore)
                    officers.put(member.getId(), new Officer(core, recovery, possible,
                            captain != null && Misc.isUnremovable(captain), noCore));
            }
            return new CoopNativeFleetLoot(kind, (Long) rawSeed, officers);
        } catch (RuntimeException | LinkageError unreadable) {
            return null;
        }
    }

    private static String coreFlag(MemoryAPI memory, String flag) {
        if (memory == null || !memory.contains(flag)) return "";
        if (memory.get(flag) instanceof String core && !core.isEmpty()) return core;
        throw new IllegalArgumentException("unreadable native salvage officer");
    }

    String encode() {
        var text = new StringBuilder(kind.name()).append('|').append(seed == null ? "" : seed.toString());
        if (officers.isEmpty()) return text.toString();
        for (var entry : new TreeMap<>(officers).entrySet()) {
            var officer = entry.getValue();
            text.append('|').append(CoopFleetCodec.escape(entry.getKey())).append('|').append(officer.core)
                    .append('|').append(officer.recovery).append('|').append(officer.possible)
                    .append('|').append(officer.unremovable ? '1' : '0').append(officer.noCore ? '1' : '0');
        }
        return text.toString();
    }

    static CoopNativeFleetLoot decode(String raw) {
        if (raw.length() > 64_000) throw new IllegalArgumentException("oversize native fleet salvage inputs");
        var fields = CoopFleetCodec.split(raw);
        if (fields.size() < 2 || (fields.size() - 2) % 5 != 0)
            throw new IllegalArgumentException("invalid native fleet salvage fields");
        var officers = new LinkedHashMap<String, Officer>();
        for (int i = 2; i < fields.size(); i += 5) {
            String flags = fields.get(i + 4);
            if (!flags.matches("[01]{2}") || officers.putIfAbsent(fields.get(i), new Officer(fields.get(i + 1),
                    fields.get(i + 2), fields.get(i + 3), flags.charAt(0) == '1', flags.charAt(1) == '1')) != null)
                throw new IllegalArgumentException("invalid native fleet salvage member");
        }
        return new CoopNativeFleetLoot(Kind.valueOf(fields.get(0)),
                fields.get(1).isEmpty() ? null : Long.valueOf(fields.get(1)), officers);
    }

    private record Installed(String id, CoopNativeFleetLoot inputs) {}

    // Released test builds stored records in native fleet memory. RC8's XStream cannot restore
    // record fields on Java 17. Read their original XML names with ordinary classes.
    private static final class LegacyInstalled {
        private String id;
        private LegacyInputs inputs;
    }

    private static final class LegacyInputs {
        private Kind kind;
        private Long seed;
        private Map<?, ?> officers;

        CoopNativeFleetLoot toLoot() {
            var restored = new LinkedHashMap<String, Officer>();
            for (var entry : officers.entrySet()) {
                if (!(entry.getKey() instanceof String member) || !(entry.getValue() instanceof LegacyOfficer officer))
                    throw new IllegalArgumentException("invalid saved native salvage officer");
                restored.put(member, new Officer(officer.core, officer.recovery, officer.possible,
                        officer.unremovable, officer.noCore));
            }
            return new CoopNativeFleetLoot(kind, seed, restored);
        }
    }

    private static final class LegacyOfficer {
        private String core;
        private String recovery;
        private String possible;
        private boolean unremovable;
        private boolean noCore;
    }

    public static void configureXStream(XStream xstream) {
        xstream.alias(Installed.class.getName(), LegacyInstalled.class);
        xstream.alias(Officer.class.getName(), LegacyOfficer.class);
    }

    private static Installed readInstalled(MemoryAPI memory) {
        var value = memory.get(ATTESTATION);
        try {
            if (value instanceof Map<?, ?> fields && fields.get("id") instanceof String id
                    && !id.isBlank() && fields.get("inputs") instanceof String inputs) {
                return new Installed(id, decode(inputs));
            }
            if (value instanceof LegacyInstalled legacy && legacy.id != null && !legacy.id.isBlank()
                    && legacy.inputs != null && legacy.inputs.officers != null) {
                return new Installed(legacy.id, legacy.inputs.toLoot());
            }
        } catch (IllegalArgumentException malformed) {
            // A malformed marker cannot authorize native loot.
        }
        return null;
    }

    private static final Officer NO_OFFICER = new Officer("", "", "", false, false);

    static void apply(CampaignFleetAPI fleet, CoopNpcFleetSnapshot snapshot, Map<String, String> hostIds) {
        var memory = fleet.getMemoryWithoutUpdate();
        var data = snapshot.nativeLoot();
        if (memory == null) return;
        Installed prior = readInstalled(memory);
        if (prior != null) memory.unset(ATTESTATION);
        if (data == null && prior == null) return;
        var members = new HashMap<String, FleetMemberAPI>();
        for (var member : fleet.getFleetData().getMembersListCopy()) {
            String id = hostIds.get(member.getId());
            if (id == null || members.putIfAbsent(id, member) != null) return;
        }
        if (prior != null) {
            var old = prior.inputs;
            if (old.kind == Kind.STOCK && old.seed != null && (data == null || data.kind == Kind.STOCK && data.seed == null)
                    && old.seed.equals(memory.get(MemFlags.SALVAGE_SEED))) memory.unset(MemFlags.SALVAGE_SEED);
            for (String id : old.officers.keySet()) {
                if (members.containsKey(id) && (data == null || !data.officers.containsKey(id)))
                    applyOfficer(members.get(id), NO_OFFICER, old.officers.get(id), snapshot.factionId());
            }
        }
        if (data == null) return;
        if (members.size() != snapshot.members().size() || snapshot.members().stream()
                .anyMatch(member -> !members.containsKey(member.fleetMemberId()))
                || !members.keySet().containsAll(data.officers.keySet())) return;
        if (data.kind == Kind.STOCK && data.seed != null) {
            Object current = memory.get(MemFlags.SALVAGE_SEED);
            if (current != null && (prior == null || !Objects.equals(current, prior.inputs.seed))) return;
            if (!data.seed.equals(current)) memory.set(MemFlags.SALVAGE_SEED, data.seed);
        }
        if (!Objects.equals(memory.get(MemFlags.SALVAGE_SEED), data.seed)) return;
        for (var entry : data.officers.entrySet())
            applyOfficer(members.get(entry.getKey()), entry.getValue(), prior == null ? NO_OFFICER
                    : prior.inputs.officers.getOrDefault(entry.getKey(), NO_OFFICER), snapshot.factionId());
        var stored = new LinkedHashMap<String, String>();
        stored.put("id", snapshot.coopFleetId());
        stored.put("inputs", data.encode());
        memory.set(ATTESTATION, stored);
    }

    private static void applyOfficer(FleetMemberAPI member, Officer state, Officer old, String faction) {
        if ((state.noCore || old.noCore) && member.getVariant().hasTag(NO_CORE) != state.noCore) {
            var variant = member.getVariant().clone();
            if (state.noCore) variant.addTag(NO_CORE);
            else variant.removeTag(NO_CORE);
            member.setVariant(variant, false, false);
        }
        if (state.core.isEmpty() && state.recovery.isEmpty() && state.possible.isEmpty() && !state.unremovable
                && old.core.isEmpty() && old.recovery.isEmpty() && old.possible.isEmpty() && !old.unremovable) return;
        var captain = member.getCaptain();
        if (captain == null || !state.core.equals(Objects.requireNonNullElse(captain.getAICoreId(), ""))
                || captain.isDefault()) {
            captain = Global.getFactory().createPerson();
            if (!state.core.isEmpty()) captain.setAICoreId(state.core);
            captain.setFaction(faction);
            member.setCaptain(captain);
        }
        var memory = captain.getMemoryWithoutUpdate();
        if (!state.recovery.isEmpty()) memory.set(RECOVERED_CORE, state.recovery);
        else if (!old.recovery.isEmpty()) memory.unset(RECOVERED_CORE);
        if (!state.possible.isEmpty()) memory.set(POSSIBLE_CORE, state.possible);
        else if (!old.possible.isEmpty()) memory.unset(POSSIBLE_CORE);
        Misc.setUnremovable(captain, state.unremovable);
    }

    /** A native mixed pool can use only the original advertised opponents and selected combined memory. */
    public static boolean exactOpponentInputs(BattleAPI battle, CampaignFleetAPI target) {
        var enemies = battle == null ? null : battle.getNonPlayerSideSnapshot();
        var combined = battle == null ? null : battle.getNonPlayerCombined();
        if (enemies == null || enemies.isEmpty() || enemies.size() > 64 || combined == null) return false;
        var combinedMemory = combined.getMemoryWithoutUpdate();
        var ids = new java.util.HashSet<String>();
        boolean seededTarget = false;
        boolean selectedSeed = false;
        for (var fleet : enemies) {
            var memory = fleet == null ? null : fleet.getMemoryWithoutUpdate();
            var proof = memory == null ? null : readInstalled(memory);
            if (proof == null
                    || !proof.id.equals(memory.get(CoopMirrorTags.NPC_MIRROR_TAG))
                    || !ids.add(proof.id) || !Objects.equals(memory.get(MemFlags.SALVAGE_SEED), proof.inputs.seed)) return false;
            if (fleet == target) seededTarget = proof.inputs.kind != Kind.STOCK;
            if (memory == combinedMemory) selectedSeed = true;
        }
        return seededTarget && selectedSeed;
    }
}
