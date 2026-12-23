package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import coop.colony.CoopColonyProvenance;
import coop.fleet.CoopGuestMirrorHandle;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexFleetRequestPortsTest {
    @Test void aRemotePersonalOrCommissionedPortIsBoundToTheCorrectGuest() throws Exception {
        var playerFaction = faction("player");
        var hegemony = faction("hegemony");
        var pirates = faction("pirates");
        var ownedA = port("a-port", playerFaction, "A");
        var ownedB = port("b-port", playerFaction, "B");
        var ownedC = port("c-port", playerFaction, "C");
        var commission = port("commission", hegemony, "");
        var unavailable = port("foreign", pirates, "");
        var all = List.of(ownedA,ownedB,ownedC,commission,unavailable);
        var economy = proxy(EconomyAPI.class,(name,args) -> switch (name) {
            case "getMarketsCopy" -> all;
            case "getMarket" -> all.stream().filter(item -> item.getId().equals(args[0])).findFirst().orElse(null);
            default -> null;
        });
        var save = new HashMap<String,Object>();
        var sector = proxy(SectorAPI.class,(name,args) -> switch (name) {
            case "getEconomy" -> economy;
            case "getPlayerFaction" -> playerFaction;
            case "getFaction" -> Map.of("player",playerFaction,"hegemony",hegemony,"pirates",pirates).get(args[0]);
            case "getPersistentData" -> save;
            default -> null;
        });
        var previousSettings = Global.getSettings();
        var previousSector = Global.getSector();
        try {
            var config = new JSONObject("""
                    {"namesByAlignment":{},"prefixes":{"common":[]},"staticNames":{}}
                    """);
            Global.setSettings(proxy(SettingsAPI.class,(name,args) -> "getMergedJSONForMod".equals(name) ? config : null));
            Global.setSector(sector);
            var remote = proxy(LocationAPI.class,(name,args) -> null);
            for (String guest : List.of("A","B","C"))
                CoopGuestMirrorHandle.publish(guest,proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
                    case "isAlive" -> true;
                    case "getContainingLocation" -> remote;
                    default -> null;
                }));
            var commissions = CareerBoard.table(save,"commissions");
            commissions.put("B",json(Map.of("faction","hegemony")));
            var ports = new NexFleetRequestPorts(sector);
            assertEquals(List.of(ownedA),ports.candidates("A",port -> true));
            assertEquals(List.of(ownedC),ports.candidates("C",port -> true));
            assertEquals(List.of(ownedB,commission),ports.candidates("B",port -> true));
            var sponsor=ports.sponsorCards("raid.","B",ownedB).stream().filter(card->card.target().equals("hegemony")).findFirst().orElseThrow();
            assertFalse(ports.selectSponsor("raid.","A",ownedA,sponsor));
            assertTrue(ports.selectSponsor("raid.","B",ownedB,sponsor));
            assertSame(hegemony,ports.sponsor("B",ownedB));
            assertSame(playerFaction,ports.sponsor("C",ownedC));
            var issued = ports.card("raid.","B",commission,ownedB);
            assertFalse(ports.select("raid.","A",issued,ports.candidates("A",port -> true)));
            assertTrue(ports.select("raid.","B",issued,ports.candidates("B",port -> true)));
            assertSame(commission,ports.current("B",ports.candidates("B",port -> true)));
            commissions.remove("B");
            assertSame(playerFaction,ports.sponsor("B",ownedB));
            assertSame(ownedB,ports.current("B",ports.candidates("B",port -> true)));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSettings(previousSettings);
            Global.setSector(previousSector);
        }
    }

    private static FactionAPI faction(String id) {
        return proxy(FactionAPI.class,(name,args) -> name.equals("getId") ? id : null);
    }

    private static MarketAPI port(String id, FactionAPI faction, String owner) {
        var flags = new HashMap<String,Object>();
        var memory = proxy(MemoryAPI.class,(name,args) -> switch (name) {
            case "getString", "get" -> flags.get(args[0]);
            case "set" -> { flags.put((String)args[0],args[1]); yield null; }
            default -> null;
        });
        var result = proxy(MarketAPI.class,(name,args) -> switch (name) {
            case "getId","getName" -> id;
            case "getFaction" -> faction;
            case "getFactionId" -> faction.getId();
            case "getMemoryWithoutUpdate" -> memory;
            case "isInEconomy" -> true;
            default -> null;
        });
        CoopColonyProvenance.record(result,owner);
        return result;
    }
}
