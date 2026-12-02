package coop.career;

import com.fs.starfarer.api.campaign.FactionAPI;
import exerelin.campaign.alliances.Alliance;
import exerelin.campaign.alliances.AllianceEventListener;
import exerelin.campaign.intel.AllianceVoteIntel;

/** Optional native bridge. The host owns the receipt, and Nexerelin owns the vote. */
final class NexAllianceVoteListener implements AllianceEventListener {
    private final NexAllianceVoteReceipts receipts;

    private NexAllianceVoteListener(NexAllianceVoteReceipts receipts) { this.receipts = receipts; }

    static Object create(NexAllianceVoteReceipts receipts) { return new NexAllianceVoteListener(receipts); }

    @Override public void reportAllianceVote(Alliance alliance, AllianceVoteIntel vote) {
        if (alliance != null && vote != null) receipts.observe(alliance.uuId, alliance.getName(), alliance.getMembersCopy(), vote);
    }

    @Override public void reportAllianceFormed(Alliance alliance, FactionAPI first, FactionAPI second) { }
    @Override public void reportFactionJoinedAlliance(Alliance alliance, FactionAPI faction) { }
    @Override public void reportFactionLeftAlliance(Alliance alliance, FactionAPI faction) { }
    @Override public void reportAlliancesMerged(Alliance into, Alliance other) { }
    @Override public void reportAllianceDissolved(Alliance alliance) { }
}
