package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FactionDoctrineAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.NascentGravityWellAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.OrbitAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAIntro;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAIntro2;
import com.fs.starfarer.api.impl.campaign.missions.academy.GACelestialObject;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAOutpost;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAReturnHamatsu;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATalkToBaird;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATalkToSebestyen;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATransverseJump;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopBairdShuttleHeldElsewhere;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator.StarSystemType;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.MissionCompletionRep;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMissionCreator;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.world.TTBlackSite;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.plugins.LevelupPlugin;
import coop.career.fixtures.CareerEngineFixture;
import coop.combat.CoopBattleBridge;
import coop.combat.CoopBattleResult;
import coop.combat.CoopBattleResultReconciler;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.net.CoopNetStartupConfig;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import coop.time.CoopSharedPauseCoordinator;
import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class AcademyMainStoryTest {
    @Test
    void guestsUseTheOriginalKallichoreContactsAndInstallTheDeviceOnceAcrossReload() throws Exception {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(bairdFactory());
        try {
            var f = new Fixture(true);
            f.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            f.characterMemory.set("$metBaird", true);
            f.characterMemory.set("$metSebestyen", true);
            f.global.set("$asebSayBairdWantsToTalk", true);
            var station = f.sector.getEntityById(AcademyMainStory.STATION);
            f.position("A", station, "ga_market");
            f.position("B", f.sites.port("port_tse").getPrimaryEntity(), "port_tse");
            f.position("C", f.sites.port("eochu_bres").getPrimaryEntity(), "eochu_bres");
            var authority = f.authority(f.transfers);
            authority.scan();
            f.perform(authority, "A", f.choice(authority, "A", "BAIRD"), "BAIRD", "已接取");
            authority.scan();
            f.perform(authority, "A", f.choice(authority, "A", AcademyBairdFlow.MEET), AcademyBairdFlow.MEET, "选择");
            f.perform(authority, "A", f.choice(authority, "A", AcademyBairdFlow.PROBES), AcademyBairdFlow.PROBES, "已登记");
            var archive = assertInstanceOf(GAKallichore.class, f.global.get("$gaKA_ref"));
            String id = NativeCareerMissions.savedIdentity(f.sector, archive);
            authority.scan();
            var contact = f.sites.port("eochu_bres").getPrimaryEntity();
            f.position("A", contact, "");
            f.withoutChoice(authority, "A", id, CoopKallichoreAction.ARROYO);
            f.withoutChoice(authority, "C", id, CoopKallichoreAction.ARROYO);
            f.position("A", contact, "eochu_bres");
            f.perform(authority, "A", f.card(authority, "A", id), CoopKallichoreAction.ARROYO, "已推进");
            authority.scan();
            assertEquals(GAKallichore.Stage.VISIT_ARROYO, archive.getCurrentStage());
            var chalet = CoopKallichoreAction.NativeNode.CHALET.choice();
            f.perform(authority, "A", f.card(authority, "A", id), chalet, "已推进");
            authority.scan();
            f.perform(authority, "A", f.card(authority, "A", id), "RELEASE", "已处理");
            authority.scan();
            f.perform(authority, "B", f.card(authority, "B", id), "TAKE", "已处理");
            authority.scan();
            f.perform(authority, "B", f.card(authority, "B", id), CoopKallichoreAction.NativeNode.GARGOYLE.choice(), "已推进");
            authority.scan();
            var hardware = CoopKallichoreAction.NativeNode.HARDWARE.choice();
            f.withoutChoice(authority, "B", id, hardware);
            f.position("B", f.sites.port("new_maxios").getPrimaryEntity(), "new_maxios");
            var pickup = f.card(authority, "B", id);
            f.perform(authority, "B", pickup, hardware, "已推进");
            authority.scan();
            assertEquals(GAKallichore.Stage.INSTALL_HACK, archive.getCurrentStage());
            f.withoutChoice(authority, "B", id, hardware);
            f.perform(authority, "B", f.card(authority, "B", id), "RELEASE", "已处理");
            CoopGuestMirrorHandle.clearIfSame("A", CoopGuestMirrorHandle.current("A"));
            var resumed = f.authority(new CareerTransfers(f.save, "room"));
            resumed.scan();
            var relay = f.sector.getEntityById("aztlan_relay");
            f.position("A", relay, "");
            f.perform(resumed, "A", f.card(resumed, "A", id), "TAKE", "已处理");
            resumed.scan();
            var guardFaction = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? "hegemony" : null);
            var guard = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getLocation" -> relay.getLocation();
                case "isAlive" -> true;
                case "getFaction" -> guardFaction;
                default -> null;
            });
            f.sites.localFleets.get(relay.getStarSystem()).add(guard);
            f.withoutChoice(resumed, "A", id, CoopKallichoreAction.INSTALL);
            f.sites.localFleets.get(relay.getStarSystem()).remove(guard);
            f.perform(resumed, "A", f.card(resumed, "A", id), CoopKallichoreAction.INSTALL, "已推进");
            resumed.scan();
            f.withoutChoice(resumed, "A", id, CoopKallichoreAction.INSTALL);
            assertEquals(GAKallichore.Stage.RETRIEVE_ARCHIVE, archive.getCurrentStage());
            assertSame(archive, f.global.get("$gaKA_ref"));
            assertTrue(f.global.getBoolean("$gaKA_retrieveArchive"));
            var devicePoint = f.transfers.pending("B").stream().filter(e -> e.kind().equals("STORY") && e.quantity() == 1).toList();
            assertEquals(1, devicePoint.size());
            assertEquals(1, f.transfers.pending("A").stream().filter(e -> e.kind().equals(CoopKallichoreAction.CONTACT_EFFECT)).count());
            for (var other : List.of("H", "C")) assertTrue(f.transfers.pending(other).isEmpty());
            var guestSave = new HashMap<String, Object>();
            var points = new AtomicInteger(2);
            var stats = proxy(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "getStoryPoints" -> points.get();
                case "addStoryPoints" -> { points.addAndGet((int) args[0]); yield null; }
                default -> null;
            });
            var cargo = proxy(CargoAPI.class, (name, args) -> null);
            var fleetData = proxy(FleetDataAPI.class, (name, args) -> null);
            var wallet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getCargo" -> cargo;
                case "getFleetData" -> fleetData;
                case "isAlive" -> true;
                default -> null;
            });
            Global.setSector(proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerStats" -> stats;
                case "getPlayerFleet" -> wallet;
                default -> null;
            }));
            assertEquals("REFUSED", new CareerTransfers(guestSave, "room").apply("A", devicePoint.get(0), wallet));
            assertEquals("APPLIED", new CareerTransfers(guestSave, "room").apply("B", devicePoint.get(0), wallet));
            assertEquals("APPLIED", new CareerTransfers(guestSave, "room").apply("B", devicePoint.get(0), wallet));
            assertEquals(3, points.get());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @ParameterizedTest(name = "fight the original patrol: {0}")
    @ValueSource(booleans = {false, true})
    void theOriginalKallichoreArchiveCanBeHandedToTheNextGuestAndThePatrolFollowsAfterReload(boolean fight) throws Exception {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        String role = System.getProperty(CoopNetStartupConfig.HOST_PORT_PROPERTY);
        System.setProperty(CoopNetStartupConfig.HOST_PORT_PROPERTY, "19125");
        Global.setFactory(bairdFactory());
        try {
            var f = new Fixture(true);
            f.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            f.characterMemory.set("$metBaird", true);
            f.characterMemory.set("$metSebestyen", true);
            f.global.set("$asebSayBairdWantsToTalk", true);
            var station = f.sector.getEntityById(AcademyMainStory.STATION);
            f.position("A", station, "ga_market");
            f.position("C", station, "ga_market");
            var authority = f.authority(f.transfers);
            authority.scan();
            f.perform(authority, "A", f.choice(authority, "A", "BAIRD"), "BAIRD", "已接取");
            authority.scan();
            f.perform(authority, "A", f.choice(authority, "A", AcademyBairdFlow.MEET), AcademyBairdFlow.MEET, "选择");
            f.perform(authority, "A", f.choice(authority, "A", AcademyBairdFlow.PROBES), AcademyBairdFlow.PROBES, "已登记");
            var mission = assertInstanceOf(GAKallichore.class, f.global.get("$gaKA_ref"));
            String id = NativeCareerMissions.savedIdentity(f.sector, mission);
            String actor = "A";
            var actions = new LinkedHashMap<String, String>();
            actions.put(CoopKallichoreAction.ARROYO, "eochu_bres");
            actions.put(CoopKallichoreAction.NativeNode.CHALET.choice(), "eochu_bres");
            actions.put(CoopKallichoreAction.NativeNode.GARGOYLE.choice(), "port_tse");
            actions.put(CoopKallichoreAction.NativeNode.HARDWARE.choice(), "new_maxios");
            for (var node : actions.entrySet()) {
                f.position(actor, f.sites.port(node.getValue()).getPrimaryEntity(), node.getValue());
                authority.scan();
                f.perform(authority, actor, f.card(authority, actor, id), node.getKey(), "已推进");
            }
            f.position(actor, f.sites.entity("aztlan_relay"), "");
            authority.scan();
            f.perform(authority, actor, f.card(authority, actor, id), CoopKallichoreAction.INSTALL, "已推进");
            var port = f.sites.port("port_tse").getPrimaryEntity();
            var localFleet = new ArchivePatrol("native-local-guard");
            var pursuer = new ArchivePatrol("native-archive-pursuer");
            var plan = CoopKallichorePatrol.plan(f.sector, mission, "A");
            assertNotNull(plan);
            // Fleet construction needs the engine's ship catalogue. Keep native spawn, assignment and mission flags.
            for (var trigger : List.of(plan.localPatrol(), plan.pursuit())) {
                var fleet = trigger == plan.localPatrol() ? localFleet : pursuer;
                int at = CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.CreateFleetAction.class);
                assertTrue(at >= 0);
                trigger.getActions().set(at, context -> { context.fleet = fleet.api; context.allFleets.add(fleet.api); });
            }
            pursuer.flags.set(MemFlags.MEMORY_KEY_SOURCE_MARKET, "port_tse");
            f.position("A", port, "port_tse");
            f.position("B", port, "port_tse");
            authority.scan();
            var pickup = CoopKallichoreAction.NativeNode.ARCHIVE.choice();
            f.withoutChoice(authority, "B", id, pickup);
            f.perform(authority, "A", f.card(authority, "A", id), pickup, "已推进");
            assertEquals(GAKallichore.Stage.RETURN_TO_ACADEMY, mission.getCurrentStage());
            authority.scan();
            assertTrue(f.sites.localFleets.get(port.getStarSystem()).contains(localFleet.api));
            assertTrue(pursuer.history.isEmpty());
            if (fight) {
                // Older saves tracked the carrier in the archive's own table.
                CareerBoard.table(f.save, "research").remove(id);
                CareerBoard.table(f.save, "kallichoreArchiveCustody").put(id, "A");
                authority = f.authority(new CareerTransfers(f.save, "room"));
                authority.scan();
                assertEquals("A", new ResearchCustody(f.save).get(id).executor());
            }
            String offer = AcademyArtifactHandoff.option("B");
            f.perform(authority, "A", f.card(authority, "A", id), offer, "已请求");
            var resumed = f.authority(new CareerTransfers(f.save, "room"));
            resumed.scan();
            f.withoutChoice(resumed, "C", id, AcademyArtifactHandoff.ACCEPT);
            f.perform(resumed, "B", f.card(resumed, "B", id), AcademyArtifactHandoff.ACCEPT, "已接收");
            resumed.scan();
            assertEquals("B", f.card(resumed, "A", id).owner());
            f.position("A", f.sites.hyperPoint(port.getLocationInHyperspace()), "");
            mission.checkStageChangesAndTriggers(null, null);
            assertTrue(pursuer.history.isEmpty(), "the former carrier cannot pull the current carrier's original encounter");
            f.position("B", f.sites.hyperPoint(port.getLocationInHyperspace()), "");
            mission.checkStageChangesAndTriggers(null, null);
            assertTrue(f.sites.hyperFleets.contains(pursuer.api));
            assertSame(CoopGuestMirrorHandle.current("B"), pursuer.target);
            assertEquals("B", pursuer.flags.get(CoopKallichorePatrol.OWNER));
            pursuer.elapsed = 40f;
            CoopGuestMirrorHandle.clearIfSame("B", CoopGuestMirrorHandle.current("B"));
            resumed.scan();
            assertEquals(List.of(FleetAssignment.INTERCEPT), pursuer.history);
            f.position("B", f.sites.hyperPoint(port.getLocationInHyperspace()), "");
            resumed = f.authority(new CareerTransfers(f.save, "room"));
            resumed.scan();
            assertSame(CoopGuestMirrorHandle.current("B"), pursuer.target);
            assertEquals(960f, pursuer.duration);
            resumed.scan();
            assertEquals(List.of(FleetAssignment.INTERCEPT, FleetAssignment.INTERCEPT), pursuer.history);
            var b = new ArchiveSeat(f);
            var a = new ArchiveSeat(f);
            var c = new ArchiveSeat(f);
            var carrier = CoopGuestMirrorHandle.current("B");
            pursuer.api.setLocation(carrier.getLocation().x, carrier.getLocation().y);
            if (fight) fightArchivePatrol(f, b, pursuer);
            else bluffArchivePatrol(f, id, a, b, c, pursuer);
            resumed = f.authority(new CareerTransfers(f.save, "room"));
            resumed.scan();
            f.position("A", station, "ga_market");
            f.position("B", station, "ga_market");
            var deliver = CoopKallichoreAction.NativeNode.DELIVER.choice();
            f.withoutChoice(resumed, "A", id, deliver);
            f.withoutChoice(resumed, "C", id, deliver);
            f.perform(resumed, "B", f.card(resumed, "B", id), deliver, "已推进");
            assertTrue(mission.getResult().success);
            assertEquals(GAKallichore.Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$gaKA_missionCompleted"));
            assertTrue(f.global.getBoolean("$foundGargoyle"));
            assertSame(station.getMarket(), f.sector.getImportantPeople().getPerson(People.GARGOYLE).getMarket());
            f.visible.remove(mission);
            resumed.scan();
            var payments = new CareerTransfers(f.save, "room").pending("B");
            assertEquals(3, payments.size());
            for (var payment : payments) {
                assertEquals("REFUSED", a.apply("A", payment));
                assertEquals("REFUSED", c.apply("C", payment));
                assertEquals("APPLIED", b.apply("B", payment));
                assertEquals("APPLIED", b.apply("B", payment));
            }
            assertEquals(100_000f, b.credits.get());
            assertEquals(Map.of(People.BAIRD, RepRewards.HIGH, Factions.INDEPENDENT, RepRewards.MEDIUM), b.reputation);
            assertEquals(0f, a.credits.get());
            assertEquals(0f, c.credits.get());
            assertTrue(f.transfers.pending("H").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
            if (role == null) System.clearProperty(CoopNetStartupConfig.HOST_PORT_PROPERTY);
            else System.setProperty(CoopNetStartupConfig.HOST_PORT_PROPERTY, role);
        }
    }

    private static void bluffArchivePatrol(Fixture f, String id, ArchiveSeat a, ArchiveSeat b, ArchiveSeat c,
                                           ArchivePatrol pursuer) {
        var authority = f.authority(new CareerTransfers(f.save, "room"));
        authority.scan();
        String bluff = NativeKallichorePatrolChoice.KIND + ":" + pursuer.api.getId();
        f.withoutChoice(authority, "A", id, bluff);
        f.withoutChoice(authority, "C", id, bluff);
        f.perform(authority, "B", f.card(authority, "B", id), bluff, "已登记交涉");
        var cost = f.transfers.pending("B").get(0);
        assertEquals(-1, cost.quantity());
        var localPatrol = new ArchivePatrol("local-archive-patrol");
        localPatrol.flags.set(CoopMirrorTags.NPC_MIRROR_TAG, pursuer.api.getId());
        b.contact(localPatrol.api);
        assertEquals("REFUSED", a.apply("A", cost));
        assertEquals("REFUSED", c.apply("C", cost));
        assertEquals("APPLIED", b.apply("B", cost));
        assertEquals("APPLIED", b.apply("B", cost));
        assertEquals(4, b.points.get());
        f.transfers.acknowledge("B", cost.id(), "APPLIED");
        var restored = f.authority(new CareerTransfers(f.save, "room"));
        restored.scan();
        assertTrue(Misc.isFleetReturningToDespawn(pursuer.api));
        assertEquals(List.of(FleetAssignment.GO_TO_LOCATION, FleetAssignment.ORBIT_PASSIVE,
                FleetAssignment.GO_TO_LOCATION_AND_DESPAWN), pursuer.history.subList(2, pursuer.history.size()));
        var retreat = f.transfers.pending("B").get(0);
        assertEquals("APPLIED", b.apply("B", retreat));
        f.transfers.acknowledge("B", retreat.id(), "APPLIED");
        restored.scan();
        assertTrue(b.personal.getBoolean("$gaKAbluffedViaOrcusRao"));
        assertFalse(f.characterMemory.getBoolean("$gaKAbluffedViaOrcusRao"));
    }

    private static void fightArchivePatrol(Fixture f, ArchiveSeat b, ArchivePatrol pursuer) {
        // A normal native patrol has at least one stable roster id at both reservation and commit.
        pursuer.flagship = proxy(FleetMemberAPI.class, (name, args) -> switch(name) {
            case "getId" -> "archive-pursuer-flagship";
            case "getHullSpec" -> proxy(com.fs.starfarer.api.combat.ShipHullSpecAPI.class,(n,a)->
                    n.equals("getHullId")?"wolf":null);
            case "getVariant" -> proxy(com.fs.starfarer.api.combat.ShipVariantAPI.class,(n,a)->
                    n.equals("getHullVariantId")?"wolf_Hull":null);
            case "getStatus" -> proxy(com.fs.starfarer.api.fleet.FleetMemberStatusAPI.class,(n,a)->
                    n.equals("getHullFraction")?1f:null);
            case "getRepairTracker" -> proxy(com.fs.starfarer.api.fleet.RepairTrackerAPI.class,(n,a)->
                    n.equals("getCR")?.7f:null);
            default -> null;
        });
        assertEquals(1, pursuer.api.getFleetData().getMembersListCopy().size());
        var hostState = new CoopSessionState(TestSessions.sequencedIds("lobby-archive", "H", "room-archive"));
        hostState.startHost("Host");
        for (var guest : List.of("A", "B", "C")) {
            hostState.hostAcceptGuest(new CoopPlayerInfo(guest, guest), 3);
            hostState.hostAcceptHandshakeForPeer(guest);
            hostState.recordHostSeedLockOfferForPeer(guest, 123, "seed-archive", "fixture-archive");
            assertTrue(hostState.confirmPeerSeedLock(guest));
        }
        var guestState = new CoopSessionState(TestSessions.sequencedIds("B"));
        guestState.startGuest("B");
        guestState.guestAcceptLobby("lobby-archive", new CoopPlayerInfo("H", "Host"));
        guestState.guestAcceptHandshake(hostState.sessionId(), hostState.peerRegistry().peerSessionId("B"));
        guestState.recordSeedLock(123, "seed-archive", "fixture-archive");
        var hostNet = new RecordingNetService(CoopConnectionRole.HOST, 3);
        hostNet.connectedPeerIds.addAll(List.of("A", "B", "C"));
        var guestNet = new RecordingNetService(CoopConnectionRole.GUEST);
        guestNet.connectedPeerIds.add("H");
        try (var guest = new CoopBattleBridge(guestNet, guestState, () -> 1200L, new CoopSharedPauseCoordinator());
             var host = new CoopBattleBridge(hostNet, hostState, () -> 1200L, new CoopSharedPauseCoordinator())) {
            String target = pursuer.api.getId();
            f.position("C", f.sites.hyperPoint(pursuer.position), "");
            var view = new ArchivePatrol("local-fight-patrol");
            view.flags.set(CoopMirrorTags.NPC_MIRROR_TAG, target);
            b.contact(view.api);
            var dialog = proxy(InteractionDialogAPI.class, (name, args) -> "getInteractionTarget".equals(name) ? view.api : null);
            Global.setSector(b.world);
            assertTrue(guest.onGuestFleetEngageSelected(dialog, "engage", FleetInteractionDialogPluginImpl.OptionId.ENGAGE,
                    FleetInteractionDialogPluginImpl.class.getName()));
            var invitation = guestNet.sent.stream().filter(frame -> frame.type() == CoopMessages.Type.BATTLE_INVITE_REQUEST)
                    .findFirst().orElseThrow();
            assertEquals(target, CoopMessages.payload(invitation).requiredString("fleetId"));
            Global.setSector(f.sector);
            host.handle(CoopMessages.battleInvite(hostState.sessionId(), 101, 1200, false, target, 101).withSenderId("C"));
            var refusal = hostNet.strictRoutes.getOrDefault("C", List.of()).stream().filter(frame ->
                    frame.type() == CoopMessages.Type.BATTLE_INVITE_DECLINE).findFirst();
            assertTrue(refusal.isPresent(), "a nearby guest without the archive cannot take over the interception");
            host.handle(invitation.withSenderId("B"));
            var route = hostNet.strictRoutes.getOrDefault("B", List.of());
            var configuration = route.stream().filter(frame -> frame.type() == CoopMessages.Type.DELEGATED_BATTLE
                    && "CONFIG".equals(CoopMessages.payload(frame).requiredString("action"))).findFirst().orElseThrow();
            String round = CoopMessages.payload(configuration).requiredString("battle");
            assertTrue(host.holdsBattleEncounterTargetId(target));
            assertFalse(hostNet.strictRoutes.containsKey("A"));
            int sent = route.size();
            host.handle(invitation.withSenderId("B"));
            assertEquals(sent, route.size());
            try {
                Global.setSector(b.world);
                for (var frame : route) guest.handle(frame.withSenderId("H"));
                assertEquals(CoopFleetInteractionDialogWrapper.DeferredEngageState.READY, guest.nativeEngageGateState(dialog));
            } finally {
                Global.setSector(f.sector);
            }
            var reconciler = new CoopBattleResultReconciler(new CoopBattleResultReconciler.EngineFleets(
                    () -> f.sector, () -> {}, ignored -> {}));
            var result = new CoopBattleResult(round, "B", "WIN", 1, List.of(target), List.of());
            var resultFrame = CoopMessages.battleResult(hostState.sessionId(), 301, 1300, round, "B", "WIN", 1,
                    result.encodeBody()).withSenderId("B");
            assertFalse(host.delegatedCampaignResultAllowed(resultFrame));
            for (var frame : guestNet.sent) if (frame.type() != CoopMessages.Type.BATTLE_INVITE_REQUEST) host.handle(frame.withSenderId("B"));
            // The offline fixture supplies the completed combat callbacks at the campaign bridge.
            long tick = 1250;
            for (var action : List.of(CoopMessages.BattleTransitionAction.COMMIT, CoopMessages.BattleTransitionAction.RETURN_BEGIN,
                    CoopMessages.BattleTransitionAction.RETURN_COMMIT)) {
                String reason = action == CoopMessages.BattleTransitionAction.RETURN_BEGIN ? "WIN" : "";
                host.handle(CoopMessages.battleTransition(hostState.sessionId(), ++tick, tick, "st1." + round,
                        round, action, reason, "native-archive-pursuer", "Hyperspace", target).withSenderId("B"));
            }
            var encounter = CoopEncounterRounds.get(f.save, round);
            assertNotNull(encounter);
            assertEquals("B", encounter.authority());
            // The witnessed journal now owns this report. The legacy channel must stay closed.
            assertFalse(host.delegatedCampaignResultAllowed(resultFrame));
            assertFalse(host.canApplyEncounterTargets(new CoopBattleResult(round, "C", "WIN", 1, List.of(target), List.of()), "", true));
            var writes=new java.util.concurrent.atomic.AtomicInteger();
            var callbacks=new java.util.ArrayList<String>();
            host.setWorldCallbacks(signed->callbacks.add("patrol"),signed->callbacks.add("statistics"));
            host.setWorldWriter(signed -> {
                writes.incrementAndGet();
                return reconciler.applyWitnessed(signed,null,"");
            });
            assertTrue(host.consumeWitnessedResult(resultFrame,false));
            assertEquals(0,writes.get());
            assertTrue(host.consumeWitnessedResult(resultFrame,true));
            assertEquals(1,writes.get());
            assertTrue(host.consumeWitnessedResult(resultFrame,true));
            assertEquals(1,writes.get());
            assertEquals(List.of("patrol","statistics"),callbacks);
            assertFalse(pursuer.api.isAlive());
            assertTrue(f.transfers.pending("B").isEmpty());
        } finally {
            Global.setSector(f.sector);
        }
    }

    @Test
    void theAcademyResearchBoardAcceptsBothNativeObservationsAndOutpostTransport() throws Exception {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(proxy(FactoryAPI.class, (method, args) -> method.equals("createMemory") ? memory(new HashMap<>()) : null));
        try {
            var f = new Fixture();
            f.hiddenContact.set(false);
            f.characterMemory.set("$metBaird", true);
            var contact = f.sector.getImportantPeople().getPerson(People.SEBESTYEN);
            var hub = new BaseMissionHub(contact);
            contact.getMemoryWithoutUpdate().set(BaseMissionHub.KEY, hub);
            var observation = new GACelestialObject();
            var outpost = new GAOutpost();
            for (var nativeMission : List.of(observation, outpost)) {
                boolean observe = nativeMission == observation;
                String spec = observe ? "gaCO" : "gaOp";
                nativeMission.setMissionId(spec);
                nativeMission.setStartingStage(observe ? GACelestialObject.Stage.GO_TO_OBJECT : GAOutpost.Stage.GO_TO_OUTPOST);
                nativeMission.setGlobalReference("$" + spec + "_ref");
                nativeMission.setCreditReward(18000);
                nativeMission.setHub(hub);
                nativeMission.setCreator(new BaseHubMissionCreator(f.spec(spec, () -> nativeMission)));
                hub.getOfferedMissions().add(nativeMission);
            }
            var offers = new AcademyResearchOffers(f.sector);
            var first = offers.cards("A", f.guest);
            var second = offers.cards("B", f.guest);
            assertEquals(List.of("运行天体观测仪器", "运送科研队到前哨"), first.stream().map(CareerBoard.Card::title).toList());
            assertEquals(first, second);
            assertSame(observation, offers.accept(first.get(0), f.guest, "A"));
            f.register(observation, "A");
            assertNull(offers.accept(second.get(0), f.guest, "B"));
            assertSame(outpost, offers.accept(second.get(1), f.guest, "B"));
            f.register(outpost, "B");
            assertEquals(GACelestialObject.Stage.GO_TO_OBJECT, observation.getCurrentStage());
            assertEquals(GAOutpost.Stage.GO_TO_OUTPOST, outpost.getCurrentStage());
            assertTrue(hub.getOfferedMissions().isEmpty());
            var restored = new AcademyResearchOffers(f.sector);
            assertNull(restored.accept(second.get(1), f.guest, "C"));
            for (var mission : List.of(observation, outpost)) {
                assertSame(mission, f.global.get("$" + mission.getMissionId() + "_ref"));
                assertEquals(mission == observation ? "A" : "B", CareerBoard.table(f.save, "owners")
                        .get(NativeCareerMissions.savedIdentity(f.sector, mission)));
            }
        } finally {
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @Test
    void aDirectGuestIntroductionUnlocksTheSameNativeResearchBoardWhileTheHostTradesElsewhere() throws Exception {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(proxy(FactoryAPI.class, (method, args) -> method.equals("createMemory") ? memory(new HashMap<>()) : null));
        try {
            var f = new Fixture();
            var contact = f.sector.getImportantPeople().getPerson(People.SEBESTYEN);
            var hub = new BaseMissionHub(contact);
            contact.getMemoryWithoutUpdate().set(BaseMissionHub.KEY, hub);
            var offered = new GADeliverVIP();
            offered.setMissionId("gaVIP");
            offered.setStartingStage(GADeliverVIP.Stage.DELIVER_VIP);
            offered.setGlobalReference("$gaVIP_ref");
            offered.setCreditReward(8000);
            offered.setHub(hub);
            offered.setCreator(new BaseHubMissionCreator(f.spec("gaVIP", GADeliverVIP::new)));
            hub.getOfferedMissions().add(offered);
            var research = new AcademyResearchOffers(f.sector);
            assertTrue(research.cards("A", f.guest).isEmpty());

            var remote = proxy(SectorEntityToken.class, (method, args) -> null);
            f.hostView = proxy(InteractionDialogAPI.class, (method, args) -> method.equals("getInteractionTarget") ? remote : null);
            var story = f.story();
            var introduction = story.card("A", f.guest);
            assertTrue(story.execute("A", f.guest, introduction, "INTRO", f::register).contains("已接取"));
            story = f.story();
            var report = story.card("A", f.guest);
            assertNull(story.card("B", f.guest));
            assertTrue(story.execute("A", f.guest, report, "REPORT", f::register).contains("已与塞贝斯蒂安"));
            assertFalse(f.hiddenContact.get());
            assertTrue(f.characterMemory.getBoolean("$metSebestyen"));
            var first = research.cards("A", f.guest).get(0);
            assertEquals(first.id(), research.cards("B", f.guest).get(0).id());
            var accepted = new AcademyResearchFlow(f.sector, new CareerEntitlements(f.save, f.transfers, null),
                    new ResearchCustody(f.save), f.transfers, new AcademyResearchFlow.NativeMissions() {
                public String assign(BaseHubMission mission, String player) {
                    f.register(mission, player);
                    return NativeCareerMissions.savedIdentity(f.sector, mission);
                }
                public boolean owns(String id, String player) { return player.equals(CareerBoard.table(f.save, "owners").get(id)); }
                public void refreshAccepted(BaseHubMission mission, String player) { }
            });
            var stillOffered = accepted.cards("A", f.guest).stream().filter(card -> card.id().startsWith(AcademyResearchOffers.OFFER)).findFirst().orElseThrow();
            assertEquals("原生研究委托已接取", accepted.execute(AcademyResearchFlow.Operation.ACCEPT, "H", "A", stillOffered, f.guest));
            assertSame(offered, f.global.get("$gaVIP_ref"));
            assertEquals(GADeliverVIP.Stage.DELIVER_VIP, offered.getCurrentStage());
            assertTrue(hub.getOfferedMissions().isEmpty());
            assertTrue(f.sector.getIntelManager().getIntel().contains(offered));
            var restored = new AcademyResearchOffers(f.sector);
            assertNull(restored.accept(stillOffered, f.guest, "B"));
            String identity = NativeCareerMissions.savedIdentity(f.sector, offered);
            assertEquals("A", CareerBoard.table(f.save, "owners").get(identity));
            assertEquals(AcademyResearchOffers.REQUEST, restored.cards("B", f.guest).get(0).id());
        } finally {
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @Test
    void guestIntroductionAndBothChapterStartsUseOneSavedNativeMissionPerChapter() throws Exception {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        try {
            var fixture = new Fixture();
            var story = fixture.story();
            var offered = story.card("A", fixture.guest);
            assertNotNull(offered);
            assertNull(story.card("C", fixture.guest));
            assertTrue(story.execute("A", fixture.guest, offered, "INTRO", fixture::register).contains("已接取"));
            var intro = assertInstanceOf(GATalkToSebestyen.class, fixture.global.get("$gaTTS_ref"));
            assertEquals(GATalkToSebestyen.Stage.TALK_TO_SEBESTYEN, intro.getCurrentStage());
            assertTrue(fixture.characterMemory.getBoolean("$metBaird"));
            assertNull(story.card("B", fixture.guest));

            story = fixture.story();
            var report = story.card("A", fixture.guest);
            assertTrue(story.execute("A", fixture.guest, report, "REPORT", fixture::register).contains("已与塞贝斯蒂安"));
            assertTrue(intro.getResult().success);
            assertTrue(fixture.characterMemory.getBoolean("$metSebestyen"));
            assertEquals(1, fixture.transfers.pending("A").size());
            assertTrue(fixture.transfers.pending("B").isEmpty());

            fixture.global.set("$gaKA_missionCompleted", true);
            assertNull(story.card("A", fixture.guest));
            fixture.global.set("$gaFC_missionCompleted", true);
            var zig = story.card("B", fixture.guest);
            var race = story.card("A", fixture.guest);
            assertTrue(story.execute("B", fixture.guest, zig, "ZIGGURAT", fixture::register).contains("已接取"));
            assertEquals(GAProjectZiggurat.Stage.GET_KELISE_LEAD,
                    ((GAProjectZiggurat) fixture.global.get("$gaPZ_ref")).getCurrentStage());
            assertTrue(story.execute("A", fixture.guest, race, "ZIGGURAT", fixture::register).contains("变化"));
            fixture.global.set("$gaPZ_missionCompleted", true);
            fixture.global.set("$gaPZ_scannedZiggurat", true);
            story = fixture.story();
            var gates = story.card("A", fixture.guest);
            assertTrue(story.execute("A", fixture.guest, gates, "GATES", fixture::register).contains("已接取"));
            assertEquals(GAAtTheGates.Stage.TALK_TO_COUREUSE, ((GAAtTheGates) fixture.global.get("$gaATG_ref")).getCurrentStage());
            assertEquals(3, fixture.created.get());
            assertNull(fixture.story().card("B", fixture.guest));
        } finally {
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @ParameterizedTest @ValueSource(strings = {AcademyBairdFlow.PROBES, AcademyBairdFlow.FIKENHILD})
    void anAcademyRescueSummonsTheGuestToOneOriginalBairdChapterAndTwoFollowUps(String branch) throws Exception {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(bairdFactory());
        try {
            var f = new Fixture(true);
            f.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            f.characterMemory.set("$metBaird", true);
            f.characterMemory.set("$metSebestyen", true);
            var elsewhere = proxy(SectorEntityToken.class, (name, args) -> null);
            f.hostView = proxy(InteractionDialogAPI.class, (name, args) -> name.equals("getInteractionTarget") ? elsewhere : null);
            for (String seat : List.of("A", "B", "C")) CoopGuestMirrorHandle.publish(seat, f.guest);
            var authority = f.authority(f.transfers);
            authority.scan();
            assertTrue(authority.cards("A").stream().noneMatch(card -> card.choices().stream().anyMatch(choice -> "BAIRD".equals(choice.id()))));

            var rescue = new GATransverseJump();
            rescue.setMissionId("gaTJ");
            rescue.addSuccessStages(GATransverseJump.Stage.COMPLETED);
            rescue.setRepPersonChangesNone();
            rescue.setRepFactionChangesNone();
            rescue.beginStageTrigger(GATransverseJump.Stage.COMPLETED);
            rescue.triggerSetGlobalMemoryValuePermanent("$asebSayBairdWantsToTalk", true);
            rescue.endTrigger();
            rescue.connectWithGlobalFlag(GATransverseJump.Stage.RETURN_TO_ACADEMY, GATransverseJump.Stage.COMPLETED, "$gaTJ_completed");
            rescue.setCurrentStage(GATransverseJump.Stage.RETURN_TO_ACADEMY, null, null);
            f.global.set("$gaTJ_completed", true);
            rescue.checkStageChangesAndTriggers(null, null);
            assertTrue(rescue.getResult().success);
            assertEquals(GATransverseJump.Stage.COMPLETED, rescue.getCurrentStage());
            authority.scan();

            var first = f.choice(authority, "A", "BAIRD");
            var sameOffer = f.choice(authority, "B", "BAIRD");
            assertEquals(List.of("BAIRD"), first.choices().stream().map(CareerBoard.Choice::id).toList());
            assertTrue(authority.execute("A", first, "BAIRD").contains("已接取"));
            assertTrue(authority.execute("B", sameOffer, "BAIRD").contains("变化"));
            var intro = assertInstanceOf(GATalkToBaird.class, f.global.get("$gaTTB_ref"));
            String id = NativeCareerMissions.savedIdentity(f.sector, intro);
            assertTrue(f.global.getBoolean("$bairdWantsToTalk"));
            assertEquals(GATalkToBaird.Stage.TALK_TO_BAIRD, intro.getCurrentStage());
            assertTrue(new CoopBairdShuttleHeldElsewhere().execute("guard", null, List.of(), Map.of()));
            authority.scan();
            assertTrue(authority.execute("A", f.choice(authority, "A", AcademyBairdFlow.MEET), AcademyBairdFlow.MEET).contains("选择"));
            var restored = f.authority(new CareerTransfers(f.save, "room"));
            restored.scan();
            var choice = f.choice(restored, "A", branch);
            assertTrue(restored.execute("B", choice, branch).contains("变化"));
            assertTrue(restored.execute("C", choice, branch).contains("变化"));
            boolean duringCreation = AcademyBairdFlow.PROBES.equals(branch);
            if (duringCreation) f.interruptBeforeSpec = "gaFC";
            else {
                intro.beginStageTrigger(GATalkToBaird.Stage.COMPLETED);
                intro.triggerCustomAction(context -> {
                    f.visible.removeIf(nativeIntel -> nativeIntel == intro);
                    throw new IllegalStateException("interrupted after Baird's original completion left the visible Intel list");
                });
                intro.endTrigger();
            }
            assertThrows(IllegalStateException.class, () -> restored.execute("A", choice, branch));
            assertEquals(duringCreation ? GATalkToBaird.Stage.TALK_TO_BAIRD : GATalkToBaird.Stage.COMPLETED, intro.getCurrentStage());
            var originalArchive = assertInstanceOf(GAKallichore.class, f.global.get("$gaKA_ref"));
            if (duringCreation) assertNull(f.global.get("$gaFC_ref"));
            assertTrue(f.transfers.pending("A").isEmpty());
            var resumed = f.authority(new CareerTransfers(f.save, "room"));
            resumed.scan();
            resumed.scan();
            var archive = assertInstanceOf(GAKallichore.class, f.global.get("$gaKA_ref"));
            var coureuse = assertInstanceOf(GAFindingCoureuse.class, f.global.get("$gaFC_ref"));
            assertEquals(GATalkToBaird.Stage.COMPLETED, intro.getCurrentStage());
            assertSame(originalArchive, archive);
            assertEquals(GAKallichore.class, archive.getClass());
            assertEquals(GAFindingCoureuse.class, coureuse.getClass());
            assertEquals(GAKallichore.Stage.TALK_TO_ARROYO, archive.getCurrentStage());
            assertEquals(AcademyBairdFlow.PROBES.equals(branch) ? GAFindingCoureuse.Stage.FOLLOW_THE_EXPERIMENTS
                    : GAFindingCoureuse.Stage.INVESTIGATE_FIKENHILD, coureuse.getCurrentStage());
            assertTrue(archive.getData(GAKallichore.Stage.TALK_TO_ARROYO).important.stream()
                    .anyMatch(marker -> marker.person != null && People.ARROYO.equals(marker.person.getId())));
            assertEquals(3, coureuse.getData(GAFindingCoureuse.Stage.FOLLOW_THE_EXPERIMENTS).important.stream()
                    .filter(marker -> "$gaFC_probe".equals(marker.flag)).count());
            assertTrue(coureuse.getData(GAFindingCoureuse.Stage.INVESTIGATE_FIKENHILD).important.stream()
                    .anyMatch(marker -> marker.market != null && "fikenhild".equals(marker.market.getId())));
            assertEquals(3, f.created.get());
            assertEquals(1, f.transfers.pending("A").size());
            for (var other : List.of("H", "B", "C")) assertTrue(f.transfers.pending(other).isEmpty());
            for (var mission : List.of(archive, coureuse)) assertEquals("A", CareerBoard.table(f.save, "owners")
                    .get(NativeCareerMissions.savedIdentity(f.sector, mission)));
            var effect = f.transfers.pending("A").get(0);
            assertEquals(id + ".baird.story", effect.id());
            var guestSave = new HashMap<String, Object>();
            var storyPoints = new AtomicInteger(2);
            var stats = proxy(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "getStoryPoints" -> storyPoints.get();
                case "addStoryPoints" -> { storyPoints.addAndGet((int) args[0]); yield null; }
                default -> null;
            });
            var cargo = proxy(CargoAPI.class, (name, args) -> null);
            var fleetData = proxy(FleetDataAPI.class, (name, args) -> null);
            var recipient = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getCargo" -> cargo;
                case "getFleetData" -> fleetData;
                case "isAlive" -> true;
                default -> null;
            });
            var guestWorld = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> guestSave;
                case "getPlayerFleet" -> recipient;
                case "getPlayerStats" -> stats;
                default -> null;
            });
            Global.setSector(guestWorld);
            assertEquals("APPLIED", new CareerTransfers(guestSave, "A").apply("A", effect, recipient));
            assertEquals("APPLIED", new CareerTransfers(guestSave, "A").apply("A", effect, recipient));
            f.transfers.acknowledge("A", effect.id(), "APPLIED");
            assertEquals(3, storyPoints.get());
            Global.setSector(f.sector);
            resumed.scan();
            assertEquals(3, f.created.get());
            assertTrue(f.transfers.pending("A").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @Test
    void originalBarInvitationIsAcceptedOnceAndCompletesOnTheOriginalAcademyVisit() throws Exception {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        try {
            var fixture = new Fixture();
            fixture.global.set("$daysSinceStart", 181f);
            var story = fixture.story();
            var original = Map.<String,Object>of("academyInvitation", true, "dockMarket", "galatia_academy");
            story.observeBar("A", original);
            story.observeBar("B", original);
            var a = story.barCard("A", fixture.guest);
            var b = story.barCard("B", fixture.guest);
            assertNotNull(a);
            assertNotNull(b);
            assertNull(story.barCard("C", fixture.guest));
            assertTrue(story.acceptBar("A", fixture.guest, a, "ACCEPT", fixture::register).contains("已接下"));
            var invite = assertInstanceOf(GAIntro.class, fixture.global.get("$gaIntro_ref"));
            assertEquals(GAIntro.Stage.GO_TO_ACADEMY, invite.getCurrentStage());
            assertTrue(story.acceptBar("B", fixture.guest, b, "ACCEPT", fixture::register).contains("变化"));
            story = fixture.story();
            var firstVisit = story.card("A", fixture.guest);
            assertTrue(story.execute("A", fixture.guest, firstVisit, "INTRO", fixture::register).contains("已接取"));
            assertEquals(GAIntro.Stage.COMPLETED, invite.getCurrentStage());
            assertTrue(invite.getResult().success);
            assertEquals(2, fixture.created.get());
        } finally {
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @Test
    void onlyTheOriginalGuestHeldHullStartsTheHamatsuContractAndColdStartKeepsItsOwner() throws Exception {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        try {
            var fixture = new Fixture();
            var hull = proxy(ShipHullSpecAPI.class, (name, args) -> name.equals("getBaseHullId") ? "venture" : null);
            var fleetMember = proxy(FleetMemberAPI.class, (name, args) -> switch (name) {
                case "getId" -> "guest-fleet-member";
                case "getHullSpec" -> hull;
                default -> null;
            });
            var fleetData = proxy(FleetDataAPI.class,
                    (name, args) -> name.equals("getMembersListCopy") ? List.of(fleetMember) : null);
            var mirror = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> fixture.guest.getContainingLocation();
                case "getFleetData" -> fleetData;
                default -> null;
            });
            var adapter = new HamatsuReturn(fixture.sector, "H", fixture.transfers, (player, market) -> true);
            CoopGuestMirrorHandle.publish("A", mirror, Map.of(fleetMember.getId(), "a-same-hull-with-another-serial"));
            adapter.resumeGuestPickup(fixture.missions, player -> true, fixture::register);
            assertNull(fixture.global.get("$gaRH_ref"));
            CoopGuestMirrorHandle.publish("A", mirror, Map.of(fleetMember.getId(), "hamatsu"));
            adapter.resumeGuestPickup(fixture.missions, player -> false, fixture::register);
            assertNull(fixture.global.get("$gaRH_ref"));
            adapter.resumeGuestPickup(fixture.missions, player -> "A".equals(player), fixture::register);
            var accepted = assertInstanceOf(GAReturnHamatsu.class, fixture.global.get("$gaRH_ref"));
            assertEquals(GAReturnHamatsu.Stage.RETURN_HAMATSU, accepted.getCurrentStage());
            String id = NativeCareerMissions.savedIdentity(fixture.sector, accepted);
            assertEquals("A", CareerBoard.table(fixture.save, "owners").get(id));
            var restored = new HamatsuReturn(fixture.sector, "H", new CareerTransfers(fixture.save, "room"), (player, market) -> true);
            restored.resumeGuestPickup(fixture.missions, player -> true, fixture::register);
            assertSame(accepted, fixture.global.get("$gaRH_ref"));
            assertEquals(1, fixture.created.get());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @Test
    void oneGuestCanRecoverTheSurveyCoreAndRedeemTheOriginalMissionAfterColdReload() throws Exception {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        try {
            var fixture = new Fixture();
            var survey = new AcademySurveyIntroduction(fixture.sector, fixture.transfers, (player, port) -> true);
            for (String player : List.of("A", "B")) {
                String target = "A".equals(player) ? "survey-planet" : "other-survey-planet";
                var stage = proxy(OptionPanelAPI.class, (method, args) -> method.equals("hasOption") && "gaIntro2_leaveWithCore".equals(args[0]));
                var interaction = proxy(InteractionDialogAPI.class, (method, args) -> switch (method) {
                    case "getOptionPanel" -> stage;
                    case "getInteractionTarget" -> fixture.sector.getEntityById(target);
                    default -> null;
                });
                var captured = new HashMap<String, Object>();
                AcademySurveyIntroduction.advertise(interaction, captured);
                assertEquals(target, captured.get("academySurveySignal"));
                survey.observe(player, captured);
            }
            var first = survey.cards("A", fixture.guest).get(0);
            var race = survey.cards("B", fixture.guest).get(0);
            assertTrue(survey.execute("A", fixture.guest, first, "RECOVER_SURVEY_CORE", fixture::register).contains("已回收"));
            assertTrue(survey.execute("B", fixture.guest, race, "RECOVER_SURVEY_CORE", fixture::register).contains("变化"));
            var mission = assertInstanceOf(GAIntro2.class, fixture.global.get("$gaIntro2_ref"));
            assertEquals(GAIntro2.Stage.GO_TO_ACADEMY, mission.getCurrentStage());
            var academyFlags = fixture.sector.getEntityById(AcademyMainStory.STATION).getMarket().getMemoryWithoutUpdate();
            assertFalse(academyFlags.getBoolean("$gaIntro2_returnHere"));
            academyFlags.set("$gaIntro2_returnHere", true);
            var reopened = new AcademySurveyIntroduction(fixture.sector, fixture.transfers, (player, port) -> true);
            String id = NativeCareerMissions.savedIdentity(fixture.sector, mission);
            reopened.resume(id, mission);
            assertFalse(academyFlags.getBoolean("$gaIntro2_returnHere"));
            assertEquals(GAIntro2.Stage.GO_TO_ACADEMY, mission.getCurrentStage());
            for (String denied : List.of("H", "B", "C")) assertTrue(reopened.cards(denied, fixture.guest).isEmpty());
            var delivery = reopened.cards("A", fixture.guest).get(0);
            assertTrue(reopened.execute("A", fixture.guest, delivery, AcademySurveyIntroduction.RETURN, fixture::register)
                    .contains("原版核心已归还"));
            assertEquals(GAIntro2.Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(mission.getResult().success);
            assertEquals(List.of(18000), fixture.transfers.pending("A").stream().map(CareerTransfers.Effect::quantity).toList());
            var effect = fixture.transfers.pending("A").get(0);
            var balance = new MutableValue(0);
            var cargo = proxy(CargoAPI.class, (method, args) -> method.equals("getCredits") ? balance : null);
            var recipientFleet = proxy(CampaignFleetAPI.class, (method, args) -> method.equals("getCargo") ? cargo : null);
            var guestSave = new HashMap<String, Object>();
            var recipient = new CareerTransfers(guestSave, "room-A");
            for (String denied : List.of("H", "B", "C")) {
                assertTrue(fixture.transfers.pending(denied).isEmpty());
                assertEquals("REFUSED", recipient.apply(denied, effect, recipientFleet));
            }
            assertEquals("APPLIED", recipient.apply("A", effect, recipientFleet));
            assertEquals("APPLIED", new CareerTransfers(guestSave, "room-A").apply("A", effect, recipientFleet));
            assertEquals(18000f, balance.get());
            fixture.transfers.acknowledge("A", effect.id(), "APPLIED");
            reopened.resume(id, mission);
            assertTrue(fixture.transfers.pending("A").isEmpty());
            assertTrue(reopened.cards("A", fixture.guest).isEmpty());
        } finally {
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    static FactoryAPI bairdFactory() {
        return proxy(FactoryAPI.class, (method, args) -> switch (method) {
            case "createMemory" -> memory(new HashMap<>());
            case "createCircularOrbit", "createCircularOrbitWithSpin" -> proxy(OrbitAPI.class, (name, values) ->
                    "getFocus".equals(name) ? args[0] : null);
            default -> null;
        });
    }

    @Test void v05StationOnlyIntroductionIsOwnerBoundAndEndsOnEitherChoice() throws Exception {
        var prev=Global.getSector();
        var prevFactory=Global.getFactory();
        var prevSettings=Global.getSettings();
        try {
            Global.setFactory(bairdFactory());
            for (String choice : List.of("INTRO","INTRO_DECLINE")) {
                var f=new Fixture(true,true);
                var station=f.sector.getEntityById(AcademyMainStory.STATION);
                assertNull(f.sector.getEconomy().getMarket("ga_market"));
                f.position("A",station,"ga_market");
                var fleet=CoopGuestMirrorHandle.current("A");
                var story=new AcademyMainStory(f.sector,f.transfers,(actor,port)->
                        actor.equals("A") && port.equals(f.berths.get(actor)));
                assertNull(story.card("B",fleet));
                var offer=story.card("A",fleet);
                assertNotNull(offer);
                f.berths.clear();
                assertNull(story.card("A",fleet));
                assertTrue(story.execute("A",fleet,offer,choice,f::register).contains("已变化"));
                assertFalse(f.global.contains("$gaTTS_ref"));
                f.berths.put("A","ga_market");
                assertTrue(story.execute("A",fleet,offer,choice,f::register).contains("已接取"));
                var mission=assertInstanceOf(GATalkToSebestyen.class,f.global.get("$gaTTS_ref"));
                assertTrue(station.getMemoryWithoutUpdate().getBoolean(choice.equals("INTRO")?"$acceptedProvost":"$declinedProvost"));
                assertTrue(story.execute("A",fleet,offer,choice,f::register).contains("已变化"));
                assertSame(mission,f.global.get("$gaTTS_ref"));
                var report=story.card("A",fleet);
                assertNotNull(report,"canonical detached Academy blocks its own follow-up");
                assertEquals(List.of("REPORT"),report.choices().stream().map(CareerBoard.Choice::id).toList());
                f.berths.put("B","ga_market");
                assertNull(story.card("B",fleet),"never borrow the owner invitation");
                f.save.put(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign-a");
                var view=new java.util.LinkedHashMap<String,Object>();
                AcademyReception.snapshot(f.sector,"B",view);
                assertTrue(view.isEmpty());
                AcademyReception.snapshot(f.sector,"A",view);
                assertFalse(view.isEmpty(),"native authority must have a visible contact and authenticated owner");
                var guest=new Fixture(true,true);
                guest.save.put(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign-b");
                AcademyReception.apply(guest.sector,"A",view);
                assertTrue(guest.hiddenContact.get());
                guest.save.put(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign-a");
                AcademyReception.apply(guest.sector,"B",view);
                assertTrue(guest.hiddenContact.get());
                AcademyReception.apply(guest.sector,"A",view);
                assertFalse(guest.hiddenContact.get());
                AcademyReception.apply(guest.sector,"A",view);
                assertFalse(guest.global.contains("$gaTTS_ref"),"never start a second local mission");
                assertTrue(guest.missions.isEmpty());
                System.out.println("V05 "+choice+" standalone=ga_market actor=A staleDock=refused delegated=gaTTS repeated=0");
            }
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(prev);Global.setFactory(prevFactory);Global.setSettings(prevSettings);
        }
    }

    @Test void v05MissingAndDisconnectedCardsLeaveThroughOriginalOption() throws Exception {
        var prev=Global.getSector();
        try {
            Global.setSector(null);
            for (var option : List.of("gaMeetingAccept","gaMeetingDecline")) {
                var buttons=new java.util.ArrayList<>(List.of("gaMeetingAccept","gaMeetingDecline"));
                var panel=proxy(OptionPanelAPI.class,(method,args)->{
                    if (method.equals("clearOptions")) buttons.clear();
                    if (method.equals("addOption")) buttons.add((String)args[1]);
                    return null;
                });
                var text=proxy(com.fs.starfarer.api.campaign.TextPanelAPI.class,(method,args)->null);
                var dialog=proxy(InteractionDialogAPI.class,(method,args)->switch(method){
                    case "getOptionPanel" -> panel;
                    case "getTextPanel" -> text;
                    default -> null;
                });
                var command=new com.fs.starfarer.api.impl.campaign.rulecmd.CoopAcademyContactMenu();
                var local=memory(new HashMap<>(Map.of("$option",option)));
                for (var action:List.of("matches","select"))
                    assertTrue(command.execute("coopAcademyContactChoice",dialog,
                            com.fs.starfarer.api.util.Misc.tokenize(action),Map.of("local",local)));
                assertEquals(List.of("gaMeetingEnd"),buttons);
                buttons.add(option);
                CareerChannel.ensureAcademyChapterExit(dialog,option.endsWith("Accept")?"INTRO":"INTRO_DECLINE");
                assertEquals(List.of("gaMeetingEnd"),buttons);
            }
        } finally { Global.setSector(prev); }
    }

    static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final List<IntelInfoPlugin> visible = new ArrayList<>();
        final List<com.fs.starfarer.api.EveryFrameScript> scripts = new ArrayList<>();
        final SectorAPI engine = CareerEngineFixture.sector(save, visible);
        final Map<String, IntelInfoPlugin> missions = new LinkedHashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI global = engine.getMemoryWithoutUpdate();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI characterMemory = memory(new HashMap<>());
        final CareerTransfers transfers = new CareerTransfers(save, "room");
        final AtomicInteger created = new AtomicInteger();
        final AtomicBoolean hiddenContact = new AtomicBoolean(true);
        final BairdSites sites = new BairdSites();
        final Map<String, String> berths = new HashMap<>();
        final Map<String, Integer> fleetPoints = new HashMap<>();
        final Map<String, PersonMissionSpec> specs = new HashMap<>();
        final AtomicInteger requests = new AtomicInteger();
        final AtomicLong campaignDay = new AtomicLong();
        final SectorAPI sector;
        final CampaignFleetAPI guest;
        InteractionDialogAPI hostView;
        String interruptBeforeSpec = "";
        boolean trackedBerths;
        boolean nativeChapters;

        Fixture() throws Exception { this(false); }

        Fixture(boolean nativeBairdSites) throws Exception { this(nativeBairdSites,false); }
        Fixture(boolean nativeBairdSites,boolean detached) throws Exception {
            save.put(NativeCareerMissions.REFERENCES, missions);
            var location = proxy(LocationAPI.class, (name, args) -> "getFleets".equals(name) ? List.of() : null);
            var geography = sites;
            guest = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getStarSystem" -> geography.academySystem;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
            var marketMemory = memory(new HashMap<>());
            var listing = proxy(CommDirectoryEntryAPI.class, (method, args) -> switch (method) {
                case "isHidden" -> hiddenContact.get();
                case "setHidden" -> { hiddenContact.set((boolean) args[0]); yield null; }
                default -> null;
            });
            var directory = proxy(CommDirectoryAPI.class, (method, args) -> method.equals("getEntryForPerson") ? listing : null);
            var markets = new MarketAPI[1];
            var station = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId" -> AcademyMainStory.STATION;
                case "isAlive" -> true;
                case "getName" -> "Galatia Academy";
                case "getMarket" -> markets[0];
                case "getStarSystem" -> geography.academySystem;
                case "getMemoryWithoutUpdate", "getMemory" -> marketMemory;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "getLocationInHyperspace" -> geography.academySystem.getLocation();
                default -> null;
            });
            var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId" -> nativeBairdSites ? "ga_market" : "galatia_academy";
                case "getName" -> "Galatia Academy";
                case "getMemoryWithoutUpdate", "getMemory" -> marketMemory;
                case "getPrimaryEntity" -> station;
                case "getPeopleCopy" -> geography.postholders.getOrDefault(nativeBairdSites ? "ga_market" : "galatia_academy", List.of());
                case "getCommDirectory" -> directory;
                case "getStarSystem" -> geography.academySystem;
                case "isInEconomy" -> !detached;
                default -> null;
            });
            markets[0] = market;
            var planet = proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> "survey-planet";
                case "getMarket" -> market;
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
            var otherPlanet = proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> "other-survey-planet";
                case "getMarket" -> market;
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f(200, 0);
                default -> null;
            });
            var faction = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? "independent" : null);
            var baird = person(People.BAIRD, faction, market);
            var sebestyen = person(People.SEBESTYEN, faction, market);
            var callisto = person(People.IBRAHIM, faction, market);
            var officers = new HashMap<>(Map.of(People.BAIRD, baird, People.SEBESTYEN, sebestyen, People.IBRAHIM, callisto));
            if (nativeBairdSites) {
                for (var entry : Map.of(People.ARROYO, "eochu_bres", People.GARGOYLE, "port_tse", People.CLONE_LOKE, "new_maxios",
                        People.COUREUSE, "laicaille_habitat", People.SIYAVONG, "fikenhild", People.ZAL, "fikenhild",
                        People.LAICAILLE_ARCHON, "laicaille_habitat", "cavin_pharoh", "fikenhild").entrySet()) {
                    officers.put(entry.getKey(), person(entry.getKey(), faction, geography.port(entry.getValue())));
                }
            }
            var people = proxy(ImportantPeopleAPI.class, (name, args) -> switch (name) {
                case "getPerson" -> officers.getOrDefault(args[0], geography.chapterPeople.get(args[0]));
                case "getData" -> proxy(ImportantPeopleAPI.PersonDataAPI.class,
                        (method, values) -> method.equals("getPerson")
                                ? officers.getOrDefault(args[0], geography.chapterPeople.get(args[0])) : null);
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (name, args) -> switch (name) {
                case "getMarket" -> detached ? null : nativeBairdSites && !market.getId().equals(args[0]) ? geography.port((String) args[0]) : market;
                case "getMarkets" -> {
                    var ports = new ArrayList<>(geography.markets.values());
                    ports.add(market);
                    yield ports.stream().filter(port -> port.getPrimaryEntity().getContainingLocation() == args[0]).toList();
                }
                case "getMarketsCopy" -> {
                    if (!nativeChapters) yield List.of(market);
                    var ports = new ArrayList<>(geography.markets.values());
                    ports.add(market);
                    yield ports;
                }
                default -> null;
            });
            var character = proxy(CharacterDataAPI.class, (name, args) -> name.startsWith("getMemory") ? characterMemory : null);
            var clock = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
                case "getTimestamp" -> campaignDay.get();
                case "getElapsedDaysSince" -> (float) (campaignDay.get() - (long) args[0]);
                default -> null;
            });
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getEntityById" -> AcademyMainStory.STATION.equals(args[0]) ? station
                        : "survey-planet".equals(args[0]) ? planet : "other-survey-planet".equals(args[0]) ? otherPlanet
                        : nativeBairdSites ? geography.entity((String) args[0]) : null;
                case "getEconomy" -> economy;
                case "getFaction" -> geography.faction;
                case "getPlayerFleet" -> nativeBairdSites ? geography.host : null;
                case "getHyperspace" -> geography.hyper;
                case "getAllLocations" -> List.of(geography.hyper, geography.academySystem, geography.gargoyleSystem);
                case "getStarSystem" -> !nativeBairdSites ? null : geography.systems.getOrDefault(args[0], geography.investigationSystem);
                case "getStarSystems" -> nativeBairdSites ? List.of(geography.investigationSystem) : List.of();
                case "getCharacterData" -> character;
                case "getImportantPeople" -> people;
                case "getMemoryWithoutUpdate", "getMemory" -> global;
                case "getPersistentData" -> save;
                case "getIntelManager" -> engine.getIntelManager();
                case "getListenerManager" -> engine.getListenerManager();
                case "getCampaignUI" -> proxy(CampaignUIAPI.class, (method, values) -> method.equals("getCurrentInteractionDialog") ? hostView : null);
                case "getClock" -> clock;
                case "getScripts" -> scripts;
                case "hasScript" -> scripts.stream().anyMatch(((Class<?>) args[0])::isInstance);
                case "addScript" -> { scripts.add((com.fs.starfarer.api.EveryFrameScript) args[0]); yield null; }
                case "removeScript" -> { scripts.remove(args[0]); yield null; }
                default -> null;
            });
            Global.setSector(sector);
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getColor" -> Color.WHITE;
                case "getUnitsPerLightYear", "getFloat" -> 10_000f;
                case "getMissionSpec" -> specs.get(args[0]);
                case "getBonusXP" -> nativeChapters && "gaPZSellFakes3".equals(args[0]) ? 1f : 0f;
                case "getLevelupPlugin" -> nativeChapters ? proxy(LevelupPlugin.class, (method, values) ->
                        "getMaxLevel".equals(method) ? 15 : null) : null;
                case "getAllBarEventSpecs", "getAllMissionSpecs" -> new ArrayList<>();
                default -> null;
            }));
            new BarEventManager();
            specs.put("gaIntro", spec("gaIntro", GAIntro::new));
            specs.put("gaIntro2", spec("gaIntro2", GAIntro2::new));
            specs.put("gaRH", spec("gaRH", GAReturnHamatsu::new));
            specs.put("gaTTS", spec("gaTTS", GATalkToSebestyen::new));
            specs.put("gaTTB", spec("gaTTB", GATalkToBaird::new));
            specs.put("gaKA", nativeBairdSites ? spec("gaKA", GAKallichore::new) : spec("gaKA", () -> new GAKallichore() {
                @Override protected boolean create(MarketAPI port, boolean bar) {
                    setStartingStage(Stage.TALK_TO_ARROYO);
                    return setGlobalReference("$gaKA_ref");
                }
            }));
            specs.put("gaFC", nativeBairdSites ? spec("gaFC", GAFindingCoureuse::new) : spec("gaFC", () -> new GAFindingCoureuse() {
                @Override protected boolean create(MarketAPI port, boolean bar) {
                    setStartingStage(Stage.CHOOSE_PATH);
                    connectWithGlobalFlag(Stage.CHOOSE_PATH, Stage.FOLLOW_THE_EXPERIMENTS, "$gaFC_pickedBranchProbes");
                    connectWithGlobalFlag(Stage.CHOOSE_PATH, Stage.INVESTIGATE_FIKENHILD, "$gaFC_pickedBranchFikenhild");
                    return setGlobalReference("$gaFC_ref");
                }
            }));
            specs.put("gaPZ", spec("gaPZ", () -> new GAProjectZiggurat() {
                @Override protected boolean create(MarketAPI port, boolean bar) {
                    setStartingStage(Stage.GET_KELISE_LEAD);
                    return setGlobalReference("$gaPZ_ref");
                }
            }));
            specs.put("gaATG", spec("gaATG", () -> new GAAtTheGates() {
                @Override protected boolean create(MarketAPI port, boolean bar) {
                    setStartingStage(Stage.TALK_TO_COUREUSE);
                    return setGlobalReference("$gaATG_ref");
                }
            }));
        }

        void enableNativeChapterStarts() throws Exception {
            nativeChapters = true;
            specs.put("gaPZ", spec("gaPZ", GAProjectZiggurat::new));
            specs.put("gaATG", spec("gaATG", GAAtTheGates::new));
            var people = new HashMap<String, PersonAPI>();
            for (var entry : Map.of(People.HORUS_YARIBAY, "kazeron", People.DAUD, "chicomoztoc", People.KANTA,
                    "kantas_den", People.COTTON, "epiphany").entrySet()) {
                people.put(entry.getKey(), person(entry.getKey(), sites.faction, sites.port(entry.getValue())));
            }
            sites.chapterPeople.putAll(people);
            sector.getImportantPeople().getPerson(People.IBRAHIM).setMarket(sites.port("agreus"));
            sites.postholders.put("culann", List.of(official("culann-admin", "culann", Ranks.POST_ADMINISTRATOR)));
            var cydonia = official(People.CYDONIA, "kantas_den", Ranks.POST_STATION_COMMANDER);
            sites.chapterPeople.put(People.CYDONIA, cydonia);
            sites.postholders.put("kantas_den", List.of(people.get(People.KANTA), cydonia));
            sites.entity("magec-stock-gate").addTag(Tags.GATE);
            sites.entity("galatia-stock-gate").addTag(Tags.GATE);
            sites.addRuinsPlanet();
        }

        void addNativePirateContact() {
            var market = sites.port("donn");
            sites.postholders.put(market.getId(), List.of(official("donn-portmaster", "donn", Ranks.POST_PORTMASTER)));
        }

        private PersonAPI official(String id, String port, String post) {
            var flags = memory(new HashMap<>());
            return proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getPostId" -> post;
                case "getMarket" -> sites.port(port);
                case "getFaction" -> sites.faction;
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
        }

        SectorEntityToken enableNativeBlackSite(CampaignFleetAPI fleet) {
            var site = sites.entity("alpha-site-center");
            site.getStarSystem().addEntity(fleet);
            var flags = memory(new HashMap<>());
            var well = proxy(NascentGravityWellAPI.class, (method, args) -> switch (method) {
                case "getId", "getName" -> "stock-black-site-well";
                case "getTarget" -> site;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f(60_000, 0);
                case "isAlive" -> true;
                case "getContainingLocation" -> sites.hyper;
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            global.set(TTBlackSite.NASCENT_WELL_KEY, well);
            return well;
        }

        private PersonMissionSpec spec(String id, Supplier<HubMission> generator) throws Exception {
            return new PersonMissionSpec(new JSONObject().put("mission id", id).put("plugin", "fixture")) {
                @Override public HubMission createMission() {
                    if (id.equals(interruptBeforeSpec)) {
                        interruptBeforeSpec = "";
                        throw new IllegalStateException("interrupted before the next native mission was created");
                    }
                    created.incrementAndGet();
                    var mission = generator.get();
                    mission.setMissionId(id);
                    return mission;
                }
            };
        }

        private static PersonAPI person(String id, FactionAPI faction, MarketAPI market) {
            var mem = memory(new HashMap<>());
            var workplace = new AtomicReference<>(market);
            var fullName = new FullName(id, "Academy", FullName.Gender.ANY);
            var relation = proxy(RelationshipAPI.class, (name, args) -> null);
            return proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getId", "getNameString" -> id;
                case "getName" -> fullName;
                case "getGender" -> FullName.Gender.ANY;
                case "getMemoryWithoutUpdate" -> mem;
                case "getMarket" -> workplace.get();
                case "setMarket" -> { workplace.set((MarketAPI) args[0]); yield null; }
                case "getFaction" -> faction;
                case "getImportance" -> PersonImportance.HIGH;
                case "getRelToPlayer" -> relation;
                default -> null;
            });
        }

        AcademyMainStory story() { return new AcademyMainStory(sector, transfers, (actor, market) -> !actor.equals("C")); }
        NativeCareerMissions authority(CareerTransfers ledger) {
            return new NativeCareerMissions(sector, "H", List.of("A", "B", "C")::contains, () -> 10L, () -> 5L,
                    ledger, new CareerEntitlements(save, ledger, null), (actor, market) -> trackedBerths
                        ? market.equals(berths.get(actor)) : "A".equals(actor) || "B".equals(actor));
        }
        void position(String actor, SectorEntityToken site, String berth) {
            trackedBerths = true;
            berths.put(actor, berth);
            var flags = memory(new HashMap<>());
            CoopGuestMirrorHandle.publish(actor, proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getFleetPoints" -> fleetPoints.getOrDefault(actor, 0);
                case "getId", "getName" -> "actor-" + actor;
                case "getMemoryWithoutUpdate" -> flags;
                case "getContainingLocation" -> site.getContainingLocation();
                case "getStarSystem" -> site.getStarSystem();
                case "getLocation" -> new Vector2f(site.getLocation());
                case "getLocationInHyperspace" -> site.getLocationInHyperspace();
                case "isInHyperspace" -> site.getContainingLocation() == sites.hyper;
                case "getVisibilityLevelTo" -> SectorEntityToken.VisibilityLevel.COMPOSITION_DETAILS;
                default -> null;
            }));
        }
        CareerBoard.Card card(NativeCareerMissions authority, String actor, String id) {
            return authority.cards(actor).stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
        }
        void withoutChoice(NativeCareerMissions authority, String actor, String id, String choice) {
            assertTrue(card(authority, actor, id).choices().stream().noneMatch(option -> choice.equals(option.id())));
        }
        CareerBoard board(NativeCareerMissions authority) {
            return new CareerBoard(save, new CareerBoard.Actions() {
                @Override public List<CareerBoard.Card> view(String seat) { return authority.cards(seat); }
                @Override public String execute(String seat, CareerBoard.Card entry, String action) {
                    return authority.execute(seat, entry, action);
                }
            });
        }
        void perform(NativeCareerMissions authority, String actor, CareerBoard.Card card, String choice, String outcome) {
            assertTrue(card.choices().stream().anyMatch(option -> choice.equals(option.id())), actor + " missing " + choice);
            var board = board(authority);
            String request = "academy-round-" + requests.incrementAndGet();
            String reply = board.apply(actor, request, card.id(), card.revision(), choice);
            assertTrue(reply.contains(outcome), reply);
            assertEquals(reply, board.apply(actor, request, card.id(), card.revision(), choice));
        }
        CareerBoard.Card choice(NativeCareerMissions authority, String actor, String choice) {
            return authority.cards(actor).stream().filter(row -> row.choices().stream().anyMatch(option -> choice.equals(option.id())))
                    .findFirst().orElseThrow(() -> new AssertionError(actor + " missing " + choice));
        }
        void register(HubMission mission, String actor) {
            String previous = NativeCareerMissions.savedIdentity(sector, mission);
            String id = previous == null ? UUID.randomUUID().toString() : previous;
            missions.put(id, (IntelInfoPlugin) mission);
            CareerBoard.table(save, "owners").putIfAbsent(id, actor);
        }
    }

    static final class ArchiveSeat {
        final Map<String, Object> saved = new HashMap<>();
        final MemoryAPI personal = memory(new HashMap<>());
        final MutableValue credits = new MutableValue(0f);
        final AtomicInteger points = new AtomicInteger(5);
        final AtomicLong bonusXp = new AtomicLong();
        final AtomicLong deferredXp = new AtomicLong();
        final Map<String, Float> reputation = new LinkedHashMap<>();
        final List<CampaignFleetAPI> nearby = new ArrayList<>();
        final CampaignFleetAPI fleet;
        final SectorAPI world;
        final Fixture host;

        ArchiveSeat(Fixture host) {
            this.host = host;
            var stats = proxy(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "isPlayerStats" -> true;
                case "getStoryPoints" -> points.get();
                case "getLevel" -> 10;
                case "getBonusXp" -> bonusXp.get();
                case "getDeferredBonusXp" -> deferredXp.get();
                case "getTotalBonusAndDeferredXPForStoryPoint" -> 1600L;
                case "getBonusXPForSpendingStoryPointBeforeSpendingIt" -> 500L;
                case "addStoryPoints" -> { points.addAndGet((Integer) args[0]); yield null; }
                case "spendStoryPoints" -> {
                    points.addAndGet(-(Integer) args[0]);
                    if (args.length > 4 && args[4] instanceof Float fraction) {
                        bonusXp.addAndGet(Math.round(500f * fraction));
                        deferredXp.addAndGet(Math.round(1100f * fraction));
                    }
                    yield null;
                }
                default -> null;
            });
            var location = proxy(LocationAPI.class, (name, args) -> switch (name) {
                case "getFleets" -> nearby;
                case "getId", "getName" -> "Hyperspace";
                default -> null;
            });
            var cargo = proxy(CargoAPI.class, (name, args) -> "getCredits".equals(name) ? credits : null);
            var data = proxy(FleetDataAPI.class, (name, args) -> null);
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getLocation" -> new Vector2f();
                case "getContainingLocation" -> location;
                case "getMemoryWithoutUpdate" -> personal;
                case "getFleetData" -> data;
                case "getCargo" -> cargo;
                default -> null;
            });
            nearby.add(fleet);
            var localPeople = new HashMap<String, PersonAPI>();
            var playerFaction = proxy(FactionAPI.class, (name, args) -> "getRelationship".equals(name)
                    ? reputation.getOrDefault((String) args[0], 0f) : null);
            var people = host.sector.getImportantPeople();
            var localContacts = proxy(ImportantPeopleAPI.class, (name, args) -> {
                if (!"getPerson".equals(name)) return null;
                var original = people.getPerson((String) args[0]);
                if (original == null) return null;
                return localPeople.computeIfAbsent(original.getId(), id -> proxy(PersonAPI.class, (method, values) -> switch (method) {
                    case "getId" -> id;
                    case "getFaction" -> original.getFaction();
                    case "getMarket" -> original.getMarket();
                    case "getRelToPlayer" -> proxy(RelationshipAPI.class, (access, ignored) ->
                            "getRel".equals(access) ? reputation.getOrDefault(id, 0f) : null);
                    default -> null;
                }));
            });
            world = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> fleet;
                case "getPlayerStats" -> stats;
                case "getPlayerMemoryWithoutUpdate" -> personal;
                case "getPersistentData" -> saved;
                case "getEconomy" -> host.sector.getEconomy();
                case "getImportantPeople" -> host.nativeChapters ? localContacts : people;
                case "getPlayerFaction" -> playerFaction;
                case "getFaction" -> host.sector.getImportantPeople().getPerson(People.BAIRD).getFaction();
                case "adjustPlayerReputation" -> {
                    var envelope = (RepActionEnvelope) args[0];
                    float delta = envelope.param instanceof CustomRepImpact impact
                            ? impact.delta : ((MissionCompletionRep) envelope.param).successDelta;
                    String target = args[1] instanceof PersonAPI contact ? contact.getId() : (String) args[1];
                    reputation.merge(target, delta, Float::sum);
                    yield new ReputationAdjustmentResult(delta);
                }
                default -> null;
            });
        }

        void contact(CampaignFleetAPI contact) {
            contact.setContainingLocation(fleet.getContainingLocation());
            nearby.add(contact);
        }

        String apply(String player, CareerTransfers.Effect effect) {
            Global.setSector(world);
            try {
                return new CareerTransfers(saved, "room").apply(player, effect, fleet);
            } finally {
                Global.setSector(host.sector);
            }
        }
    }

    static final class ArchivePatrol {
        final MemoryAPI flags = memory(new HashMap<>());
        final Vector2f position = new Vector2f();
        final List<FleetAssignment> history = new ArrayList<>();
        final CampaignFleetAPI api;
        final FleetAssignmentDataAPI order;
        LocationAPI location;
        SectorEntityToken target;
        FleetAssignment assignment;
        float duration;
        float elapsed;
        boolean alive = true;
        String factionId = "hegemony";
        FleetMemberAPI flagship;

        ArchivePatrol(String id) {
            var ai = proxy(CampaignFleetAIAPI.class, (name, args) -> null);
            var members = proxy(FleetDataAPI.class, (name, args) -> "getMembersListCopy".equals(name)
                    ? flagship == null ? List.of() : List.of(flagship) : null);
            var faction = proxy(FactionAPI.class, (name, args) -> "getId".equals(name) ? factionId : null);
            order = proxy(FleetAssignmentDataAPI.class, (name, args) -> switch (name) {
                case "getAssignment" -> assignment;
                case "getTarget" -> target;
                case "getElapsedDays" -> elapsed;
                case "getMaxDurationInDays" -> duration;
                default -> null;
            });
            api = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getAI" -> ai;
                case "getFaction" -> faction;
                case "setFaction" -> { factionId = (String) args[0]; yield null; }
                case "getFleetData" -> members;
                case "getFlagship" -> flagship;
                case "getLocation", "getLocationInHyperspace" -> position;
                case "getContainingLocation" -> location;
                case "setLocation" -> { position.set((float) args[0], (float) args[1]); yield null; }
                case "setContainingLocation" -> { location = (LocationAPI) args[0]; yield null; }
                case "isAlive" -> alive;
                case "isVisibleToPlayerFleet" -> true;
                case "despawn" -> { alive = false; yield null; }
                case "getMemoryWithoutUpdate", "getMemory" -> flags;
                case "getCurrentAssignment" -> assignment == null ? null : order;
                case "addAssignment", "addAssignmentAtStart" -> {
                    assignment = (FleetAssignment) args[0];
                    target = (SectorEntityToken) args[1];
                    duration = (float) args[2];
                    elapsed = 0f;
                    history.add(assignment);
                    yield null;
                }
                case "clearAssignments", "removeFirstAssignment" -> { assignment = null; yield null; }
                default -> null;
            });
        }
    }

    static final class BairdSites {
        final Map<String, SectorEntityToken> entities = new HashMap<>();
        final Map<String, MarketAPI> markets = new HashMap<>();
        final Map<String, StarSystemAPI> systems = new HashMap<>();
        final Map<String, PersonAPI> chapterPeople = new HashMap<>();
        final Map<String, List<PersonAPI>> postholders = new HashMap<>();
        final Set<String> playerColonies = new java.util.HashSet<>();
        final Map<StarSystemAPI, PlanetAPI> ruinsPlanets = new HashMap<>();
        final Map<StarSystemAPI, List<CampaignFleetAPI>> localFleets = new HashMap<>();
        final Map<StarSystemAPI, List<com.fs.starfarer.api.EveryFrameScript>> locationScripts = new HashMap<>();
        final Map<String, com.fs.starfarer.api.campaign.CustomCampaignEntityPlugin> entityPlugins = new HashMap<>();
        final List<CampaignFleetAPI> hyperFleets = new ArrayList<>();
        final LocationAPI hyper;
        final AtomicInteger probes = new AtomicInteger();
        final StarSystemAPI academySystem;
        final StarSystemAPI investigationSystem;
        final StarSystemAPI arroyoSystem;
        final StarSystemAPI gargoyleSystem;
        final StarSystemAPI storageSystem;
        final StarSystemAPI relaySystem;
        final StarSystemAPI isirahSystem;
        final StarSystemAPI alphaSite;
        final StarSystemAPI magec;
        final StarSystemAPI arcadia;
        final CampaignFleetAPI host;
        final FactionAPI faction;

        BairdSites() {
            var hyperspace = new LocationAPI[1];
            hyperspace[0] = proxy(LocationAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> "Hyperspace";
                case "getFleets" -> hyperFleets;
                case "addEntity" -> { addFleet(hyperFleets, hyperspace[0], args[0]); yield null; }
                default -> null;
            });
            hyper = hyperspace[0];
            academySystem = system("galatia", new Vector2f(), Set.of(Tags.THEME_CORE));
            investigationSystem = system("stock-probe-system", new Vector2f(50_000, 0), Set.of(Tags.THEME_MISC));
            arroyoSystem = system("hybrasil", new Vector2f(20_000, 0), Set.of(Tags.THEME_CORE));
            gargoyleSystem = system("mayasura", new Vector2f(35_000, 0), Set.of(Tags.THEME_CORE));
            storageSystem = system("archive-storage-system", new Vector2f(60_000, 0), Set.of(Tags.THEME_CORE));
            relaySystem = system("aztlan", new Vector2f(90_000, 0), Set.of(Tags.THEME_CORE));
            isirahSystem = system("isirah", new Vector2f(80_000, 0), Set.of(Tags.THEME_CORE));
            alphaSite = system("alpha-site", new Vector2f(60_000, 0), Set.of(Tags.THEME_UNSAFE));
            magec = system("magec", new Vector2f(80_000, 30_000), Set.of(Tags.THEME_CORE));
            arcadia = system("arcadia", new Vector2f(20_000, 25_000), Set.of(Tags.THEME_CORE));
            var fleetData = proxy(FleetDataAPI.class, (name, args) -> "getMembersListCopy".equals(name) ? List.of() : null);
            host = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f(-100_000, 0);
                case "getFleetData" -> fleetData;
                default -> null;
            });
            var doctrine = proxy(FactionDoctrineAPI.class, (name, args) -> null);
            var pirates = new FactionAPI[1];
            pirates[0] = proxy(FactionAPI.class, (name, args) -> switch (name) {
                case "getId" -> "pirates";
                case "getDoctrine" -> proxy(FactionDoctrineAPI.class, (method, values) -> "clone".equals(method) ? doctrine : null);
                case "createRandomPerson" -> Fixture.person("kapteyn-agent", pirates[0], port("station_kapteyn"));
                default -> null;
            });
            faction = pirates[0];
        }

        StarSystemAPI system(String id, Vector2f coordinates, Set<String> tags) {
            var data = memory(new HashMap<>());
            var fleets = new ArrayList<CampaignFleetAPI>();
            var scripts = new ArrayList<com.fs.starfarer.api.EveryFrameScript>();
            var self = new StarSystemAPI[1];
            var anchor = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id + "-anchor";
                case "getLocation", "getLocationInHyperspace" -> coordinates;
                case "getContainingLocation" -> hyper;
                default -> null;
            });
            var star = proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id + "-star";
                case "getLocation" -> new Vector2f();
                case "getTypeId" -> "star_yellow";
                case "getContainingLocation", "getStarSystem" -> self[0];
                case "getTags" -> Set.of(Tags.STAR);
                case "hasTag" -> Tags.STAR.equals(args[0]);
                case "getRadius" -> 500f;
                case "isStar" -> true;
                default -> null;
            });
            self[0] = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
                case "getId", "getName", "getNameWithNoType", "getBaseName" -> id;
                case "getType" -> StarSystemType.SINGLE;
                case "getCenter", "getHyperspaceAnchor" -> anchor;
                case "getStar" -> star;
                case "getEntityById" -> {
                    var entity = entities.get(args[0]);
                    yield entity != null && entity.getContainingLocation() == self[0] ? entity : null;
                }
                case "getPlanets" -> ruinsPlanets.containsKey(self[0]) ? List.of(star, ruinsPlanets.get(self[0])) : List.of(star);
                case "getLocation" -> coordinates;
                case "getMemoryWithoutUpdate" -> data;
                case "getTags" -> tags;
                case "hasTag" -> tags.contains(args[0]);
                case "getJumpPoints" -> List.of(entities.computeIfAbsent(id + "-jump", key -> at(key, self[0])));
                case "getAsteroids", "getAllEntities", "getTerrainCopy" -> List.of();
                case "getCustomEntities" -> entities.entrySet().stream().filter(e -> entityPlugins.containsKey(e.getKey())
                        && e.getValue().getContainingLocation() == self[0]).map(Map.Entry::getValue).toList();
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((com.fs.starfarer.api.EveryFrameScript) args[0]); yield null; }
                case "getEntities" -> args[0] == CustomCampaignEntityAPI.class
                        ? entities.values().stream().filter(e -> e.getStarSystem() == self[0]).toList() : List.of();
                case "getEntitiesWithTag" -> entities.values().stream().filter(e -> e.getStarSystem() == self[0] && e.hasTag((String) args[0])).toList();
                case "getCustomEntitiesWithTag" -> entities.values().stream().filter(e -> e instanceof CustomCampaignEntityAPI
                        && e.getStarSystem() == self[0] && e.hasTag((String) args[0])).toList();
                case "getFleets" -> fleets;
                case "addEntity" -> { addFleet(fleets, self[0], args[0]); yield null; }
                case "addCustomEntity" -> {
                    String entityId = "research-probe-" + probes.incrementAndGet();
                    var entity = at(entityId, self[0]);
                    entities.put(entityId, entity);
                    yield entity;
                }
                default -> null;
            });
            localFleets.put(self[0], fleets);
            locationScripts.put(self[0], scripts);
            systems.put(id, self[0]);
            return self[0];
        }

        void addRuinsPlanet() {
            var flags = memory(new HashMap<>());
            var coordinates = new Vector2f(5000, 0);
            var planet = proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> "stock-relay-ruins";
                case "getLocation" -> coordinates;
                case "getLocationInHyperspace" -> investigationSystem.getLocation();
                case "getContainingLocation", "getStarSystem" -> investigationSystem;
                case "getMemoryWithoutUpdate" -> flags;
                case "getTags" -> Set.of();
                case "getRadius" -> 100f;
                case "isAlive", "isPlanet" -> true;
                case "getMarket" -> port("stock-relay-ruins");
                default -> null;
            });
            entities.put(planet.getId(), planet);
            ruinsPlanets.put(investigationSystem, planet);
        }

        private static void addFleet(List<CampaignFleetAPI> fleets, LocationAPI location, Object entity) {
            if (entity instanceof CampaignFleetAPI fleet) {
                fleets.add(fleet);
                fleet.setContainingLocation(location);
            }
        }

        SectorEntityToken hyperPoint(Vector2f point) {
            return proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getLocation", "getLocationInHyperspace" -> point;
                case "getContainingLocation" -> hyper;
                default -> null;
            });
        }

        SectorEntityToken entity(String id) {
            return entities.computeIfAbsent(id, key -> at(key, switch (key) {
                case "eochu_bres", "culann" -> arroyoSystem;
                case "port_tse" -> gargoyleSystem;
                case "new_maxios" -> storageSystem;
                case "aztlan_relay", "coatl" -> relaySystem;
                case "groombridge_habitat", "laicaille_habitat", "station_kapteyn", "isirah_fixture_relay" -> isirahSystem;
                case "galatia-stock-gate" -> academySystem;
                case "alpha-site-center" -> alphaSite;
                case "magec-stock-gate", "kantas_den" -> magec;
                case "agreus" -> arcadia;
                default -> investigationSystem;
            }));
        }

        private CustomCampaignEntityAPI at(String id, StarSystemAPI system) {
            var flags = memory(new HashMap<>());
            var coordinates = new Vector2f();
            var tags = new java.util.HashSet<String>();
            return proxy(CustomCampaignEntityAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getStarSystem", "getContainingLocation" -> system;
                case "getMarket" -> markets.get(id);
                case "getLocation" -> coordinates;
                case "setLocation" -> { coordinates.set((float) args[0], (float) args[1]); yield null; }
                case "getLocationInHyperspace" -> system.getLocation();
                case "getMemoryWithoutUpdate" -> flags;
                case "getCustomPlugin" -> entityPlugins.get(id);
                case "isAlive" -> true;
                case "getTags" -> Set.copyOf(tags);
                case "hasTag" -> tags.contains(args[0]);
                case "addTag" -> { tags.add((String) args[0]); yield null; }
                case "removeTag" -> { tags.remove((String) args[0]); yield null; }
                default -> null;
            });
        }

        MarketAPI port(String id) {
            return markets.computeIfAbsent(id, key -> {
                var flags = memory(new HashMap<>());
                var site = entity(key);
                var listing = proxy(CommDirectoryEntryAPI.class, (name, args) -> null);
                var directory = proxy(CommDirectoryAPI.class, (name, args) -> "getEntryForPerson".equals(name) ? listing : null);
                var conditions = new java.util.HashSet<String>();
                return proxy(MarketAPI.class, (name, args) -> switch (name) {
                    case "getId", "getName" -> key;
                    case "getPrimaryEntity" -> site;
                    case "getMemoryWithoutUpdate", "getMemory" -> flags;
                    case "getStarSystem", "getContainingLocation" -> site.getStarSystem();
                    case "getLocationInHyperspace" -> site.getLocationInHyperspace();
                    case "getCommDirectory" -> directory;
                    case "getPeopleCopy" -> postholders.getOrDefault(key, List.of());
                    case "getFactionId" -> switch (key) {
                        case "culann" -> Factions.TRITACHYON;
                        case "kantas_den" -> Factions.PIRATES;
                        default -> playerColonies.contains(key) ? Factions.PLAYER : Factions.INDEPENDENT;
                    };
                    case "isInEconomy" -> true;
                    case "isPlayerOwned" -> playerColonies.contains(key);
                    case "hasCondition" -> conditions.contains(args[0]);
                    case "addCondition" -> { conditions.add((String) args[0]); yield args[0]; }
                    case "removeCondition" -> { conditions.remove(args[0]); yield null; }
                    case "getSize" -> 4;
                    default -> null;
                });
            });
        }
    }
}
