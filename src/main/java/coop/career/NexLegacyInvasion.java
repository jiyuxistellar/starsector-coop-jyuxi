package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.DebugFlags;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Stats;
import com.fs.starfarer.api.util.Misc;
import coop.colony.CoopColonyProvenance;
import coop.fleet.CoopGuestMirrorHandle;
import coop.util.CoopLog;
import exerelin.campaign.InvasionRound;
import exerelin.utilities.NexConfig;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/** Nex D's optional round-based market invasion with the initiating seat's own funded troops. */
final class NexLegacyInvasion {
    static final String PREFIX = NexMissionWork.MARKET_INVASION + "legacy.";
    private static final String CONTINUE = "legacy.round", WITHDRAW = "legacy.withdraw";
    private static final String HEAVY = Commodities.HAND_WEAPONS;
    private static final String MARINES = Commodities.MARINES;

    private enum Phase { FUNDING, LANDING, RESOLVING, RETURNING, COMPLETE, REVIEW }

    private static final class Invasion {
        final UUID id = UUID.randomUUID();
        final String actor, attacker, defender;
        final MarketAPI market;
        final int marines, weapons;
        int survivingMarines, survivingWeapons, rounds;
        float attack, defense;
        Phase phase = Phase.FUNDING;
        String outcome = "";
        boolean withdrawn;

        Invasion(String actor, String attacker, MarketAPI market, NexGroundFormation.Stock stock) {
            this.actor = actor;
            this.attacker = attacker;
            this.defender = market.getFactionId();
            this.market = market;
            marines = stock.marines();
            weapons = stock.weapons();
        }
    }

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String, Invasion> invasions;
    private final Map<String, NexGroundFormation.Stock> available = new LinkedHashMap<>();

    @SuppressWarnings("unchecked")
    NexLegacyInvasion(SectorAPI sector, CareerTransfers transfers) {
        this.sector = sector;
        this.transfers = transfers;
        invasions = (Map<String, Invasion>) sector.getPersistentData().computeIfAbsent(
                "coop.nex.legacyGuestInvasions.v1", key -> new LinkedHashMap<String, Invasion>());
    }

    static void advertise(CampaignFleetAPI fleet, Map<String, Object> envelope) {
        if (!NexConfig.legacyInvasions || fleet == null || fleet.getCargo() == null) return;
        var cargo = fleet.getCargo();
        envelope.put(NexMissionWork.LEGACY_LANDING_CARGO,
                List.of(cargo.getMarines(), (int) cargo.getCommodityQuantity(HEAVY)));
    }

    void observe(String actor, Object inventory) {
        available.remove(actor);
        if (!NexConfig.legacyInvasions || !(inventory instanceof List<?> stock) || stock.size() != 2
                || !(stock.get(0) instanceof Number crew) || !(stock.get(1) instanceof Number arms)) return;
        var counts = new NexGroundFormation.Stock(crew.intValue(), arms.intValue());
        if (counts.valid() && counts.marines() > 0 && crew.doubleValue() == counts.marines()
                && arms.doubleValue() == counts.weapons()) available.put(actor, counts);
    }

    List<CareerBoard.Card> cards(String actor) {
        var cards = new ArrayList<CareerBoard.Card>();
        invasions.forEach((id, invasion) -> {
            if (actor.equals(invasion.actor)) cards.add(progress(id, invasion));
        });
        if (!NexConfig.legacyInvasions || sector.getEconomy() == null || !available.containsKey(actor)) return cards;
        for (var target : sector.getEconomy().getMarketsCopy()) {
            String id = id(target);
            var previous = invasions.get(id);
            if ((previous == null || previous.phase == Phase.COMPLETE) && quote(actor, target)) {
                String attacker = NexDirectConquest.marketAttacker(sector, actor);
                var stock = available.get(actor);
                cards.add(CareerBoard.Card.of(id + ".offer", 10, "旧版入侵 · " + target.getName(),
                        "登记本人全部 " + stock.marines() + " 陆战队和 " + stock.weapons()
                                + " 重型武器，结束后返还幸存部队。",
                        actor, target.getId(), "待确认",
                        attacker + "|" + target.getFactionId() + "|" + stock.marines() + "|" + stock.weapons(),
                        List.of(new CareerBoard.Choice(NexDirectConquest.START, "确认本人旧版入侵"))));
            }
        }
        return cards;
    }

    private boolean quote(String actor, MarketAPI market) {
        if (!NexDirectConquest.marketAvailable(sector, actor, market)) return false;
        String faction = NexDirectConquest.marketAttacker(sector, actor);
        return sector.getFaction(faction) != null && !faction.equals(market.getFactionId());
    }

    private static String id(MarketAPI market) { return PREFIX + CareerBoard.hash(market.getId()); }

    private CareerBoard.Card progress(String id, Invasion invasion) {
        var choices = new ArrayList<CareerBoard.Choice>();
        if (invasion.phase == Phase.LANDING && !invasion.withdrawn && belongs(invasion) && quote(invasion.actor, invasion.market))
            choices.add(new CareerBoard.Choice(CONTINUE, "发动下一轮原生入侵"));
        if (!invasion.withdrawn && (invasion.phase == Phase.FUNDING || invasion.phase == Phase.LANDING))
            choices.add(new CareerBoard.Choice(WITHDRAW, "撤离并返还幸存部队"));
        String details = "已打 " + invasion.rounds + " 轮，损失陆战队 "
                + (invasion.rounds == 0 ? 0 : invasion.marines - invasion.survivingMarines)
                + "、重型武器 " + (invasion.rounds == 0 ? 0 : invasion.weapons - invasion.survivingWeapons);
        String state = switch (invasion.phase) {
            case FUNDING -> "等待本人签收调拨";
            case LANDING -> "等待本人下令";
            case RESOLVING, REVIEW -> "待核原轮次";
            case RETURNING -> "等待本人签收剩余部队";
            case COMPLETE -> invasion.outcome;
        };
        return CareerBoard.Card.of(id, 10, "旧版入侵 · " + invasion.market.getName(), details,
                invasion.actor, invasion.market.getId(), state,
                invasion.id + "|" + state + "|" + invasion.rounds + "|" + invasion.withdrawn, choices);
    }

    String choose(String actor, CareerBoard.Card card, String action) {
        if (!cards(actor).contains(card) || card.choices().stream().noneMatch(choice -> choice.id().equals(action)))
            return "原旧版入侵指令或资格已变化";
        var market = sector.getEconomy().getMarket(card.target());
        if (NexDirectConquest.START.equals(action)) {
            var order = new Invasion(actor, NexDirectConquest.marketAttacker(sector, actor), market, available.get(actor));
            invasions.put(id(market), order);
            fund(order);
            return "已登记原市场的旧版入侵";
        }
        var order = invasions.get(card.id());
        if (WITHDRAW.equals(action)) {
            order.withdrawn = true;
            advance(order);
            return "已登记本人撤离";
        }
        if (!belongs(order) || !quote(actor, order.market)) return "原市场或势力已变化";
        int before = order.rounds;
        round(order, CoopGuestMirrorHandle.current(actor));
        if (order.phase == Phase.REVIEW) return "原轮次结果待核对";
        return order.rounds == before ? "原战力数据不足，无法开始轮次" : "已处理第 " + order.rounds + " 轮旧版入侵";
    }

    void advance() {
        for (var invasion : List.copyOf(invasions.values())) advance(invasion);
    }

    private void advance(Invasion invasion) {
        if (invasion.phase == Phase.FUNDING) fund(invasion);
        if (invasion.phase == Phase.RESOLVING) invasion.phase = Phase.REVIEW;
        if (invasion.phase == Phase.LANDING) {
            if (!belongs(invasion)) prepareReturn(invasion, "原目标或委任变化，部队已撤离");
            else if (invasion.withdrawn) finish(invasion, CoopGuestMirrorHandle.current(invasion.actor), false, "已撤离");
        }
        if (invasion.phase == Phase.RETURNING) returnTroops(invasion);
    }

    private boolean belongs(Invasion invasion) {
        return NexConfig.legacyInvasions && NexConfig.enableInvasions && sector.getEconomy() != null
                && NexMissionSite.current(invasion.market, sector) && invasion.defender.equals(invasion.market.getFactionId())
                && invasion.attacker.equals(NexDirectConquest.marketAttacker(sector, invasion.actor));
    }

    private void fund(Invasion invasion) {
        String marines = transfer(invasion, "fund", MARINES, -invasion.marines);
        String weapons = transfer(invasion, "fund", HEAVY, -invasion.weapons);
        if ("PENDING".equals(marines) || "PENDING".equals(weapons)) return;
        if ("REVIEW".equals(marines) || "REVIEW".equals(weapons)) { invasion.phase = Phase.REVIEW; return; }
        invasion.survivingMarines = "APPLIED".equals(marines) ? invasion.marines : 0;
        invasion.survivingWeapons = "APPLIED".equals(weapons) ? invasion.weapons : 0;
        if (invasion.withdrawn || !belongs(invasion) || invasion.survivingMarines != invasion.marines
                || invasion.survivingWeapons != invasion.weapons) {
            prepareReturn(invasion, "旧版登陆取消");
            return;
        }
        invasion.phase = Phase.LANDING;
    }

    private void round(Invasion invasion, CampaignFleetAPI mirror) {
        var market = invasion.market;
        var force = projection(invasion, mirror);
        if (invasion.rounds == 0) {
            int marines = invasion.survivingMarines;
            float support = Math.min(marines, Misc.getFleetwideTotalMod(mirror, Stats.FLEET_GROUND_SUPPORT, 0));
            float heavy = Math.min(marines, invasion.survivingWeapons * InvasionRound.HEAVY_WEAPONS_MULT);
            float strength = InvasionRound.getAttackerStrength(force.getFaction(), marines + support + heavy);
            invasion.attack = mirror.getStats().getDynamic().getMod(Stats.PLANETARY_OPERATIONS_MOD).computeEffective(strength);
            invasion.defense = InvasionRound.getDefenderStrength(market, 1);
            if (!(invasion.attack > 0) || !(invasion.defense > 0)
                    || !Float.isFinite(invasion.attack) || !Float.isFinite(invasion.defense)) return;
        }
        invasion.phase = Phase.RESOLVING;
        try {
            if (invasion.rounds == 0) {
                if (!DebugFlags.MARKET_HOSTILITIES_DEBUG) Misc.increaseMarketHostileTimeout(market, 30);
                Misc.setFlagWithReason(market.getMemoryWithoutUpdate(), "$nex_recentlyInvaded", invasion.attacker, true, 60);
            }
            long seed = invasion.id.getMostSignificantBits() ^ invasion.id.getLeastSignificantBits() ^ invasion.rounds;
            var result = InvasionRound.execute(force, market, invasion.attack, invasion.defense, new Random(seed));
            invasion.rounds++;
            invasion.survivingMarines = Math.max(0, invasion.survivingMarines - result.losses);
            invasion.survivingWeapons = Math.max(0, invasion.survivingWeapons - result.lossesMech);
            invasion.attack = Math.max(0, result.atkStr);
            invasion.defense = Math.max(0, result.defStr);
            if (invasion.defense <= 0) finish(invasion, mirror, true, "已占领");
            else if (invasion.attack <= 0 || invasion.survivingMarines == 0) finish(invasion, mirror, false, "入侵失败");
            else invasion.phase = Phase.LANDING;
        } catch (RuntimeException | LinkageError failure) {
            invasion.phase = Phase.REVIEW;
            CoopLog.warn(NexLegacyInvasion.class, "Legacy invasion round needs native readback", failure);
        }
    }

    private CampaignFleetAPI projection(Invasion invasion, CampaignFleetAPI mirror) {
        var fleet = Global.getFactory().createEmptyFleet(invasion.attacker, "Invasion force", true);
        if (mirror != null && mirror.getCommander() != null) fleet.setCommander(mirror.getCommander());
        if (fleet.getCommander() == null) fleet.setCommander(fleet.getFaction().createRandomPerson());
        fleet.getCargo().addMarines(invasion.survivingMarines);
        fleet.getCargo().addCommodity(HEAVY, invasion.survivingWeapons);
        return fleet;
    }

    private void finish(Invasion invasion, CampaignFleetAPI mirror, boolean won, String outcome) {
        invasion.phase = Phase.RESOLVING;
        try {
            if (invasion.rounds > 0) {
                var force = projection(invasion, mirror);
                InvasionRound.finishInvasion(force, force.getFaction(), invasion.market, invasion.rounds, won);
                if (won) {
                    InvasionRound.conquerMarket(invasion.market, force.getFaction(), false);
                    if (!invasion.attacker.equals(invasion.market.getFactionId())) {
                        invasion.phase = Phase.REVIEW;
                        return;
                    }
                    CoopColonyProvenance.record(invasion.market, invasion.actor);
                    invasion.market.getMemoryWithoutUpdate().unset(MemFlags.MEMORY_KEY_PLAYER_HOSTILE_ACTIVITY_NEAR_MARKET);
                }
                var standing = new AgentStandingReceipt.Terms(invasion.id.toString(), invasion.defender,
                        -.01f * invasion.market.getSize(), false, RepLevel.HOSTILE, null, null);
                transfers.queue(new CareerTransfers.Effect(
                        AgentStandingReceipt.key(invasion.id.toString(), invasion.actor, invasion.defender),
                        invasion.actor, AgentStandingReceipt.KIND, "", standing.wire(), 1));
            }
            prepareReturn(invasion, outcome);
        } catch (RuntimeException | LinkageError failure) {
            invasion.phase = Phase.REVIEW;
            CoopLog.warn(NexLegacyInvasion.class, "Legacy invasion outcome needs native readback", failure);
        }
    }

    private void prepareReturn(Invasion invasion, String outcome) {
        invasion.outcome = outcome;
        invasion.phase = Phase.RETURNING;
        returnTroops(invasion);
    }

    private void returnTroops(Invasion invasion) {
        String marines = transfer(invasion, "return", MARINES, invasion.survivingMarines);
        String weapons = transfer(invasion, "return", HEAVY, invasion.survivingWeapons);
        if ("APPLIED".equals(marines) && "APPLIED".equals(weapons)) invasion.phase = Phase.COMPLETE;
        else if (!"PENDING".equals(marines) && !"PENDING".equals(weapons)) invasion.phase = Phase.REVIEW;
    }

    private String transfer(Invasion invasion, String step, String kind, int quantity) {
        if (quantity == 0) return "APPLIED";
        var effect = new CareerTransfers.Effect(invasion.id + ".legacy." + step + "." + kind,
                invasion.actor, "COMMODITY", kind, "", quantity);
        transfers.queue(effect);
        return transfers.status(effect.id());
    }
}
