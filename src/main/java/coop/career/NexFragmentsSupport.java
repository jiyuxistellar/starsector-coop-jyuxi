package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.mission.FleetSide;
import com.fs.starfarer.api.ui.SectorMapAPI;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import exerelin.campaign.intel.missions.remnant.FragmentsBattleCreationPlugin;
import exerelin.campaign.intel.missions.remnant.RemnantFragments;
import exerelin.utilities.NexUtilsFleet;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static coop.compat.CoopNexCommandLedger.json;

/** Personal checks at the original control room and battle-local support for its designated pilot. */
public final class NexFragmentsSupport {
    static final String CHECK = "NEX_FRAGMENTS_ROOM_CHECK";
    static final String TECH_FAILED = "FRAGMENTS_TECH_FAILED";
    static final String SUPPORT = "NEX_FRAGMENTS_SHARDS";
    static final String TRAIT = "NEX_FRAGMENTS_THREAT_TRAIT";
    static final String STORY = "nex_remFragments_threaten";
    static final String STATE = "NEX_FRAGMENTS_STATE";
    private static final String ORDERS = "remnantFragmentsLocalSupport";
    private static final String DEPLOYED = "coop.nex.fragmentsDeployed.v1";
    private static final Set<String> CHECKS = Set.of("TECH", "AI", Commodities.ALPHA_CORE, Commodities.BETA_CORE);
    private static final Set<String> CORES = Set.of(Commodities.ALPHA_CORE, Commodities.BETA_CORE, Commodities.GAMMA_CORE);

    private NexFragmentsSupport() { }

    record Scene(String location, float x, float y) {
        static Scene of(SectorEntityToken site) {
            return new Scene(CoopWorldIdentityRegistry.locationKey(site.getContainingLocation()), site.getLocation().x, site.getLocation().y);
        }
        String wire() { return json(List.of(location, Float.toHexString(x), Float.toHexString(y))); }
        static Scene read(String value) {
            var row = (List<?>) CoopJson.parse(value);
            return new Scene((String) row.get(0), Float.parseFloat((String) row.get(1)), Float.parseFloat((String) row.get(2)));
        }
        boolean valid() { return !location.isBlank() && location.length() <= 120 && Float.isFinite(x) && Float.isFinite(y); }
        boolean close(CampaignFleetAPI fleet, float range) {
            if (fleet == null || fleet.getContainingLocation() == null || fleet.getLocation() == null
                    || !location.equals(CoopWorldIdentityRegistry.locationKey(fleet.getContainingLocation()))) return false;
            float dx = fleet.getLocation().x - x, dy = fleet.getLocation().y - y;
            return dx * dx + dy * dy < range * range;
        }
    }

    record Order(String target, String actor, String core, int shards, long seed, Scene scene) {
        String wire() { return json(List.of(target, actor, core, shards, seed, scene.wire())); }
        static Order read(String value) {
            var row = (List<?>) CoopJson.parse(value);
            return new Order((String) row.get(0), (String) row.get(1), (String) row.get(2),
                    Math.toIntExact(((Number) row.get(3)).longValue()), ((Number) row.get(4)).longValue(), Scene.read((String) row.get(5)));
        }
        boolean valid() {
            return !target.isBlank() && target.length() <= 180 && !actor.isBlank() && actor.length() <= 180
                    && core != null && CORES.contains(core) && shards >= 2 && shards <= RemnantFragments.MAX_SHARDS && scene.valid();
        }
    }

    static boolean scene(String payload) {
        try { return Scene.read(payload).valid(); }
        catch (RuntimeException malformed) { return false; }
    }

    static boolean atControlRoom(CampaignFleetAPI fleet, String payload) {
        return scene(payload) && fleet.getBattle() == null && Scene.read(payload).close(fleet, Math.max(300, fleet.getRadius() + 250));
    }

    static boolean valid(String id, String kind, String item, String payload, int quantity) {
        if (quantity != 1) return false;
        if (CHECK.equals(kind)) return id.matches("fragments-room\\.[a-f0-9-]{36}\\.proof") && CHECKS.contains(item) && scene(payload);
        if (TRAIT.equals(kind)) return id.matches("fragments-room\\.[a-f0-9-]{36}\\.threat") && "$ethosRuthless".equals(item) && payload.isEmpty();
        try {
            return item.isEmpty() && id.matches("fragments-room\\.[a-f0-9-]{36}\\.shards") && Order.read(payload).valid();
        } catch (RuntimeException malformed) { return false; }
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || fleet != sector.getPlayerFleet()) return "WAIT";
        String prior = receipts.get(effect.id());
        if (prior != null) {
            if (hash.equals(prior)) return "APPLIED";
            return (TECH_FAILED + ":" + hash).equals(prior) ? TECH_FAILED : "REVIEW";
        }
        if (CHECK.equals(effect.kind())) {
            if (!atControlRoom(fleet, effect.payload())) return "REFUSED";
            if (!eligible(sector, fleet, effect.item())) {
                if (!"TECH".equals(effect.item())) return "REFUSED";
                receipts.put(effect.id(), TECH_FAILED + ":" + hash);
                return TECH_FAILED;
            }
        } else {
            var order = Order.read(effect.payload());
            if (!order.actor().equals(effect.player()) || !order.scene().close(fleet, 100) || fleet.getBattle() != null) return "REFUSED";
            CareerBoard.table(sector.getPersistentData(), ORDERS).putIfAbsent(order.target(), order.wire());
        }
        receipts.put(effect.id(), hash);
        return "APPLIED";
    }

    static boolean techFailureReceipt(CareerTransfers.Effect effect, String status) {
        return TECH_FAILED.equals(status) && CHECK.equals(effect.kind()) && "TECH".equals(effect.item());
    }

    static boolean eligible(SectorAPI sector, CampaignFleetAPI fleet, String method) {
        if (fleet != sector.getPlayerFleet()) return false;
        if ("TECH".equals(method)) return new RemnantFragments().getHackScore() >= RemnantFragments.REQUIRED_HACK_SCORE;
        var cargo = fleet.getCargo();
        if (cargo == null) return false;
        if ("AI".equals(method)) return cargo.getCommodityQuantity(Commodities.ALPHA_CORE) >= 1 || cargo.getCommodityQuantity(Commodities.BETA_CORE) >= 1;
        return CHECKS.contains(method) && cargo.getCommodityQuantity(method) >= 1;
    }

    public static boolean deploy(SectorAPI sector, CombatEngineAPI engine, String target, String actor, String round) {
        if (sector == null || engine == null || !sector.getPersistentData().containsKey("coop.career." + ORDERS + ".v1")) return false;
        var orders = CareerBoard.table(sector.getPersistentData(), ORDERS);
        String saved = orders.get(target);
        if (saved == null) return false;
        var order = Order.read(saved);
        var context = engine.getContext();
        if (!order.actor().equals(actor) || !order.scene().close(sector.getPlayerFleet(), 100) || context == null
                || context.getPlayerGoal() == FleetGoal.ESCAPE || context.getOtherGoal() == FleetGoal.ESCAPE) return false;
        var manager = engine.getFleetManager(FleetSide.PLAYER);
        if (manager == null) return false;
        var members = create(order);
        var installed = new ArrayList<FleetMemberAPI>();
        try {
            for (var member : members) {
                installed.add(member);
                manager.addToReserves(member);
            }
            engine.addPlugin(new FragmentsBattleCreationPlugin.ForceDeployRemnantShards());
        } catch (RuntimeException | LinkageError failure) {
            installed.forEach(manager::removeFromReserves);
            throw failure;
        }
        orders.remove(target);
        sector.getPersistentData().put(DEPLOYED, json(List.of(actor, round, target)));
        sector.getMemoryWithoutUpdate().set("$nex_remFragments_deployedShards", true);
        return true;
    }

    static void advertise(SectorAPI sector, Map<String, Object> envelope) {
        envelope.put("fragmentsVersion", 1);
        if (sector.getPersistentData().get(DEPLOYED) instanceof String proof) envelope.put("fragmentsDeployed", proof);
    }

    static boolean matchesDeployment(Map<String, Object> save, String actor, String target, Object evidence) {
        if (!(evidence instanceof String wire) || wire.length() > 640) return false;
        try {
            var packet = (List<?>) CoopJson.parse(wire);
            if (packet.size() != 3 || !actor.equals(packet.get(0)) || !(packet.get(1) instanceof String id) || !target.equals(packet.get(2))) return false;
            var round = CoopEncounterRounds.get(save, id);
            return round != null && actor.equals(round.authority()) && actor.equals(round.initiator())
                    && round.players().contains(actor) && round.targets().contains(target);
        } catch (RuntimeException malformed) { return false; }
    }

    static void mirror(SectorAPI sector, Map<String, Object> state) {
        if (!(state.get("target") instanceof String target) || target.length() > 180 || sector.getIntelManager() == null) return;
        if (sector.getPersistentData().containsKey("coop.career." + ORDERS + ".v1")) {
            CareerBoard.table(sector.getPersistentData(), ORDERS).keySet().removeIf(id -> !id.equals(target));
        }
        var manager = sector.getIntelManager();
        var existing = manager.getIntel(Waypoint.class).stream().filter(i -> !i.isEnded() && !i.isEnding()).findFirst().orElse(null);
        if (!(state.get("scene") instanceof String raw) || !scene(raw) || !(state.get("title") instanceof String title) || title.length() > 240) {
            if (existing instanceof Waypoint waypoint) waypoint.endImmediately();
            return;
        }
        if (existing instanceof Waypoint waypoint) {
            waypoint.scene = raw;
            waypoint.title = title;
        } else {
            manager.addIntel(new Waypoint(raw, title), true);
        }
    }

    private static final class Waypoint extends BaseIntelPlugin {
        private String scene, title;
        private Waypoint(String scene, String title) { this.scene = scene; this.title = title; }
        @Override public String getName() { return title; }
        @Override public String getIcon() { return "graphics/icons/derelict.png"; }
        @Override public SectorEntityToken getMapLocation(SectorMapAPI map) {
            var point = Scene.read(scene);
            var system = CoopWorldIdentityRegistry.resolveLocation(Global.getSector(), point.location());
            return system == null ? null : system.createToken(point.x(), point.y());
        }
        @Override public void createSmallDescription(com.fs.starfarer.api.ui.TooltipMakerAPI info, float width, float height) {
            info.addPara("前往标记处的原任务地点，再从待处理事项打开本人的行动选项。", 0);
        }
    }

    private static List<FleetMemberAPI> create(Order order) {
        var random = new Random(order.seed());
        var members = new ArrayList<FleetMemberAPI>();
        for (int i = 0; i < order.shards(); i++) {
            var variant = i < order.shards() / 2 ? "shard_left_Attack" : "shard_right_Attack";
            var member = Global.getFactory().createFleetMember(FleetMemberType.SHIP, variant);
            member.setCaptain(Misc.getAICoreOfficerPlugin(order.core()).createPerson(order.core(), Factions.OMEGA, random));
            NexUtilsFleet.setClonedVariant(member, false);
            member.getVariant().addTag(Tags.SHIP_LIMITED_TOOLTIP);
            member.getVariant().addTag(Tags.VARIANT_CONSISTENT_WEAPON_DROPS);
            member.getRepairTracker().setCR(member.getRepairTracker().getMaxCR());
            member.setOwner(0);
            member.setAlly(true);
            members.add(member);
        }
        return members;
    }
}
