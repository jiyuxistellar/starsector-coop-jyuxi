package coop.save;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel.ContactState;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.ui.IntelUIAPI;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Personal contact history, including the native market of undeveloped candidates. */
final class CoopContactArchive {
    private static final EnumSet<ContactState> STATES = EnumSet.of(ContactState.PRIORITY, ContactState.NON_PRIORITY,
            ContactState.SUSPENDED, ContactState.POTENTIAL);
    private static final VarHandle PRIORITY = field("numPriorityInARow", int.class);
    private static final VarHandle ADDED_TO_DIRECTORY = field("wasAddedToCommDirectory", Boolean.class);
    private static final VarHandle ADDED_TO_MARKET = field("wasAddedToMarket", Boolean.class);
    private static final VarHandle HAD_HUB = field("hadMissionHub", boolean.class);

    private CoopContactArchive() { }

    private static VarHandle field(String name, Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(ContactIntel.class, MethodHandles.lookup())
                    .findVarHandle(ContactIntel.class, name, type);
        } catch (ReflectiveOperationException unavailable) {
            return null;
        }
    }

    private static Map<String, ContactIntel> contacts(SectorAPI sector) {
        var result = new TreeMap<String, ContactIntel>();
        var ambiguous = new HashSet<String>();
        if (sector.getIntelManager() == null || sector.getEconomy() == null) return result;
        for (var intel : sector.getIntelManager().getIntel(ContactIntel.class)) {
            if (!(intel instanceof ContactIntel contact) || contact.isEnding() || contact.isEnded()
                    || !STATES.contains(contact.getState())) continue;
            var person = contact.getPerson();
            var site = contact.getMapLocation(null);
            var market = site == null ? null : site.getMarket();
            if (person == null || person.getFaction() == null || person.getRelToPlayer() == null || person.getId() == null
                    || person.getId().isBlank() || !validMarket(sector, market) || site != market.getPrimaryEntity()
                    || person.getMarket() != null && person.getMarket() != market) continue;
            if (result.putIfAbsent(person.getId(), contact) != null) ambiguous.add(person.getId());
        }
        ambiguous.forEach(result::remove);
        return result;
    }

    private static boolean validMarket(SectorAPI sector, MarketAPI market) {
        return market != null && market.isInEconomy() && market.getPrimaryEntity() != null
                && sector.getEconomy().getMarket(market.getId()) == market;
    }

    static Map<String, Object> capture(SectorAPI sector) {
        var rows = new TreeMap<String, Object>();
        contacts(sector).forEach((id, contact) -> {
            var person = contact.getPerson();
            var row = new LinkedHashMap<String, Object>();
            row.put("market", contact.getMapLocation(null).getMarket().getId());
            row.put("faction", person.getFaction().getId());
            row.put("standing", Float.toString(person.getRelToPlayer().getRel()));
            row.put("state", contact.getState().name());
            row.put("suspended", Boolean.toString(person.getMemoryWithoutUpdate().getBoolean(BaseMissionHub.CONTACT_SUSPENDED)));
            if (PRIORITY != null) row.put("priorityDays", (int) PRIORITY.get(contact));
            if (scriptedContact(id, contact)) row.put("nexDissonant", NexDissonantHistory.capture(person));
            else if (ordinary(contact)
                    && person.getName() != null && person.getGender() != null && person.getImportance() != null) {
                row.put("profile", List.of(value(person.getName().getFirst()), value(person.getName().getLast()), person.getGender().name(),
                        value(person.getRankId()), value(person.getPostId()), value(person.getPortraitSprite()), person.getImportance().name(),
                        value(person.getVoice()), person.getTags().stream().filter(tag -> tag.startsWith("contact_")).sorted().toList()));
                var history = CoopContactMissionHistory.capture(person);
                if (!history.isEmpty()) row.put("missionHistory", history);
            }
            rows.put(id, row);
        });
        return rows;
    }

    private static String value(String text) { return text == null ? "" : text; }

    private static boolean ordinary(ContactIntel contact) {
        return contact.getClass() == ContactIntel.class || contact instanceof RestoredContact;
    }

    private static boolean scriptedContact(String id, ContactIntel contact) {
        return "nex_dissonant".equals(id) && CoopGuestCareerKnowledge.hasNexCareerD() && NexDissonantHistory.supported(contact);
    }

    static void restore(SectorAPI sector, Object raw, boolean undo) {
        if (!(raw instanceof Map<?, ?> rows) || rows.size() > 4096) throw new IllegalArgumentException("联系人归档无效");
        if (sector.getIntelManager() == null || sector.getEconomy() == null) return;
        var present = contacts(sector);
        if (undo) {
            present.forEach((id, contact) -> {
                if (!rows.containsKey(id) && contact instanceof RestoredContact restored) restored.rollback(sector);
                if (!rows.containsKey(id) && scriptedContact(id, contact)) NexDissonantHistory.rollback(sector, contact);
            });
        }
        for (var entry : rows.entrySet()) {
            String id = text(entry.getKey(), 160);
            if (id.isBlank() || !(entry.getValue() instanceof Map<?, ?> row)) throw new IllegalArgumentException("联系人编号无效");
            var state = ContactState.valueOf(text(row.get("state"), 32));
            float rel = Float.parseFloat(text(row.get("standing"), 32));
            var suspended = text(row.get("suspended"), 5);
            if (!STATES.contains(state) || !Float.isFinite(rel) || Math.abs(rel) > 1
                    || !("false".equals(suspended) || "true".equals(suspended))) throw new IllegalArgumentException("联系人状态无效");
            String faction = text(row.get("faction"), 160);
            int days = row.get("priorityDays") instanceof Number number ? Math.toIntExact(number.longValue()) : -1;
            if (days < -1 || days > ContactIntel.DAYS_AT_PRIORITY_FOR_FULL_EFFECT) throw new IllegalArgumentException("联系人优先级进度无效");
            var market = sector.getEconomy().getMarket(text(row.get("market"), 160));
            var contact = present.get(id);
            if (contact!=null) market=contact.getMapLocation(null).getMarket();
            if (contact == null && !undo) {
                if (row.containsKey("nexDissonant") && state == ContactState.SUSPENDED && validMarket(sector,market)
                        && CoopGuestCareerKnowledge.hasNexCareerD())
                    contact = NexDissonantHistory.restoreContact(sector, market, id, faction);
                else if (row.get("profile") instanceof List<?> profile) {
                    var registered=sector.getImportantPeople()==null?null:sector.getImportantPeople().getPerson(id);
                    var relocated=registered==null?null:registered.getMarket();
                    if (validMarket(sector,relocated) && relocated.getPeopleCopy().contains(registered)) market=relocated;
                    if (validMarket(sector,market)) contact = recover(sector, market, id, faction, profile, state);
                }
            }
            if (contact == null || contact.getMapLocation(null) != market.getPrimaryEntity()
                    || !faction.equals(contact.getPerson().getFaction().getId())) continue;
            var person = contact.getPerson();
            if (row.containsKey("nexDissonant") && scriptedContact(id, contact))
                NexDissonantHistory.restoreHistory(person, row.get("nexDissonant"), undo);
            else if (row.containsKey("profile") && ordinary(contact)) {
                if (contact.getState() == ContactState.POTENTIAL && state != ContactState.POTENTIAL) contact.develop(null);
                if (contact.getState() != ContactState.POTENTIAL && state == ContactState.POTENTIAL) {
                    if (!undo) continue; // The locally developed contact is newer than this candidate.
                    undoDevelopment(sector, market, contact);
                }
                CoopContactMissionHistory.restore(person, row.get("missionHistory"), undo);
            }
            contact.setState(state);
            if (days >= 0 && PRIORITY != null) PRIORITY.set(contact, days);
            person.getRelToPlayer().setRel(rel);
            var memory = person.getMemoryWithoutUpdate();
            if ("true".equals(suspended)) memory.set(BaseMissionHub.CONTACT_SUSPENDED, true);
            else memory.unset(BaseMissionHub.CONTACT_SUSPENDED);
            if (contact.getState() != state || Float.compare(person.getRelToPlayer().getRel(), rel) != 0
                    || memory.getBoolean(BaseMissionHub.CONTACT_SUSPENDED) != "true".equals(suspended))
                throw new IllegalStateException("联系人回读不一致");
        }
    }

    private static void undoDevelopment(SectorAPI sector, MarketAPI market, ContactIntel contact) {
        var person = contact.getPerson();
        if (ADDED_TO_DIRECTORY != null && Boolean.TRUE.equals(ADDED_TO_DIRECTORY.get(contact))) {
            if (market.getCommDirectory() != null) market.getCommDirectory().removePerson(person);
            ADDED_TO_DIRECTORY.set(contact, (Boolean) null);
        }
        if (ADDED_TO_MARKET != null && Boolean.TRUE.equals(ADDED_TO_MARKET.get(contact))) {
            market.removePerson(person);
            ADDED_TO_MARKET.set(contact, (Boolean) null);
        }
        if (HAD_HUB != null && !(boolean) HAD_HUB.get(contact)) BaseMissionHub.set(person, null);
        if (contact instanceof RestoredContact restored) restored.removeCreatedPerson(sector);
    }

    private static ContactIntel recover(SectorAPI sector, MarketAPI market, String id, String faction, List<?> profile,
                                        ContactState state) {
        var affiliation = sector.getFaction(faction);
        if (affiliation == null || affiliation.isPlayerFaction() || affiliation.getCustomBoolean(Factions.CUSTOM_NO_CONTACTS)
                || sector.getImportantPeople() == null || Global.getFactory() == null || profile.size() != 9
                || market.hasCondition(Conditions.DECIVILIZED)
                || market.getMemoryWithoutUpdate().getBoolean(ContactIntel.NO_CONTACTS_ON_MARKET)) return null;
        for (var intel : sector.getIntelManager().getIntel(ContactIntel.class)) {
            if (intel instanceof ContactIntel existing && existing.getPerson() != null && id.equals(existing.getPerson().getId()))
                return null;
        }
        var person = sector.getImportantPeople().getPerson(id);
        for (var place : sector.getEconomy().getMarketsCopy()) for (var candidate : place.getPeopleCopy()) {
            if (!id.equals(candidate.getId())) continue;
            if (person != null && person != candidate || place != market) return null;
            person = candidate;
        }
        boolean created = person == null;
        if (created) {
            var sex = FullName.Gender.valueOf(text(profile.get(2), 32));
            var tags = (List<?>) profile.get(8);
            if (tags.size() > 32) throw new IllegalArgumentException("联系人标签过多");
            person = Global.getFactory().createPerson();
            person.setId(id);
            person.setName(new FullName(text(profile.get(0), 200), text(profile.get(1), 200), sex));
            person.setGender(sex);
            person.setFaction(faction);
            person.setRankId(text(profile.get(3), 100));
            person.setPostId(text(profile.get(4), 100));
            person.setPortraitSprite(text(profile.get(5), 300));
            person.setImportance(PersonImportance.valueOf(text(profile.get(6), 32)));
            String voice = text(profile.get(7), 100);
            if (!voice.isEmpty()) person.setVoice(voice);
            for (var tag : tags) {
                String name = text(tag, 100);
                if (!name.startsWith("contact_")) throw new IllegalArgumentException("联系人标签无效");
                person.addTag(name);
            }
        } else if (person.getMarket() != market || person.getFaction() != affiliation
                || !Objects.equals(person.getName().getFirst(), profile.get(0))
                || !Objects.equals(person.getName().getLast(), profile.get(1))) return null;
        var contact = new RestoredContact(person, market, created);
        try {
            if (state != ContactState.POTENTIAL) contact.develop(null);
            sector.getIntelManager().addIntel(contact, true, null);
        } catch (RuntimeException | LinkageError failure) {
            contact.rollback(sector);
            throw failure;
        }
        return contact;
    }

    private static String text(Object raw, int max) {
        if (!(raw instanceof String value) || value.length() > max || value.indexOf('\0') >= 0)
            throw new IllegalArgumentException("联系人归档字段无效");
        return value;
    }

    private static final class RestoredContact extends ContactIntel {
        private final boolean createdPerson;

        RestoredContact(PersonAPI person, MarketAPI market, boolean createdPerson) {
            super(person, market);
            this.createdPerson = createdPerson;
            hadMissionHub = BaseMissionHub.get(person) != null;
        }

        @Override public void develop(IntelUIAPI ui) {
            super.develop(ui);
            if (!createdPerson) return;
            var people = Global.getSector().getImportantPeople();
            if (people.getPerson(person.getId()) == null) people.addPerson(person);
            var data = people.getData(person);
            if (data != null && data.getLocation() != null) data.getLocation().setMarket(market);
        }

        @Override protected void notifyEnding() {
            super.notifyEnding();
            removeCreatedPerson(Global.getSector());
        }

        private void removeCreatedPerson(SectorAPI sector) {
            if (createdPerson && sector.getImportantPeople().getPerson(person.getId()) == person)
                sector.getImportantPeople().removePerson(person);
        }

        void rollback(SectorAPI sector) {
            if (Boolean.TRUE.equals(wasAddedToCommDirectory) && market.getCommDirectory() != null)
                market.getCommDirectory().removePerson(person);
            if (Boolean.TRUE.equals(wasAddedToMarket)) market.removePerson(person);
            if (!hadMissionHub) BaseMissionHub.set(person, null);
            removeCreatedPerson(sector);
            sector.getIntelManager().removeIntel(this);
            sector.removeScript(this);
        }
    }
}
