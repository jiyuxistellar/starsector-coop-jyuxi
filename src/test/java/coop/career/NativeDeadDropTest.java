package coop.career;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.DeadDropMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopSideStoryChoiceGuard;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.rewards.CoopSharedRewardService;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import org.junit.jupiter.api.Test;
import org.json.JSONArray;
import org.json.JSONObject;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeDeadDropTest {
    private static final String DROP = "MISSION_FIELD.ddro.DROP_OFF.0";

    @Test void theAssignedCourierKeepsTheOriginalNodeThroughHandoffAndReload() throws Exception {
        finishDrop(DeadDropMission::new, "ddro");
    }

    @Test void anExpiredDropCannotCompleteFromAnOldCard() throws Exception {
        rejectExpired(DeadDropMission::new, "ddro");
    }

    static void finishDrop(Supplier<DeadDropMission> create, String type) throws Exception {
        try (var world = new World()) {
            var original = world.accept(create.get(), type);
            var authority = world.reopen();
            String id = NativeCareerMissions.savedIdentity(world.sector, original);
            assertNotNull(id);
            world.attachHostChannel();
            boolean remnant = "nex_ddroRem".equals(type);
            var rewards = new DropRewards(original);
            assertEquals(remnant, world.stockGuard(world.node));

            if (!remnant) assertEquals("已处理", authority.execute("A", card(authority, "A", id), "TAKE"));
            var first = card(authority, "A", id);
            assertTrue(first.choices().stream().anyMatch(choice -> DROP.equals(choice.id())));
            assertTrue(world.stockGuard(world.node));
            assertEquals("已处理", authority.execute("A", first, "RELEASE"));
            assertEquals("已处理", authority.execute("B", card(authority, "B", id), "TAKE"));
            assertFalse(authority.execute("A", first, DROP).contains("已确认"));
            assertTrue(world.stockGuard(world.node));

            world.rivalNode.getMemoryWithoutUpdate().set("$ddro_ref", original);
            original.makeImportant(world.rivalNode, "$ddro_target", DeadDropMission.Stage.DROP_OFF);
            world.positionB.set(400, 0);
            authority = world.reopen();
            assertFalse(card(authority, "B", id).choices().stream().anyMatch(choice -> DROP.equals(choice.id())));
            assertFalse(world.rivalNode.getMemoryWithoutUpdate().getBoolean("$ddro_completed"));
            assertTrue(world.stockGuard(world.rivalNode));

            world.positionB.set(0, 0);
            authority = world.reopen();
            var second = card(authority, "B", id);
            assertTrue(second.choices().stream().anyMatch(choice -> DROP.equals(choice.id())));
            world.watched(true);
            assertFalse(authority.execute("B", second, DROP).contains("已确认"));
            assertEquals(DeadDropMission.Stage.DROP_OFF, original.getCurrentStage());
            assertEquals(0f, world.basis.hostCredits.get());
            world.watched(false);
            CoopGuestMirrorHandle.clearIfSame("B", world.b);
            authority = world.reopen();
            assertFalse(authority.execute("B", second, DROP).contains("已确认"));
            CoopGuestMirrorHandle.publish("B", world.b);
            authority = world.reopen();
            assertTrue(authority.execute("B", card(authority, "B", id), DROP).contains("已确认"));
            assertEquals(DeadDropMission.Stage.COMPLETED, original.getCurrentStage());
            assertTrue(original.getResult().success);
            assertEquals(12_500f, world.basis.hostCredits.get());
            rewards.checkEachSeatOnce(world.sector);
            assertFalse(world.rivalNode.getMemoryWithoutUpdate().getBoolean("$ddro_completed"));
            authority = world.reopen();
            assertFalse(authority.execute("B", second, DROP).contains("已确认"));
            assertTrue(world.stockGuard(world.node));
            assertEquals(12_500f, world.basis.hostCredits.get());
        }
    }

    static void rejectExpired(Supplier<DeadDropMission> create, String type) throws Exception {
        try (var world = new World()) {
            var mission = world.accept(create.get(), type);
            var authority = world.reopen();
            String id = NativeCareerMissions.savedIdentity(world.sector, mission);
            if (!"nex_ddroRem".equals(type)) assertEquals("已处理", authority.execute("A", card(authority, "A", id), "TAKE"));
            var offered = card(authority, "A", id);
            assertTrue(offered.choices().stream().anyMatch(choice -> DROP.equals(choice.id())));
            FourPlayerFieldReviewTest.field(mission, "elapsed", 121f);
            authority = world.reopen();
            assertFalse(authority.execute("A", offered, DROP).contains("已确认"));
            assertFalse(card(authority, "A", id).choices().stream().anyMatch(choice -> DROP.equals(choice.id())));
            assertFalse(world.node.getMemoryWithoutUpdate().getBoolean("$ddro_completed"));
            assertEquals(0f, world.basis.hostCredits.get());
        }
    }

    private static CareerBoard.Card card(NativeCareerMissions authority, String player, String id) {
        authority.scan();
        return authority.cards(player).stream().filter(card -> card.id().equals(id)).findFirst().orElseThrow();
    }

    private static final class DropRewards {
        static final List<String> GUESTS = List.of("A", "B");
        final RecordingNetService wire = new RecordingNetService(CoopConnectionRole.HOST, 2);
        final CoopSharedRewardService authority;

        DropRewards(DeadDropMission mission) throws Exception {
            var room = new CoopSessionState(TestSessions.sequencedIds("lobby", "H", "room"));
            room.startHost("Host");
            for (String actor : GUESTS) {
                room.hostAcceptGuest(new CoopPlayerInfo(actor, actor), 2);
                room.hostAcceptHandshakeForPeer(actor);
                room.recordHostSeedLockOfferForPeer(actor, 10L, "seed", "same-sector");
                assertTrue(room.confirmPeerSeedLock(actor));
            }
            wire.connectedPeerIds.addAll(GUESTS);
            authority = new CoopSharedRewardService(wire, room);
            authority.observeAcceptedMission(mission);
            NativeCelestialObservationTest.runMissionRewards(authority, 1_000L);
        }

        void checkEachSeatOnce(SectorAPI hostSector) throws Exception {
            NativeCelestialObservationTest.runMissionRewards(authority, 8_000L);
            for (String actor : GUESTS) {
                var grant = wire.strictRoutes.get(actor).stream()
                        .filter(message -> NativeCelestialObservationTest.action(message, "TASK_GRANT"))
                        .findFirst().orElseThrow().withSenderId("H");
                var session = new CoopSessionState(TestSessions.sequencedIds(actor));
                session.startGuest(actor);
                session.guestAcceptLobby("lobby", new CoopPlayerInfo("H", "Host"));
                session.guestAcceptHandshake("room");
                session.recordSeedLock(10L, "seed", "same-sector");
                var guestWire = new RecordingNetService(CoopConnectionRole.GUEST);
                var save = new HashMap<String, Object>();
                var balance = new MutableValue(400f);
                var cargo = proxy(CargoAPI.class, (name, args) -> name.equals("getCredits") ? balance : null);
                var fleet = proxy(CampaignFleetAPI.class, (name, args) -> name.equals("getCargo") ? cargo : null);
                var guest = proxy(SectorAPI.class, (name, args) -> switch (name) {
                    case "getPersistentData" -> save;
                    case "getPlayerFleet" -> fleet;
                    default -> null;
                });
                try {
                    Global.setSector(guest);
                    new CoopSharedRewardService(guestWire, session).handle(grant);
                    new CoopSharedRewardService(guestWire, session).handle(grant);
                    assertEquals(12_900f, balance.get());
                } finally {
                    Global.setSector(hostSector);
                }
                var receipt = guestWire.sent.stream().filter(message -> NativeCelestialObservationTest.action(message, "TASK_ACK"))
                        .findFirst().orElseThrow();
                authority.handle(receipt.withSenderId(actor));
            }
            NativeCelestialObservationTest.runMissionRewards(authority, 16_000L);
        }
    }

    private static final class World implements AutoCloseable {
        private final SectorAPI previousSector = Global.getSector();
        private final com.fs.starfarer.api.SettingsAPI previousSettings = Global.getSettings();
        private final com.fs.starfarer.api.FactoryAPI previousFactory = Global.getFactory();
        private final CampaignFleetAPI previousA = CoopGuestMirrorHandle.current("A");
        private final CampaignFleetAPI previousB = CoopGuestMirrorHandle.current("B");
        final NativeAcademyVipAcceptanceTest.World basis;
        final SectorEntityToken node;
        final SectorEntityToken rivalNode;
        final Vector2f positionA = new Vector2f();
        final Vector2f positionB = new Vector2f(0, 0);
        final CampaignFleetAPI a;
        final CampaignFleetAPI b;
        final CampaignFleetAPI host;
        final SectorAPI sector;
        InteractionDialogAPI openDialog;

        World() {
            var standardSettings = ApiProxies.whiteSettings();
            Global.setSettings((SettingsAPI) Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(), new Class<?>[]{SettingsAPI.class},
                    (self, method, args) -> method.getName().equals("getCurrentState") ? GameState.CAMPAIGN
                            : method.invoke(standardSettings, args)));
            Global.setFactory(CareerEngineFixture.factory());
            basis = new NativeAcademyVipAcceptanceTest.World();
            node = node("real-drop", 0);
            rivalNode = node("other-drop", 400);
            a = traveller("A", positionA);
            b = traveller("B", positionB);
            host = traveller("H", new Vector2f());
            var originalIntel = basis.sector.getIntelManager();
            var intel = (IntelManagerAPI) Proxy.newProxyInstance(IntelManagerAPI.class.getClassLoader(),
                    new Class<?>[]{IntelManagerAPI.class}, (self, method, args) -> method.getName().equals("hasIntel")
                            ? basis.intel.contains(args[0]) : method.invoke(originalIntel, args));
            var ui = proxy(CampaignUIAPI.class, (name, args) -> name.equals("getCurrentInteractionDialog") ? openDialog : null);
            sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                    (self, method, args) -> switch (method.getName()) {
                        case "getPlayerFleet" -> host;
                        case "getIntelManager" -> intel;
                        case "getCampaignUI" -> ui;
                        default -> method.invoke(basis.sector, args);
                    });
            Global.setSector(sector);
            basis.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            CoopGuestMirrorHandle.publish("A", a);
            CoopGuestMirrorHandle.publish("B", b);
        }

        DeadDropMission accept(DeadDropMission mission, String type) throws Exception {
            boolean remnant = "nex_ddroRem".equals(type);
            var contact = remnant ? basis.person("nex_dissonant", basis.colony.market()) : basis.nativeClient;
            var hub = new BaseMissionHub(contact);
            BaseMissionHub.set(contact, hub);
            mission.setMissionId(type);
            mission.setHub(hub);
            mission.setCreator(proxy(HubMissionCreator.class,
                    (name, args) -> name.equals("getSpecId") ? type : name.equals("getAcceptedTimeoutDuration") ? 30f : null));
            mission.setStartingStage(DeadDropMission.Stage.DROP_OFF);
            mission.setSuccessStage(DeadDropMission.Stage.COMPLETED);
            mission.setFailureStage(DeadDropMission.Stage.FAILED);
            mission.setTimeLimit(DeadDropMission.Stage.FAILED, 120, null);
            mission.setGenRandom(new Random(0));
            mission.setCreditReward(12_500);
            mission.setXPReward(0);
            mission.setRepPersonChangesNone();
            mission.setRepFactionChangesNone();
            NativeContactProductionLifecycleTest.field(DeadDropMission.class, mission, "target", node);
            NativeContactProductionLifecycleTest.field(DeadDropMission.class, mission, "system", basis.colony.system());
            assertTrue(mission.setEntityMissionRef(node, "$ddro_ref"));
            mission.makeImportant(node, "$ddro_target", DeadDropMission.Stage.DROP_OFF);
            mission.setStageOnMemoryFlag(DeadDropMission.Stage.COMPLETED, node, "$ddro_completed");
            hub.getOfferedMissions().add(mission);
            if (remnant) acceptThroughRemnantContact(mission, hub);
            else hub.accept(null, null, type);
            assertSame(mission, basis.intel.get(0));
            assertTrue(hub.getOfferedMissions().isEmpty());
            return mission;
        }

        private void acceptThroughRemnantContact(DeadDropMission mission, BaseMissionHub hub) throws Exception {
            var currentSettings = Global.getSettings();
            var settingsData = new JSONObject(Map.ofEntries(
                    Map.entry("events", new JSONArray()), Map.entry("builtInFactions", new JSONArray()),
                    Map.entry("industries", new JSONObject()), Map.entry("conditions", new JSONObject()),
                    Map.entry("abilities", new JSONObject()), Map.entry("unitTypes", new JSONObject()),
                    Map.entry("plugins", new JSONObject()), Map.entry("natoAlphabet", new JSONArray()),
                    Map.entry("staticNames", new JSONObject()), Map.entry("milestones", new JSONObject()),
                    Map.entry("namesByAlignment", new JSONObject()), Map.entry("prefixes", new JSONObject(Map.of("common", new JSONArray())))));
            var mods = Map.of("nexerelin", "0.12.2d", "lw_lazylib", "3.0.0", "MagicLib", "1.5.6");
            var manager = proxy(ModManagerAPI.class, (name, args) -> switch (name) {
                case "isModEnabled" -> mods.containsKey(args[0]);
                case "getModSpec" -> proxy(ModSpecAPI.class, (method, values) -> method.equals("getVersion") ? mods.get(args[0]) : null);
                default -> null;
            });
            Global.setSettings((SettingsAPI) Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(), new Class<?>[]{SettingsAPI.class},
                    (self, method, args) -> switch (method.getName()) {
                        case "getModManager" -> manager;
                        case "getMergedJSONForMod", "loadJSON" -> settingsData;
                        case "getMergedSpreadsheetDataForMod", "getJSONArray" -> new JSONArray();
                        case "getString" -> args[args.length - 1];
                        default -> method.invoke(currentSettings, args);
                    }));
            var contact = hub.getPerson();
            var market = contact.getMarket();
            assertTrue(mission.setPersonMissionRef(contact, "$ddro_ref"));
            var target = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getActivePerson" -> contact;
                case "getMarket" -> market;
                default -> null;
            });
            openDialog = proxy(InteractionDialogAPI.class, (name, args) -> name.equals("getInteractionTarget") ? target : null);
            var scopes = Map.of(MemKeys.LOCAL, ApiProxies.memory(new HashMap<>(Map.of("$missionId", "nex_ddroRem"))));
            assertSame(mission, NexMissionWork.dialogMission(openDialog, scopes, "contact_accept"));
            var observed = new HashMap<String, Object>(Map.of("dockMarket", market.getId()));
            NexMissionWork.writeContact(sector, observed);
            openDialog = null;
            assertEquals("nex_dissonant", observed.get("nexContact"));
            assertEquals(List.of("nex_ddroRem"), observed.get("nexContactOffers"));

            positionA.set(basis.colony.position());
            var transfers = new CareerTransfers(basis.save, "host");
            var nex = NexMissionWork.load(sector, "H", transfers, (player, dock) -> "A".equals(player) && market.getId().equals(dock),
                    () -> Map.of("A", "A", "B", "B"), new NexGuestInvasions(sector, "H", transfers),
                    player -> true, () -> 10_000L, () -> 4_000L);
            assertNotNull(nex);
            nex.contact("A", observed);
            nex.contact("B", observed);
            var offers = nex.getClass().getDeclaredField("offers");
            offers.setAccessible(true);
            var originalOffers = (NexPrivateOffers) offers.get(nex);
            var quote = originalOffers.cards("A").stream().filter(card -> card.choices().stream().anyMatch(choice -> "accept".equals(choice.id())))
                    .findFirst().orElseThrow();
            assertFalse(nex.execute("B", quote, "accept").contains("已由本人接取"));
            assertTrue(nex.execute("A", quote, "accept").contains("已由本人接取"));
            assertFalse(nex.execute("A", quote, "accept").contains("已由本人接取"));
            String id = NativeCareerMissions.savedIdentity(sector, mission);
            assertEquals("A", CareerBoard.table(basis.save, "owners").get(id));
            positionA.set(0, 0);
        }

        NativeCareerMissions reopen() {
            var transfers = new CareerTransfers(basis.save, "host");
            var entitlements = new CareerEntitlements(basis.save, transfers, null);
            var authority = new NativeCareerMissions(sector, "H", player -> !"B".equals(player) || CoopGuestMirrorHandle.current("B") != null,
                    () -> 10_000L, () -> 4_000L, transfers, entitlements, (player, site) -> false);
            authority.scan();
            return authority;
        }

        void attachHostChannel() throws Exception {
            var session = TestSessions.activeHostSession();
            session.releaseLobby();
            var channel = new CareerChannel(new RecordingNetService(CoopConnectionRole.HOST), session,
                    () -> 10_000L, () -> true, () -> sector);
            var field = CareerChannel.class.getDeclaredField("sector");
            field.setAccessible(true);
            field.set(channel, sector);
            CoopCareerIntel.attach(sector, channel);
        }

        boolean stockGuard(SectorEntityToken target) {
            var dialog = proxy(InteractionDialogAPI.class, (name, args) -> name.equals("getInteractionTarget") ? target : null);
            return new CoopSideStoryChoiceGuard().execute("coopDeadDropGuard", dialog, Misc.tokenize("ddro_scan"), Map.of());
        }

        void watched(boolean value) {
            var flags = ApiProxies.memory(new HashMap<>());
            flags.set(MemFlags.MEMORY_KEY_SAW_PLAYER_WITH_TRANSPONDER_OFF, true);
            var patrol = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getLocation" -> new Vector2f(25, 0);
                case "isAlive" -> true;
                case "getFaction" -> basis.factions.get("pirates");
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            basis.piratesByLocation.put(basis.colony.system(), value ? List.of(patrol) : List.of());
        }

        private SectorEntityToken node(String id, float x) {
            MemoryAPI memory = ApiProxies.memory(new HashMap<>());
            var position = new Vector2f(x, 0);
            return proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getLocation" -> position;
                case "getContainingLocation", "getStarSystem" -> basis.colony.system();
                case "getMemoryWithoutUpdate" -> memory;
                case "isAlive" -> true;
                default -> null;
            });
        }

        private CampaignFleetAPI traveller(String id, Vector2f at) {
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getLocation" -> at;
                case "getContainingLocation" -> basis.colony.system();
                case "getVisibilityLevelTo" -> SectorEntityToken.VisibilityLevel.NONE;
                case "isAlive" -> true;
                case "getCargo" -> proxy(CargoAPI.class, (method, values) -> method.equals("getCredits") ? basis.hostCredits : null);
                default -> null;
            });
        }

        @Override public void close() {
            CoopGuestMirrorHandle.clearIfSame("A", a);
            CoopGuestMirrorHandle.clearIfSame("B", b);
            if (previousA != null) CoopGuestMirrorHandle.publish("A", previousA);
            if (previousB != null) CoopGuestMirrorHandle.publish("B", previousB);
            Global.setSector(previousSector);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }
}
