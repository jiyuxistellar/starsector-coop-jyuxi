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
        coop.presence.Flight.log("SAVE","LOCAL_WRITER","START","INFO","AWAIT_CALLBACK","","","","");
        try {
            writer.run();
        coop.presence.Flight.log("SAVE","LOCAL_WRITER","RETURN",call.failed||!call.completed?"HOLD":"OK","SYNCHRONOUS","","","","","started",call.began,"complete",call.completed,"failed",call.failed);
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
        coop.presence.Flight.log("SAVE","WRITE_BEGIN","CALLBACK",call.failed?"HOLD":"INFO","LOCAL_ONLY","","","","","same",call.sector==sector);
    }
    public static void fail() {
        var call=CALL.get();
        if (call!=null) call.failed=true;
        if(call!=null)coop.presence.Flight.log("SAVE","WRITE_FAILURE","CALLBACK","FAIL","LOCAL_ONLY","","","","");
    }
    public static void complete(Object sector) {
        var call=CALL.get();
        if (call==null) return;
        if (!call.began || call.completed || call.sector!=sector) call.failed=true;
        call.completed=true;
        coop.presence.Flight.log("SAVE","WRITE_CALLBACK","CALLBACK",call.failed?"HOLD":"OK","LOCAL_ONLY","","","","","same",call.sector==sector,"started",call.began);
    }
}
