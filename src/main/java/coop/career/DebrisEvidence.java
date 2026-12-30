package coop.career;

import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import coop.save.CoopDebrisFence;
import coop.seed.CoopSeedSync;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** H can restore only an existing sealed local copy. No amounts, filenames or guest payloads are accepted. */
final class DebrisEvidence {
    static final String PREFIX = "debris-evidence.";
    private static final String OPS = "coop.career.debrisOperations.v1";
    private static final String RESULTS = "coop.career.debrisNativeResults.v1";
    private static final String COPIES = "coop.career.debrisResultCopies.v1";
    private static final String HOLD = "coop.guestSnapshots.debrisHold.v1";
    private static final CareerBoard.Choice RESTORE = new CareerBoard.Choice("RESTORE_DEBRIS_PROOF","核对房主备份并补回原始凭据");
    private DebrisEvidence() {}

    private static String digest(String value) { return CoopChecksum.sha256Text(value); }

    static Map<String,Object> verified(String ticket,Map<String,Object> row,String raw) {
        if (raw == null || !digest(raw).equals(row.get("seal")))
            throw new IllegalStateException("B16 missing/corrupt host native result");
        var result = CoopJson.parseObject(raw);
        var inputs = new LinkedHashMap<>(row);
        inputs.remove("seal");
        inputs.remove("inline");
        inputs.remove("writingField");
        inputs.remove("taken");
        inputs.remove("emptyAfterDebit");
        inputs.put("native","CALCULATING_DETACHED");
        inputs.put("state","PREPARED");
        if (!ticket.equals(row.get("ticket")) || !ticket.equals(result.get("ticket"))
                || !digest(json(inputs)).equals(result.get("input")))
            throw new IllegalStateException("B16 result is for another reservation");
        return result;
    }

    static void retain(Map<String,Object> save,String id,String raw) {
        var previous = CareerBoard.table(save,"debrisResultCopies").putIfAbsent(id,raw);
        if (previous != null && !previous.equals(raw) || !raw.equals(value(save,COPIES,id)))
            throw new IllegalStateException("B16 backup conflict or missing readback");
    }

    static boolean replace(Map<String,Object> save,String id,String raw) {
        try {
            var table = CareerBoard.table(save,"debrisNativeResults");
            var old = table.get(id);
            if (old != null && !raw.equals(old)) {
                var key=id+"."+digest(old);
                CareerBoard.table(save,"debrisRejectedResults").putIfAbsent(key,old);
                if (!old.equals(value(save,"coop.career.debrisRejectedResults.v1",key))) return false;
            }
            table.put(id,raw);
        } catch (RuntimeException interrupted) {
            // An interrupted put may have written the exact sealed result. Only
            // a direct read of that result can report success to the host.
            coop.util.CoopLog.warn(DebrisEvidence.class,"B16 evidence replacement interrupted "+id,interrupted);
        }
        return raw.equals(value(save,RESULTS,id));
    }

    private static String value(Map<String,Object> save,String table,String id) {
        return save.get(table) instanceof Map<?,?> m && m.get(id) instanceof String s ? s : null;
    }

    private static boolean valid(String ticket,Map<String,Object> row,String raw) {
        try { verified(ticket,row,raw); return true; }
        catch (RuntimeException damaged) { return false; }
    }

    private static CareerBoard.Card inspect(Map<String,Object> save,String id,String host) {
        try {
            var raw = value(save,OPS,id);
            var row = CoopDebrisFence.checked(raw);
            if (row.containsKey("visitDigest") && Set.of("PREPARED","RECONCILING").contains(row.get("state"))
                    && (!(save.get(DebrisVisitSave.PINS) instanceof Map<?,?> pins) || pins.get(id)==null))
                return CareerBoard.Card.of(PREFIX+id,5,"碎片场 · 存档待核",
                        "玩家 "+row.get("owner")+" 的操作 "+id+" 还未对上原始场地和货舱。请保留房主原档并核对存档分支，勿重新打捞。",
                        host,id,"等待场地与货舱核对",digest(raw),List.of());
            if (!"SEALED".equals(row.get("native"))) return null;
            var ticket = (String)row.get("ticket");
            var key = (List<?>)CoopJson.parse(ticket);
            var current = value(save,RESULTS,id);
            if (valid(ticket,row,current) || current == null && valid(ticket,row,(String)row.get("inline"))) return null;
            var copy = value(save,COPIES,id);
            boolean ok = key.size()==7 && "B16/1".equals(key.get(0)) && id.equals(key.get(6))
                    && UUID.fromString(id).toString().equals(id) && row.get("owner").equals(key.get(3))
                    && key.get(1).equals(save.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID))
                    && (!row.containsKey("inline") || Objects.equals(row.get("inline"),copy))
                    && valid(ticket,row,copy);
            var text = "玩家 "+key.get(3)+" 的操作 "+id+" 缺少可核验的事故扣料和原始货单。"
                    + (ok ? "房主可用本地备份补证，核对后再恢复货舱。"
                          : "房主需找回同一存档分支的原始凭据。保留原档，不要重开打捞。");
            return CareerBoard.Card.of(PREFIX+id,5,"碎片场 · 房主补证",text,host,id,
                    ok ? "有匹配的备份" : "等待房主查证",json(List.of(digest(raw),digest(Objects.toString(current,"")),
                            digest(Objects.toString(copy,"")))),ok ? List.of(RESTORE) : List.of());
        } catch (RuntimeException bad) {
            return CareerBoard.Card.of(PREFIX+CareerBoard.hash(id),5,"碎片场 · 登记损坏",
                    "房主需核对原操作登记和备份。损坏的记录已保留。",host,"","等待查证",id,List.of());
        }
    }

    static List<CareerBoard.Card> cards(Map<String,Object> save,String player,boolean host) {
        var cards = new ArrayList<CareerBoard.Card>();
        if (host && save.get(OPS) instanceof Map<?,?> rows) {
            for (Object key : rows.keySet()) if (key instanceof String id) {
                var card = inspect(save,id,player);
                if (card != null) cards.add(card);
            }
        } else if (!host && save.containsKey(HOLD)) {
            String id = "";
            boolean waiting=false;
            String prompt = "本地存根无法读取，请保留原档并由房主核对操作号。";
            try {
                var row = CoopDebrisFence.checked((String)save.get(HOLD));
                if (player.equals(row.get("owner"))) {
                    var key = (List<?>)CoopJson.parse((String)row.get("ticket"));
                    if (key.size()==7 && player.equals(key.get(3))
                            && key.get(1).equals(save.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID))
                            && UUID.fromString((String)key.get(6)).toString().equals(key.get(6))) id=(String)key.get(6);
                    prompt = "操作 "+key.get(6)+" 正在核对。请让房主在联机生涯情报中检查原始货单和回传凭据。"
                            + "如已换设备，请保留两端存档。离开页面不会取消或退款。";
                    if (row.get("checkout") instanceof Map<?,?> order) {
                        waiting=Set.of("MARKET","ACCEPTING","REVERSING").contains(row.get("phase"));
                        prompt = "市场订单 "+order.get("id")+" 与打捞操作 "+key.get(6)+" 同时待核。"
                                + switch ((String)row.get("phase")) {
                                    case "MARKET" -> row.containsKey("review")
                                            ? "房主库存写入结果待核，请保留原订单和存档。补证后将自动重查，不会重复扣货。"
                                            : "打捞已对齐，重连后自动查询房主的库存及原订单回执。";
                                    case "ACCEPTING" -> "房主已确认成交，正在核对本人货舱和钱包版本。";
                                    case "REVERSING" -> "房主已确认拒单，正在逐项退回原货物与信用点。";
                                    default -> "请先核对房主原单。若有额外交易或库存差异，请保留两端存档及交易凭据。";
                                };
                    } else if (coop.save.CoopDebrisMarket.pending(save))
                        prompt = "市场交易缺少原始回调凭据，请保留两端存档并核对原订单。不会依据余额差额退款。";
                }
            } catch (RuntimeException damaged) { /* Keep the read-only warning. */ }
            cards.add(CareerBoard.Card.of(DebrisReturnTransfer.SLOT,5,"碎片场 · 本人货舱待核",prompt,
                    player,id,"保留原存根",digest(Objects.toString(save.get(HOLD),"")),
                    id.isEmpty() || waiting?List.of():List.of(DebrisReturnTransfer.RECOVER)));
        }
        return cards;
    }

    static String request(Map<String,Object> save,String host,boolean authorized,CareerBoard.Card offered,CareerBoard.Choice choice) {
        String id = offered.target();
        if (!authorized || !RESTORE.equals(choice) || !offered.choices().contains(RESTORE)
                || !offered.equals(inspect(save,id,host))) return "操作或凭据已变化，请房主重新核对";
        if (!replace(save,id,value(save,COPIES,id))) return "未能核实原始凭据写入，请保留房主备份并重试。";
        return "已补回原始凭据，仍需按原单核对货舱。没有重新抽取、发货或退款。";
    }
}
