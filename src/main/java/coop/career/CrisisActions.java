package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PEAvertInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionManager;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel.RaidStageStatus;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel.PunExOutcome.AVERTED;

final class CrisisActions {
    private static final Set<String> IN_PROGRESS = Set.of("PAY", "REFUND", "REFUNDED", "APPLYING", "AVERTING");

    private final CareerTransfers transfers;
    private final Map<String, String> requests;

    CrisisActions(SectorAPI sector, CareerTransfers transfers) {
        this.transfers = transfers;
        requests = CareerBoard.table(sector.getPersistentData(), "crisis");
    }

    private static int price(PunitiveExpeditionIntel intel) {
        var data = PunitiveExpeditionManager.getInstance().getDataFor(intel.getFaction());
        int attempts = data == null ? 1 : data.numAttempts;
        return (int) Math.min(PEAvertInteractionDialogPluginImpl.BRIBE_MAX,
                Math.pow(2, attempts) * PEAvertInteractionDialogPluginImpl.BRIBE_MULT);
    }

    private static boolean open(PunitiveExpeditionIntel intel) {
        return intel != null && intel.getRouteSourceId() != null && !intel.getRouteSourceId().isBlank()
                && intel.getCurrentStage() == 0 && intel.getOutcome() == null && !intel.isFailed()
                && !intel.isEnded() && !intel.isEnding() && intel.getOrganizeStage() != null
                && intel.getOrganizeStage().getStatus() == RaidStageStatus.ONGOING;
    }

    List<Card> cards(Map<String, ?> live) {
        var result = new ArrayList<Card>();
        for (var entry : live.entrySet()) {
            if (!(entry.getValue() instanceof PunitiveExpeditionIntel intel) || !open(intel)) continue;
            String raw = requests.get(entry.getKey());
            String state = raw == null ? "" : (String) CoopJson.parseObject(raw).get("state");
            int quote = price(intel);
            String status = switch (state) {
                case "" -> "远征集结中";
                case "REVIEW" -> "费用或原生结果待核对";
                case "REFUNDED" -> "费用已退回";
                default -> "等待结算";
            };
            List<Choice> choices = state.isEmpty()
                    ? List.of(new Choice("BRIBE", "支付 " + quote + " 信用点和 1 故事点")) : List.of();
            String target = intel.getTarget() == null ? "" : intel.getTarget().getId();
            result.add(Card.of("crisis." + entry.getKey(), 8, intel.getSmallDescriptionTitle(), "费用由提出贿赂的玩家支付",
                    "", target, status, intel.getRouteSourceId() + "|" + quote, choices));
        }
        return result;
    }

    String request(String player, String id, PunitiveExpeditionIntel intel) {
        if (!open(intel) || requests.containsKey(id)) return "该远征已有决定";
        requests.put(id, CoopNexCommandLedger.json(Map.of("owner", player, "cost", price(intel),
                "state", "PAY", "route", intel.getRouteSourceId())));
        return "正在核对本人的信用点和故事点";
    }

    void advance(Map<String, ?> live) {
        for (String id : List.copyOf(requests.keySet())) {
            var row = CoopJson.parseObject(requests.get(id));
            String state = (String) row.get("state");
            if (!IN_PROGRESS.contains(state)) continue;

            String owner = (String) row.get("owner");
            int cost = ((Number) row.get("cost")).intValue();
            String prefix = "crisis." + id;
            var money = new CareerTransfers.Effect(prefix + ".credits", owner, "CREDITS", "", "", -cost);
            var point = new CareerTransfers.Effect(prefix + ".point", owner, "STORY", "", "", -1);
            var intel = live.get(id) instanceof PunitiveExpeditionIntel nativeIntel ? nativeIntel : null;
            String credits = transfers.status(money.id());
            String story = transfers.status(point.id());

            if ("PAY".equals(state) && open(intel) && matchesRoute(row, intel) && price(intel) == cost
                    && canPay(credits) && canPay(story)) {
                transfers.queue(money);
                transfers.queue(point);
                if ("PENDING".equals(credits) || "PENDING".equals(story)) continue;

                row.put("route", intel.getRouteSourceId());
                saveState(id, row, "APPLYING");
                state = "APPLYING";
            }
            if ("APPLYING".equals(state)) {
                // Legacy APPLYING can be resumed while the original expedition is visibly still open.
                // If it has closed we cannot attribute a native result to these debits.
                if (!"APPLIED".equals(credits) || !"APPLIED".equals(story)
                        || !open(intel) || !matchesRoute(row, intel) || price(intel) != cost) {
                    saveState(id, row, "REVIEW");
                    continue;
                }
                // RC8's setter writes the outcome without callbacks. Record that write before
                // aborting the organizer or invoking the native ending callback.
                intel.setOutcome(AVERTED);
                row.put("route", intel.getRouteSourceId());
                saveState(id, row, "AVERTING");
                state = "AVERTING";
            }
            if ("AVERTING".equals(state)) {
                if (!"APPLIED".equals(credits) || !"APPLIED".equals(story)) {
                    saveState(id, row, "REVIEW");
                } else {
                    finishAverting(id, row, intel);
                }
                continue;
            }

            // Older saves marked a refund complete when its transfers were only queued.
            if ("PAY".equals(state)) saveState(id, row, "REFUND");
            credits = refundStatus(money, prefix + ".refundCredits");
            story = refundStatus(point, prefix + ".refundPoint");
            if ("PENDING".equals(credits) || "PENDING".equals(story)) {
                saveState(id, row, "REFUND");
            } else {
                saveState(id, row, "APPLIED".equals(credits) && "APPLIED".equals(story) ? "REFUNDED" : "REVIEW");
            }
        }
    }

    private static boolean matchesRoute(Map<String, Object> row, PunitiveExpeditionIntel intel) {
        return !row.containsKey("route") || intel.getRouteSourceId().equals(row.get("route"));
    }

    private static boolean canPay(String status) {
        return "PENDING".equals(status) || "APPLIED".equals(status);
    }

    private void finishAverting(String id, Map<String, Object> row, PunitiveExpeditionIntel intel) {
        if (intel == null || !row.containsKey("route") || !row.get("route").equals(intel.getRouteSourceId())
                || intel.getCurrentStage() != 0 || intel.getOutcome() != AVERTED || intel.getOrganizeStage() == null) {
            saveState(id, row, "REVIEW");
            return;
        }
        var organizer = intel.getOrganizeStage();
        if (organizer.getStatus() == RaidStageStatus.ONGOING
                && !intel.isFailed() && !intel.isEnding() && !intel.isEnded()) organizer.abort();
        if (organizer.getStatus() != RaidStageStatus.FAILURE) {
            saveState(id, row, "REVIEW");
            return;
        }
        if (!intel.isFailed() && !intel.isEnding() && !intel.isEnded()) intel.forceFail(false);
        if (intel.getFailStage() != 0 || (!intel.isEnding() && !intel.isEnded())) {
            saveState(id, row, "REVIEW");
            return;
        }

        // Native ending is observable. A display failure must never reopen the bribe.
        saveState(id, row, "AVERTED");
        if (!intel.isEnded()) {
            Object previous = intel.getListInfoParam();
            try {
                intel.sendUpdate(PunitiveExpeditionIntel.OUTCOME_UPDATE, null);
            } finally {
                intel.setListInfoParam(previous);
            }
        }
    }

    private String refundStatus(CareerTransfers.Effect debit, String refundId) {
        if (!transfers.isQueued(debit.id())) return "APPLIED";
        String status = transfers.status(debit.id());
        if ("REFUSED".equals(status)) return "APPLIED";
        if (!"APPLIED".equals(status)) return status;
        transfers.queue(new CareerTransfers.Effect(refundId, debit.player(), debit.kind(), "", "", -debit.quantity()));
        return transfers.status(refundId);
    }

    private void saveState(String id, Map<String, Object> row, String state) {
        if (state.equals(row.get("state"))) return;
        row.put("state", state);
        requests.put(id, CoopNexCommandLedger.json(row));
    }
}
