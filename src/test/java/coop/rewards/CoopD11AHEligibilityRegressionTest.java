package coop.rewards;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;

/** Uses only .66 APIs so identical tests can be run against the untouched baseline. */
class CoopD11AHEligibilityRegressionTest {
    @Test void explicitGuestOnlyRosterDoesNotSilentlyAddTheHost(){try(var r=new Rig()){
        r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.gs.localPlayerId()));
        assertEquals(Set.of(r.gs.localPlayerId()),CoopRewardJsonStrings.read(r.state().getJSONArray("players")));
    }}
    @Test void oneRecipientAutomaticallyReceivesAllRewardsWithoutSubmittingAClaim(){try(var r=new Rig()){
        r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.gs.localPlayerId()));
        assertTrue(r.state().getBoolean("resolved"));assertEquals(r.gs.localPlayerId(),r.state().getJSONArray("awards").getJSONObject(0).getString("winner"));
    }}
    @Test void nonparticipatingHostCannotSubmitARewardChoice(){try(var r=new Rig()){
        r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.gs.localPlayerId(),"second-guest"));
        assertThrows(IllegalArgumentException.class,()->r.h.submitChoice(r.state().getString("id"),Set.of("cargo-0")));
    }}
    private static class CoopRewardJsonStrings {
        static Set<String> read(CoopRewardJson.ArrayValue rows){Set<String> out=new HashSet<>();for(int i=0;i<rows.length();i++)out.add(rows.getString(i));return out;}
    }
}
