package coop.campaign;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.intel.PersonBountyIntel;
import com.fs.starfarer.api.impl.campaign.intel.PersonBountyManager;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static coop.testing.TestSessions.activeGuestSession;
import static coop.testing.TestSessions.activeHostSession;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopPersonBountyLifecycleTest {
    private final SectorAPI previousSector = Global.getSector();
    private final SettingsAPI previousSettings = Global.getSettings();

    @AfterEach void restoreGlobals() {
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
    }

    @Test void nativePublicationStartsTheClockAndOnlyTheLatestSnapshotSurvivesTimeoutAndRejoin() throws Exception {
        Global.setSettings(proxy(SettingsAPI.class,(m,a) -> "getInt".equals(m) ? 1 : null));
        var hostWorld = new World();
        var guestWorld = new World();
        var wallClock = new AtomicLong(10_000);
        var net = new RecordingNetService(CoopConnectionRole.HOST);
        var host = new CoopCampaignReplicator(net,activeHostSession(),wallClock::get);
        var guest = guest(wallClock);

        Global.setSector(hostWorld.sector);
        var nativeBounty = stockBounty(hostWorld);
        var manager = new ScheduledBounty(hostWorld,nativeBounty);
        assertSame(manager,PersonBountyManager.getInstance());
        manager.getTracker().forceIntervalElapsed();
        manager.advance(0.25f);
        assertEquals(List.of(nativeBounty),manager.getActive());
        assertTrue(hostWorld.intel.isEmpty());
        host.tickHostBountySync();
        assertEquals("[]",payload(net.sent.get(0)));

        hostWorld.publish();
        manager.advance(2.5f);
        wallClock.addAndGet(5_000);
        host.tickHostBountySync();
        var live = stamp(net.sent.get(1),"host-player","session-a");
        var row = CoopHostBountySync.decode(payload(live)).get(0);
        assertEquals(7.5f,row.days());
        assertEquals(6400f,row.credits());
        assertEquals("wanted-fleet",row.fleet());
        assertEquals("staging-planet",row.clue());
        assertTrue(hostWorld.intel.contains(nativeBounty));
        assertEquals(List.of(nativeBounty.getFleet()),CoopHostBountySync.targets(hostWorld.sector));

        Global.setSector(guestWorld.sector);
        guest.handle(stamp(live,"other-guest","session-a"));
        guest.handle(stamp(live,"host-player","old-session"));
        assertTrue(guestWorld.intel.isEmpty());
        guest.handle(live);
        var mirror = guestWorld.mirror();
        assertSame(guestWorld.clue,mirror.getMapLocation(null));

        Global.setSector(hostWorld.sector);
        host.rearmSessionBaselines();
        host.tickHostBountySync();
        var baseline = stamp(net.sent.get(2),"host-player","session-a");
        Global.setSector(guestWorld.sector);
        var resumed = guest(wallClock);
        resumed.handle(baseline);
        assertSame(mirror,guestWorld.mirror());
        resumed.handle(stamp(net.sent.get(0),"host-player","session-a"));
        assertSame(mirror,guestWorld.mirror());

        Global.setSector(hostWorld.sector);
        manager.advance(8f);
        assertEquals(PersonBountyIntel.BountyResultType.END_TIME,nativeBounty.getResult().type);
        assertEquals(0,nativeBounty.getResult().payment);
        assertNull(nativeBounty.getFleet());
        assertEquals(List.of(FleetAssignment.GO_TO_LOCATION_AND_DESPAWN),hostWorld.assignments);
        assertTrue(CoopHostBountySync.targets(hostWorld.sector).isEmpty());
        wallClock.addAndGet(5_000);
        host.tickHostBountySync();
        var expired = stamp(net.sent.get(3),"host-player","session-a");
        assertEquals("[]",payload(expired));

        Global.setSector(guestWorld.sector);
        resumed.handle(expired);
        resumed.handle(baseline);
        resumed.handle(live);
        assertTrue(guestWorld.intel.isEmpty());
        assertTrue(guestWorld.queued.isEmpty());
    }

    private static CoopCampaignReplicator guest(AtomicLong wallClock) {
        return new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.GUEST),activeGuestSession(),wallClock::get);
    }

    private static CoopMessages.Message stamp(CoopMessages.Message msg, String sender, String session) {
        return new CoopMessages.Message(msg.type(),session,msg.seq(),msg.sentAtMillis(),msg.payloadJson(),sender);
    }

    private static String payload(CoopMessages.Message msg) {
        return CoopMessages.requiredPayloadString(msg,"hostBounties");
    }

    private static PersonBountyIntel stockBounty(World world) throws ReflectiveOperationException {
        // An already generated native bounty, with deterministic identity and inventory.
        var unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        var result = (PersonBountyIntel)((sun.misc.Unsafe)unsafe.get(null)).allocateInstance(PersonBountyIntel.class);
        var wanted = proxy(PersonAPI.class,(m,a) -> switch (m) {
            case "getId" -> "wanted-officer";
            case "getName" -> new FullName("Kite","Runner",FullName.Gender.ANY);
            default -> null;
        });
        var flagship = proxy(FleetMemberAPI.class,(m,a) -> "getCaptain".equals(m) ? wanted : null);
        var neutral = proxy(FactionAPI.class,(m,a) -> "getId".equals(m) ? "neutral" : null);
        var sponsor = proxy(FactionAPI.class,(m,a) -> "getDisplayName".equals(m) ? "Hegemony" : null);
        var flight = proxy(CampaignFleetAIAPI.class,(m,a) -> {
            if (m.equals("addAssignment")) world.assignments.add((FleetAssignment)a[0]);
            return null;
        });
        var fleet = proxy(CampaignFleetAPI.class,(m,a) -> switch (m) {
            case "getId" -> "wanted-fleet";
            case "getContainingLocation" -> world.system;
            case "getFlagship" -> flagship;
            case "getFaction" -> neutral;
            case "getAI" -> flight;
            case "getMemoryWithoutUpdate","getMemory" -> world.fleetMemory;
            default -> null;
        });
        nativeField(result,"person",wanted);
        nativeField(result,"fleet",fleet);
        nativeField(result,"faction",sponsor);
        nativeField(result,"hideoutLocation",world.clue);
        nativeField(result,"bountyCredits",6400f);
        result.setDuration(5f);
        return result;
    }

    private static void nativeField(PersonBountyIntel result, String name, Object value) throws ReflectiveOperationException {
        var field = PersonBountyIntel.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(result,value);
    }

    private static final class ScheduledBounty extends PersonBountyManager {
        private final World world;
        private PersonBountyIntel next;

        ScheduledBounty(World world, PersonBountyIntel next) { this.world = world; this.next = next; }

        @Override protected EveryFrameScript createEvent() {
            var event = next;
            next = null;
            if (event != null) world.manager.queueIntel(event);
            return event;
        }
    }

    private static final class World {
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<PersonBountyIntel> queued = new ArrayList<>();
        final List<FleetAssignment> assignments = new ArrayList<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI fleetMemory = memory(new HashMap<>());
        final SectorEntityToken clue = proxy(SectorEntityToken.class,this::clue);
        final StarSystemAPI system = proxy(StarSystemAPI.class,(m,a) -> switch (m) {
            case "getId" -> "known-system";
            case "getName" -> "Staging system";
            case "getEntityById" -> "staging-planet".equals(a[0]) ? clue : null;
            case "getFleets" -> List.of();
            default -> null;
        });
        final IntelManagerAPI manager = proxy(IntelManagerAPI.class,(m,a) -> switch (m) {
            case "getIntel" -> a==null ? List.copyOf(intel) : entries((Class<?>)a[0]);
            case "queueIntel" -> queued.add((PersonBountyIntel)a[0]);
            case "addIntel" -> intel.add((IntelInfoPlugin)a[0]);
            case "removeIntel" -> intel.remove(a[0]);
            default -> null;
        });
        final CampaignClockAPI clock = proxy(CampaignClockAPI.class,(m,a) -> switch (m) {
            case "convertToDays" -> a[0];
            case "getTimestamp" -> 77L;
            default -> null;
        });
        final EconomyAPI economy = proxy(EconomyAPI.class,(m,a) -> "getNumMarkets".equals(m) ? 2 : null);
        final com.fs.starfarer.api.campaign.rules.MemoryAPI sectorMemory = memory(new HashMap<>());
        final Map<String,Object> save = new HashMap<>();
        final SectorAPI sector = proxy(SectorAPI.class,(m,a) -> switch (m) {
            case "getIntelManager" -> manager;
            case "getClock" -> clock;
            case "getEconomy" -> economy;
            case "getMemoryWithoutUpdate" -> sectorMemory;
            case "getPersistentData" -> save;
            case "getAllLocations","getStarSystems" -> List.of(system);
            case "getEntityById" -> "staging-planet".equals(a[0]) ? clue : null;
            default -> null;
        });

        private Object clue(String method, Object[] args) {
            return switch (method) {
                case "getId" -> "staging-planet";
                case "getName" -> "Staging planet";
                case "getContainingLocation" -> system;
                default -> null;
            };
        }

        private List<IntelInfoPlugin> entries(Class<?> type) {
            List<IntelInfoPlugin> available = new ArrayList<>(intel);
            available.addAll(queued);
            return available.stream().filter(type::isInstance).toList();
        }

        void publish() {
            var bounty = queued.remove(0);
            bounty.setPlayerVisibleTimestamp(77L);
            bounty.reportMadeVisibleToPlayer();
            intel.add(bounty);
        }

        CoopHostBountySync.Mirror mirror() {
            return intel.stream().filter(CoopHostBountySync.Mirror.class::isInstance)
                    .map(CoopHostBountySync.Mirror.class::cast).findFirst().orElseThrow();
        }
    }
}
