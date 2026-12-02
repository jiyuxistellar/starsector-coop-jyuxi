package coop.combat;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/** Applies a checked host baseline to an ordinary delegated NPC ally mirror. */
final class CoopNativeAllyPreparation {
    static final long WAIT_MILLIS = 4_000L;
    private CoopNativeAllyPreparation() {}

    record RestoredQuery(String round, String proof, String target, String ally, String nonce) {
        RestoredQuery {
            if (!CoopEncounterTargetHolds.validId(round) || !CoopEncounterTargetHolds.validId(target)
                    || !CoopEncounterTargetHolds.validId(ally) || ally.equals(target)
                    || !proof.matches("[0-9a-f-]{36}") || !nonce.matches("[0-9a-f-]{36}"))
                throw new IllegalArgumentException("invalid restored allied pursuit query");
        }
    }

    static final class RestoredPending {
        final String round, proof, target;
        final String nonce = java.util.UUID.randomUUID().toString();
        final Map<String, String> expected;
        final Map<String, CampaignFleetAPI> candidates;
        final Map<String, CoopNativeAllyLoss.Fleet> replies = new LinkedHashMap<>();
        final long deadline;
        InteractionDialogAPI opened;

        RestoredPending(String round, String proof, String target, Map<String, String> expected,
                                      Map<String, CampaignFleetAPI> candidates, long now) {
            this.round = round;
            this.proof = proof;
            this.target = target;
            this.expected = Map.copyOf(expected);
            this.candidates = Map.copyOf(candidates);
            this.deadline = now + WAIT_MILLIS;
        }

        boolean matches(String round, String proof, String target) {
            return this.round.equals(round) && this.proof.equals(proof) && this.target.equals(target);
        }

        void accept(RestoredQuery query, CoopNativeAllyLoss.Fleet state, long now) {
            if (!matches(query.round(), query.proof(), query.target()) || !nonce.equals(query.nonce())
                    || !candidates.containsKey(query.ally()) || now >= deadline || replies.containsKey(query.ally())) return;
            if (state == null || expected.get(query.ally()).equals(state.fingerprint())) replies.put(query.ally(), state);
        }
    }

    static final class Pending {
        final String round;
        final InteractionDialogAPI dialog;
        final BattleAPI battle;
        final Map<String, CampaignFleetAPI> allies;
        final long deadline;
        final Map<String, CoopNativeAllyLoss.Fleet> replies = new LinkedHashMap<>();

        Pending(String round, InteractionDialogAPI dialog, BattleAPI battle,
                Map<String, CampaignFleetAPI> allies, long now) {
            this.round = round;
            this.dialog = dialog;
            this.battle = battle;
            this.allies = Map.copyOf(allies);
            this.deadline = now + WAIT_MILLIS;
        }

        boolean matches(String round, InteractionDialogAPI dialog, BattleAPI battle) {
            return this.round.equals(round) && this.dialog == dialog && this.battle == battle;
        }

        void accept(String ally, CoopNativeAllyLoss.Fleet baseline) {
            if (allies.containsKey(ally) && !replies.containsKey(ally)) replies.put(ally, baseline);
        }

        boolean ready(long now) {
            return replies.size() == allies.size() || now >= deadline;
        }
    }

    static boolean apply(CampaignFleetAPI mirror, Function<FleetMemberAPI, String> memberId,
                         CoopNativeAllyLoss.Fleet canonical) {
        var members = new LinkedHashMap<String, FleetMemberAPI>();
        for (var member : mirror.getFleetData().getMembersListCopy()) {
            String id = memberId.apply(member);
            if (id == null || !canonical.members().containsKey(id) || members.putIfAbsent(id, member) != null) return false;
        }
        if (!canonical.members().keySet().equals(members.keySet())) return false;

        var cargo = mirror.getCargo();
        int crew = canonical.crew() - cargo.getCrew();
        int marines = canonical.marines() - cargo.getMarines();
        if (crew > 0) cargo.addCrew(crew);
        else if (crew < 0) cargo.removeCrew(-crew);
        if (marines > 0) cargo.addMarines(marines);
        else if (marines < 0) cargo.removeMarines(-marines);
        members.forEach((id, member) -> {
            var state = canonical.members().get(id);
            var personnel = member.getCrewComposition();
            if (Float.compare(personnel.getCrew(), state.crew()) != 0) personnel.setCrew(state.crew());
            if (Float.compare(personnel.getMarines(), state.marines()) != 0) personnel.setMarines(state.marines());
            var repair = member.getRepairTracker();
            if (Float.compare(repair.getCR(), state.cr()) != 0) repair.setCR(state.cr());
            var status = member.getStatus();
            if (Float.compare(status.getHullFraction(), state.hull()) != 0) status.setHullFraction(state.hull());
        });
        return canonical.equals(CoopNativeAllyLoss.read(mirror, memberId));
    }
}
