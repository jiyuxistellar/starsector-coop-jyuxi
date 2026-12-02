package coop.rewards;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11DNStoryExclusionReceiptTest {
    @Test void aPreviouslyWatchedMissionExcludedByNativeSpecGuardStopsWithoutSharingOrReplayingNativeMoney(){
        try(var r=new CoopD11DMMissionRewardsTest.Rig(3)){
            boolean[] blocked={false};var fake=new CoopD11DMMissionRewardsTest.Fake(){@Override public CoopSharedMissionRewards.Observation read(Object task){return blocked[0]?null:super.read(task);}};
            r.game.put(r.party.a,fake);r.recreate(r.party.a);var task=r.begin(r.party.a,CoopD11DMMissionRewardsTest.SURVEY,true);
            blocked[0]=true;r.finish(r.party.a,task);
            assertEquals(8000,fake.credits);assertEquals(0,r.game.get(r.party.host).credits);assertEquals(0,r.game.get(r.party.b).credits);assertTrue(fake.active.isEmpty());
            var local=new CoopRewardJson.ObjectValue(fake.store(CoopSharedMissionRewards.LOCAL).values().iterator().next());assertEquals("EXCLUDED",local.getString("phase"));assertEquals("REGISTERED",r.hostRow().getString("phase"));
        }
    }
}
