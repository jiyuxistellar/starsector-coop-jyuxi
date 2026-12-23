package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class PirateProtectionMercenariesTest {
    private static final List<String> ROOM = List.of("H","A","B","C");

    @Test void fourSeatArrivalTracksOnlyTheActualSignerAndHonorsTheOriginalJumpPointRadius() {
        var jump = proxy(JumpPointAPI.class,(name,args) -> switch (name) {
            case "getLocation" -> new Vector2f();
            case "getMemoryWithoutUpdate" -> ApiProxies.memory(new HashMap<>());
            default -> null;
        });
        var system = proxy(StarSystemAPI.class,(name,args) -> "getEntities".equals(name) ? List.of(jump) : null);
        var outer = proxy(LocationAPI.class,(name,args) -> null);
        for (String signer : ROOM.subList(1,4)) {
            var positions = new HashMap<String,AtomicReference<LocationAPI>>();
            var pilots = new HashMap<String,CampaignFleetAPI>();
            var distance = new Vector2f(500f,0);
            for (String actor : ROOM) {
                var location = new AtomicReference<LocationAPI>(outer);
                var point = signer.equals(actor) ? distance : new Vector2f();
                positions.put(actor,location);
                pilots.put(actor,proxy(CampaignFleetAPI.class,(name,args) -> switch(name) {
                    case "getLocation" -> point;
                    case "getContainingLocation" -> location.get();
                    case "isAlive" -> true;
                    default -> null;
                }));
            }
            var arrival = new PirateProtectionMercenaries.Arrival();
            assertFalse(arrival.entered(pilots.get(signer),system));
            for (String actor : ROOM) if (!signer.equals(actor)) {
                positions.get(actor).set(system);
                assertFalse(arrival.entered(pilots.get(signer),system));
            }
            positions.get(signer).set(system);
            assertTrue(arrival.entered(pilots.get(signer),system));
            assertFalse(arrival.entered(null,system));
            assertFalse(arrival.entered(pilots.get(signer),system));
            assertSame(jump,PirateProtectionMercenaries.spawnPoint(pilots.get(signer),system));
            distance.set(501f,0);
            assertNull(PirateProtectionMercenaries.spawnPoint(pilots.get(signer),system));
            positions.get(signer).set(outer);
            assertFalse(arrival.entered(pilots.get(signer),system));
            positions.get(signer).set(system);
            assertTrue(arrival.entered(pilots.get(signer),system));
        }
    }

    @Test void onlyTheSignerCanPayToDismissTheSameMercenaryAfterReload() {
        var oldSector = Global.getSector();
        try {
            for (String actor : ROOM.subList(1,4)) {
                var data = new HashMap<String,Object>();
                var fleetList = new ArrayList<CampaignFleetAPI>();
                var location = proxy(LocationAPI.class,(name,args) -> switch(name) {
                    case "getFleets" -> fleetList;
                    case "createToken" -> proxy(SectorEntityToken.class,(n,a) -> null);
                    default -> null;
                });
                var sector = proxy(SectorAPI.class,(name,args) -> switch(name) {
                    case "getPersistentData" -> data;
                    case "getHyperspace" -> location;
                    default -> null;
                });
                Global.setSector(sector);
                var position = new Vector2f(10f,0);
                var pilot = proxy(CampaignFleetAPI.class,(name,args) -> switch(name) {
                    case "isAlive" -> true;
                    case "getContainingLocation" -> location;
                    case "getLocation" -> position;
                    default -> null;
                });
                var state = ApiProxies.memory(new HashMap<>());
                state.set("$psk_merc",true);
                state.set("$coop_pirateMercenaryPact",json(List.of("order",actor,"base")));
                var faction = proxy(FactionAPI.class,(name,args) -> "getId".equals(name) ? Factions.INDEPENDENT : null);
                var commander = proxy(PersonAPI.class,(name,args) -> switch(name) {
                    case "getId" -> "original-mercenary-commander";
                    case "getName" -> new FullName("Native","Mercenary",FullName.Gender.FEMALE);
                    case "getGender" -> FullName.Gender.FEMALE;
                    case "getFaction" -> faction;
                    default -> null;
                });
                var retired = new AtomicInteger();
                var mercenary = proxy(CampaignFleetAPI.class,(name,args) -> switch(name) {
                    case "isAlive" -> true;
                    case "getId" -> "original-mercenary";
                    case "getFaction" -> faction;
                    case "getCommander" -> commander;
                    case "getLocation" -> new Vector2f();
                    case "getContainingLocation" -> location;
                    case "getMemoryWithoutUpdate" -> state;
                    case "clearAssignments" -> { retired.incrementAndGet(); yield null; }
                    default -> null;
                });
                fleetList.add(mercenary);
                data.put("coop.career.pirateMercenaryRefs.v1",new HashMap<>(Map.of("original-mercenary",mercenary)));
                var transfers = new CareerTransfers(data,"campaign");
                var live = new AtomicBoolean(true);
                var office = new PirateProtectionMercenaries(sector,transfers,seat -> pilot,
                        (base,order) -> live.get() && "base".equals(base) && "order".equals(order));
                var card = office.cards(actor).get(0);
                assertTrue(PirateProtectionMercenaries.localStory(pilot,card.target()));
                for (String peer : ROOM) if (!actor.equals(peer)) {
                    assertTrue(office.cards(peer).isEmpty());
                    office.execute(peer,card,"PIRATE_MERC_STORY");
                }
                assertTrue(transfers.pending(actor).isEmpty());
                live.set(false);
                office.execute(actor,card,"PIRATE_MERC_STORY");
                assertTrue(transfers.pending(actor).isEmpty());
                live.set(true);
                office.execute(actor,card,"PIRATE_MERC_STORY");
                var debit = transfers.pending(actor).get(0);
                assertEquals("pskMerc_story",debit.item());
                assertEquals("original-mercenary",debit.payload());
                transfers.acknowledge("H",debit.id(),"APPLIED");
                var refreshed = new PirateProtectionMercenaries(sector,transfers,seat -> pilot,(base,order) -> live.get());
                refreshed.advance();
                assertEquals(0,retired.get());
                transfers.acknowledge(actor,debit.id(),"APPLIED");
                refreshed.advance();
                refreshed.advance();
                assertEquals(1,retired.get());
                assertTrue(refreshed.cards(actor).isEmpty());
                assertEquals(1,transfers.pending(actor).size());
                assertTrue(transfers.pending(actor).get(0).payload().contains("original-mercenary-commander"));
            }
        } finally { Global.setSector(oldSector); }
    }
}
