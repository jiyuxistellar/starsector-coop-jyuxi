package coop.colony;

import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.BaseIndustry;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import coop.campaign.CoopWorldWire299;
import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import java.util.List;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.assertEquals;

class CoopColonyBuildProgressTest {
    @Test void constructionTimersCrossBothStableMarketAndPlanetAddresses() {
        String elapsed = "body-local|player\nindustry|UPGRADING|upgrade|31.25|90.5";
        var msg = CoopMessages.colonyBuildProgress("session", 12L, 72L, "market-local", elapsed).withSenderId("H");
        var sent = CoopWorldWire299.message(msg, new CoopWorldWire299.Ids(id -> id.replace("local", "wire"),
                id -> id.replace("local", "wire"), id -> id));
        var viewed = CoopWorldWire299.message(sent, new CoopWorldWire299.Ids(id -> id.replace("wire", "guest"),
                id -> id.replace("wire", "guest"), id -> id));
        var payload = CoopMessages.payload(viewed);
        assertEquals("market-guest", payload.requiredString("market"));
        assertEquals("body-guest|player\nindustry|UPGRADING|upgrade|31.25|90.5", payload.requiredString("buildProgress"));
        assertEquals("H", viewed.senderId());
    }

    @Test void mirrorsUseTheExactNativeTimerAndPreserveCompletedAndCapturedIndustries() {
        for (boolean upgrading : List.of(false, true)) {
            var original = new TimerIndustry(upgrading, 31.25f, 90.5f);
            var current = CoopColonyBuildProgress.capture(market("player", original));
            for (float starting : List.of(5f, 42f, 1f)) {
                var replica = new TimerIndustry(upgrading, starting, 70f);
                CoopColonyBuildProgress.apply(market("player", replica), current);
                assertEquals(31.25f, replica.getBuildProgress());
                assertEquals(90.5f, replica.duration());
                replica.building = false;
                replica.upgrading = false;
                replica.setBuildProgress(0f);
                CoopColonyBuildProgress.apply(market("player", replica), current);
                assertEquals(0f, replica.getBuildProgress());
            }
            var captured = new TimerIndustry(upgrading, 2f, 200f);
            CoopColonyBuildProgress.apply(market("hegemony", captured), current);
            assertEquals(2f, captured.getBuildProgress());
            assertEquals(200f, captured.duration());
        }
    }

    @Test void stableAddressesTranslateBothHalvesOfAManagementEditAndItsRejection() {
        var prior = new CoopColonyManagement.State("baseline", "market-local", "A", false,
                false, false, false, List.of(), List.of());
        var edited = new CoopColonyManagement.State("edit", "market-local", "A", true,
                false, false, false, List.of(), List.of());
        var ids = new CoopWorldWire299.Ids(id -> id.replace("local", "wire"), id -> id.replace("local", "wire"), id -> id);
        var wire = CoopWorldWire299.message(CoopMessages.colonyMgmtEdit("session", 12L, 72L, edited.encode(),
                prior.encode(), "body-local", "player", 4), ids);
        var payload = CoopMessages.payload(wire);
        assertEquals("market-wire", CoopColonyManagement.decode(payload.requiredString("baseline")).marketId());
        assertEquals("market-wire", CoopColonyManagement.decode(payload.requiredString("mgmt")).marketId());
        assertEquals("body-wire", payload.requiredString("planet"));
        assertEquals("player", payload.requiredString("faction"));
        assertEquals(4, payload.requiredLong("colonyRevision"));

        var rejected = CoopWorldWire299.message(CoopMessages.colonyMgmtRejected("session", 13L, 73L, "market-local", "edit"), ids);
        assertEquals("market-wire", CoopMessages.requiredPayloadString(rejected, "market"));
        assertEquals("edit", CoopMessages.requiredPayloadString(rejected, "rejectedEdit"));
    }

    private static MarketAPI market(String faction, TimerIndustry industry) {
        var planet = proxy(SectorEntityToken.class, (method, args) -> "getId".equals(method) ? "planet" : null);
        return proxy(MarketAPI.class, (method, args) -> switch (method) {
            case "getId" -> "market_planet";
            case "getFactionId" -> faction;
            case "getPrimaryEntity" -> planet;
            case "isPlayerOwned" -> true;
            case "isPlanetConditionMarketOnly" -> false;
            case "getIndustries" -> List.of(industry);
            case "getIndustry" -> industry;
            default -> null;
        });
    }

    private static final class TimerIndustry extends BaseIndustry {
        private boolean upgrading;
        private boolean building = true;
        private final IndustrySpecAPI spec = proxy(IndustrySpecAPI.class, (method, args) -> "getUpgrade".equals(method) ? "upgrade" : null);

        private TimerIndustry(boolean upgrading, float elapsed, float duration) {
            this.upgrading = upgrading;
            setBuildProgress(elapsed);
            buildTime = duration;
        }

        @Override public String getId() { return "industry"; }
        @Override public IndustrySpecAPI getSpec() { return spec; }
        @Override public void apply() {}
        @Override public boolean isBuilding() { return building; }
        @Override public boolean isUpgrading() { return upgrading; }
        float duration() { return buildTime; }
    }
}
