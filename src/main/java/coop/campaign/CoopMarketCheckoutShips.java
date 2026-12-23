package coop.campaign;

import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.fleet.FleetMemberAPI;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Verifies each native hull and stages the roster changes before settling a sale. */
final class CoopMarketCheckoutShips {
    record Line(String id, String saleDetail, boolean mothballed, boolean crashMothballed, float priorCR) {
        Line {
            if (id == null || id.isBlank() || id.length() > 256 || saleDetail == null
                    || !Float.isFinite(priorCR))
                throw new IllegalArgumentException("invalid market hull");
            if (!saleDetail.isEmpty() && !id.equals(CoopShipDetail.decode(saleDetail).memberId()))
                throw new IllegalArgumentException("market hull id differs");
        }

        boolean buying() { return saleDetail.isEmpty(); }
        int quantity() { return buying() ? 1 : -1; }
        String wireId(String actor) { return CoopMemberIds.wireId(actor, id); }

        String wireDetail(String actor) {
            return buying() ? "" : CoopShipDetail.decode(saleDetail).withMemberId(wireId(actor)).encode();
        }

        List<String> encode() {
            return List.of(id, saleDetail, Boolean.toString(mothballed),
                    Boolean.toString(crashMothballed), Float.toHexString(priorCR));
        }

        static Line decode(Object raw) {
            if (!(raw instanceof List<?> fields) || fields.size() != 5)
                throw new IllegalArgumentException("invalid market hull line");
            return new Line((String) fields.get(0), (String) fields.get(1),
                    flag(fields.get(2)), flag(fields.get(3)), Float.parseFloat((String) fields.get(4)));
        }

        private static boolean flag(Object value) {
            if ("true".equals(value)) return true;
            if ("false".equals(value)) return false;
            throw new IllegalArgumentException("invalid market hull flag");
        }
    }

    record Change(FleetDataAPI roster, List<FleetMemberAPI> removed, List<FleetMemberAPI> added,
                  FleetMemberAPI flagship, boolean personal) {
        void apply() {
            removed.forEach(roster::removeFleetMember);
            added.forEach(roster::addFleetMember);
            var current = roster.getMembersListCopy();
            if (removed.stream().anyMatch(current::contains) || !current.containsAll(added))
                throw new IllegalStateException("native hull roster write");
            if (personal && (flagship == null || removed.contains(flagship))) roster.ensureHasFlagship();
        }

        void restore() {
            for (var member : added) if (roster.getMembersListCopy().contains(member)) roster.removeFleetMember(member);
            for (var member : removed) if (!roster.getMembersListCopy().contains(member)) roster.addFleetMember(member);
            var current = roster.getMembersListCopy();
            if (added.stream().anyMatch(current::contains) || !current.containsAll(removed))
                throw new IllegalStateException("native hull roster rollback");
            if (personal && flagship != null && !flagship.isFlagship()) roster.setFlagship(flagship);
        }
    }

    private CoopMarketCheckoutShips() { }

    static List<Line> capture(PlayerMarketTransaction transaction, CoopStoredShipDetails codec) {
        var lines = new ArrayList<Line>();
        var bought = transaction.getShipsBought();
        if (bought != null) for (var sale : bought) {
            lines.add(new Line(sale.getMember().getId(), "", false, false, 0f));
        }
        var sold = transaction.getShipsSold();
        if (sold != null) for (var sale : sold) {
            var member = sale.getMember();
            var detail = codec.captureShipDetail(member);
            var repair = member.getRepairTracker();
            if (detail == null || repair == null) throw new IllegalArgumentException("could not capture sold hull");
            lines.add(new Line(member.getId(), detail.encode(), repair.isMothballed(),
                    repair.isCrashMothballed(), repair.getCRPriorToMothballing()));
        }
        return lines;
    }

    static Change prepare(List<Line> lines, FleetDataAPI roster, CoopStoredShipDetails codec,
                          String local, String actor, boolean refund) {
        if (roster == null) throw new IllegalStateException("native market hull roster missing");
        var current = roster.getMembersListCopy();
        var removed = new ArrayList<FleetMemberAPI>();
        var added = new ArrayList<FleetMemberAPI>();
        var seen = new HashSet<String>();
        for (var line : lines) {
            String wire = line.wireId(actor);
            if (!seen.add(wire)) throw new IllegalArgumentException("duplicate market hull");
            var matches = current.stream().filter(member -> CoopMemberIds.matchesLocal(wire, member.getId(), local)).toList();
            if (line.buying()) {
                if (matches.size() != 1) throw new IllegalStateException("sold-out market hull " + wire);
                removed.add(matches.get(0));
            } else {
                if (!matches.isEmpty()) throw new IllegalStateException("market hull already in roster " + wire);
                var detail = CoopShipDetail.decode(line.saleDetail());
                if (!refund) detail = detail.withMemberId(wire);
                added.add(codec.rebuildForRecovery(detail, !refund || line.mothballed(),
                        refund && line.crashMothballed(), line.priorCR()));
            }
        }
        var flagship = refund ? current.stream().filter(FleetMemberAPI::isFlagship).findFirst().orElse(null) : null;
        return new Change(roster, removed, added, flagship, refund);
    }
}
