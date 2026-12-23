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
            return new Pledge((String) row.get("payer"), Math.toIntExact(((Number) row.get("amount")).longValue()), (String) row.get("key"));
        }
    }

    static boolean orderDebit(CareerTransfers.Effect effect) {
        if (!"CREDITS".equals(effect.kind()) || effect.quantity()>=0 || !effect.id().endsWith(".debit")) return false;
        String id=effect.id();
        return id.length()>43 && id.charAt(36)=='.' && id.substring(37,id.length()-6).matches("[0-9]{1,2}")
                && id.substring(0,36).matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}");
    }
    static boolean bound(String order,int price,List<Pledge> pledges) {
        long total=0;
        if (pledges.size()>32) return false;
        for (int i=0;i<pledges.size();i++) {
            var p=pledges.get(i);
            if (!(order+"."+i).equals(p.key()) || p.payer()==null || p.payer().isBlank()
                    || p.amount()<=0 || (total+=p.amount())>price) return false;
        }
        return true;
    }
    private boolean recorded(Pledge p,boolean refund) {
        var expected=new CareerTransfers.Effect(refund?p.refund():p.debit(),p.payer(),"CREDITS","","",
                refund?p.amount():-p.amount());
        return transfers.belongsTo(expected);
    }
    private boolean conflict(Pledge p,boolean refund) {
        String id=refund?p.refund():p.debit();
        return (transfers.isQueued(id) || !"PENDING".equals(transfers.status(id))) && !recorded(p,refund);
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
            if (recorded(pledge,false) && "APPLIED".equals(transfers.status(pledge.debit()))) {
                locked += pledge.amount();
                if (recorded(pledge,true) && "APPLIED".equals(transfers.status(pledge.refund()))) refunded += pledge.amount();
            }
        }
        return new CareerOrders.Payment(offered, locked, refundable ? locked - refunded : 0, refunded);
    }

    Funding debit(List<Pledge> pledges, int price) {
        if (pledges.stream().anyMatch(p->conflict(p,false) || transfers.isQueued(p.refund())
                || !"PENDING".equals(transfers.status(p.refund())))) return Funding.REFUND;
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
            if (conflict(pledge,false) || conflict(pledge,true)
                    || transfers.isQueued(pledge.refund()) && !"APPLIED".equals(transfers.status(pledge.debit()))) {
                review=true;continue;
            }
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
