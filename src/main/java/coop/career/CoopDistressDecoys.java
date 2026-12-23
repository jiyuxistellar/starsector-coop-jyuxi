package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.FleetAIFlags;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin.DerelictShipData;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageSpecialInteraction.SalvageSpecialPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.PerShipData;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.ShipCondition;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.TransmitterTrapSpecial;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.TransmitterTrapSpecial.TransmitterTrapSpecialData;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import org.lwjgl.util.vector.Vector2f;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;

import static coop.compat.CoopNexCommandLedger.json;

/** A stock distress signal can point to a wreck created after the shared world was generated. */
final class CoopDistressDecoys {
    static final String STATE = "NEARBY_DECOYS";
    static final String TRIGGER = "NEARBY_DECOY_TRIGGER";
    static final String RESULT = "NEARBY_DECOY_RESULT";
    static final String OWNER = "$coopDistressDecoyPursuitOwner";
    private static final String PREFIX = "distress-decoy:";
    private static final String TRACKED = "$coopDistressDecoyOriginal";
    private static final String REPLICA = "$coopDistressDecoyReplica";
    private static final String DISARMED = "$coopDistressDecoyDisarmed";
    private static final int MAX_ROWS = 16;
    private static final float RANGE = 20000f;
    private static final float INTERCEPT_DAYS = 30f;

    private CoopDistressDecoys() {}

    static boolean isKey(String key) { return key != null && key.startsWith(PREFIX); }

    static boolean replica(SectorEntityToken site) {
        return site != null && site.getMemoryWithoutUpdate() != null && site.getMemoryWithoutUpdate().contains(REPLICA);
    }

    static String key(SectorEntityToken site) {
        if (!liveWreck(site)) return null;
        if (replica(site)) return site.getMemoryWithoutUpdate().getString(REPLICA);
        if (!original(site) || site.getId() == null) return null;
        String key = PREFIX + site.getId();
        return key.length() <= 200 ? key : null;
    }

    private static boolean liveWreck(SectorEntityToken site) {
        return site != null && site.isAlive() && !site.isExpired() && Entities.WRECK.equals(site.getCustomEntityType())
                && !site.hasTag(Tags.FADING_OUT_AND_EXPIRING);
    }

    private static boolean original(SectorEntityToken site) {
        return site instanceof CustomCampaignEntityAPI custom && custom.getCustomPlugin() instanceof DerelictShipEntityPlugin
                && site.hasTag(Tags.EXPIRES) && site.getMemoryWithoutUpdate() != null
                && (site.getMemoryWithoutUpdate().getBoolean(TRACKED) || armed(site))
                && site.getContainingLocation() instanceof StarSystemAPI system
                && site.getOrbitFocus() != null && site.getOrbitFocus() == anchor(system);
    }

    private static SectorEntityToken anchor(StarSystemAPI system) {
        return system.getCenter() == null || system.getJumpPoints() == null ? null : Misc.getDistressJumpPoint(system);
    }

    static boolean armed(SectorEntityToken site) {
        var special = Misc.getSalvageSpecial(site);
        return special instanceof TransmitterTrapSpecialData data && data.getClass() == TransmitterTrapSpecialData.class
                && data.prob == 1f && data.maxRange == RANGE && Factions.PIRATES.equals(data.nearbyFleetFaction)
                && Boolean.TRUE.equals(data.useAllFleetsInRange) && data.fleetId == null && data.params == null;
    }

    static SectorEntityToken resolve(SectorAPI sector, LocationAPI location, String key) {
        var mirror = findReplica(location, key);
        return mirror == null ? resolveOriginal(sector, key) : mirror;
    }

    private static SectorEntityToken resolveOriginal(SectorAPI sector, String key) {
        var hostSite = sector.getEntityById(key.substring(PREFIX.length()));
        return !replica(hostSite) && key.equals(key(hostSite)) ? hostSite : null;
    }

    private static List<SectorEntityToken> sites(LocationAPI location) {
        var found = location == null ? null : location.getEntitiesWithTag(Tags.SALVAGEABLE);
        return found == null ? List.of() : List.copyOf(found);
    }

    private static SectorEntityToken findReplica(LocationAPI location, String key) {
        for (var site : sites(location)) {
            if (liveWreck(site) && replica(site) && key.equals(site.getMemoryWithoutUpdate().getString(REPLICA))) return site;
        }
        return null;
    }

    static Map<String, Object> snapshot(CampaignFleetAPI actor) {
        if (actor == null || !(actor.getContainingLocation() instanceof StarSystemAPI system)) return Map.of();
        var rows = new LinkedHashMap<String, Object>();
        for (var site : sites(system)) {
            if (!liveWreck(site) || !original(site)) continue;
            String key = key(site);
            if (key == null) continue;
            if (rows.size() == MAX_ROWS) return Map.of();
            var hull = ((DerelictShipEntityPlugin) ((CustomCampaignEntityAPI) site).getCustomPlugin()).getData().ship;
            if (hull.variantId == null || hull.condition == null) continue;
            site.getMemoryWithoutUpdate().set(TRACKED, true);
            var extra = new LinkedHashMap<String, Float>();
            var stock = BaseSalvageSpecial.getExtraSalvage(site);
            if (stock != null) for (var stack : stock.cargo.getStacksCopy()) {
                if (stack.isCommodityStack()) extra.merge(stack.getCommodityId(), stack.getSize(), Float::sum);
            }
            var extraWire = new LinkedHashMap<String, String>();
            extra.forEach((commodity, amount) -> extraWire.put(commodity, Float.toHexString(amount)));
            rows.put(key, Map.of("variant", hull.variantId, "name", Objects.toString(hull.shipName, ""),
                    "condition", hull.condition.name(), "smods", Float.toHexString(hull.sModProb),
                    "seed", Long.toString(Misc.getSalvageSeed(site)), "angle", Float.toHexString(site.getCircularOrbitAngle()),
                    "radius", Float.toHexString(site.getCircularOrbitRadius()), "period", Float.toHexString(site.getCircularOrbitPeriod()),
                    "armed", armed(site) ? "1" : "0", "extra", extraWire));
        }
        return Map.of("location", CoopWorldIdentityRegistry.locationKey(system), "decoys", rows);
    }

    static void apply(SectorAPI sector, String player, Map<String, Object> body) {
        if (!(body.get("location") instanceof String place) || !(body.get("decoys") instanceof Map<?, ?> rows)
                || rows.size() > MAX_ROWS || !(CoopWorldIdentityRegistry.resolveLocation(sector, place) instanceof StarSystemAPI system)
                || sector.getPlayerFleet() == null || sector.getPlayerFleet().getContainingLocation() != system) return;
        var anchor = anchor(system);
        if (anchor == null) return;
        for (var entry : rows.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !isKey(key) || key.length() > 200
                    || !(entry.getValue() instanceof Map<?, ?> row)) continue;
            try {
                project(sector, player, system, anchor, key, row);
            } catch (IllegalArgumentException invalid) {
                // Ignore malformed ship/orbit data without replacing a local wreck.
            }
        }
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        for (var site : sites(system)) {
            if (liveWreck(site) && replica(site) && !rows.containsKey(key(site))
                    && (dialog == null || dialog.getInteractionTarget() != site)) Misc.fadeAndExpire(site, .1f);
        }
    }

    private static void project(SectorAPI sector, String player, StarSystemAPI system, SectorEntityToken anchor,
                                String key, Map<?, ?> row) {
        if (!(row.get("armed") instanceof String state) || !List.of("0", "1").contains(state)) return;
        boolean armed = "1".equals(state);
        var site = findReplica(system, key);
        if (site == null) {
            var local = SharedWreckSalvage.local(sector, player).getOrDefault(key, "{}");
            if ("DONE".equals(CoopJson.parseObject(local).get("state"))) return;
            site = createReplica(system, anchor, key, row);
        }
        var memory = site.getMemoryWithoutUpdate();
        if (armed && !memory.getBoolean(DISARMED) && !pending(sector, player).containsKey(key)
                && !memory.contains(MemFlags.SALVAGE_SPECIAL_DATA)) {
            Misc.setSalvageSpecial(site, new ReplicaTransmitter());
        } else if (!armed) {
            memory.set(DISARMED, true);
            memory.unset(MemFlags.SALVAGE_SPECIAL_DATA);
        }
    }

    private static SectorEntityToken createReplica(StarSystemAPI system, SectorEntityToken anchor, String key,
                                                   Map<?, ?> row) {
        if (!(row.get("variant") instanceof String variant) || !(row.get("name") instanceof String name)
                || !(row.get("condition") instanceof String condition) || !(row.get("seed") instanceof String seedText)
                || !(row.get("extra") instanceof Map<?, ?> extra) || name.length() > 160 || extra.size() > 16
                || Global.getSettings().getVariant(variant) == null) throw new IllegalArgumentException("decoy hull");
        long seed = Long.parseLong(seedText);
        float angle = decimal(row.get("angle"), -360f, 360f);
        float radius = decimal(row.get("radius"), 1f, 10000f);
        float period = decimal(row.get("period"), .001f, 10000f);
        var ship = new PerShipData(variant, ShipCondition.valueOf(condition), decimal(row.get("smods"), 0f, 1f));
        ship.shipName = name;
        var cargo = extra.isEmpty() ? null : Global.getFactory().createCargo(true);
        if (cargo != null) for (var entry : extra.entrySet()) {
            if (!(entry.getKey() instanceof String commodity) || Global.getSettings().getCommoditySpec(commodity) == null)
                throw new IllegalArgumentException("decoy cargo");
            cargo.addCommodity(commodity, decimal(entry.getValue(), 0f, 1_000_000f));
        }
        var site = BaseThemeGenerator.addSalvageEntity(new Random(seed), system, Entities.WRECK,
                Factions.NEUTRAL, new DerelictShipData(ship, false));
        site.setCircularOrbit(anchor, angle, radius, period);
        site.getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED, seed);
        site.getMemoryWithoutUpdate().set(REPLICA, key);
        if (cargo != null) BaseSalvageSpecial.addExtraSalvage(site, cargo);
        return site;
    }

    private static float decimal(Object value, float min, float max) {
        if (!(value instanceof String number) || number.length() > 32) throw new IllegalArgumentException("decoy number");
        float result = Float.parseFloat(number);
        if (!Float.isFinite(result) || result < min || result > max) throw new IllegalArgumentException("decoy range");
        return result;
    }

    private static final class ReplicaTransmitter extends TransmitterTrapSpecialData {
        private ReplicaTransmitter() { prob = 1f; }

        @Override public SalvageSpecialPlugin createSpecialPlugin() {
            return new TransmitterTrapSpecial() {
                @Override public void transmitterActivated() { CoopCareerIntel.triggerDistressDecoy(entity); }
            };
        }
    }

    private static Map<String, String> pending(SectorAPI sector, String player) {
        return CareerBoard.table(sector.getPersistentData(), "distressDecoyPending." + CareerBoard.hash(player));
    }

    static void queue(SectorAPI sector, String player, SectorEntityToken site) {
        if (!replica(site) || key(site) == null) return;
        var pending = pending(sector, player);
        if (pending.size() < MAX_ROWS) pending.putIfAbsent(key(site), UUID.randomUUID().toString());
    }

    static void flush(SectorAPI sector, String player, Consumer<Map<String, Object>> send) {
        pending(sector, player).forEach((key, nonce) -> send.accept(Map.of("wreck", key, "nonce", nonce)));
    }

    static boolean result(SectorAPI sector, String player, Map<String, Object> body) {
        return body.get("wreck") instanceof String key && body.get("nonce") instanceof String nonce
                && body.get("status") instanceof String status
                && List.of("triggered", "closed", "moved").contains(status) && pending(sector, player).remove(key, nonce);
    }

    static Map<String, Object> trigger(SectorAPI sector, String player, CampaignFleetAPI actor, Map<String, Object> body) {
        String key = CareerBoard.word((String) body.get("wreck"), 200);
        String nonce = CareerBoard.word((String) body.get("nonce"), 36);
        if (!isKey(key) || !UUID.fromString(nonce).toString().equals(nonce)) return Map.of();
        return Map.of("wreck", key, "nonce", nonce, "status", activate(sector, player, actor, key));
    }

    private static String activate(SectorAPI sector, String player, CampaignFleetAPI actor, String key) {
        if (actor == null) return "retry";
        var site = resolveOriginal(sector, key);
        if (site == null || !armed(site)) return "closed";
        if (!actor.isAlive() || actor.isDespawning()) return "retry";
        if (actor.getBattle() != null || !NativeCareerMissions.near(actor, site)) return "moved";
        var pirates = site.getContainingLocation().getFleets().stream().filter(fleet -> canIntercept(fleet, site, actor)).toList();
        site.getMemoryWithoutUpdate().set(TRACKED, true);
        site.getMemoryWithoutUpdate().unset(MemFlags.SALVAGE_SPECIAL_DATA);
        for (var pirate : pirates) startIntercept(pirate, player, actor);
        return "triggered";
    }

    private static boolean canIntercept(CampaignFleetAPI fleet, SectorEntityToken site, CampaignFleetAPI actor) {
        var memory = fleet.getMemoryWithoutUpdate();
        return fleet.isAlive() && !fleet.isDespawning() && !fleet.isStationMode() && !fleet.isPlayerFleet()
                && fleet.getBattle() == null && fleet.getFaction() != null && Factions.PIRATES.equals(fleet.getFaction().getId())
                && memory != null && !memory.contains(CoopMirrorTags.PLAYER_MIRROR_TAG) && !memory.contains(OWNER)
                && !memory.is(MemFlags.MEMORY_KEY_TRADE_FLEET, true)
                && CoopKallichorePatrol.canFollow(fleet, actor)
                && Misc.getDistance(fleet.getLocation(), site.getLocation()) < RANGE;
    }

    static void startIntercept(CampaignFleetAPI fleet, String owner, CampaignFleetAPI actor) {
        if (fleet.getAI() == null) {
            fleet.setAI(Global.getFactory().createFleetAI(fleet));
            fleet.setLocation(fleet.getLocation().x, fleet.getLocation().y);
        }
        var memory = fleet.getMemoryWithoutUpdate();
        var flagship = fleet.getFlagship();
        if (flagship != null && Misc.isAutomated(flagship.getVariant())) {
            float expires = Math.max(memory.getExpire(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE), INTERCEPT_DAYS);
            memory.set(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE, true, expires);
            memory.set(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE_ONE_BATTLE_ONLY, true, expires);
        }
        memory.unset(MemFlags.MEMORY_KEY_MAKE_ALLOW_DISENGAGE);
        memory.set(MemFlags.MEMORY_KEY_MAKE_HOSTILE, true, INTERCEPT_DAYS);
        memory.set(OWNER, owner, INTERCEPT_DAYS);
        Misc.makeLowRepImpact(fleet, "ttSpecial");
        var pursuit = new Pursuit(fleet, owner);
        pursuit.aim(actor, INTERCEPT_DAYS);
        fleet.addScript(pursuit);
    }

    private static final class Pursuit implements EveryFrameScript {
        private final CampaignFleetAPI fleet;
        private final String owner;

        private Pursuit(CampaignFleetAPI fleet, String owner) {
            this.fleet = fleet;
            this.owner = owner;
        }

        private void aim(CampaignFleetAPI actor, float days) {
            fleet.getMemoryWithoutUpdate().set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET, new Vector2f(actor.getLocation()), days);
            if (fleet.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().setTarget(actor);
            fleet.addAssignmentAtStart(FleetAssignment.INTERCEPT, actor, days, null);
            var current = fleet.getCurrentAssignment();
            if (current != null && current.getTarget() == actor) current.setCustom(this);
        }

        @Override public boolean isDone() {
            var assignment = fleet.getCurrentAssignment();
            return !fleet.isAlive() || fleet.isDespawning() || assignment == null || assignment.getCustom() != this;
        }
        @Override public boolean runWhilePaused() { return false; }
        @Override public void advance(float amount) {
            if (isDone() || fleet.getBattle() != null) return;
            var actor = CoopGuestMirrorHandle.current(owner);
            var assignment = fleet.getCurrentAssignment();
            if (actor == null || actor == assignment.getTarget() || actor.getContainingLocation() != fleet.getContainingLocation()) return;
            float remaining = assignment.getMaxDurationInDays() - assignment.getElapsedDays();
            if (remaining <= 0f) return;
            fleet.removeFirstAssignment();
            aim(actor, remaining);
        }
    }
}
