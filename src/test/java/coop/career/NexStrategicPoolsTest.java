package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.CommodityMarketDataAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySourceType;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketShareDataAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import exerelin.campaign.econ.FleetPoolManager;
import exerelin.campaign.econ.GroundPoolManager;
import exerelin.campaign.econ.ResourcePoolManager;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Set;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexStrategicPoolsTest {
    @Test void nativePoolTicksAndReloadKeepBothCommissionBalancesDistinct() throws Exception {
        try (var world = new NexFleetDispatchFixture()) {
            String heg = Factions.HEGEMONY;
            String tri = Factions.TRITACHYON;
            new NexCollectivePeaceTest.CampaignFactions().install(world.save, Set.of(heg, tri));
            var markets = List.of(market(heg, 7), market(tri, 15));
            var economy = proxy(EconomyAPI.class, (key, args) -> "getMarketsCopy".equals(key) ? markets : null);
            var stats = proxy(MutableCharacterStatsAPI.class, (key, args) -> "getLevel".equals(key) ? 3 : null);
            var person = proxy(PersonAPI.class, (key, args) -> "getStats".equals(key) ? stats : null);
            var sector = proxy(SectorAPI.class, (key, args) -> switch (key) {
                case "getPersistentData" -> world.save;
                case "getEconomy" -> economy;
                case "getFaction" -> world.factions.get(args[0]);
                case "getPlayerPerson" -> person;
                case "getIntelManager" -> world.sector.getIntelManager();
                default -> null;
            });
            Global.setSector(sector);
            var fleetPool = new FleetPoolManager();
            var groundPool = new GroundPoolManager();
            for (var pool : List.of(fleetPool, groundPool)) pool.init();
            assertTrue(NexStrategicPools.cards(sector, "A", heg).isEmpty());

            for (var pool : List.of(fleetPool, groundPool)) pool.updatePoints();
            var readA = NexStrategicPools.cards(sector, "A", heg);
            var readB = NexStrategicPools.cards(sector, "B", tri);
            assertPool(sector, "A", heg, fleetPool, "舰队资源池");
            assertPool(sector, "A", heg, groundPool, "地面资源池");
            assertPool(sector, "B", tri, fleetPool, "舰队资源池");
            assertPool(sector, "B", tri, groundPool, "地面资源池");
            assertNotEquals(fleetPool.getCurrentPool(heg), fleetPool.getCurrentPool(tri));
            assertNotEquals(groundPool.getCurrentPool(heg), groundPool.getCurrentPool(tri));
            assertTrue(NexStrategicPools.cards(sector, "A", "").isEmpty());

            var xstream = new XStream(new DomDriver());
            xstream.allowTypesByWildcard(new String[]{"exerelin.campaign.econ.**", "com.fs.starfarer.api.util.**"});
            for (var pool : List.of(fleetPool, groundPool)) {
                var restored = assertInstanceOf(ResourcePoolManager.class, xstream.fromXML(xstream.toXML(pool)));
                world.save.put(pool.getDataKey(), restored);
            }
            assertEquals(readA, NexStrategicPools.cards(sector, "A", heg));
            assertEquals(readB, NexStrategicPools.cards(sector, "B", tri));

            var restoredFleet = FleetPoolManager.getManager();
            float other = restoredFleet.getCurrentPool(tri);
            float own = restoredFleet.getCurrentPool(heg);
            assertEquals(20f, restoredFleet.drawFromPool(heg, new ResourcePoolManager.RequisitionParams(20f)));
            assertEquals(own - 20f, restoredFleet.getCurrentPool(heg));
            assertEquals(other, restoredFleet.getCurrentPool(tri));
            assertPool(sector, "A", heg, restoredFleet, "舰队资源池");
            assertEquals(readB, NexStrategicPools.cards(sector, "B", tri));
        }
    }

    private static void assertPool(SectorAPI sector, String player, String faction, ResourcePoolManager pool, String title) {
        var cards = NexStrategicPools.cards(sector, player, faction);
        assertEquals(2, cards.size());
        var card = cards.stream().filter(row -> title.equals(row.title())).findFirst().orElseThrow();
        assertEquals(player, card.owner());
        assertEquals(faction, card.target());
        assertTrue(card.choices().isEmpty());
        float tick = pool.getPointsLastTick(sector.getFaction(faction));
        assertTrue(tick > 0f);
        assertTrue(card.detail().contains("当前 " + pool.getCurrentPool(faction) + " 点"));
        assertTrue(card.detail().contains("上次经济更新 " + tick + " 点"));
    }

    private static MarketAPI market(String faction, int stock) {
        var share = proxy(MarketShareDataAPI.class, (key, args) -> "getSource".equals(key) ? CommoditySourceType.LOCAL : null);
        var distribution = proxy(CommodityMarketDataAPI.class, (key, args) -> "getMarketShareData".equals(key) ? share : null);
        var supply = proxy(CommodityOnMarketAPI.class, (key, args) -> switch (key) {
            case "getAvailable" -> stock;
            case "getCommodityMarketData" -> distribution;
            default -> null;
        });
        var flags = memory(new HashMap<>());
        return proxy(MarketAPI.class, (key, args) -> switch (key) {
            case "getFactionId" -> faction;
            case "getStabilityValue" -> 8f;
            case "getCommodityData" -> supply;
            case "getMemoryWithoutUpdate" -> flags;
            default -> null;
        });
    }
}
