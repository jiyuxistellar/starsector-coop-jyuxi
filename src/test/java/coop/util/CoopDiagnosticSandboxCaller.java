package coop.util;

import coop.presence.CoopDiagnosticHistoryFile;
import java.nio.file.Path;
import java.util.List;

/** Loaded as mod bytecode below the actual native restricted parent, never production code. */
public final class CoopDiagnosticSandboxCaller {
    public static void record(CoopDiagnosticHistoryFile history) throws Exception {
        history.append("Coop perf environment native-sandbox",List.of("Coop perf stage=FRAME_INTERVAL fixture=present"));
    }
    public static void recordLegacy(Path core) throws Exception {
        try(var history=new CoopPerformanceHistory(core,"legacy")) {
            history.append("Coop perf environment native-sandbox",List.of("Coop perf stage=FRAME_INTERVAL fixture=legacy"));
        }
    }
}
