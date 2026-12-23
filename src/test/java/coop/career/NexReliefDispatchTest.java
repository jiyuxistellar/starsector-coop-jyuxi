package coop.career;

import com.fs.starfarer.api.Script;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_FleetRequest;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_StabilizePackage;
import exerelin.campaign.intel.fleets.ReliefFleetAI;
import exerelin.campaign.intel.fleets.ReliefFleetIntelAlt;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.career.NativeContactProductionLifecycleTest.field;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexReliefDispatchTest {
    @Test void twoPaidReliefFleetsDeliverOrLoseOnlyTheirOwnOriginalCargo() throws Exception {
        try (var f = new NexFleetDispatchFixture()) {
            var source=f.port("hub",Factions.HEGEMONY,true);
            var alpha=f.port("alpha",Factions.HEGEMONY,4,false);
            var beta=f.port("beta",Factions.HEGEMONY,5,false);
            f.unrest.get(alpha).setPenalty(8);
            f.unrest.get(beta).setPenalty(8);
            int fpA=new ReliefFleetIntelAlt(source,alpha).calcFP();
            int fpB=new ReliefFleetIntelAlt(source,beta).calcFP();
            var a=order(f,"A",alpha);
            var b=order(f,"B",beta);
            assertNotEquals(a.fee(),b.fee());
            assertEquals(600f-fpA-fpB,f.stock.getFleetRequestStock());

            var success=new Delivery(a.event());
            var failed=new Delivery(b.event());
            f.reload();
            f.markets.remove(alpha.getId());
            success.callback.run();
            assertEquals(8,f.unrest.get(alpha).getPenalty());
            assertEquals(0,success.clears.get());
            assertFalse(a.event().isEnded());
            f.markets.put(alpha.getId(),alpha);
            f.reload();
            a.event().advanceImpl(1f);
            int stabilityAfter=f.unrest.get(alpha).getPenalty();
            assertTrue(stabilityAfter<8);
            assertEquals(8,f.unrest.get(beta).getPenalty());
            assertEquals(1,success.clears.get());
            success.callback.run();
            assertEquals(stabilityAfter,f.unrest.get(alpha).getPenalty());
            assertEquals(1,success.clears.get());

            failed.alive.set(false);
            b.event().advanceImpl(1f);
            f.reload();
            f.dispatches.advance();
            assertTrue(f.card("A","order.").detail().contains("COMPLETE"));
            assertTrue(f.card("B","order.").detail().contains("DEFEATED"));
            assertEquals(8,f.unrest.get(beta).getPenalty());
            assertEquals(0,failed.clears.get());
            for (String actor:List.of("H","A","B")) assertTrue(f.book.pending(actor).isEmpty());
        }
    }

    @Test void aLateDeliveryForAReplacedMarketRefundsTheOriginalSponsor() throws Exception {
        try (var f = new NexFleetDispatchFixture()) {
            f.port("hub",Factions.HEGEMONY,true);
            var destination=f.port("original-market",Factions.HEGEMONY,false);
            f.unrest.get(destination).setPenalty(8);
            var paid=order(f,"B",destination);
            var flight=new Delivery(paid.event());
            var replacement=f.port(destination.getId(),Factions.HEGEMONY,false);
            f.unrest.get(replacement).setPenalty(6);
            f.reload();
            flight.callback.run();
            assertEquals(8,f.unrest.get(destination).getPenalty());
            assertEquals(6,f.unrest.get(replacement).getPenalty());
            assertEquals(0,flight.clears.get());
            f.dispatches.advance();
            f.dispatches.advance();
            var refund=f.book.pending("B").get(0);
            assertEquals(Math.round(paid.fee()*.75f),refund.quantity());
            assertTrue(f.book.pending("A").isEmpty());
            assertTrue(f.book.pending("H").isEmpty());
            f.book.acknowledge("B",refund.id(),"APPLIED");
            f.reload();
            f.dispatches.advance();
            assertEquals("REFUNDED",f.card("B","order.").state());
        }
    }

    @Test void aDeliveryInterruptedAfterReducingUnrestStaysUnderReviewAndCannotRepeat() throws Exception {
        try (var f = new NexFleetDispatchFixture()) {
            f.port("hub",Factions.HEGEMONY,true);
            var target=f.port("original",Factions.HEGEMONY,false);
            f.unrest.get(target).setPenalty(8);
            var paid=order(f,"A",target);
            var interrupted=new Delivery(paid.event(),true);
            interrupted.callback.run();
            int reduced=f.unrest.get(target).getPenalty();
            assertTrue(reduced<8);
            f.reload();
            interrupted.callback.run();
            f.dispatches.advance();
            assertEquals(reduced,f.unrest.get(target).getPenalty());
            assertEquals(1,interrupted.clears.get());
            assertEquals("REVIEW",f.card("A","order.").state());
            assertTrue(f.book.pending("A").isEmpty());
        }
    }

    private record Paid(ReliefFleetIntelAlt event,int fee) {}

    private static Paid order(NexFleetDispatchFixture f,String actor,MarketAPI destination) throws Exception {
        var offer=f.target(actor,NexPersonalDispatches.Kind.RELIEF,destination);
        assertEquals("已登记个人派舰委托",f.dispatches.execute(actor,offer,"REQUEST"));
        f.dispatches.advance();
        var fee=f.book.pending(actor).get(0);
        assertEquals(-Math.round(Nex_StabilizePackage.getNominalCost(destination)*Nex_FleetRequest.RELIEF_COST_MULT),fee.quantity());
        f.book.acknowledge(actor,fee.id(),"APPLIED");
        f.dispatches.advance();
        assertEquals("ACTIVE",f.card(actor,"order.").state());
        var event=f.scripts.stream().filter(ReliefFleetIntelAlt.class::isInstance).map(ReliefFleetIntelAlt.class::cast)
                .reduce((earlier,later) -> later).orElseThrow();
        var target=ReliefFleetIntelAlt.class.getDeclaredField("target");
        target.setAccessible(true);
        assertSame(destination,target.get(event));
        return new Paid(event,-fee.quantity());
    }

    private static final class Delivery {
        final AtomicBoolean alive=new AtomicBoolean(true);
        final AtomicInteger clears=new AtomicInteger();
        final Script callback;

        Delivery(ReliefFleetIntelAlt event) throws Exception {
            this(event,false);
        }

        Delivery(ReliefFleetIntelAlt event,boolean interrupt) throws Exception {
            var cargo=proxy(CargoAPI.class,(key,args) -> {
                if ("clear".equals(key)) {
                    clears.incrementAndGet();
                    if (interrupt) throw new IllegalStateException("offline cargo write failure");
                }
                return null;
            });
            var fleet=proxy(CampaignFleetAPI.class,(key,args) -> switch (key) {
                case "isAlive" -> alive.get();
                case "getCargo" -> cargo;
                default -> null;
            });
            field(ReliefFleetIntelAlt.class,event,"assembling",false);
            field(ReliefFleetIntelAlt.class,event,"fleet",fleet);
            var method=ReliefFleetAI.class.getDeclaredMethod("getDeliveryScript");
            method.setAccessible(true);
            callback=(Script)method.invoke(new ReliefFleetAI(fleet,event));
        }
    }
}
