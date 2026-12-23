package coop.career;

import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.campaign.econ.CommodityMarketDataAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySourceType;
import com.fs.starfarer.api.campaign.econ.MarketShareDataAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import exerelin.campaign.SectorManager;
import exerelin.campaign.SectorManager.VictoryType;
import exerelin.campaign.intel.VictoryIntel;
import exerelin.campaign.intel.fleets.OffensiveFleetIntel;
import exerelin.campaign.intel.invasion.RespawnInvasionIntel;
import exerelin.campaign.ui.VictoryScreenScript;
import exerelin.utilities.NexConfig;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexPublicStrategicOutcomesTest {
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void stockVictoryCalculationPublishesToTheDifferentFactionsAndToLateArrivals(boolean conquest) throws Exception {
        try (var world = new NexFleetDispatchFixture()) {
            NexConfig.enableVictory=true;
            world.victoryPopulationFraction=conquest ? .6f : .9f;
            world.diplomaticWinner=conquest ? null : Factions.TRITACHYON;
            world.port("hegemony-capital",Factions.HEGEMONY,conquest ? 7 : 5,true);
            if (conquest) world.port("hegemony-second",Factions.HEGEMONY,7,true);
            world.port("tri-capital",Factions.TRITACHYON,5,true);
            String winner=conquest ? Factions.HEGEMONY : Factions.TRITACHYON;
            var expected=conquest ? VictoryType.DEFEAT_CONQUEST : VictoryType.DEFEAT_DIPLOMATIC;
            SectorManager.checkForVictory();
            var callback=world.scripts.stream().filter(VictoryScreenScript.class::isInstance).findFirst().orElseThrow();
            var publish=VictoryScreenScript.class.getDeclaredMethod("showDialog");
            publish.setAccessible(true);
            publish.invoke(callback);
            var stock=world.intel.stream().filter(VictoryIntel.class::isInstance).findFirst().orElseThrow();
            assertEquals(expected,NexMissionSite.field(VictoryIntel.class,"type",VictoryType.class).get(stock));
            assertEquals(winner,NexMissionSite.field(VictoryIntel.class,"factionId",String.class).get(stock));

            var seats=CareerBoard.table(world.save,"nexVictoryAlignments");
            seats.putAll(Map.of("H",Factions.PLAYER,"A",winner,"B",conquest ? Factions.TRITACHYON : Factions.HEGEMONY));
            var victory=new NexPersonalVictory(world.sector,"H",()->Set.of("H","A","B"));
            victory.readVictory();
            var seen=victory.cards("B").get(0);
            assertEquals("己方获胜",victory.cards("A").get(0).state());
            assertEquals("对手获胜",seen.state());
            assertTrue(seen.detail().contains(conquest ? "征服" : "外交"));
            seats.put("B",winner);
            seats.put("late",winner);
            var cold=new NexPersonalVictory(world.sector,"H",()->Set.of("H","A","B","late"));
            cold.readVictory();
            assertEquals("己方获胜",cold.cards("late").get(0).state());
            assertEquals(seen.state(),cold.cards("B").get(0).state());
            var outcomes=CareerBoard.table(world.save,"nexPersonalVictories");
            assertEquals(((List<?>)coop.net.CoopJson.parse(outcomes.get("B"))).get(0),
                    ((List<?>)coop.net.CoopJson.parse(outcomes.get("late"))).get(0));
        }
    }

    @Test void theNativeRespawnFleetUsesItsOriginalTargetAndPublishesItsOutcomeOnce() throws Exception {
        try (var world = new NexFleetDispatchFixture(); var definitions = new NexGroundTutorialOfferFlowTest.GroundDefinitions(false)) {
            var source=world.port("surviving-expedition-port",Factions.HEGEMONY,true);
            var target=world.port("occupied-home",Factions.TRITACHYON,true);
            var rebuilder=source.getFaction();
            world.save.put("nex_groundPoolManager",new exerelin.campaign.econ.GroundPoolManager());
            world.enemies.put(Factions.TRITACHYON,Factions.HEGEMONY);
            var share=proxy(MarketShareDataAPI.class,(name,args)->"getSource".equals(name) ? CommoditySourceType.LOCAL : null);
            var marketData=proxy(CommodityMarketDataAPI.class,(name,args)->"getMarketShareData".equals(name) ? share : null);
            for (var market:List.of(source,target)) for (String commodity:List.of(Commodities.SHIPS,Commodities.SUPPLIES,
                    Commodities.FUEL,Commodities.MARINES,Commodities.HEAVY_MACHINERY,Commodities.HAND_WEAPONS))
                world.commodities.get(market).put(commodity,proxy(CommodityOnMarketAPI.class,(name,args)->switch (name) {
                    case "getAvailable" -> 6;
                    case "getCommodityMarketData" -> marketData;
                    default -> null;
                }));
            assertSame(target,SectorManager.pickRespawnTarget(rebuilder,List.of(source,target)));
            var event=assertInstanceOf(RespawnInvasionIntel.class,SectorManager.spawnRespawnFleet(rebuilder,source,false));
            assertSame(target,event.getTarget());
            assertSame(source,event.getFrom());
            assertTrue(rebuilder.getMemoryWithoutUpdate().getBoolean("$nex_respawn_cooldown"));
            event.setPlayerVisibleTimestamp(world.time);
            if (!world.intel.contains(event)) world.intel.add(event);
            CareerBoard.table(world.save,"commissions").put("B",coop.compat.CoopNexCommandLedger.json(Map.of("faction",Factions.TRITACHYON)));
            var audience=new NexPublicCampaignIntel(world.sector,"H");
            audience.refresh();
            var seen=audience.cards("B").stream().filter(c->c.detail().startsWith("复国入侵")).findFirst().orElseThrow();
            assertTrue(seen.choices().isEmpty());
            event.reportOutcome(OffensiveFleetIntel.OffensiveOutcome.SUCCESS);
            var cold=new NexPublicCampaignIntel(world.sector,"H");
            cold.refresh();
            var finished=cold.cards("B").stream().filter(c->seen.id().equals(c.id())).toList();
            assertEquals(1,finished.size());
            assertEquals("已达成目标",finished.get(0).state());
            assertTrue(cold.cards("H").isEmpty());
        }
    }
}
