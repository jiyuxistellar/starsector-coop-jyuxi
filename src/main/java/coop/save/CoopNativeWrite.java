package coop.save;

/** RC8 can return normally from CampaignUI.autosave after cancelling its temporary file.
 * Only the matching before/after pair of the synchronous call can attest publication. */
public final class CoopNativeWrite {
    private static final ThreadLocal<CoopNativeWrite> CALL = new ThreadLocal<>();
    private final Object sector;
    private boolean began, completed, failed;
    private CoopNativeWrite(Object sector) { this.sector = java.util.Objects.requireNonNull(sector); }

    static void run(Object sector, Runnable writer) {
        if (CALL.get()!=null) throw new IllegalStateException("不能嵌套共同写盘");
        var call = new CoopNativeWrite(sector);
        CALL.set(call);
        try {
            writer.run();
            if (call.failed || !call.completed)
                throw new IllegalStateException("本席未收到原生存档成功回调，请重新同步后另存");
        } finally {
            CALL.remove();
        }
    }
    public static void begin(Object sector) {
        var call=CALL.get();
        if (call==null) return;
        if (call.began || call.sector!=sector) call.failed=true;
        call.began=true;
    }
    public static void fail() {
        var call=CALL.get();
        if (call!=null) call.failed=true;
    }
    public static void complete(Object sector) {
        var call=CALL.get();
        if (call==null) return;
        if (!call.began || call.completed || call.sector!=sector) call.failed=true;
        call.completed=true;
    }
}
