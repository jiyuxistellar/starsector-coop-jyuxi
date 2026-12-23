package coop.career;

import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import exerelin.campaign.CovertOpsManager;
import exerelin.campaign.intel.agents.AgentIntel;
import exerelin.campaign.intel.agents.Injury;
import exerelin.campaign.intel.agents.Travel;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class NexAgentLifecycleTest {
    @Test void paidRecruitmentWaitsForOriginalGuestAndEveryMonthlyDebitBelongsToItsEmployer() throws Exception {
        try (var f=new NexAgentOfflineFixture()) {
            var bSystem=f.world.system("b-system");
            f.world.systems.add(bSystem);
            var aHome=f.world.port("a-port",Factions.HEGEMONY,true);
            var bHome=f.world.port("b-port",Factions.HEGEMONY,4,true,bSystem);
            f.assign("A",aHome);
            f.assign("B",bHome);
            var aHire=card(f,"A","HIRE");
            var bHire=card(f,"B","HIRE");
            assertEquals(aHome.getId(),aHire.target());
            assertEquals(bHome.getId(),bHire.target());
            assertEquals("此人无法操作",f.roster.execute("B",aHire,"HIRE"));
            assertTrue(f.roster.cards("H").isEmpty());
            assertEquals("正在从本人账户支付聘用费",f.roster.execute("A",aHire,"HIRE"));
            assertEquals("正在从本人账户支付聘用费",f.roster.execute("B",bHire,"HIRE"));
            f.roster.advance();
            var aDebit=pending(f,"A","agent.fee.");
            var bDebit=pending(f,"B","agent.fee.");
            int wage=AgentIntel.getSalary(1);
            assertEquals(-4*wage,aDebit.quantity());
            assertEquals(-4*wage,bDebit.quantity());
            f.world.book.acknowledge("B",aDebit.id(),"APPLIED");
            assertEquals("PENDING",f.world.book.status(aDebit.id()));
            f.acknowledge("A",aDebit);
            f.acknowledge("B",bDebit);
            f.disconnect("A");
            f.reload();
            f.roster.advance();
            f.roster.advance();
            assertTrue(f.world.book.pending("A").isEmpty());
            assertTrue(f.agents().values().stream().noneMatch(a -> a.owner.equals("A")));
            var stockB=agent(f,"B");
            assertSame(bHome,stockB.getMarket());
            f.present("A");
            f.reload();
            f.roster.advance();
            var stockA=agent(f,"A");
            assertSame(aHome,stockA.getMarket());
            assertNotEquals(stockA.getAgent().getId(),stockB.getAgent().getId());
            assertTrue(CovertOpsManager.getManager().getAgents().isEmpty());
            assertEquals(100_000-4*wage,f.credits("A"));
            assertEquals(100_000-4*wage,f.credits("B"));
            assertEquals("APPLIED",f.apply("A",aDebit));

            f.world.month+=2;
            f.disconnect("A");
            f.reload();
            f.roster.advance();
            var firstA=pending(f,"A","agent.wage.");
            var firstB=pending(f,"B","agent.wage.");
            assertNotEquals(firstA.id(),firstB.id());
            assertEquals(-wage,firstA.quantity());
            f.credits("B",wage-1);
            f.acknowledge("B",firstB);
            f.roster.advance();
            assertTrue(stockB.suspended);
            assertEquals(wage-1,f.credits("B"));
            assertEquals(100_000-4*wage,f.credits("A"));
            f.credits("B",50_000);
            assertEquals("已复核本人原账期的特工工资",f.roster.execute("B",card(f,"B","SALARY"),"SALARY"));
            assertEquals(firstB.id(),pending(f,"B","agent.wage.").id());
            f.acknowledge("B",firstB);
            f.roster.advance();
            f.roster.advance();
            var secondB=pending(f,"B","agent.wage.");
            assertNotEquals(firstB.id(),secondB.id());
            f.acknowledge("B",secondB);
            f.roster.advance();
            assertEquals(50_000-2*wage,f.credits("B"));
            f.present("A");
            f.reload();
            f.acknowledge("A",firstA);
            assertEquals("APPLIED",f.apply("A",firstA));
            f.roster.advance();
            f.roster.advance();
            f.acknowledge("A",pending(f,"A","agent.wage."));
            f.roster.advance();
            assertEquals(100_000-6*wage,f.credits("A"));
            assertTrue(f.world.book.pending("A").isEmpty());
            assertEquals("已解雇本人特工",f.roster.execute("B",card(f,"B","DISMISS"),"DISMISS"));
            assertSame(stockA,agent(f,"A"));
            assertTrue(f.agents().values().stream().noneMatch(a -> a.owner.equals("B")));
        }
    }

    @Test void originalTravelCancelsBeforeDepartureAndTreatmentResumesWithTheSameAgent() throws Exception {
        try (var f=new NexAgentOfflineFixture()) {
            var system=f.world.system("travel-system");
            f.world.systems.add(system);
            var origin=f.world.port("origin",Factions.HEGEMONY,true);
            var destination=f.world.port("travel-port",Factions.HEGEMONY,4,true,system);
            f.assign("A",origin);
            f.assign("B",destination);
            var agentA=hire(f,"A");
            var agentB=hire(f,"B");
            orderTravel(f,"A",destination);
            var initial=assertInstanceOf(Travel.class,agentA.active());
            assertTrue(initial.canAbort());
            var cancel=card(f,"A","CANCEL");
            assertEquals("此人无法操作",f.roster.execute("B",cancel,"CANCEL"));
            assertEquals("已提交本人撤单请求",f.roster.execute("A",cancel,"CANCEL"));
            f.disconnect("A");
            f.reload();
            f.roster.advance();
            assertNull(agentA.active());
            assertSame(origin,agentA.getMarket());
            assertSame(destination,agentB.getMarket());
            f.present("A");
            orderTravel(f,"A",destination);
            var next=assertInstanceOf(Travel.class,agentA.active());
            assertNotSame(initial,next);
            assertEquals(0,next.getCost());
            var oldCancel=card(f,"A","CANCEL");
            next.advanceImpl(2.01f);
            assertNull(agentA.getMarket());
            assertFalse(next.canAbort());
            assertTrue(f.roster.cards("A").stream().noneMatch(c -> c.choices().stream().anyMatch(ch -> "CANCEL".equals(ch.id()))));
            assertEquals("订单已变化",f.roster.execute("A",oldCancel,"CANCEL"));
            f.disconnect("A");
            f.reload();
            next.advanceImpl(5f);
            f.roster.advance();
            assertSame(destination,agentA.getMarket());
            assertTrue(next.getResult().isSuccessful());
            assertNull(agentA.active());
            var injury=new Injury(agentA,f.world.factions.get(Factions.HEGEMONY),destination.getFaction(),false,Map.of());
            agentA.begin(injury);
            assertFalse(injury.canAbort());
            assertTrue(f.roster.cards("A").stream().anyMatch(c -> "住院治疗".equals(c.state())));
            assertTrue(f.roster.cards("A").stream().noneMatch(c -> c.choices().stream().anyMatch(ch -> "DISMISS".equals(ch.id()))));
            assertEquals("待命",card(f,"B","DISMISS").state());
            f.present("A");
            f.reload();
            injury.advanceImpl(50f);
            assertTrue(injury.getResult().isSuccessful());
            assertNull(agentA.active());
            assertEquals("已解雇本人特工",f.roster.execute("A",card(f,"A","DISMISS"),"DISMISS"));
            assertSame(agentB,agent(f,"B"));
            assertEquals(92_000,f.credits("A"));
            assertEquals(92_000,f.credits("B"));
        }
    }

    @Test void replacingThePaidHiringPortRefundsOnlyTheOriginalEmployer() throws Exception {
        try (var f=new NexAgentOfflineFixture()) {
            var port=f.world.port("hired-at",Factions.HEGEMONY,true);
            f.assign("A",port);
            assertEquals("正在从本人账户支付聘用费",f.roster.execute("A",card(f,"A","HIRE"),"HIRE"));
            f.roster.advance();
            var debit=pending(f,"A","agent.fee.");
            f.acknowledge("A",debit);
            assertNotSame(port,f.world.port(port.getId(),Factions.HEGEMONY,true));
            f.reload();
            f.roster.advance();
            f.roster.advance();
            var refund=pending(f,"A","agent.refund.");
            assertEquals(-debit.quantity(),refund.quantity());
            assertTrue(f.world.book.pending("B").isEmpty());
            f.acknowledge("A",refund);
            assertEquals("APPLIED",f.apply("A",refund));
            f.roster.advance();
            assertTrue(f.agents().isEmpty());
            assertEquals(100_000,f.credits("A"));
        }
    }

    static NexAgentRoster.Personal hire(NexAgentOfflineFixture f,String actor) {
        assertEquals("正在从本人账户支付聘用费",f.roster.execute(actor,card(f,actor,"HIRE"),"HIRE"));
        f.roster.advance();
        f.acknowledge(actor,pending(f,actor,"agent.fee."));
        f.roster.advance();
        return agent(f,actor);
    }

    static NexAgentRoster.Personal agent(NexAgentOfflineFixture f,String actor) {
        return f.agents().values().stream().filter(a -> actor.equals(a.owner)).findFirst().orElseThrow();
    }

    static CareerTransfers.Effect pending(NexAgentOfflineFixture f,String actor,String prefix) {
        return f.world.book.pending(actor).stream().filter(e -> e.id().startsWith(prefix)).findFirst().orElseThrow();
    }

    static CareerBoard.Card card(NexAgentOfflineFixture f,String actor,String choice) {
        return f.roster.cards(actor).stream().filter(c -> c.choices().stream().anyMatch(ch -> choice.equals(ch.id()))).findFirst().orElseThrow();
    }

    static void quote(NexAgentOfflineFixture f,String actor,Predicate<String> selected) {
        var staff=f.roster.cards(actor).stream().filter(c -> c.id().startsWith(NexAgentOrders.PREFIX+"staff.")).findFirst().orElseThrow();
        var choice=staff.choices().stream().filter(ch -> selected.test(ch.label())).findFirst().orElseThrow();
        assertEquals("请核对行动与费用",f.roster.execute(actor,staff,choice.id()));
        assertEquals("已提交本人特工订单",f.roster.execute(actor,card(f,actor,"CONFIRM"),"CONFIRM"));
        f.roster.advance();
    }

    private static void orderTravel(NexAgentOfflineFixture f,String actor,MarketAPI target) {
        quote(f,actor,label -> label.equals("转移到"+target.getName()));
    }
}
