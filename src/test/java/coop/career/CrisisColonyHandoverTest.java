package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.econ.RecentUnrest;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.group.BlockadeFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.FGBlockadeAction.FGBlockadeParams;
import com.fs.starfarer.api.impl.campaign.intel.group.FGBlockadePlanetAction;
import com.fs.starfarer.api.impl.campaign.intel.group.FleetGroupIntel;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.KnightsOfLuddTakeoverExpedition;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import coop.colony.CoopColonyProvenance;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CrisisColonyHandoverTest {
    @Test void theColonyOwnerCanSurrenderEvenWhenAnotherSeatRunsTheWorld() {
        var flags = new HashMap<String,Object>();
        var owned = new AtomicBoolean(true);
        var memory = proxy(MemoryAPI.class, (name, args) -> switch (name) {
            case "getString" -> flags.get(args[0]);
            case "set" -> { flags.put((String) args[0], args[1]); yield null; }
            default -> null;
        });
        var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
            case "isPlayerOwned" -> owned.get();
            case "isInEconomy" -> true;
            case "getMemoryWithoutUpdate" -> memory;
            default -> null;
        });
        assertTrue(CrisisColonyHandover.ownerMaySurrender(market, "H", "H"));
        assertFalse(CrisisColonyHandover.ownerMaySurrender(market, "A", "H"));
        var seats = List.of("H", "A", "B", "C");
        for (String owner : seats) {
            CoopColonyProvenance.record(market, owner);
            for (String actor : seats) assertEquals(owner.equals(actor), CrisisColonyHandover.ownerMaySurrender(market, actor, "H"));
        }
        owned.set(false);
        for (String actor : seats) assertFalse(CrisisColonyHandover.ownerMaySurrender(market, actor, "H"));
    }

    @Test void aPartialNativeTakeoverResumesOnlyAtItsOriginalMarketAndSettlesToItsOwner() throws Exception {
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        var previousA = CoopGuestMirrorHandle.current("A");
        var previousB = CoopGuestMirrorHandle.current("B");
        var save = new LinkedHashMap<String,Object>();
        var world = ApiProxies.memory(new HashMap<>());
        var alpha = new Port("alpha","A");
        var beta = new Port("beta","B");
        var economy = proxy(EconomyAPI.class,(name,args) -> name.equals("getMarket")
                ? Map.of("alpha",alpha.market,"beta",beta.market).get(args[0]) : null);
        var sector = proxy(SectorAPI.class,(name,args) -> switch (name) {
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate" -> world;
            case "getEconomy" -> economy;
            default -> null;
        });
        try {
            Global.setSector(sector);
            Global.setSettings(ApiProxies.whiteSettings());
            CoopGuestMirrorHandle.publish("A",alpha.visitor);
            CoopGuestMirrorHandle.publish("B",beta.visitor);
            world.set(KnightsOfLuddTakeoverExpedition.KEY,alpha.expedition);
            var book = new CareerTransfers(save,"H");
            var flow = new CrisisColonyHandover(sector,"H",book);
            var quote = flow.cards("A").get(0);
            assertTrue(flow.cards("B").isEmpty());
            assertEquals("远征舰队或殖民地归属已变化",flow.execute("B",quote,"VOLUNTARY"));
            alpha.failNextOwnershipWrite = true;
            assertEquals("原生接管结果正在核对",flow.execute("A",quote,"VOLUNTARY"));
            assertEquals(Factions.LUDDIC_CHURCH,alpha.faction);
            assertTrue(alpha.playerOwned);
            assertTrue(book.pending("A").isEmpty());
            assertTrue(beta.playerOwned);

            var codec = new XStream(new DomDriver());
            @SuppressWarnings("unchecked")
            var decoded = (Map<String,Object>)codec.fromXML(codec.toXML(save));
            save.clear();
            save.putAll(decoded);
            book = new CareerTransfers(save,"H");
            flow = new CrisisColonyHandover(sector,"H",book);
            var tick = CrisisColonyHandover.class.getDeclaredMethod("advance");
            tick.setAccessible(true);
            world.set(KnightsOfLuddTakeoverExpedition.KEY,beta.expedition);
            tick.invoke(flow);
            assertTrue(alpha.playerOwned);
            assertTrue(beta.playerOwned);
            assertTrue(book.pending("A").isEmpty());
            assertTrue(book.pending("B").isEmpty());

            world.set(KnightsOfLuddTakeoverExpedition.KEY,alpha.expedition);
            tick.invoke(flow);
            tick.invoke(flow);
            assertFalse(alpha.playerOwned);
            assertEquals(Factions.LUDDIC_CHURCH,alpha.faction);
            assertTrue(alpha.expedition.getRaidAction().isActionFinished());
            assertNull(CoopColonyProvenance.owner(alpha.market));
            assertEquals(1,book.pending("A").size());
            assertTrue(book.pending("B").isEmpty());
            assertTrue(beta.playerOwned);
            assertEquals("B",CoopColonyProvenance.owner(beta.market));
            assertEquals(2,alpha.factionWrites);
            assertEquals(0,beta.factionWrites);
            assertEquals("远征舰队或殖民地归属已变化",flow.execute("A",quote,"VOLUNTARY"));
            assertEquals(1,book.pending("A").size());
        } finally {
            if (previousA==null) CoopGuestMirrorHandle.clearIfSame(alpha.visitor);
            else CoopGuestMirrorHandle.publish("A",previousA);
            if (previousB==null) CoopGuestMirrorHandle.clearIfSame(beta.visitor);
            else CoopGuestMirrorHandle.publish("B",previousB);
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }

    private static final class Port {
        final MarketAPI market;
        final CampaignFleetAPI visitor;
        final KnightsOfLuddTakeoverExpedition expedition;
        boolean playerOwned = true, failNextOwnershipWrite;
        int factionWrites;
        String faction = Factions.PLAYER;

        Port(String id,String owner) throws Exception {
            var system = proxy(StarSystemAPI.class,(name,args) -> name.equals("getFleets") || name.equals("getEntitiesWithTag")
                    ? List.of() : null);
            var site = proxy(SectorEntityToken.class,(name,args) -> switch (name) {
                case "getId" -> id+"-site";
                case "getContainingLocation" -> system;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
            var memory = ApiProxies.memory(new HashMap<>());
            var unrest = new RecentUnrest();
            var unrestCondition = proxy(MarketConditionAPI.class,(name,args) -> name.equals("getPlugin") ? unrest : null);
            market = proxy(MarketAPI.class,(name,args) -> switch (name) {
                case "getId", "getName" -> id;
                case "isPlayerOwned" -> playerOwned;
                case "isInEconomy" -> true;
                case "getFactionId" -> faction;
                case "setFactionId" -> { faction = (String)args[0]; factionWrites++; yield null; }
                case "setPlayerOwned" -> {
                    if (failNextOwnershipWrite) {
                        failNextOwnershipWrite = false;
                        throw new IllegalStateException("Interrupted during native ownership write");
                    }
                    playerOwned = (Boolean)args[0];
                    yield null;
                }
                case "getStarSystem" -> system;
                case "getPrimaryEntity" -> site;
                case "getConnectedEntities" -> Set.of(site);
                case "getMemoryWithoutUpdate" -> memory;
                case "getCondition" -> Conditions.RECENT_UNREST.equals(args[0]) ? unrestCondition : null;
                default -> null;
            });
            CoopColonyProvenance.record(market,owner);
            var armada = fleet(id+"-armada",system,true);
            visitor = fleet(id+"-visitor",system,false);
            var authority = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            authority.setAccessible(true);
            expedition = (KnightsOfLuddTakeoverExpedition)((sun.misc.Unsafe)authority.get(null))
                    .allocateInstance(KnightsOfLuddTakeoverExpedition.class);
            var blockade = new FGBlockadeParams();
            blockade.specificMarket = market;
            blockade.where = system;
            var action = new FGBlockadePlanetAction(blockade,12f);
            action.setIntel(expedition);
            NativeContactProductionLifecycleTest.field(FleetGroupIntel.class,expedition,"actions",List.of(action));
            NativeContactProductionLifecycleTest.field(FleetGroupIntel.class,expedition,"fleets",List.of(armada));
            NativeContactProductionLifecycleTest.field(GenericRaidFGI.class,expedition,"raidAction",action);
            NativeContactProductionLifecycleTest.field(BlockadeFGI.class,expedition,"blockadeParams",blockade);
        }
    }

    private static CampaignFleetAPI fleet(String id,StarSystemAPI system,boolean armada) {
        var memory = ApiProxies.memory(new HashMap<>(Map.of(KnightsOfLuddTakeoverExpedition.ARMADA,armada)));
        var faction = proxy(FactionAPI.class,(name,args) -> name.equals("getId") ? Factions.LUDDIC_CHURCH : null);
        return proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
            case "getId" -> id;
            case "getFaction" -> faction;
            case "isAlive" -> true;
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f();
            case "getRadius" -> 50f;
            case "getVisibilityLevelTo" -> VisibilityLevel.COMPOSITION_DETAILS;
            case "getMemoryWithoutUpdate" -> memory;
            default -> null;
        });
    }
}
