package coop.campaign;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import coop.colony.CoopColonyBuildProgress;
import coop.colony.CoopColonyManagement;
import coop.colony.CoopColonyProvenance;
import coop.net.CoopJson;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.UnaryOperator;

import static coop.compat.CoopNexCommandLedger.json;

/** Replicates a port's current government on its existing native market and cargo. */
final class CoopMarketGovernment {
    private static final String SAVE = "coop.marketGovernment.v1";
    record Authority(String primary,String faction,boolean playerOwned) { }

    record State(Authority authority, Map<String,String> ports, Map<String,String> shops, Map<String,String> people,
                 String management, String buildProgress, String change) {
        State(Authority authority,Map<String,String> ports,Map<String,String> shops,Map<String,String> people,
              String management,String buildProgress){
            this(authority,ports,shops,people,management,buildProgress,"");
        }
        State withChange(String revision){
            return new State(authority,ports,shops,people,management,buildProgress,revision);
        }
        String encode() {
            return json(Map.of("primary",authority.primary(),"faction",authority.faction(),
                    "owned",authority.playerOwned() ? 1 : 0,"ports",ports,"shops",shops,"people",people,
                    "management",management,"timers",buildProgress,"change",change));
        }

        static State decode(String text) {
            if (text.length() > 64_000) throw new IllegalArgumentException("market government size");
            var row = CoopJson.parseObject(text);
            String revision=(String)row.getOrDefault("change","");
            if(!revision.isEmpty()&&!java.util.UUID.fromString(revision).toString().equals(revision))
                throw new IllegalArgumentException("invalid government change");
            long owned = ((Number)row.get("owned")).longValue();
            if (owned < 0 || owned > 1) throw new IllegalArgumentException("market government ownership");
            var scope = new Authority(identifier(row.get("primary")),identifier(row.get("faction")),owned == 1);
            return new State(scope,factions(row.get("ports")),factions(row.get("shops")),factions(row.get("people")),
                    (String)row.get("management"),(String)row.get("timers"),revision);
        }

        private static Map<String,String> factions(Object raw) {
            if (!(raw instanceof Map<?,?> input) || input.size() > 128) throw new IllegalArgumentException("market government list");
            var result = new TreeMap<String,String>();
            input.forEach((id, faction) -> result.put(identifier(id),identifier(faction)));
            return result;
        }

        State map(UnaryOperator<String> entity, UnaryOperator<String> market) {
            var mapped = new TreeMap<String,String>();
            ports.forEach((id,faction) -> mapped.put(entity.apply(id),faction));
            String primary = entity.apply(authority.primary());
            String timers = buildProgress;
            if (!timers.isEmpty()) {
                int next = timers.indexOf('\n');
                if (next <= 0) throw new IllegalArgumentException("market construction timer scope");
                var header = CoopDelimited.split(timers.substring(0,next));
                if (header.size() != 2 || !authority.primary().equals(header.get(0)) || !authority.faction().equals(header.get(1)))
                    throw new IllegalArgumentException("market construction timer address");
                timers = CoopDelimited.field(primary) + '|' + CoopDelimited.field(header.get(1)) + timers.substring(next);
            }
            var build = CoopColonyManagement.decode(management);
            var attached = new CoopColonyManagement.State(build.reportId(),market.apply(build.marketId()),build.actingPlayerId(),
                    build.freePort(),build.immigrationClosed(),build.immigrationIncentives(),build.useStockpilesForShortages(),
                    build.industries(),build.queue());
            return new State(new Authority(primary,authority.faction(),authority.playerOwned()),mapped,shops,people,attached.encode(),timers,change);
        }
    }

    private CoopMarketGovernment() { }

    private static String identifier(Object raw) {
        if (!(raw instanceof String id) || id.isBlank() || id.length() > 240 || id.indexOf('\0') >= 0)
            throw new IllegalArgumentException("market government address");
        return id;
    }

    static Authority authority(MarketAPI market) {
        if (market == null || market.isHidden() || !market.isInEconomy() || market.isPlanetConditionMarketOnly()
                || market.getPrimaryEntity() == null || market.getPrimaryEntity().getId() == null || market.getFactionId() == null) return null;
        return new Authority(market.getPrimaryEntity().getId(),market.getFactionId(),market.isPlayerOwned());
    }

    static State capture(Authority authority,MarketAPI market,String host) {
        var ports = new TreeMap<String,String>();
        if (market.getConnectedEntities() != null) for (var entity : market.getConnectedEntities()) {
            if (entity.getId() != null && entity.getFaction() != null) ports.put(entity.getId(),entity.getFaction().getId());
        }
        var shops = new TreeMap<String,String>();
        if (market.getSubmarketsCopy() != null) for (var shop : market.getSubmarketsCopy()) {
            if (shop.getSpecId() != null && shop.getFaction() != null) shops.put(shop.getSpecId(),shop.getFaction().getId());
        }
        var people = new TreeMap<String,String>();
        if (market.getPeopleCopy() != null) for (var person : market.getPeopleCopy()) {
            if (person.getId() != null && person.getFaction() != null) people.put(person.getId(),person.getFaction().getId());
        }
        String id = "government-" + market.getId();
        return new State(authority,ports,shops,people,CoopColonyManagement.capture(id,host,market).encode(),
                CoopColonyBuildProgress.captureMarket(market));
    }

    static String change(SectorAPI sector,String market) {
        if(sector.getPersistentData()==null || !sector.getPersistentData().containsKey(SAVE))return "";
        var raw=saved(sector).get(market);
        return raw==null?"":State.decode(raw).change();
    }

    @SuppressWarnings("unchecked")
    static Map<String,String> saved(SectorAPI sector) {
        return (Map<String,String>)sector.getPersistentData().computeIfAbsent(SAVE,ignored -> new LinkedHashMap<String,String>());
    }

    static boolean apply(SectorAPI sector,MarketAPI market,State state,boolean replayIndustry) {
        var before = authority(market);
        var expected = state.authority();
        if (before == null || !before.primary().equals(expected.primary()) || sector.getFaction(expected.faction()) == null) return false;
        var management = CoopColonyManagement.decode(state.management());
        if (!market.getId().equals(management.marketId())) return false;
        if (!Objects.equals(market.getFactionId(),expected.faction())) market.setFactionId(expected.faction());
        if (market.isPlayerOwned() != expected.playerOwned()) market.setPlayerOwned(expected.playerOwned());
        if (market.getConnectedEntities() != null) for (var entity : market.getConnectedEntities()) {
            String faction = state.ports().get(entity.getId());
            if (faction != null && sector.getFaction(faction) != null
                    && (entity.getFaction() == null || !faction.equals(entity.getFaction().getId()))) entity.setFaction(faction);
        }
        var primary = market.getPrimaryEntity();
        if (primary.getFaction() == null || !expected.faction().equals(primary.getFaction().getId())) primary.setFaction(expected.faction());
        if (market.getSubmarketsCopy() != null) for (var shop : market.getSubmarketsCopy()) {
            var faction = state.shops().containsKey(shop.getSpecId()) ? sector.getFaction(state.shops().get(shop.getSpecId())) : null;
            if (faction != null && shop.getFaction() != faction) shop.setFaction(faction);
        }
        if (market.getPeopleCopy() != null) for (var person : market.getPeopleCopy()) {
            String faction = state.people().get(person.getId());
            if (faction != null && sector.getFaction(faction) != null
                    && (person.getFaction() == null || !faction.equals(person.getFaction().getId()))) person.setFaction(faction);
        }
        if (!before.equals(expected)) {
            if (!expected.playerOwned() || !before.faction().equals(expected.faction())) CoopColonyProvenance.clear(market);
            market.reapplyConditions();
            market.reapplyIndustries();
        }
        if (replayIndustry && !CoopColonyManagement.applyToMarket(market,management)) return false;
        if (replayIndustry && !state.buildProgress().isEmpty()) CoopColonyBuildProgress.applyMarket(market,state.buildProgress());
        return expected.equals(authority(market));
    }
}
