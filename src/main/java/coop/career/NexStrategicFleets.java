package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteData;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteSegment;
import coop.compat.CoopNexPublicAccess;
import coop.compat.CoopNexerelinCompat;
import coop.config.CoopNexVersions;
import coop.fleet.CoopGuestMirrorHandle;
import coop.util.CoopLog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexPublicAccess.invoke;

final class NexStrategicFleets {
    static final String PREFIX = "nex.strategy.";
    private static final String TYPE = "exerelin.campaign.intel.specialforces.SpecialForcesIntel";
    private static final String PERSONAL = "exerelin.campaign.intel.specialforces.PlayerSpecialForcesIntel";
    private static final String COMMANDS = "com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Nex_SpecialForcesCommands";
    private static final String RECALL = "RECALL";
    private static final Set<String> CLASSES = Set.of(TYPE, PERSONAL);
    private final SectorAPI sector;
    private final String host;
    private final Map<String, RecallOffer> recalls = new LinkedHashMap<>();

    NexStrategicFleets(SectorAPI sector, String host) {
        this.sector = sector;
        this.host = host;
    }

    void clearOffers() {
        recalls.clear();
    }

    private record RecallState(IntelInfoPlugin intel, RouteData route, RouteSegment segment, Object ai, Object task,
                               String phase, SectorEntityToken target, String targetId, CampaignFleetAPI fleet,
                               CampaignFleetAPI actor, String nativeId, String faction) {
        boolean same(RecallState next) {
            return intel == next.intel && route == next.route && segment == next.segment && ai == next.ai
                    && task == next.task && phase.equals(next.phase) && target == next.target && targetId.equals(next.targetId)
                    && fleet == next.fleet && actor == next.actor && nativeId.equals(next.nativeId) && faction.equals(next.faction);
        }
    }

    private record RecallOffer(RecallState state, String revision) {}

    List<CareerBoard.Card> cards(String player) {
        return cards(player, Set.of());
    }

    List<CareerBoard.Card> cards(String player, Set<IntelInfoPlugin> alreadyReported) {
        var manager = sector.getIntelManager();
        boolean isHost = host.equals(player);
        CampaignFleetAPI actor = isHost ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(player);
        if (manager == null || actor == null) {
            if (isHost) clearOffers();
            return List.of();
        }
        String commission = PersonalCommissions.forPlayer(sector, player);
        String faction = commission;
        if (faction.isBlank() && actor.getFaction() != null) faction = actor.getFaction().getId();
        var rows = new LinkedHashMap<String, CareerBoard.Card>();
        var eligible = new LinkedHashMap<String, RecallState>();
        boolean supportsNativeOrders = (isHost || !commission.isBlank()) && supportsNativeOrders();
        boolean recallEnabled = isHost && supportsNativeOrders;
        for (IntelInfoPlugin intel : manager.getIntel()) {
            if (rows.size() == 48) break;
            if (intel == null || alreadyReported.contains(intel) || !CLASSES.contains(intel.getClass().getName()) || intel.isHidden()
                    || intel.isEnding() || intel.isEnded()) continue;
            try {
                var row = inspect(intel, actor, faction, isHost, host);
                if (row == null) continue;
                if (rows.putIfAbsent(row.id(), row) != null) {
                    eligible.remove(row.id());
                    continue;
                }
                if (recallEnabled) {
                    var state = recallState(intel, actor);
                    if (state != null) eligible.put(row.id(), state);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                // The optional Nex engine or a superseded task can disappear during campaign reload.
                // Existing gameplay and other career cards continue to work.
            }
        }
        if (isHost) {
            recalls.keySet().retainAll(eligible.keySet());
            eligible.forEach((id, state) -> {
                var offer = recalls.get(id);
                if (offer == null || !offer.state().same(state)) {
                    offer = new RecallOffer(state, UUID.randomUUID().toString());
                    recalls.put(id, offer);
                }
                var row = rows.get(id);
                rows.put(id, new CareerBoard.Card(id, row.group(), row.title(), row.detail(), row.owner(), row.target(),
                        row.state(), offer.revision(), List.of(new CareerBoard.Choice(RECALL, "召回至我的舰队"))));
            });
        }
        if (supportsNativeOrders) {
            String poolFaction = isHost ? faction : commission;
            for (var card : NexStrategicPools.cards(sector, player, poolFaction)) rows.put(card.id(), card);
        }
        return List.copyOf(rows.values());
    }

    private boolean supportsNativeOrders() {
        if (Global.getSector() != sector || Global.getSettings() == null) return false;
        var runtime = CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        return runtime.enabled() && runtime.dependenciesPresent()
                && "0.12.2d".equals(CoopNexVersions.identity(runtime.nexerelin().version()));
    }

    private static RecallState recallState(IntelInfoPlugin intel, CampaignFleetAPI actor) throws ReflectiveOperationException {
        if (!PERSONAL.equals(intel.getClass().getName()) || !Boolean.TRUE.equals(invoke(intel, "isPlayer"))
                || actor.getBattle() != null || !(invoke(intel, "getRoute") instanceof RouteData route)) return null;
        var fleet = route.getActiveFleet();
        var segment = route.getCurrent();
        if (fleet == null || fleet == actor || !fleet.isAlive() || fleet.getBattle() != null || segment == null
                || fleet.getContainingLocation() == null || fleet.getLocation() == null || actor.getContainingLocation() == null
                || invoke(type(intel, TYPE), "getIntelFromMemory", fleet) != intel) return null;
        if (!(invoke(intel, "getId") instanceof String id) || id.isBlank()
                || !(invoke(intel, "getFaction") instanceof FactionAPI faction) || faction.getId() == null
                || fleet.getFaction() == null || !faction.getId().equals(fleet.getFaction().getId())) return null;
        Object ai = invoke(intel, "getRouteAI");
        if (ai == null || !(invoke(ai, "getCurrentTaskType") instanceof Enum<?> phase)) return null;
        Object task = invoke(ai, "getCurrentTask");
        if (task == null || "DISBAND".equals(phase.name())) return null;
        var target = (SectorEntityToken) invoke(task, "getEntity");
        if ("FOLLOW_PLAYER".equals(phase.name()) && target == actor) return null;
        return new RecallState(intel, route, segment, ai, task, phase.name(), target,
                Objects.toString(target == null ? null : target.getId(), ""), fleet, actor, id, faction.getId());
    }

    String execute(String player, CareerBoard.Card card, String choice) {
        if (!host.equals(player) || !player.equals(card.owner()) || !RECALL.equals(choice) || Global.getSector() != sector)
            return "只能召回本人原生拥有的争霸特遣舰队";
        cards(player);
        var offer = recalls.get(card.id());
        if (offer == null || !offer.revision().equals(card.revision())) return "舰队或原生命令已变化，请刷新";
        var state = offer.state();
        recalls.remove(card.id());
        try {
            Object commands = CoopNexPublicAccess.construct(type(state.intel(), COMMANDS));
            // Same native task and duration as the Nexerelin command panel's Follow order.
            Object follow = invoke(commands, "generateTask", "follow_player", state.actor());
            CoopNexPublicAccess.setField(follow, "time", 100000f);
            invoke(state.ai(), "assignTask", follow);
            var segment = state.route().getCurrent();
            if (segment != null && segment.getDestination() == state.actor() && invoke(state.ai(), "getCurrentTask") == follow)
                return "已下达原生跟随命令，舰队正在召回";
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Native special-forces recall needs review " + state.nativeId(), ex);
        }
        return "原生召回状态待核对";
    }

    private static Class<?> type(IntelInfoPlugin intel, String name) throws ClassNotFoundException {
        return Class.forName(name, false, intel.getClass().getClassLoader());
    }

    static CareerBoard.Card inspect(IntelInfoPlugin intel, CampaignFleetAPI actor, String faction,
                                    boolean isHost, String host) throws ReflectiveOperationException {
        Object routes = CoopNexPublicAccess.invoke(intel, "getRoute");
        if (!(routes instanceof RouteData route) || route.getSeed() == null || route.getSource() == null) return null;
        boolean playerOwned = Boolean.TRUE.equals(CoopNexPublicAccess.invoke(intel, "isPlayer"));
        var fleet = route.getActiveFleet();
        if (playerOwned) {
            if (!isHost) return null;
        } else {
            Object fleetFaction = CoopNexPublicAccess.invoke(intel, "getFaction");
            if (!(fleetFaction instanceof FactionAPI nativeFaction) || !nativeFaction.getId().equals(faction)
                    || fleet == null || !fleet.isAlive()
                    || fleet.getVisibilityLevelTo(actor) != VisibilityLevel.COMPOSITION_AND_FACTION_DETAILS)
                return null;
        }

        Object ai = CoopNexPublicAccess.invoke(intel, "getRouteAI");
        if (ai == null) return null;
        Object current = CoopNexPublicAccess.invoke(ai, "getCurrentTask");
        Object phase = CoopNexPublicAccess.invoke(ai, "getCurrentTaskType");
        if (!(phase instanceof Enum<?> taskType)) return null;
        var target = current == null ? null : (SectorEntityToken) CoopNexPublicAccess.invoke(current, "getEntity");
        var segment = route.getCurrent();
        if (target == null && segment != null) target = segment.getDestination();
        String targetId = label(target == null ? null : target.getId(), 200);
        String targetName = label(target == null ? null : target.getName(), 120);
        var location = fleet == null ? null : fleet.getContainingLocation();
        var point = fleet == null ? null : fleet.getLocation();
        String position = location == null ? "" : label(location.getName(), 120);
        if (fleet == null && playerOwned && segment != null) {
            point = route.getInterpolatedHyperLocation();
            if (point != null) position = "超空间航线估计";
        }
        if (point != null && Float.isFinite(point.x) && Float.isFinite(point.y)) {
            position += " 网格 " + Math.round(point.x / 500f) + "，" + Math.round(point.y / 500f);
        }
        String detail = "行动 " + taskType.name();
        if (!position.isBlank()) detail += " · 位置 " + position;
        if (!targetName.isBlank()) detail += " · 目标 " + targetName;
        String title = label(CoopNexPublicAccess.invoke(intel, "getFleetName"), 200);
        if (title.isBlank()) title = "争霸特遣舰队";
        String id = PREFIX + CareerBoard.hash(route.getSource() + ":" + route.getSeed());
        return CareerBoard.Card.of(id, 11, title, detail, playerOwned ? host : "", targetId, "行动中",
                taskType.name() + ":" + route.getCurrentIndex(), List.of());
    }

    private static String label(Object value, int limit) {
        String text = Objects.toString(value, "").replace("\0", "");
        if (text.length() <= limit) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit);
    }
}
