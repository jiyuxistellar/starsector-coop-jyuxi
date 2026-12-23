package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.util.MutableValue;
import org.junit.jupiter.api.Test;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class GuestMercenaryPatrolReportTest {
    @Test void aReceiptRequiresTheExactChangeToThePurchasersCreditsAndMarines() {
        var purchase = new GuestMercenaryPatrolReport.Purchase("port",15L,20_000,40);
        var credits = new MutableValue(80_000f);
        var cargo = proxy(CargoAPI.class,(name,args) -> switch (name) {
            case "getMarines" -> 90;
            case "getCredits" -> credits;
            default -> null;
        });
        var purchaser = proxy(CampaignFleetAPI.class,(name,args) -> name.equals("getCargo") ? cargo : null);
        assertEquals(purchase,GuestMercenaryPatrolReport.Purchase.read(purchase.wire()));
        assertTrue(GuestMercenaryPatrolReport.wins(purchaser,purchase,100_000f,50));
        assertFalse(GuestMercenaryPatrolReport.wins(purchaser,purchase,100_000f,90));
        assertFalse(GuestMercenaryPatrolReport.wins(purchaser,purchase,80_000f,50));
    }
}
