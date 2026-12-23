package coop.career;

import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import exerelin.campaign.intel.specialforces.SpecialForcesRouteAI.TaskType;
import exerelin.utilities.NexUtilsMarket;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class NexPersonalSpecialForcesNavigation {
    static final String PREFIX = NexPersonalSpecialForcesOrders.PREFIX + "nav.";

    private record Order(SectorEntityToken target, IntelInfoPlugin raid, boolean offensive) {}
    private final SectorAPI sector;
    private final Map<IntelInfoPlugin, String> raidIds = new IdentityHashMap<>();
    private final Map<String, Order> options = new HashMap<>();

    NexPersonalSpecialForcesNavigation(SectorAPI sector) { this.sector = sector; }

    static boolean supportPort(SectorAPI sector, NexOwnedSpecialForces group, MarketAPI market) {
        return market != null && sector.getEconomy() != null && sector.getEconomy().getMarket(market.getId()) == market
                && market.isInEconomy() && !market.isHidden() && market.getPrimaryEntity() != null && market.getFaction() != null
                && !market.getFaction().isAtBest(group.getFactionForUIColors(), RepLevel.INHOSPITABLE)
                && NexUtilsMarket.hasWorkingSpaceport(market);
    }

    void cards(List<Card> cards, NexOwnedSpecialForces group, boolean traveling) {
        String prefix = PREFIX + group.group() + '.';
        options.keySet().removeIf(id -> id.startsWith(prefix));
        raidIds.keySet().removeIf(intel -> intel.isEnded() || intel.isEnding());
        if (traveling) {
            for (var sys : sector.getStarSystems()) {
                if (sys.getCenter() == null) continue;
                add(cards, group, "system." + CareerBoard.hash(sys.getId()), sys.getName(), sys.getId(),
                        new Order(sys.getCenter(), null, false), List.of(new Choice("PATROL_SYSTEM", "巡逻这个星系")));
            }
        }
        if (sector.getEconomy() != null) for (var market : sector.getEconomy().getMarketsCopy()) {
            if (!canVisit(market)) continue;
            boolean support = market != group.support() && supportPort(sector, group, market);
            if (!traveling && !support) continue;
            var controls = new java.util.ArrayList<Choice>();
            if (traveling) controls.add(new Choice("ORBIT_PORT", "前往并驻守目标"));
            if (support) controls.add(new Choice("SUPPORT_PORT", "设为重建和解散地点"));
            add(cards, group, "market." + CareerBoard.hash(market.getId()), market.getName(), market.getId(),
                    new Order(market.getPrimaryEntity(), null, false), controls);
        }
        if (!traveling || group.getRouteAI() == null) return;
        var ai = group.getRouteAI();
        raids(cards, group, ai.getActiveRaidsHostile(), false);
        raids(cards, group, ai.getActiveEventsFriendly(), true);
    }

    static boolean canVisit(MarketAPI market) {
        var target = market.getPrimaryEntity();
        return target != null && (!market.isHidden() || !target.isDiscoverable()) && market.isInEconomy();
    }

    private void raids(List<Card> cards, NexOwnedSpecialForces group, List<IntelInfoPlugin> raids, boolean offensive) {
        for (var raid : raids) if (raid instanceof BaseIntelPlugin nativeIntel && !raid.isEnding() && !raid.isEnded()) {
            String id = raidIds.computeIfAbsent(raid, ignored -> UUID.randomUUID().toString());
            add(cards, group, (offensive ? "attack." : "defend.") + id, nativeIntel.getSmallDescriptionTitle(), id,
                    new Order(null, raid, offensive), List.of(new Choice("JOIN_RAID", offensive ? "加入本次袭击" : "防御本次袭击")));
        }
    }

    private void add(List<Card> cards, NexOwnedSpecialForces group, String key, String title, String target,
                     Order order, List<Choice> choices) {
        String id = PREFIX + group.group() + '.' + key;
        options.put(id, order);
        cards.add(Card.of(id, 10, "特遣队命令 · " + NexGroundDeployment.label(title), NexGroundDeployment.label(group.getName()),
                group.owner(), target, "可下令", Long.toString(group.commandRevision()), choices));
    }

    boolean execute(NexOwnedSpecialForces group, Card card, String choice) {
        var order = options.get(card.id());
        if (order == null || !card.id().startsWith(PREFIX + group.group() + '.')) return false;
        switch (choice) {
            case "PATROL_SYSTEM": return group.go(TaskType.PATROL, order.target());
            case "ORBIT_PORT": {
                var market = order.target().getMarket();
                return market != null && canVisit(market) && market.getPrimaryEntity() == order.target()
                        && group.go(TaskType.WAIT_ORBIT, order.target());
            }
            case "SUPPORT_PORT": {
                var market = order.target().getMarket();
                if (!supportPort(sector, group, market)) return false;
                if (group.liveFleet() != null && !group.go(TaskType.WAIT_ORBIT, market.getPrimaryEntity())) return false;
                group.support(market);
                return true;
            }
            case "JOIN_RAID": {
                var raid = order.raid();
                if (raid == null || raid.isEnding() || raid.isEnded()) return false;
                var ai = group.getRouteAI();
                return group.assign(order.offensive() ? ai.generateRaidAssistTask(raid, ai.getEventAttackPriority(raid))
                        : ai.generateRaidDefenseTask(raid, ai.getEventDefendPriority(raid)));
            }
            default: return false;
        }
    }
}
