package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.intel.raid.BaseRaidStage;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import exerelin.campaign.intel.fleets.OffensiveFleetIntel;
import exerelin.campaign.intel.invasion.InvasionIntel;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexCrisisInterceptionTest {
    @Test void marketThreatUsesOnlyTheOwnNativeRouteAcrossTheFourSeats() throws Exception {
        var original=Global.getSector();
        var routes=new RouteManager();
        var world=memory(new HashMap<>(Map.of(RouteManager.KEY,routes)));
        var owner=proxy(FactionAPI.class,(key,args)->null);
        var atWar=new AtomicBoolean(true);
        var attacker=proxy(FactionAPI.class,(key,args)->"isHostileTo".equals(key) && args[0]==owner && atWar.get());
        var port=proxy(MarketAPI.class,(key,args)->switch(key) {
            case "isInEconomy", "isPlayerOwned" -> true;
            case "getFaction" -> owner;
            case "getId" -> "native-colony";
            default -> null;
        });
        var currentMarket=new AtomicReference<>(port);
        var economy=proxy(EconomyAPI.class,(key,args)->"getMarket".equals(key)?currentMarket.get():null);
        var clock=proxy(CampaignClockAPI.class,(key,args)->null);
        var sector=proxy(SectorAPI.class,(key,args)->switch(key) {
            case "getEconomy" -> economy;
            case "getMemoryWithoutUpdate" -> world;
            case "getClock" -> clock;
            default -> null;
        });
        var region=proxy(LocationAPI.class,(key,args)->null);
        try {
            Global.setSector(sector);
            var access=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            access.setAccessible(true);
            var unsafe=(sun.misc.Unsafe)access.get(null);
            var invasion=(InvasionIntel)unsafe.allocateInstance(InvasionIntel.class);
            var other=(InvasionIntel)unsafe.allocateInstance(InvasionIntel.class);
            field(RaidIntel.class,invasion,"failStage",-1);
            field(RaidIntel.class,invasion,"sid","native-incursion");
            field(RaidIntel.class,invasion,"faction",attacker);
            field(OffensiveFleetIntel.class,invasion,"target",port);
            field(OffensiveFleetIntel.class,invasion,"targetFaction",owner);
            var real=routes.addRoute("native-incursion",null,1L,new RouteManager.OptionalFleetData(),invasion,null);
            var wrong=routes.addRoute("native-incursion",null,2L,new RouteManager.OptionalFleetData(),other,null);
            var convoy=fleet("actual-incursion",region,100f);
            field(RouteManager.RouteData.class,real,"activeFleet",convoy);
            field(RouteManager.RouteData.class,wrong,"activeFleet",fleet("nearby-unrelated",region,100f));
            assertEquals(10,NativeCareerMissions.group(invasion.getClass().getName()));

            for (String seat:List.of("H","A","B","C")) {
                var actor=fleet(seat,region,"C".equals(seat)?1400f:0f);
                var cards=CrisisInterceptions.cards(sector,actor,seat,Map.of("native",invasion));
                assertEquals("C".equals(seat)?0:1,cards.size());
                for (var card:cards) {
                    assertEquals("actual-incursion",card.target());
                    assertEquals(seat,card.owner());
                }
            }
            var actor=fleet("B",region,0f);
            real.setCustom(BaseRaidStage.STRAGGLER);
            assertTrue(CrisisInterceptions.cards(sector,actor,"B",Map.of("native",invasion)).isEmpty());
            real.setCustom(null);
            currentMarket.set(null);
            assertTrue(CrisisInterceptions.cards(sector,actor,"B",Map.of("native",invasion)).isEmpty());
            currentMarket.set(port);
            atWar.set(false);
            assertTrue(CrisisInterceptions.cards(sector,actor,"B",Map.of("native",invasion)).isEmpty());
            atWar.set(true);
            invasion.setOutcome(OffensiveFleetIntel.OffensiveOutcome.TASK_FORCE_DEFEATED);
            assertTrue(CrisisInterceptions.cards(sector,actor,"B",Map.of("native",invasion)).isEmpty());
        } finally {
            Global.setSector(original);
        }
    }

    private static CampaignFleetAPI fleet(String id,LocationAPI region,float x) {
        return proxy(CampaignFleetAPI.class,(key,args)->switch(key) {
            case "getName", "getId" -> id;
            case "getContainingLocation" -> region;
            case "getLocation" -> new Vector2f(x,0);
            case "getVisibilityLevelTo" -> VisibilityLevel.COMPOSITION_DETAILS;
            case "isAlive" -> true;
            default -> null;
        });
    }

    private static void field(Class<?> type,Object value,String key,Object data) throws Exception {
        var stored=type.getDeclaredField(key);
        assertTrue(stored.trySetAccessible());
        stored.set(value,data);
    }
}
