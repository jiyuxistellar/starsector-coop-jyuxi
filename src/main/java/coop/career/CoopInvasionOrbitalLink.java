package coop.career;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteData;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopDelegatedBattleCoordinator;
import coop.combat.CoopBattleResult;
import coop.combat.CoopStationFleetIdentity;
import coop.fleet.CoopGuestMirrorHandle;
import coop.util.CoopLog;

import java.util.LinkedHashMap;
import java.util.Map;

import static coop.compat.CoopNexPublicAccess.invoke;

/** Associates a paid invasion with an existing committed battle against its actual target station. */
public final class CoopInvasionOrbitalLink {
    private static final String JOURNAL = "coop.nex.paidInvasions.orbitalRounds.v1";
    private static final int MAX_OPERATIONS = 1024;
    private static final int MAX_ROUNDS = 64;

    private CoopInvasionOrbitalLink() {}

    public static void bind(SectorAPI sector, BattleAPI battle, String roundId, String host) {
        try {
            bindExact(sector, battle, roundId, host);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            CoopLog.debug(CoopInvasionOrbitalLink.class, "Optional Nex invasion battle link unavailable: "
                    + unavailable.getClass().getSimpleName());
        }
    }

    public static void bindDelegated(SectorAPI sector, String roundId, String actor, String target) {
        try {
            if (sector == null || !NexInvasionReceipts.enabled(sector)) return;
            var data = sector.getPersistentData();
            var round = CoopEncounterRounds.get(data, roundId);
            if (round == null || !actor.equals(round.authority()) || !actor.equals(round.initiator())
                    || !round.players().contains(actor) || !round.targets().contains(target)) return;
            var fleet = CoopGuestMirrorHandle.current(actor);
            if (fleet == null || fleet == sector.getPlayerFleet()) return;
            var battle = fleet.getBattle();
            if (battle == null) {
                NexGuestOrbitalCampaignReceipt.bind(sector, round, fleet, target);
                return;
            }
            var hostFleet = sector.getPlayerFleet();
            if (!battle.isInvolved(fleet) || hostFleet != null && battle.isInvolved(hostFleet)) return;
            var allies = battle.getSnapshotSideFor(fleet);
            var enemies = battle.getOtherSideSnapshotFor(fleet);
            if (allies == null || enemies == null || allies.size() > 128 || enemies.size() > 128
                    || allies.stream().noneMatch(ally -> ally == fleet)) return;

            String matched = null;
            for (var ally : allies) {
                var origin = invasionRoute(ally);
                if (origin == null || ally.getBattle() != battle) continue;
                var market = (MarketAPI) invoke(origin, "getTarget");
                var station = exactStation(sector, ally, market);
                if (station == null || station.getBattle() != battle
                        || enemies.stream().noneMatch(enemy -> enemy == station)
                        || !target.equals(CoopStationFleetIdentity.id(station))) continue;
                var operation = NexGuestInvasions.findActive(data, origin, market, actor);
                if (operation == null) continue;
                if (matched != null && !matched.equals(operation)) return;
                matched = operation;
            }
            if (matched != null) saveBinding(data, guestOperation(matched), roundId, target);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            CoopLog.debug(CoopInvasionOrbitalLink.class, "Optional delegated Nex orbital link unavailable: "
                    + unavailable.getClass().getSimpleName());
        }
    }

    private static void bindExact(SectorAPI sector, BattleAPI battle, String roundId, String host)
            throws ReflectiveOperationException {
        var data = sector.getPersistentData();
        if (battle == null || !NexInvasionReceipts.observing(data) || !NexInvasionReceipts.enabled(sector)) return;
        var round = CoopEncounterRounds.get(data, roundId);
        if (round == null || !host.equals(round.authority())) return;
        var allies = battle.getPlayerSideSnapshot();
        var enemies = battle.getNonPlayerSideSnapshot();
        if (allies == null || enemies == null || allies.size() > 128 || enemies.size() > 128
                || allies.stream().noneMatch(fleet -> fleet == sector.getPlayerFleet())) return;
        String operation = null;
        String stationId = null;
        for (CampaignFleetAPI ally : allies) {
            var origin = invasionRoute(ally);
            if (origin == null) continue;
            var market = (MarketAPI) invoke(origin, "getTarget");
            var entry = NexInvasionReceipts.findActive(data, origin, market, host);
            if (entry == null) continue;
            var station = exactStation(sector, ally, market);
            if (station == null || enemies.stream().noneMatch(fleet -> fleet == station)) continue;
            String id = CoopStationFleetIdentity.id(station);
            if (id.isBlank() || !round.targets().contains(id)) continue;
            if (operation != null && !operation.equals(entry)) return;
            operation = entry;
            stationId = id;
        }
        if (operation != null) saveBinding(data, operation, roundId, stationId);
    }

    private static CampaignFleetAPI exactStation(SectorAPI sector, CampaignFleetAPI ally, MarketAPI market) {
        if (market == null || sector.getEconomy() == null || sector.getEconomy().getMarket(market.getId()) != market
                || ally.getContainingLocation() != market.getContainingLocation()) return null;
        var station = Misc.getStationFleet(market);
        return station != null && station.getContainingLocation() == market.getContainingLocation() ? station : null;
    }

    private static void saveBinding(Map<String, Object> data, String operation, String roundId, String stationId) {
        var journal = index(data, true);
        if (journal.values().stream().anyMatch(rounds -> rounds.containsKey(roundId))) return;
        if (!journal.containsKey(operation) && journal.size() >= MAX_OPERATIONS) return;
        var rounds = journal.computeIfAbsent(operation, ignored -> new LinkedHashMap<>());
        if (rounds.size() < MAX_ROUNDS) rounds.putIfAbsent(roundId, stationId);
    }

    private static RaidIntel invasionRoute(CampaignFleetAPI fleet) throws ReflectiveOperationException {
        if (fleet == null || fleet.getMemoryWithoutUpdate() == null
                || !(fleet.getMemoryWithoutUpdate().get("$nex_routeData") instanceof RouteData route)
                || !(route.getSpawner() instanceof RaidIntel origin)
                || !NexInvasionReceipts.isStockInvasion(origin) || origin.isEnding() || origin.isEnded()
                || route.getActiveFleet() != fleet || !origin.getRouteSourceId().equals(route.getSource())
                || origin.getActionStage() == null || origin.getCurrentStage() != origin.getStageIndex(origin.getActionStage())
                || invoke(origin, "getRouteFromFleet", fleet) != route || invoke(origin, "getOutcome") != null) return null;
        return origin;
    }

    static CoopEncounterRounds.Round confirmed(Map<String, Object> data, String operation) {
        return confirmed(data, operation, "");
    }

    static CoopEncounterRounds.Round confirmedDelegated(Map<String, Object> data, String operation, String actor) {
        var nativeRound = confirmed(data, guestOperation(operation), actor);
        return nativeRound != null ? nativeRound : NexGuestOrbitalCampaignReceipt.confirmed(data, operation, actor);
    }

    public static void reconciledDelegatedCampaign(SectorAPI sector, CoopBattleResult result) {
        try {
            NexGuestOrbitalCampaignReceipt.reconciled(sector, result);
        } catch (RuntimeException | LinkageError unavailable) {
            CoopLog.debug(CoopInvasionOrbitalLink.class, "Optional delegated Nex orbital readback unavailable: "
                    + unavailable.getClass().getSimpleName());
        }
    }

    private static String guestOperation(String id) {
        return "guest." + id;
    }

    private static CoopEncounterRounds.Round confirmed(Map<String, Object> data, String operation, String actor) {
        CoopEncounterRounds.Round result = null;
        for (var entry : index(data, false).getOrDefault(operation, Map.of()).entrySet()) {
            var station = entry.getValue();
            var defeat = CoopEncounterRounds.defeat(data, entry.getKey(), station);
            if (defeat == null || !defeat.returnSettled()) continue;
            if (!actor.isEmpty() && !CoopDelegatedBattleCoordinator.settledVictory(data, entry.getKey(), actor, station)) continue;
            var round = CoopEncounterRounds.get(data, entry.getKey());
            if (round != null && round.authority().equals(defeat.authority()) && round.targets().contains(station)) result = round;
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, String>> index(Map<String, Object> data, boolean create) {
        if (!create && !data.containsKey(JOURNAL)) return Map.of();
        return (Map<String, Map<String, String>>) data.computeIfAbsent(JOURNAL, ignored -> new LinkedHashMap<>());
    }
}
