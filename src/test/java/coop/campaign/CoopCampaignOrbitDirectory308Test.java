package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.seed.CoopWorldIdentityRegistry;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import coop.util.CoopDebug;
import java.lang.reflect.Modifier;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.campaign.CoopOrbitSystemDirectory308Test.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual production tick, wire snapshots and finite native-access counts. */
class CoopCampaignOrbitDirectory308Test {
    @AfterEach void clearWorld() {
        CoopGuestMirrorHandle.clear(); CoopWorldIdentityRegistry.invalidate(); Global.setSector(null);
    }

    @Test void twoFullRotationsKeepWireOrderAndCaptureFreshAnglesWithOnlyVisitedSlotIdReads() {
        var a = new SystemState("corvus"); var b = new SystemState("magec"); var c = new SystemState("duzahk");
        var rig = new Rig(a, b, c); var ids = new ArrayList<String>();
        for (int tick = 0; tick < 6; tick++) {
            var current = List.of(a, b, c).get(tick % 3); current.angle = 30 + tick;
            var messages = rig.tick(); assertEquals(1, messages.size());
            ids.add(location(messages.get(0)));
            assertEquals(30 + tick, entry(messages.get(0)).angle());
        }
        assertEquals(List.of("corvus", "magec", "duzahk", "corvus", "magec", "duzahk"), ids);
        assertEquals(6, rig.world.directoryReads, "engine membership remains fresh on every tick");
        // No index: the registry reads getId twice on a miss; each slot also checks it once.
        // Three cold resolutions (6) + six selected-slot checks (6), plus optional send diagnostics.
        assertEquals(12 + (CoopDebug.diagnosticsEnabled() ? 6 : 0), a.idReads + b.idReads + c.idReads);
        assertEquals(0, a.tagReads + b.tagReads + c.tagReads);
    }

    @Test void sameIdReplacementAndNativeRenameUseTheCurrentBodyInsteadOfACachedEngineReference() {
        var old = new SystemState("same"); old.angle = 11; var rig = new Rig(old);
        assertEquals(11, entry(rig.tick().get(0)).angle());
        var replacement = new SystemState("same"); replacement.angle = 77;
        rig.world.systems.set(0, replacement.system);
        var message = rig.tick().get(0);
        assertEquals("same", location(message)); assertEquals(77, entry(message).angle());
        replacement.id = "renamed"; replacement.angle = 88;
        message = rig.tick().get(0);
        assertEquals("renamed", location(message)); assertEquals(88, entry(message).angle());
        assertEquals("fringe-renamed", entry(message).entityId());
    }

    @Test void reorderingAddingAndShrinkingTheEngineDirectoryKeepTheOriginalCursorRules() {
        var a = new SystemState("a"); var b = new SystemState("b"); var c = new SystemState("c");
        var d = new SystemState("dynamic-nex"); var e = new SystemState("extra"); var rig = new Rig(a, b, c);
        assertEquals("a", location(rig.tick().get(0)));
        assertEquals("b", location(rig.tick().get(0)));
        assertEquals("c", location(rig.tick().get(0)));
        Collections.reverse(rig.world.systems);
        assertEquals("c", location(rig.tick().get(0)), "slot zero now contains c");
        rig.world.systems.set(1, d.system);
        assertEquals("dynamic-nex", location(rig.tick().get(0)), "same-size replacement is visible immediately");
        rig.world.systems.add(e.system);
        assertEquals("a", location(rig.tick().get(0)));
        rig.world.systems.clear(); rig.world.systems.add(e.system);
        assertEquals("extra", location(rig.tick().get(0)), "an out-of-range cursor normalizes to zero after shrinking");
    }

    @Test void nullAndEmptyDirectoriesClearAddressesButDoNotResetTheExistingCursor() {
        var a = new SystemState("a"); var b = new SystemState("b"); var c = new SystemState("c");
        var rig = new Rig(a, b, c);
        assertEquals("a", location(rig.tick().get(0))); // cursor 1
        rig.world.nullDirectory = true; assertTrue(rig.tick().isEmpty());
        rig.world.nullDirectory = false;
        assertEquals("b", location(rig.tick().get(0))); // cursor 2, not reset by null
        rig.world.systems.clear(); assertTrue(rig.tick().isEmpty());
        rig.world.systems.addAll(List.of(a.system, b.system, c.system));
        assertEquals("c", location(rig.tick().get(0))); // cursor 2, not reset by empty
        int before = a.idReads;
        assertEquals("a", location(rig.tick().get(0)));
        assertEquals(3 + (CoopDebug.diagnosticsEnabled() ? 1 : 0), a.idReads - before,
                "restoration must resolve a's address again, after the cleared directory");
    }

    @Test void saveDataReplacementAndSaveCallbacksPreserveLiveAnglesAndRearmOnlyWhenNeeded() {
        var a = new SystemState("a"); var rig = new Rig(a); rig.tick();
        int before = a.idReads;
        rig.replicator.beforeMarketRestockSave(); rig.world.saved.put("saved", true);
        rig.replicator.afterMarketRestockSave(); a.angle = 19;
        assertEquals(19, entry(rig.tick().get(0)).angle());
        assertEquals(1 + (CoopDebug.diagnosticsEnabled() ? 1 : 0), a.idReads - before);
        rig.world.saved = new HashMap<>(); before = a.idReads; a.angle = 29;
        assertEquals(29, entry(rig.tick().get(0)).angle());
        assertEquals(3 + (CoopDebug.diagnosticsEnabled() ? 1 : 0), a.idReads - before);
    }

    @Test void disposeAndRegisterPermitReuseAndChangingSectorsCannotRetainOldBodies() {
        var a = new SystemState("a"); var b = new SystemState("b"); var rig = new Rig(a, b);
        rig.replicator.registerOn(rig.world.sector);
        assertEquals("a", location(rig.tick().get(0)));
        rig.replicator.dispose(null); rig.replicator.dispose(null);
        rig.replicator.registerOn(rig.world.sector);
        assertEquals("a", location(rig.tick().get(0)), "the same replicator is reusable after teardown");
        var nextSector = new SectorState(); var replacement = new SystemState("b"); replacement.angle = 99;
        nextSector.systems.addAll(List.of(a.system, replacement.system)); Global.setSector(nextSector.sector);
        var messages = rig.tick();
        assertEquals("b", location(messages.get(0))); assertEquals(99, entry(messages.get(0)).angle());
    }

    @Test void transientRuntimeCacheIsLazilyRecreatedWithoutRestartingTheSweep() throws Exception {
        var a = new SystemState("a"); var b = new SystemState("b"); var rig = new Rig(a, b);
        assertEquals("a", location(rig.tick().get(0)));
        var cache = CoopCampaignReplicator.class.getDeclaredField("orbitSystemDirectory");
        assertTrue(Modifier.isTransient(cache.getModifiers()), "runtime engine/index references must not enter a save");
        cache.setAccessible(true); cache.set(rig.replicator, null);
        assertEquals("b", location(rig.tick().get(0)), "a lazily restored runtime preserves the saved cursor state");
    }

    @Test void anUnavailableOptionalTagAccessorDoesNotBlockNativeNamespaceSnapshots() {
        var a = new SystemState("a"); a.tagUnavailable = true; var rig = new Rig(a);
        assertEquals("a", location(rig.tick().get(0)));
        assertEquals("a", location(rig.tick().get(0)));
        assertEquals(0, a.tagReads);
    }

    @Test void resolverFailureCannotSendACachedAddressAndTheNextTickCanRecover() {
        var a = new SystemState("a"); var rig = new Rig(a);
        assertEquals("a", location(rig.tick().get(0)));
        a.idUnavailable = true;
        assertTrue(rig.tick().isEmpty(), "the previously cached address must not bypass a failed resolver");
        a.idUnavailable = false; a.angle = 46;
        var recovered = rig.tick(); assertEquals(1, recovered.size());
        assertEquals("a", location(recovered.get(0))); assertEquals(46, entry(recovered.get(0)).angle());
    }

    @TestFactory List<DynamicTest> threeAndFourRegisteredPlayersKeepAllActiveLocationsWithoutDuplicateSweepSnapshots() {
        var tests = new ArrayList<DynamicTest>();
        for (int count : List.of(3, 4)) tests.add(DynamicTest.dynamicTest(count + " registered players and orbit locations", () -> {
            CoopGuestMirrorHandle.clear();
            var systems = new ArrayList<SystemState>();
            for (int i = 0; i < count; i++) systems.add(new SystemState("system-" + i));
            var rig = new Rig(count - 1, systems.toArray(SystemState[]::new));
            rig.world.host = fleet(systems.get(0).system);
            for (int i = 1; i < count; i++) {
                String playerId = i == 1 ? rig.session.remotePlayerId() : "orbit-peer-" + i;
                if (i > 1) rig.session.hostAcceptGuest(new CoopPlayerInfo(playerId, playerId), count - 1);
                rig.session.hostAcceptHandshakeForPeer(playerId);
                rig.session.recordHostSeedLockOfferForPeer(playerId, TestSessions.SEED, "seed-a", "fingerprint-a");
                assertTrue(rig.session.confirmPeerSeedLock(playerId));
                rig.service.connectedPeerIds.add(playerId);
                CoopGuestMirrorHandle.publish(playerId, fleet(systems.get(i).system));
            }
            assertEquals(count, 1 + rig.session.peerRegistry().size(), "host plus actual registered remote peers");
            assertEquals(count - 1, rig.service.peerCapacity());
            var peers = rig.session.peerRegistry().snapshot();
            assertTrue(peers.stream().allMatch(peer -> peer.handshakeValidated() && peer.seedLocked()
                    && rig.session.sessionId().equals(peer.sessionId())));
            assertEquals(new HashSet<>(peers.stream().map(peer -> peer.playerId()).toList()),
                    CoopGuestMirrorHandle.allCurrent().keySet(), "mirrors use the accepted peers' exact namespaces");
            var expected = systems.stream().map(s -> s.id).toList();
            for (int tick = 0; tick < 2; tick++)
                assertEquals(expected, rig.tick().stream().map(CoopCampaignOrbitDirectory308Test::location).toList());
            CoopGuestMirrorHandle.clear();
        }));
        return tests;
    }

    private static CampaignFleetAPI fleet(StarSystemAPI location) {
        return api(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getContainingLocation" -> location; case "isAlive" -> true; default -> null;
        });
    }
    private static String location(CoopMessages.Message message) {
        assertEquals(CoopMessages.Type.ORBIT_SNAPSHOT, message.type());
        return CoopMessages.requiredPayloadString(message, "locationId");
    }
    private static CoopOrbitSync.OrbitEntry entry(CoopMessages.Message message) {
        var entries = CoopOrbitSync.decode(CoopMessages.requiredPayloadString(message, "orbits"));
        assertEquals(1, entries.size()); return entries.get(0);
    }
    private static final class Rig {
        final SectorState world = new SectorState();
        final RecordingNetService service;
        final CoopSessionState session = TestSessions.activeHostSession();
        final long[] time = {0};
        final CoopCampaignReplicator replicator;
        Rig(SystemState... systems) { this(1, systems); }
        Rig(int maximumGuests, SystemState... systems) {
            service = new RecordingNetService(CoopConnectionRole.HOST, maximumGuests);
            replicator = new CoopCampaignReplicator(service, session, () -> time[0]);
            CoopGuestMirrorHandle.clear(); CoopWorldIdentityRegistry.invalidate();
            for (var system : systems) world.systems.add(system.system);
            Global.setSector(world.sector);
        }
        List<CoopMessages.Message> tick() {
            int before = service.sent.size(); time[0] += 1000; replicator.tickOrbitSync();
            return List.copyOf(service.sent.subList(before, service.sent.size()));
        }
    }
}
