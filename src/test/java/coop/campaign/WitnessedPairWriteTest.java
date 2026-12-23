package coop.campaign;

import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import org.junit.jupiter.api.Test;
import static coop.testing.GraphWorld299.api;
import static org.junit.jupiter.api.Assertions.*;

class WitnessedPairWriteTest {
    boolean installed,surveyed,active,reject,blocked;
    int writes;
    final MarketConditionAPI condition=api(MarketConditionAPI.class,(k,a)->switch(k) {
        case "getId" -> "luddic_majority";
        case "isSurveyed" -> surveyed;
        case "setSurveyed" -> {surveyed=(boolean)a[0];yield null;}
        default -> null;
    });
    final MarketAPI m=api(MarketAPI.class,(k,a)->switch(k) {
        case "isConditionSuppressed" -> blocked;
        case "hasIndustry","hasSubmarket" -> installed;
        case "getSpecificCondition" -> active && "new".equals(a[0]) ? condition:null;
        case "hasCondition" -> active;
        case "addCondition" -> {assertFalse(active);active=true;yield "new";}
        case "removeSpecificCondition" -> {assertEquals("new",a[0]);active=false;yield null;}
        case "addIndustry" -> {
            if(reject)throw new IllegalStateException("native failure");
            assertTrue(surveyed && active);assertEquals("commerce",a[0]);writes++;installed=true;yield null;
        }
        default -> null;
    });
    @Test void refusalBeforeInstallationCanRetryWithoutRegranting() {
        reject=true;
        assertEquals("native failure",assertThrows(IllegalStateException.class,
            ()->CoopCampaignReplicator.addWitnessedCommercialPair(m)).getMessage());
        assertFalse(active);assertFalse(installed);
        reject=false;CoopCampaignReplicator.addWitnessedCommercialPair(m);
        assertTrue(active && surveyed && installed);
        assertThrows(IllegalStateException.class,()->CoopCampaignReplicator.addWitnessedCommercialPair(m));
        assertTrue(active && installed);assertEquals(1,writes);
    }
    @Test void suppressedOrEditedAfterReviewLeavesNoChange() {
        blocked=true;
        assertThrows(IllegalStateException.class,()->CoopCampaignReplicator.addWitnessedCommercialPair(m));
        assertFalse(active);blocked=false;active=true;
        assertThrows(IllegalStateException.class,()->CoopCampaignReplicator.addWitnessedCommercialPair(m));
        assertTrue(active);assertEquals(0,writes);
    }
}
