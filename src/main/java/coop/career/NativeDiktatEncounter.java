package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.net.CoopJson;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** One room order for the stock recipient. Closing a round is final, even if its prepare arrives late. */
final class NativeDiktatEncounter {
    record Order(long revision, String encounter, String round, String authority, boolean closed) {
        Order {
            if (revision < 1) throw new IllegalArgumentException("invalid patrol encounter revision");
            CareerBoard.word(encounter, 800);
            CareerBoard.word(round, 800);
            CareerBoard.word(authority, 160);
        }
        Order close() { return closed ? this : new Order(revision, encounter, round, authority, true); }
        List<Object> wire() { return List.of(revision, encounter, round, authority, closed ? "CLOSE" : "HOLD"); }
        static Order read(Object raw) {
            if (!(raw instanceof List<?> row) || row.size() != 5 || !(row.get(0) instanceof Long revision))
                throw new IllegalArgumentException("invalid patrol encounter order");
            if (!"CLOSE".equals(row.get(4)) && !"HOLD".equals(row.get(4)))
                throw new IllegalArgumentException("unknown patrol encounter operation");
            return new Order(revision, (String) row.get(1), (String) row.get(2), (String) row.get(3), "CLOSE".equals(row.get(4)));
        }
        boolean follows(Order prior) {
            if (prior == null) return true;
            if (revision == prior.revision) return equals(prior) || equals(prior.close());
            return revision > prior.revision && prior.closed;
        }
    }

    /** The active order is kept with the transfer even when the original peer or room reloads. */
    static final class Orders {
        private final Map<String,Object> save;
        private final String key;
        Orders(Map<String,Object> save, NativeDiktatHandoverLedger.Escrow proof) {
            this.save = save;
            key = "coop.diktatEncounter.v1." + proof.offer().token() + "." + proof.digest();
        }
        Order current() {
            return save.get(key) instanceof String raw ? Order.read(CoopJson.parse(raw)) : null;
        }
        String delegatedVersion(String encounter,String battle,String actor) {
            var order=current();
            if (order==null || order.closed() || !order.encounter().equals(encounter) || !order.round().equals(battle)
                    || !order.authority().equals(actor)) return "";
            var state=baseline(order);
            if (state==null || state.ships().isEmpty() || !state.roster().equals(state.ships().keySet())) return "";
            return coop.handshake.CoopChecksum.sha256Text(json(List.of(key,order.wire(),state.wire())));
        }
        Order request(String encounter, String round, String authority) {
            var prior = current();
            if (prior != null && !prior.closed())
                return prior.encounter().equals(encounter) && prior.round().equals(round)
                        && prior.authority().equals(authority) ? prior : null;
            if (prior != null && (prior.round().equals(round) || !confirmed(prior))) return null;
            var next = new Order(prior == null ? 1 : Math.incrementExact(prior.revision()), encounter, round, authority, false);
            save.put(key, json(next.wire()));
            save.remove(key + ".ack");
            save.remove(key + ".baseline");
            return next;
        }
        Order pursue(Order first, String round) {
            if (first == null || first.closed() || !first.equals(current()) || first.round().equals(round)) return null;
            var next = new Order(Math.incrementExact(first.revision()), first.encounter(), round, first.authority(), false);
            save.put(key, json(next.wire()));
            save.remove(key + ".baseline");
            save.remove(key + ".ack");
            return next;
        }
        void close(String encounter) {
            var order = current();
            if (order != null && !order.closed() && order.encounter().equals(encounter)) {
                save.put(key, json(order.close().wire()));
                save.remove(key + ".ack");
                save.remove(key + ".baseline");
            }
        }
        boolean accept(Order order, NativeDiktatPatrolState state) {
            if (order.closed() || state == null || !order.equals(current())) return false;
            var encoded = json(state.wire());
            var existing = save.putIfAbsent(key + ".baseline", encoded);
            return existing == null || encoded.equals(existing);
        }
        NativeDiktatPatrolState baseline(Order order) {
            if (order.closed() || !order.equals(current())) return null;
            return save.get(key + ".baseline") instanceof String raw
                    ? NativeDiktatPatrolState.read(CoopJson.parse(raw)) : null;
        }
        boolean armVictory(Order order) {
            if (order.closed() || !order.equals(current()) || withdrawn(order.encounter())) return false;
            save.put(key + ".victoryArmed", json(order.wire()));
            return true;
        }
        boolean armed(Order order) {
            return order != null && json(open(order).wire()).equals(save.get(key + ".victoryArmed"));
        }
        private static Order open(Order order) {
            return order.closed() ? new Order(order.revision(), order.encounter(), order.round(), order.authority(), false) : order;
        }
        Order withdrawal() {
            return save.get(key + ".withdrawal") instanceof String raw ? Order.read(CoopJson.parse(raw)) : null;
        }
        boolean withdrawn(String encounter) {
            var receipt = withdrawal();
            return receipt != null && receipt.encounter().equals(encounter);
        }
        boolean permitsPursuit(Order order) {
            return !withdrawn(order.encounter()) && (!armed(order)
                    || json(open(order).wire()).equals(save.get(key + ".pursuitOffered")));
        }
        boolean recordMenu(Order order, NativeDiktatVictory.Menu menu) {
            if (order == null || !order.equals(current()) || !armed(order)) return false;
            var original = open(order);
            String receipt = json(original.wire());
            if (menu == NativeDiktatVictory.Menu.PURSUE) {
                if (withdrawal() != null) return false;
                save.put(key + ".pursuitOffered", receipt);
                return true;
            }
            var prior = save.putIfAbsent(key + ".withdrawal", receipt);
            return prior == null || prior.equals(receipt);
        }
        boolean ownerWithdrew(Order order) {
            return order != null && order.equals(withdrawal()) && json(order.wire()).equals(save.get(key + ".withdrawalAck"));
        }
        boolean acknowledgeWithdrawal(Order order) {
            if (order == null || !order.equals(withdrawal())) return false;
            save.put(key + ".withdrawalAck", json(order.wire()));
            return true;
        }
        boolean acknowledgeClose(Order order) {
            if (!order.closed() || !order.equals(current())) return false;
            save.put(key + ".ack", json(order.wire()));
            return true;
        }
        boolean confirmed(Order order) { return json(order.wire()).equals(save.get(key + ".ack")); }
    }

    /** Native flags changed by one owner-side hold. Only registered, surviving members are restored. */
    static final class Hold {
        private Boolean priorAi, priorDespawn;
        private Map<String,Boolean> repairs;
        private String order;
        private String baseline;

        Order order() { return Order.read(CoopJson.parse(order)); }
        boolean continueAfterDamage(Order next, java.util.Set<String> survivors) {
            var prior = order();
            if (next.closed() || next.revision() != prior.revision() + 1 || !prior.encounter().equals(next.encounter())
                    || !prior.authority().equals(next.authority()) || prior.round().equals(next.round())
                    || !repairs.keySet().containsAll(survivors)) return false;
            repairs.keySet().retainAll(survivors);
            order = json(next.wire());
            baseline = null;
            return true;
        }
        boolean hasRoster(java.util.Set<String> expected) {
            return baseline != null && NativeDiktatPatrolState.read(CoopJson.parse(baseline)).roster().equals(expected);
        }
        boolean matches(Order requested, NativeDiktatPatrolState state) {
            return order().equals(requested) && json(state.wire()).equals(baseline);
        }
        static Hold capture(Order requested, CampaignFleetAPI fleet, Map<String,? extends FleetMemberAPI> members) {
            var hold = new Hold();
            hold.order = json(requested.wire());
            hold.priorAi = fleet.isDoNotAdvanceAI();
            hold.priorDespawn = fleet.isNoAutoDespawn();
            hold.repairs = new LinkedHashMap<>();
            members.forEach((id, member) -> hold.repairs.put(id, member.getRepairTracker().isSuspendRepairs()));
            return hold;
        }
        NativeDiktatPatrolState freeze(CampaignFleetAPI fleet, Map<String,? extends FleetMemberAPI> members,
                                       java.util.function.Supplier<NativeDiktatPatrolState> readback) {
            if (!repairs.keySet().equals(members.keySet())) return null;
            fleet.setDoNotAdvanceAI(true);
            fleet.setNoAutoDespawn(true);
            fleet.setNoEngaging(2f);
            members.values().forEach(member -> member.getRepairTracker().setSuspendRepairs(true));
            if (!Boolean.TRUE.equals(fleet.isDoNotAdvanceAI()) || !Boolean.TRUE.equals(fleet.isNoAutoDespawn())
                    || members.values().stream().anyMatch(m -> !m.getRepairTracker().isSuspendRepairs())) return null;
            if (baseline != null) return NativeDiktatPatrolState.read(CoopJson.parse(baseline));
            var state = readback.get();
            if (state == null || !state.roster().equals(members.keySet())) return null;
            state = state.withShips(members);
            baseline = json(state.wire());
            return state;
        }
        void release(CampaignFleetAPI fleet, Map<String,? extends FleetMemberAPI> members) {
            for (var row : members.entrySet()) {
                var tracker = row.getValue().getRepairTracker();
                var before = repairs.get(row.getKey());
                if (before != null && tracker.isSuspendRepairs()) tracker.setSuspendRepairs(before);
            }
            if (Boolean.TRUE.equals(fleet.isNoAutoDespawn())) fleet.setNoAutoDespawn(priorDespawn);
            if (Boolean.TRUE.equals(fleet.isDoNotAdvanceAI())) fleet.setDoNotAdvanceAI(priorAi);
        }
    }

    private NativeDiktatEncounter() {}
}
