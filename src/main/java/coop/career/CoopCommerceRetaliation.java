package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.TriTachyonHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.ttcr.TTCRCommerceRaidersDestroyedFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.ttcr.TTCRPoints;
import com.fs.starfarer.api.impl.campaign.intel.events.ttcr.TTCRTradeFleetsDestroyedFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.ttcr.TriTachyonCommerceRaiding;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.colony.CoopRaidOutcomeSync;
import coop.combat.CoopBattleEntityId;
import coop.net.CoopJson;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;

/** Gives the native commerce event authenticated raid and battle receipts from remote participants. */
public final class CoopCommerceRetaliation {
    enum Kind { TRADE, RAIDER, OTHER }
    private static final String ROSTERS = "commerceEnemyRosters";
    private static final List<String> HUNTERS = List.of("TTCRBountyHunterWolfpack", "TTCRBountyHunterPhase", "TTCRBountyHunterDerelict");
    private CoopCommerceRetaliation() { }

    static Kind kind(SectorAPI sector, CampaignFleetAPI fleet) {
        if (fleet == null || fleet.getMemoryWithoutUpdate() == null) return Kind.OTHER;
        boolean raider = TriTachyonHostileActivityFactor.isCommerceRaider(fleet);
        if (sector != null && sector.getMemoryWithoutUpdate() != null
                && sector.getMemoryWithoutUpdate().get(RouteManager.KEY) instanceof RouteManager
                && TriTachyonHostileActivityFactor.isTraderServingATTColony(fleet)) return Kind.TRADE;
        return raider ? Kind.RAIDER : Kind.OTHER;
    }

    private static TriTachyonHostileActivityFactor active(SectorAPI sector) {
        if (Global.getSector() != sector || sector == null || sector.getMemoryWithoutUpdate() == null
                || sector.getPlayerMemoryWithoutUpdate() == null || TriTachyonHostileActivityFactor.isPlayerCounterRaidedTriTach()) return null;
        var intel = HostileActivityEventIntel.get();
        if (intel != null && !intel.isEnded() && !intel.isEnding()
                && intel.getFactorOfClass(TriTachyonHostileActivityFactor.class) instanceof TriTachyonHostileActivityFactor factor
                && (TriTachyonCommerceRaiding.get() != null || factor.getProgress(intel) > 0)) return factor;
        return null;
    }

    static void raid(SectorAPI sector, String actor, CoopRaidOutcomeSync.Outcome outcome) {
        if (!actor.equals(outcome.actingPlayerId()) || outcome.kind() == CoopRaidOutcomeSync.Kind.RAID_VALUABLES
                || outcome.industries().isEmpty() || sector.getEconomy() == null) return;
        var market = sector.getEconomy().getMarket(outcome.marketId());
        var factor = active(sector);
        if (factor == null || market == null || !Factions.TRITACHYON.equals(market.getFactionId())) return;
        var actual = outcome.industries().stream().map(row -> market.getIndustry(row.industryId())).filter(i -> i != null
                && i.getDisruptedDays() > 0).toList();
        if (actual.isEmpty()) return;
        runForPayer(sector, actor, false, () -> {
            if (outcome.kind().isBombardment()) factor.applyMassIndustryDisruptionToTTCR(market, null);
            else actual.forEach(industry -> factor.applyIndustryDisruptionToTTCR(industry, null));
        });
    }

    static void runForPayer(SectorAPI sector, String actor, boolean hostActor, Runnable worldChange) {
        if (hostActor) { worldChange.run(); return; }
        var wrapped = worldChange;
        for (String mission : HUNTERS) {
            var inner = wrapped;
            wrapped = () -> CoopDelayedMissionPursuit.run(sector, mission, actor, Factions.MERCENARY, inner);
        }
        wrapped.run();
    }

    public static void open(SectorAPI sector, CoopEncounterRounds.Round round, Function<String, CampaignFleetAPI> fleets) {
        if (sector == null || round == null) return;
        for (String target : round.targets()) {
            var fleet = fleets.apply(target);
            var type = kind(sector, fleet);
            if (type != Kind.OTHER && fleet.getFleetData() != null) {
                freeze(sector.getPersistentData(), round, target, type, fleet.getFleetData().getMembersListCopy());
            }
        }
    }

    static void freeze(Map<String, Object> save, CoopEncounterRounds.Round round, String target, Kind type,
                       List<FleetMemberAPI> fleet) {
        if (type == Kind.OTHER || !round.targets().contains(target) || fleet == null || fleet.isEmpty()) return;
        var rosters = CareerBoard.table(save, ROSTERS);
        String key = json(List.of(round.id(), target));
        if (rosters.containsKey(key)) return;
        var members = new TreeMap<String, Integer>();
        for (var member : fleet) {
            if (member == null || member.getId() == null || member.getId().isBlank() || member.getFleetPointCost() < 0
                    || members.putIfAbsent(member.getId(), member.getFleetPointCost()) != null) return;
        }
        rosters.put(key, json(Map.of("kind", type.name(), "members", members)));
    }

    private static String roster(Map<String, Object> save, String key) {
        return save.containsKey("coop.career." + ROSTERS + ".v1") ? CareerBoard.table(save, ROSTERS).get(key) : null;
    }

    record Increment(Kind kind, int points) {}

    static Increment verifiedLosses(Map<String, Object> save, CoopEncounterRounds.Round round, String target, Set<String> lost) {
        String key = json(List.of(round.id(), target));
        String saved = roster(save, key);
        if (saved == null || lost.isEmpty()) return null;
        var row = CoopJson.parseObject(saved);
        var members = (Map<?, ?>) row.get("members");
        if (!members.keySet().containsAll(lost)) return null;
        var type = Kind.valueOf((String) row.get("kind"));
        int multiplier = type == Kind.TRADE ? TTCRPoints.TRADE_FLEET_FP_MULT : 1;
        var claimed = CareerBoard.table(save, "commerceCasualtyMembers");
        int extra = 0;
        for (String member : lost) {
            String claim = CareerBoard.hash(json(List.of(round.encounter(), target, member)));
            if (claimed.putIfAbsent(claim, key) == null) extra += ((Number) members.get(member)).intValue() * multiplier;
        }
        if (extra == 0) return null;
        var totals = CareerBoard.table(save, "commerceRoundPoints");
        String group = json(List.of(round.id(), type.name()));
        int before = Integer.parseInt(totals.getOrDefault(group, "0"));
        totals.put(group, Integer.toString(before + extra));
        // The native listener rounds the sum for the entire side, including supporting fleets.
        int delta = TriTachyonHostileActivityFactor.computeTTCRProgressPoints(before + extra)
                - TriTachyonHostileActivityFactor.computeTTCRProgressPoints(before);
        return new Increment(type, delta);
    }

    public static void delegatedLosses(SectorAPI sector, String roundId, String authority, String target, Set<String> lost) {
        if (sector == null) return;
        var round = CoopEncounterRounds.get(sector.getPersistentData(), roundId);
        if (round != null && round.authority().equals(authority) && round.targets().contains(target)) {
            applyLosses(sector, round, target, lost);
        }
    }

    private static void applyLosses(SectorAPI sector, CoopEncounterRounds.Round round, String target, Set<String> lost) {
        if (active(sector) == null) return;
        var event = verifiedLosses(sector.getPersistentData(), round, target, lost);
        if (event == null || event.points() <= 0) return;
        addBattleFactor(sector, event.kind(), event.points(), round.authority(), false);
    }

    private static void addBattleFactor(SectorAPI sector, Kind type, int points, String actor, boolean hostActor) {
        var factor = type == Kind.TRADE ? new TTCRTradeFleetsDestroyedFactor(points)
                : new TTCRCommerceRaidersDestroyedFactor(points);
        runForPayer(sector, actor, hostActor, () -> TriTachyonCommerceRaiding.addFactorCreateIfNecessary(factor, null));
    }

    static void record(SectorAPI sector, CoopEncounterRounds.Casualties casualties, Kind type, String host,
                       Map<String, CoopRegionalBounties.Loss> members, Map<String, CoopBattleEntityId> victims) {
        if (type == Kind.OTHER || casualties == null || active(sector) == null || victims.isEmpty()) return;
        var save = sector.getPersistentData();
        var round = CoopEncounterRounds.get(save, casualties.round());
        if (round == null || !round.authority().equals(casualties.authority()) || round.authority().equals(host)) return;
        String key = json(List.of(round.id(), casualties.target()));
        if (roster(save, key) != null) return;
        var pending = CareerBoard.table(save, "commerceCasualties");
        if (pending.containsKey(key)) return;
        var claimed = CareerBoard.table(save, "commerceCasualtyMembers");
        var amounts = new TreeMap<String, Integer>();
        var newClaims = new LinkedHashMap<String, String>();
        int multiplier = type == Kind.TRADE ? TTCRPoints.TRADE_FLEET_FP_MULT : 1;
        for (var entry : new TreeMap<>(victims).entrySet()) {
            var killer = entry.getValue();
            var loss = members.get(entry.getKey());
            if (killer == null || loss == null || !round.players().contains(killer.playerId())
                    || killer.localEntityId().isBlank() || !casualties.memberIds().contains(entry.getKey())) continue;
            String id = CareerBoard.hash(json(List.of(round.encounter(), casualties.target(), entry.getKey())));
            int points = (int) loss.points() * multiplier;
            if (points <= 0 || claimed.containsKey(id) || newClaims.putIfAbsent(id, key) != null) continue;
            amounts.merge(killer.playerId(), points, Integer::sum);
        }
        if (amounts.isEmpty()) return;
        claimed.putAll(newClaims);
        pending.put(key, json(Map.of("kind", type.name(), "host", host, "actor", amounts)));
        if (casualties.returnSettled()) settle(save, casualties);
    }

    static void settle(Map<String, Object> save, CoopEncounterRounds.Casualties settled) {
        var sector = Global.getSector();
        if (sector == null || sector.getPersistentData() != save) return;
        String key = json(List.of(settled.round(), settled.target()));
        if (roster(save, key) != null) {
            delegatedLosses(sector, settled.round(), settled.authority(), settled.target(), settled.memberIds());
            return;
        }
        if (!save.containsKey("coop.career.commerceCasualties.v1")) return;
        var rows = CareerBoard.table(save, "commerceCasualties");
        String saved = rows.get(key);
        if (saved == null || "CLOSED".equals(saved)) return;
        var row = CoopJson.parseObject(saved);
        rows.put(key, "CLOSED");
        if (active(sector) == null) return;
        var amounts = CoopJson.parseObject(json(row.get("actor")));
        String owner = amounts.entrySet().stream().max(java.util.Comparator.comparingInt(e -> ((Number) e.getValue()).intValue()))
                .map(Map.Entry::getKey).orElse(null);
        int total = amounts.values().stream().mapToInt(value -> ((Number) value).intValue()).sum();
        int effect = TriTachyonHostileActivityFactor.computeTTCRProgressPoints(total);
        if (owner == null || effect <= 0) return;
        addBattleFactor(sector, Kind.valueOf((String) row.get("kind")), effect, owner, owner.equals(row.get("host")));
        CareerBoard.table(save, "commerceBattleResults").put(key, saved);
    }
}
