package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.characters.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexPersonalFleetCustodyTest {
    @Test void anOwnedTaskForceCanBeRefittedAfterTheNativeRecallHasReachedItsHomeOrbit() {
        var system = proxy(LocationAPI.class, (name, args) -> null);
        var otherSystem = proxy(LocationAPI.class, (name, args) -> null);
        var home = port(system);
        assertTrue(NexPersonalSpecialForces.atHome(at(system, home, FleetAssignment.ORBIT_PASSIVE, 290), home));
        assertTrue(NexPersonalSpecialForces.atHome(at(system, home, FleetAssignment.GO_TO_LOCATION, 100), home));
        assertFalse(NexPersonalSpecialForces.atHome(at(system, home, FleetAssignment.GO_TO_LOCATION, 290), home));
        assertFalse(NexPersonalSpecialForces.atHome(at(system, port(system), FleetAssignment.ORBIT_PASSIVE, 290), home));
        assertFalse(NexPersonalSpecialForces.atHome(at(otherSystem, home, FleetAssignment.ORBIT_PASSIVE, 290), home));
    }

    private static SectorEntityToken port(LocationAPI system) {
        return proxy(SectorEntityToken.class, (name, args) -> switch (name) {
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f();
            default -> null;
        });
    }

    private static CampaignFleetAPI at(LocationAPI system, SectorEntityToken target, FleetAssignment order, float distance) {
        var assignment = proxy(FleetAssignmentDataAPI.class, (name, args) -> switch (name) {
            case "getAssignment" -> order;
            case "getTarget" -> target;
            default -> null;
        });
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f(distance, 0f);
            case "getCurrentAssignment" -> assignment;
            default -> null;
        });
    }

    @Test void identicalOfficerIdsOnFourSavesRemainFourSeparateAssets() {
        var previous = Global.getSector();
        var authority = new CareerTransfers(new HashMap<>(), "H");
        try {
            var host = new LocalFleet();
            for (String seat : List.of("A", "B", "C")) {
                var local = new LocalFleet();
                Global.setSector(local.sector);
                var ledger = new CareerTransfers(local.save, seat);
                String id = UUID.randomUUID().toString();
                var selection = new NexPersonalFleetCustody.Selection("", "stable-officer-id");
                var hold = NexPersonalFleetCustody.request(seat, id, "hold", selection.wire());
                authority.queue(hold);
                for (String other : List.of("H", "A", "B", "C")) if (!seat.equals(other)) {
                    assertEquals("REFUSED", ledger.apply(other, hold, local.fleet));
                    authority.acknowledge(other, hold.id(), "APPLIED");
                }
                assertEquals("PENDING", authority.status(hold.id()));
                assertEquals("APPLIED", ledger.apply(seat, hold, local.fleet));
                assertEquals("APPLIED", ledger.apply(seat, hold, local.fleet));
                assertTrue(local.officers.isEmpty());
                assertSame(host.original, host.officers.get(0));
                var proof = NexPersonalFleetCustody.proofs(local.sector, seat).get(0);
                assertEquals(id, proof.get("order"));
                assertEquals(selection, NexPersonalFleetCustody.identities((String)proof.get("asset")));
                assertTrue(NexPersonalFleetCustody.proofs(local.sector, "H").isEmpty());
                authority.acknowledge(seat, hold.id(), "APPLIED");
                var rollback = NexPersonalFleetCustody.request(seat, id, "rollback", "");
                var restored = new CareerTransfers(local.save, seat);
                assertEquals("APPLIED", restored.apply(seat, rollback, local.fleet));
                assertEquals("APPLIED", restored.apply(seat, rollback, local.fleet));
                assertEquals(List.of(local.original), local.officers);
                assertTrue(NexPersonalFleetCustody.proofs(local.sector, seat).isEmpty());
            }
        } finally { Global.setSector(previous); }
    }

    private static final class LocalFleet {
        final HashMap<String, Object> save = new HashMap<>();
        final List<OfficerDataAPI> officers = new ArrayList<>();
        final OfficerDataAPI original;
        final CampaignFleetAPI fleet;
        final SectorAPI sector;

        LocalFleet() {
            var flags = memory(new HashMap<>());
            var faction = proxy(FactionAPI.class, (method, args) -> "getId".equals(method) ? "player" : null);
            var personality = proxy(PersonalityAPI.class, (method, args) -> "getId".equals(method) ? "steady" : null);
            var stats = proxy(MutableCharacterStatsAPI.class, (method, args) -> "getSkillsCopy".equals(method) ? List.of() : null);
            var person = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> "stable-officer-id";
                case "getStats" -> stats;
                case "getName" -> new FullName("Officer", "Alpha", FullName.Gender.FEMALE);
                case "getGender" -> FullName.Gender.FEMALE;
                case "getPersonalityAPI" -> personality;
                case "getFaction" -> faction;
                case "getTags" -> Set.of();
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            original = proxy(OfficerDataAPI.class, (method, args) -> switch (method) {
                case "getPerson" -> person;
                case "getSkillPicks" -> List.of();
                default -> null;
            });
            officers.add(original);
            var roster = proxy(FleetDataAPI.class, (method, args) -> switch (method) {
                case "getOfficersCopy" -> List.copyOf(officers);
                case "getMembersListCopy" -> List.of();
                case "removeOfficer" -> { officers.removeIf(officer -> officer.getPerson() == args[0]); yield null; }
                case "addOfficer" -> { officers.add((OfficerDataAPI)args[0]); yield null; }
                default -> null;
            });
            fleet = proxy(CampaignFleetAPI.class, (method, args) -> "getFleetData".equals(method) ? roster : null);
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPlayerFleet" -> fleet;
                case "getPersistentData" -> save;
                default -> null;
            });
        }
    }
}
