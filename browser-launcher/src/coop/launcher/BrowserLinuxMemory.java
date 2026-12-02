package coop.launcher;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** The kernel OOM counter is machine-wide. Even a matching increase cannot identify its victim. */
final class BrowserLinuxMemory {
    private static final Path PROC = Path.of("/proc");
    private static final ScheduledExecutorService POLLER = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "coop-game-memory");
        thread.setDaemon(true);
        return thread;
    });

    record Sample(long timeNanos, long oomKills, long availableKiB, long swapFreeKiB, long rssKiB, long peakKiB) {}
    private volatile Sample last;

    void watch(Process process) {
        var polling = POLLER.scheduleWithFixedDelay(() -> {
            if (!process.isAlive()) return;
            Sample next = read(PROC, process.pid(), System.nanoTime());
            if (next != null && process.isAlive()) last = next;
        }, 0, 3, TimeUnit.SECONDS);
        process.onExit().whenComplete((child, error) -> polling.cancel(false));
    }

    JSONObject onExit() throws Exception {
        Sample before = last;
        if (before == null) return null;
        Sample after = read(PROC, -1, System.nanoTime());
        return describe(before, after);
    }

    static JSONObject describe(Sample before, Sample after) throws Exception {
        if (before == null || after == null || after.timeNanos() < before.timeNanos()) return null;
        long age = TimeUnit.NANOSECONDS.toMillis(after.timeNanos() - before.timeNanos());
        JSONObject out = new JSONObject().put("sampleAgeMs", age)
                .put("availableBeforeKiB", before.availableKiB()).put("availableAfterKiB", after.availableKiB())
                .put("swapFreeBeforeKiB", before.swapFreeKiB())
                .put("processRssBeforeKiB", before.rssKiB()).put("processPeakRssKiB", before.peakKiB());
        if (before.oomKills() >= 0 && after.oomKills() >= before.oomKills())
            out.put("hostWideOomKillsDuringSample", after.oomKills() - before.oomKills());
        return out;
    }

    static Sample read(Path proc, long pid, long now) {
        try {
            long[] memory = values(proc.resolve("meminfo"), "MemAvailable:", "SwapFree:");
            if (memory[0] < 0 || memory[1] < 0) return null;
            long[] usage = pid < 0 ? new long[]{-1,-1} : values(proc.resolve(Long.toString(pid)).resolve("status"), "VmRSS:", "VmHWM:");
            if (pid >= 0 && (usage[0] < 0 || usage[1] < 0)) return null;
            long kills = values(proc.resolve("vmstat"), "oom_kill")[0];
            return new Sample(now, kills, memory[0], memory[1], usage[0], usage[1]);
        } catch (IOException | SecurityException | NumberFormatException unavailable) {
            return null;
        }
    }

    private static long[] values(Path file, String... keys) throws IOException {
        long[] values = new long[keys.length];
        java.util.Arrays.fill(values, -1);
        int remaining = keys.length;
        try (BufferedReader lines = Files.newBufferedReader(file)) {
            String line;
            while (remaining > 0 && (line = lines.readLine()) != null) {
                for (int i = 0; i < keys.length; i++) {
                    String key = keys[i];
                    if (values[i] >= 0 || !line.startsWith(key) || line.length() <= key.length()
                            || !Character.isWhitespace(line.charAt(key.length()))) continue;
                    String field = line.substring(key.length()).trim();
                    int unit = field.indexOf(' ');
                    values[i] = Long.parseLong(unit < 0 ? field : field.substring(0, unit));
                    remaining--;
                }
            }
        }
        return values;
    }
}
