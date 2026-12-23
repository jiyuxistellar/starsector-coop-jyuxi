package coop.save;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import exerelin.campaign.intel.SpecialContactIntel;
import exerelin.campaign.intel.missions.remnant.RemnantQuestUtils;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Restores Dissonant's actual scripted contact, including native skip progress. */
public final class NexDissonantHistory {
    private static final Set<String> QUESTS = Set.of("nex_remM1", "nex_remFragments", "nex_remLostSci", "nex_remBrawl", "nex_remSalvation");
    private static final List<String> FLAGS = List.of("$nex_convo1seen", "$nex_convo1Seen", "$nex_convo2Seen");
    private static final VarHandle CREATORS = creatorsField();
    private NexDissonantHistory() { }

    private static VarHandle creatorsField() {
        try { return MethodHandles.privateLookupIn(BaseMissionHub.class, MethodHandles.lookup()).findVarHandle(BaseMissionHub.class, "creators", List.class); }
        catch (ReflectiveOperationException unavailable) { return null; }
    }

    static boolean supported(ContactIntel contact) {
        return contact.getClass() == SpecialContactIntel.class || contact instanceof Restored;
    }

    private static List<?> creators(PersonAPI person) {
        if (!(BaseMissionHub.get(person) instanceof BaseMissionHub hub) || CREATORS == null) return List.of();
        return (List<?>) CREATORS.get(hub);
    }

    static Map<String, Object> capture(PersonAPI person) {
        var counters = new LinkedHashMap<String, Integer>();
        for (var raw : creators(person)) if (raw instanceof HubMissionCreator creator && QUESTS.contains(creator.getSpecId()))
            counters.put(creator.getSpecId(), creator.getNumCompleted());
        var memory = person.getMemoryWithoutUpdate();
        return Map.of("flags", FLAGS.stream().filter(memory::getBoolean).toList(), "quests", counters,
                "importance", person.getImportance().name());
    }

    static ContactIntel restoreContact(SectorAPI sector, MarketAPI market, String id, String faction) {
        if (!RemnantQuestUtils.PERSON_DISSONANT.equals(id) || !Factions.REMNANTS.equals(faction)
                || market.getCommDirectory() == null || market.hasCondition(Conditions.DECIVILIZED)
                || sector.getImportantPeople() == null || sector.getFaction(faction) == null || Global.getSector() != sector) return null;
        for (var intel : sector.getIntelManager().getIntel(ContactIntel.class))
            if (intel instanceof ContactIntel existing && existing.getPerson() != null && id.equals(existing.getPerson().getId())) return null;
        var person = sector.getImportantPeople().getPerson(id);
        final boolean created = person == null;
        if (!created && (person.getMarket() != market || !market.getPeopleCopy().contains(person)
                || person.getFaction() == null || !faction.equals(person.getFaction().getId()))) return null;
        if (created) {
            person = RemnantQuestUtils.createDissonant(market);
            person.getName().setFirst(RemnantQuestUtils.getString("dissonantName1"));
            person.getName().setLast(RemnantQuestUtils.getString("dissonantName2"));
            person.setMarket(market);
            var roster = sector.getImportantPeople().getData(person);
            if (roster != null && roster.getLocation() != null) roster.getLocation().setMarket(market);
        }
        boolean hadHub = BaseMissionHub.get(person) != null;
        if (!hadHub) {
            BaseMissionHub.set(person, new BaseMissionHub(person));
            person.getMemoryWithoutUpdate().set(BaseMissionHub.NUM_BONUS_MISSIONS, 1);
        }
        var entry = market.getCommDirectory().getEntryForPerson(person);
        boolean listed = entry != null;
        if (!listed) market.getCommDirectory().addPerson(person);
        else entry.setHidden(false);
        var contact = new Restored(person, market, created, hadHub, listed);
        try {
            sector.getIntelManager().addIntel(contact, true);
            return contact;
        } catch (RuntimeException | LinkageError ex) {
            contact.rollback(sector);
            throw ex;
        }
    }

    public static boolean reveal(SectorAPI sector, String marketId) {
        if (Global.getSector() != sector || !CoopGuestCareerKnowledge.hasNexCareerD() || sector.getEconomy() == null
                || sector.getIntelManager() == null || sector.getImportantPeople() == null) return false;
        var market = sector.getEconomy().getMarket(marketId);
        if (market == null || !market.isInEconomy() || market.getPrimaryEntity() == null) return false;
        String id = RemnantQuestUtils.PERSON_DISSONANT;
        var contact = sector.getIntelManager().getIntel(ContactIntel.class).stream()
                .filter(info -> info instanceof ContactIntel nativeContact && nativeContact.getPerson() != null
                        && id.equals(nativeContact.getPerson().getId()))
                .map(ContactIntel.class::cast).findFirst().orElse(null);
        if (contact == null) contact = restoreContact(sector,market,id,Factions.REMNANTS);
        if (contact == null || !supported(contact) || contact.isEnding() || contact.isEnded()
                || contact.getMapLocation(null) != market.getPrimaryEntity()) return false;
        var person = contact.getPerson();
        if (person.getMarket() != market || person.getFaction() == null || !Factions.REMNANTS.equals(person.getFaction().getId()))
            return false;
        person.getName().setFirst(RemnantQuestUtils.getString("dissonantName1"));
        person.getName().setLast(RemnantQuestUtils.getString("dissonantName2"));
        person.getMemoryWithoutUpdate().set("$nex_remM1_completed",true);
        sector.getMemoryWithoutUpdate().set("$nex_remM1_seenMission",true);
        sector.getMemoryWithoutUpdate().set("$nex_remM1_missionCompleted",true);
        sector.getMemoryWithoutUpdate().set("$nex_remM1_completed",true);
        return true;
    }

    static void restoreHistory(PersonAPI person, Object raw, boolean undo) {
        if (!(raw instanceof Map<?, ?> row) || !(row.get("flags") instanceof List<?> flags) || flags.size() > FLAGS.size()
                || !FLAGS.containsAll(flags) || !(row.get("quests") instanceof Map<?, ?> quests) || quests.size() > QUESTS.size()
                || !QUESTS.containsAll(quests.keySet()) || !(row.get("importance") instanceof String level))
            throw new IllegalArgumentException("余晖联系人历史无效");
        var importance = PersonImportance.valueOf(level);
        var counts = new LinkedHashMap<String, Integer>();
        for (var entry : quests.entrySet()) {
            if (!(entry.getValue() instanceof Number n) || n.longValue() < 0 || n.longValue() > 1000)
                throw new IllegalArgumentException("余晖联系人完成次数无效");
            counts.put((String) entry.getKey(), n.intValue());
        }
        var memory = person.getMemoryWithoutUpdate();
        if (undo || importance.ordinal() > person.getImportance().ordinal()) person.setImportance(importance);
        for (var flag : FLAGS) {
            if (flags.contains(flag)) memory.set(flag, true);
            else if (undo) memory.unset(flag);
        }
        if (BaseMissionHub.get(person) instanceof BaseMissionHub hub) hub.updateMissionCreatorsFromSpecs();
        for (var rawCreator : creators(person)) if (rawCreator instanceof HubMissionCreator creator && counts.containsKey(creator.getSpecId())) {
            int known = counts.get(creator.getSpecId());
            if (undo || known > creator.getNumCompleted()) creator.setNumCompleted(known);
        }
    }

    static void rollback(SectorAPI sector, ContactIntel contact) {
        if (contact instanceof Restored restored) restored.rollback(sector);
    }

    private static final class Restored extends SpecialContactIntel {
        private final boolean created, hadHub, listed;
        Restored(PersonAPI person, MarketAPI market, boolean created, boolean hadHub, boolean listed) {
            super(person, market);
            this.created = created;
            this.hadHub = hadHub;
            this.listed = listed;
        }
        void rollback(SectorAPI sector) {
            if (!listed) market.getCommDirectory().removePerson(person);
            if (!hadHub) {
                BaseMissionHub.set(person, null);
                person.getMemoryWithoutUpdate().unset(BaseMissionHub.NUM_BONUS_MISSIONS);
            }
            if (created) {
                market.removePerson(person);
                sector.getImportantPeople().removePerson(person);
            }
            sector.getIntelManager().removeIntel(this);
            sector.removeScript(this);
        }
    }
}
