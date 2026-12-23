package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.net.CoopNetPump;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotStore;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopRespawnArchivePublicationTest {
    private static final String SEED = "e13-campaign-seed";
    private static final String CAMPAIGN = "e13-native-wipe";
    private final SectorAPI originalSector = Global.getSector();
    private final SettingsAPI originalSettings = Global.getSettings();
    private final FactoryAPI originalFactory = Global.getFactory();

    @AfterEach void restore() {
        Global.setSector(originalSector);
        Global.setSettings(originalSettings);
        Global.setFactory(originalFactory);
    }

    @Test void nativeShuttleSnapshotReplacesTheDestroyedFleetBeforeThePeriodicDeadline() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        var before = new CareerAssetCheckpointTest.Assets("A", 50000);
        var shuttle = new CareerAssetCheckpointTest.Assets("A", 40000);
        var survivor = new CareerAssetCheckpointTest.Assets("B", 76000);
        setShip(before, "destroyed-expedition");
        setShip(shuttle, "native-respawn-shuttle");
        setShip(survivor, "surviving-frigate");
        var officer = CareerAssetCheckpointTest.archiveOfficer();
        officer.setId("returning-officer");
        officer.setName(new FullName("Scout", "Dawa", FullName.Gender.FEMALE));
        officer.setFaction("player");
        officer.setPersonality("steady");
        before.officers.add(CareerAssetCheckpointTest.archiveOfficerData(officer));
        shuttle.officers.add(CareerAssetCheckpointTest.archiveOfficerData(officer));

        var lostFleet = fleet(before, "lost-at", "Loss system");
        var newFleet = fleet(shuttle, "naraka", "Naraka");
        var otherFleet = fleet(survivor, "jangala", "Jangala");
        var currentFleet = new AtomicReference<>(lostFleet);
        var local = sector(before.save, currentFleet);
        var other = sector(survivor.save, new AtomicReference<>(otherFleet));
        Global.setSector(local);
        var currentTime = new AtomicLong(10000L);
        var connection = new RecordingNetService(CoopConnectionRole.GUEST);
        try (var pump = new CoopNetPump(connection, guest(), currentTime::get)) {
            invoke(pump, "tickRespawnNotifier");
            invoke(pump, "maybeSendGuestSnapshot");
            var original = published(connection).get(0);
            assertEquals("lost-at", original.getLocationId());
            assertEquals("destroyed-expedition", original.getShips().get(0).getFleetMemberId());
            assertFalse(original.getFleetImage().isEmpty());

            var roomSave = new HashMap<String, Object>();
            var hostTransfers = new CareerTransfers(roomSave, "respawn-host");
            var originalEntitlements = new CareerEntitlements(roomSave, hostTransfers, null);
            originalEntitlements.reserveAsset("pre-wipe-mission", "original-item", "原委托", "待领原件", "A",
                    "SPECIAL", Items.PLANETKILLER, "", 1, false);
            assertEquals(1, originalEntitlements.cards("A").size());
            assertTrue(originalEntitlements.cards("B").isEmpty());
            var b = coop.save.CoopGuestSnapshotFactory.capture(other, "room-e13", "B", "Guest B", CAMPAIGN, SEED, currentTime.get());
            assertTrue(CoopGuestSnapshotStore.rememberComplete(roomSave, b));
            assertTrue(CoopGuestSnapshotStore.rememberComplete(roomSave, original));

            before.ships.clear();
            invoke(pump, "tickRespawnNotifier");
            currentFleet.set(newFleet);
            currentTime.addAndGet(10L);
            invoke(pump, "tickRespawnNotifier");
            invoke(pump, "maybeSendGuestSnapshot");
            var announcements = connection.sent.stream().filter(message -> message.type() == CoopMessages.Type.RESPAWN_PLAYER).toList();
            assertEquals(1, announcements.size());
            assertEquals("Naraka", CoopMessages.payload(announcements.get(0)).requiredString("destinationName"));
            assertEquals(2, published(connection).size(), "the new arrival must have an archive before the next regular tick");
            var respawn = published(connection).get(1);
            assertEquals("naraka", respawn.getLocationId());
            assertEquals(List.of("native-respawn-shuttle"), respawn.getShips().stream().map(CoopGuestSnapshot.Ship::getFleetMemberId).toList());
            assertEquals(40000d, respawn.getCredits());
            assertEquals(1, respawn.getOfficers().size());
            assertFalse(respawn.getFleetImage().isEmpty());
            assertTrue(CoopGuestSnapshotStore.rememberComplete(roomSave, respawn));
            assertFalse(CoopGuestSnapshotStore.rememberComplete(roomSave, original));
            assertEquals("native-respawn-shuttle", CoopGuestSnapshotStore.lastComplete(roomSave, "A").getShips().get(0).getFleetMemberId());
            assertEquals("surviving-frigate", CoopGuestSnapshotStore.lastComplete(roomSave, "B").getShips().get(0).getFleetMemberId());
            invoke(pump, "tickRespawnNotifier");
            invoke(pump, "maybeSendGuestSnapshot");
            assertEquals(2, published(connection).size());

            var restored = new CareerEntitlements(roomSave, new CareerTransfers(roomSave, "respawn-host"), null);
            var claim = restored.cards("A").get(0);
            assertTrue(restored.execute("B", claim, "CLAIM").contains("无法"));
            assertTrue(restored.execute("A", claim, "CLAIM").contains("已确认"));
            var award = hostTransfers.pending("A").get(0);
            var ticket = (String) hostTransfers.transport(award).get("assetAuthority");
            var localTransfers = new CareerTransfers(before.save, "respawn-guest");
            assertEquals("APPLIED", localTransfers.applyHosted("A", award, ticket, newFleet));
            var proof = CareerAssetCheckpoint.portableLedger(local, "A");
            assertEquals(0, hostTransfers.acceptCheckpoint("B", proof));
            assertEquals(1, hostTransfers.acceptCheckpoint("A", proof));
            restored.advance();
            assertTrue(restored.cards("A").get(0).choices().isEmpty());
            assertTrue(restored.cards("B").isEmpty());

            for (int reconnect = 0; reconnect < 2; reconnect++) {
                currentTime.addAndGet(2500L);
                var rejoined = new RecordingNetService(CoopConnectionRole.GUEST);
                try (var newPump = new CoopNetPump(rejoined, guest(), currentTime::get)) {
                    invoke(newPump, "tickRespawnNotifier");
                    invoke(newPump, "maybeSendGuestSnapshot");
                    assertTrue(rejoined.sent.stream().noneMatch(message -> message.type() == CoopMessages.Type.RESPAWN_PLAYER));
                    var restoredArchive = published(rejoined).get(0);
                    assertEquals("naraka", restoredArchive.getLocationId());
                    assertTrue(CoopGuestSnapshotStore.rememberComplete(roomSave, restoredArchive));
                    assertEquals("native-respawn-shuttle", restoredArchive.getShips().get(0).getFleetMemberId());
                    assertEquals(1, restoredArchive.getOfficers().size());
                    assertEquals("APPLIED", new CareerTransfers(before.save, "respawn-guest").applyHosted("A", award, ticket, newFleet));
                    assertEquals(1, shuttle.cargo.getStacksCopy().size());
                    assertEquals(0, survivor.cargo.getStacksCopy().size());
                    assertEquals("surviving-frigate", CoopGuestSnapshotStore.lastComplete(roomSave, "B").getShips().get(0).getFleetMemberId());
                }
            }
        }
    }

    @Test void theHostRelaysOneGuestsRespawnToTheOtherReadySeat() throws Exception {
        var service = new RecordingNetService(CoopConnectionRole.HOST, 3);
        var session = new CoopSessionState();
        session.startHost("Host");
        session.adoptLocalPlayerId("H");
        for (String actor : List.of("A", "B")) {
            session.hostAcceptGuest(new CoopPlayerInfo(actor, "Guest " + actor), 3);
            session.hostAcceptHandshakeForPeer(actor);
            session.recordHostSeedLockOfferForPeer(actor, 123456L, SEED, "physical-e13");
            assertTrue(session.confirmPeerSeedLock(actor));
            service.connectedPeerIds.add(actor);
        }
        session.releaseLobby();
        var banners = new ArrayList<String>();
        var ui = proxy(CampaignUIAPI.class, (method, args) -> {
            if (method.equals("addMessage") && args[0] instanceof String text) banners.add(text);
            return null;
        });
        Global.setSector(proxy(SectorAPI.class, (method, args) -> method.equals("getCampaignUI") ? ui : null));
        try (var pump = new CoopNetPump(service, session, () -> 20000L)) {
            var handle = CoopNetPump.class.getDeclaredMethod("handleRespawnPlayer", CoopMessages.Message.class);
            handle.setAccessible(true);
            var subject = CoopMessages.respawnPlayer(session.sessionId(), 1L, 20000L, "A", "Naraka");
            handle.invoke(pump, subject.withSenderId("B"));
            assertTrue(service.strictRoutes.isEmpty());
            assertTrue(banners.isEmpty());
            handle.invoke(pump, subject.withSenderId("A"));
            assertFalse(service.strictRoutes.containsKey("A"));
            var forSurvivor = service.strictRoutes.get("B");
            assertEquals(1, forSurvivor.size());
            assertEquals(CoopMessages.Type.RESPAWN_PLAYER, forSurvivor.get(0).type());
            assertEquals("A", CoopMessages.payload(forSurvivor.get(0)).requiredString("playerId"));
            assertEquals("Naraka", CoopMessages.payload(forSurvivor.get(0)).requiredString("destinationName"));
            assertEquals(1, banners.size());
            assertTrue(banners.get(0).contains("Guest A"));
        }
    }

    private static void setShip(CareerAssetCheckpointTest.Assets owner, String id) {
        owner.flagship = CareerAssetCheckpointTest.flagship(id);
        owner.ships.clear();
        owner.ships.add(owner.flagship);
    }

    private static CoopSessionState guest() {
        var session = new CoopSessionState(() -> "A");
        session.startGuest("Guest A");
        session.guestAcceptLobby("lobby-e13", new CoopPlayerInfo("H", "Host"));
        session.guestAcceptHandshake("room-e13");
        session.recordSeedLock(123456L, SEED, "physical-e13");
        session.releaseLobby();
        return session;
    }

    private static CampaignFleetAPI fleet(CareerAssetCheckpointTest.Assets data, String sectorId, String name) {
        var location = proxy(LocationAPI.class, (method, args) -> switch (method) {
            case "getId" -> sectorId;
            case "getName", "getNameWithLowercaseType" -> name;
            default -> null;
        });
        var faction = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? "player" : null);
        var point = new Vector2f(13, 19);
        return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getFleetData" -> data.fleet.getFleetData();
            case "getFlagship" -> data.flagship;
            case "getNumShips" -> data.ships.size();
            case "getCargo" -> data.cargo;
            case "getContainingLocation" -> location;
            case "getFaction" -> faction;
            case "getLocation" -> point;
            case "isAlive" -> true;
            default -> null;
        });
    }

    private static SectorAPI sector(Map<String, Object> save, AtomicReference<CampaignFleetAPI> fleet) {
        save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, CAMPAIGN);
        save.put(CoopSeedSync.PERSISTENT_SEED_STRING, SEED);
        var faction = proxy(FactionAPI.class, (method, args) -> method.startsWith("getKnown") ? Set.of() : null);
        var character = proxy(CharacterDataAPI.class, (method, args) -> method.equals("getHullMods") ? Set.of() : null);
        return proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getPlayerFleet" -> fleet.get();
            case "getPersistentData" -> save;
            case "getPlayerFaction" -> faction;
            case "getCharacterData" -> character;
            default -> null;
        });
    }

    private static void invoke(CoopNetPump pump, String name) throws Exception {
        var method = CoopNetPump.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(pump);
    }

    private static List<CoopGuestSnapshot> published(RecordingNetService service) {
        return service.sent.stream().filter(message -> message.type() == CoopMessages.Type.GUEST_SNAPSHOT)
                .map(message -> CoopGuestSnapshot.decodeBody(CoopMessages.payload(message).requiredString("body"))).toList();
    }
}
