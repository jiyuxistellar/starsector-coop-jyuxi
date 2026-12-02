package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

import static coop.compat.CoopNexCommandLedger.json;

/** The acting guest keeps the original native hull in its save until the authoritative decision arrives. */
final class NativeDiktatHullEscrow {
    private static final String KEY = "coop.career.diktatGuestHull.v1.";

    private enum State { DETACHING, DETACHED, RECONCILING, RELEASED, ROLLED_BACK }

    private record Local(NativeDiktatHandoverLedger.Escrow proof, State state, FleetMemberAPI ship) {
        Local at(State next) { return new Local(proof, next, ship); }
    }

    private final Map<String, Object> save;
    private final String scope;
    private final String player;

    NativeDiktatHullEscrow(Map<String, Object> save, String campaign, String player) {
        this(save, campaign, "", player);
    }

    NativeDiktatHullEscrow(Map<String, Object> save, String campaign, String authority, String player) {
        this.save = save;
        this.player = CareerBoard.word(player, 160);
        scope = KEY + CareerBoard.hash(json(List.of(CareerBoard.word(campaign, 200),
                CareerBoard.bounded(authority, 160), this.player)));
    }

    NativeDiktatHandoverLedger.Escrow preview(NativeDiktatHandoverLedger.Offer offer, CampaignFleetAPI actor,
                                            Function<FleetMemberAPI, String> capture) {
        if (!player.equals(offer.owner()) || !usable(actor)) return null;
        var nativeShip = exact(actor, offer.member());
        if (nativeShip == null || actor.getFleetData().getMembersListCopy().size() < 2) return null;
        String condition = capture.apply(nativeShip);
        return condition == null ? null : NativeDiktatHandoverLedger.Escrow.capture(offer, condition);
    }

    NativeDiktatHandoverLedger.Escrow detach(NativeDiktatHandoverLedger.Entry decision, CampaignFleetAPI actor,
                                           Function<FleetMemberAPI, String> capture) {
        var offer = decision.offer();
        boolean decided = decision.stage() == NativeDiktatHandoverLedger.Stage.COMMITTING
                || decision.stage() == NativeDiktatHandoverLedger.Stage.OWNER_AUTHORIZED
                || decision.stage() == NativeDiktatHandoverLedger.Stage.OWNER_ATTACHED
                || decision.stage() == NativeDiktatHandoverLedger.Stage.COMMITTED;
        if (!decided && decision.stage() != NativeDiktatHandoverLedger.Stage.APPROVED
                && decision.stage() != NativeDiktatHandoverLedger.Stage.ESCROWED) return null;
        if (!player.equals(offer.owner()) || !usable(actor)) return null;
        var local = read(offer.token());
        if (local == null) {
            var nativeShip = exact(actor, offer.member());
            if (nativeShip == null || actor.getFleetData().getMembersListCopy().size() < 2) return null;
            // Past the durable commit decision, consume the same original ID even if an earlier
            // guest save has different fittings or readiness. Approval still uses exact condition.
            if (!decided && !decision.escrow().condition().equals(capture.apply(nativeShip))) return null;
            local = new Local(decision.escrow(), State.DETACHING, nativeShip);
            write(local);
        }
        if (!decision.escrow().equals(local.proof())) return null;
        if (local.state() == State.DETACHED || local.state() == State.RECONCILING || local.state() == State.RELEASED)
            return hasId(actor, offer.member()) ? null : local.proof();
        if (local.state() != State.DETACHING) return null;
        var nativeShip = local.ship();
        if (nativeShip.getFleetData() == actor.getFleetData()) {
            if (nativeShip != exact(actor, offer.member()) || actor.getFleetData().getMembersListCopy().size() < 2
                    || !decided && !local.proof().condition().equals(capture.apply(nativeShip))) return null;
            actor.getFleetData().removeFleetMember(nativeShip);
        }
        if (nativeShip.getFleetData() != null || hasId(actor, offer.member())) return null;
        write(local.at(State.DETACHED));
        return local.proof();
    }

    boolean reconcile(NativeDiktatHandoverLedger.Entry decision, CampaignFleetAPI actor,
                      Function<FleetMemberAPI, String> capture, Predicate<NativeDiktatHandoverLedger.Escrow> onReconcile) {
        var offer = decision.offer();
        if (!player.equals(offer.owner()) || !usable(actor)) return false;
        var local = read(offer.token());
        if ((local == null || local.state() == State.DETACHING)
                && decision.stage() == NativeDiktatHandoverLedger.Stage.COMMITTED) {
            if (detach(decision, actor, capture) == null) return false;
            local = read(offer.token());
        }
        if (local == null || !local.proof().offer().equals(offer)
                || decision.escrow() != null && !local.proof().equals(decision.escrow())) return false;
        if (decision.stage() != NativeDiktatHandoverLedger.Stage.COMMITTED) return false;
        if (hasId(actor, offer.member())) return false;
        if (local.state() == State.RELEASED) return true;
        if (local.state() != State.DETACHED && local.state() != State.RECONCILING) return false;
        if (local.state() == State.DETACHED) {
            // The callback consumes the stock personal effects using its own operation receipt.
            write(local.at(State.RECONCILING));
        }
        if (!onReconcile.test(local.proof())) return false;
        write(new Local(local.proof(), State.RELEASED, null));
        return true;
    }

    NativeDiktatHandoverLedger.Escrow pending(NativeDiktatHandoverLedger.Entry decision) {
        var local = read(decision.offer().token());
        return local != null && (local.state() == State.DETACHED || local.state() == State.RECONCILING
                || local.state() == State.RELEASED) && local.proof().equals(decision.escrow()) ? local.proof() : null;
    }

    FleetMemberAPI originalForOwnerDelivery(NativeDiktatHandoverLedger.Entry decision) {
        var local = read(decision.offer().token());
        return local != null && local.state() == State.DETACHED && local.proof().equals(decision.escrow())
                ? local.ship() : null;
    }

    boolean approvalOutdated(NativeDiktatHandoverLedger.Entry decision, CampaignFleetAPI actor,
                             Function<FleetMemberAPI, String> capture) {
        if (decision.stage() != NativeDiktatHandoverLedger.Stage.APPROVED || !usable(actor)
                || !player.equals(decision.offer().owner())) return false;
        var ship = exact(actor, decision.offer().member());
        var local = read(decision.offer().token());
        return ship != null && (local == null || local.state() == State.DETACHING && local.ship() == ship)
                && (actor.getFleetData().getMembersListCopy().size() < 2
                || !decision.escrow().condition().equals(capture.apply(ship)));
    }

    boolean restore(NativeDiktatHandoverLedger.Entry decision, CampaignFleetAPI actor,
                    BiPredicate<FleetMemberAPI, String> restoreCondition) {
        var offer = decision.offer();
        if (decision.stage() != NativeDiktatHandoverLedger.Stage.CANCELLED || !player.equals(offer.owner())
                || !usable(actor)) return false;
        var local = read(offer.token());
        if (local == null) return true;
        if (!local.proof().offer().equals(offer)
                || decision.escrow() != null && !local.proof().equals(decision.escrow())) return false;
        if (local.state() == State.ROLLED_BACK) return true;
        if (local.state() != State.DETACHING && local.state() != State.DETACHED) return false;
        var original = local.ship();
        if (exact(actor, offer.member()) != original) {
            if (hasId(actor, offer.member()) || original.getFleetData() != null) return false;
            // A stock readResolve can recalculate readiness while this object is off-roster.
            if (!restoreCondition.test(original, local.proof().condition())) return false;
            actor.getFleetData().addFleetMember(original);
        }
        if (exact(actor, offer.member()) != original || original.getFleetData() != actor.getFleetData()) return false;
        write(new Local(local.proof(), State.ROLLED_BACK, null));
        return true;
    }

    private Local read(String token) {
        if (!(save.get(scope + "." + token) instanceof List<?> row)) return null;
        return new Local(NativeDiktatHandoverLedger.Escrow.read(CoopJson.parseObject((String) row.get(0))),
                State.valueOf((String) row.get(1)), row.size() > 2 ? (FleetMemberAPI) row.get(2) : null);
    }

    private void write(Local local) {
        var row = new ArrayList<>(List.<Object>of(json(local.proof().wire()), local.state().name()));
        if (local.ship() != null) row.add(local.ship());
        save.put(scope + "." + local.proof().offer().token(), row);
    }

    private static boolean usable(CampaignFleetAPI actor) {
        return actor != null && actor.isAlive() && !actor.isDespawning() && !actor.isInHyperspaceTransition()
                && actor.getBattle() == null && actor.getFleetData() != null;
    }

    private static boolean hasId(CampaignFleetAPI actor, String id) {
        return actor.getFleetData().getMembersListCopy().stream().anyMatch(ship -> id.equals(ship.getId()));
    }

    private static FleetMemberAPI exact(CampaignFleetAPI actor, String id) {
        FleetMemberAPI match = null;
        for (var candidate : actor.getFleetData().getMembersListCopy()) {
            if (!id.equals(candidate.getId())) continue;
            if (match != null || candidate.getHullSpec() == null
                    || !"ziggurat".equals(candidate.getHullSpec().getBaseHullId())) return null;
            match = candidate;
        }
        return match;
    }
}
