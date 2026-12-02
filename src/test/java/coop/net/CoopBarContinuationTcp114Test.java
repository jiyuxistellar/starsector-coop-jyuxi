package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real TCP host/guest policy, authentication, pause packets and mirrored world state.
 * Campaign UI and local clocks are individual API fixtures. No graphical client is started.
 */
class CoopBarContinuationTcp114Test {
    private static final Method SYNC_HOST = method("syncHostSharedPause");
    private static final Method SYNC_GUEST = method("syncGuestSharedPauseIntent");
    private static final Method SEND_TIME = method("maybeSendTimeSnapshot");
    private static final Method APPLY_TIME = method("maybeApplyTimeSnapshot");
    private SettingsAPI settings;
    private SectorAPI sector;

    @BeforeEach void saveGlobals() {
        settings = Global.getSettings();
        sector = Global.getSector();
        Global.setSettings(ApiProxies.whiteSettings());
    }
    @AfterEach void restoreGlobals() {
        Global.setSector(sector);
        Global.setSettings(settings);
    }

    @TestFactory Collection<DynamicTest> aFinishedBarTaskReleasesOnlyItsOwnScreenPause() {
        var tests = new ArrayList<DynamicTest>();
        for (int size : List.of(2, 3, 4)) {
            for (int seat = 0; seat < size; seat++) {
                int actor = seat;
                tests.add(DynamicTest.dynamicTest(size + " players " + "HABC".charAt(seat),
                        () -> finishTask(size, actor)));
            }
        }
        return tests;
    }

    private void finishTask(int size, int actorSeat) throws Exception {
        try (var room = new MissionTcpRoom312(size)) {
            var actors = new ArrayList<World>();
            for (var end : room.ends) actors.add(new World(end));
            World host = actors.get(0);
            World actor = actors.get(actorSeat);
            World holder = actors.get((actorSeat + 1) % size);
            host.sync();
            assertFalse(host.paused);

            actor.barListing();
            syncAndObserve(room, host, actor, true);
            assertTrue(host.paused, "the bar listing still holds shared time");
            mirrorTime(room, host, actors);

            holder.menu = true;
            syncAndObserve(room, host, holder, true);
            actor.acknowledgement();
            syncAndObserve(room, host, actor, false);
            assertTrue(host.paused, "the other player's open menu still owns the pause");

            holder.menu = false;
            syncAndObserve(room, host, holder, false);
            assertFalse(host.paused, "the accepted-task acknowledgement releases its own pause");
            mirrorTime(room, host, actors);

            actor.menu = true;
            syncAndObserve(room, host, actor, true);
            assertTrue(host.paused, "a game menu over the acknowledgement remains a blocker");

            actor.menu = false;
            actor.open = false;
            syncAndObserve(room, host, actor, false);
            assertFalse(host.paused);
            mirrorTime(room, host, actors);
        }
    }

    private static void syncAndObserve(MissionTcpRoom312 room, World host, World actor, boolean expected) throws Exception {
        actor.sync();
        if (actor == host) {
            assertEquals(expected, host.end.pump.pauseCoordinatorForBridge().hostScreenPauseIntent());
        } else {
            room.await(() -> host.end.pump.pauseCoordinatorForBridge().guestScreenPauseIntent(actor.end.id()) == expected,
                    "guest " + actor.end.id() + " SCREEN=" + expected + " reaches the host over TCP");
        }
        host.sync();
    }

    private static void mirrorTime(MissionTcpRoom312 room, World host, List<World> worlds) throws Exception {
        long now = room.now.addAndGet(210);
        host.use();
        call(SEND_TIME, host.end.pump);
        room.await(() -> worlds.stream().skip(1).allMatch(w -> w.end.net.received.stream().anyMatch(m ->
                        m.type() == CoopMessages.Type.TIME_SNAPSHOT && CoopMessages.payload(m).requiredLong("sentAtMillis") == now)),
                "every guest receives the host's current time state via TCP");
        for (var guest : worlds.subList(1, worlds.size())) {
            if (!guest.open && !guest.menu) {
                guest.use();
                call(APPLY_TIME, guest.end.pump);
                assertEquals(host.paused, guest.paused, "a free campaign map mirrors the host clock");
            }
        }
    }

    private static final class World {
        final MissionTcpRoom312.End end;
        final Set<Object> options = new LinkedHashSet<>();
        final SectorAPI sector;
        final BarCMD bar = new BarCMD();
        boolean paused;
        boolean open;
        boolean menu;

        World(MissionTcpRoom312.End end) throws Exception {
            this.end = end;
            var market = useApi(MarketAPI.class, (m, a) -> m.equals("getId") ? "market" : null);
            var target = useApi(SectorEntityToken.class, (m, a) -> m.equals("getMarket") ? market : null);
            var panel = useApi(OptionPanelAPI.class, (m, a) -> switch (m) {
                case "clearOptions" -> { options.clear(); yield null; }
                case "addOption" -> { options.add(a[1]); yield null; }
                case "hasOption" -> options.contains(a[0]);
                default -> null;
            });
            var dialog = useApi(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getPlugin" -> bar;
                case "getInteractionTarget" -> target;
                case "getOptionPanel" -> panel;
                default -> null;
            });
            var barDialog = BarCMD.class.getDeclaredField("dialog");
            barDialog.setAccessible(true);
            barDialog.set(bar, dialog);
            var ui = useApi(CampaignUIAPI.class, (m, a) -> switch (m) {
                case "getCurrentInteractionDialog" -> open ? dialog : null;
                case "isShowingDialog" -> open;
                case "isShowingMenu" -> menu;
                default -> null;
            });
            var clock = useApi(CampaignClockAPI.class, (m, a) -> switch (m) {
                case "getTimestamp" -> 123L;
                case "getDay" -> 1;
                default -> null;
            });
            sector = useApi(SectorAPI.class, (m, a) -> switch (m) {
                case "getCampaignUI" -> ui;
                case "getClock" -> clock;
                case "isPaused" -> paused;
                case "setPaused" -> { paused = (boolean) a[0]; yield null; }
                default -> null;
            });
        }

        void use() { Global.setSector(sector); }
        void sync() throws Exception {
            use();
            call(end.net.role() == CoopConnectionRole.HOST ? SYNC_HOST : SYNC_GUEST, end.pump);
        }
        void barListing() {
            open = true;
            options.clear();
            options.add("barLeave");
        }
        void acknowledgement() {
            bar.returningFromEvent(true);
            assertEquals(Set.of("barContinue"), options);
        }
    }

    private interface ApiRequest { Object run(String method, Object[] args); }

    private static <T> T useApi(Class<T> type, ApiRequest request) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Object value = request.run(method.getName(), args);
            return value != null ? value : ProxyDefaults.defaultValue(method.getReturnType());
        }));
    }

    private static Method method(String name) {
        try {
            var method = CoopNetPump.class.getDeclaredMethod(name);
            method.setAccessible(true);
            return method;
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void call(Method method, CoopNetPump pump) throws Exception {
        try {
            method.invoke(pump);
        } catch (InvocationTargetException failure) {
            throw new AssertionError(failure.getCause());
        }
    }
}
