package coop.compat;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopConnectionRole;
import coop.net.CoopNetStartupConfig;
import coop.util.CoopLog;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Explains the native update-check failure once in the current guest campaign. */
public final class CoopNexUpdateNotice implements EveryFrameScript {
    private static final String NATIVE_SCRIPT = "exerelin.utilities.versionchecker.UpdateNotificationScript";
    private static final long INTERVAL = TimeUnit.MILLISECONDS.toNanos(500);
    private static final long LIFETIME = TimeUnit.MINUTES.toNanos(2);

    private final SectorAPI sector;
    private final LongSupplier clock;
    private final long start;
    private long lastProbe;
    private EveryFrameScript nativeScript;
    private boolean done;

    CoopNexUpdateNotice(SectorAPI sector, LongSupplier clock) {
        this.sector = sector;
        this.clock = clock;
        start = clock.getAsLong();
        lastProbe = start - INTERVAL;
    }

    public static void installGuest(SectorAPI sector) {
        if (sector == null) return;
        try {
            if (CoopNetStartupConfig.fromSystemProperties().role() != CoopConnectionRole.GUEST) return;
            var status = CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
            if (status.enabled() && CoopNexWorldgenProfile.supportsCreationVersion(status.nexerelin().version())
                    && !sector.hasTransientScript(CoopNexUpdateNotice.class)) {
                sector.addTransientScript(new CoopNexUpdateNotice(sector, System::nanoTime));
            }
        } catch (Exception | LinkageError ex) {
            CoopLog.warn(CoopNexUpdateNotice.class, "Nex 更新检查中文提示无法安装", ex);
        }
    }

    @Override public boolean isDone() { return done; }

    @Override public boolean runWhilePaused() { return true; }

    @Override public void advance(float amount) {
        if (done) return;
        long now = clock.getAsLong();
        if (now - start >= LIFETIME) {
            done = true;
            return;
        }
        if (now - lastProbe < INTERVAL) return;
        lastProbe = now;
        try {
            if (nativeScript == null) {
                List<EveryFrameScript> scripts = sector.getTransientScripts();
                if (scripts == null) return;
                for (EveryFrameScript script : scripts) {
                    if (script != null && NATIVE_SCRIPT.equals(script.getClass().getName())) {
                        nativeScript = script;
                        break;
                    }
                }
                if (nativeScript == null) return;
            }
            if (nativeScript.isDone()) {
                done = true;
                return;
            }
            Object info = CoopNexPublicAccess.invoke(nativeScript, "getUpdateInfo");
            if (info == null) return;
            List<?> failed = (List<?>) CoopNexPublicAccess.invoke(info, "getFailedCheck");
            if (!failed.isEmpty()) {
                CampaignUIAPI ui = sector.getCampaignUI();
                if (ui == null || sector.isInNewGameAdvance() || ui.isShowingDialog()) return;
                ui.addMessage("势力争霸有 " + failed.size() + " 个模组未能在线检查更新。此提示只涉及版本查询，详情可在势力争霸的版本检查窗口查看。");
            }
            done = true;
        } catch (Exception | LinkageError ex) {
            done = true;
            CoopLog.warn(CoopNexUpdateNotice.class, "Nex 更新检查中文提示无法读取", ex);
        }
    }
}
