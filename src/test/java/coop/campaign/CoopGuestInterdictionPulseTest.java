package coop.campaign;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.NavigationModulePlugin;
import com.fs.starfarer.api.characters.AbilityPlugin;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.impl.campaign.abilities.InterdictionPulseAbility;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.loading.AbilitySpecAPI;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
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

class CoopGuestInterdictionPulseTest {
    private static final String A = "guest-player", B = "second-guest";
    private SettingsAPI oldSettings;
    private SectorAPI oldSector;

    @BeforeEach void install() {
        oldSettings = Global.getSettings();
        oldSector = Global.getSector();
        CoopGuestMirrorHandle.clear();
        var spec = proxy(AbilitySpecAPI.class, (name, args) -> switch (name) {
            case "getActivationDays" -> .3f;
            case "getDurationDays" -> .001f;
            case "getDeactivationCooldown" -> 1f;
            case "getTags" -> Set.of("burn-", "stealth-", "sensors+");
            case "isPositiveTag" -> ((String) args[0]).endsWith("+");
            case "isNegativeTag" -> ((String) args[0]).endsWith("-");
            default -> null;
        });
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getAbilitySpec" -> spec;
            case "getMaxSensorRange" -> 10_000;
            default -> null;
        }));
    }

    @AfterEach void restore() {
        CoopGuestMirrorHandle.clear();
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
    }

    @Test void isolatedAndConcurrentNativePulsesUseTheirOwnShipsRadiusAndCooldowns() {
        var corvus = new SystemFleets("Corvus");
        var magec = new SystemFleets("Magec");
        var playerFaction = faction("player");
        var pirateFaction = faction("pirates");
        var a = new Fleet(A, corvus, 0, playerFaction, false);
        var b = new Fleet(B, magec, 1_000, playerFaction, false);
        var east = new Fleet("east-patrol", corvus, 649f, pirateFaction, true);
        var west = new Fleet("west-patrol", magec, 1_649f, pirateFaction, true);
        var outside = new Fleet("west-outside-pulse", magec, 1_651f, pirateFaction, true);
        var friendly = new Fleet("own-faction-in-range", magec, 1_200f, playerFaction, true);
        var clock = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
            case "getSecondsPerDay" -> 10f;
            case "convertToDays" -> (Float) args[0] / 10f;
            default -> null;
        });
        var pings = new ArrayList<CampaignFleetAPI>();
        var rep = new ArrayList<String>();
        Global.setSector(proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getClock" -> clock;
            case "addPing" -> { pings.add((CampaignFleetAPI) args[0]); yield null; }
            case "adjustPlayerReputation" -> { rep.add((String) args[1]); yield null; }
            default -> null;
        }));
        CoopGuestMirrorHandle.publish(A, a.api);
        CoopGuestMirrorHandle.publish(B, b.api);
        var session = activeHostSession();
        session.hostAcceptGuest(new CoopPlayerInfo(B, "Second"), 2);
        session.hostAcceptHandshakeForPeer(B);
        session.recordHostSeedLockOfferForPeer(B, SEED, "seed-a", "fingerprint-a");
        assertTrue(session.confirmPeerSeedLock(B));
        session.releaseLobby();
        var authority = new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.HOST, 2), session);

        assertEquals(650f, InterdictionPulseAbility.getRange(b.api));
        assertTrue(authority.handle(intent(session.sessionId(), 1, B)));
        assertTrue(authority.handle(intent(session.sessionId(), 2, B)));
        assertNull(a.pulse);
        assertNotNull(b.pulse);
        assertEquals(List.of(b.api), pings);
        assertTrue(east.scripts.isEmpty());
        assertEquals(1, west.scripts.size(), "button repeats while charging do not schedule another pulse");
        west.react();
        assertEquals(2, west.avoid.size());
        assertSame(magec.api, west.avoid.get(0).location());
        assertEquals(b.position, west.avoid.get(0).center(), "native AI turns away from the acting fleet");
        assertTrue(east.avoid.isEmpty());
        b.pulse.advance(3.1f);
        assertEquals(.6f, west.burnCooldown, .00001f);
        assertEquals(1, west.burnStops);
        assertEquals(0, east.burnStops);
        assertEquals(0, outside.burnStops);
        assertEquals(0, friendly.burnStops);
        assertEquals(1f, b.pulse.getCooldownLeft());
        assertTrue(authority.handle(intent(session.sessionId(), 3, B)));
        assertEquals(1, west.scripts.size(), "the next activation is blocked during this guest's cooldown");

        b.pulse.advance(10.1f);
        assertTrue(b.pulse.isUsable());
        west.burnActive = true;
        west.burnCooldown = 0f;
        assertTrue(authority.handle(intent(session.sessionId(), 4, A)));
        assertTrue(authority.handle(intent(session.sessionId(), 5, B)));
        assertEquals(1, east.scripts.size());
        assertEquals(2, west.scripts.size());
        east.react();
        west.react();
        assertSame(corvus.api, east.avoid.get(0).location());
        assertEquals(a.position, east.avoid.get(0).center());
        a.pulse.advance(3.1f);
        assertEquals(1, east.burnStops);
        assertEquals(1, west.burnStops, "advancing A's pulse cannot hit any fleet in B's system");
        b.pulse.advance(3.1f);
        assertEquals(2, west.burnStops);
        assertEquals(.6f, east.burnCooldown, .00001f);
        assertEquals(.6f, west.burnCooldown, .00001f);
        assertEquals(0f, outside.burnCooldown);
        assertEquals(0f, friendly.burnCooldown);
        assertEquals(List.of(b.api, b.api, a.api, b.api, a.api, b.api), pings);
        assertTrue(rep.isEmpty(), "authority-side mirror pulse does not charge a second reputation hit");
    }

    private static CoopMessages.Message intent(String session, long seq, String player) {
        return CoopMessages.abilityActivate(session, seq, 1_000 + seq, Abilities.INTERDICTION_PULSE, player, "")
                .withSenderId(player);
    }

    private static FactionAPI faction(String id) {
        return proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? id : null);
    }

    private record Avoidance(LocationAPI location, Vector2f center) {}

    private static final class SystemFleets {
        final List<CampaignFleetAPI> fleets = new ArrayList<>();
        final LocationAPI api;
        SystemFleets(String id) {
            api = proxy(LocationAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getFleets" -> List.copyOf(fleets);
                default -> null;
            });
        }
    }

    private static final class Fleet {
        final CampaignFleetAPI api;
        final Vector2f position;
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final List<Avoidance> avoid = new ArrayList<>();
        final Map<String, AbilityPlugin> abilities = new HashMap<>();
        boolean burnActive = true;
        int burnStops;
        float burnCooldown;
        InterdictionPulseAbility pulse;

        Fleet(String id, SystemFleets system, float x, FactionAPI faction, boolean npc) {
            position = new Vector2f(x, 0);
            var mem = memory(new HashMap<>());
            var sensors = new StatBonus();
            var detected = new StatBonus();
            var stats = proxy(MutableFleetStatsAPI.class, (name, args) ->
                    name.equals("getDetectedRangeMod") ? detected : null);
            var nav = proxy(NavigationModulePlugin.class, (name, args) -> {
                if (name.equals("avoidLocation")) {
                    avoid.add(new Avoidance((LocationAPI) args[0], new Vector2f((Vector2f) args[1])));
                }
                return null;
            });
            var ai = proxy(ModularFleetAIAPI.class, (name, args) -> name.equals("getNavModule") ? nav : null);
            if (npc) {
                var burnSpec = proxy(AbilitySpecAPI.class, (name, args) ->
                        name.equals("hasTag") ? "burn+".equals(args[0]) : null);
                abilities.put(Abilities.SUSTAINED_BURN, proxy(AbilityPlugin.class, (name, args) -> switch (name) {
                    case "getId" -> Abilities.SUSTAINED_BURN;
                    case "getSpec" -> burnSpec;
                    case "isActiveOrInProgress" -> burnActive;
                    case "getProgressFraction" -> 1f;
                    case "getCooldownLeft" -> burnCooldown;
                    case "setCooldownLeft" -> { burnCooldown = (Float) args[0]; yield null; }
                    case "deactivate" -> { burnActive = false; burnStops++; yield null; }
                    default -> null;
                }));
            }
            api = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName", "toString" -> id;
                case "isAlive", "knowsWhoPlayerIs" -> true;
                case "getFaction" -> faction;
                case "getContainingLocation" -> system.api;
                case "getLocation" -> position;
                case "getTravelSpeed" -> 160f;
                case "getVelocity" -> new Vector2f(160, 0);
                case "getStats" -> stats;
                case "getAI" -> ai;
                case "getSensorRangeMod" -> sensors;
                case "getSensorStrength" -> 300f;
                case "getVisibilityLevelToPlayerFleet" -> VisibilityLevel.NONE;
                case "getVisibilityLevelTo" -> VisibilityLevel.COMPOSITION_AND_FACTION_DETAILS;
                case "getMemoryWithoutUpdate" -> mem;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "getAbilities" -> abilities;
                case "hasAbility" -> abilities.containsKey(args[0]);
                case "getAbility" -> abilities.get(args[0]);
                case "addAbility" -> { addPulse((String) args[0]); yield null; }
                default -> null;
            });
            system.fleets.add(api);
        }

        private void addPulse(String id) {
            assertEquals(Abilities.INTERDICTION_PULSE, id);
            pulse = new InterdictionPulseAbility();
            pulse.init(id, api);
            abilities.put(id, pulse);
        }

        void react() { scripts.forEach(script -> script.advance(.7f)); }
    }
}
