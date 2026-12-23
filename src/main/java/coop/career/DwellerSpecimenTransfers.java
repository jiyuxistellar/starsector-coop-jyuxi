package coop.career;

import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static coop.compat.CoopNexCommandLedger.json;

/** Transfer one existing specimen. Credits and unlocks belong to the original native actions. */
final class DwellerSpecimenTransfers {
    static final String PREFIX = "dwellerSpecimen.";
    static final String EFFECT = "DWELLER_SPECIMEN";
    private static final List<String> ITEMS = List.of(
            "shrouded_substrate", "shrouded_mantle", "shrouded_lens", "shrouded_thunderhead");
    private static final Map<String, String> LABELS = Map.of(
            "shrouded_substrate", "渊幕基质", "shrouded_mantle", "渊幕外衣样本",
            "shrouded_lens", "渊幕透镜样本", "shrouded_thunderhead", "渊幕雷暴样本");

    private final Map<String, String> orders;
    private final CareerTransfers transfers;
    private final Supplier<Map<String, String>> players;
    private final Predicate<String> online;

    DwellerSpecimenTransfers(Map<String, Object> save, CareerTransfers transfers,
                             Supplier<Map<String, String>> players, Predicate<String> online) {
        orders = CareerBoard.table(save, "dwellerSpecimenTransfers");
        this.transfers = transfers;
        this.players = players;
        this.online = online;
    }

    private record Transfer(String id, String giver, String recipient, String item, String phase) {
        boolean blocks() { return java.util.Set.of("OPEN","REVIEW","RETURN").contains(phase); }
        CareerTransfers.Effect refund() {
            return new CareerTransfers.Effect(id+".specimen.refund",giver,EFFECT,item,"",1);
        }
        CareerTransfers.Effect effect(boolean debit) {
            return new CareerTransfers.Effect(id + (debit ? ".specimen.debit" : ".specimen.receive"),
                    debit ? giver : recipient, EFFECT, item, "", debit ? -1 : 1);
        }
        String wire() {
            return json(Map.of("id", id, "giver", giver, "recipient", recipient, "item", item, "phase", phase));
        }
        Transfer phase(String value) { return new Transfer(id, giver, recipient, item, value); }
        static Transfer read(String raw) {
            var row = CoopJson.parseObject(raw);
            return new Transfer((String) row.get("id"), (String) row.get("giver"), (String) row.get("recipient"),
                    (String) row.get("item"), (String) row.get("phase"));
        }
    }

    List<CareerBoard.Card> cards(String player) {
        var result = new ArrayList<CareerBoard.Card>();
        var pending = orders.values().stream().map(Transfer::read).filter(t -> t.blocks()
                && (t.giver().equals(player) || t.recipient().equals(player))).toList();
        for (var order : pending) {
            result.add(CareerBoard.Card.of(PREFIX + order.id(), 3, LABELS.get(order.item()),
                    "交接已登记。收件人重新上线时会继续核收。", player, order.recipient(),
                    order.phase().equals("REVIEW") ? "交接待核对" : "等待物品回执", order.wire(), reviewChoices(player,order)));
        }
        var targets = players.get().entrySet().stream().filter(e -> !e.getKey().equals(player) && online.test(e.getKey()))
                .map(e -> new CareerBoard.Choice(choice(e.getKey()), "把一份样本交给 " + e.getValue())).toList();
        if (targets.isEmpty()) return result;
        for (String item : ITEMS) {
            if (pending.stream().anyMatch(t -> item.equals(t.item()) && player.equals(t.giver()))) continue;
            result.add(CareerBoard.Card.of(PREFIX + item, 3, "移交" + LABELS.get(item),
                    "从本人舰队货舱取一份，交给所选玩家。", player, item, "可移交", item, targets));
        }
        return result;
    }

    private List<CareerBoard.Choice> reviewChoices(String player,Transfer order) {
        if (!"REVIEW".equals(order.phase())) return List.of();
        var options=new ArrayList<CareerBoard.Choice>();
        options.add(new CareerBoard.Choice("RECHECK","核对原样本扣除和签收"));
        if (player.equals(order.giver()) && "APPLIED".equals(transfers.status(order.effect(true).id()))
                && "REFUSED".equals(transfers.status(order.effect(false).id())) && !transfers.isQueued(order.refund().id()))
            options.add(new CareerBoard.Choice("RETURN","收件人已拒收，退回本人的原样本"));
        return options;
    }

    String execute(String player, CareerBoard.Card card, String option) {
        if (java.util.Set.of("RECHECK","RETURN").contains(option)) {
            String id=card.id().substring(PREFIX.length());
            String saved=orders.get(id);
            if (saved==null || !cards(player).contains(card)) return "样本交接回执已变化";
            var row=Transfer.read(saved);
            if (!player.equals(row.giver()) && !player.equals(row.recipient())
                    || reviewChoices(player,row).stream().noneMatch(choice->choice.id().equals(option))) return "该交接无法复核";
            if ("RETURN".equals(option) || transfers.isQueued(row.refund().id())) {
                transfers.recheck(row.refund());
                orders.put(id,row.phase("RETURN").wire());
            } else {
                transfers.recheck(row.effect(true));
                transfers.recheck(row.effect(false));
                orders.put(id,row.phase("OPEN").wire());
            }
            return "已提交本人参与的原样本回执";
        }
        String item = card.id().substring(PREFIX.length());
        if (!ITEMS.contains(item) || !player.equals(card.owner()) || !online.test(player)
                || orders.values().stream().map(Transfer::read).anyMatch(t -> t.blocks() && t.giver().equals(player)
                        && t.item().equals(item))) return "该样本有待核对的交接，或当前无法移交";
        String recipient = players.get().keySet().stream().filter(id ->
                !id.equals(player) && online.test(id) && option.equals(choice(id))).findFirst().orElse(null);
        if (recipient == null) return "接收玩家已变化";
        var transfer = new Transfer(UUID.randomUUID().toString(), player, recipient, item, "OPEN");
        orders.put(transfer.id(), transfer.wire());
        transfers.queue(transfer.effect(true));
        return "已登记，正在核对本人货舱中的样本";
    }

    void advance() {
        orders.replaceAll((id, raw) -> {
            var row = Transfer.read(raw);
            if ("RETURN".equals(row.phase())) {
                var refund=row.refund();
                transfers.queue(refund);
                return switch(transfers.status(refund.id())) {
                    case "APPLIED" -> row.phase("RETURNED").wire();
                    case "REFUSED","REVIEW" -> row.phase("REVIEW").wire();
                    default -> raw;
                };
            }
            if (!"OPEN".equals(row.phase())) return raw;
            var debit = row.effect(true);
            transfers.queue(debit);
            String status = transfers.status(debit.id());
            if ("REFUSED".equals(status)) return row.phase("NOT_SENT").wire();
            if ("REVIEW".equals(status)) return row.phase("REVIEW").wire();
            if (!"APPLIED".equals(status)) return raw;
            var receive = row.effect(false);
            transfers.queue(receive);
            return switch (transfers.status(receive.id())) {
                case "APPLIED" -> row.phase("DONE").wire();
                case "REFUSED", "REVIEW" -> row.phase("REVIEW").wire();
                default -> raw;
            };
        });
    }

    static boolean valid(String id, String item, String payload, int count) {
        return ITEMS.contains(item) && payload.isEmpty()
                && (count == -1 && id.matches("[a-f0-9-]{36}\\.specimen\\.debit")
                    || count == 1 && id.matches("[a-f0-9-]{36}\\.specimen\\.(receive|refund)"));
    }

    static String move(Map<String,Object> book, CareerTransfers.Effect effect, CargoAPI cargo, String legacy) {
        var item = new SpecialItemData(effect.item(), null);
        var type = CargoAPI.CargoItemType.SPECIAL;
        float before = CareerAssetCheckpoint.readBack(() -> cargo.getQuantity(type, item));
        if (!Float.isFinite(before) || before < 0) return "WAIT";
        int quantity = effect.quantity();
        float after = before + quantity;
        if (legacy != null) {
            var old = CoopJson.parseObject(legacy);
            if ("APPLYING".equals(old.get("state"))) {
                float expected = Float.parseFloat((String) old.get("after"));
                if (before == expected) return CareerAssetCheckpoint.record(book,effect,"APPLIED",Map.of("legacy",1));
                if (after != expected) return "REVIEW";
            }
        }
        if (!Float.isFinite(after) || after < 0 || (double) after - before != quantity) return "REFUSED";
        return CareerAssetCheckpoint.write(book,effect,before,after,() -> cargo.getQuantity(type,item),
                () -> adjust(cargo,item,quantity), ignored -> adjust(cargo,item,-quantity),
                Map.of("after",Float.toHexString(after)));
    }

    private static void adjust(CargoAPI cargo, SpecialItemData item, int quantity) {
        if (quantity > 0) cargo.addSpecial(item, quantity);
        else cargo.removeItems(CargoAPI.CargoItemType.SPECIAL, item, -quantity);
    }

    private static String choice(String recipient) { return "SPECIMEN." + CareerBoard.hash(recipient); }
}
