package coop.launcher;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import org.json.JSONObject;

public class BrowserGameExitTest {
    private static int count;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("exit diagnostic check " + (count+1));
        count++;
    }

    private static void linuxPressureEvidence(Path root) throws Exception {
        Path proc = Files.createDirectories(root.resolve("proc"));
        Path guest = Files.createDirectories(proc.resolve("42"));
        try {
            Files.writeString(proc.resolve("meminfo"), "MemAvailable: 1400000 kB\nSwapFree: 0 kB\n");
            Files.writeString(proc.resolve("vmstat"), "oom_kill_extra 99\noom_kill 24\n");
            Files.writeString(guest.resolve("status"), "VmRSS: 1400 kB\nVmHWM: 1700 kB\n");
            var before = BrowserLinuxMemory.read(proc,42,1_000_000_000L);
            check(before != null && before.oomKills()==24 && before.peakKiB()==1700);
            Files.writeString(proc.resolve("meminfo"), "MemAvailable: 3100000 kB\nSwapFree: 0 kB\n");
            Files.writeString(proc.resolve("vmstat"), "oom_kill 25\n");
            var after = BrowserLinuxMemory.read(proc,-1,4_000_000_000L);
            var observed = BrowserLinuxMemory.describe(before,after);
            check(observed.getLong("hostWideOomKillsDuringSample")==1 && observed.getLong("sampleAgeMs")==3000);
            check(observed.getLong("availableAfterKiB")==3100000 && observed.getLong("processRssBeforeKiB")==1400);
            check(!observed.has("killedByOom"));
            check(BrowserLinuxMemory.describe(before,before).getLong("hostWideOomKillsDuringSample")==0);
            check(!BrowserLinuxMemory.describe(after,new BrowserLinuxMemory.Sample(5_000_000_000L,0,12,0,4,4)).has("hostWideOomKillsDuringSample"));
            check(BrowserLinuxMemory.describe(after,before)==null);
            check(BrowserLinuxMemory.read(proc,99,3L)==null);
            Files.writeString(proc.resolve("meminfo"),"MemAvailable: unavailable\n");
            check(BrowserLinuxMemory.read(proc,42,3L)==null);
        } finally {
            Files.deleteIfExists(guest.resolve("status")); Files.deleteIfExists(guest);
            Files.deleteIfExists(proc.resolve("vmstat")); Files.deleteIfExists(proc.resolve("meminfo")); Files.deleteIfExists(proc);
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("coop-exit-test");
        Path output = root.resolve("browser-game-output.log");
        Path fatal = root.resolve("hs_err_pid10.log");
        try {
            String started = Instant.now().minusSeconds(1).toString();
            Files.writeString(output,"previous game java.lang.OutOfMemoryError\n");
            var run = BrowserGameExit.beforeStart(output);
            Files.writeString(output,"closed stream\n",StandardOpenOption.APPEND);
            var posix = run.evidence(root,root,"linux",started,10,137);
            check(posix.getInt("posixSignalCandidate")==9 && !posix.has("oomMarkerInLaunchOutput"));
            check(!run.evidence(root,root,"windows",started,10,137).has("posixSignalCandidate"));
            Files.writeString(fatal,"test file");
            Files.writeString(output,"java.lang.OutOfMemoryError: Java heap space\n",StandardOpenOption.APPEND);
            var witnessed = run.evidence(root,root,"linux",started,10,1);
            check(witnessed.getBoolean("oomMarkerInLaunchOutput"));
            check(witnessed.getString("fatalJvmLogForPid").equals("hs_err_pid10.log"));
            check(!run.evidence(root,root,"linux",Instant.now().plusSeconds(1).toString(),10,1).has("fatalJvmLogForPid"));
            check(!run.evidence(root,root,"linux",started,11,1).has("fatalJvmLogForPid"));
            check(run.evidence(root,root,"linux",started,10,0).length()==0);
            var launch = new JSONObject().put("startedAt",started);
            check(BrowserGameManager.sameLaunch(launch,new JSONObject().put("exitedAt",Instant.now().toString())));
            check(!BrowserGameManager.sameLaunch(launch,new JSONObject().put("exitedAt","2000-01-01T00:00:00Z")));
            launch.put("launchId","new");
            check(!BrowserGameManager.sameLaunch(launch,new JSONObject().put("launchId","older").put("startedAt",started)));
            check(!BrowserGameManager.sameLaunch(launch,new JSONObject().put("startedAt",started)));
            check(BrowserGameManager.sameLaunch(launch,new JSONObject().put("launchId","new")));
            linuxPressureEvidence(root);
            System.out.println("BrowserGameExitTest: " + count + " checks passed");
        } finally {
            Files.deleteIfExists(output);
            Files.deleteIfExists(fatal);
            Files.deleteIfExists(root);
        }
    }
}
