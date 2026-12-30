package coop;

import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.converters.*;
import com.thoughtworks.xstream.io.*;
import java.util.Map;

/** RC8 calls beforeGameSave outside its failure handler. Only the writer of the
 * temporary campaign can reject a prepared save without bringing down the room.
 * This transient token has no serialized representation and cannot be loaded. */
final class CoopSaveVeto {
    private static final String KEY = "coop.pendingSaveRejection";
    private record Rejection(String reason) {}

    // RC8 displays getMessage() verbatim in a fixed-size window. XStream normally
    // appends its entire debug block, including the same text a second time.
    // The original cause and seat are logged by beforeGameSave, before this write.
    private static final class SaveRefusal extends ConversionException {
        SaveRefusal(String detail) { super(detail); }
        @Override public String getMessage() { return getShortMessage(); }
    }

    // Match the original pre-publication refusal before whitespace or ID normalization.
    private static boolean pendingCareer(String detail) {
        String prefix = "保存前有待核联机业务，请处理后重试 联机消息待处理 CAREER #";
        if (detail == null || !detail.startsWith(prefix)) return false;
        String seq = detail.substring(prefix.length());
        if (!seq.matches("[1-9][0-9]{0,18}")) return false;
        return seq.length() < 19 || seq.compareTo(Long.toString(Long.MAX_VALUE)) <= 0;
    }

    private static String notice(String detail) {
        if (pendingCareer(detail))
            return "本次保存已取消。联机消息待处理，未生成新存档。请房主稍后重新保存。";
        String reason = detail == null ? "" : detail.strip();
        if (reason.isBlank()) reason = "请检查日志后重试";
        // Keep the seat prefix to distinguish peers without printing a full UUID.
        reason = reason.replaceAll("(?i)\\b([a-f0-9]{8})-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}\\b", "$1")
                       .replaceAll("\\s+", " ");
        String prefix = "个人档案与本次保存回执不符，请同步后重试 ";
        if (reason.startsWith(prefix)) {
            String rest = reason.substring(prefix.length());
            if (rest.contains(" / B16 碎片场原单尚未同步")) {
                reason = rest.substring(0, rest.indexOf(" / B16")) + " B16 原单未同步，请本人核对归档和货舱后再存";
            } else if (rest.contains("/世界事件不一致")) {
                reason = rest + "，请同步后再存";
            } else {
                reason = "个人档案回执不符，请同步后再存 " + rest;
            }
        }
        if (reason.codePointCount(0, reason.length()) > 36)
            reason = reason.substring(0, reason.offsetByCodePoints(0, 31)) + "…见日志";
        return "本次保存已取消。" + reason;
    }

    private Map<String,Object> data;
    private Rejection token;

    static void install(XStream stream) {
        stream.registerConverter(new Converter() {
            @Override public boolean canConvert(Class type) { return type == Rejection.class; }
            @Override public void marshal(Object value, HierarchicalStreamWriter writer, MarshallingContext context) {
                throw new SaveRefusal(((Rejection)value).reason());
            }
            @Override public Object unmarshal(HierarchicalStreamReader reader, UnmarshallingContext context) {
                throw new ConversionException("Incomplete co-op save");
            }
        }, XStream.PRIORITY_VERY_HIGH);
    }

    void arm(Map<String,Object> owner, RuntimeException cause) {
        if (owner == data && token != null && owner.get(KEY) == token) return;
        String detail = cause instanceof IllegalStateException ? cause.getMessage() : cause.getClass().getSimpleName();
        Rejection next = new Rejection(notice(detail));
        if (owner.putIfAbsent(KEY,next) != null) throw cause;
        token = next;
        data = owner;
        coop.presence.Flight.log("SAVE","VETO_ARMED","ABORT","HOLD","PRE_PUBLICATION","","","","","published",false,"refused",true);
    }

    boolean clear() {
        if (token == null) return false;
        if (data.get(KEY) == token) data.remove(KEY);
        data = null;
        token = null;
        return true;
    }
}
