package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import coop.combat.CoopBattleBridge;
import coop.combat.CoopBattleIdentity;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static coop.testing.TestSessions.SEED;
import static coop.testing.TestSessions.activeHostSession;
import static org.junit.jupiter.api.Assertions.*;

class CoopSplitSystemPatrolTest {
    private static final String A = "guest-player", B = "second-guest";
    private SectorAPI oldSector;
    private SettingsAPI oldSettings;

    @BeforeEach void install() {
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
        CoopGuestMirrorHandle.clear();
    }

    @AfterEach void restore() {
        CoopGuestMirrorHandle.clear();
        Global.setSettings(oldSettings);
        Global.setSector(oldSector);
    }

    @ParameterizedTest @ValueSource(strings = {A, B})
    void twoSeparatePatrolsCanEngageAndReturnBeforeTheirFleetsRegroup(String first) throws Exception {
        String second = first.equals(A) ? B : A;
        var world = new World();
        var leader = world.guests.get(first);
        var follower = world.guests.get(second);
        var firstPatrol = world.patrol("original-patrol-" + first, leader.place, 20);
        var otherPatrol = world.patrol("original-patrol-" + second, follower.place, 1_200);
        var alternate = world.patrol("another-in-" + first, leader.place, 1_200);
        assertNotSame(world.meeting.location, leader.place.location);
        assertNotSame(leader.place.location, follower.place.location);
        var session = activeHostSession();
        session.hostAcceptGuest(new CoopPlayerInfo(B, "Second"), 2);
        session.hostAcceptHandshakeForPeer(B);
        session.recordHostSeedLockOfferForPeer(B, SEED, "seed-a", "fingerprint-a");
        assertTrue(session.confirmPeerSeedLock(B));
        session.releaseLobby();
        var transport = new RecordingNetService(CoopConnectionRole.HOST, 2);
        transport.connectedPeerIds.addAll(List.of(A, B));
        Global.setSector(world.sector);
        try (var pump = new CoopNetPump(transport, session, () -> world.wall)) {
            var bridge = bridge(pump);
            invoke(pump, "syncHostSharedPause");
            invoke(pump, "tickNpcThreatWatcher");
            assertEquals(List.of(firstPatrol.id), targets(transport, first));
            assertTrue(targets(transport, second).isEmpty());
            assertTrue(world.paused);
            String firstBattle = begin(session, bridge, leader, firstPatrol.id, world.wall);
            invoke(pump, "syncHostSharedPause");
            assertFalse(world.paused);
            assertTrue(bridge.isRemotePlayerInCombat(first));
            assertFalse(bridge.isRemotePlayerInCombat(second));

            otherPatrol.position.x = 20;
            alternate.position.x = 25;
            world.wall += 17_000;
            invoke(pump, "tickNpcThreatWatcher");
            assertEquals(List.of(otherPatrol.id), targets(transport, second),
                    "the other system's NPC only engages the local guest while the first remains in battle");
            assertEquals(List.of(firstPatrol.id), targets(transport, first), "the fighter receives no second encounter");
            assertTrue(world.paused);
            String secondBattle = begin(session, bridge, follower, otherPatrol.id, world.wall);
            invoke(pump, "syncHostSharedPause");
            assertFalse(world.paused);
            assertTrue(bridge.isRemotePlayerInCombat(first));
            assertTrue(bridge.isRemotePlayerInCombat(second));

            end(session, bridge, leader, firstBattle, world.wall);
            assertFalse(bridge.isRemotePlayerInCombat(first));
            assertTrue(bridge.isRemotePlayerInCombat(second));
            leader.move(world.meeting);
            world.wall += 300;
            invoke(pump, "tickNpcThreatWatcher");
            assertEquals(List.of(firstPatrol.id), targets(transport, first), "a departed star system cannot recontact the guest");

            end(session, bridge, follower, secondBattle, world.wall);
            follower.move(world.meeting);
            assertFalse(bridge.isAnyCoopBattleActive());
            assertSame(world.host.fleet.getContainingLocation(), leader.fleet.getContainingLocation());
            assertSame(leader.fleet.getContainingLocation(), follower.fleet.getContainingLocation());
            world.wall += 16_000;
            var reunion = world.patrol("patrol-after-regroup", world.meeting, 20);
            invoke(pump, "syncHostSharedPause");
            invoke(pump, "tickNpcThreatWatcher");
            assertEquals(1, transport.sent.stream().filter(m -> m.type() == CoopMessages.Type.ENGAGE_GUEST)
                    .filter(m -> CoopMessages.requiredPayloadString(m, "coopFleetId").equals(reunion.id)).count(),
                    "one patrol at the meeting location only starts one handoff");
            assertTrue(world.paused);
        }
    }

    private static List<String> targets(RecordingNetService transport, String guest) {
        return transport.strictRoutes.getOrDefault(guest, List.of()).stream()
                .filter(message -> message.type() == CoopMessages.Type.ENGAGE_GUEST)
                .map(message -> CoopMessages.requiredPayloadString(message, "coopFleetId")).toList();
    }

    private static String begin(CoopSessionState session, CoopBattleBridge bridge, Fleet actor, String npc, long now) {
        var id = CoopBattleIdentity.createId(session.sessionId(), actor.id, 1);
        bridge.handle(CoopMessages.battleBegin(session.sessionId(), now, now, id, actor.id, actor.place.id,
                npc, npc, CoopMessages.BattleKind.PLAYER).withSenderId(actor.id));
        return id;
    }

    private static void end(CoopSessionState session, CoopBattleBridge bridge, Fleet actor, String battle, long now) {
        bridge.handle(CoopMessages.battleEnd(session.sessionId(), now + 1, now, battle, actor.id, "RETREATED").withSenderId(actor.id));
    }

    private static void invoke(CoopNetPump pump, String name) throws Exception {
        var method = CoopNetPump.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(pump);
    }

    private static CoopBattleBridge bridge(CoopNetPump pump) throws Exception {
        var field = CoopNetPump.class.getDeclaredField("battleBridge");
        field.setAccessible(true);
        return (CoopBattleBridge) field.get(pump);
    }

    private static final class World {
        final Place meeting = new Place("Corvus"), east = new Place("Magec"), west = new Place("Duzahk");
        final Fleet host = new Fleet("host-player", meeting, 0, false, false);
        final Map<String, Fleet> guests = Map.of(A, new Fleet(A, east, 0, true, false), B, new Fleet(B, west, 0, true, false));
        final Map<String, Object> save = new HashMap<>();
        final Map<String, Fleet> patrols = new HashMap<>();
        long wall = 1_000;
        boolean paused;
        final SectorAPI sector;

        World() {
            guests.forEach((id, fleet) -> CoopGuestMirrorHandle.publish(id, fleet.fleet));
            var clock = proxy(CampaignClockAPI.class, (name, args) -> name.equals("getTimestamp") ? wall : null);
            var listeners = ApiProxies.listenerManager(new ArrayList<>());
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> host.fleet;
                case "getCurrentLocation" -> meeting.location;
                case "getAllLocations" -> List.of(meeting.location, east.location, west.location);
                case "getClock" -> clock;
                case "getListenerManager" -> listeners;
                case "getPersistentData" -> save;
                case "isPaused" -> paused;
                case "setPaused" -> { paused = (Boolean) args[0]; yield null; }
                case "getEntityById" -> patrols.containsKey(args[0]) ? patrols.get(args[0]).fleet : null;
                default -> null;
            });
        }

        Fleet patrol(String id, Place place, float x) {
            var patrol = new Fleet(id, place, x, false, true);
            patrols.put(id, patrol);
            return patrol;
        }
    }

    private static final class Place {
        final String id;
        final List<CampaignFleetAPI> fleets = new ArrayList<>();
        final LocationAPI location;
        Place(String id) {
            this.id = id;
            location = proxy(LocationAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getFleets" -> List.copyOf(fleets);
                default -> null;
            });
        }
    }

    private static final class Fleet {
        final String id;
        final CampaignFleetAPI fleet;
        final Vector2f position;
        Place place;

        Fleet(String id, Place place, float x, boolean mirror, boolean hostile) {
            this.id = id;
            this.place = place;
            position = new Vector2f(x, 0);
            var memory = ApiProxies.memory(new HashMap<>());
            if (mirror) memory.set(CoopMirrorTags.PLAYER_MIRROR_TAG, true);
            var faction = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? "pirates" : null);
            var ai = proxy(CampaignFleetAIAPI.class, (name, args) -> switch (name) {
                case "isHostileTo" -> hostile;
                case "pickEncounterOption" -> CampaignFleetAIAPI.EncounterOption.ENGAGE;
                default -> null;
            });
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getContainingLocation" -> this.place.location;
                case "getLocation" -> position;
                case "getVelocity" -> new Vector2f();
                case "isAlive", "isTransponderOn" -> true;
                case "getFleetPoints" -> 40;
                case "getRadius" -> 35f;
                case "getVisibilityLevelTo" -> SectorEntityToken.VisibilityLevel.COMPOSITION_AND_FACTION_DETAILS;
                case "getFaction" -> faction;
                case "getAI" -> ai;
                case "getMemoryWithoutUpdate" -> memory;
                default -> null;
            });
            place.fleets.add(fleet);
        }

        void move(Place destination) {
            place.fleets.remove(fleet);
            place = destination;
            place.fleets.add(fleet);
        }
    }
}
