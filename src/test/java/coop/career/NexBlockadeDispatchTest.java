package coop.career;

import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.group.BaseFGAction;
import com.fs.starfarer.api.impl.campaign.intel.group.BlockadeFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.FleetGroupIntel;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import exerelin.campaign.intel.fleets.BlockadeWrapperIntel;
import exerelin.campaign.intel.fleets.NexBlockadeFGI;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NexBlockadeDispatchTest {
    @Test void paidBlockadesKeepTheirOriginalFactionAndOnlyVoluntaryRecallRefundsThePayer() throws Exception {
        try (var f = new NexFleetDispatchFixture()) {
            var source = f.port("hegemony-port",Factions.HEGEMONY,true);
            var alpha = f.port("alpha",Factions.TRITACHYON,false);
            var beta = f.port("beta",Factions.DIKTAT,false);
            var a = commission(f,"A",alpha);
            var b = commission(f,"B",beta);
            assertEquals(300f, f.stock.getFleetRequestStock());
            for (var nativeFleet : List.of(a,b)) {
                assertSame(source,nativeFleet.getFrom());
                assertSame(f.system,nativeFleet.getFgi().getBlockadeParams().where);
                assertNotNull(nativeFleet.getFgi().getRoute());
            }
            assertSame(alpha,a.getTarget());
            assertEquals(alpha.getFactionId(),a.getFgi().getBlockadeParams().targetFaction);
            assertSame(beta,b.getTarget());
            assertEquals(beta.getFactionId(),b.getFgi().getBlockadeParams().targetFaction);

            atAction(a.getFgi(),GenericRaidFGI.TRAVEL_ACTION);
            atAction(b.getFgi(),GenericRaidFGI.PAYLOAD_ACTION);
            assertTrue(a.getFgi().isCurrent(GenericRaidFGI.TRAVEL_ACTION));
            assertTrue(b.getFgi().isCurrent(GenericRaidFGI.PAYLOAD_ACTION));
            f.reload();
            var activeA = f.card("A","order.");
            assertTrue(activeA.choices().stream().anyMatch(choice -> "CANCEL".equals(choice.id()) && choice.label().contains("10050")));
            assertEquals("无权操作此委托",f.dispatches.execute("B",activeA,"CANCEL"));
            assertFalse(a.getFgi().isAborted());
            assertEquals("已登记本人撤单，结算以原生舰队阶段为准",f.dispatches.execute("A",activeA,"CANCEL"));
            assertTrue(a.getFgi().isAborted());
            assertFalse(b.getFgi().isAborted());

            b.getFgi().abort();
            f.reload();
            f.dispatches.advance();
            f.dispatches.advance();
            var refunds = f.book.pending("A").stream().filter(e -> e.id().startsWith("dispatch.refund.")).toList();
            assertEquals(List.of(10050),refunds.stream().map(CareerTransfers.Effect::quantity).toList());
            assertTrue(f.book.pending("B").stream().noneMatch(e -> e.id().startsWith("dispatch.refund.")));
            assertEquals("ENDED",f.card("B","order.").state());
            assertTrue(f.card("B","order.").detail().contains("TASK_FORCE_DEFEATED"));
            f.book.acknowledge("B",refunds.get(0).id(),"APPLIED");
            assertEquals("PENDING",f.book.status(refunds.get(0).id()));
            f.book.acknowledge("A",refunds.get(0).id(),"APPLIED");
            f.reload();
            f.dispatches.advance();
            assertEquals("REFUNDED",f.card("A","order.").state());
            assertTrue(f.book.pending("A").stream().noneMatch(e -> e.id().startsWith("dispatch.refund.")));
        }
    }

    @Test void arrivalAndTheOriginalCompletedPayloadCloseTheOrderWithoutARefund() throws Exception {
        try (var f = new NexFleetDispatchFixture()) {
            f.port("source",Factions.HEGEMONY,true);
            var target = f.port("original",Factions.TRITACHYON,false);
            var other = f.port("unrelated",Factions.DIKTAT,false);
            var event = commission(f,"A",target);
            var blockade = (NexBlockadeFGI)event.getFgi();
            atAction(blockade,GenericRaidFGI.PAYLOAD_ACTION);
            assertTrue(blockade.isCurrent(GenericRaidFGI.PAYLOAD_ACTION));
            var arrive = BlockadeFGI.class.getDeclaredMethod("applyBlockadeCondition");
            arrive.setAccessible(true);
            arrive.invoke(blockade);
            assertTrue(target.hasCondition(Conditions.BLOCKADED));
            assertFalse(other.hasCondition(Conditions.BLOCKADED));
            assertEquals("ACTIVE",f.card("A","order.").state());
            var action = blockade.getRaidAction();
            ((BaseFGAction)action).setElapsed(120f);
            action.setActionFinished(true);
            assertTrue(blockade.isSucceeded());
            blockade.endWrapperBasedOnOwnOutcome();
            f.reload();
            f.dispatches.advance();
            assertEquals("ENDED",f.card("A","order.").state());
            assertTrue(f.card("A","order.").detail().contains("SUCCESS"));
            assertTrue(f.book.pending("A").stream().noneMatch(e -> e.id().startsWith("dispatch.refund.")));
        }
    }

    private static BlockadeWrapperIntel commission(NexFleetDispatchFixture f,String actor,MarketAPI target) {
        var offer=f.target(actor,NexPersonalDispatches.Kind.BLOCKADE,target);
        assertEquals("已登记个人派舰委托",f.dispatches.execute(actor,offer,"AUTHORIZE"));
        f.dispatches.advance();
        var fee=f.book.pending(actor).stream().filter(e -> e.id().startsWith("dispatch.fee.")).findFirst().orElseThrow();
        assertEquals(-15000,fee.quantity());
        f.book.acknowledge(actor,fee.id(),"APPLIED");
        f.dispatches.advance();
        assertEquals("ACTIVE",f.card(actor,"order.").state());
        return f.scripts.stream().filter(BlockadeWrapperIntel.class::isInstance).map(BlockadeWrapperIntel.class::cast)
                .filter(w -> w.getTarget()==target).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static void atAction(BlockadeFGI blockade,String phase) throws Exception {
        var state=FleetGroupIntel.class.getDeclaredField("actions");
        state.setAccessible(true);
        var actions=(List<com.fs.starfarer.api.impl.campaign.intel.group.FGAction>)state.get(blockade);
        while (!phase.equals(blockade.getCurrentAction().getId())) actions.remove(0);
        var launched=FleetGroupIntel.class.getDeclaredField("spawnedFleets");
        launched.setAccessible(true);
        launched.setBoolean(blockade,true);
    }
}
