package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.TacticalModulePlugin;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin.DerelictShipData;
import com.fs.starfarer.api.impl.campaign.events.nearby.DistressCallPirateAmbushTrapAssignmentAI;
import com.fs.starfarer.api.impl.campaign.events.nearby.NearbyEventsEvent;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.TransmitterTrapSpecial.TransmitterTrapSpecialData;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.rules.Memory;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.net.*;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopDistressDecoysTest {
    private static final String VARIANT = "hound_Standard";
    private final SectorAPI oldSector = Global.getSector();
    private final SettingsAPI oldSettings = Global.getSettings();
    private final FactoryAPI oldFactory = Global.getFactory();
    private Random oldRandom;

    @BeforeEach void installApis() throws Exception {
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        var spec = new SalvageEntityGenDataSpec(new JSONObject().put("id", Entities.WRECK).put("stationRole", ""));
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getSpec" -> spec;
            case "getColor" -> Color.WHITE;
            case "getCommoditySpec" -> proxy(CommoditySpecAPI.class, (method, arguments) -> null);
            case "getVariant" -> VARIANT.equals(args[0]) ? proxy(ShipVariantAPI.class, (method, arguments) -> null) : null;
            default -> null;
        }));
        Global.setFactory(proxy(FactoryAPI.class, (name, args) -> name.equals("createCargo") ? cargo() : null));
        oldRandom = StarSystemGenerator.random;
        StarSystemGenerator.random = new Random(17);
    }

    @AfterEach void restore() {
        CoopGuestMirrorHandle.clearIfSame("A", CoopGuestMirrorHandle.current("A"));
        CoopGuestMirrorHandle.clearIfSame("B", CoopGuestMirrorHandle.current("B"));
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
        Global.setFactory(oldFactory);
        StarSystemGenerator.random = oldRandom;
    }

    @Test void actualDecoyIsMirroredOnceAndItsOriginalPiratesFollowOnlyTheRescuerAfterReconnect() {
        var host = new World("H", new HashMap<>());
        host.use();
        var source = new TrapEvent();
        source.spawn(host.system);
        var routes = RouteManager.getInstance().getRoutesForSource("dcd_" + source.getId());
        assertTrue(routes.size() >= 1 && routes.size() <= 3);
        for (var route : routes) {
            var nativeOrder = assertInstanceOf(NearbyEventsEvent.NESpawnData.class, route.getCustom());
            assertEquals(NearbyEventsEvent.DistressEventType.PIRATE_AMBUSH_TRAP, nativeOrder.type);
            assertSame(host.point, nativeOrder.jumpPoint);
        }
        var original = host.wrecks.get(0);
        String key = SharedWreckSalvage.key(host.sector, original);
        assertTrue(CoopDistressDecoys.isKey(key));
        assertEquals(60f, data(original).durationDays);
        assertTrue(CoopDistressDecoys.armed(original));

        var guests = new Party();
        var a = host.fleet("A", Factions.INDEPENDENT, 0);
        var b = host.fleet("B", Factions.PIRATES, 0);
        b.flags.set(CoopMirrorTags.PLAYER_MIRROR_TAG, "B");
        CoopGuestMirrorHandle.publish("A", a.body);
        CoopGuestMirrorHandle.publish("B", b.body);
        var pirate = host.fleet("P", Factions.PIRATES, 4000);
        new DistressCallPirateAmbushTrapAssignmentAI(pirate.body, host.system, host.point);
        assertEquals(FleetAssignment.ORBIT_AGGRESSIVE, pirate.assignment.getAssignment());
        var trader = host.fleet("trade", Factions.PIRATES, 0);
        trader.flags.set(MemFlags.MEMORY_KEY_TRADE_FLEET, true);
        var far = host.fleet("far", Factions.PIRATES, 20500);
        var extra = cargo();
        extra.addCommodity(Commodities.SUPPLIES, 7f);
        BaseSalvageSpecial.addExtraSalvage(original, extra);
        var before = CoopDistressDecoys.snapshot(a.body);
        var attempt = new SharedWreckSalvage.Attempt(key, UUID.randomUUID().toString(), "salPerform");
        assertFalse(SharedWreckSalvage.eligible(host.sector, a.body, attempt), "the transmitter is still armed");

        var localA = new World("localA", new HashMap<>());
        var localB = new World("localB", new HashMap<>());
        var guestWrites = new ArrayList<CoopMessages.Message>();
        var guest = guests.guest(localA, "A", guestWrites);
        localA.use();
        assertNotNull(CoopCareerIntel.attach(localA.sector, guest));
        guest.handle(guests.message(CoopDistressDecoys.STATE, "A", "host", before));
        guest.handle(guests.message(CoopDistressDecoys.STATE, "A", "host", before));
        assertEquals(1, localA.wrecks.size());
        var copyA = localA.wrecks.get(0);
        localB.use();
        CoopDistressDecoys.apply(localB.sector, "B", before);
        var copyB = localB.wrecks.get(0);
        for (var copy : List.of(copyA, copyB)) {
            assertNotEquals(original.getId(), copy.getId());
            assertEquals(Misc.getSalvageSeed(original), Misc.getSalvageSeed(copy));
            assertEquals(data(original).ship.variantId, data(copy).ship.variantId);
            assertEquals(data(original).ship.condition, data(copy).ship.condition);
            assertEquals(original.getCircularOrbitPeriod(), copy.getCircularOrbitPeriod());
            assertEquals(7f, BaseSalvageSpecial.getExtraSalvage(copy).cargo.getCommodityQuantity(Commodities.SUPPLIES));
        }
        assertSame(localA.point, copyA.getOrbitFocus());
        assertSame(localB.point, copyB.getOrbitFocus());

        localA.use();
        var text = new ArrayList<String>();
        var options = proxy(OptionPanelAPI.class, (name, args) -> null);
        var panel = proxy(TextPanelAPI.class, (name, args) -> {
            if (name.equals("addParagraph")) text.add((String) args[0]);
            return null;
        });
        var nativeDialog = proxy(InteractionDialogPlugin.class, (name, args) -> "getMemoryMap".equals(name)
                ? Map.of(MemKeys.ENTITY, copyA.getMemoryWithoutUpdate()) : null);
        var dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
            case "getInteractionTarget" -> copyA;
            case "getTextPanel" -> panel;
            case "getOptionPanel" -> options;
            case "getPlugin" -> nativeDialog;
            default -> null;
        });
        var data = assertInstanceOf(TransmitterTrapSpecialData.class, Misc.getSalvageSpecial(copyA));
        var special = data.createSpecialPlugin();
        special.init(dialog, data);
        assertTrue(special.isDone());
        assertFalse(special.shouldShowAgain());
        assertTrue(text.stream().anyMatch(line -> line.contains("encrypted")));
        assertEquals(0, localA.player.assignments);
        assertEquals(0, localB.player.assignments);
        var outgoing = new ArrayList<Map<String, Object>>();
        CoopDistressDecoys.flush(localA.sector, "A", outgoing::add);
        assertEquals(1, outgoing.size());

        var hostWrites = new ArrayList<CoopMessages.Message>();
        var authority = guests.host(host, hostWrites);
        host.use();
        var packet = guests.message(CoopDistressDecoys.TRIGGER, "A", "A", outgoing.get(0));
        authority.handle(guests.message(CoopDistressDecoys.TRIGGER, "A", "B", outgoing.get(0)), () -> true);
        authority.handle(packet, () -> false);
        assertTrue(decoyResults(hostWrites).isEmpty());
        assertTrue(CoopDistressDecoys.armed(original));
        authority.handle(packet, () -> true);
        assertEquals("triggered", CoopJson.parseObject(decoyResults(hostWrites).get(0).payloadJson()).get("status"));
        assertFalse(CoopDistressDecoys.armed(original));
        assertSame(a.body, pirate.assignment.getTarget());
        assertSame(a.body, pirate.tacticalTarget);
        assertEquals(FleetAssignment.INTERCEPT, pirate.assignment.getAssignment());
        assertTrue(CoopKallichorePatrol.canFollow(pirate.body, a.body));
        assertFalse(CoopKallichorePatrol.canFollow(pirate.body, b.body));
        assertNull(trader.assignment);
        assertNull(far.assignment);
        assertNull(b.assignment);
        assertNull(host.player.assignment);
        assertTrue(SharedWreckSalvage.eligible(host.sector, a.body, attempt));

        var oldTarget = a.body;
        var replacement = host.fleet("A-reloaded", Factions.INDEPENDENT, 40);
        CoopGuestMirrorHandle.publish("A", replacement.body);
        pirate.scripts.stream().filter(script -> !script.isDone()).forEach(script -> script.advance(0f));
        assertSame(replacement.body, pirate.assignment.getTarget());
        assertNotSame(oldTarget, pirate.tacticalTarget);

        int nativeOrders = pirate.assignments;
        var restoredHost = guests.host(host, hostWrites);
        restoredHost.handle(packet, () -> true);
        var replay = decoyResults(hostWrites).get(1);
        assertEquals("closed", CoopJson.parseObject(replay.payloadJson()).get("status"));
        restoredHost.handle(guests.message(CoopDistressDecoys.TRIGGER, "B", "B",
                Map.of("wreck", key, "nonce", UUID.randomUUID().toString())), () -> true);
        assertEquals("closed", CoopJson.parseObject(decoyResults(hostWrites).get(2).payloadJson()).get("status"));
        assertEquals(nativeOrders, pirate.assignments);
        var spent = CoopDistressDecoys.snapshot(replacement.body);
        localA.use();
        guest.handle(replay.withSenderId("host"));
        var afterAck = new ArrayList<Map<String, Object>>();
        CoopDistressDecoys.flush(localA.sector, "A", afterAck::add);
        assertTrue(afterAck.isEmpty());
        localB.use();
        CoopDistressDecoys.apply(localB.sector, "B", spent);
        CoopDistressDecoys.apply(localB.sector, "B", before);
        assertNull(Misc.getSalvageSpecial(copyB));
        assertEquals(1, localB.wrecks.size());

        var restoredGuest = new World("cold", new HashMap<>());
        restoredGuest.use();
        CoopDistressDecoys.apply(restoredGuest.sector, "B", spent);
        assertNull(Misc.getSalvageSpecial(restoredGuest.wrecks.get(0)));
        assertEquals(1, restoredGuest.wrecks.size());
    }

    private static DerelictShipData data(CustomCampaignEntityAPI site) {
        return ((DerelictShipEntityPlugin) site.getCustomPlugin()).getData();
    }

    private static List<CoopMessages.Message> decoyResults(List<CoopMessages.Message> writes) {
        return writes.stream().filter(message -> message.type() == CoopMessages.Type.CAREER
                && CoopDistressDecoys.RESULT.equals(CoopJson.parseObject(message.payloadJson()).get("kind"))).toList();
    }

    private static CargoAPI cargo() {
        var amounts = new HashMap<String, Float>();
        return proxy(CargoAPI.class, (name, args) -> switch (name) {
            case "addCommodity" -> { amounts.merge((String) args[0], ((Number) args[1]).floatValue(), Float::sum); yield null; }
            case "getCommodityQuantity" -> amounts.getOrDefault((String) args[0], 0f);
            case "getStacksCopy" -> amounts.entrySet().stream().map(entry -> proxy(CargoStackAPI.class, (method, values) -> switch (method) {
                case "isCommodityStack" -> true;
                case "getCommodityId" -> entry.getKey();
                case "getSize" -> entry.getValue();
                default -> null;
            })).toList();
            default -> null;
        });
    }

    private static final class TrapEvent extends NearbyEventsEvent {
        void spawn(StarSystemAPI system) { generateDistressCallAmbushTrap(system); }
    }

    private static final class Party {
        final CoopSessionState host = new CoopSessionState();
        Party() {
            host.startHost("Host");
            host.adoptLocalPlayerId("host");
            for (String id : List.of("A", "B")) {
                host.hostAcceptGuest(new CoopPlayerInfo(id, id), 2);
                host.hostAcceptHandshakeForPeer(id);
                host.peerRegistry().recordSeedLock(id, 1, "seed", "fp");
            }
            host.recordSeedLock(1, "seed", "fp");
            host.releaseLobby();
        }

        CareerChannel host(World world, List<CoopMessages.Message> writes) {
            return new CareerChannel(transport(CoopConnectionRole.HOST, writes), host, () -> 400L, () -> true, () -> world.sector);
        }

        CareerChannel guest(World world, String id, List<CoopMessages.Message> writes) {
            var session = new CoopSessionState();
            session.startGuest(id);
            session.adoptLocalPlayerId(id);
            session.guestAcceptLobby(host.provisionalLobbyId(), new CoopPlayerInfo("host", "Host"));
            session.guestAcceptHandshake(host.sessionId(), peerLease(id));
            session.recordSeedLock(1, "seed", "fp");
            session.releaseLobby();
            return new CareerChannel(transport(CoopConnectionRole.GUEST, writes), session, () -> 400L, () -> true, () -> world.sector);
        }

        private String peerLease(String id) { return host.peerRegistry().find(id).orElseThrow().peerSessionId(); }

        CoopMessages.Message message(String kind, String player, String sender, Map<String, Object> body) {
            var copy = new LinkedHashMap<>(body);
            copy.put("kind", kind);
            copy.put("lease", host.sessionId() + "|" + peerLease(player));
            return CoopMessages.career(host.sessionId(), 1, 400, json(copy)).withSenderId(sender);
        }

        static CoopMessageTransport transport(CoopConnectionRole role, List<CoopMessages.Message> writes) {
            var sequence = new AtomicLong();
            return proxy(CoopMessageTransport.class, (name, args) -> switch (name) {
                case "role" -> role;
                case "isConnected", "isPeerConnected" -> true;
                case "peerCapacity" -> 2;
                case "nextSeq" -> sequence.incrementAndGet();
                case "sendToPeerIfConnected" -> { writes.add((CoopMessages.Message) args[1]); yield true; }
                default -> null;
            });
        }
    }

    private static final class World {
        final List<CustomCampaignEntityAPI> wrecks = new ArrayList<>();
        final List<CampaignFleetAPI> fleets = new ArrayList<>();
        final String label;
        final SectorEntityToken center = proxy(SectorEntityToken.class, (name, args) -> name.equals("getLocation") ? new Vector2f() : null);
        final JumpPointAPI point = proxy(JumpPointAPI.class, (name, args) -> switch (name) {
            case "getLocation" -> new Vector2f(100f, 0f);
            case "getId" -> "jump";
            default -> null;
        });
        final StarSystemAPI system = proxy(StarSystemAPI.class, this::systemQuery);
        final Fleet player;
        final SectorAPI sector;

        World(String label, Map<String, Object> save) {
            this.label = label;
            player = fleet(label, Factions.INDEPENDENT, 0);
            var basic = CareerEngineFixture.sector(save, new ArrayList<>());
            var economy = proxy(EconomyAPI.class, (name, args) -> List.of());
            var time = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
                case "convertToDays" -> args[0];
                case "getTimestamp" -> 400L;
                default -> null;
            });
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> player.body;
                case "getFaction" -> faction((String) args[0]);
                case "getEconomy" -> economy;
                case "getEntityById" -> wrecks.stream().filter(wreck -> wreck.getId().equals(args[0])).findFirst().orElse(null);
                case "getAllLocations", "getStarSystems" -> List.of(system);
                case "getStarSystem", "getCurrentLocation" -> system;
                case "getIntelManager" -> basic.getIntelManager();
                case "getPersistentData" -> save;
                case "getClock" -> time;
                case "getMemoryWithoutUpdate", "getMemory" -> basic.getMemoryWithoutUpdate();
                case "getListenerManager" -> basic.getListenerManager();
                case "getCampaignUI" -> basic.getCampaignUI();
                case "getRules" -> proxy(RulesAPI.class, (method, values) ->
                        "performTokenReplacement".equals(method) ? values[1] : null);
                default -> null;
            });
        }

        void use() { Global.setSector(sector); }

        Fleet fleet(String id, String faction, float x) {
            var fleet = new Fleet(id, faction, system, x);
            fleets.add(fleet.body);
            return fleet;
        }

        private static FactionAPI faction(String id) {
            return proxy(FactionAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getVariantsForRole" -> Set.of(VARIANT);
                case "pickRandomShipName" -> "Old Beacon";
                default -> null;
            });
        }

        private Object systemQuery(String name, Object[] args) {
            return switch (name) {
                case "getId" -> "distress-system";
                case "getLocation" -> new Vector2f();
                case "getCenter" -> center;
                case "getJumpPoints" -> List.of(point);
                case "getFleets" -> fleets;
                case "getEntitiesWithTag" -> List.copyOf(wrecks);
                case "addCustomEntity" -> wreck((DerelictShipData) args[4]);
                default -> null;
            };
        }

        private CustomCampaignEntityAPI wreck(DerelictShipData data) {
            var body = proxy(CustomCampaignEntityAPI.class, new java.util.function.BiFunction<>() {
                final String id = label + "-wreck-" + wrecks.size();
                final MemoryAPI flags = new Memory();
                final Set<String> tags = new HashSet<>(Set.of(Tags.SALVAGEABLE));
                final StatBonus sensor = new StatBonus();
                final DerelictShipEntityPlugin plugin = new DerelictShipEntityPlugin() {
                    @Override public DerelictShipData getData() { return data; }
                };
                SectorEntityToken focus;
                float angle, radius, period;

                @Override public Object apply(String name, Object[] args) {
                    return switch (name) {
                        case "getId" -> id;
                        case "getLocation" -> new Vector2f();
                        case "getContainingLocation", "getStarSystem" -> system;
                        case "getMemoryWithoutUpdate" -> flags;
                        case "getCustomEntityType" -> Entities.WRECK;
                        case "getCustomPlugin" -> plugin;
                        case "getDetectedRangeMod" -> sensor;
                        case "hasTag" -> tags.contains(args[0]);
                        case "addTag" -> { tags.add((String) args[0]); yield null; }
                        case "isAlive" -> true;
                        case "getOrbitFocus" -> focus;
                        case "getCircularOrbitAngle" -> angle;
                        case "getCircularOrbitRadius" -> radius;
                        case "getCircularOrbitPeriod" -> period;
                        case "setCircularOrbit" -> {
                            focus = (SectorEntityToken) args[0];
                            angle = (float) args[1];
                            radius = (float) args[2];
                            period = (float) args[3];
                            yield null;
                        }
                        default -> null;
                    };
                }
            });
            wrecks.add(body);
            return body;
        }
    }

    private static final class Fleet {
        final CampaignFleetAPI body;
        final MemoryAPI flags = new Memory();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        FleetAssignmentDataAPI assignment;
        SectorEntityToken tacticalTarget;
        int assignments;

        Fleet(String id, String faction, StarSystemAPI system, float x) {
            var tactical = proxy(TacticalModulePlugin.class, (name, args) -> {
                if (name.equals("setTarget")) tacticalTarget = (SectorEntityToken) args[0];
                return null;
            });
            var ai = proxy(ModularFleetAIAPI.class, (name, args) -> "getTacticalModule".equals(name) ? tactical : null);
            body = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getMemoryWithoutUpdate" -> flags;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f(x, 0f);
                case "isAlive" -> true;
                case "getContainingLocation", "getStarSystem" -> system;
                case "getFaction" -> World.faction(faction);
                case "getAI" -> ai;
                case "getCurrentAssignment" -> assignment;
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "removeFirstAssignment", "clearAssignments" -> { assignment = null; yield null; }
                case "addAssignment", "addAssignmentAtStart" -> { setAssignment(args); yield null; }
                default -> null;
            });
        }

        private void setAssignment(Object[] args) {
            assignments++;
            var properties = new HashMap<String, Object>();
            assignment = proxy(FleetAssignmentDataAPI.class, (name, values) -> switch (name) {
                case "getAssignment" -> args[0];
                case "getTarget" -> args[1];
                case "getMaxDurationInDays" -> args[2];
                case "getCustom" -> properties.get("custom");
                case "setCustom" -> { properties.put("custom", values[0]); yield null; }
                default -> null;
            });
        }
    }
}
