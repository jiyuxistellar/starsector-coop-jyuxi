package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Nex_DecivEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexDecivRevivalTest {
    @Test void readbackOfAPaidRevivalCompletesOnlyThePinnedAdministratorOnBothSectors() {
        var previous = Global.getSector();
        try {
            String order = UUID.randomUUID().toString();
            var host = new RevivalSite(order, Factions.INDEPENDENT);
            var row = new LinkedHashMap<String, Object>(new NexDecivView.Terms("foundColony", "", 0, "", 0).wire());
            row.putAll(Map.of("actor", "A", "site", host.planet.getId(), "version", "4", "phase", "FOUNDING"));
            CareerBoard.table(host.save, "decivTransactions").put(order, json(row));
            CareerBoard.table(host.save, "decivReservations").put(host.planet.getId(), order);
            var transfers = new CareerTransfers(host.save, "host");
            var supply = new CareerTransfers.Effect(order + ".supplies", "A", "COMMODITY", "supplies", "", -Nex_DecivEvent.SUPPLIES_TO_COLONIZE);
            var equipment = new CareerTransfers.Effect(order + ".equipment", "A", "COMMODITY", "heavy_machinery", "", -Nex_DecivEvent.MACHINERY_TO_COLONIZE);
            for (var debit : List.of(supply, equipment)) {
                transfers.queue(debit);
                transfers.acknowledge("A", debit.id(), "APPLIED");
            }
            Global.setSector(host.sector);
            assertNull(NexDecivRevival.recover(host.sector, host.planet, UUID.randomUUID().toString()));
            assertNull(host.governor);

            var restored = new NexDecivTransactions(host.sector, new CareerTransfers(host.save, "host"));
            restored.advance();
            assertSame(host.original, host.governor);
            assertEquals(Ranks.POST_ADMINISTRATOR, host.original.getPostId());
            assertEquals(List.of(host.original), host.members);
            assertEquals(List.of(host.original), host.directory);
            assertEquals(1, host.occupancies);
            assertFalse(host.flags.getBoolean(Nex_DecivEvent.MEM_KEY_HAS_EVENT));
            assertEquals(1, transfers.pending("A").size());
            assertEquals(NexDecivRevival.STANDING, transfers.pending("A").get(0).kind());
            assertTrue(transfers.pending("B").isEmpty());
            assertTrue(transfers.pending("H").isEmpty());

            var observer = new RevivalSite(order, Factions.INDEPENDENT);
            Global.setSector(observer.sector);
            NexDecivRevival.mirror(observer.sector, restored.snapshot("B"));
            NexDecivRevival.mirror(observer.sector, restored.snapshot("B"));
            assertSame(observer.original, observer.governor);
            assertEquals(1, observer.occupancies);

            var replacement = new RevivalSite(order, Factions.HEGEMONY);
            Global.setSector(replacement.sector);
            NexDecivRevival.mirror(replacement.sector, restored.snapshot("B"));
            assertNull(replacement.governor);
            assertNull(NexDecivRevival.recover(replacement.sector, replacement.planet, order));
        } finally {
            Global.setSector(previous);
        }
    }

    private static final class RevivalSite {
        final Map<String, Object> save = new LinkedHashMap<>();
        final MemoryAPI flags = memory(new LinkedHashMap<>());
        final List<PersonAPI> members = new ArrayList<>(), directory = new ArrayList<>();
        final Map<String, PersonAPI> knownPeople = new LinkedHashMap<>();
        final PlanetAPI planet;
        final MarketAPI market;
        final SectorAPI sector;
        final PersonAPI original;
        PersonAPI governor;
        int occupancies;

        RevivalSite(String order,String faction) {
            var primaryFaction = proxy(FactionAPI.class,(name,args)->"getId".equals(name) ? Factions.INDEPENDENT : null);
            var marketRef = new MarketAPI[1];
            planet = proxy(PlanetAPI.class,(name,args)->switch (name) {
                case "getId", "getName" -> "native-revival-site";
                case "isAlive" -> true;
                case "getMarket" -> marketRef[0];
                default -> null;
            });
            var currentPost = new String[1];
            var currentMarket = new MarketAPI[1];
            original = proxy(PersonAPI.class,(name,args)->switch (name) {
                case "getId" -> "survivor-administrator";
                case "getFaction" -> primaryFaction;
                case "getPostId" -> currentPost[0];
                case "getMarket" -> currentMarket[0];
                case "setPostId" -> { currentPost[0] = (String)args[0]; yield null; }
                case "setMarket" -> { currentMarket[0] = (MarketAPI)args[0]; yield null; }
                default -> null;
            });
            var entry = proxy(CommDirectoryEntryAPI.class,(name,args)->null);
            var comm = proxy(CommDirectoryAPI.class,(name,args)->switch (name) {
                case "getEntryForPerson" -> directory.contains(args[0]) ? entry : null;
                case "addPerson" -> { directory.add((PersonAPI)args[0]); yield null; }
                default -> null;
            });
            market = proxy(MarketAPI.class,(name,args)->switch (name) {
                case "getId", "getName" -> "original-revival-market";
                case "getFactionId" -> faction;
                case "getPrimaryEntity" -> planet;
                case "getMemoryWithoutUpdate" -> flags;
                case "getPeopleCopy" -> new ArrayList<>(members);
                case "addPerson" -> { members.add((PersonAPI)args[0]); yield null; }
                case "getCommDirectory" -> comm;
                case "getSize" -> 3;
                case "isInEconomy" -> true;
                case "hasIndustry" -> List.of(Industries.POPULATION, Industries.SPACEPORT).contains(args[0]);
                case "getAdmin" -> governor;
                case "setAdmin" -> { governor = (PersonAPI)args[0]; occupancies++; yield null; }
                default -> null;
            });
            marketRef[0] = market;
            var peopleLocation = proxy(ImportantPeopleAPI.PersonLocationAPI.class,(name,args)->null);
            var peopleData = proxy(ImportantPeopleAPI.PersonDataAPI.class,(name,args)->"getLocation".equals(name) ? peopleLocation : null);
            var people = proxy(ImportantPeopleAPI.class,(name,args)->switch (name) {
                case "getPerson" -> knownPeople.get(args[0]);
                case "addPerson" -> { var person = (PersonAPI)args[0]; knownPeople.put(person.getId(),person); yield null; }
                case "getData" -> peopleData;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class,(name,args)->"getMarket".equals(name) && market.getId().equals(args[0]) ? market : null);
            var intel = proxy(IntelManagerAPI.class,(name,args)->"getIntel".equals(name) ? List.of() : null);
            sector = proxy(SectorAPI.class,(name,args)->switch (name) {
                case "getPersistentData" -> save;
                case "getEntityById" -> planet.getId().equals(args[0]) ? planet : null;
                case "getEconomy" -> economy;
                case "getFaction" -> Factions.INDEPENDENT.equals(args[0]) ? primaryFaction : null;
                case "getImportantPeople" -> people;
                case "getIntelManager" -> intel;
                default -> null;
            });
            flags.set("$coopNexIndependentSettlementFounding", order);
            flags.set("$coopNexIndependentSettlementFounder", original);
            flags.set(Nex_DecivEvent.MEM_KEY_HAS_EVENT, true);
        }
    }
}
