package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.MessageDisplayAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.characters.AbilityPlugin;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.impl.campaign.abilities.GoDarkAbility;
import com.fs.starfarer.api.impl.campaign.abilities.SensorBurstAbility;
import com.fs.starfarer.api.impl.campaign.abilities.TransponderAbility;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.loading.AbilitySpecAPI;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import coop.campaign.CoopAbilityArbiter;
import coop.combat.CoopCustomsDialogStaging;
import coop.fleet.CoopFleetSnapshot;
import coop.fleet.CoopFleetSnapshotFactory;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.fleet.CoopSensorSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static coop.testing.TestSessions.SEED;
import static coop.testing.TestSessions.activeHostSession;
import static org.junit.jupiter.api.Assertions.*;

class CoopGuestSensorCustomsTest {
    private static final String A = "guest-player", B = "second-guest";
    private SettingsAPI oldSettings;
    private SectorAPI oldSector;

    @BeforeEach void install() {
        oldSettings = Global.getSettings();
        oldSector = Global.getSector();
        CoopGuestMirrorHandle.clear();
        var specs = Map.of(
                Abilities.TRANSPONDER, spec(0f, 0f, .1f, 0f, Set.of("stealth-")),
                Abilities.GO_DARK, spec(.1f, 0f, 0f, 0f, Set.of("stealth+", "burn-")),
                Abilities.SENSOR_BURST, spec(.2f, .1f, .1f, 1f, Set.of("sensors+", "stealth-", "burn-")));
        Global.setSettings(proxy(SettingsAPI.class, (name, args) ->
                name.equals("getAbilitySpec") ? specs.get(args[0]) : null));
    }

    @AfterEach void restore() {
        CoopGuestMirrorHandle.clear();
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
    }

    @Test void nativeSensorModesAndSplitPatrolsFollowTheCorrectPlayer() throws Exception {
        var world = new World();
        var a = new Pilot(A, world.east);
        var b = new Pilot(B, world.west);
        var east = new Fleet("corvus-customs", world.east, 600, true);
        var west = new Fleet("magec-customs", world.west, 270, true);
        a.identify();
        b.identify();
        a.press(Abilities.GO_DARK);
        a.advance(1.2f);
        world.replicate(a, world.a);
        world.replicate(b, world.b);
        assertFalse(world.a.transponder);
        assertTrue(world.b.transponder);
        assertEquals(.5f, world.a.detected.getMult());
        assertEquals(1_000f, world.b.detected.getFlatBonus());
        assertEquals(VisibilityLevel.NONE, world.a.visibilityTo(east.api));
        assertEquals(VisibilityLevel.COMPOSITION_AND_FACTION_DETAILS, world.b.visibilityTo(west.api));
        assertEquals(VisibilityLevel.NONE, world.a.visibilityTo(west.api));

        try (var pump = world.pump()) {
            world.tick(pump);
            assertTrue(east.orders.isEmpty());
            assertTrue(west.orders.isEmpty());
            east.pos.x = 270;
            b.identify();
            b.advance(1.2f);
            world.replicate(b, world.b);
            world.tick(pump);
            assertEquals(List.of(world.a.api), east.intercepts());
            assertEquals(List.of(world.b.api), west.intercepts());

            a.identify();
            a.advance(.1f);
            world.replicate(a, world.a);
            world.tick(pump);
            assertTrue(east.orders.isEmpty());
            assertEquals(List.of(world.b.api), west.intercepts());
            west.pos.x = 60;
            world.tick(pump);
            world.tick(pump);
            assertEquals(List.of(), world.customs(A));
            assertEquals(List.of(west.id), world.customs(B));
            assertTrue(west.orders.isEmpty());
            assertTrue(CoopCustomsDialogStaging.staleRunningDarkStop(a.sector, CoopMessages.DialogKind.CUSTOMS));
            assertFalse(CoopCustomsDialogStaging.staleRunningDarkStop(b.sector, CoopMessages.DialogKind.CUSTOMS));

            var distant = new Fleet("distant-npc", world.west, 2_000, false);
            assertEquals(VisibilityLevel.NONE, distant.visibilityTo(world.b.api));
            b.press(Abilities.SENSOR_BURST);
            b.advance(2.1f);
            world.replicate(b, world.b);
            assertEquals(3_000f, world.b.sensor.getFlatBonus());
            assertEquals(5_000f, world.b.detected.getFlatBonus());
            assertEquals(0f, world.a.sensor.getFlatBonus());
            assertNotEquals(VisibilityLevel.NONE, distant.visibilityTo(world.b.api));
            b.advance(2.3f);
            world.replicate(b, world.b);
            assertEquals(0f, world.b.sensor.getFlatBonus());
            assertEquals(0f, world.b.detected.getFlatBonus());
            assertEquals(VisibilityLevel.NONE, distant.visibilityTo(world.b.api));
            assertTrue(b.abilities.get(Abilities.SENSOR_BURST).isOnCooldown());
        }
        assertTrue(CoopAbilityArbiter.isLocal(Abilities.TRANSPONDER));
        assertTrue(CoopAbilityArbiter.isLocal(Abilities.GO_DARK));
        assertTrue(CoopAbilityArbiter.isLocal(Abilities.SENSOR_BURST));
    }

    @Test void onePatrolKeepsItsTargetWhenAnotherDarkGuestArrives() throws Exception {
        var world = new World();
        var a = new Pilot(A, world.east);
        var b = new Pilot(B, world.west);
        var guard = new Fleet("shared-patrol", world.east, 270, true);
        world.replicate(a, world.a);
        world.replicate(b, world.b);
        try (var pump = world.pump()) {
            world.tick(pump);
            assertEquals(List.of(world.a.api), guard.intercepts());
            b.fleet.place = world.east;
            world.replicate(b, world.b);
            world.tick(pump);
            assertEquals(List.of(world.a.api), guard.intercepts(), "existing pursuit should keep its one target");
            guard.pos.x = 60;
            world.tick(pump);
            world.tick(pump);
            assertEquals(List.of(guard.id), world.customs(A));
            assertEquals(List.of(), world.customs(B), "the same patrol cannot run a second simultaneous inspection");
            assertTrue(guard.orders.isEmpty());
            world.paused = true;
            world.now += 61_000;
            world.tick(pump);
            world.paused = false;
            world.tick(pump);
            assertEquals(List.of(), world.customs(B), "the handoff reservation does not expire during a room pause");
            world.now += 61_000;
            world.tick(pump);
            assertEquals(List.of(guard.id), world.customs(A));
            assertEquals(List.of(guard.id), world.customs(B), "the patrol can stop the other guest once available");
        }
    }

    @Test void disconnectClearsTheOldInterceptWhileTheOtherGuestCanContinue() throws Exception {
        var world = new World();
        var a = new Pilot(A, world.east);
        var b = new Pilot(B, world.west);
        var guard = new Fleet("abandoned-intercept", world.east, 270, true);
        world.replicate(a, world.a);
        world.replicate(b, world.b);
        try (var pump = world.pump()) {
            world.tick(pump);
            assertEquals(List.of(world.a.api), guard.intercepts());
            assertTrue(world.session.peerRegistry().markReconnecting(A));
            world.transport.connectedPeerIds.remove(A);
            b.fleet.place = world.east;
            world.replicate(b, world.b);
            world.tick(pump);
            assertEquals(List.of(world.b.api), guard.intercepts());
            guard.pos.x = 50;
            world.tick(pump);
            assertEquals(List.of(guard.id), world.customs(B));
            assertTrue(world.customs(A).isEmpty());
            assertTrue(guard.orders.isEmpty());
        }
    }

    private static AbilitySpecAPI spec(float activate, float duration, float deactivate, float cooldown, Set<String> tags) {
        return proxy(AbilitySpecAPI.class, (name, args) -> switch (name) {
            case "getActivationDays" -> activate;
            case "getDurationDays" -> duration;
            case "getDeactivationDays" -> deactivate;
            case "getDeactivationCooldown" -> cooldown;
            case "getName" -> "Native ability";
            case "getTags" -> tags;
            case "isPositiveTag" -> ((String) args[0]).endsWith("+");
            case "isNegativeTag" -> ((String) args[0]).endsWith("-");
            case "hasTag" -> tags.contains(args[0]);
            case "hasOppositeTag" -> {
                String tag = (String) args[0];
                yield tags.contains(tag.substring(0, tag.length() - 1) + (tag.endsWith("+") ? "-" : "+"));
            }
            default -> null;
        });
    }

    private static final class World {
        final Place home = new Place("Galatia"), east = new Place("Corvus"), west = new Place("Magec");
        final Fleet host = new Fleet("host-player", home, 0, false);
        final Fleet a = new Fleet(A, east, 0, false), b = new Fleet(B, west, 0, false);
        final RecordingNetService transport = new RecordingNetService(CoopConnectionRole.HOST, 2);
        final CoopSessionState session = activeHostSession();
        final SectorAPI sector;
        long now = 1_000;
        boolean paused;

        World() {
            a.api.getMemoryWithoutUpdate().set(CoopMirrorTags.PLAYER_MIRROR_TAG, true);
            b.api.getMemoryWithoutUpdate().set(CoopMirrorTags.PLAYER_MIRROR_TAG, true);
            CoopGuestMirrorHandle.publish(A, a.api);
            CoopGuestMirrorHandle.publish(B, b.api);
            transport.connectedPeerIds.addAll(List.of(A, B));
            var data = new HashMap<>();
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> host.api;
                case "getCurrentLocation" -> home.api;
                case "getAllLocations" -> List.of(home.api, east.api, west.api);
                case "getPersistentData" -> data;
                case "isPaused" -> paused;
                case "getClock" -> clock(now);
                case "getEntityById" -> List.of(home, east, west).stream().flatMap(place -> place.fleets.stream())
                        .filter(fleet -> fleet.getId().equals(args[0])).findFirst().orElse(null);
                default -> null;
            });
        }

        CoopNetPump pump() {
            Global.setSector(sector);
            session.hostAcceptGuest(new CoopPlayerInfo(B, "Second"), 2);
            session.hostAcceptHandshakeForPeer(B);
            session.recordHostSeedLockOfferForPeer(B, SEED, "seed-a", "fingerprint-a");
            assertTrue(session.confirmPeerSeedLock(B));
            session.releaseLobby();
            return new CoopNetPump(transport, session, () -> now);
        }

        void tick(CoopNetPump pump) throws Exception {
            Global.setSector(sector);
            now += 300;
            var tick = CoopNetPump.class.getDeclaredMethod("tickNpcThreatWatcher");
            tick.setAccessible(true);
            tick.invoke(pump);
        }

        void replicate(Pilot pilot, Fleet mirror) {
            Global.setSector(pilot.sector);
            var source = CoopFleetSnapshotFactory.captureLocalPlayer(pilot.sector, pilot.fleet.id, pilot.fleet.id);
            var incoming = CoopFleetSnapshot.Tick.decode(CoopFleetSnapshot.Tick.of(source).encode());
            assertEquals(pilot.fleet.place.id, incoming.locationId());
            mirror.place.fleets.remove(mirror.api);
            mirror.place = pilot.fleet.place;
            mirror.place.fleets.add(mirror.api);
            mirror.pos.set(incoming.x(), incoming.y());
            mirror.api.setTransponderOn(incoming.transponderOn());
            CoopSensorSync.apply(mirror.api, incoming.sensors());
        }

        List<String> customs(String player) {
            return transport.strictRoutes.getOrDefault(player, List.of()).stream()
                    .filter(message -> message.type() == CoopMessages.Type.DIALOG_BEGIN)
                    .peek(message -> assertEquals("CUSTOMS", CoopMessages.requiredPayloadString(message, "kind")))
                    .map(message -> CoopMessages.requiredPayloadString(message, "coopFleetId"))
                    .toList();
        }
    }

    private static CampaignClockAPI clock(long now) {
        return proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
            case "getTimestamp" -> now;
            case "getElapsedDaysSince" -> (now - (Long) args[0]) / 10_000f;
            case "convertToDays" -> (Float) args[0] / 10f;
            default -> null;
        });
    }

    private static final class Place {
        final String id;
        final List<CampaignFleetAPI> fleets = new ArrayList<>();
        final LocationAPI api;
        Place(String id) {
            this.id = id;
            api = proxy(LocationAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getFleets" -> List.copyOf(fleets);
                default -> null;
            });
        }
    }

    private static final class Fleet {
        final String id;
        final StatBonus detected = new StatBonus(), sensor = new StatBonus(), strength = new StatBonus();
        final Vector2f pos;
        final List<FleetAssignmentDataAPI> orders = new ArrayList<>();
        final CampaignFleetAPI api;
        Place place;
        Map<String, AbilityPlugin> abilities = Map.of();
        float profile = 400f;
        boolean transponder;

        Fleet(String id, Place place, float x, boolean patrol) {
            this.id = id;
            this.place = place;
            pos = new Vector2f(x, 0);
            var mem = memory(new HashMap<>());
            if (patrol) mem.set(MemFlags.MEMORY_KEY_PATROL_FLEET, true);
            var faction = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? "hegemony" : null);
            var data = proxy(FleetDataAPI.class, (name, args) -> name.equals("getMembersListCopy") ? List.of() : null);
            var dynamic = proxy(DynamicStatsAPI.class, (name, args) -> name.equals("getValue") ? 1f : null);
            var stats = proxy(MutableFleetStatsAPI.class, (name, args) -> switch (name) {
                case "getDetectedRangeMod" -> detected;
                case "getSensorRangeMod" -> sensor;
                case "getSensorStrengthMod" -> strength;
                case "getDynamic" -> dynamic;
                default -> null;
            });
            var ai = proxy(CampaignFleetAIAPI.class, (name, args) -> switch (name) {
                case "getCurrentAssignment" -> orders.isEmpty() ? null : orders.get(0);
                case "getAssignmentsCopy" -> List.copyOf(orders);
                case "removeAssignment" -> { orders.remove(args[0]); yield null; }
                case "addAssignmentAtStart" -> {
                    orders.add(0, proxy(FleetAssignmentDataAPI.class, (method, unused) -> switch (method) {
                        case "getAssignment" -> args[0];
                        case "getTarget" -> args[1];
                        default -> null;
                    }));
                    yield null;
                }
                default -> null;
            });
            api = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName", "toString" -> id;
                case "getContainingLocation" -> this.place.api;
                case "getLocation" -> pos;
                case "getVelocity" -> new Vector2f();
                case "getRadius" -> 35f;
                case "isAlive" -> true;
                case "isPlayerFleet" -> !abilities.isEmpty();
                case "getFleetPoints" -> 40;
                case "getFaction" -> faction;
                case "getFactionId" -> "hegemony";
                case "getAI" -> ai;
                case "getStats" -> stats;
                case "getFleetData" -> data;
                case "getMemory", "getMemoryWithoutUpdate" -> mem;
                case "getDetectedRangeMod" -> detected;
                case "getSensorRangeMod" -> sensor;
                case "getSensorStrength" -> strength.computeEffective(300f);
                case "getSensorProfile" -> profile;
                case "setSensorProfile" -> { profile = (Float) args[0]; yield null; }
                case "isTransponderOn" -> transponder;
                case "setTransponderOn" -> { transponder = (Boolean) args[0]; yield null; }
                case "getVisibilityLevelTo" -> visibilityTo((CampaignFleetAPI) args[0]);
                case "isInCurrentLocation" -> !abilities.isEmpty();
                case "getVisibilityLevelToPlayerFleet" -> VisibilityLevel.COMPOSITION_AND_FACTION_DETAILS;
                case "getIndicatorColor" -> java.awt.Color.WHITE;
                case "getViews" -> List.of();
                case "getAbilities" -> abilities;
                case "getAbility" -> abilities.get(args[0]);
                default -> null;
            });
            if (patrol) place.fleets.add(api);
        }

        List<?> intercepts() {
            return orders.stream().filter(order -> order.getAssignment() == FleetAssignment.INTERCEPT)
                    .map(FleetAssignmentDataAPI::getTarget).toList();
        }

        // Engine-facing visibility fixture, using the RC8 sensor aggregates and identification bands.
        VisibilityLevel visibilityTo(CampaignFleetAPI observer) {
            if (place.api != observer.getContainingLocation()) return VisibilityLevel.NONE;
            var range = observer.getStats().getSensorRangeMod();
            float base = profile + observer.getSensorStrength();
            float distance = Vector2f.sub(pos, observer.getLocation(), null).length() - 35f - observer.getRadius();
            float max = (base * (1f + (detected.getPercentMod() + range.getPercentMod()) / 100f)
                    + detected.getFlatBonus() + range.getFlatBonus()) * detected.getMult() * range.getMult();
            if (distance > max) return VisibilityLevel.NONE;
            if (transponder || distance <= Math.max(.1f * max, 50f)) return VisibilityLevel.COMPOSITION_AND_FACTION_DETAILS;
            return distance <= .5f * max ? VisibilityLevel.COMPOSITION_DETAILS : VisibilityLevel.SENSOR_CONTACT;
        }
    }

    private static final class Pilot {
        final Fleet fleet;
        final SectorAPI sector;
        final TransponderAbility transponder = new TransponderAbility();
        final GoDarkAbility goDark = new GoDarkAbility();
        final SensorBurstAbility burst = new SensorBurstAbility();
        final Map<String, AbilityPlugin> abilities = Map.of(
                Abilities.TRANSPONDER, transponder, Abilities.GO_DARK, goDark, Abilities.SENSOR_BURST, burst);
        Pilot(String id, Place place) {
            fleet = new Fleet(id, place, 0, false);
            fleet.abilities = abilities;
            var ui = proxy(CampaignUIAPI.class, (name, args) ->
                    name.equals("getMessageDisplay") ? proxy(MessageDisplayAPI.class, (method, values) -> null) : null);
            var mem = memory(new HashMap<>());
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> fleet.api;
                case "getCurrentLocation" -> fleet.place.api;
                case "getClock" -> clock(0);
                case "getCampaignUI" -> ui;
                case "getMemoryWithoutUpdate" -> mem;
                default -> null;
            });
            Global.setSector(sector);
            abilities.forEach((abilityId, ability) -> ability.init(abilityId, fleet.api));
        }

        void press(String ability) {
            Global.setSector(sector);
            abilities.get(ability).pressButton();
        }

        void identify() {
            press(Abilities.TRANSPONDER);
            press(Abilities.TRANSPONDER);
            advance(.01f);
        }

        void advance(float amount) {
            Global.setSector(sector);
            transponder.advance(amount);
            goDark.advance(amount);
            burst.advance(amount);
        }
    }
}
