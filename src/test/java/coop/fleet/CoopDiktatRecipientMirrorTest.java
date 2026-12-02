package coop.fleet;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class CoopDiktatRecipientMirrorTest {
    private static final String PATROL = "stock-lions-guard";
    private static final String MEMBER = "unique-ziggurat";

    @Test void projectedCombatRosterSurvivesOmissionMovementAndLateReleaseUntilItsOwnRoundCloses() throws Exception {
        var fixture = new Fixture();
        var mirror = new RecordingMirror();
        var registry = new CoopFleetMirrorRegistry(() -> mirror);
        var previous = Global.getSector();
        Global.setSector(fixture.sector);
        try {
            var snapshot = snapshot("host-escort");
            var full = CoopNpcFleetSetSnapshot.create(List.of(snapshot));
            var empty = CoopNpcFleetSetSnapshot.create(List.of());
            registry.applySet(full,1);
            fixture.track(mirror,snapshot.members());
            assertFalse(registry.reserveCombatPatrol(PATROL,fixture.makeFleet(),"enc","first",1));
            assertTrue(registry.reserveCombatPatrol(PATROL,fixture.patrol,"enc","first",1));
            registry.applySet(empty,2);
            registry.upsertForBattle(full,3);
            registry.applyMotion(List.of(new CoopNpcFleetMotion(PATROL,"system",7,0,0,0,CoopSensorSync.Profile.UNKNOWN)),4);
            registry.advanceMotion(4);
            assertEquals(1,mirror.snapshots);
            assertEquals(0,mirror.motionApplies + mirror.motionAdvances);
            assertSame(fixture.patrol,registry.trackedNpcFleet(PATROL));
            assertFalse(registry.reserveCombatPatrol(PATROL,fixture.patrol,"different","second",2));
            fixture.battle = proxy(com.fs.starfarer.api.campaign.BattleAPI.class, (name, args) -> null);
            assertFalse(registry.reserveCombatPatrol(PATROL,fixture.patrol,"enc","second",2));
            assertFalse(registry.reserveCombatPatrol(PATROL,fixture.patrol,"enc","second",2,"unrelated"));
            assertFalse(registry.reserveCombatPatrol(PATROL,fixture.patrol,"other","second",2,"first"));
            assertFalse(registry.reserveCombatPatrol(PATROL,fixture.patrol,"enc","second",3,"first"));
            assertTrue(registry.reserveCombatPatrol(PATROL,fixture.patrol,"enc","second",2,"first"));
            fixture.battle = null;
            registry.releaseCombatPatrol("first");
            registry.applySet(empty,5);
            assertSame(fixture.patrol,registry.trackedNpcFleet(PATROL));
            registry.releaseCombatPatrol("second");
            registry.applySet(full,6);
            assertEquals(2,mirror.snapshots);
            registry.applySet(empty,7);
            assertFalse(registry.containsFleetId(PATROL));
        } finally { Global.setSector(previous); }
    }

    @Test
    void onlyCompleteExactTrackedPatrolCanBeRetainedAndOrdinaryTrafficCannotTouchIt() throws Exception {
        var fixture = new Fixture();
        var mirror = new RecordingMirror();
        var registry = new CoopFleetMirrorRegistry(() -> mirror);
        var previous = Global.getSector();
        Global.setSector(fixture.sector);
        try {
            var snapshot = snapshot("host-escort");
            var set = CoopNpcFleetSetSnapshot.create(List.of(snapshot));
            registry.applySet(set, 1);
            assertEquals(1, mirror.snapshots);
            fixture.track(mirror, snapshot.members());
            assertSame(fixture.patrol, registry.trackedNpcFleet(PATROL));
            assertFalse(registry.retainDiktatRecipient(PATROL, fixture.makeFleet()));
            fixture.members.clear();
            assertFalse(registry.retainDiktatRecipient(PATROL, fixture.patrol));
            fixture.members.add(fixture.escort);

            assertTrue(registry.retainDiktatRecipient(PATROL, fixture.patrol));
            assertSame(fixture.patrol, registry.diktatRecipient(PATROL));
            assertEquals("host-escort", registry.hostMemberId(PATROL, fixture.patrol, "local-escort"));
            assertEquals(PATROL, fixture.patrol.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG));
            assertFalse(registry.containsFleetId(PATROL));

            registry.applySet(CoopNpcFleetSetSnapshot.create(List.of()), 2);
            registry.applySet(CoopNpcFleetSetSnapshot.create(List.of(snapshot("replacement-escort"))), 3);
            registry.upsertForBattle(set, 4);
            registry.applyMotion(List.of(new CoopNpcFleetMotion(PATROL, "system", 1f, 0f, 0f, 0f, CoopSensorSync.Profile.UNKNOWN)), 5);
            registry.advanceMotion(5);
            registry.assertEngagementShields(fixture.patrol);
            assertEquals(1, mirror.snapshots);
            assertEquals(0, mirror.motionApplies + mirror.motionAdvances + mirror.shields);
            registry.disposeAll();
            assertEquals(0, mirror.disposals);
            assertNull(registry.diktatRecipient(PATROL));
        } finally {
            Global.setSector(previous);
        }
    }

    @Test
    void loadedOriginalSuppressesDuplicatesAndRepairsOnlyTheExactInterruptedAttachment() throws Exception {
        var fixture = new Fixture();
        var mirror = new RecordingMirror();
        var registry = new CoopFleetMirrorRegistry(() -> mirror);
        var previous = Global.getSector();
        Global.setSector(fixture.sector);
        try {
            var snapshot = snapshot("host-escort");
            var set = CoopNpcFleetSetSnapshot.create(List.of(snapshot));
            registry.applySet(set, 1);
            fixture.track(mirror, snapshot.members());
            assertTrue(registry.retainDiktatRecipient(PATROL, fixture.patrol));
            fixture.members.add(fixture.original);
            registry.disposeAll();

            var reconnected = new CoopFleetMirrorRegistry(() -> fail("must not build another copy of the native recipient"));
            reconnected.applySet(set, 2);
            assertNull(reconnected.diktatRecipient(PATROL));
            assertFalse(reconnected.rebindDiktatRecipient(PATROL, fixture.makeFleet(), fixture.original));
            assertFalse(reconnected.rebindDiktatRecipient(PATROL, fixture.patrol));
            assertFalse(reconnected.rebindDiktatRecipient(PATROL, fixture.patrol, fixture.member(MEMBER, "ziggurat")));
            assertTrue(reconnected.rebindDiktatRecipient(PATROL, fixture.patrol, fixture.original));
            assertSame(fixture.patrol, reconnected.diktatRecipient(PATROL));
            assertEquals(MEMBER, reconnected.hostMemberId(PATROL, fixture.patrol, MEMBER));
            assertEquals("host-escort", reconnected.hostMemberId(PATROL, fixture.patrol, "local-escort"));
            assertTrue(reconnected.recordDiktatRecipientMember(PATROL, fixture.patrol, fixture.original, MEMBER));

            assertFalse(reconnected.finishDiktatRecipient(PATROL, fixture.patrol));
            fixture.alive = false;
            assertTrue(reconnected.finishDiktatRecipient(PATROL, fixture.patrol));
            reconnected.applySet(set, 3);
            assertNull(reconnected.diktatRecipient(PATROL));
        } finally {
            Global.setSector(previous);
        }
    }

    @Test
    void loadSweepKeepsOnlyTheActualCustodyRecipientUntilItsCampaignRebinds() throws Exception {
        var fixture = new Fixture();
        var mirror = new RecordingMirror();
        var registry = new CoopFleetMirrorRegistry(() -> mirror);
        var previous = Global.getSector();
        Global.setSector(fixture.sector);
        try {
            var snapshot = snapshot("host-escort");
            registry.applySet(CoopNpcFleetSetSnapshot.create(List.of(snapshot)), 1);
            fixture.track(mirror, snapshot.members());
            assertTrue(registry.retainDiktatRecipient(PATROL, fixture.patrol));
            registry.disposeAll();
            var duplicate = fixture.makeFleet();
            var marker = "$coopDiktatNativeRecipient";
            duplicate.getMemoryWithoutUpdate().set(marker, fixture.patrol.getMemoryWithoutUpdate().get(marker));
            var fleets = new ArrayList<>(List.of(fixture.patrol, duplicate));
            var location = proxy(LocationAPI.class, (name, args) -> switch (name) {
                case "getFleets" -> List.copyOf(fleets);
                case "removeEntity" -> fleets.remove(args[0]);
                default -> null;
            });
            var loaded = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> fixture.save;
                case "getAllLocations" -> List.of(location);
                default -> null;
            });
            Global.setSector(loaded);
            assertEquals(1, CoopMirrorOrphanSweeper.sweep(loaded));
            assertEquals(List.of(fixture.patrol), fleets);
            assertNull(registry.diktatRecipient(PATROL));
            assertTrue(registry.rebindDiktatRecipient(PATROL, fixture.patrol));
            assertSame(fixture.patrol, registry.diktatRecipient(PATROL));
            fixture.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "different-campaign");
            assertEquals(1, CoopMirrorOrphanSweeper.sweep(loaded));
            assertTrue(fleets.isEmpty());
        } finally {
            Global.setSector(previous);
        }
    }

    private static CoopNpcFleetSnapshot snapshot(String hostEscort) {
        return CoopNpcFleetSnapshot.create(PATROL, Factions.DIKTAT, "Lion's Guard", "system", 0f, 0f, 0f, 0f, true,
                CoopSensorSync.Profile.UNKNOWN, "", List.of(new CoopFleetSnapshot.Member(hostEscort, "kite", "kite_Hull", "Escort", "", .7f, 1f)));
    }

    private static final class RecordingMirror extends CoopFleetMirror {
        int snapshots, motionApplies, motionAdvances, shields, disposals;
        @Override public void applySnapshot(CoopNpcFleetSnapshot snapshot, double sample) { snapshots++; }
        @Override public void applyMotion(CoopNpcFleetMotion motion, double sample) { motionApplies++; }
        @Override public void advanceMotion(double cursor, double elapsed) { motionAdvances++; }
        @Override public void assertEngagementShield(Object target, long time) { shields++; }
        @Override public void dispose() { disposals++; }
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>(Map.of(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "owner-campaign"));
        final List<FleetMemberAPI> members = new ArrayList<>();
        boolean alive = true;
        com.fs.starfarer.api.campaign.BattleAPI battle;
        final LocationAPI location = proxy(LocationAPI.class, (name, args) -> null);
        final FactionAPI faction = proxy(FactionAPI.class, (name, args) -> "getId".equals(name) ? Factions.DIKTAT : null);
        final FleetDataAPI data = proxy(FleetDataAPI.class, (name, args) -> "getMembersListCopy".equals(name) ? List.copyOf(members) : null);
        final FleetMemberAPI escort = member("local-escort", "kite");
        final FleetMemberAPI original = member(MEMBER, "ziggurat");
        final CampaignFleetAPI patrol = makeFleet();
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> "getPersistentData".equals(name) ? save : null);

        Fixture() { members.add(escort); }

        CampaignFleetAPI makeFleet() {
            var memory = ApiProxies.memory(new HashMap<>(Map.of(CoopMirrorTags.NPC_MIRROR_TAG, PATROL)));
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getMemoryWithoutUpdate" -> memory;
                case "getFaction" -> faction;
                case "getFleetData" -> data;
                case "getContainingLocation" -> location;
                case "isAlive" -> alive;
                case "getBattle" -> battle;
                default -> null;
            });
        }

        FleetMemberAPI member(String id, String hull) {
            var spec = proxy(ShipHullSpecAPI.class, (name, args) -> "getBaseHullId".equals(name) ? hull : null);
            return proxy(FleetMemberAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getFleetData" -> data;
                case "getHullSpec" -> spec;
                default -> null;
            });
        }

        void track(CoopFleetMirror mirror, List<CoopFleetSnapshot.Member> expected) throws Exception {
            setField(mirror, "mirrorFleet", patrol);
            setField(mirror, "coopFleetId", PATROL);
            setField(mirror, "lastFleetHash", "complete");
            setField(mirror, "builtMemberCount", 1);
            setField(mirror, "expectedCombatMembers", expected);
            var field = CoopFleetMirror.class.getDeclaredField("senderIdsByEngineId");
            field.setAccessible(true);
            @SuppressWarnings("unchecked") var identities = (Map<String, String>) field.get(mirror);
            identities.put(escort.getId(), expected.get(0).fleetMemberId());
        }
    }

    private static void setField(CoopFleetMirror target, String name, Object value) throws Exception {
        var field = CoopFleetMirror.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            if (method.getName().equals("equals")) return self == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(self);
            var result = handler.apply(method.getName(), args);
            return result == null ? ProxyDefaults.defaultValue(method.getReturnType()) : result;
        }));
    }
}
