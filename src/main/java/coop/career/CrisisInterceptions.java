package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.events.TriTachyonHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.ttcr.TriTachyonCommerceRaiding;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel;
import com.fs.starfarer.api.impl.campaign.intel.raid.BaseRaidStage;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import coop.colony.CoopColonyProvenance;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopNexCrisisTarget;
import coop.fleet.CoopMirrorTags;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** A crisis contact is an ordinary local fleet dialog; only a player's native Engage starts an invitation. */
final class CrisisInterceptions {
    private static final String PREFIX = "crisis-contact.";
    private static final CareerBoard.Choice CONTACT = new CareerBoard.Choice("OPEN_NATIVE_CONTACT", "选择拦截舰队");

    private CrisisInterceptions() {}

    static List<CareerBoard.Card> cards(SectorAPI sector, CampaignFleetAPI actor, String owner,
                                       Map<String, IntelInfoPlugin> active) {
        if (actor == null || active.isEmpty()) return List.of();
        var memory = sector.getMemoryWithoutUpdate();
        Object knownRoutes = memory == null ? null : memory.get(RouteManager.KEY);
        var routes = knownRoutes instanceof RouteManager manager ? manager : null;
        var rows = new LinkedHashMap<String, CareerBoard.Card>();
        for (var item : active.entrySet()) {
            IntelInfoPlugin intel = item.getValue();
            if (intel.isHidden() || intel.isEnded() || intel.isEnding()) continue;
            for (var fleet : liveFleets(sector, intel, routes, owner, actor.getContainingLocation())) {
                if (!available(actor) || !canReach(actor, fleet)) continue;
                var visibility = fleet.getVisibilityLevelTo(actor);
                if (visibility == null || visibility == VisibilityLevel.NONE) continue;
                String target = fleet.getId();
                if (target == null || target.isBlank() || target.length() > 200 || target.indexOf('\0') >= 0) continue;
                var bridge = CoopBattleBridge.active();
                if (bridge != null && bridge.holdsCampaignTargetId(target)) continue;
                String name = Objects.toString(fleet.getName(), "").replace('\0', ' ');
                if (name.length() > 380) name = name.substring(0, 380);
                rows.putIfAbsent(target, CareerBoard.Card.of(PREFIX + CareerBoard.hash(target), 8,
                        "危机舰队拦截", name, owner, target, "可接触", item.getKey(), List.of(CONTACT)));
            }
        }
        return List.copyOf(rows.values());
    }

    private static List<CampaignFleetAPI> liveFleets(SectorAPI sector,IntelInfoPlugin intel,RouteManager routes,String owner,
                                                   LocationAPI actorLocation) {
        if (intel instanceof TriTachyonCommerceRaiding raiding) return commerceRaiders(sector, raiding, actorLocation);
        if (intel instanceof GenericRaidFGI raid && !raid.isAborted() && !raid.isFailed() && !raid.isSucceeded()
                && raid.getParams() != null) {
            if (!CoopNexCrisisTarget.isBlockade(raid)) return raid.getParams().playerTargeted ? raid.getFleets() : List.of();
            var target=CoopNexCrisisTarget.blockadeMarket(sector,raid);
            if (target==null) return List.of();
            if (raid.getParams().playerTargeted || owner.equals(CoopColonyProvenance.owner(target))
                    || target.getFactionId().equals(PersonalCommissions.forPlayer(sector,owner))) return raid.getFleets();
            return List.of();
        }
        if (routes == null || !(intel instanceof RaidIntel raid) || raid.isFailed()) return List.of();
        MarketAPI market;
        if (raid instanceof PunitiveExpeditionIntel expedition && expedition.getOutcome() == null) {
            market = expedition.getTarget();
        } else if (raid instanceof HegemonyInspectionIntel inspection && inspection.getOutcome() == null) {
            market = inspection.getTarget();
            var economy = sector.getEconomy();
            if (market == null || economy == null || economy.getMarket(market.getId()) != market) return List.of();
        } else {
            market = CoopNexCrisisTarget.market(raid);
            if (market==null || sector.getEconomy()==null || sector.getEconomy().getMarket(market.getId())!=market) return List.of();
        }
        if (market == null || !market.isInEconomy() || !market.isPlayerOwned()) return List.of();
        return routes.getRoutesForSource(raid.getRouteSourceId()).stream()
                .filter(route -> route.getSpawner() == raid && !BaseRaidStage.STRAGGLER.equals(route.getCustom()))
                .map(RouteManager.RouteData::getActiveFleet).toList();
    }

    private static List<CampaignFleetAPI> commerceRaiders(SectorAPI sector, TriTachyonCommerceRaiding raiding,
                                                         LocationAPI actorLocation) {
        var memory = sector.getMemoryWithoutUpdate();
        var player = sector.getPlayerMemoryWithoutUpdate();
        if (actorLocation == null || memory == null || memory.get(TriTachyonCommerceRaiding.KEY) != raiding
                || player == null || player.getBoolean(TriTachyonHostileActivityFactor.COUNTER_RAIDED_TRITACH))
            return List.of();
        // Unlike the mercenary expedition, commerce raiders are independent fleets in each system.
        return actorLocation.getFleets().stream()
                .filter(fleet -> fleet != null && fleet.getMemoryWithoutUpdate() != null)
                .filter(TriTachyonHostileActivityFactor::isCommerceRaider)
                .toList();
    }

    static boolean isContact(CareerBoard.Card card, String choice) {
        return card.group() == 8 && card.id().startsWith(PREFIX) && CONTACT.id().equals(choice);
    }

    /** Null means the player has yet to close the Intel screen or another campaign dialog. */
    static String open(SectorAPI sector, CareerBoard.Card card, boolean guest) {
        var ui = sector.getCampaignUI();
        if (ui == null || ui.getCurrentCoreTab() != null || ui.getCurrentInteractionDialog() != null) return null;
        var player = sector.getPlayerFleet();
        if (!available(player) || player.getContainingLocation() == null) return "玩家舰队目前无法发起拦截";
        CampaignFleetAPI target = null;
        for (var fleet : player.getContainingLocation().getFleets()) {
            if (!canReach(player, fleet) || !fleet.isVisibleToPlayerFleet()) continue;
            var memory = fleet.getMemoryWithoutUpdate();
            String targetId = !guest ? fleet.getId() : memory == null ? null : memory.getString(CoopMirrorTags.NPC_MIRROR_TAG);
            if (!card.target().equals(targetId)) continue;
            if (target != null) return "拦截目标不再唯一，请重新选择";
            target = fleet;
        }
        if (target == null) return "拦截舰队已不可接触，请确认位置和感应范围";
        var bridge = CoopBattleBridge.active();
        if (bridge != null && bridge.holdsCampaignTargetId(card.target())) return "这支舰队正在其他联机交战中";
        return ui.showInteractionDialog(target) ? "已打开原生遭遇，请选择是否交战" : "未能打开遭遇，请从地图接触舰队";
    }

    private static boolean available(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isInHyperspaceTransition()
                && fleet.getBattle() == null;
    }

    private static boolean canReach(CampaignFleetAPI actor, CampaignFleetAPI target) {
        return target != actor && available(target) && !target.isPlayerFleet() && !target.isStationMode()
                && NativeCareerMissions.near(actor, target);
    }
}
