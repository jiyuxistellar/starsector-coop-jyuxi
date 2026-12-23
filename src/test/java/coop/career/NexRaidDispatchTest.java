package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseIntel;
import com.fs.starfarer.api.impl.campaign.intel.raid.ActionStage;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_FleetRequest;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.econ.GroundPoolManager;
import exerelin.campaign.intel.fleets.OffensiveFleetIntel;
import exerelin.campaign.intel.raid.BaseStrikeActionStage;
import exerelin.campaign.intel.raid.BaseStrikeIntel;
import exerelin.campaign.intel.raid.NexRaidActionStage;
import exerelin.campaign.intel.raid.NexRaidIntel;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;

import static coop.career.NativeContactProductionLifecycleTest.field;
import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexRaidDispatchTest {
    @Test void aPaidRaidUsesOnlyItsOrderedMarketEvenWhenTheFactionsAreAlreadyHostile() throws Exception {
        try (var f=new NexFleetDispatchFixture()) {
            new GroundPoolManager().init();
            var source=f.port("origin",Factions.HEGEMONY,true);
            var requested=f.port("requested",Factions.TRITACHYON,false);
            var neighbor=f.port("neighbor",Factions.TRITACHYON,false);
            f.enemies.put(Factions.HEGEMONY,Factions.TRITACHYON);
            f.enemies.put(Factions.TRITACHYON,Factions.HEGEMONY);
            var event=launch(f,"A",NexPersonalDispatches.Kind.RAID,requested,NexRaidIntel.class);
            assertInstanceOf(NexAuthorizedRaid.class,event);
            assertSame(source,event.getFrom());
            var guest=CoopGuestMirrorHandle.current("A");
            CoopGuestMirrorHandle.clear();
            f.reload();

            var marks=memory(new HashMap<>());
            var cargo=proxy(CargoAPI.class,(key,args) -> null);
            var ship=proxy(CampaignFleetAPI.class,(key,args) -> switch (key) {
                case "getMemoryWithoutUpdate" -> marks;
                case "getCargo" -> cargo;
                case "isAlive" -> true;
                default -> null;
            });
            var route=RouteManager.getInstance().addRoute(event.getRouteSourceId(),source,3L,null,event);
            field(RouteManager.RouteData.class,route,"activeFleet",ship);
            var stage=(NexRaidActionStage)action(event);
            stage.performRaid(ship,neighbor);
            assertEquals(0,f.unrest.get(neighbor).getPenalty());
            assertEquals(0,f.unrest.get(requested).getPenalty());
            stage.performRaid(ship,requested);
            int penalty=f.unrest.get(requested).getPenalty();
            assertTrue(penalty>0);
            stage.performRaid(ship,requested);
            assertEquals(penalty,f.unrest.get(requested).getPenalty());
            invoke(stage,"updateStatus");
            assertEquals(RaidIntel.RaidStageStatus.SUCCESS,stage.getStatus());
            event.reportOutcome(OffensiveFleetIntel.OffensiveOutcome.SUCCESS);
            CoopGuestMirrorHandle.publish("A",guest);
            f.reload();
            f.dispatches.advance();
            assertEquals("ENDED",f.card("A","order.").state());
            assertTrue(f.card("A","order.").detail().contains("SUCCESS"));
            assertTrue(f.book.pending("B").isEmpty());
            assertTrue(f.book.pending("A").stream().noneMatch(e -> e.id().startsWith("dispatch.refund.")));
        }
    }

    @Test void theOriginalBaseStrikeCanCompleteWhileAnAlreadyDestroyedBaseCannotReceiveAnotherOrder() throws Exception {
        try (var f=new NexFleetDispatchFixture()) {
            f.port("origin",Factions.HEGEMONY,true);
            var original=f.port("pirate-base",Factions.PIRATES,false);
            var vanished=f.port("vanished",Factions.PIRATES,false);
            reveal(f,original);
            reveal(f,vanished);
            f.retired.add(vanished);
            f.markets.remove(vanished.getId());
            var quote=f.target("A",NexPersonalDispatches.Kind.BASESTRIKE,original);
            assertFalse(f.dispatches.cards("A").stream().anyMatch(c -> vanished.getId().equals(c.target())));
            var strike=place(f,"A",quote,BaseStrikeIntel.class);
            assertSame(original,strike.getTarget());
            field(RaidIntel.class,strike,"currentStage",3);
            var survivingShips=new RouteManager.OptionalFleetData(strike.getFrom());
            survivingShips.factionId=strike.getFaction().getId();
            survivingShips.fp=150f;
            survivingShips.strength=300f;
            var route=RouteManager.getInstance().addRoute(strike.getRouteSourceId(),strike.getFrom(),10L,survivingShips,strike);
            route.addSegment(new RouteManager.RouteSegment(30f,original.getPrimaryEntity()));
            // The offline campaign supplies the destruction and loss events at the native action boundary.
            f.retired.add(original);
            f.markets.remove(original.getId());
            invoke((BaseStrikeActionStage)action(strike),"updateStatus");
            assertEquals(OffensiveFleetIntel.OffensiveOutcome.SUCCESS,strike.getOutcome());
            var second=f.port("surviving-base",Factions.PIRATES,false);
            reveal(f,second);
            var loss=launch(f,"B",NexPersonalDispatches.Kind.BASESTRIKE,second,BaseStrikeIntel.class);
            field(RaidIntel.class,loss,"currentStage",3);
            invoke((BaseStrikeActionStage)action(loss),"updateStatus");
            assertEquals(OffensiveFleetIntel.OffensiveOutcome.TASK_FORCE_DEFEATED,loss.getOutcome());
            assertTrue(second.isInEconomy());
            f.reload();
            f.dispatches.advance();
            assertEquals("ENDED",f.card("A","order.").state());
            assertEquals("ENDED",f.card("B","order.").state());
            assertTrue(f.card("B","order.").detail().contains("TASK_FORCE_DEFEATED"));
            assertTrue(f.book.pending("H").isEmpty());
            for (String actor:List.of("A","B"))
                assertTrue(f.book.pending(actor).stream().noneMatch(e -> e.id().startsWith("dispatch.refund.")));
        }
    }

    private static void reveal(NexFleetDispatchFixture f,MarketAPI market) throws Exception {
        var access=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        access.setAccessible(true);
        var base=(PirateBaseIntel)((sun.misc.Unsafe)access.get(null)).allocateInstance(PirateBaseIntel.class);
        field(PirateBaseIntel.class,base,"market",market);
        base.setPlayerVisibleTimestamp(f.time);
        market.getMemoryWithoutUpdate().set(Nex_FleetRequest.MEM_KEY_BASE_STRIKE_TARGET,true);
        f.intel.add(base);
    }

    private static <T extends OffensiveFleetIntel> T launch(NexFleetDispatchFixture f,String actor,
            NexPersonalDispatches.Kind kind,MarketAPI target,Class<T> type) {
        return place(f,actor,f.target(actor,kind,target),type);
    }

    private static <T extends OffensiveFleetIntel> T place(NexFleetDispatchFixture f,String actor,
            CareerBoard.Card quote,Class<T> type) {
        assertEquals("已登记个人派舰委托",f.dispatches.execute(actor,quote,"AUTHORIZE"));
        f.dispatches.advance();
        var fee=f.book.pending(actor).stream().filter(e -> e.id().startsWith("dispatch.fee.")).findFirst().orElseThrow();
        assertEquals(-15000,fee.quantity());
        f.book.acknowledge(actor,fee.id(),"APPLIED");
        f.dispatches.advance();
        assertEquals("ACTIVE",f.card(actor,"order.").state());
        return f.scripts.stream().filter(type::isInstance).map(type::cast)
                .filter(event -> quote.target().equals(event.getTarget().getId())).findFirst().orElseThrow();
    }

    private static ActionStage action(OffensiveFleetIntel intel) throws Exception {
        var field=OffensiveFleetIntel.class.getDeclaredField("action");
        field.setAccessible(true);
        return (ActionStage)field.get(intel);
    }

    private static void invoke(ActionStage stage,String name) throws Exception {
        var method=stage.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(stage);
    }
}
