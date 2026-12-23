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
import java.util.LinkedHashMap;
import java.util.UUID;

import static com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel.PunExOutcome.AVERTED;

final class CrisisActions {
    static final String FAVOR = "EXPEDITION_FAVOR";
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
            var prior = raw == null ? Map.<String,Object>of() : CoopJson.parseObject(raw);
            String state = (String) prior.getOrDefault("state", "");
            int quote = price(intel);
            String status = switch (state) {
                case "" -> "远征集结中";
                case "REVIEW" -> "费用或原生结果待核对";
                case "REFUNDED" -> "费用已退回";
                default -> "等待结算";
            };
            List<Choice> choices = state.isEmpty() || refunded(prior)
                    ? List.of(new Choice("BRIBE", "支付 " + quote + " 信用点和 1 故事点"),
                            new Choice("FAVORS", "动用本人关系阻止远征（要求" + PEAvertInteractionDialogPluginImpl.MIN_REP.getDisplayName() + "，消耗 " + Math.round(100 * PEAvertInteractionDialogPluginImpl.REP_COST) + " 点声望）")) : List.of();
            String target = intel.getTarget() == null ? "" : intel.getTarget().getId();
            result.add(Card.of("crisis." + entry.getKey(), 8, intel.getSmallDescriptionTitle(), "信用点、故事点或势力声望由行动者承担",
                    "", target, status, intel.getRouteSourceId() + "|" + quote + "|" + prior.getOrDefault("attempt", ""), choices));
        }
        return result;
    }

    String request(String player, String id, PunitiveExpeditionIntel intel) {
        return request(player, id, intel, "BRIBE");
    }

    String request(String player, String id, PunitiveExpeditionIntel intel, String choice) {
        if (!open(intel) || !Set.of("BRIBE", "FAVORS").contains(choice)) return "该远征已有决定";
        var prior = requests.get(id);
        if (prior != null && !refunded(CoopJson.parseObject(prior))) return "该远征已有决定";
        var row = new LinkedHashMap<String,Object>();
        row.put("owner", player);
        row.put("cost", price(intel));
        row.put("state", "PAY");
        row.put("route", intel.getRouteSourceId());
        if ("FAVORS".equals(choice)) {
            if (intel.getFaction() == null || intel.getFaction().getId() == null) return "远征势力已变化";
            row.put("faction", intel.getFaction().getId());
        }
        if (prior != null) row.put("attempt", UUID.randomUUID().toString());
        requests.put(id, CoopNexCommandLedger.json(row));
        return "FAVORS".equals(choice) ? "正在核对本人对远征势力的声望" : "正在核对本人的信用点和故事点";
    }

    private static boolean refunded(Map<String,Object> row) {
        return "REFUNDED".equals(row.get("state")) && "yes".equals(row.get("confirmedRefund"));
    }

    static boolean validFavor(String id, String faction, String payload, int amount) {
        return id.startsWith("crisis.") && !faction.isBlank() && payload.isEmpty()
                && (id.endsWith(".favor") && amount == -1 || id.endsWith(".undoFavor") && amount == 1);
    }

    static String applyFavor(CareerTransfers.Effect effect, String hash) {
        var sector = com.fs.starfarer.api.Global.getSector();
        if (effect.quantity() < 0) {
            return coop.campaign.CoopPersonalReputation.spendFactionFavor(sector, effect.player(), effect.id(), hash,
                    effect.item(), PEAvertInteractionDialogPluginImpl.REP_COST, PEAvertInteractionDialogPluginImpl.MIN_REP);
        }
        return coop.campaign.CoopPersonalReputation.applyFaction(sector, effect.player(), effect.id(), hash,
                effect.item(), PEAvertInteractionDialogPluginImpl.REP_COST, null);
    }

    void advance(Map<String, ?> live) {
        for (String id : List.copyOf(requests.keySet())) {
            var row = CoopJson.parseObject(requests.get(id));
            String state = (String) row.get("state");
            if (!IN_PROGRESS.contains(state) || refunded(row)) continue;

            String owner = (String) row.get("owner");
            int cost = ((Number) row.get("cost")).intValue();
            String prefix = "crisis." + id + (row.containsKey("attempt") ? "." + row.get("attempt") : "");
            String faction = (String) row.get("faction");
            var payment = faction == null ? new CareerTransfers.Effect(prefix + ".credits", owner, "CREDITS", "", "", -cost)
                    : new CareerTransfers.Effect(prefix + ".favor", owner, FAVOR, faction, "", -1);
            var point = faction == null ? new CareerTransfers.Effect(prefix + ".point", owner, "STORY", "", "", -1) : null;
            var intel = live.get(id) instanceof PunitiveExpeditionIntel nativeIntel ? nativeIntel : null;
            String paid = transfers.status(payment.id());
            String story = point == null ? "APPLIED" : transfers.status(point.id());

            if ("PAY".equals(state) && open(intel) && matchesRoute(row, intel) && validTerms(intel, cost, faction)
                    && canPay(paid) && canPay(story)) {
                transfers.queue(payment);
                if (point != null) transfers.queue(point);
                if ("PENDING".equals(paid) || "PENDING".equals(story)) continue;

                row.put("route", intel.getRouteSourceId());
                saveState(id, row, "APPLYING");
                state = "APPLYING";
            }
            if ("APPLYING".equals(state)) {
                // Legacy APPLYING can be resumed while the original expedition is visibly still open.
                // If it has closed we cannot attribute a native result to these debits.
                if (!"APPLIED".equals(paid) || !"APPLIED".equals(story)
                        || !open(intel) || !matchesRoute(row, intel) || !validTerms(intel, cost, faction)) {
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
                if (!"APPLIED".equals(paid) || !"APPLIED".equals(story)) {
                    saveState(id, row, "REVIEW");
                } else {
                    finishAverting(id, row, intel);
                }
                continue;
            }

            // Older saves marked a refund complete when its transfers were only queued.
            if ("PAY".equals(state)) saveState(id, row, "REFUND");
            paid = refundStatus(payment, prefix + (faction == null ? ".refundCredits" : ".undoFavor"));
            story = point == null ? "APPLIED" : refundStatus(point, prefix + ".refundPoint");
            if ("PENDING".equals(paid) || "PENDING".equals(story)) {
                saveState(id, row, "REFUND");
            } else {
                if ("APPLIED".equals(paid) && "APPLIED".equals(story)) {
                    row.put("confirmedRefund", "yes");
                    row.put("state", "REFUNDED");
                    requests.put(id, CoopNexCommandLedger.json(row));
                } else saveState(id, row, "REVIEW");
            }
        }
    }

    private static boolean validTerms(PunitiveExpeditionIntel intel, int cost, String faction) {
        return faction == null ? price(intel) == cost : intel.getFaction() != null && faction.equals(intel.getFaction().getId());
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
        transfers.queue(new CareerTransfers.Effect(refundId, debit.player(), debit.kind(), debit.item(), "", -debit.quantity()));
        return transfers.status(refundId);
    }

    private void saveState(String id, Map<String, Object> row, String state) {
        if (state.equals(row.get("state"))) return;
        row.put("state", state);
        requests.put(id, CoopNexCommandLedger.json(row));
    }
}
