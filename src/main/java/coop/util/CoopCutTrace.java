package coop.util;

import coop.handshake.CoopChecksum;
import java.util.LinkedHashMap;
import java.util.function.Supplier;

/** Process-local, read-only diagnostics. Never use these tags to authenticate a peer. */
public final class CoopCutTrace {
    private static final long origin=System.nanoTime();
    private static long seq;
    private static final LinkedHashMap<String,String> recent=new LinkedHashMap<>();
    private CoopCutTrace() {}
    public static String tag(String value) {
        return value==null || value.isEmpty()?"-":CoopChecksum.sha256Text(value).substring(0,16);
    }
    public static void change(String stage,String key,Supplier<String> state) {
        if (!Boolean.getBoolean("coop.cutAudit")) return;
        try {
            String id=stage+" ref="+tag(key);
            String next=state.get();
            synchronized (recent) {
                if(next.equals(recent.get(id)))return;
                if(recent.size()>=2048 && !recent.containsKey(id))recent.remove(recent.keySet().iterator().next());
                recent.put(id,next);
                CoopLog.info(CoopCutTrace.class,"Coop cut #"+(++seq)+" us="+((System.nanoTime()-origin)/1000)
                        +" "+id+" "+next);
            }
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(CoopCutTrace.class,"Cut trace unavailable "+stage+" "+failure.getClass().getSimpleName());
        }
    }
}
