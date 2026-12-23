package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin.DerelictShipData;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator;
import com.fs.starfarer.api.impl.campaign.procgen.themes.SalvageSpecialAssigner.ShipRecoverySpecialCreator;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.PerShipData;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.ShipCondition;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.save.CoopGuestSnapshotStore;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

import static coop.compat.CoopNexCommandLedger.json;

/** Carries the original RC8 gate encounter wreck and its salvage seed to the other players. */
final class AcademyGateDerelict {
    static final String MESSAGE = "ACADEMY_GATE_DERELICTS";
    static final String RECOVER = "coopRecoverGateDerelict";
    private static final String PREFIX = "academy.apogee.";
    private static final String RECORDS = "academyGateWrecks";
    private static final String ORIGINAL = "$gateScanDerelict";
    private static final String VARIANT = "apogee_Balanced";
    private static final int MAX_SITES = 8;

    private AcademyGateDerelict() {}

    static boolean isKey(String key) { return key != null && key.startsWith(PREFIX); }

    static String memberId(String address) { return "coop_gate_apogee_" + CareerBoard.hash(address); }

    static boolean recovered(SectorAPI sector, String actor, boolean local, String key) {
        String member = memberId(key);
        if (local) {
            var fleet = sector.getPlayerFleet();
            var data = fleet == null ? null : fleet.getFleetData();
            return data != null && data.getMembersListCopy().stream()
                    .anyMatch(ship -> member.equals(ship.getId()) && apogee(ship.getHullId()));
        }
        var snapshot = CoopGuestSnapshotStore.latest(actor);
        if (snapshot == null) snapshot = CoopGuestSnapshotStore.archived(sector.getPersistentData(), actor, false);
        return snapshot != null && actor.equals(snapshot.getPlayerId()) && snapshot.getShips().stream()
                .anyMatch(ship -> member.equals(ship.getFleetMemberId()) && apogee(ship.getHullId()));
    }

    private static boolean apogee(String hull) { return "apogee".equals(hull) || "apogee_d".equals(hull); }

    private static boolean original(SectorEntityToken site, SectorEntityToken gate) {
        return site != null && site.getOrbitFocus() == gate && site.getContainingLocation() == gate.getContainingLocation()
                && Entities.WRECK.equals(site.getCustomEntityType()) && site.getCircularOrbitRadius() == 40f
                && site.getCircularOrbitPeriod() == 20f && site.getMemoryWithoutUpdate().getBoolean(ORIGINAL)
                && site.getCustomPlugin() instanceof DerelictShipEntityPlugin wreck
                && wreck.getData() != null && stock(wreck.getData().ship);
    }

    private static boolean stock(PerShipData ship) {
        return ship != null && VARIANT.equals(ship.variantId) && ship.condition == ShipCondition.BATTERED;
    }

    static boolean available(SectorEntityToken site) {
        return site != null && Misc.getSalvageSpecial(site) instanceof ShipRecoverySpecial.ShipRecoverySpecialData recovery
                && recovery.ships.size() == 1 && stock(recovery.ships.get(0));
    }

    static String key(SectorAPI sector, SectorEntityToken site) {
        var gate = site == null ? null : site.getOrbitFocus();
        if (!AcademyGateSurvey.goodGate(sector, gate) || !original(site, gate)) return null;
        var id = CoopWorldIdentityRegistry.entityKey(gate);
        if (id == null || id.isBlank() || id.length() > 180) return null;
        var key = PREFIX + id;
        return resolve(sector, key) == site ? key : null;
    }

    static SectorEntityToken resolve(SectorAPI sector, String key) {
        if (!isKey(key) || key.length() > 200) return null;
        var gate = CoopWorldIdentityRegistry.resolveEntity(sector, key.substring(PREFIX.length()));
        if (!AcademyGateSurvey.goodGate(sector, gate) || gate.getContainingLocation() == null) return null;
        var sites = gate.getContainingLocation().getEntitiesWithTag(Tags.SALVAGEABLE);
        if (sites == null) return null;
        SectorEntityToken found = null;
        for (var site : sites) if (original(site, gate)) {
            if (found != null) return null;
            found = site;
        }
        return found;
    }

    static Map<String,Object> snapshot(SectorAPI sector, CampaignFleetAPI guest) {
        var stored = CareerBoard.table(sector.getPersistentData(), RECORDS);
        var host = sector.getPlayerFleet();
        if (host != null) discover(sector, host.getContainingLocation(), stored);
        if (guest != null) discover(sector, guest.getContainingLocation(), stored);
        var rows = new ArrayList<Map<String,Object>>();
        for (var entry : List.copyOf(stored.entrySet())) {
            var row = new LinkedHashMap<>(CoopJson.parseObject(entry.getValue()));
            var site = resolve(sector, entry.getKey());
            if ("yes".equals(row.get("closed")) || dormant(site)
                    || "DONE".equals(SharedWreckSalvage.operation(sector, entry.getKey()).get("state"))) {
                row.put("closed", "yes");
                stored.put(entry.getKey(), json(row));
                retire(sector, site);
            }
            rows.add(row);
        }
        return rows.isEmpty() ? Map.of() : Map.of("wrecks", rows);
    }

    private static void discover(SectorAPI sector, LocationAPI location, Map<String,String> stored) {
        var sites = location == null ? null : location.getEntitiesWithTag(Tags.SALVAGEABLE);
        if (sites == null || stored.size() >= MAX_SITES) return;
        for (var site : sites) {
            var key = key(sector, site);
            if (key == null || stored.containsKey(key) || dormant(site) || !available(site)) continue;
            var recovery = (ShipRecoverySpecial.ShipRecoverySpecialData) Misc.getSalvageSpecial(site);
            String name = Objects.toString(recovery.ships.get(0).shipName, "");
            stored.put(key, json(Map.of("key", key, "seed", Long.toString(Misc.getSalvageSeed(site)),
                    "angle", Float.toString(site.getCircularOrbitAngle()), "name", name)));
            if (stored.size() == MAX_SITES) return;
        }
    }

    static void receive(SectorAPI sector, String actor, Map<String,Object> body) {
        if (!(body.get("wrecks") instanceof List<?> rows) || rows.size() > MAX_SITES) return;
        var stored = CareerBoard.table(sector.getPersistentData(), RECORDS);
        for (var item : rows) if (item instanceof Map<?,?> row && row.get("key") instanceof String key
                && isKey(key) && key.length() <= 200) {
            try {
                apply(sector, actor, stored, key, row);
            } catch (IllegalArgumentException ignored) {
                // A stale address cannot replace an original local entity.
            }
        }
    }

    private static void apply(SectorAPI sector, String actor, Map<String,String> stored, String key, Map<?,?> row) {
        var site = resolve(sector, key);
        if ("yes".equals(row.get("closed"))) {
            stored.put(key, json(Map.of("key", key, "closed", "yes")));
            retire(sector, site);
            return;
        }
        if ("yes".equals(CoopJson.parseObject(stored.getOrDefault(key, "{}")).get("closed"))
                || "DONE".equals(CoopJson.parseObject(SharedWreckSalvage.local(sector, actor).getOrDefault(key, "{}")).get("state"))
                || !(row.get("seed") instanceof String rawSeed) || !(row.get("angle") instanceof String rawAngle)
                || !(row.get("name") instanceof String name) || name.length() > 160) return;
        long seed = Long.parseLong(rawSeed);
        float angle = Float.parseFloat(rawAngle);
        if (seed == 0 || !Float.isFinite(angle)) return;
        if (site != null) {
            if (!dormant(site) && available(site)) {
                site.getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED, seed);
                var recovery = (ShipRecoverySpecial.ShipRecoverySpecialData) Misc.getSalvageSpecial(site);
                recovery.ships.get(0).shipName = name;
            }
            return;
        }
        var gate = CoopWorldIdentityRegistry.resolveEntity(sector, key.substring(PREFIX.length()));
        if (!AcademyGateSurvey.goodGate(sector, gate) || gate.getContainingLocation() == null) return;
        var sites = gate.getContainingLocation().getEntitiesWithTag(Tags.SALVAGEABLE);
        if (sites == null || sites.stream().anyMatch(wreck -> original(wreck, gate))) return;
        var ship = new PerShipData(VARIANT, ShipCondition.BATTERED, 0f);
        ship.shipName = name;
        site = BaseThemeGenerator.addSalvageEntity(new Random(seed), gate.getContainingLocation(),
                Entities.WRECK, Factions.NEUTRAL, new DerelictShipData(ship, false));
        site.setDiscoverable(true);
        site.setCircularOrbit(gate, angle, 40f, 20f);
        site.getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED, seed);
        site.getMemoryWithoutUpdate().set(ORIGINAL, true);
        var generator = new ShipRecoverySpecialCreator(null, 0, 0, false, null, null);
        Misc.setSalvageSpecial(site, generator.createSpecial(site, null));
    }

    static void retire(SectorAPI sector, String key) { retire(sector, resolve(sector, key)); }

    private static void retire(SectorAPI sector, SectorEntityToken site) {
        if (dormant(site)) return;
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        if (dialog == null || !Objects.equals(dialog.getInteractionTarget(), site)) Misc.fadeAndExpire(site, .1f);
    }

    private static boolean dormant(SectorEntityToken site) {
        return site == null || !site.isAlive() || site.isExpired() || site.hasTag(Tags.FADING_OUT_AND_EXPIRING);
    }
}
