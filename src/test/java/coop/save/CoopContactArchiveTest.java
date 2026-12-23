package coop.save;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Random;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopContactArchiveTest {
    @Test
    void nativeContactKeepsItsOfferCycleAcrossRefusalReconnectAndTheNextMonth() throws Exception {
        var previous = Global.getSector();
        var previousSettings = Global.getSettings();
        var previousFactory = Global.getFactory();
        var specs = new ArrayList<PersonMissionSpec>();
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getAllMissionSpecs" -> specs;
            case "getMissionSpec" -> specs.stream().filter(spec -> spec.getMissionId().equals(args[0])).findFirst().orElse(null);
            case "getAllBarEventSpecs" -> List.of();
            case "getColor" -> java.awt.Color.WHITE;
            default -> null;
        }));
        specs.addAll(List.of(offer("shipment", false), offer("introduction", true), offer("relief", false)));
        float previousInterval = BaseMissionHub.UPDATE_INTERVAL;
        int oldMin = BaseMissionHub.MIN_TO_SHOW;
        int oldMax = BaseMissionHub.MAX_TO_SHOW;
        int oldBonus = BaseMissionHub.MAX_TO_SHOW_WITH_BONUS;
        BaseMissionHub.UPDATE_INTERVAL = 30f;
        BaseMissionHub.MIN_TO_SHOW = BaseMissionHub.MAX_TO_SHOW = BaseMissionHub.MAX_TO_SHOW_WITH_BONUS = 3;
        try {
            var a = new Campaign();
            var b = new Campaign();
            var aContact = a.developAt("hegemony-port", "A-contact", .37f);
            var bContact = b.developAt("independent-port", "B-contact", .66f);
            a.bind();
            var aHub = (BaseMissionHub) BaseMissionHub.get(aContact.getPerson());
            var firstOffers = offers(aHub);
            assertEquals(java.util.Set.of("shipment", "introduction", "relief"), firstOffers.keySet());
            aHub.accept(null, Map.of(), "introduction");
            aHub.accept(null, Map.of(), "relief");
            aHub.doCleanup(null, Map.of());
            var declined = offers(aHub);
            assertEquals(Map.of("shipment", firstOffers.get("shipment")), declined);
            aHub.doCleanup(null, Map.of());
            assertEquals(declined, offers(aHub));
            aHub.doCleanup(null, Map.of());
            var aSaved = CoopJson.parseObject(CoopNexCommandLedger.json(CoopContactArchive.capture(a.sector)));

            b.bind();
            var bHub = (BaseMissionHub) BaseMissionHub.get(bContact.getPerson());
            var bOffers = offers(bHub);
            bHub.doCleanup(null, Map.of());
            var bSaved = CoopContactArchive.capture(b.sector);
            assertEquals(3, bOffers.size());

            var recovered = new Campaign();
            recovered.port("hegemony-port", new ArrayList<>());
            var unrelated = recovered.developAt("independent-port", "local-existing", .57f);
            recovered.bind();
            CoopContactArchive.restore(recovered.sector, aSaved, false);
            CoopContactArchive.restore(recovered.sector, aSaved, false);
            var restored = recovered.contact("A-contact");
            var restoredHub = (BaseMissionHub) BaseMissionHub.get(restored.getPerson());
            assertSame(recovered.ports.get("hegemony-port").getPrimaryEntity(), restored.getMapLocation(null));
            assertEquals(.37f, restored.getPerson().getRelToPlayer().getRel());
            assertSame(unrelated, recovered.contact("local-existing"));
            assertEquals(.57f, unrelated.getPerson().getRelToPlayer().getRel());
            assertEquals(declined, offers(restoredHub));

            restoredHub.doCleanup(null, Map.of());
            recovered.day += 32;
            assertEquals(java.util.Set.of("shipment"), offers(restoredHub).keySet());
            restoredHub.doCleanup(null, Map.of());
            recovered.day += 15;
            assertEquals(java.util.Set.of("shipment", "relief"), offers(restoredHub).keySet());
            var advanced = CoopContactArchive.capture(recovered.sector);
            CoopContactArchive.restore(recovered.sector, aSaved, false);
            assertEquals(advanced, CoopContactArchive.capture(recovered.sector));

            b.bind();
            assertEquals(bSaved, CoopContactArchive.capture(b.sector));
            assertEquals(bOffers, offers(bHub));
            assertEquals(.66f, bContact.getPerson().getRelToPlayer().getRel());

            var oldSave = new Campaign();
            var candidate = oldSave.candidateAt("hegemony-port", "A-contact", .11f);
            var before = CoopContactArchive.capture(oldSave.sector);
            CoopContactArchive.restore(oldSave.sector, aSaved, false);
            assertSame(candidate, oldSave.contact("A-contact"));
            assertEquals(declined, offers((BaseMissionHub) BaseMissionHub.get(candidate.getPerson())));
            CoopContactArchive.restore(oldSave.sector, before, true);
            assertEquals(ContactIntel.ContactState.POTENTIAL, candidate.getState());
            assertNull(BaseMissionHub.get(candidate.getPerson()));
            assertFalse(oldSave.people.containsKey("A-contact"));
            assertEquals(before, CoopContactArchive.capture(oldSave.sector));
        } finally {
            BaseMissionHub.UPDATE_INTERVAL = previousInterval;
            BaseMissionHub.MIN_TO_SHOW = oldMin;
            BaseMissionHub.MAX_TO_SHOW = oldMax;
            BaseMissionHub.MAX_TO_SHOW_WITH_BONUS = oldBonus;
            Global.setSector(previous);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }

    private static PersonMissionSpec offer(String id, boolean once) throws Exception {
        var spec = new JSONObject(Map.of("mission id", id, "tagsAny", "contact_trade", "plugin", "fixture",
                "min timeout", 45, "max timeout", 45, "tags", once ? Tags.MISSION_NON_REPEATABLE : ""));
        return new PersonMissionSpec(spec) {
            @Override public HubMission createMission() {
                HubMissionCreator[] creator = {null};
                long[] choice = {0};
                return proxy(HubMission.class, (name, args) -> switch (name) {
                    case "getMissionId" -> id;
                    case "getBlurbText" -> Long.toString(choice[0]);
                    case "getCreator" -> creator[0];
                    case "setCreator" -> { creator[0] = (HubMissionCreator) args[0]; yield null; }
                    case "setGenRandom" -> { choice[0] = ((Random) args[0]).nextLong(); yield null; }
                    case "accept" -> { creator[0].incrCompleted(); yield null; }
                    default -> null;
                });
            }
        };
    }

    private static Map<String, String> offers(BaseMissionHub hub) {
        var target = proxy(SectorEntityToken.class, (name, args) -> name.equals("getActivePerson") ? hub.getPerson() : null);
        var dialog = proxy(InteractionDialogAPI.class, (name, args) -> name.equals("getInteractionTarget") ? target : null);
        hub.prepare(dialog, Map.of());
        var result = new TreeMap<String, String>();
        for (var mission : hub.getOfferedMissions()) result.put(mission.getMissionId(), mission.getBlurbText());
        return result;
    }

    @Test void aVerifiedRelocatedContactKeepsTheSamePersonAndRecoversAtTheCurrentNativePort() {
        var previous=Global.getSector();
        var settings=Global.getSettings();
        var factory=Global.getFactory();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            for (String actor:List.of("H","A","B","C")) {
                var fixture=new Campaign();
                Global.setSector(fixture.sector);
                Global.setFactory(proxy(FactoryAPI.class,(name,args)->{
                    if ("createPerson".equals(name)) fail("The active native NPC must be reused");
                    return null;
                }));
                var relocated=fixture.port("relocated",new ArrayList<>());
                fixture.ports.remove("port");
                String id=actor+"-relocated";
                var original=fixture.person();
                original.setId(id);
                original.setName(new FullName("Ari","Sen",FullName.Gender.FEMALE));
                original.setImportance(com.fs.starfarer.api.campaign.PersonImportance.MEDIUM);
                relocated.addPerson(original);
                fixture.people.put(id,original);
                var archive=Map.of(id,row("PRIORITY",.37f,false,12));
                CoopContactArchive.restore(fixture.sector,archive,false);
                CoopContactArchive.restore(fixture.sector,archive,false);
                assertEquals(1,fixture.contacts.size());
                var contact=(com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel)fixture.contacts.get(0);
                assertSame(original,contact.getPerson());
                assertSame(relocated.getPrimaryEntity(),contact.getMapLocation(null));
                assertEquals(.37f,original.getRelToPlayer().getRel(),.0001f);
                assertTrue(fixture.residents.isEmpty());
            }
        } finally {
            Global.setSector(previous);
            Global.setSettings(settings);
            Global.setFactory(factory);
        }
    }

    @Test void eachSeatCanRebuildItsOwnContactsWithoutConsumingANewContactSlotOrDuplicatingTheNpc() {
        var previous = Global.getSector();
        var settings = Global.getSettings();
        var factory = Global.getFactory();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            for (String player : List.of("H", "A", "B", "C")) {
                var fixture = new Campaign();
                Global.setSector(fixture.sector);
                Global.setFactory(proxy(FactoryAPI.class, (name, args) -> name.equals("createPerson") ? fixture.person() : null));
                var profiles = Map.of(
                        player + "-latent", row("POTENTIAL", -.05f, false, 0),
                        player + "-priority", row("PRIORITY", .37f, false, 12),
                        player + "-suspended", row("SUSPENDED", .41f, true, 4));
                var stored = CoopJson.parseObject(CoopNexCommandLedger.json(profiles));
                CoopContactArchive.restore(fixture.sector, stored, false);
                CoopContactArchive.restore(fixture.sector, stored, false);
                assertEquals(3, fixture.contacts.size());
                assertEquals(2, fixture.residents.size());
                assertEquals(2, fixture.people.size());
                assertEquals(stored, CoopJson.parseObject(CoopNexCommandLedger.json(CoopContactArchive.capture(fixture.sector))));

                CoopContactArchive.restore(fixture.sector, Map.of(), true);
                assertTrue(fixture.contacts.isEmpty());
                assertTrue(fixture.residents.isEmpty());
                assertTrue(fixture.people.isEmpty());
                assertTrue(fixture.scripts.isEmpty());
            }
        } finally {
            Global.setSector(previous);
            Global.setSettings(settings);
            Global.setFactory(factory);
        }
    }

    private static Map<String, Object> row(String state, float reputation, boolean suspended, int days) {
        return Map.of("market", "port", "faction", "independent", "standing", Float.toString(reputation),
                "state", state, "suspended", Boolean.toString(suspended), "priorityDays", days,
                "profile", List.of("Ari", "Sen", "FEMALE", "citizen", "trader", "portrait", "MEDIUM", "faithful",
                        List.of("contact_trade")));
    }

    private static final class Campaign {
        final List<Object> scripts = new ArrayList<>();
        final List<PersonAPI> residents = new ArrayList<>();
        final Map<String, PersonAPI> people = new HashMap<>();
        final Map<String, MarketAPI> ports = new HashMap<>();
        final List<IntelInfoPlugin> contacts = new ArrayList<>();
        final FactionAPI faction = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? "independent" : null);
        final MarketAPI market;
        final SectorAPI sector;
        long day = 10;

        Campaign() {
            market=port("port",residents);
            var manager = proxy(IntelManagerAPI.class, (name, args) -> switch (name) {
                case "getIntel" -> List.copyOf(contacts);
                case "addIntel" -> { contacts.add((IntelInfoPlugin) args[0]); yield null; }
                case "removeIntel" -> { contacts.remove(args[0]); yield null; }
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (name, args) -> switch (name) {
                case "getMarket" -> ports.get(args[0]);
                case "getMarketsCopy" -> List.copyOf(ports.values());
                default -> null;
            });
            var registry = proxy(ImportantPeopleAPI.class, (name, args) -> switch (name) {
                case "getPerson" -> people.get(args[0]);
                case "addPerson" -> { var person = (PersonAPI) args[0]; people.put(person.getId(), person); yield null; }
                case "removePerson" -> { people.remove(((PersonAPI) args[0]).getId()); yield null; }
                default -> null;
            });
            var clock = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
                case "getTimestamp" -> day;
                case "getElapsedDaysSince" -> (float) (day - (long) args[0]);
                default -> null;
            });
            var memory = ApiProxies.memory(new HashMap<>());
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getScripts" -> List.copyOf(scripts);
                case "addScript" -> { scripts.add(args[0]); yield null; }
                case "removeScript" -> { scripts.remove(args[0]); yield null; }
                case "getIntelManager" -> manager;
                case "getEconomy" -> economy;
                case "getFaction" -> "independent".equals(args[0]) ? faction : null;
                case "getImportantPeople" -> registry;
                case "getClock" -> clock;
                case "getMemoryWithoutUpdate" -> memory;
                default -> null;
            });
        }

        void bind() {
            Global.setSector(sector);
            Global.setFactory(proxy(FactoryAPI.class, (name, args) -> name.equals("createPerson") ? person() : null));
        }

        ContactIntel developAt(String portId, String id, float reputation) {
            var contact = candidateAt(portId, id, reputation);
            contact.develop(null);
            assertEquals(ContactIntel.ContactState.NON_PRIORITY, contact.getState());
            assertSame(ports.get(portId), contact.getPerson().getMarket());
            return contact;
        }

        ContactIntel candidateAt(String portId, String id, float reputation) {
            bind();
            new BarEventManager();
            port(portId, new ArrayList<>());
            var data = new HashMap<>(row("POTENTIAL", reputation, false, 0));
            data.put("market", portId);
            CoopContactArchive.restore(sector, Map.of(id, data), false);
            var contact = contact(id);
            assertEquals(ContactIntel.ContactState.POTENTIAL, contact.getState());
            return contact;
        }

        ContactIntel contact(String id) {
            return contacts.stream().filter(it -> it instanceof ContactIntel contact && id.equals(contact.getPerson().getId()))
                    .map(ContactIntel.class::cast).findFirst().orElseThrow();
        }

        MarketAPI port(String id,List<PersonAPI> residents) {
            var location=proxy(SectorEntityToken.class,(name,args)->"getMarket".equals(name)?ports.get(id):null);
            var memory=ApiProxies.memory(new HashMap<>());
            var comm=proxy(CommDirectoryAPI.class,(name,args)->null);
            var terminal=proxy(MarketAPI.class,(name,args)->switch(name) {
                case "getId" -> id;
                case "getFaction" -> faction;
                case "getPrimaryEntity" -> location;
                case "getMemoryWithoutUpdate" -> memory;
                case "getCommDirectory" -> comm;
                case "getPeopleCopy" -> List.copyOf(residents);
                case "isInEconomy" -> true;
                case "addPerson" -> { var person=(PersonAPI)args[0]; residents.add(person);person.setMarket(ports.get(id));yield null; }
                case "removePerson" -> { residents.remove(args[0]);((PersonAPI)args[0]).setMarket(null);yield null; }
                default -> null;
            });
            ports.put(id,terminal);
            return terminal;
        }

        PersonAPI person() {
            var properties = new TreeMap<String, Object>();
            var tags = new HashSet<String>();
            var memory = ApiProxies.memory(new HashMap<>());
            float[] standing = {0f};
            var relation = proxy(RelationshipAPI.class, (name, args) -> switch (name) {
                case "getRel" -> standing[0];
                case "setRel" -> { standing[0] = (Float) args[0]; yield null; }
                default -> null;
            });
            return proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getFaction" -> faction;
                case "getTags" -> tags;
                case "getNameString" -> ((FullName) properties.get("Name")).getFullName();
                case "addTag" -> { tags.add((String) args[0]); yield null; }
                case "getRelToPlayer" -> relation;
                case "getMemoryWithoutUpdate", "getMemory" -> memory;
                default -> {
                    if (name.startsWith("set")) { properties.put(name.substring(3), args[0]); yield null; }
                    yield name.startsWith("get") ? properties.get(name.substring(3)) : null;
                }
            });
        }
    }
}
