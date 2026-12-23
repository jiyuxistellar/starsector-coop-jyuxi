package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.PersonAPI;
import coop.testing.ApiProxies;
import exerelin.campaign.intel.agents.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;

class NexAgentStandingCrossTest {
    final SectorAPI sector=Global.getSector();
    final com.fs.starfarer.api.SettingsAPI settings=Global.getSettings();
    final com.fs.starfarer.api.FactoryAPI factory=Global.getFactory();
    @AfterEach void restore(){Global.setSector(sector);Global.setSettings(settings);Global.setFactory(factory);}

    @Test void anUncommissionedAgentsRepeatUsesOnlyItsOwnersReportedStanding() {
        var save = new HashMap<String, Object>();
        var authority = proxy(SectorAPI.class, (name, args) -> "getPersistentData".equals(name) ? save : null);
        var roster = new NexAgentRoster(authority, "H", new CareerTransfers(save, "H"));
        var target = proxy(FactionAPI.class, (name, args) -> switch (name) {
            case "getId" -> "hegemony";
            case "getRelationship" -> .67f;
            default -> null;
        });
        var commission = proxy(FactionAPI.class, (name, args) -> "getId".equals(name) ? "tritachyon" : null);
        Map<String, Float> balances = Map.of("H", .95f, "A", -.4f, "B", .09f, "C", .31f);
        var playerFaction = proxy(FactionAPI.class, (name, args) -> "getId".equals(name) ? "player" : null);
        assertTrue(Float.isNaN(roster.diplomaticStanding("A", target, playerFaction)));
        for (var seat : balances.entrySet()) {
            var ownFaction = proxy(FactionAPI.class, (name, args) -> switch (name) {
                case "getId" -> "player";
                case "getRelationship" -> seat.getValue();
                default -> null;
            });
            var guest = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFaction" -> ownFaction;
                case "getAllFactions" -> List.of(ownFaction, target);
                default -> null;
            });
            var message = new HashMap<String, Object>();
            NexAgentOrders.writeStanding(guest, message);
            roster.observeStanding(seat.getKey(), message.get(NexAgentOrders.STANDING_REPORT));
        }
        for (String seat : List.of("A", "B", "C")) {
            assertEquals(balances.get(seat), roster.diplomaticStanding(seat, target, playerFaction));
            assertEquals(.67f, roster.diplomaticStanding(seat, target, commission));
        }
        assertTrue(Float.isNaN(roster.diplomaticStanding("H", target, playerFaction)));
        roster.observeStanding("B", "broken report");
        assertTrue(Float.isNaN(roster.diplomaticStanding("B", target, playerFaction)));
        assertEquals(-.4f, roster.diplomaticStanding("A", target, playerFaction));
    }

    @Test void oldHistoryRetainsEachAgentsLastManualActionWhenSettledOrdersAreTrimmed() throws Exception {
        Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
        Global.setSettings(ApiProxies.whiteSettings());
        var save = new HashMap<String, Object>();
        var clock = proxy(CampaignClockAPI.class, (name, args) -> null);
        var authority = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPersistentData" -> save;
            case "getClock" -> clock;
            default -> null;
        });
        Global.setSector(authority);
        var person = proxy(PersonAPI.class, (name, args) -> null);
        var ours = proxy(FactionAPI.class, (name, args) -> "getId".equals(name) ? "player" : null);
        var target = proxy(FactionAPI.class, (name, args) -> "getId".equals(name) ? "hegemony" : null);
        var staff = new LinkedHashMap<String, NexAgentRoster.Personal>();
        var orders = new LinkedHashMap<String, NexAgentRoster.Order>();
        save.put("coop.nex.personalAgents.v1", staff);
        save.put("coop.nex.personalAgentOrders.v1", orders);
        var phase = NexAgentRoster.Order.class.getDeclaredField("phase");
        phase.setAccessible(true);
        var complete = Arrays.stream(phase.getType().getEnumConstants()).filter(value -> "COMPLETE".equals(value.toString())).findFirst().orElseThrow();
        var cancelled = Arrays.stream(phase.getType().getEnumConstants()).filter(value -> "CANCELLED".equals(value.toString())).findFirst().orElseThrow();
        for (String owner : List.of("A", "B", "C")) {
            String id = owner + "-original";
            var agent = new NexAgentRoster.Personal(person, ours, 1, owner, owner + "-agent", 1);
            staff.put(agent.key, agent);
            var order = new NexAgentRoster.Order();
            order.id = id;
            order.actor = owner;
            order.agent = agent.key;
            order.action = new NexAgentDiplomacy.RaiseRelationsAction(agent, null, ours, target, ours, false, new HashMap<>());
            phase.set(order, complete);
            orders.put(id, order);
            for (int index = 0; index < 70; index++) {
                var finished = new NexAgentRoster.Order();
                finished.id = owner + "-" + index;
                finished.actor = owner;
                finished.agent = agent.key;
                phase.set(finished, cancelled);
                orders.put(finished.id, finished);
            }
        }
        var roster = new NexAgentRoster(authority, "H", new CareerTransfers(save, "H"));
        roster.advance();
        assertEquals(51, orders.size());
        for (var agent : staff.values()) {
            assertEquals(agent.owner + "-original", agent.lastManualOrder);
            assertTrue(orders.containsKey(agent.lastManualOrder));
        }
    }
    @TestFactory Stream<DynamicTest> personalStandingNeverRunsAHostWorldChange(){
        return Stream.of("A","B","C").flatMap(owner->Stream.of(.08f,-.04f).map(delta->DynamicTest.dynamicTest(owner+" / "+delta,()->{
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());Global.setSettings(ApiProxies.whiteSettings());
            var save=new HashMap<String,Object>();
            var sector=proxy(SectorAPI.class,(n,a)->n.equals("getPersistentData")?save:null);
            Global.setSector(sector);
            var ours=proxy(FactionAPI.class,(n,a)->n.equals("getId")?"player":null);
            var target=proxy(FactionAPI.class,(n,a)->n.equals("getId")?"hegemony":null);
            var person=proxy(PersonAPI.class,(n,a)->null);
            var agent=new NexAgentRoster.Personal(person,ours,1,owner,"a",1);
            var act=new NexAgentDiplomacy.RaiseRelationsAction(agent,null,ours,target,ours,false,new HashMap<>());
            var order=new NexAgentRoster.Order();order.id="unique";order.actor=owner;order.agent="a";order.sponsor="";order.action=act;
            var phase=NexAgentRoster.Order.class.getDeclaredField("phase");phase.setAccessible(true);
            @SuppressWarnings({"unchecked","rawtypes"}) Object active=Enum.valueOf((Class)phase.getType(),"ACTIVE");phase.set(order,active);
            save.put("coop.nex.personalAgentOrders.v1",Map.of(order.id,order));
            for(int i=0;i<2;i++)NexAgentDiplomacy.apply(act,ours,target,delta,delta,null,null,null,false,()->{throw new AssertionError("host relationship changed");});
            var tx=new CareerTransfers(save,"H");
            for(var player:List.of("H","A","B","C"))assertEquals(player.equals(owner)?1:0,tx.pending(player).size());
            var e=tx.pending(owner).get(0);var t=AgentStandingReceipt.Terms.read(e.payload());
            assertEquals("hegemony",t.faction());assertEquals(delta,t.roll(),.00001f);
            assertEquals(AgentStandingReceipt.key("unique",owner,"hegemony"),e.id());
            assertEquals("REFUSED",tx.apply("not-the-owner",e,null));
        })));
    }
    @Test void limitsAndCommissionerCapsAreDirectional(){
        var terms=new AgentStandingReceipt.Terms("order","pirates",-.3f,false,RepLevel.NEUTRAL,null,RepLevel.HOSTILE);
        assertEquals(.09f,terms.target(.7f),.00001f);
        assertEquals(-.74f,terms.target(-.69f),.00001f);
        var absolute=new AgentStandingReceipt.Terms("order","independent",.4f,true,null,null,null);
        assertEquals(.4f,absolute.target(-.8f),.00001f);
    }
}
