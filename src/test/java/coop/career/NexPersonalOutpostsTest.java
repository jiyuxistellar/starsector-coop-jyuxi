package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import coop.fleet.CoopGuestMirrorHandle;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexPersonalOutpostsTest {
    @Test void constructionCostsAndInvalidatedSiteRefundsStayWithThePayingSeat() {
        var originalSector = Global.getSector();
        var originalSettings = Global.getSettings();
        var save = new HashMap<String,Object>();
        var alive = new AtomicBoolean(true);
        var location = proxy(StarSystemAPI.class,(name,args) -> name.equals("getFleets") ? List.of() : null);
        var site = proxy(PlanetAPI.class,(name,args) -> switch (name) {
            case "getId" -> "ore-planet";
            case "isAlive" -> alive.get();
            case "getStarSystem", "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(0,0);
            default -> null;
        });
        var clock = proxy(CampaignClockAPI.class,(name,args) -> null);
        var economy = proxy(EconomyAPI.class,(name,args) -> null);
        var sector = proxy(SectorAPI.class,(name,args) -> switch (name) {
            case "getClock" -> clock;
            case "getPersistentData" -> save;
            case "getEconomy" -> economy;
            case "getEntityById" -> "ore-planet".equals(args[0]) ? site : null;
            default -> null;
        });
        try {
            CoopGuestMirrorHandle.clear();
            Global.setSector(sector);
            Global.setSettings(proxy(SettingsAPI.class,(name,args) -> switch (name) {
                case "getInt" -> 50;
                case "loadJSON", "getMergedJSONForMod" -> new org.json.JSONObject();
                case "getMergedSpreadsheetDataForMod", "getJSONArray" -> new org.json.JSONArray();
                default -> null;
            }));
            for (var actor : List.of("A","B","C")) {
                CoopGuestMirrorHandle.publish(actor,proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
                    case "isAlive" -> true;
                    case "getContainingLocation" -> location;
                    case "getLocation" -> new Vector2f(10,10);
                    default -> null;
                }));
            }
            var transfers = new CareerTransfers(save,"H");
            var outposts = new NexPersonalOutposts(sector,"H",transfers);
            for (var actor : List.of("H","A","B","C")) outposts.observe(actor,Map.of("outpostBuildSite","ore-planet"));
            assertTrue(outposts.cards("H").isEmpty());
            var offer = outposts.cards("C").get(0);
            assertEquals("前哨站、材料或现场状态已变化",outposts.execute("B",offer,"build"));
            assertEquals("已登记个人前哨施工",outposts.execute("C",offer,"build"));
            outposts.advance();
            var charges = transfers.pending("C");
            assertEquals(5,charges.size());
            assertEquals(1,charges.stream().filter(effect -> effect.kind().equals(NexPersonalOutposts.CREW_PROOF)).count());
            var supplies = charges.stream().filter(effect -> Commodities.SUPPLIES.equals(effect.item())).findFirst().orElseThrow();
            assertEquals(-50,supplies.quantity());
            transfers.acknowledge("B",supplies.id(),"APPLIED");
            assertEquals("PENDING",transfers.status(supplies.id()));
            for (var charge : charges) transfers.acknowledge("C",charge.id(),charge == supplies ? "APPLIED" : "REFUSED");
            alive.set(false);
            outposts = new NexPersonalOutposts(sector,"H",transfers);
            outposts.advance();
            var refunds = transfers.pending("C");
            assertEquals(1,refunds.size());
            var refund = refunds.get(0);
            assertEquals(50,refund.quantity());
            assertEquals(supplies.id()+".refund",refund.id());
            for (String other : List.of("H","A","B")) assertTrue(transfers.pending(other).isEmpty());
            transfers.acknowledge("C",refund.id(),"APPLIED");
            outposts.advance();
            outposts.advance();
            assertTrue(transfers.pending("C").isEmpty());
            assertTrue(outposts.snapshot("C").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSettings(originalSettings);
            Global.setSector(originalSector);
        }
    }

    @Test void upkeepPreservesTheNativeMonthlyQuoteAcrossEconomyTicks() {
        for (int iterations : List.of(1,2,3,7,10)) {
            int sum = 0;
            for (int index=0;index<iterations;index++) sum += NexLinkedOutpostIntel.installment(31_001,index,iterations);
            assertEquals(31_001,sum);
            assertEquals(0,NexLinkedOutpostIntel.installment(31_001,iterations,iterations));
        }
        String order = "88888888-1888-4888-8888-888888888888";
        assertTrue(NexPersonalOutposts.validUpkeep("outpost."+order+".upkeep.206-12-2","","",3000));
        assertFalse(NexPersonalOutposts.validUpkeep("outpost."+order+".upkeep.206-13-2","","",3000));
        assertTrue(NexPersonalOutposts.validDisposal("outpost."+order+".dispose.0",order,"[40,30,30,1]",1));
        assertFalse(NexPersonalOutposts.validDisposal("outpost."+order+".dispose.0",order,"[40,30,30]",1));
    }
}
