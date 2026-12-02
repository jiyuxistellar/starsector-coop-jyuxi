package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.ModManagerAPI;
import coop.compat.*;
import coop.net.*;
import coop.session.CoopSessionState;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import static coop.testing.ProxyDefaults.defaultValue;
import static coop.testing.TestSessions.activeGuestSession;
import static coop.testing.TestSessions.activeHostSession;
import static org.junit.jupiter.api.Assertions.*;

/** Finite actual facade/publish boundaries. These do not initialize Nex's live campaign singletons. */
class CoopCampaignNexMirrors307Test {
    static final class Port implements CoopMessageTransport {
        CoopConnectionRole role;
        boolean failSend;
        long sequence;
        final List<CoopMessages.Message> sent = new ArrayList<>();
        Port(CoopConnectionRole role) { this.role = role; }
        public CoopConnectionRole role() { return role; }
        public boolean isConnected() { throw new AssertionError("read-only mirror must not introduce connection polling"); }
        public boolean isPeerConnected(String id) { throw new AssertionError("unexpected peer lookup"); }
        public int peerCapacity() { return 3; }
        public long nextSeq() { return ++sequence; }
        public void send(CoopMessages.Message message) {
            if (failSend) throw new IllegalStateException("injected send failure");
            sent.add(message);
        }
        public void sendTo(String id, CoopMessages.Message message) { throw new AssertionError("unexpected unicast"); }
        public boolean sendToPeerIfConnected(String id, CoopMessages.Message message) { throw new AssertionError("unexpected peer send"); }
        public boolean sendDatagramToPeerIfConnected(String id, String message) { throw new AssertionError("unexpected datagram"); }
        public void setOutboundDiscardListener(CoopOutboundDiscardListener listener) { }
    }

    enum Lane {
        DIPLOMACY, OPERATION, GROUND, COVERT;
        long interval() { return this == DIPLOMACY ? 15000 : 5000; }
        Object snapshot(long tick) {
            return switch (this) {
                case DIPLOMACY -> new CoopNexerelinDiplomacySnapshot(tick, List.of(), Map.of());
                case OPERATION -> new CoopNexerelinOperationSnapshot(tick, List.of());
                case GROUND -> new CoopNexerelinGroundBattleSnapshot(tick, List.of());
                case COVERT -> new CoopNexerelinCovertActionSnapshot(tick, List.of());
            };
        }
        long next(CoopCampaignNexMirrors owner) {
            return switch (this) {
                case DIPLOMACY -> owner.nextDiplomacyTick(); case OPERATION -> owner.nextOperationTick();
                case GROUND -> owner.nextGroundBattleTick(); case COVERT -> owner.nextCovertActionTick();
            };
        }
        void publish(CoopCampaignNexMirrors owner, Object snapshot, long tick, long now) {
            switch (this) {
                case DIPLOMACY -> owner.publishDiplomacy((CoopNexerelinDiplomacySnapshot) snapshot, tick, now);
                case OPERATION -> owner.publishOperation((CoopNexerelinOperationSnapshot) snapshot, tick, now);
                case GROUND -> owner.publishGroundBattle((CoopNexerelinGroundBattleSnapshot) snapshot, tick, now);
                case COVERT -> owner.publishCovertAction((CoopNexerelinCovertActionSnapshot) snapshot, tick, now);
            }
        }
        void tick(CoopCampaignNexMirrors owner) {
            switch (this) {
                case DIPLOMACY -> owner.tickNexerelinDiplomacySync(); case OPERATION -> owner.tickNexerelinOperationIntelSync();
                case GROUND -> owner.tickNexerelinGroundBattleSync(); case COVERT -> owner.tickNexerelinCovertActionSync();
            }
        }
        void force(CoopCampaignNexMirrors owner) {
            switch (this) {
                case DIPLOMACY -> owner.forceResendNexerelinDiplomacySnapshot(); case OPERATION -> owner.forceResendNexerelinOperationIntelSnapshot();
                case GROUND -> owner.forceResendNexerelinGroundBattleSnapshot(); case COVERT -> owner.forceResendNexerelinCovertActionSnapshot();
            }
        }
        Object view(CoopCampaignNexMirrors owner) {
            return switch (this) {
                case DIPLOMACY -> owner.nexerelinDiplomacyMirror(); case OPERATION -> owner.nexerelinOperationIntelView();
                case GROUND -> owner.nexerelinGroundBattleView(); case COVERT -> owner.nexerelinCovertActionView();
            };
        }
        Object view(CoopCampaignReplicator root) {
            return switch (this) {
                case DIPLOMACY -> root.nexerelinDiplomacyMirror(); case OPERATION -> root.nexerelinOperationIntelView();
                case GROUND -> root.nexerelinGroundBattleView(); case COVERT -> root.nexerelinCovertActionView();
            };
        }
        CoopMessages.Message message(long tick, String sender) {
            Object value = snapshot(tick);
            return switch (this) {
                case DIPLOMACY -> CoopMessages.nexDiplomacySnapshot("session-a", tick, 999999, CoopNexerelinDiplomacyCodec.encode((CoopNexerelinDiplomacySnapshot) value)).withSenderId(sender);
                case OPERATION -> CoopMessages.nexOperationIntelSnapshot("session-a", tick, 999999, CoopNexerelinOperationCodec.encode((CoopNexerelinOperationSnapshot) value)).withSenderId(sender);
                case GROUND -> CoopMessages.nexGroundBattleSnapshot("session-a", tick, 999999, CoopNexerelinGroundBattleCodec.encode((CoopNexerelinGroundBattleSnapshot) value)).withSenderId(sender);
                case COVERT -> CoopMessages.nexCovertActionSnapshot("session-a", tick, 999999, CoopNexerelinCovertActionCodec.encode((CoopNexerelinCovertActionSnapshot) value)).withSenderId(sender);
            };
        }
    }

    static final class Globals implements AutoCloseable {
        final SectorAPI oldSector = Global.getSector();
        final SettingsAPI oldSettings = Global.getSettings();
        final AtomicInteger managerReads = new AtomicInteger();
        Globals(boolean returnDisabledManager) {
            var disabled = (ModManagerAPI) Proxy.newProxyInstance(ModManagerAPI.class.getClassLoader(), new Class[]{ModManagerAPI.class},
                    (p, method, args) -> defaultValue(method.getReturnType()));
            Global.setSector((SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class[]{SectorAPI.class},
                    (p, method, args) -> { throw new AssertionError("early Nex gate must not read native sector: " + method.getName()); }));
            Global.setSettings((SettingsAPI) Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(), new Class[]{SettingsAPI.class},
                    (p, method, args) -> {
                        if (method.getName().equals("getModManager")) { managerReads.incrementAndGet(); return returnDisabledManager ? disabled : null; }
                        return defaultValue(method.getReturnType());
                    }));
        }
        public void close() { Global.setSector(oldSector); Global.setSettings(oldSettings); }
    }

    @TestFactory List<DynamicTest> eachPublicationCommitsOnlyAfterSendAndResetAllowsTickOneAgain() {
        var tests = new ArrayList<DynamicTest>();
        for (Lane lane : Lane.values()) tests.add(DynamicTest.dynamicTest(lane.toString(), () -> {
            var port = new Port(CoopConnectionRole.HOST); var now = new AtomicLong(100);
            var owner = new CoopCampaignNexMirrors(port, activeHostSession(), now::get, () -> false);
            Object snapshot = lane.snapshot(lane.next(owner));
            port.failSend = true;
            assertThrows(IllegalStateException.class, () -> lane.publish(owner, snapshot, 1, now.get()));
            assertEquals(1, lane.next(owner)); assertTrue(port.sent.isEmpty());
            if (lane != Lane.DIPLOMACY) assertNull(lane.view(owner));
            port.failSend = false; lane.publish(owner, snapshot, lane.next(owner), now.get());
            assertEquals(2, lane.next(owner)); assertEquals(1, port.sent.size());
            lane.force(owner); assertEquals(2, lane.next(owner), "resend is not a new identity or replay fence");
            if (lane != Lane.DIPLOMACY) assertSame(snapshot, lane.view(owner));
            owner.reset(); assertEquals(1, lane.next(owner)); assertNull(lane.view(owner));
            lane.publish(owner, lane.snapshot(1), lane.next(owner), now.get());
            assertEquals(2, lane.next(owner)); assertEquals(2, port.sent.size());
        }));
        return tests;
    }

    @TestFactory List<DynamicTest> hostOperationViewsKeepInclusiveTwentySecondBoundaryAndOnlyHideOnClockRollback() {
        var tests = new ArrayList<DynamicTest>();
        for (Lane lane : List.of(Lane.OPERATION, Lane.GROUND, Lane.COVERT)) tests.add(DynamicTest.dynamicTest(lane.toString(), () -> {
            var now = new AtomicLong(100); var owner = new CoopCampaignNexMirrors(new Port(CoopConnectionRole.HOST), activeHostSession(), now::get, () -> false);
            Object snapshot = lane.snapshot(1); lane.publish(owner, snapshot, 1, 100);
            now.set(20100); assertSame(snapshot, lane.view(owner));
            now.set(20101); assertNull(lane.view(owner));
            now.set(99); assertNull(lane.view(owner));
            now.set(100); assertSame(snapshot, lane.view(owner), "host view filtering does not destroy the cached capture");
        }));
        return tests;
    }

    @TestFactory List<DynamicTest> actualTickPreservesCadenceRollbackZeroSentinelAndForcedRetry() {
        var tests = new ArrayList<DynamicTest>();
        for (Lane lane : Lane.values()) tests.add(DynamicTest.dynamicTest(lane.toString(), () -> {
            try (var globals = new Globals(false)) {
                var now = new AtomicLong(20000); var owner = new CoopCampaignNexMirrors(new Port(CoopConnectionRole.HOST), activeHostSession(), now::get, () -> false);
                lane.tick(owner); assertEquals(1, globals.managerReads.get());
                now.set(20000 + lane.interval() - 1); lane.tick(owner); assertEquals(1, globals.managerReads.get());
                now.incrementAndGet(); lane.tick(owner); assertEquals(2, globals.managerReads.get());
                now.decrementAndGet(); lane.tick(owner); assertEquals(3, globals.managerReads.get());
                lane.force(owner); lane.tick(owner); assertEquals(4, globals.managerReads.get());
                owner.reset(); now.set(0); lane.tick(owner); lane.tick(owner);
                assertEquals(6, globals.managerReads.get(), "zero retains the original unarmed timestamp meaning");
            }
        }));
        return tests;
    }

    @Test void realGuestFacadesKeepDiplomacyFortyFiveSecondsAndOtherViewsTwentySeconds() {
        var now = new AtomicLong(100); var root = new CoopCampaignReplicator(new Port(CoopConnectionRole.GUEST), activeGuestSession(), now::get);
        for (Lane lane : Lane.values()) { assertTrue(root.handle(lane.message(1, "host-player"))); assertEquals(lane.snapshot(1), lane.view(root)); }
        root.forceResendNexerelinDiplomacySnapshot(); root.forceResendNexerelinOperationIntelSnapshot();
        root.forceResendNexerelinGroundBattleSnapshot(); root.forceResendNexerelinCovertActionSnapshot();
        now.set(20100); for (Lane lane : Lane.values()) assertEquals(lane.snapshot(1), lane.view(root));
        now.set(20101); for (Lane lane : List.of(Lane.OPERATION, Lane.GROUND, Lane.COVERT)) assertNull(lane.view(root));
        now.set(45100); assertEquals(Lane.DIPLOMACY.snapshot(1), root.nexerelinDiplomacyMirror());
        now.set(45101); assertNull(root.nexerelinDiplomacyMirror());
    }

    @Test void guestFacadeRejectsForeignAuthorityAndOldTickAndResetAllowsTheSameSessionToRearm() {
        var now = new AtomicLong(100); var root = new CoopCampaignReplicator(new Port(CoopConnectionRole.GUEST), activeGuestSession(), now::get);
        for (Lane lane : Lane.values()) {
            root.handle(lane.message(1, "foreign")); assertNull(lane.view(root));
            root.handle(lane.message(2, "host-player")); root.handle(lane.message(1, "host-player"));
            assertEquals(lane.snapshot(2), lane.view(root));
        }
        root.dispose(null); for (Lane lane : Lane.values()) assertNull(lane.view(root));
        for (Lane lane : Lane.values()) { root.handle(lane.message(1, "host-player")); assertEquals(lane.snapshot(1), lane.view(root)); }
    }

    @Test void realFacadeReadsCurrentReplayGuardBeforeClockForOnlyTheThreeGuardedStreams() {
        try (var globals = new Globals(false)) {
            var clockReads = new AtomicInteger();
            var root = new CoopCampaignReplicator(new Port(CoopConnectionRole.HOST), activeHostSession(), () -> { clockReads.incrementAndGet(); return 5000L; });
            root.replayGuard().begin();
            root.tickNexerelinOperationIntelSync(); root.tickNexerelinGroundBattleSync(); root.tickNexerelinCovertActionSync();
            assertEquals(0, clockReads.get()); assertEquals(0, globals.managerReads.get());
            root.tickNexerelinDiplomacySync(); assertEquals(1, clockReads.get()); assertEquals(1, globals.managerReads.get());
            root.replayGuard().end(); root.tickNexerelinOperationIntelSync();
            assertEquals(2, clockReads.get()); assertEquals(2, globals.managerReads.get());
        }
    }

    @Test void disabledNexClearsHostOperationCachesWithoutResettingCommittedAuthorityTicks() {
        try (var globals = new Globals(true)) {
            var now = new AtomicLong(5000); var owner = new CoopCampaignNexMirrors(new Port(CoopConnectionRole.HOST), activeHostSession(), now::get, () -> false);
            for (Lane lane : Lane.values()) lane.publish(owner, lane.snapshot(1), 1, now.get());
            for (Lane lane : Lane.values()) lane.tick(owner);
            for (Lane lane : Lane.values()) { assertEquals(2, lane.next(owner)); assertNull(lane.view(owner)); }
        }
    }

    @Test void inactiveOrWrongRoleTicksDoNotReadReplayOrClock() {
        var none = new Port(CoopConnectionRole.NONE);
        var owner = new CoopCampaignNexMirrors(none, new CoopSessionState(),
                () -> { throw new AssertionError("no clock before role/activity admission"); },
                () -> { throw new AssertionError("no replay query before role/activity admission"); });
        for (Lane lane : Lane.values()) lane.tick(owner);
        none.role = CoopConnectionRole.HOST; for (Lane lane : Lane.values()) lane.tick(owner);
    }
}
