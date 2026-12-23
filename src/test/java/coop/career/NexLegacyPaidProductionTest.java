package coop.career;

import exerelin.campaign.intel.missions.remnant.RemnantCustomProductionContract;
import org.junit.jupiter.api.Test;

class NexLegacyPaidProductionTest {
    @Test
    void actualDNativeRemnantSupplierUsesTheSamePaidOrder() throws Exception {
        LegacyPaidProductionTest.settle(RemnantCustomProductionContract::new, "nex_cpcRem", "C");
    }
}
