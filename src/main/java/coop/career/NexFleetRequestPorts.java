package coop.career;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import coop.colony.CoopColonyProvenance;
import coop.compat.CoopNexPublicAccess;
import coop.fleet.CoopGuestMirrorHandle;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

final class NexFleetRequestPorts {
    private static final String ALLIANCES = "exerelin.campaign.AllianceManager";
    private final SectorAPI sector;
    private final Map<String, String> selected = new HashMap<>();
    private final Map<String, String> sponsors = new HashMap<>();

    NexFleetRequestPorts(SectorAPI sector) {
        this.sector = sector;
    }

    boolean eligible(String actor, MarketAPI market) {
        var economy = sector.getEconomy();
        var fleet = CoopGuestMirrorHandle.current(actor);
        if (economy == null || fleet == null || fleet == sector.getPlayerFleet() || !fleet.isAlive()
                || fleet.getBattle() != null || market == null || !market.isInEconomy()
                || market.getId() == null || economy.getMarket(market.getId()) != market || market.getFaction() == null)
            return false;
        String faction = market.getFactionId();
        var own = sector.getPlayerFaction();
        if (own != null && own.getId().equals(faction)) {
            String owner = CoopColonyProvenance.owner(market);
            return owner == null || owner.isBlank() || actor.equals(owner);
        }
        return canSponsor(actor, faction);
    }

    private Map<String, FactionAPI> factions(String actor) {
        Map<String, FactionAPI> options = new LinkedHashMap<>();
        var own = sector.getPlayerFaction();
        if (own != null) options.put(own.getId(), own);
        String commission = PersonalCommissions.forPlayer(sector, actor);
        var commissioned = commission.isBlank() ? null : sector.getFaction(commission);
        if (commissioned != null) options.put(commission, commissioned);
        try {
            var manager = Class.forName(ALLIANCES, false, getClass().getClassLoader());
            var alliance = own == null ? null : CoopNexPublicAccess.invoke(manager, "getFactionAlliance", own.getId());
            if (alliance == null && !commission.isBlank())
                alliance = CoopNexPublicAccess.invoke(manager, "getFactionAlliance", commission);
            if (alliance != null && CoopNexPublicAccess.invoke(alliance, "getMembersCopy") instanceof Iterable<?> members) {
                for (Object member : members) if (member instanceof String id && sector.getFaction(id) != null)
                    options.putIfAbsent(id, sector.getFaction(id));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // A missing optional alliance leaves the player's own and personally commissioned factions.
        }
        return options;
    }

    boolean canSponsor(String actor, String faction) {
        return !faction.isBlank() && (faction.equals(PersonalCommissions.forPlayer(sector, actor))
                || factions(actor).containsKey(faction));
    }

    FactionAPI sponsor(String actor, MarketAPI port) {
        return factions(actor).getOrDefault(sponsors.get(actor), port.getFaction());
    }

    List<CareerBoard.Card> sponsorCards(String prefix, String actor, MarketAPI port) {
        var options = factions(actor);
        if (options.size() < 2) return List.of();
        var current = sponsor(actor, port);
        return options.values().stream().map(faction -> CareerBoard.Card.of(
                prefix + "sponsor." + CareerBoard.hash(faction.getId()), 10,
                "派舰势力 · " + java.util.Objects.toString(faction.getDisplayName(), faction.getId()),
                "出发港 " + port.getName(), actor, faction.getId(),
                faction == current ? "已选择" : "可用", port.getId(),
                faction == current ? List.of() : List.of(new CareerBoard.Choice("USE_SPONSOR", "指定该势力出兵")))).toList();
    }

    boolean selectSponsor(String prefix, String actor, MarketAPI port, CareerBoard.Card card) {
        if (port == null || !sponsorCards(prefix, actor, port).contains(card)
                || card.choices().isEmpty()) return false;
        sponsors.put(actor, card.target());
        return true;
    }

    List<MarketAPI> candidates(String actor, Predicate<MarketAPI> working) {
        var economy = sector.getEconomy();
        if (economy == null) return List.of();
        return economy.getMarketsCopy().stream().filter(port -> eligible(actor, port) && working.test(port))
                .sorted(Comparator.comparing(MarketAPI::getId)).toList();
    }

    MarketAPI current(String actor, List<MarketAPI> candidates) {
        var preferred = selected.get(actor);
        return candidates.stream().filter(port -> port.getId().equals(preferred)).findFirst()
                .orElse(candidates.isEmpty() ? null : candidates.get(0));
    }

    CareerBoard.Card card(String prefix, String actor, MarketAPI port, MarketAPI current) {
        return CareerBoard.Card.of(prefix + "port." + CareerBoard.hash(port.getId()), 10,
                "出发港 · " + port.getName(), port.getFactionId(), actor, port.getId(),
                port == current ? "已选择" : "可用", port.getFactionId(),
                port == current ? List.of() : List.of(new CareerBoard.Choice("USE_PORT", "指定此港出发")));
    }

    boolean select(String prefix, String actor, CareerBoard.Card card, List<MarketAPI> candidates) {
        var current = current(actor, candidates);
        for (var market : candidates) {
            if (market != current && card(prefix, actor, market, current).equals(card)) {
                selected.put(actor, market.getId());
                return true;
            }
        }
        return false;
    }
}
