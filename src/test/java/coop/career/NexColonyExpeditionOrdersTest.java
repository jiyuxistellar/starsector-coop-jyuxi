package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.intel.raid.OrganizeStage;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import exerelin.campaign.ColonyManager;
import exerelin.campaign.intel.colony.ColonyExpeditionIntel;
import exerelin.campaign.intel.fleets.OffensiveFleetIntel;
import org.json.JSONArray;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexColonyExpeditionOrdersTest {
    @Test void quoteExpiresAndRefundsOneSeatBeforeAnotherSeatCanAvertTheNativeExpedition() throws Exception {
        var old=Global.getSector();
        var oldSettings=Global.getSettings();
        var save=new HashMap<String,Object>();
        var routes=new RouteManager();
        var world=memory(new HashMap<>(Map.of(RouteManager.KEY,routes)));
        var rumor=new AtomicReference<ColonyExpeditionIntel>();
        var originalPlanet=new AtomicReference<PlanetAPI>();
        var eventActive=new AtomicBoolean(true);
        var star=proxy(StarSystemAPI.class,(key,args)->switch(key) {
            case "getEntityById" -> originalPlanet.get();
            case "getMemoryWithoutUpdate" -> world;
            default -> null;
        });
        var port=proxy(MarketAPI.class,(key,args)->switch(key) {
            case "getName", "getId" -> "original-site";
            case "isPlanetConditionMarketOnly" -> eventActive.get();
            case "isInEconomy" -> !eventActive.get();
            case "getPrimaryEntity" -> originalPlanet.get();
            case "getMemoryWithoutUpdate" -> world;
            default -> null;
        });
        originalPlanet.set(proxy(PlanetAPI.class,(key,args)->switch(key) {
            case "getId" -> "original-planet";
            case "getMarket" -> port;
            case "isAlive" -> true;
            case "getContainingLocation", "getStarSystem" -> star;
            default -> null;
        }));
        var sponsor=proxy(FactionAPI.class,(key,args)->switch(key) {
            case "getId" -> "independent";
            case "getDisplayName" -> "独立势力";
            default -> null;
        });
        var manager=proxy(IntelManagerAPI.class,(key,args)->switch(key) {
            case "getIntel" -> List.of(rumor.get());
            case "hasIntel" -> rumor.get()==args[0];
            default -> null;
        });
        var character=proxy(CharacterDataAPI.class,(key,args)->"getMemoryWithoutUpdate".equals(key)?world:null);
        var sector=proxy(SectorAPI.class,(key,args)->switch(key) {
            case "getIntelManager" -> manager;
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate" -> world;
            case "getCharacterData" -> character;
            default -> null;
        });
        try {
            Global.setSector(sector);
            Global.setSettings(proxy(SettingsAPI.class,(key,args)->"getJSONArray".equals(key)?new JSONArray():null));
            var colonyManager=new ColonyManager();
            save.put(ColonyManager.PERSISTENT_KEY,colonyManager);
            var access=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            access.setAccessible(true);
            var intel=(ColonyExpeditionIntel)((sun.misc.Unsafe)access.get(null)).allocateInstance(ColonyExpeditionIntel.class);
            field(ColonyExpeditionIntel.class,intel,"planet",originalPlanet.get());
            field(RaidIntel.class,intel,"sid","original-route");
            field(RaidIntel.class,intel,"failStage",-1);
            field(RaidIntel.class,intel,"faction",sponsor);
            field(OffensiveFleetIntel.class,intel,"reportedRaid",true);
            field(RaidIntel.class,intel,"stages",new ArrayList<>(List.of(new OrganizeStage(intel,port,10f))));
            rumor.set(intel);

            var transfers=new CareerTransfers(save,"H");
            var board=new NexColonyExpeditionOrders(sector,transfers);
            var offerB=board.cards("B").get(0);
            assertEquals("远征或原生报价已变化",board.act("A",offerB,"FAVOR"));
            assertEquals("已登记个人决定，等待本人费用回执",board.act("B",offerB,"FAVOR"));
            board.advance();
            for(String seat:List.of("H","A","C")) assertTrue(board.cards(seat).isEmpty());
            var paid=transfers.pending("B").get(0);
            assertEquals(NexColonyExpeditionOrders.FAVOR,paid.kind());
            transfers.acknowledge("C",paid.id(),"APPLIED");
            assertEquals("PENDING",transfers.status(paid.id()));
            eventActive.set(false);
            board.advance();
            assertNull(intel.getColonyOutcome());
            transfers.acknowledge("B",paid.id(),"APPLIED");
            board=new NexColonyExpeditionOrders(sector,transfers);
            board.advance();
            var refund=transfers.pending("B").get(0);
            assertEquals(1,refund.quantity());
            assertEquals(paid.id().replace(".pay",".refund"),refund.id());
            transfers.acknowledge("B",refund.id(),"APPLIED");
            board.advance();

            eventActive.set(true);
            var offerA=board.cards("A").get(0);
            assertEquals("已登记个人决定，等待本人费用回执",board.act("A",offerA,"CREDITS"));
            board.advance();
            var bid=transfers.pending("A").get(0);
            assertEquals(-100000,bid.quantity());
            transfers.acknowledge("A",bid.id(),"APPLIED");
            board.advance();
            board.advance();
            assertEquals(ColonyExpeditionIntel.ColonyOutcome.AVERTED,intel.getColonyOutcome());
            assertTrue(intel.isEnding());
            assertEquals(1,colonyManager.getNumAvertedExpeditions());
            assertEquals("已阻止原远征",board.cards("A").get(0).state());
            for (String seat:List.of("H","A","B","C")) assertTrue(transfers.pending(seat).isEmpty());
        } finally {
            Global.setSettings(oldSettings);
            Global.setSector(old);
        }
    }

    private static void field(Class<?> owner,Object target,String name,Object value) throws Exception {
        var field=owner.getDeclaredField(name);
        assertTrue(field.trySetAccessible());
        field.set(target,value);
    }
}
