package coop.campaign;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.AdminData;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.util.OutpostStats;
import coop.colony.CoopColonyCapacity;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static coop.campaign.ColonyRecoveryFixtures298.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopColonyGovernanceTest {
    private static final String SEED = "MN-123456789";
    private SectorAPI oldSector;
    private SettingsAPI oldSettings;
    private FactoryAPI oldFactory;

    @BeforeEach void engine() {
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
        oldFactory = Global.getFactory();
        Global.setSettings(api(SettingsAPI.class, (method, args) -> switch (method) {
            case "getColor" -> java.awt.Color.WHITE;
            case "getFloat" -> "colonyOverMaxPenalty".equals(args[0]) ? 2f : 0f;
            case "getInt" -> "colonyOverMaxPenalty".equals(args[0]) ? 2 : 0;
            default -> null;
        }));
        Global.setFactory(api(FactoryAPI.class, (method, args) ->
                "createPerson".equals(method) ? new Person("new", false).api : null));
    }

    @AfterEach void restoreEngine() {
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
        Global.setFactory(oldFactory);
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4})
    void sevenColoniesUseTheSharedBaseThroughTheVanillaOutpostStats(int seats) {
        var room = new Room(seats);
        room.start();
        for (Seat player : room.seats) {
            OutpostStats stats = player.outposts();
            assertEquals(7, stats.outposts);
            assertEquals(2 * seats, stats.maxOutposts);
            assertEquals(Math.max(0, 7 - 2 * seats) * 2, Math.max(0, stats.penalty));
            assertEquals(2f, player.capacity.getBaseValue());
            assertEquals(3, stats.maxAdmin);
        }
    }

    @Test void onlySeedLockedSeatsCountAndTheReconnectGraceReservesTheirAllowance() {
        var room = new Room(3);
        Seat host = room.host(), first = room.seats.get(1), second = room.seats.get(2);
        var waiting = new CoopSessionState();
        waiting.startGuest("waiting");
        host.session.hostAcceptGuest(new CoopPlayerInfo(waiting.localPlayerId(), "waiting"), 3);
        room.start();
        assertEquals(6, host.outposts().maxOutposts);
        host.session.peerRegistry().markReconnecting(second.id());
        second.net.connected = false;
        room.step();
        assertEquals(6, first.outposts().maxOutposts);
        assertTrue(host.session.removePeer(second.id()));
        room.step();
        assertEquals(4, host.outposts().maxOutposts);
        assertEquals(4, first.outposts().maxOutposts);
    }

    @Test void capacityPreservesPersonalSkillAndDisappearsOnTeardown() {
        var room = new Room(4);
        Seat host = room.host();
        host.capacity.modifyFlat("vanilla-colony-management", 1);
        room.start();
        assertEquals(9, host.outposts().maxOutposts);
        assertEquals(8, room.seats.get(1).outposts().maxOutposts);
        host.use();
        host.replicator.dispose(host.sector);
        assertEquals(3, host.outposts().maxOutposts);
        assertEquals(2, host.capacity.getBaseValue());
    }

    @Test void aSaveWithoutTheTransientAllowanceDoesNotLoseTheNativeSkillOrAssignment() {
        var room = new Room(2);
        var host = room.host();
        host.capacity.modifyFlat("skill", 1);
        var governor = host.hire("Li");
        host.assign(governor, "m1");
        room.start();
        CoopColonyCapacity.apply(host.sector, 1);
        assertEquals(3, host.outposts().maxOutposts);
        assertSame(host.m("m1").api, governor.getMarket());
        room.step();
        assertEquals(5, host.outposts().maxOutposts);
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4})
    void anySeatCanAssignMoveAndUnassignItsOwnNativeAdministrator(int seats) {
        Room room = new Room(seats);
        room.start();
        int index = 0;
        for (Seat owner : room.seats) {
            AdminData admin = owner.hire("Human-" + index++);
            owner.assign(admin, "m1");
            room.step();
            for (Seat player : room.seats) {
                assertEquals(admin.getPerson().getId(), player.m("m1").admin.getId());
                assertEquals(6, player.outposts().outposts);
                assertEquals(1, player.outposts().adminOutposts);
                if (player != owner) {
                    assertNotSame(admin.getPerson(), player.m("m1").admin);
                    assertFalse(player.roster.stream().anyMatch(employee -> employee.getPerson() == player.m("m1").admin));
                }
            }
            owner.assign(admin, "m2");
            room.step();
            assertSame(owner.m("m2").api, admin.getMarket());
            assertSame(admin.getPerson(), owner.m("m2").admin);
            for (Seat player : room.seats) {
                assertSame(player.player.api, player.m("m1").admin);
                assertEquals(admin.getPerson().getId(), player.m("m2").admin.getId());
            }
            owner.assign(admin, null);
            room.step();
            assertNull(admin.getMarket());
            for (Seat player : room.seats) assertEquals(7, player.outposts().outposts);
        }
    }

    @Test void anotherPlayersGovernorCannotBeReplacedOrMovedByAnUnconfirmedNativeEdit() {
        var room = new Room(3);
        Seat owner = room.seats.get(1), other = room.seats.get(2);
        AdminData admin = owner.hire("Gao");
        AdminData interloper = other.hire("Sun");
        room.start();
        owner.assign(admin, "m1");
        room.step();
        other.assign(interloper, "m2");
        room.step();
        other.assign(interloper, "m1");
        room.step();
        assertEquals("Gao", other.m("m1").admin.getId());
        assertSame(other.m("m2").api, interloper.getMarket());
        assertSame(owner.m("m1").api, admin.getMarket());
        assertEquals(2, room.host().outposts().adminOutposts);
    }

    @Test void theHostSerializesTwoClientsSelectingTheSameEmptyColony() {
        var room = new Room(4);
        room.start();
        var a = room.seats.get(1);
        var b = room.seats.get(2);
        var adminA = a.hire("A");
        var adminB = b.hire("B");
        a.assign(adminA, "m1");
        b.assign(adminB, "m1");
        room.step();
        for (Seat seat : room.seats) assertEquals("A", seat.m("m1").admin.getId());
        assertSame(a.m("m1").api, adminA.getMarket());
        assertNull(adminB.getMarket(), "the unconfirmed edit did not take away the hired administrator");
    }

    @Test void aLegacyGuestPlacementWaitsForHostColonyRecoveryAndIsKeptOnReload() {
        var room = new Room(2);
        var guest = room.seats.get(1);
        var host = room.host();
        var legacy = guest.hire("Legacy");
        guest.assign(legacy, "m1");
        host.m("m1").inEconomy = false;
        room.start();
        assertSame(legacy.getPerson(), guest.m("m1").admin);
        host.m("m1").inEconomy = true;
        room.step();
        assertEquals("Legacy", host.m("m1").admin.getId());
        assertTrue(host.roster.isEmpty());
        host.replicaReset();
        guest.replicaReset();
        room.step();
        assertEquals("Legacy", host.m("m1").admin.getId());
        assertSame(legacy.getPerson(), guest.m("m1").admin);
        assertSame(guest.m("m1").api, legacy.getMarket());
    }

    @Test void nativeAiCoreAndUnrelatedNpcAreNeverRemovedByGovernorReplay() {
        var room = new Room(2);
        Seat guest = room.seats.get(1);
        Person core = new Person("alpha", false);
        core.core = "alpha_core";
        guest.m("m1").setAdmin(core.api);
        Person npc = new Person("native-npc", false);
        room.host().m("m2").setAdmin(npc.api);
        room.start();
        room.host().assign(room.host().hire("local-human"), "m1");
        room.step();
        assertSame(core.api, guest.m("m1").admin);
        assertSame(npc.api, room.host().m("m2").admin);
        assertEquals(1, guest.outposts().aiCoreOutposts);
        assertTrue(guest.roster.isEmpty());
    }

    @Test void unappliedNativeGuestMoveCanBeResubmittedFromItsSavedBaseline() {
        var room = new Room(2);
        Seat guest = room.seats.get(1);
        AdminData admin = guest.hire("Still-owned");
        room.start();
        guest.assign(admin, "m1");
        room.step();
        guest.assign(admin, "m2");
        guest.replicaReset();
        room.host().replicator.rearmSessionBaselines();
        room.step();
        assertEquals("Still-owned", room.host().m("m2").admin.getId());
        assertSame(guest.m("m2").api, admin.getMarket());
    }

    @Test void replayCannotPlaceTheSameNativeEmployeeOnTwoColoniesAcrossRecovery() {
        Seat guest = new Room(2).seats.get(1);
        AdminData admin = guest.hire("already-on-m2");
        guest.assign(admin, "m2");
        guest.use();
        var world = new CoopColonyGovernorWorld(guest.sector, guest.id(), ignored -> false);
        assertTrue(world.apply(Map.of("m1", world.localGovernors().get("m2")), Set.of("m1")));
        assertSame(guest.player.api, guest.m("m1").admin);
        assertSame(admin.getPerson(), guest.m("m2").admin);
        assertSame(guest.m("m2").api, admin.getMarket());
    }

    @Test void applyFailureDoesNotCommitAStagedGovernorMove() {
        var room = new Room(2);
        Seat guest = room.seats.get(1);
        AdminData admin = guest.hire("Mover");
        room.start();
        guest.assign(admin, "m1");
        room.step();
        room.host().m("m2").failAssignment = true;
        guest.assign(admin, "m2");
        room.step();
        for (Seat player : room.seats) {
            assertEquals("Mover", player.m("m1").admin.getId());
            assertSame(player.player.api, player.m("m2").admin);
        }
        assertSame(guest.m("m1").api, admin.getMarket());
    }

    @Test void staleAndWrongSenderSnapshotsCannotChangeGuestCapacity() {
        var room = new Room(2);
        room.start();
        Seat guest = room.seats.get(1);
        Seat host = room.host();
        CoopMessages.Message first = host.net.wire.stream()
                .map(ColonyRecoveryFixtures298.Wire::message)
                .filter(m -> m.type() == CoopMessages.Type.COLONY_GOVERNANCE).findFirst().orElseThrow();
        String payload = CoopColonyGovernanceState.encodeSnapshot(
                new CoopColonyGovernanceState.Snapshot(4, 0, Set.of(), Map.of()));
        guest.use();
        guest.replicator.handle(new CoopMessages.Message(first.type(), first.sessionId(), first.seq() + 999,
                first.sentAtMillis(), payload, "not-host"));
        guest.replicator.handle(new CoopMessages.Message(first.type(), first.sessionId(), first.seq(),
                first.sentAtMillis(), payload, host.id()));
        room.step();
        assertEquals(4, guest.outposts().maxOutposts);
    }

    private static final class Room {
        final AtomicLong now = new AtomicLong(10_000L);
        final List<Seat> seats = new ArrayList<>();

        Room(int size) {
            Seat host = new Seat(CoopConnectionRole.HOST, now);
            seats.add(host);
            for (int i = 1; i < size; i++) {
                Seat guest = new Seat(CoopConnectionRole.GUEST, now);
                seats.add(guest);
                host.session.hostAcceptGuest(new CoopPlayerInfo(guest.id(), "Guest-" + i), 3);
                String session = host.session.hostAcceptHandshakeForPeer(guest.id());
                var peer = host.session.peerRegistry().find(guest.id()).orElseThrow();
                host.session.peerRegistry().recordSeedLock(guest.id(), 123456789L, SEED, "sector");
                guest.session.guestAcceptLobby(host.session.provisionalLobbyId(), new CoopPlayerInfo(host.id(), "Host"));
                guest.session.guestAcceptHandshake(session, peer.peerSessionId());
                guest.session.recordSeedLock(123456789L, SEED, "sector");
                host.net.connectedPeerIds.add(guest.id());
                guest.net.connectedPeerIds.add(host.id());
            }
            host.session.recordSeedLock(123456789L, SEED, "sector");
        }

        Seat host() { return seats.get(0); }

        void start() {
            seats.forEach(seat -> seat.session.releaseLobby());
            step();
        }

        void step() {
            for (int frame = 0; frame < 4; frame++) {
                now.addAndGet(550);
                for (Seat seat : seats) seat.tick();
                for (Seat source : seats) {
                    for (var wire : source.net.take()) {
                        if (!wire.message().type().name().equals("COLONY_GOVERNANCE")) continue;
                        for (Seat target : seats) {
                            if (target == source || !target.net.connected) continue;
                            boolean recipient = wire.to().isBlank() ? target == host() : wire.to().equals(target.id());
                            if (recipient) {
                                target.use();
                                target.replicator.handle(wire.message());
                            }
                        }
                    }
                }
            }
        }
    }

    private static final class Seat {
        final CoopSessionState session = new CoopSessionState();
        final ColonyRecoveryFixtures298.Transport net;
        final CoopCampaignReplicator replicator;
        final List<AdminData> roster = new ArrayList<>();
        final Person player = new Person("player", true);
        final MutableStat capacity = new MutableStat(2);
        final MutableCharacterStatsAPI playerStats = api(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
            case "getOutpostNumber" -> capacity;
            case "getAdminNumber" -> new MutableStat(3);
            default -> null;
        });
        final Map<String, Object> saved = new LinkedHashMap<>();
        final Map<String, Colony> colonies = new LinkedHashMap<>();
        final SectorAPI sector;

        Seat(CoopConnectionRole role, AtomicLong now) {
            if (role == CoopConnectionRole.HOST) session.startHost("Host");
            else session.startGuest("Guest");
            net = new ColonyRecoveryFixtures298.Transport(role, id(), role == CoopConnectionRole.HOST ? 3 : 1);
            replicator = new CoopCampaignReplicator(net, session, now::get);
            player.stats = playerStats;
            for (int i = 1; i <= 7; i++) colonies.put("m" + i, new Colony("m" + i, player.api, roster));
            CharacterDataAPI character = api(CharacterDataAPI.class, (name, args) -> switch (name) {
                case "getPerson" -> player.api;
                case "getAdmins" -> roster;
                default -> null;
            });
            EconomyAPI economy = api(EconomyAPI.class, (name, args) -> "getMarketsCopy".equals(name)
                    ? colonies.values().stream().filter(c -> c.inEconomy).map(c -> c.api).toList() : null);
            sector = api(SectorAPI.class, (name, args) -> switch (name) {
                case "getEconomy" -> economy;
                case "getCharacterData" -> character;
                case "getPlayerStats" -> playerStats;
                case "getPersistentData" -> saved;
                case "getCampaignUI" -> api(CampaignUIAPI.class, (method, params) -> null);
                default -> null;
            });
        }

        String id() { return session.localPlayerId(); }
        Colony m(String name) { return colonies.get(name); }
        void use() { Global.setSector(sector); }
        void tick() { use(); replicator.tickColonyManagement(); }
        OutpostStats outposts() { use(); return OutpostStats.get(); }
        void replicaReset() { use(); replicator.dispose(sector); }

        AdminData hire(String id) {
            var admin = new AdminData(new Person(id, false).api);
            roster.add(admin);
            return admin;
        }

        void assign(AdminData admin, String market) {
            if (admin.getMarket() != null) admin.getMarket().setAdmin(null);
            if (market == null) return;
            m(market).setAdmin(admin.getPerson());
            admin.setMarket(m(market).api);
        }
    }

    private static final class Colony {
        final MarketAPI api;
        final PersonAPI player;
        final List<AdminData> roster;
        PersonAPI admin;
        boolean inEconomy = true;
        boolean failAssignment;

        Colony(String id, PersonAPI player, List<AdminData> roster) {
            this.player = player;
            this.roster = roster;
            admin = player;
            api = api(MarketAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "isPlayerOwned" -> true;
                case "isInEconomy" -> inEconomy;
                case "getAdmin" -> admin;
                case "setAdmin" -> { setAdmin((PersonAPI) args[0]); yield null; }
                default -> null;
            });
        }

        void setAdmin(PersonAPI next) {
            if (next != null && failAssignment) {
                failAssignment = false;
                throw new IllegalStateException("transient native setter failure");
            }
            if (admin != null) for (var employee : roster) {
                if (employee.getPerson() == admin) employee.setMarket(null);
            }
            admin = next == null ? player : next;
        }
    }

    private static final class Person {
        final PersonAPI api;
        String id;
        String core;
        FullName name;
        MutableCharacterStatsAPI stats = api(MutableCharacterStatsAPI.class, (method, args) -> null);

        Person(String id, boolean player) {
            this.id = id;
            name = new FullName(id, "", FullName.Gender.ANY);
            var memory = ApiProxies.memory(new LinkedHashMap<>());
            api = api(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> this.id;
                case "setId" -> { this.id = (String) args[0]; yield null; }
                case "getName" -> name;
                case "setName" -> { name = (FullName) args[0]; yield null; }
                case "getGender" -> name.getGender();
                case "isPlayer" -> player;
                case "isAICore" -> core != null;
                case "getMemoryWithoutUpdate" -> memory;
                case "getStats" -> stats;
                default -> null;
            });
        }
    }
}
