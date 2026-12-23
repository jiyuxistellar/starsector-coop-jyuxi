package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Nex_DecivEvent;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopPersonDetail;
import coop.campaign.CoopPersonalReputation;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import exerelin.campaign.intel.colony.ColonyExpeditionIntel;
import exerelin.campaign.intel.colony.DecivRevivalIntel;

import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Rebuilds the independent NPC settlement at its original planet, using the original administrator. */
final class NexDecivRevival {
    static final String STANDING = "NEX_DECIV_REVIVAL_STANDING";
    private static final String REVIVAL = "$coopNexIndependentSettlement";
    private static final String FOUNDING = "$coopNexIndependentSettlementFounding";
    private static final String FOUNDER = "$coopNexIndependentSettlementFounder";
    private static final int SNAPSHOT_LIMIT = 12;

    private NexDecivRevival() { }

    static boolean offered(SectorEntityToken site) {
        return site instanceof PlanetAPI && NexDecivView.eligibleSite(site) && !Misc.hasUnexploredRuins(site.getMarket())
                && site.getMarket().getMemoryWithoutUpdate().get(Nex_DecivEvent.MEM_KEY_PERSON) instanceof PersonAPI;
    }

    static String create(SectorAPI sector,SectorEntityToken site,String id) {
        if (!offered(site)) return null;
        var planet = (PlanetAPI)site;
        var market = planet.getMarket();
        var person = (PersonAPI) market.getMemoryWithoutUpdate().get(Nex_DecivEvent.MEM_KEY_PERSON);
        if (!install(sector,planet,person,id)) return null;
        return snapshot(sector,planet,id);
    }

    static String recover(SectorAPI sector,SectorEntityToken site,String id) {
        String current = snapshot(sector,site,id);
        if (current != null || !(site instanceof PlanetAPI planet) || planet.getMarket() == null) return current;
        var memory = planet.getMarket().getMemoryWithoutUpdate();
        if (!id.equals(memory.getString(FOUNDING)) || !(memory.get(FOUNDER) instanceof PersonAPI original)) return null;
        return install(sector,planet,original,id) ? snapshot(sector,planet,id) : null;
    }

    static boolean founding(SectorEntityToken site,String id) {
        return site instanceof PlanetAPI && site.getMarket() != null
                && id.equals(site.getMarket().getMemoryWithoutUpdate().getString(FOUNDING));
    }

    private static boolean matches(MarketAPI market,String order) {
        return market != null && market.isInEconomy() && market.getSize() >= 3 && !market.isPlayerOwned()
                && Factions.INDEPENDENT.equals(market.getFactionId())
                && order.equals(market.getMemoryWithoutUpdate().getString(REVIVAL)) && market.getAdmin() != null;
    }

    static String snapshot(SectorAPI sector,SectorEntityToken site,String id) {
        if (!(site instanceof PlanetAPI planet) || !matches(planet.getMarket(),id)) return null;
        var market = planet.getMarket();
        var marketName = market.getName();
        if (sector.getEconomy() == null || sector.getEconomy().getMarket(market.getId()) != market || marketName == null || marketName.isBlank()) return null;
        return json(List.of(id,NexDecivView.key(planet),marketName,CoopPersonDetail.administrator(market.getAdmin()).encode()));
    }

    private static boolean install(SectorAPI sector,PlanetAPI planet,PersonAPI administrator,String id) {
        var market = planet.getMarket();
        var memory = market.getMemoryWithoutUpdate();
        if (memory.contains(FOUNDING) && (!id.equals(memory.getString(FOUNDING)) || memory.get(FOUNDER) != administrator)) return false;
        if (!market.isInEconomy()) {
            if (!NexDecivView.eligibleSite(planet)) return false;
            var faction = sector.getFaction(Factions.INDEPENDENT);
            if (faction == null) return false;
            memory.set(FOUNDING,id);
            memory.set(FOUNDER,administrator);
            ColonyExpeditionIntel.createColonyStatic(market,planet,faction,true,false,3);
        }
        if (!id.equals(memory.getString(FOUNDING)) || sector.getEconomy().getMarket(market.getId()) != market
                || market.getPrimaryEntity() != planet || market.isPlanetConditionMarketOnly()
                || market.isPlayerOwned() || !Factions.INDEPENDENT.equals(market.getFactionId())
                || !market.hasIndustry(Industries.POPULATION) || !market.hasIndustry(Industries.SPACEPORT)
                || market.getAdmin() != null && market.getAdmin() != administrator) return false;
        administrator.setPostId(Ranks.POST_ADMINISTRATOR);
        administrator.setMarket(market);
        if (market.getCommDirectory().getEntryForPerson(administrator) == null) market.getCommDirectory().addPerson(administrator);
        if (market.getPeopleCopy().stream().noneMatch(p -> p == administrator)) market.addPerson(administrator);
        var people = sector.getImportantPeople();
        if (people.getPerson(administrator.getId()) == null) people.addPerson(administrator);
        people.getData(administrator).getLocation().setMarket(market);
        people.checkOutPerson(administrator,"permanent_staff");
        market.setAdmin(administrator);
        var intel = DecivRevivalIntel.getActiveIntel(planet);
        if (intel != null) intel.endImmediately();
        planet.setActivePerson(null);
        memory.set(Nex_DecivEvent.MEM_KEY_HAS_EVENT,false,Nex_DecivEvent.EVENT_TIME);
        memory.set(REVIVAL,id);
        memory.unset(FOUNDING);
        memory.unset(FOUNDER);
        return true;
    }

    static void mirror(SectorAPI sector,Map<String,Object> message) {
        if (!(message.get("revivals") instanceof List<?> rows) || rows.size() > SNAPSHOT_LIMIT || sector.getEconomy() == null
                || sector.getIntelManager() == null || sector.getImportantPeople() == null || sector.getFaction(Factions.INDEPENDENT) == null) return;
        for (Object item : rows) {
            if (!(item instanceof String raw) || raw.length() > 14000) continue;
            var row = read(raw);
            if (row == null) continue;
            String id=(String)row.get(0), key=(String)row.get(1), name=(String)row.get(2);
            var site = CoopWorldIdentityRegistry.resolveEntity(sector,key);
            if (!(site instanceof PlanetAPI planet) || !key.equals(NexDecivView.key(planet)) || planet.getMarket() == null) continue;
            var market = planet.getMarket();
            var memory = market.getMemoryWithoutUpdate();
            if (!NexDecivView.eligibleSite(planet) && !id.equals(memory.getString(FOUNDING))) continue;
            var person = CoopPersonDetail.decode((String)row.get(3));
            if (!Factions.INDEPENDENT.equals(person.factionId()) || person.role() != CoopPersonDetail.Role.ADMIN
                    || !Ranks.POST_ADMINISTRATOR.equals(person.postId())) continue;
            PersonAPI p = memory.get(FOUNDER) instanceof PersonAPI original && person.personId().equals(original.getId())
                    ? original : sector.getImportantPeople().getPerson(person.personId());
            if (p != null && p.getMarket() != null && p.getMarket() != market) continue;
            if (p == null) p = person.createPerson();
            if (!install(sector,planet,p,id)) continue;
            planet.setName(name);
            market.setName(name);
        }
    }

    private static List<?> read(String raw) {
        try {
            if (!(CoopJson.parse(raw) instanceof List<?> row) || row.size() != 4 || !(row.get(0) instanceof String id)
                    || !id.matches("[a-f0-9-]{36}") || !(row.get(1) instanceof String key) || key.isBlank() || key.length() > 160
                    || !(row.get(2) instanceof String name) || name.isBlank() || name.length() > 200 || !(row.get(3) instanceof String person)
                    || person.isBlank() || person.length() > 12000) return null;
            CoopPersonDetail.decode(person);
            return row;
        } catch (RuntimeException invalid) { return null; }
    }

    static boolean validStanding(String id,String site,String raw,int n) {
        var row = read(raw);
        return n == 1 && row != null && id.equals("nex.deciv."+row.get(0)+".standing") && site.equals(row.get(1));
    }

    static String standing(CareerTransfers.Effect e,String hash) {
        var sector = Global.getSector();
        if (!NexInvasionReceipts.enabled(sector)) return "WAIT";
        var row = read(e.payload());
        var site = CoopWorldIdentityRegistry.resolveEntity(sector,e.item());
        var market = site == null ? null : site.getMarket();
        if (!matches(market,(String)row.get(0))) return "WAIT";
        var person = CoopPersonDetail.decode((String)row.get(3));
        if (!person.personId().equals(market.getAdmin().getId())) return "REFUSED";
        var faction = CoopPersonalReputation.applyFaction(sector,e.player(),e.id()+".faction",hash,Factions.INDEPENDENT,Nex_DecivEvent.COLONY_REP_VALUE,null);
        if (!"APPLIED".equals(faction)) return faction;
        return CoopPersonalReputation.applyPerson(sector,e.player(),e.id()+".contact",hash,market.getAdmin(),Nex_DecivEvent.COLONY_REP_VALUE*1.5f,null);
    }
}
