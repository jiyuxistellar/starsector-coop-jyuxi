package coop.compat;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import exerelin.utilities.versionchecker.UpdateInfo;
import exerelin.utilities.versionchecker.UpdateNotificationScript;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NexUpdateNoticeProbe {
    @Test void readsRealNexScriptOnlyAfterItsOwnFutureCompletesAndReportsOnce() throws Exception {
        try (var fixture = new Fixture()) {
            var notice = fixture.notice();
            notice.advance(0f); // Coop can be installed before Nex schedules its transient script.
            assertFalse(notice.isDone());
            fixture.scripts.add(fixture.script);
            fixture.advanceProbe(notice);
            assertFalse(notice.isDone());
            assertTrue(fixture.messages.isEmpty());

            var mixed = new UpdateInfo();
            mixed.getFailedCheck().add(null); // ModInfo is package-private. Only its presence is inspected.
            fixture.pending.complete(mixed);
            fixture.script.advance(0f); // Let the native frame collect the same future.
            fixture.dialogOpen.set(true);
            fixture.advanceProbe(notice);
            assertFalse(notice.isDone());
            assertTrue(fixture.messages.isEmpty());

            fixture.dialogOpen.set(false);
            fixture.advanceProbe(notice);
            fixture.advanceProbe(notice);
            assertTrue(notice.isDone());
            assertEquals(1, fixture.messages.size());
            assertTrue(fixture.messages.get(0).contains("1 个模组未能在线检查更新"));
            assertSame(mixed, fixture.script.getUpdateInfo());
            assertEquals(1, mixed.getFailedCheck().size());
            assertEquals(List.of(fixture.script), fixture.scripts);
        }
    }

    @Test void successfulResultsRemainSilentAndTheNativeScriptIsStillScheduled() throws Exception {
        try (var fixture = new Fixture()) {
            var notice = fixture.notice();
            fixture.scripts.add(fixture.script);
            var success = new UpdateInfo();
            fixture.pending.complete(success);
            fixture.script.advance(0f);
            notice.advance(0f);
            assertTrue(notice.isDone());
            assertTrue(fixture.messages.isEmpty());
            assertSame(success, fixture.script.getUpdateInfo());
            assertEquals(List.of(fixture.script), fixture.scripts);
        }
    }

    @Test void missingOptionalNativeScriptStopsQuietly() throws Exception {
        try (var fixture = new Fixture()) {
            var notice = fixture.notice();
            fixture.now.set(TimeUnit.MINUTES.toNanos(2));
            notice.advance(0f);
            assertTrue(notice.isDone());
            assertTrue(fixture.messages.isEmpty());
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final SectorAPI previous = Global.getSector();
        final AtomicBoolean dialogOpen = new AtomicBoolean();
        final AtomicLong now = new AtomicLong();
        final List<String> messages = new ArrayList<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final CompletableFuture<UpdateInfo> pending = new CompletableFuture<>();
        final UpdateNotificationScript script;
        final SectorAPI sector;

        Fixture() throws ReflectiveOperationException {
            var nativeConstructor = UpdateNotificationScript.class.getDeclaredConstructor(List.class, Future.class);
            nativeConstructor.setAccessible(true); // Fixture setup only, production uses public lookup.
            script = nativeConstructor.newInstance(List.of(), pending);
            var ui = api(CampaignUIAPI.class, (method, args) -> switch (method) {
                case "isShowingDialog" -> dialogOpen.get();
                case "addMessage" -> { messages.add((String) args[0]); yield null; }
                default -> null;
            });
            sector = api(SectorAPI.class, (method, args) -> switch (method) {
                case "getTransientScripts" -> scripts;
                case "getCampaignUI" -> ui;
                case "isInNewGameAdvance" -> false;
                default -> null;
            });
            Global.setSector(sector);
        }

        CoopNexUpdateNotice notice() {
            return new CoopNexUpdateNotice(sector, now::get);
        }

        void advanceProbe(CoopNexUpdateNotice notice) {
            now.addAndGet(TimeUnit.MILLISECONDS.toNanos(500));
            notice.advance(0f);
        }

        @Override public void close() { Global.setSector(previous); }
    }

    private static <T> T api(Class<T> type, BiFunction<String, Object[], Object> methods) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> methods.apply(method.getName(), args)));
    }
}
