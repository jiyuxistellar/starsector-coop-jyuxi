package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteData;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteSegment;
import com.fs.starfarer.api.impl.campaign.intel.raid.BaseRaidStage;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static coop.compat.CoopNexPublicAccess.invoke;

/** Versioned recall of the exact native routes attached to one existing guest-paid invasion. */
final class NexGuestTravelRecall {
    static final String CHOICE = "RECALL";
    private static final int TRAVEL = 2;
    private static final int MAX_ROUTES = 64;
    private static final int MAX_SEGMENTS = 32;
    private final SectorAPI sector;
    private final Map<String, Offer> offers = new LinkedHashMap<>();

    private record Endpoint(SectorEntityToken entity, String id, String unnamedPosition) {
        boolean same(Endpoint other) {
            return entity == other.entity && id.equals(other.id) && unnamedPosition.equals(other.unnamedPosition);
        }
    }

    private record Segment(RouteSegment original, Endpoint from, Endpoint destination, Integer id, float duration) {
        boolean same(Segment other) {
            return original == other.original && from.same(other.from) && destination.same(other.destination)
                    && Objects.equals(id, other.id) && Float.compare(duration, other.duration) == 0;
        }
    }

    private record Route(RouteData original, CampaignFleetAPI fleet, RouteSegment current, Long seed, long timestamp,
                         List<Segment> segments) {
        boolean same(Route other) {
            if (original != other.original || fleet != other.fleet || current != other.current
                    || timestamp != other.timestamp || !Objects.equals(seed, other.seed)
                    || segments.size() != other.segments.size()) return false;
            for (int i = 0; i < segments.size(); i++) {
                if (!segments.get(i).same(other.segments.get(i))) return false;
            }
            return true;
        }
    }

    private record Snapshot(RaidIntel intel, RouteManager manager, MarketAPI home, MarketAPI target,
                            SectorEntityToken homeEntity, SectorEntityToken targetEntity, List<Route> routes) {
        boolean same(Snapshot other) {
            if (intel != other.intel || manager != other.manager || home != other.home || target != other.target
                    || homeEntity != other.homeEntity
                    || targetEntity != other.targetEntity || routes.size() != other.routes.size()) return false;
            for (int i = 0; i < routes.size(); i++) {
                if (!routes.get(i).same(other.routes.get(i))) return false;
            }
            return true;
        }
    }

    private record Offer(Snapshot snapshot, String version) {}

    NexGuestTravelRecall(SectorAPI sector) {
        this.sector = sector;
    }

    void clear() {
        offers.clear();
    }

    void forget(String order) {
        offers.remove(order);
    }

    String offer(String order, RaidIntel nativeIntel, MarketAPI home, MarketAPI target, String source)
            throws ReflectiveOperationException {
        var snapshot = inspect(nativeIntel, home, target, source);
        if (snapshot == null) {
            forget(order);
            return "";
        }
        var existing = offers.get(order);
        if (existing != null && existing.snapshot().same(snapshot)) return existing.version();
        var next = new Offer(snapshot, UUID.randomUUID().toString());
        offers.put(order, next);
        return next.version();
    }

    String recall(String order) throws ReflectiveOperationException {
        var offer = offers.remove(order);
        if (offer == null) return "召回路线已变化，请刷新";
        var snapshot = offer.snapshot();
        var intel = snapshot.intel();
        invoke(intel, "abortStrategicAction");
        var outcome = invoke(intel, "getOutcome");
        boolean returned = outcome instanceof Enum<?> result && "OTHER".equals(result.name())
                && intel.getFailStage() == TRAVEL && snapshot.routes().stream()
                .allMatch(route -> homeward(route.original(), snapshot.homeEntity()));
        return returned ? "原生舰队已获返航命令，退款以委托回执为准" : "原生召回已提交，返航待核对";
    }

    private static boolean homeward(RouteData route, SectorEntityToken destination) {
        var segments = route.getSegments();
        return BaseRaidStage.STRAGGLER.equals(route.getCustom()) && !segments.isEmpty()
                && segments.get(0).getDestination() == destination;
    }

    private Snapshot inspect(RaidIntel intel, MarketAPI home, MarketAPI target, String source)
            throws ReflectiveOperationException {
        if (!NexInvasionReceipts.isStockInvasion(intel) || intel.isEnding() || intel.isEnded()
                || intel.getCurrentStage() != TRAVEL || intel.getActionStage() == null
                || intel.getStageIndex(intel.getActionStage()) != TRAVEL + 1 || !source.equals(intel.getRouteSourceId())
                || home == null || target == null || invoke(intel, "getMarketFrom") != home
                || invoke(intel, "getTarget") != target || invoke(intel, "getOutcome") != null) return null;
        var homeEntity = home.getPrimaryEntity();
        var targetEntity = target.getPrimaryEntity();
        var memory = sector.getMemoryWithoutUpdate();
        if (homeEntity == null || targetEntity == null || sector.getHyperspace() == null || memory == null
                || !(memory.get(RouteManager.KEY) instanceof RouteManager manager)) return null;
        var routes = manager.getRoutesForSource(source);
        if (routes == null || routes.isEmpty() || routes.size() > MAX_ROUTES) return null;
        List<Route> approved = new ArrayList<>();
        for (var route : routes) {
            if (route == null) return null;
            if (BaseRaidStage.STRAGGLER.equals(route.getCustom())) continue;
            var current = route.getCurrent();
            var fleet = route.getActiveFleet();
            if (route.getSpawner() != intel || route.getMarket() != home || !source.equals(route.getSource())
                    || current == null || route.isExpired() || fleet != null && (!fleet.isAlive() || fleet.getBattle() != null
                    || invoke(intel, "getRouteFromFleet", fleet) != route)) return null;
            var segments = route.getSegments();
            if (segments == null || segments.isEmpty() || segments.size() > MAX_SEGMENTS
                    || segments.stream().noneMatch(segment -> segment == current)) return null;
            List<Segment> path = new ArrayList<>();
            for (var segment : segments) {
                if (segment == null || !Float.isFinite(segment.daysMax)) return null;
                var from = endpoint(segment.getFrom());
                var to = endpoint(segment.getDestination());
                if (from == null || to == null) return null;
                path.add(new Segment(segment, from, to, segment.id, segment.daysMax));
            }
            approved.add(new Route(route, fleet, current, route.getSeed(), route.getTimestamp(), List.copyOf(path)));
        }
        return approved.isEmpty() ? null
                : new Snapshot(intel, manager, home, target, homeEntity, targetEntity, List.copyOf(approved));
    }

    private static Endpoint endpoint(SectorEntityToken entity) {
        if (entity == null) return new Endpoint(null, "", "");
        String id = entity.getId();
        if (id != null && !id.isBlank()) return new Endpoint(entity, id, "");
        var location = entity.getContainingLocation();
        var point = entity.getLocation();
        if (location == null || location.getId() == null || location.getId().isBlank() || point == null
                || !Float.isFinite(point.x) || !Float.isFinite(point.y)) return null;
        return new Endpoint(entity, "", location.getId() + "|" + Float.toHexString(point.x) + "|" + Float.toHexString(point.y));
    }
}
