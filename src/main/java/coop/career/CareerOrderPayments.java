package coop.career;

import coop.compat.CoopNexCommandLedger;

import java.util.List;
import java.util.Map;

/** Owns each contributor's debit and refund through the current career transfer ledger. */
final class CareerOrderPayments {
    enum Funding { WAITING, PAID, REFUND }
    enum Refund { WAITING, DONE, REVIEW }

    record Pledge(String payer, int amount, String key) {
        String debit() { return key + ".debit"; }
        String refund() { return key + ".refund"; }

        Map<String, Object> wire() {
            return Map.of("payer", payer, "amount", amount, "key", key);
        }

        static Pledge read(Object raw) {
            var row = CoopNexCommandLedger.map(raw);
            return new Pledge((String) row.get("payer"), ((Number) row.get("amount")).intValue(), (String) row.get("key"));
        }
    }

    private final CareerTransfers transfers;

    CareerOrderPayments(CareerTransfers transfers) {
        this.transfers = transfers;
    }

    static int total(List<Pledge> pledges) {
        return pledges.stream().mapToInt(Pledge::amount).sum();
    }

    CareerOrders.Payment read(List<Pledge> pledges, String player, boolean refundable) {
        int offered = 0;
        int locked = 0;
        int refunded = 0;
        for (var pledge : pledges) {
            if (!player.equals(pledge.payer())) continue;
            offered += pledge.amount();
            if ("APPLIED".equals(transfers.status(pledge.debit()))) locked += pledge.amount();
            if ("APPLIED".equals(transfers.status(pledge.refund()))) refunded += pledge.amount();
        }
        return new CareerOrders.Payment(offered, locked, refundable ? locked - refunded : 0, refunded);
    }

    Funding debit(List<Pledge> pledges, int price) {
        if (pledges.stream().map(Pledge::debit).map(transfers::status).anyMatch(CareerOrderPayments::refusedOrUncertain)) {
            return Funding.REFUND;
        }
        boolean settled = true;
        for (var pledge : pledges) {
            transfer(pledge.debit(), pledge.payer(), -pledge.amount());
            settled &= "APPLIED".equals(transfers.status(pledge.debit()));
        }
        return settled && total(pledges) == price ? Funding.PAID : Funding.WAITING;
    }

    Refund refund(List<Pledge> pledges) {
        boolean pending = false;
        boolean review = false;
        for (var pledge : pledges) {
            if (!transfers.isQueued(pledge.debit())) continue;
            String status = transfers.status(pledge.debit());
            if ("APPLIED".equals(status)) {
                transfer(pledge.refund(), pledge.payer(), pledge.amount());
                status = transfers.status(pledge.refund());
                review |= "REFUSED".equals(status);
            }
            review |= "REVIEW".equals(status);
            pending |= "PENDING".equals(status);
        }
        if (pending) return Refund.WAITING;
        return review ? Refund.REVIEW : Refund.DONE;
    }

    private static boolean refusedOrUncertain(String status) {
        return "REFUSED".equals(status) || "REVIEW".equals(status);
    }

    private void transfer(String id, String player, int credits) {
        transfers.queue(new CareerTransfers.Effect(id, player, "CREDITS", "", "", credits));
    }
}
