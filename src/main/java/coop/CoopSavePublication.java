package coop;

import java.util.ArrayDeque;
import java.util.function.Consumer;

/** The synchronous engine save callbacks are unnumbered. Only one prepared attempt may publish. */
final class CoopSavePublication {
    private final ArrayDeque<Runnable> cleanup = new ArrayDeque<>();
    private Object sector;
    private Consumer<Boolean> cut;
    private boolean ready, finishing;

    void prepare(Object owner, Consumer<Boolean> closeCut, Runnable work) {
        if (cut != null || finishing) throw new IllegalStateException("上一保存还没有结束");
        sector = java.util.Objects.requireNonNull(owner, "没有可保存的战役");
        cut = java.util.Objects.requireNonNull(closeCut);
        try {
            work.run();
            ready = true;
        coop.presence.Flight.log("SAVE","PREPARED","AFTER","OK","AWAIT_NATIVE","","","","");
        } catch (RuntimeException | Error failure) {
            coop.presence.Flight.caught("PREPARE_ABORT","ROLLBACK",failure);
        close(false, failure);
            throw failure;
        }
    }

    void restoreWith(Runnable action) {
        if (cut == null || ready || finishing) throw new IllegalStateException("不在保存准备阶段");
        cleanup.addLast(action);
    }

    boolean complete(Object owner, boolean success, Runnable publish) {
        if (!ready || finishing) return false;
        boolean valid = success && owner == sector;
        coop.presence.Flight.log("SAVE","NATIVE_COMPLETION","CHECK",valid?"OK":"HOLD","ORIGINAL_SECTOR","","","","","success",success,"same",owner==sector);
        close(valid, null);
        if (valid) publish.run();
        coop.presence.Flight.log("SAVE","PUBLISH_RETURN","AFTER",valid?"OK":"SKIP","LOCAL_CALLBACK","","","","","valid",valid);
        return valid;
    }

    boolean active() { return cut != null; }

    private static Throwable run(Throwable primary, Runnable action) {
        try { action.run(); }
        catch (RuntimeException | Error failure) {
            if (primary == null) return failure;
            if (primary != failure) primary.addSuppressed(failure);
        }
        return primary;
    }

    private void close(boolean published, Throwable primary) {
        ready = false;
        finishing = true;
        Throwable problem;
        try {
            problem = run(primary, () -> cut.accept(published));
            while (!cleanup.isEmpty()) problem = run(problem, cleanup.removeFirst());
        } finally {
            sector = null;
            cut = null;
            finishing = false;
        coop.presence.Flight.log("SAVE","SAVE_UNLOCK","FINALLY","INFO","CLEANUP_ENDED","","","","","publish",published,"pending",cleanup.size());
        }
        if (primary == null) {
            if (problem instanceof RuntimeException ex) throw ex;
            if (problem instanceof Error ex) throw ex;
        }
    }
}
