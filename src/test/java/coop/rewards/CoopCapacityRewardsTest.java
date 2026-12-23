package coop.rewards;

import coop.rewards.CoopRewardJson.ArrayValue;
import coop.session.CoopPlayerInfo;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class CoopCapacityRewardsTest {
    @Test void fourPartyLossRemainsWithOriginalOwnerAndRejectsExtraOrDuplicateEntries() {
        try (var rig = new Coop274LossDeliveryTest.Rig()) {
            var row = rig.row("round");
            String owner = row.getString("owner"), host = row.getString("producer");
            row.put("players",new ArrayValue(List.of(host,owner,"B","C")));
            CoopRewardLossDelivery.validate(row);
            rig.receive(row);
            rig.receive(row);
            assertEquals(1,rig.writes.get());
            for (var ids:List.of(List.of(host,owner,"B","C","D"),List.of(host,owner,"B","B"),List.of(host,"B","C","D"))) {
                row.put("players",new ArrayValue(ids));
                assertThrows(IllegalArgumentException.class,() -> CoopRewardLossDelivery.validate(row));
            }
        }
    }

    @ParameterizedTest @ValueSource(strings={"reserved","released","readmitted","unconfirmed"})
    void sharedTaskEligibilityIsSealedAtCompletion(String phase) {
        try(var r=new CoopD11DMMissionRewardsTest.Rig(4)) {
            var a=r.party.a;
            var b=r.party.b;
            var host=r.party.host.session;
            var reg=host.peerRegistry();
            var t=r.begin(b,CoopD11DMMissionRewardsTest.SURVEY,true);
            assertTrue(reg.markReconnecting(a.id()));
            if(!phase.equals("reserved")) {
                assertTrue(host.removePeer(a.id()));
                if (!phase.equals("released")) {
                    host.hostAcceptGuest(new CoopPlayerInfo(a.id(),"A"),3);
                    host.hostAcceptHandshakeForPeer(a.id());
                    if(phase.equals("readmitted"))reg.recordSeedLock(a.id(),123,"seed","fp");
                }
            }
            long atCommit=reg.membershipVersion();
            r.finish(b,t);
            boolean eligible=Set.of("reserved","readmitted").contains(phase);
            var row=r.hostRow();
            var members=CoopRewardCampaignLedger.strings(row.getJSONArray("players"));
            assertEquals(eligible,members.contains(a.id()));
            assertTrue(members.containsAll(Set.of(r.party.host.id(),b.id(),r.party.c.id())));
            assertEquals(eligible?4:3,row.getJSONArray("players").length());
            assertEquals(atCommit,row.getInt("membershipVersion"));
            if (phase.equals("released")) {
                host.hostAcceptGuest(new CoopPlayerInfo(a.id(),"A"),3);
                host.hostAcceptHandshakeForPeer(a.id());
                reg.recordSeedLock(a.id(),123,"seed","fp");
            }
            r.recreate(r.party.host);
            r.tick();
            assertEquals(members,CoopRewardCampaignLedger.strings(r.hostRow().getJSONArray("players")));
            assertEquals(eligible?8000:0,r.game.get(a).credits);
            assertEquals(eligible?1200:0,r.game.get(a).xp);
            assertEquals(8000,r.game.get(b).credits);
            assertEquals(1200,r.game.get(b).xp);
        }
    }
}
