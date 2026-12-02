package coop.compat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import coop.compat.CoopNexCommandLedger.Offer;
import coop.compat.CoopNexCommandLedger.PreconditionFailed;
import coop.fleet.CoopGuestMirrorHandle;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexPublicAccess.invoke;

/** Native movement only for real Nex units supplied by an authenticated guest fleet. */
final class CoopNexGroundOwnerActions {
    private static final String MOVE = "ACTOR_GROUND_MOVE";
    private static final String BATTLE = "exerelin.campaign.intel.groundbattle.GroundBattleIntel";
    private static final int LIMIT = 96;
    private static final String OWNER_PROOF = "coop.ground.nativeSource.v1";
    private final Supplier<SectorAPI> sectors;

    private record GroundMove(Offer offer, Object battle, Object unit, Object destination) {}

    CoopNexGroundOwnerActions(Supplier<SectorAPI> sectors) {
        this.sectors = sectors;
    }

    static boolean owned(Offer offer) { return MOVE.equals(offer.action()); }

    List<Offer> catalogue(String owner) throws ReflectiveOperationException {
        return plans(owner).stream().map(GroundMove::offer).toList();
    }

    private List<GroundMove> plans(String actor) throws ReflectiveOperationException {
        SectorAPI sector = sectors.get();
        if (sector == null || sector.getIntelManager() == null || actor == null || actor.isBlank()) return List.of();
        CampaignFleetAPI source = CoopGuestMirrorHandle.current(actor);
        if (source == null || source == sector.getPlayerFleet() || source.getBattle() != null) return List.of();
        var battleType = Class.forName(BATTLE, false, CoopNexerelinCompat.scriptClassLoader());
        var infos = sector.getIntelManager().getIntel();
        if (infos == null || infos.size() > 4096) return List.of();
        var out = new ArrayList<GroundMove>();
        for (var intel : infos) {
            if (!battleType.isInstance(intel) || intel.isHidden() || intel.isEnded() || intel.isEnding()
                    || yes(intel, "isResolving") || invoke(intel, "getOutcome") != null
                    || !yes(intel, "isFleetInRange", source)) continue;
            var units = invoke(intel, "getAllUnits");
            var industries = invoke(intel, "getIndustries");
            if (!(units instanceof Collection<?> rows) || rows.size() > 512
                    || !(industries instanceof Collection<?> sites) || sites.size() > 128) continue;
            int turn = ((Number) invoke(intel, "getTurnNum")).intValue();
            for (Object unit : rows) {
                if (out.size() >= LIMIT) return List.copyOf(out);
                if (unit == null || yes(unit, "isPlayer") || !yes(unit, "isDeployed")
                        || yes(unit, "isReorganizing") || yes(unit, "isWithdrawing")
                        || yes(unit, "isAttackPrevented")) continue;
                if (!(invoke(unit, "getFleet") instanceof CampaignFleetAPI nativeSource)
                        || !verifySource(unit, nativeSource, source, actor)) continue;
                int count = ((Number) invoke(unit, "getSize")).intValue();
                int cost = ((Number) invoke(unit, "getDeployCost")).intValue();
                if (count <= 0 || cost <= 0) continue;
                boolean attacker = yes(unit, "isAttacker");
                var side = invoke(intel, "getSide", attacker);
                int points = ((Number) invoke(side, "getMovementPointsRemaining")).intValue();
                Object current = invoke(unit, "getLocation");
                Object destination = invoke(unit, "getDestination");
                if (current == null || destination == null && points < cost) continue;
                String id = (String) CoopNexPublicAccess.field(unit, "id");
                if (id == null || id.isBlank() || id.length() > 128) continue;
                String from = industryId(current);
                String previous = destination == null ? "" : industryId(destination);
                if (from == null || previous == null) continue;
                String revision = hash(List.of(actor, nativeSource.getId(), id, turn, attacker ? "attack" : "defend",
                        count, cost, points, from, previous));
                String name = safeLabel(invoke(unit, "getName"));
                for (Object site : sites) {
                    if (out.size() >= LIMIT) return List.copyOf(out);
                    if (site == null || site == current || site == destination) continue;
                    String target = industryId(site);
                    if (target == null) continue;
                    String title = name + "：移动到 " + safeLabel(invoke(site, "getName"));
                    var offer = new Offer(hash(List.of(MOVE, revision, target)), MOVE, "nex.ground." + id,
                            target, revision, title, "本人来源舰队的 " + count + " 名地面部队，消耗本方原生移动点 " + cost);
                    out.add(new GroundMove(offer, intel, unit, site));
                }
            }
        }
        return List.copyOf(out);
    }

    @SuppressWarnings("unchecked")
    String execute(String actor, Offer offer) throws Exception {
        final GroundMove plan;
        try {
            plan = plans(actor).stream().filter(move -> move.offer().equals(offer)).findFirst().orElse(null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            throw new PreconditionFailed("无法复核地面部队来源、回合及移动权限");
        }
        if (plan == null) throw new PreconditionFailed("该部队来源、战场回合或目的地已经变化");
        invoke(plan.unit(), "setDestination", plan.destination());
        if (invoke(plan.unit(), "getDestination") != plan.destination())
            throw new IllegalStateException("原生地面部队未接受目的地");
        int turn = ((Number) invoke(plan.battle(), "getTurnNum")).intValue();
        var nativeData = (Map<String, Object>) CoopNexPublicAccess.field(plan.unit(), "data");
        nativeData.put("coop.ground.moveOrder.v1", turn + ":" + offer.argument());
        return "原生地面部队已收到移动命令";
    }

    /** The first proof comes only from the authoritative session's exact live mirror. */
    @SuppressWarnings("unchecked")
    private static boolean verifySource(Object unit, CampaignFleetAPI original, CampaignFleetAPI current,
                                        String actor) throws ReflectiveOperationException {
        String fleetId = original.getId();
        if (fleetId == null || fleetId.isBlank() || fleetId.length() > 200) return false;
        if (!(CoopNexPublicAccess.field(unit, "data") instanceof Map<?, ?> nativeData)) return false;
        String record = json(List.of(actor, fleetId));
        Object saved = nativeData.get(OWNER_PROOF);
        if (saved != null) return record.equals(saved);
        if (original != current) return false;
        ((Map<String, Object>) nativeData).put(OWNER_PROOF, record);
        return true;
    }

    private static boolean yes(Object target, String method, Object... args) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(invoke(target, method, args));
    }

    private static String industryId(Object site) throws ReflectiveOperationException {
        return invoke(site, "getIndustry") instanceof Industry industry ? industry.getId() : null;
    }

    private static String hash(Object value) {
        return UUID.nameUUIDFromBytes(json(value).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String safeLabel(Object value) {
        String name = Objects.toString(value, "").replace('\n', ' ').replace('\r', ' ').replace('\0', ' ');
        return name.substring(0, Math.min(name.length(), 200));
    }
}
