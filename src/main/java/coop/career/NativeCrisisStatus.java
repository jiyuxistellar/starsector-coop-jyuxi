package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.intel.events.BaseEventIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.RemnantHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.group.BlockadeFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.FGRaidAction;
import com.fs.starfarer.api.impl.campaign.intel.group.FleetGroupIntel;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

final class NativeCrisisStatus {
    record Status(String market, List<String> pages) {
        String detail() { return pages.isEmpty() ? "" : pages.get(0); }
    }

    private static Status status(String market, List<String> entries) {
        var pages = new ArrayList<String>();
        var detail = new StringBuilder();
        for (String entry : entries) {
            if (detail.length() > 0 && detail.length() + entry.length() + 3 > 1000) {
                pages.add(detail.toString());
                detail.setLength(0);
            }
            if (detail.length() > 0) detail.append(" · ");
            detail.append(entry);
        }
        if (detail.length() > 0) pages.add(detail.toString());
        return new Status(market,List.copyOf(pages));
    }

    static Status inspect(IntelInfoPlugin intel, RouteManager routes) {
        if (intel instanceof HegemonyInspectionIntel inspection) {
            return raid(inspection, inspection.getTarget(), inspection.getOutcome(), routes);
        }
        if (intel instanceof PunitiveExpeditionIntel expedition) {
            return raid(expedition, expedition.getTarget(), expedition.getOutcome(), routes);
        }
        if (intel instanceof FleetGroupIntel group) return group(group);
        if (intel instanceof BaseEventIntel event) return event(event);
        return new Status("",List.of());
    }

    private static Status raid(RaidIntel raid, MarketAPI market, Enum<?> outcome, RouteManager routes) {
        var details = new ArrayList<String>();
        int stage = raid.getCurrentStage();
        int actionStage = raid.getStageIndex(raid.getActionStage());
        details.add("远征阶段 " + (stage + 1));
        addMarket(details, market);
        if (outcome != null) details.add("结果 " + outcome.name());
        else if (raid.getFailStage() >= 0) details.add("远征已失败");
        else if (!raid.isEnded() && !raid.isEnding() && stage < actionStage) addEta(details, raid.getETA());
        if (routes != null && raid.getRouteSourceId() != null) {
            var fleets = routes.getRoutesForSource(raid.getRouteSourceId()).stream()
                    .map(RouteManager.RouteData::getActiveFleet);
            addFleets(details, fleets);
        }
        return status(marketId(market),details);
    }

    private static Status group(FleetGroupIntel group) {
        var details = new ArrayList<String>();
        var action = group.getCurrentAction();
        if (action != null && action.getId() != null) details.add("远征阶段 " + shorten(action.getId(), 50));
        MarketAPI market = null;
        var payload = group instanceof GenericRaidFGI raid ? raid.getRaidAction() : null;
        if (group instanceof BlockadeFGI blockade && blockade.getBlockadeParams() != null) {
            market = blockade.getBlockadeParams().specificMarket;
        } else if (payload instanceof FGRaidAction raid && raid.getParams() != null
                && !raid.getParams().allowAnyHostileMarket && raid.getParams().allowedTargets != null) {
            var markets = raid.getParams().allowedTargets.stream().filter(Objects::nonNull)
                    .filter(MarketAPI::isInEconomy).distinct().toList();
            if (markets.size() == 1) market = markets.get(0);
            if (markets.size() > 1) {
                markets.stream().map(MarketAPI::getName).map(name -> shorten(name,48))
                        .filter(name -> !name.isBlank()).distinct().sorted().forEach(name -> details.add("目标市场 " + name));
            }
        }
        addMarket(details, market);
        if (group.isAborted() || group.isFailed()) details.add("攻势已停止");
        else if (group.isSucceeded()) details.add("攻势已完成");
        else if (!group.isEnding() && !group.isEnded() && payload != null && payload.getId() != null
                && (group.isSpawnedFleets() || group.getRoute() != null)) {
            if (action != payload) addEta(details, group.getETAUntil(payload.getId()));
            else if (payload instanceof FGRaidAction raid && !raid.isActionFinished()) {
                float days = raid.getEstimatedDaysToComplete();
                if (Float.isFinite(days) && days > 0f) details.add("进攻阶段剩余 " + (long) Math.ceil(days) + " 天");
            }
        }
        addFleets(details, group.getFleets().stream());
        return status(marketId(market),details);
    }

    private static Status event(BaseEventIntel event) {
        var details = new ArrayList<String>();
        var stage = event.getLastActiveStage(true);
        if (stage != null && stage.id instanceof Enum<?> id) details.add("危机阶段 " + id.name());
        for (var factor : event.getFactors()) {
            if (!factor.shouldShow(event)) continue;
            String name = shorten(factor.getDesc(event), 90);
            String progress = shorten(factor.getProgressStr(event), 20);
            if (factor instanceof RemnantHostileActivityFactor && progress.isBlank()) {
                progress = "+" + factor.getProgress(event);
            }
            if (!name.isBlank()) details.add(progress.isBlank() ? name : name + " " + progress);
        }
        MarketAPI target = remnantWarningTarget(event);
        addMarket(details,target);
        return status(marketId(target),details);
    }

    private static MarketAPI remnantWarningTarget(BaseEventIntel event) {
        if (!(event instanceof HostileActivityEventIntel)) return null;
        var stage = event.getDataFor(HostileActivityEventIntel.Stage.HA_EVENT);
        if (stage == null || !(stage.rollData instanceof HostileActivityEventIntel.HAERandomEventData roll)
                || roll.isReset || !(roll.factor instanceof RemnantHostileActivityFactor)
                || !(roll.custom instanceof MarketAPI market) || !market.isInEconomy()
                || !market.isPlayerOwned()) return null;
        var nexus = RemnantHostileActivityFactor.getRemnantNexus(market.getStarSystem());
        return nexus != null && nexus.isAlive() && !nexus.isDespawning() ? market : null;
    }

    private static String marketId(MarketAPI market) {
        return market == null ? "" : shorten(market.getId(), 200);
    }

    private static void addMarket(List<String> details, MarketAPI market) {
        if (market != null) details.add("目标市场 " + shorten(market.getName(), 100));
    }

    private static void addEta(List<String> details, float days) {
        if (Float.isFinite(days) && days > 0f) details.add("预计抵达还需 " + (long) Math.ceil(days) + " 天");
    }

    private static void addFleets(List<String> details, Stream<CampaignFleetAPI> fleets) {
        fleets.filter(Objects::nonNull).filter(CampaignFleetAPI::isAlive)
                .filter(CampaignFleetAPI::isVisibleToPlayerFleet).map(CampaignFleetAPI::getName)
                .map(name -> shorten(name,52)).filter(name -> !name.isBlank()).distinct().sorted()
                .forEach(name -> details.add("已发现舰队 " + name));
    }

    private static String shorten(String text, int limit) {
        String safe = Objects.toString(text, "").replace("\0", "");
        if (safe.length() <= limit) return safe;
        int end = Character.isHighSurrogate(safe.charAt(limit - 1)) ? limit - 1 : limit;
        return safe.substring(0, end);
    }
}
