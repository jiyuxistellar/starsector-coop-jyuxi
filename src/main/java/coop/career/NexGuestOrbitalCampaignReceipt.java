package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.OrbitalStation;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel.RaidStageStatus;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleResult;
import coop.combat.CoopDelegatedBattleCoordinator;
import coop.combat.CoopStationFleetIdentity;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexPublicAccess.invoke;

/** Connects a remotely fought station battle to the exact invasion already running on the host. */
final class NexGuestOrbitalCampaignReceipt {
    private static final String PENDING = "nex.guestInvasions.remoteOrbitalPending";
    private static final String CONFIRMED = "nex.guestInvasions.remoteOrbitalConfirmed";
    private static final String PINS = "coop.nex.guestInvasions.remoteOrbitalPins.v1";
    private static final int MAX_PENDING = 128;

    private NexGuestOrbitalCampaignReceipt() {}

    private record Proof(String order, String owner, String target, long at, Set<String> members, boolean attempted) {
        String write() {
            return json(Map.of("order", order, "owner", owner, "target", target, "at", at,
                    "members", new ArrayList<>(members), "attempted", attempted ? 1 : 0));
        }

        static Proof read(String raw) {
            var row = CoopJson.parseObject(raw);
            var members = new LinkedHashSet<String>();
            for (var item : (List<?>) row.get("members")) members.add((String) item);
            return new Proof((String) row.get("order"), (String) row.get("owner"), (String) row.get("target"),
                    ((Number) row.get("at")).longValue(), members, ((Number) row.get("attempted")).intValue() == 1);
        }

        Proof attempting() { return new Proof(order, owner, target, at, members, true); }
    }

    static void bind(SectorAPI sector, CoopEncounterRounds.Round round, CampaignFleetAPI guest, String target)
            throws ReflectiveOperationException {
        if (!guest.isAlive() || sector.getClock() == null || sector.getMemoryWithoutUpdate() == null
                || !(sector.getMemoryWithoutUpdate().get(RouteManager.KEY) instanceof RouteManager manager)
                || sector.getEconomy() == null) return;
        var data = sector.getPersistentData();
        var pending = CareerBoard.table(data, PENDING);
        if (pending.size() >= MAX_PENDING) {
            for (String id : List.copyOf(pending.keySet())) {
                if (sector.getClock().getElapsedDaysSince(Proof.read(pending.get(id)).at()) > 180f) discard(data, id, pending);
            }
        }
        if (pending.containsKey(round.id()) || pending.size() >= MAX_PENDING) return;
        NexGuestInvasions.OrbitalSubject exact = null;
        OrbitalStation exactIndustry = null;
        CampaignFleetAPI exactStation = null;
        for (var subject : NexGuestInvasions.orbitalSubjects(data, round.initiator())) {
            var market = subject.market();
            var intel = subject.intel();
            if (CareerBoard.table(data, CONFIRMED).containsKey(subject.id())
                    || sector.getEconomy().getMarket(market.getId()) != market
                    || !NativeCareerMissions.near(guest, market.getPrimaryEntity())
                    || !NexInvasionReceipts.isStockInvasion(intel) || intel.isEnding() || intel.isEnded()
                    || invoke(intel, "getTarget") != market || invoke(intel, "getOutcome") != null
                    || !subject.id().equals(NexGuestInvasions.findActive(data, intel, market, round.initiator()))) continue;
            var stage = intel.getActionStage();
            if (stage == null || stage.getStatus() != RaidStageStatus.ONGOING
                    || intel.getCurrentStage() != intel.getStageIndex(stage)) continue;
            var station = Misc.getStationFleet(market);
            if (!(Misc.getStationIndustry(market) instanceof OrbitalStation industry)
                    || station == null || !station.isAlive() || station.getBattle() != null
                    || industry.isDisrupted() || !industry.isFunctional() || industry.getStationFleet() != station
                    || market.getIndustry(industry.getId()) != industry || !target.equals(CoopStationFleetIdentity.id(station))) continue;
            var routes = manager.getRoutesForSource(intel.getRouteSourceId());
            if (routes == null || routes.size() > 64) continue;
            var sponsor = invoke(intel, "getFaction");
            if (sponsor == null) continue;
            boolean participating = false;
            for (var route : routes) {
                var ship = route.getActiveFleet();
                var segment = route.getCurrent();
                if (route.getSpawner() == intel && intel.getRouteSourceId().equals(route.getSource())
                        && segment != null && segment.custom == market
                        && route.getSegments().contains(segment) && !route.isExpired() && ship != null && ship.isAlive()
                        && ship != guest && ship != station && ship.getFaction() == sponsor && ship.getBattle() == null
                        && NativeCareerMissions.near(ship, market.getPrimaryEntity())
                        && invoke(intel, "getRouteFromFleet", ship) == route
                        && Boolean.FALSE.equals(invoke(intel, "isRouteActionDone", ship))) {
                    participating = true;
                    break;
                }
            }
            if (!participating) continue;
            if (exact != null) return;
            exact = subject;
            exactIndustry = industry;
            exactStation = station;
        }
        if (exact == null || exactStation.getFleetData() == null) return;
        var roster = exactStation.getFleetData().getMembersListCopy();
        if (roster == null || roster.isEmpty() || roster.size() > 8) return;
        var members = new LinkedHashSet<String>();
        for (var member : roster) {
            if (member == null || member.getId() == null || member.getId().isBlank()
                    || member.getId().length() > 256 || !members.add(member.getId())) return;
        }
        pending.put(round.id(), new Proof(exact.id(), round.initiator(), target,
                sector.getClock().getTimestamp(), members, false).write());
        pins(data).put(round.id(), new ArrayList<>(List.of(exact.market(), exactIndustry, exactStation)));
    }

    static void reconciled(SectorAPI sector, CoopBattleResult result) {
        if (sector == null || sector.getPersistentData() == null || !NexInvasionReceipts.enabled(sector)) return;
        var data = sector.getPersistentData();
        if (!data.containsKey("coop.career." + PENDING + ".v1")) return;
        var pending = CareerBoard.table(data, PENDING);
        var id = result.battleId();
        var raw = pending.get(id);
        if (raw == null) return;
        var proof = Proof.read(raw);
        if (!proof.owner().equals(result.engagingPlayerId())) return;
        var originals = pins(data).get(id);
        var roundDefeat = CoopEncounterRounds.defeat(data, id, proof.target());
        var casualties = CoopEncounterRounds.casualties(data, id, proof.target());
        if (originals == null || result.involvedFleetIds().stream().noneMatch(proof.target()::equals)
                || !CoopDelegatedBattleCoordinator.settledVictory(data, id, proof.owner(), proof.target())
                || roundDefeat == null || !proof.owner().equals(roundDefeat.authority())
                || !roundDefeat.returnSettled() || roundDefeat.campaignTimestamp() < proof.at()
                || casualties != null && (!casualties.returnSettled() || !proof.owner().equals(casualties.authority())
                || casualties.campaignTimestamp() < proof.at() || !proof.members().equals(casualties.memberIds()))) {
            discard(data, id, pending);
            return;
        }

        var market = (MarketAPI) originals.get(0);
        var industry = (OrbitalStation) originals.get(1);
        var station = (CampaignFleetAPI) originals.get(2);
        if (sector.getEconomy() == null || sector.getEconomy().getMarket(market.getId()) != market
                || market.getIndustry(industry.getId()) != industry || industry.getStationFleet() != station
                || Misc.getStationFleet(market) != station && Misc.getStationBaseFleet(market) != station) {
            discard(data, id, pending);
            return;
        }
        if (!industry.isDisrupted() && !proof.attempted()) {
            pending.put(id, proof.attempting().write());
            OrbitalStation.disrupt(industry);
        }
        if (industry.isDisrupted()) {
            CareerBoard.table(data, CONFIRMED).putIfAbsent(proof.order(), id);
            discard(data, id, pending);
        }
    }

    static CoopEncounterRounds.Round confirmed(Map<String, Object> data, String order, String owner) {
        if (!data.containsKey("coop.career." + CONFIRMED + ".v1")) return null;
        var round = CoopEncounterRounds.get(data, CareerBoard.table(data, CONFIRMED).get(order));
        return round != null && owner.equals(round.initiator()) && owner.equals(round.authority()) ? round : null;
    }

    private static void discard(Map<String, Object> data, String id, Map<String, String> pending) {
        pending.remove(id);
        pins(data).remove(id);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<Object>> pins(Map<String, Object> data) {
        return (Map<String, List<Object>>) data.computeIfAbsent(PINS, key -> new LinkedHashMap<>());
    }
}
