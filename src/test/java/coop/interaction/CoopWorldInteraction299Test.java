package coop.interaction;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import coop.seed.CoopWorldIdentity;
import coop.seed.CoopWorldIdentityRegistry;
import coop.testing.GraphWorld299;
import coop.testing.ApiProxies;
import coop.time.CoopMarketTradePolicy;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual shared-resource arbitration and fresh local lookup across the supplied native-ID drift.
 * Uses the native loading API boundary, not graphical shopping or real network clients. */
class CoopWorldInteraction299Test {
    SectorAPI sector;SettingsAPI settings;
    @BeforeEach void before(){sector=Global.getSector();settings=Global.getSettings();Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void after(){CoopWorldIdentityRegistry.invalidate();Global.setSector(sector);Global.setSettings(settings);}
    static PlanetAPI target(GraphWorld299.World world){return world.bodies.stream().filter(p->p.getStarSystem().getId().equals("dagon")&&p.getTypeId().equals("water")).findFirst().orElseThrow();}
    static void install(GraphWorld299.World world){world.use();CoopWorldIdentityRegistry.install(world.sector,CoopWorldIdentity.capture(world.sector));}
    @Test void bothPlayersClaimOneStableResourceAndResolveTheirOwnNativeTarget()throws Exception{
        var h=new GraphWorld299.World(GraphWorld299.fixture("S2-H-current"));var g=new GraphWorld299.World(GraphWorld299.fixture("S2-G-current"));
        assertNotEquals(target(h).getId(),target(g).getId());
        install(h);String hostKey=CoopMarketTradePolicy.interactionEntityId(target(h));
        assertSame(target(h),CoopMarketTradePolicy.marketEntity(h.sector,hostKey));
        var gate=new CoopInteractionGate();assertTrue(gate.arbitrate(hostKey,"H","Dagon").accepted());
        install(g);String guestKey=CoopMarketTradePolicy.interactionEntityId(target(g));
        assertEquals(hostKey,guestKey);assertSame(target(g),CoopMarketTradePolicy.marketEntity(g.sector,guestKey));
        assertFalse(gate.arbitrate(guestKey,"A","Dagon").accepted());
        assertEquals("H",gate.holderOf(guestKey));assertTrue(gate.release(hostKey,"H"));
        assertTrue(gate.arbitrate(guestKey,"A","Dagon").accepted());
        assertNull(CoopMarketTradePolicy.marketEntity(g.sector,CoopWorldIdentity.BODY_PREFIX+"0".repeat(64)));
    }
    @Test void primarylessMarketFallbackAndPermissionCheckShareTheSameStableKey()throws Exception{
        var h=new GraphWorld299.World(GraphWorld299.fixture("S2-H-current"));var g=new GraphWorld299.World(GraphWorld299.fixture("S2-G-current"));
        install(h);var hm=GraphWorld299.api(MarketAPI.class,(m,a)->m.equals("getId")?target(h).getMarket().getId():null);
        String host=CoopMarketTradePolicy.marketInteractionId(hm);
        install(g);var gm=GraphWorld299.api(MarketAPI.class,(m,a)->m.equals("getId")?target(g).getMarket().getId():null);
        assertEquals(host,CoopMarketTradePolicy.marketInteractionId(gm));assertTrue(host.startsWith("coop:market:"+CoopWorldIdentity.MARKET_PREFIX));
        assertSame(target(g),CoopMarketTradePolicy.marketEntity(g.sector,host));
        assertNull(CoopMarketTradePolicy.marketEntity(g.sector,"coop:market:"+CoopWorldIdentity.MARKET_PREFIX+"0".repeat(64)));
    }
}
