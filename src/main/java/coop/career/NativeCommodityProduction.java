package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.listeners.EconomyTickListener;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.CommodityProductionMission;
import com.fs.starfarer.api.impl.campaign.missions.CommodityProductionMission.Stage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.colony.CoopColonyProvenance;
import coop.net.CoopJson;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import static coop.compat.CoopNexCommandLedger.json;

/** The native commodity contract pays for colony supply on every economy tick. It is a recurring income contract. */
final class NativeCommodityProduction implements EconomyTickListener {
    static final String LEGACY_CHOICE = "CPM_HAND_OVER.";
    static final String CONTACT = "COMMODITY_PRODUCTION_CONTACT";
    private static final VarHandle CONNECTIONS = field(BaseHubMission.class,"connections",List.class);
    private static final VarHandle CONTACTS = field(BaseHubMission.class,"potentialContactsOnMissionSuccess",List.class);
    private static final VarHandle ITEM = field(CommodityProductionMission.class,"commodityId",String.class);
    private static final VarHandle REQUIRED = field(CommodityProductionMission.class,"needed",int.class);
    private static final VarHandle PAYMENT = field(CommodityProductionMission.class,"monthlyPayment",int.class);
    private static final VarHandle REMAINING = field(CommodityProductionMission.class,"monthsRemaining",int.class);
    private final SectorAPI sector;
    private final Map<String,IntelInfoPlugin> references;
    private final Map<String,String> rows;

    NativeCommodityProduction(SectorAPI sector, Map<String,IntelInfoPlugin> references) {
        this.sector = sector;
        this.references = references;
        rows = CareerBoard.table(sector.getPersistentData(),"personalCommodityProduction");
    }

    private static VarHandle field(Class<?> owner, String name, Class<?> type) {
        try { return MethodHandles.privateLookupIn(owner,MethodHandles.lookup()).findVarHandle(owner,name,type); }
        catch (ReflectiveOperationException unavailable) { return null; }
    }

    static boolean exact(Object mission) {
        return mission != null && mission.getClass() == CommodityProductionMission.class;
    }

    boolean locked(String id) { return rows.containsKey(id); }

    private static boolean eligible(Object intel, Stage stage) {
        if (!exact(intel) || CONNECTIONS == null || CONTACTS == null || ITEM == null || REQUIRED == null
                || PAYMENT == null || REMAINING == null) return false;
        var m = (CommodityProductionMission)intel;
        var person = m.getPerson();
        return "cpm".equals(m.getMissionId()) && m.getCurrentStage() == stage && !m.isEnding() && !m.isEnded()
                && person != null && person.getMarket() != null && person.getMemoryWithoutUpdate() != null
                && person.getMemoryWithoutUpdate().get("$cpm_ref") == m;
    }

    static boolean mayAssign(Object intel) { return eligible(intel, Stage.WAITING); }

    boolean mayHandOver(String id, Object intel, String actor) {
        if (!eligible(intel, Stage.PAYING) || references.get(id) != intel || sector.getListenerManager() == null || sector.getClock() == null)
            return false;
        var saved = rows.get(id);
        if (saved == null) return true;
        var row = CoopJson.parseObject(saved);
        return actor.equals(row.get("actor")) && !row.containsKey("nextActor");
    }

    boolean handOver(String id, CommodityProductionMission mission, String actor, String receiver) {
        if (actor.equals(receiver) || !mayHandOver(id, mission, actor)) return false;
        var saved = rows.get(id);
        if (saved != null) {
            var row = CoopJson.parseObject(saved);
            row.putIfAbsent("contactOwner", row.get("actor"));
            row.put("nextActor", receiver);
            rows.put(id, json(row));
            return true;
        }
        var terms = terms(mission, receiver);
        if (terms == null) return false;
        // The original report already owns this month's accruals. Change the recipient at the next report.
        terms.put("keepNativeReport", 1);
        if (mission.isBarEvent()) potentialContact(terms,mission.getPerson());
        rows.put(id, json(terms));
        bind(mission);
        return true;
    }

    @SuppressWarnings("unchecked")
    boolean assign(String id, CommodityProductionMission mission, String actor) {
        if (!mayAssign(mission) || locked(id) || references.get(id) != mission || sector.getListenerManager() == null) return false;
        var matches = ((List<BaseHubMission.StageConnection>)CONNECTIONS.get(mission)).stream()
                .filter(c -> c.from == Stage.WAITING && c.to == Stage.PAYING
                        && c.checker.getClass() == CommodityProductionMission.CheckPlayerProduction.class).toList();
        var terms = terms(mission, actor);
        if (matches.size() != 1 || terms == null) return false;
        var contacts = (List<BaseHubMission.PotentialContactData>) CONTACTS.get(mission);
        if (contacts != null) for (var entry : contacts) {
            if (entry.contact != mission.getPerson() || entry.probability >= 0) continue;
            potentialContact(terms,entry.contact);
        }
        matches.get(0).checker = new ActorProduction(actor,(String) terms.get("commodity"),(int) terms.get("minimum"));
        CONTACTS.set(mission,null);
        mission.setDoNotAutoAddPotentialContactsOnSuccess();
        rows.put(id,json(terms));
        bind(mission);
        return true;
    }

    private static void potentialContact(Map<String,Object> terms,com.fs.starfarer.api.characters.PersonAPI person) {
        var contact=NativeKantaParley.Contact.capture(person);
        if (contact!=null) terms.put("contact",json(Map.of("person",contact.wire(),
                "trade",person.hasTag(Tags.CONTACT_TRADE)?1:0,
                "underworld",person.hasTag(Tags.CONTACT_UNDERWORLD)?1:0)));
    }

    private static Map<String, Object> terms(CommodityProductionMission mission, String actor) {
        String commodity = (String) ITEM.get(mission);
        int minimum = (int) REQUIRED.get(mission), monthly = (int) PAYMENT.get(mission);
        if (commodity == null || commodity.isBlank() || minimum <= 0 || monthly <= 0
                || monthly > 100_000_000 || (int) REMAINING.get(mission) <= 0) return null;
        return new HashMap<>(Map.of("actor", actor, "commodity", commodity, "minimum", minimum, "payment", monthly));
    }

    void resume(String id, Object intel) {
        if (!exact(intel) || !locked(id)) return;
        var mission = (CommodityProductionMission) intel;
        bind(mission);
        if (references.get(id) != mission || mission.isEnding() || mission.isEnded()) return;
        var row = CoopJson.parseObject(rows.get(id));
        if (mission.getCurrentStage() != Stage.WAITING && mission.getCurrentStage() != Stage.PAYING) return;
        String recipient = (String) row.getOrDefault("nextActor", row.get("actor"));
        CareerBoard.table(sector.getPersistentData(), "owners").put(id, recipient);
        if (mission.getCurrentStage() != Stage.PAYING) return;
        if (row.get("contact") instanceof String contact && mission.getPerson() != null) {
            var market = mission.getPerson().getMarket();
            if (market != null && market.isInEconomy()) CareerTransfers.queue(sector.getPersistentData(),
                    new CareerTransfers.Effect(CareerBoard.hash(id) + ".cpm.contact", (String) row.getOrDefault("contactOwner", row.get("actor")),
                            CONTACT, market.getId(), contact, 1));
        }
    }

    private void bind(CommodityProductionMission mission) {
        var manager = sector.getListenerManager();
        if (manager == null) return;
        if (manager.hasListener(mission)) manager.removeListener(mission);
        if (!manager.hasListenerOfClass(NativeCommodityProduction.class)) manager.addListener(this,true);
    }

    @Override public void reportEconomyTick(int iterIndex) {
        var clock = sector.getClock();
        var settings = Global.getSettings();
        if (clock == null || settings == null) return;
        int iterations = (int)settings.getFloat("economyIterPerMonth");
        if (iterations < 1 || iterIndex < 0 || iterIndex >= iterations) return;
        long period = period();
        for (var entry : rows.entrySet()) {
            if (!(references.get(entry.getKey()) instanceof CommodityProductionMission mission)
                    || mission.getCurrentStage() != Stage.PAYING || mission.isEnded() || mission.isEnding()) continue;
            var row = CoopJson.parseObject(entry.getValue());
            if (((Number) row.getOrDefault("month", -1)).longValue() == period) continue;
            String owner = (String)row.get("actor"), item = (String)row.get("commodity");
            int required = ((Number)row.get("minimum")).intValue();
            int payment = ((Number)row.get("payment")).intValue() / iterations;
            if (payment <= 0) continue;
            @SuppressWarnings("unchecked")
            var ticks=(Map<String,Object>)row.getOrDefault("ticks",Map.of());
            String key=Integer.toString(iterIndex);
            if(ticks.containsKey(key))continue;
            var recorded=new HashMap<>(ticks);
            if (((Number) row.getOrDefault("keepNativeReport", 0)).intValue() == 1) {
                mission.reportEconomyTick(iterIndex);
                recorded.put(key, 0);
            } else {
                recorded.put(key, produces(sector, owner, item, required) ? payment : 0);
            }
            row.put("ticks",recorded);
            entry.setValue(json(row));
        }
    }

    @Override public void reportEconomyMonthEnd() {
        var clock = sector.getClock();
        if (clock == null) return;
        long period = period();
        for (var entry : rows.entrySet()) {
            if (!(references.get(entry.getKey()) instanceof CommodityProductionMission mission)
                    || mission.getCurrentStage() != Stage.PAYING || mission.isEnded() || mission.isEnding()) continue;
            var row = CoopJson.parseObject(entry.getValue());
            if (((Number)row.getOrDefault("month",-1)).longValue() == period) continue;
            row.remove("keepNativeReport");
            var ticks = row.remove("ticks");
            if(ticks instanceof Map<?,?> recorded) {
                int amount=recorded.values().stream().mapToInt(value->((Number)value).intValue()).sum();
                if(amount>0)CareerTransfers.queue(sector.getPersistentData(),new CareerTransfers.Effect(
                        "commodity.production."+CareerBoard.hash(entry.getKey())+"."+period,(String)row.get("actor"),"CREDITS","","",amount));
            }
            if (row.remove("nextActor") instanceof String nextActor) row.put("actor", nextActor);
            row.put("month",period);
            entry.setValue(json(row));
            // Keep the original remaining-month value and the native completion flag for the personal contract.
            mission.reportEconomyMonthEnd();
        }
    }

    private long period() {
        var clock = sector.getClock();
        return (long) clock.getCycle() * 12 + clock.getMonth();
    }

    private record Contact(NativeKantaParley.Contact person, boolean trade, boolean underworld) {
        static Contact read(String payload) {
            var row = CoopJson.parseObject(payload);
            return new Contact(NativeKantaParley.Contact.read((List<?>) row.get("person")),
                    ((Number) row.get("trade")).intValue() == 1, ((Number) row.get("underworld")).intValue() == 1);
        }
    }

    static boolean validContact(String id, String market, String payload, int quantity) {
        if (!id.matches("[a-f0-9-]{36}\\.cpm\\.contact") || market.isBlank() || market.length() > 160 || quantity != 1) return false;
        try { return Contact.read(payload) != null; } catch (RuntimeException invalid) { return false; }
    }

    static String awardContact(CareerTransfers.Effect effect) {
        var sector = Global.getSector();
        if (sector == null || sector.getEconomy() == null || sector.getImportantPeople() == null) return "WAIT";
        var market = sector.getEconomy().getMarket(effect.item());
        var offer = Contact.read(effect.payload());
        var contact = offer.person();
        if (market == null || !market.isInEconomy() || sector.getFaction(contact.faction()) == null) return "WAIT";
        var person = sector.getImportantPeople().getPerson(contact.id());
        if (person == null) {
            person = contact.mirror();
            person.setMarket(market);
            market.addPerson(person);
            sector.getImportantPeople().addPerson(person);
            var data = sector.getImportantPeople().getData(person);
            if (data != null && data.getLocation() != null) data.getLocation().setMarket(market);
        }
        if (person.getMarket() != market || person.getFaction() == null || !contact.faction().equals(person.getFaction().getId()))
            return "REVIEW";
        if (offer.trade()) person.addTag(Tags.CONTACT_TRADE);
        if (offer.underworld()) person.addTag(Tags.CONTACT_UNDERWORLD);
        if (ContactIntel.getContactIntel(person) == null) ContactIntel.addPotentialContact(person, market, null);
        return "APPLIED";
    }

    private record ActorProduction(String owner, String commodity, int required) implements BaseHubMission.ConditionChecker {
        @Override public boolean conditionsMet() { return produces(Global.getSector(),owner,commodity,required); }
    }

    static boolean produces(SectorAPI sector,String owner,String item,int quantity) {
        if (sector == null || sector.getEconomy() == null) return false;
        for (var market : sector.getEconomy().getMarketsCopy()) {
            if (!market.isInEconomy() || !market.isPlayerOwned() || !owner.equals(CoopColonyProvenance.owner(market))) continue;
            var commodity = market.getCommodityData(item);
            if (commodity != null && commodity.getMaxSupply() >= quantity) return true;
        }
        return false;
    }
}
