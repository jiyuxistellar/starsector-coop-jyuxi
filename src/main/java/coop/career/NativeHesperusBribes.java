package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopJson;

import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import static coop.compat.CoopNexCommandLedger.json;

/** The stock Hesperus bar fee, payer's attitude change, and the shared access marker. */
final class NativeHesperusBribes {
    static final String MARKER = "$lpp_didHesperusShrineBribe";
    private static final int FEE = 2000;

    private enum Phase {
        DEBIT("等待信用点回执"), ATTITUDE("等待个人性格回执"), MARKING("等待交通管制许可"),
        APPROVED("已取得交通管制许可，可参访圣地"), FINISHED("贿赂后的参访已完成"),
        REFUNDING("等待原出资者退款"), REFUNDED("贿赂未完成"), REVIEW("贿赂记录待核对");

        final String label;
        Phase(String label) { this.label = label; }
    }

    enum AttitudeAction { QUEUE, WAIT, CONFIRM, REFUND, REVIEW }

    static AttitudeAction attitudeAction(String receipt, boolean canPay, boolean queued) {
        return switch (receipt) {
            case "PENDING" -> canPay ? AttitudeAction.QUEUE : queued ? AttitudeAction.WAIT : AttitudeAction.REFUND;
            case "APPLIED" -> AttitudeAction.CONFIRM;
            case "REFUSED" -> AttitudeAction.REFUND;
            default -> AttitudeAction.REVIEW;
        };
    }

    private record Bribe(String id, String payer, Phase phase) {
        Bribe with(Phase state) { return new Bribe(id, payer, state); }

        CareerTransfers.Effect debit() { return new CareerTransfers.Effect(id + ".debit", payer, "CREDITS", "", "", -FEE); }
        CareerTransfers.Effect refund() { return new CareerTransfers.Effect(id + ".refund", payer, "CREDITS", "", "", FEE); }
        CareerTransfers.Effect attitude() {
            return new CareerTransfers.Effect(id + ".attitude", payer, NativeHesperusReply.KIND, NativeHesperusReply.BRIBE, "", 1);
        }

        String encode() { return json(Map.of("id", id, "payer", payer, "phase", phase.name())); }
    }

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String, String> attempts;

    NativeHesperusBribes(SectorAPI sector, CareerTransfers transfers) {
        this.sector = sector;
        this.transfers = transfers;
        attempts = CareerBoard.table(sector.getPersistentData(), "hesperusBribes");
    }

    private Bribe get(String mission) {
        String raw = attempts.get(mission);
        if (raw == null) return null;
        var row = CoopJson.parseObject(raw);
        return new Bribe((String) row.get("id"), (String) row.get("payer"), Phase.valueOf((String) row.get("phase")));
    }

    boolean available(String mission) {
        Bribe bribe = get(mission);
        return bribe == null || bribe.phase() == Phase.REFUNDED;
    }

    boolean blocksTransfer(String mission) {
        Bribe bribe = get(mission);
        return bribe != null && bribe.phase() != Phase.REFUNDED && bribe.phase() != Phase.FINISHED;
    }

    String note(String mission, String player) {
        Bribe bribe = get(mission);
        return bribe != null && bribe.payer().equals(player) ? bribe.phase().label : "";
    }

    boolean begin(String mission, String player) {
        if (player == null || player.isBlank() || !available(mission)) return false;
        save(mission, new Bribe("hesperus-bribe." + UUID.randomUUID(), player, Phase.DEBIT));
        return true;
    }

    void advance(String mission, Predicate<String> canPay, Predicate<String> canApprove) {
        Bribe bribe = get(mission);
        if (bribe == null) return;
        switch (bribe.phase()) {
            case DEBIT -> debit(mission, bribe, canPay, canApprove);
            case ATTITUDE -> attitude(mission, bribe, canPay, canApprove);
            case MARKING -> mark(mission, bribe, canApprove);
            case REFUNDING -> refund(mission, bribe);
            case APPROVED, FINISHED, REFUNDED, REVIEW -> { }
        }
    }

    private void debit(String mission, Bribe bribe, Predicate<String> canPay, Predicate<String> canApprove) {
        var effect = bribe.debit();
        if (!canPay.test(bribe.payer())) {
            refund(mission, bribe);
            return;
        }
        switch (transfers.status(effect.id())) {
            case "PENDING" -> transfers.queue(effect);
            case "APPLIED" -> {
                Bribe next = bribe.with(Phase.ATTITUDE);
                save(mission, next);
                attitude(mission, next, canPay, canApprove);
            }
            case "REFUSED" -> save(mission, bribe.with(Phase.REFUNDED));
            default -> save(mission, bribe.with(Phase.REVIEW));
        }
    }

    private void attitude(String mission, Bribe bribe, Predicate<String> canPay, Predicate<String> canApprove) {
        var effect = bribe.attitude();
        String receipt = transfers.status(effect.id());
        boolean pending = "PENDING".equals(receipt);
        boolean allowed = pending && canPay.test(bribe.payer());
        boolean queued = pending && !allowed && transfers.isQueued(effect.id());
        switch (attitudeAction(receipt, allowed, queued)) {
            case QUEUE -> transfers.queue(effect);
            case WAIT -> { }
            case CONFIRM -> {
                Bribe next = bribe.with(Phase.MARKING);
                save(mission, next);
                mark(mission, next, canApprove);
            }
            case REFUND -> refund(mission, bribe);
            case REVIEW -> save(mission, bribe.with(Phase.REVIEW));
        }
    }

    private void mark(String mission, Bribe bribe, Predicate<String> canApprove) {
        var global = sector.getMemoryWithoutUpdate();
        if (global == null) return;
        if (!"APPLIED".equals(transfers.status(bribe.debit().id()))
                || !"APPLIED".equals(transfers.status(bribe.attitude().id()))) {
            save(mission, bribe.with(Phase.REVIEW));
            return;
        }
        if (!global.getBoolean(MARKER)) {
            if (!canApprove.test(bribe.payer())) {
                save(mission, bribe.with(Phase.REVIEW));
                return;
            }
            // Stock ReturnFromBar immediately clears the temporary market flag. Only the native
            // permanent marker survives the local shuttle scene.
            global.set(MARKER, true);
        }
        if (global.getBoolean(MARKER)) save(mission, bribe.with(Phase.APPROVED));
    }

    private void refund(String mission, Bribe bribe) {
        var debit = bribe.debit();
        if (!transfers.isQueued(debit.id()) || "REFUSED".equals(transfers.status(debit.id()))) {
            save(mission, bribe.with(Phase.REFUNDED));
            return;
        }
        switch (transfers.status(debit.id())) {
            case "PENDING" -> save(mission, bribe.with(Phase.REFUNDING));
            case "APPLIED" -> {
                var refund = bribe.refund();
                transfers.queue(refund);
                Phase result = switch (transfers.status(refund.id())) {
                    case "PENDING" -> Phase.REFUNDING;
                    case "APPLIED" -> Phase.REFUNDED;
                    default -> Phase.REVIEW;
                };
                save(mission, bribe.with(result));
            }
            default -> save(mission, bribe.with(Phase.REVIEW));
        }
    }

    boolean reviewable(String mission, String actor) {
        var row = get(mission);
        return row != null && row.payer().equals(actor) && row.phase() == Phase.REVIEW;
    }

    void recheck(String mission, Predicate<String> canPay, Predicate<String> canApprove) {
        var row = get(mission);
        Phase phase;
        if (transfers.isQueued(row.refund().id())) {
            transfers.recheck(row.refund());
            phase = Phase.REFUNDING;
        } else if ("APPLIED".equals(transfers.status(row.attitude().id()))) {
            phase = Phase.MARKING;
        } else if (transfers.isQueued(row.attitude().id())) {
            transfers.recheck(row.attitude());
            phase = Phase.ATTITUDE;
        } else {
            transfers.recheck(row.debit());
            phase = Phase.DEBIT;
        }
        save(mission, row.with(phase));
        advance(mission, canPay, canApprove);
    }

    boolean permitsVisit(String mission, String player) {
        Bribe bribe = get(mission);
        var global = sector.getMemoryWithoutUpdate();
        return bribe != null && bribe.phase() == Phase.APPROVED && bribe.payer().equals(player)
                && global != null && global.getBoolean(MARKER) && !global.getBoolean("$lpp_snuckIntoHesperusShrine");
    }

    void finishedVisit(String mission, String player) {
        if (permitsVisit(mission, player)) save(mission, get(mission).with(Phase.FINISHED));
    }

    private void save(String mission, Bribe bribe) { attempts.put(mission, bribe.encode()); }
}
