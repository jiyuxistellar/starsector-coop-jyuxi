package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.List;
import java.util.function.Predicate;

/** Validates the recipient and installs the exact fleet projection named in one native patrol order. */
record NativeDiktatScene(String target, List<?> row, NativeDiktatEncounter.Order order,
                         NativeDiktatPatrolState baseline, CampaignFleetAPI patrol) {
    static NativeDiktatScene read(String target, String round, String authority, String encoded, CareerChannel.DiktatRecipient recipients) {
        if (encoded.length() > 140_000 || !(CoopJson.parse(encoded) instanceof List<?> row)
                || row.size() != 6 && row.size() != 7 || !target.equals(row.get(0))) return null;
        var order = NativeDiktatEncounter.Order.read(row.get(4));
        if (order.closed() || !round.equals(order.round()) || !authority.equals(order.authority())) return null;
        var baseline = NativeDiktatPatrolState.read(row.get(5));
        var patrol = recipients.tracked(target);
        if (patrol == null || patrol.isDespawning() || !patrol.isAlive() || baseline.ships().isEmpty()
                || !baseline.location().equals(CoopWorldIdentityRegistry.locationKey(patrol.getContainingLocation()))) return null;
        return new NativeDiktatScene(target, row, order, baseline, patrol);
    }

    NativeDiktatRecipientRoute route() {
        return row.size() == 7 ? NativeDiktatRecipientRoute.read((List<?>) row.get(6)) : null;
    }

    boolean install(String player, boolean authorityHere, boolean owned, CareerChannel.DiktatRecipient recipients,
                    NativeDiktatSurrenderGuest guest, NativeDiktatRoundReadback previous, Predicate<CampaignFleetAPI> retireDialog) {
        if (player.equals(row.get(1)) || owned) {
            return owned && player.equals(row.get(1)) && guest != null
                    && guest.hasFrozenScene((String) row.get(3), order, patrol, baseline);
        }
        if (patrol.getBattle() != null && authorityHere && follows(previous))
            return NativeDiktatPatrolProjection.matchesRoster(patrol, (String) row.get(2), baseline,
                    member -> recipients.battleMemberId(target, patrol, member))
                    && recipients.continueCombatPatrol(target, patrol, order.encounter(), order.round(), order.revision(), previous.order.round());
        return installNewProjection(recipients, retireDialog);
    }

    private boolean follows(NativeDiktatRoundReadback previous) {
        return previous != null && order.revision() == previous.order.revision() + 1
                && order.encounter().equals(previous.order.encounter()) && order.authority().equals(previous.order.authority())
                && previous.stillMatchesNative(patrol, previous.observed());
    }

    private boolean installNewProjection(CareerChannel.DiktatRecipient recipients, Predicate<CampaignFleetAPI> retireDialog) {
        if (patrol.getBattle() != null && (!retireDialog.test(patrol) || patrol.getBattle() != null)) return false;
        if (!recipients.reserveCombatPatrol(target, patrol, order.encounter(), order.round(), order.revision())) return false;
        boolean installed = false;
        try {
            installed = NativeDiktatPatrolProjection.install(patrol, (String) row.get(2), baseline,
                    member -> recipients.battleMemberId(target, patrol, member));
            return installed;
        } finally {
            if (!installed) recipients.releaseCombatPatrol(order.round());
        }
    }
}
