package coop.campaign;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.career.CoopEncounterRounds;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.fs.starfarer.api.impl.campaign.procgen.themes.MiscellaneousThemeGenerator.PLANETARY_SHIELD_PLANET;
import static com.fs.starfarer.api.impl.campaign.procgen.themes.MiscellaneousThemeGenerator.PLANETARY_SHIELD_PLANET_KEY;

/** The existing stock salvage site and the exact defender attached to it before confirmed defeat. */
public final class CoopDefenderMarker {
    private static final String KEY = "coop.exploration.defenderMarkers.v1";
    private static final int LIMIT = 4096;

    private CoopDefenderMarker() {}

    public static void remember(SectorAPI sector, String round, String target, CampaignFleetAPI fleet) {
        if (sector == null || fleet == null || !target.equals(CoopExplorationDefenders.id(fleet))) return;
        var origin = CoopExplorationDefenders.origin(sector, fleet);
        try {
            if (siteType(sector, origin) == null || origin instanceof PlanetAPI
                    && !origin.getMemoryWithoutUpdate().getBoolean(PLANETARY_SHIELD_PLANET)) return;
            var losses = CoopEncounterRounds.casualties(sector.getPersistentData(), round, target);
            var members = fleet.getFleetData().getMembersListCopy();
            if (losses == null || members.isEmpty() || members.size() != losses.memberIds().size()
                    || members.stream().anyMatch(member -> !losses.memberIds().contains(member.getId()))) return;
            var signature = describe(sector, origin, round, roster(fleet));
            if (signature == null || uniqueSite(sector, origin.getId(), signature) != origin) return;
            var before = table(sector, true);
            if (before.size() < LIMIT || before.containsKey(origin.getId()))
                before.put(origin.getId(), signature.wire());
        } catch (RuntimeException | LinkageError unreadable) {
            // No exact local site/roster proof.
        }
    }

    static Map<String, String> witnessed(SectorAPI sector) {
        return sector == null ? Map.of() : table(sector, false);
    }

    static SectorEntityToken matchingSite(SectorAPI sector, String id, String round, String raw) {
        var proof = parse(raw);
        return proof == null || !round.equals(proof.round()) ? null : uniqueSite(sector, id, proof);
    }

    static boolean finalized(SectorAPI sector, String id, String raw) {
        var proof = parse(raw);
        if (proof == null) return false;
        String target = CoopExplorationDefenders.PREFIX + id;
        var defeat = CoopEncounterRounds.defeat(sector.getPersistentData(), proof.round(), target);
        if (defeat == null || !defeat.returnSettled()) return false;
        var site = uniqueSite(sector, id, proof);
        if (site == null) return false;
        var memory = site.getMemoryWithoutUpdate();
        return memory.getBoolean("$defenderFleetDefeated") && memory.getFleet("$defenderFleet") == null;
    }

    static boolean apply(SectorAPI sector, String id, String raw) {
        var proof = parse(raw);
        if (sector == null || proof == null) return false;
        var site = uniqueSite(sector, id, proof);
        if (site == null) return false;
        var memory = site.getMemoryWithoutUpdate();
        var defender = memory.getFleet("$defenderFleet");
        if (defender == null && memory.getBoolean("$defenderFleetDefeated")) return true;
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        if (dialog != null && (dialog.getInteractionTarget() == site || dialog.getInteractionTarget() == defender)) return false;
        if (defender == null) {
            memory.set("$defenderFleetDefeated", true);
            memory.unset("$hasDefenders");
            return true;
        }
        String target = CoopExplorationDefenders.PREFIX + id;
        if (defender.getBattle() != null || !target.equals(CoopExplorationDefenders.id(defender))
                || !proof.roster().equals(roster(defender))) return false;
        return CoopExplorationDefenders.markDefeated(sector, target, defender);
    }

    private record Proof(String round, String location, String type, long seed, String roster) {
        String wire() {
            return CoopNexCommandLedger.json(Map.of("round", round, "location", location, "type", type,
                    "seed", seed, "roster", roster));
        }
    }

    private static Proof describe(SectorAPI sector, SectorEntityToken site, String round, String roster) {
        String type = siteType(sector, site);
        if (type == null) return null;
        return new Proof(round, CoopWorldIdentityRegistry.locationKey(site.getContainingLocation()), type,
                site.getMemoryWithoutUpdate().getLong(MemFlags.SALVAGE_SEED), roster);
    }

    private static Proof parse(String raw) {
        if (raw == null || raw.length() > 4096) return null;
        try {
            var data = CoopJson.parseObject(raw);
            var proof = new Proof((String)data.get("round"), (String)data.get("location"), (String)data.get("type"),
                    ((Number)data.get("seed")).longValue(), (String)data.get("roster"));
            return !proof.round().isBlank() && !proof.location().isBlank() && !proof.type().isBlank()
                    && proof.roster().matches("[0-9a-f]{64}") ? proof : null;
        } catch (IllegalArgumentException | ClassCastException | NullPointerException malformed) {
            return null;
        }
    }

    private static String siteType(SectorAPI sector, SectorEntityToken site) {
        if (site == null || !site.isAlive() || site.isExpired() || site.getContainingLocation() == null) return null;
        var memory = site.getMemoryWithoutUpdate();
        if (memory == null || !memory.contains(MemFlags.SALVAGE_SEED)) return null;
        if (site instanceof PlanetAPI && "red_planet".equals(memory.getString(MemFlags.SALVAGE_SPEC_ID_OVERRIDE))) {
            var world = sector.getMemoryWithoutUpdate();
            if (world == null) return null;
            Object original = world.get(PLANETARY_SHIELD_PLANET_KEY);
            if (memory.getBoolean(PLANETARY_SHIELD_PLANET) ? original == site : original == null) return "red_planet";
            return null;
        }
        if (!(site instanceof CustomCampaignEntityAPI) || !site.hasTag(Tags.SALVAGEABLE)) return null;
        String type = site.getCustomEntityType();
        return type == null || type.isBlank() ? null : type;
    }

    private static SectorEntityToken uniqueSite(SectorAPI sector, String id, Proof proof) {
        var location = CoopWorldIdentityRegistry.resolveLocation(sector, proof.location());
        if (location == null) return null;
        SectorEntityToken found = null;
        for (var candidate : location.getAllEntities()) {
            if (candidate == null || !id.equals(candidate.getId())) continue;
            if (found != null || !proof.equals(describe(sector, candidate, proof.round(), proof.roster()))) return null;
            found = candidate;
        }
        return found;
    }

    private static String roster(CampaignFleetAPI fleet) {
        var members = fleet.getFleetData().getMembersListCopy();
        if (members == null || members.isEmpty() || members.size() > 256) throw new IllegalArgumentException("defender roster");
        var hulls = members.stream().map(member -> member.getHullId()).sorted().toList();
        return coop.handshake.CoopChecksum.sha256Text(CoopNexCommandLedger.json(java.util.List.of(fleet.getFaction().getId(), hulls)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> table(SectorAPI sector, boolean create) {
        var saved = sector.getPersistentData();
        var current = saved.get(KEY);
        if (current instanceof Map<?, ?>) return (Map<String, String>) current;
        if (current != null || !create) return Map.of();
        var records = new LinkedHashMap<String, String>();
        saved.put(KEY, records);
        return records;
    }
}
