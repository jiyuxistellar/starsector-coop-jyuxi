package coop.career;

import coop.time.CoopCampaignStamp;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.TempImmigrationModifier;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LostOutpostCrewReturnLuddicFind;
import coop.colony.CoopColonyProvenance;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Function;

import static com.fs.starfarer.api.impl.campaign.missions.luddic.LostOutpostCrewReturnLuddicFind.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Keeps the rescue site and the colony receiving the survivors tied to the same relief record. */
final class StrayFlockRefuge {
    static final String CARD = "strayFlockRefuge";
    static final String ACCEPT = "FLOCK_SHELTER";
    private static final String RECORD = "rescue";
    private static final int DAYS = 90;
    private final SectorAPI sector;
    private final String host;
    private final Function<String, CampaignFleetAPI> fleets;
    private final BiPredicate<String,String> docked;

    StrayFlockRefuge(SectorAPI sector, String host, Function<String, CampaignFleetAPI> fleets,
                     BiPredicate<String,String> docked) {
        this.sector = sector;
        this.host = host;
        this.fleets = fleets;
        this.docked = docked;
    }

    private record Relief(String site, String market, long start, String destination, String transport) {
        List<?> wire() { return transport.isEmpty() ? List.of(site, market, start) : List.of(site, market, start, destination, transport); }

        static Relief read(Object value) {
            if (!(value instanceof List<?> row) || (row.size() != 3 && row.size() != 5) || !(row.get(0) instanceof String site)
                    || !(row.get(1) instanceof String market) || !(row.get(2) instanceof Number start)
                    || site.isBlank() || site.length() > 180 || market.isBlank() || market.length() > 180
                    || !CoopCampaignStamp.integral(start)) return null;
            if (row.size() == 3) return new Relief(site, market, start.longValue(), site, "");
            if (!(row.get(3) instanceof String destination) || destination.isBlank() || destination.length() > 180
                    || !(row.get(4) instanceof String transport) || !transport.matches("[a-f0-9-]{36}")) return null;
            return new Relief(site, market, start.longValue(), destination, transport);
        }
    }

    private static Map<String,String> saved(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), CARD);
    }

    private static Relief receipt(SectorAPI sector) {
        String raw = saved(sector).get(RECORD);
        return raw == null ? null : Relief.read(CoopJson.parse(raw));
    }

    private static MarketAPI colony(SectorAPI sector, PlanetAPI planet) {
        var market = planet == null ? null : planet.getMarket();
        return market != null && market.isInEconomy() && !market.isHidden() && market.getPrimaryEntity() == planet
                && sector.getEconomy() != null && sector.getEconomy().getMarket(market.getId()) == market ? market : null;
    }

    static boolean ownedColony(SectorAPI sector, MarketAPI market, String player, boolean legacyHost) {
        if (market == null || !market.isInEconomy() || market.isHidden() || !market.isPlayerOwned() || market.getPrimaryEntity() == null
                || sector.getEconomy() == null || sector.getEconomy().getMarket(market.getId()) != market) return false;
        String owner = CoopColonyProvenance.owner(market);
        return owner == null || owner.isBlank() ? legacyHost : player.equals(owner);
    }

    static boolean available(SectorAPI sector) {
        return receipt(sector) == null && sector.getClock() != null && CoopCampaignStamp.valid(sector.getClock().getTimestamp());
    }

    static boolean recordTransport(SectorAPI sector, String source, MarketAPI market, String player, boolean legacyHost, String operation) {
        var existing = receipt(sector);
        if (existing != null) return operation.equals(existing.transport());
        if (!available(sector) || !ownedColony(sector, market, player, legacyHost)) return false;
        var origin = StrayFlockTransport.worldSettlement(sector);
        var destination = market.getPrimaryEntity();
        if (origin == null || CoopWorldIdentityRegistry.resolveEntity(sector, source) != origin) return false;
        String address = CoopWorldIdentityRegistry.entityKey(destination);
        if (address == null || address.length() > 180 || market.getId().length() > 180
                || CoopWorldIdentityRegistry.resolveEntity(sector, address) != destination) return false;
        var relief = new Relief(source, market.getId(), sector.getClock().getTimestamp(), address, operation);
        saved(sector).put(RECORD, json(relief.wire()));
        apply(sector, relief, true);
        return true;
    }

    List<CareerBoard.Card> cards(String actor) {
        var planet = StrayFlockTransport.worldSettlement(sector);
        var market = colony(sector, planet);
        if (market == null || !market.isPlayerOwned() || receipt(sector) != null
                || !planet.getMemoryWithoutUpdate().getBoolean(LOCR_LUDDIC)) return List.of();
        String owner = CoopColonyProvenance.owner(market);
        if (!actor.equals(owner == null || owner.isBlank() ? host : owner) || !docked.test(actor, market.getId())) return List.of();
        var fleet = fleets.apply(actor);
        if (fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.isInHyperspaceTransition()
                || fleet.getBattle() != null || !NativeCareerMissions.near(fleet, planet)) return List.of();
        String site = CoopWorldIdentityRegistry.entityKey(planet);
        if (site == null || site.length() > 180 || CoopWorldIdentityRegistry.resolveEntity(sector, site) != planet) return List.of();
        return List.of(CareerBoard.Card.of(CARD, 4, "迷途羔羊 · 殖民地救援", "幸存者在救援行星获得安置",
                actor, market.getId(), "可查阅紧急救援报告", site,
                List.of(new CareerBoard.Choice(ACCEPT, "查阅报告并安置幸存者"))));
    }

    String execute(String actor, CareerBoard.Card card, String action) {
        if (!ACCEPT.equals(action) || !cards(actor).contains(card) || sector.getClock() == null
                || !CoopCampaignStamp.valid(sector.getClock().getTimestamp())) return "救援地点或本人的停靠状态已变化";
        var planet = StrayFlockTransport.worldSettlement(sector);
        var site = CoopWorldIdentityRegistry.entityKey(planet);
        var relief = new Relief(site, card.target(), sector.getClock().getTimestamp(), site, "");
        saved(sector).put(RECORD, json(relief.wire()));
        advance();
        return "已安置幸存者。该殖民地获得为期 90 天的人口增长加成";
    }

    void advance() {
        var relief = receipt(sector);
        if (relief != null) apply(sector, relief, true);
    }

    List<?> snapshot() {
        var relief = receipt(sector);
        return relief == null ? List.of() : relief.wire();
    }

    static void mirror(SectorAPI sector, String site, Object value) {
        var relief = Relief.read(value);
        if (relief == null || !site.equals(relief.site()) || !CoopCampaignStamp.seen(sector.getClock(), relief.start())) return;
        var present = receipt(sector);
        if (present == null || present.equals(relief)) apply(sector, relief, false);
    }

    private static void apply(SectorAPI sector, Relief relief, boolean authority) {
        var planet = StrayFlockTransport.worldSettlement(sector);
        if (planet == null || CoopWorldIdentityRegistry.resolveEntity(sector, relief.site()) != planet) return;
        var flags = planet.getMemoryWithoutUpdate();
        var world = sector.getMemoryWithoutUpdate();
        if (authority && relief.transport().isEmpty() && world.get("$locrlf_ref") instanceof LostOutpostCrewReturnLuddicFind mission
                && mission.getCurrentStage() == Stage.SEARCH && StrayFlockTransport.settlement(sector, mission) == planet) {
            world.set("$locrlf_foundHeretics", true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (!authority) saved(sector).put(RECORD, json(relief.wire()));
        world.set(LOCRL_LUDDIC_DISCOVERED, true);
        flags.unset(LOCR_LUDDIC);
        flags.unset("$locrl_contacted");
        SectorEntityToken destination = CoopWorldIdentityRegistry.resolveEntity(sector, relief.destination());
        var market = destination == null ? null : destination.getMarket();
        if (market == null || market.getPrimaryEntity() != destination || !market.isInEconomy() || market.isHidden()
                || !relief.market().equals(market.getId()) || sector.getEconomy() == null
                || sector.getEconomy().getMarket(relief.market()) != market || sector != Global.getSector()
                || sector.getClock() == null || sector.getListenerManager() == null) return;
        float elapsed = sector.getClock().getElapsedDaysSince(relief.start());
        if (Float.isFinite(elapsed) && elapsed >= 0 && elapsed < DAYS
                && market.getImmigrationModifiers().stream().noneMatch(Growth.class::isInstance)) {
            new Growth(market, relief.start());
        }
    }

    private static final class Growth extends TempImmigrationModifier {
        Growth(MarketAPI market, long start) {
            super(market, 5, DAYS, "Rescued Luddic heretics");
            id = "coop_strayFlockRefuge";
            startTime = start;
        }
    }
}
