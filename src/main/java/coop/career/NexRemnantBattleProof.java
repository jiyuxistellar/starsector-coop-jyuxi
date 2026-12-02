package coop.career;

import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;

import java.util.Comparator;
import java.util.Map;

import static coop.career.CoopEncounterRounds.Casualties;

/** Reconciles exact, settled combat evidence without changing native bounty resolution. */
final class NexRemnantBattleProof {
    record Match(CoopEncounterRounds.Round round, Casualties casualties) {
        boolean pursuit() {
            return !round.parent().isEmpty();
        }
    }

    private NexRemnantBattleProof() { }

    static Match find(Map<String, Object> save, NexRemnantBountyTarget.Target binding, String owner) {
        if (binding.flagship().isEmpty()) return null;
        return CoopEncounterRounds.casualtiesForTarget(save, binding.fleet()).stream()
                .filter(fact -> fact.returnSettled()
                        && fact.campaignTimestamp() >= binding.observedAt()
                        && fact.memberIds().contains(binding.flagship()))
                .sorted(Comparator.comparingLong(Casualties::campaignTimestamp).thenComparing(Casualties::round))
                .map(fact -> match(save, binding, fact, owner))
                .filter(java.util.Objects::nonNull)
                .findFirst().orElse(null);
    }

    private static Match match(Map<String, Object> save, NexRemnantBountyTarget.Target binding,
                               Casualties fact, String owner) {
        var round = CoopEncounterRounds.get(save, fact.round());
        if (round == null || !round.targets().contains(binding.fleet()) || !round.authority().equals(fact.authority())
                || !owner.isEmpty() && !round.players().contains(owner)) return null;
        if (binding.commander().isEmpty()) {
            var defeated = CoopEncounterRounds.defeat(save, fact.round(), fact.target());
            if (defeated == null || !defeated.returnSettled() || !round.authority().equals(defeated.authority())
                    || defeated.campaignTimestamp() < binding.observedAt()) return null;
        }
        return new Match(round, fact);
    }

    static boolean nativeSuccess(BaseCustomBounty bounty) {
        return bounty.getCurrentStage() == BaseCustomBounty.Stage.COMPLETED
                && bounty.getResult() != null && bounty.getResult().success;
    }

    static void recordNativeHostPayout(CareerEntitlements entitlements, String mission, BaseCustomBounty bounty,
                                       Match match, String owner, String host) {
        // BaseHubMission's successful result records credits paid to the native player fleet.
        if (!host.equals(owner) || !match.round().players().contains(host) || !nativeSuccess(bounty)) return;
        int paid = bounty.getResult().reward;
        if (paid > 0 && paid <= 100_000_000) {
            entitlements.reserveAsset(mission, "remnant-native-payout", "余晖赏金", "原生赏金到账回执",
                    host, "CREDITS", "", "", paid, true);
        }
    }
}
