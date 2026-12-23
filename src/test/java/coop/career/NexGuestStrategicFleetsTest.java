package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static coop.career.NexGuestStrategicFleets.*;
import static org.junit.jupiter.api.Assertions.*;

class NexGuestStrategicFleetsTest {
    private final SettingsAPI settings = Global.getSettings();

    @BeforeEach void before() { Global.setSettings(ApiProxies.whiteSettings()); }
    @AfterEach void after() { Global.setSettings(settings); }

    @Test
    void paidNativeFleetHasOneControllerAndOriginalRouteAfterRejoin() {
        var f = new Fixture();
        assertTrue(f.orders.cards("host").isEmpty());
        var offer = f.orders.cards("A").get(0);
        f.orders.execute("B", offer, "REQUEST");
        assertTrue(f.transfers.pending("A").isEmpty());
        f.orders.execute("A", offer, "REQUEST");
        assertTrue(f.transfers.pending("B").isEmpty());
        var fee = f.transfers.pending("A").get(0);
        assertEquals(-60_000, fee.quantity());
        f.transfers.acknowledge("B", fee.id(), "APPLIED");
        f.orders.advance();
        assertEquals(0, f.launches);
        f.transfers.acknowledge("A", fee.id(), "APPLIED");
        f.orders.advance();
        f.orders.advance();
        assertEquals(1, f.launches);
        var first = f.orders.cards("A").get(0);
        for (String actor : List.of("host", "B", "C")) {
            assertTrue(f.orders.cards(actor).stream().noneMatch(card -> card.id().equals(first.id())));
            f.orders.execute(actor, first, "PATROL");
        }
        assertEquals(0, f.assignments);

        f.position = "下一网格";
        assertEquals(first.revision(), f.orders.cards("A").get(0).revision());
        f.orders.execute("A", first, "PATROL");
        assertEquals(1, f.assignments);
        assertSame(f.patrol, f.target);
        var stale = f.orders.cards("A").get(0);
        f.task = new Object();
        f.orders.execute("A", stale, "RECALL");
        assertEquals(1, f.assignments);

        var order = f.savedOrder();
        CareerBoard.table(f.save, BOOK).put(order.id(), order.with(Phase.STARTING).write());
        var restored = f.reconnect();
        restored.advance();
        restored.execute("A", stale, "RECALL");
        assertEquals(1, f.assignments);
        var current = restored.cards("A").get(0);
        restored.execute("A", current, "RECALL");
        assertEquals(2, f.assignments);
        assertSame(f.home, f.target);
        assertEquals(1, f.launches);
    }

    @Test
    void changedCommissionRefundsExactPayerWithoutSpendingPoolOrSpawning() {
        var f = new Fixture();
        f.orders.execute("A", f.orders.cards("A").get(0), "REQUEST");
        var fee = f.transfers.pending("A").get(0);
        f.transfers.acknowledge("A", fee.id(), "APPLIED");
        f.commissions.put("A", "");
        var resumed = f.reconnect();
        resumed.advance();
        resumed.advance();
        resumed.advance();
        assertEquals(0, f.launches);
        assertTrue(f.transfers.pending("B").isEmpty());
        var refunds = f.transfers.pending("A");
        assertEquals(1, refunds.size());
        assertEquals(60_000, refunds.get(0).quantity());
        f.transfers.acknowledge("A", refunds.get(0).id(), "APPLIED");
        f.reconnect().advance();
        assertEquals(Phase.REFUNDED, f.savedOrder().phase());
        assertTrue(f.transfers.pending("A").isEmpty());
    }

    @Test
    void oneFactionSlotCannotBeUsedTwiceByTwoPaidRequests() {
        var f = new Fixture();
        f.singleSlot = true;
        var first = f.orders.cards("A").get(0);
        var second = f.orders.cards("B").get(0);
        f.orders.execute("A", first, "REQUEST");
        f.orders.execute("B", second, "REQUEST");
        for (String owner : List.of("A", "B")) {
            var fee = f.transfers.pending(owner).get(0);
            f.transfers.acknowledge(owner, fee.id(), "APPLIED");
        }
        f.orders.advance();
        f.orders.advance();
        assertEquals(1, f.launches);
        assertTrue(f.transfers.pending("A").isEmpty());
        assertEquals(60_000, f.transfers.pending("B").get(0).quantity());
        assertEquals("等待退款", f.orders.cards("B").get(0).state());
    }

    @org.junit.jupiter.api.TestFactory java.util.stream.Stream<org.junit.jupiter.api.DynamicTest> raidAndRebuildPermissions(){
        return List.of("A","B","C").stream().map(owner->org.junit.jupiter.api.DynamicTest.dynamicTest(owner+" strategic raid",()->{
            var f=new Fixture();var orders=f.orders;
            var opening=orders.cards(owner).get(0);orders.execute(owner,opening,"REQUEST");
            var fee=f.transfers.pending(owner).get(0);f.transfers.acknowledge(owner,fee.id(),"APPLIED");orders.advance();
            var first=orders.cards(owner).get(0);String option=first.choices().stream().map(CareerBoard.Choice::id).filter(id->id.startsWith("EVENT.")).findFirst().orElseThrow();
            for(var other:List.of("host","A","B","C"))if(!owner.equals(other))orders.execute(other,first,option);
            assertEquals(0,f.assignments);
            f.offense=false;orders.execute(owner,first,option);assertEquals(0,f.assignments);
            var fresh=orders.cards(owner).get(0);orders.execute(owner,fresh,option);assertEquals(1,f.assignments);
            orders.execute(owner,fresh,option);assertEquals(1,f.assignments);
            var rebuild=orders.cards(owner).get(0);f.damaged=false;orders.execute(owner,rebuild,"REBUILD");assertEquals(1,f.assignments);
            f.damaged=true;orders.execute(owner,orders.cards(owner).get(0),"REBUILD");assertEquals(2,f.assignments);
        }));
    }
    @org.junit.jupiter.api.TestFactory java.util.stream.Stream<org.junit.jupiter.api.DynamicTest> releasePinnedShipAtItsPort(){
        return List.of("A","B","C").stream().map(owner->org.junit.jupiter.api.DynamicTest.dynamicTest(owner+" release at home",()->{
            var f=new Fixture();var orders=f.orders;
            orders.execute(owner,orders.cards(owner).get(0),"REQUEST");
            var payment=f.transfers.pending(owner).get(0);f.transfers.acknowledge(owner,payment.id(),"APPLIED");orders.advance();
            var card=orders.cards(owner).get(0);
            assertTrue(card.choices().stream().noneMatch(c->c.id().equals("RELEASE")));
            f.docked=true;card=orders.cards(owner).get(0);
            assertTrue(card.choices().stream().anyMatch(c->c.id().equals("RELEASE")));
            for(var other:List.of("host","A","B","C"))if(!owner.equals(other))orders.execute(other,card,"RELEASE");
            assertEquals(0,f.returnCalls);
            orders.execute(owner,card,"RELEASE");assertEquals(Phase.RELEASING,f.savedOrder().phase());
            var resumed=f.reconnect();f.canFinish=true;resumed.advance();resumed.advance();
            assertEquals(Phase.ENDED,f.savedOrder().phase());assertEquals(2,f.returnCalls);
            assertTrue(f.transfers.pending(owner).isEmpty());
        }));
    }
    private static final class Fixture implements Native {
        final Map<String, Object> save = new HashMap<>();
        final Map<String, String> commissions = new HashMap<>(Map.of("A", "commission", "B", "commission", "C", "commission"));
        final LocationAPI location = proxy(LocationAPI.class, name -> null);
        final SectorEntityToken home = token("home");
        final SectorEntityToken patrol = token("patrol");
        final CampaignFleetAPI owner = fleet("A");
        final CampaignFleetAPI b = fleet("B");
        final CampaignFleetAPI c = fleet("C");
        final FactionAPI faction = proxy(FactionAPI.class, name -> "getId".equals(name) ? "commission" : null);
        final MarketAPI port = proxy(MarketAPI.class, name -> switch (name) {
            case "isInEconomy" -> true;
            case "getId", "getName" -> "origin";
            case "getFactionId" -> "commission";
            case "getFaction" -> faction;
            case "getPrimaryEntity" -> home;
            default -> null;
        });
        final EconomyAPI economy = proxy(EconomyAPI.class, name -> switch (name) {
            case "getMarketsCopy" -> List.of(port);
            case "getMarket" -> port;
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, name -> switch (name) {
            case "getPersistentData" -> save;
            case "getEconomy" -> economy;
            case "getFaction" -> faction;
            default -> null;
        });
        final CareerTransfers transfers = new CareerTransfers(save, "scope");
        final NexGuestStrategicFleets orders = reconnect();
        final IntelInfoPlugin intel = proxy(IntelInfoPlugin.class, name -> null);
        SectorEntityToken target = home;
        Object task = new Object();
        String phase = "ASSEMBLED";
        String position = "原位置";
        int launches;
        int assignments;
        boolean singleSlot;
        boolean damaged=true,offense=true,docked,canFinish;
        int returnCalls;
        final CampaignFleetAPI commissioned=fleet("commissioned-task-group");
        @Override public boolean canRelease(RouteView view){return docked;}
        @Override public boolean release(MarketAPI origin,IntelInfoPlugin current,CampaignFleetAPI returning){
            assertSame(port,origin);assertSame(intel,current);assertSame(commissioned,returning);
            returnCalls++;return canFinish;
        }
        @Override public boolean canRebuild(RouteView view){return damaged;}
        @Override public List<Raid> raids(RouteView view){return List.of(new Raid(intel,offense,offense?"进攻":"协防"));}
        @Override public boolean join(RouteView view,Raid raid){if(raid.offensive()!=offense)return false;assignments++;task=new Object();return true;}

        NexGuestStrategicFleets reconnect() {
            return new NexGuestStrategicFleets(sector, "host", transfers,
                    Map.of("A", owner, "B", b, "C", c)::get, key -> commissions.getOrDefault(key, ""), this);
        }

        Order savedOrder() { return Order.read(CareerBoard.table(save, BOOK).values().iterator().next()); }

        private SectorEntityToken token(String id) {
            return proxy(SectorEntityToken.class, name -> switch (name) {
                case "getId", "getName" -> id;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
        }

        private CampaignFleetAPI fleet(String id) {
            return proxy(CampaignFleetAPI.class, name -> switch (name) {
                case "getId" -> id;
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
        }

        @Override public Terms terms(MarketAPI market) {
            return market == port && (!singleSlot || launches == 0) ? new Terms(150, 60_000) : null;
        }
        @Override public IntelInfoPlugin prepare(MarketAPI market, Terms wanted) { return intel; }
        @Override public Launch launch(MarketAPI market, Terms wanted, IntelInfoPlugin pinned) { launches++; return Launch.ACTIVE; }
        @Override public boolean launched(MarketAPI market, IntelInfoPlugin pinned) { return market == port && pinned == intel && launches == 1; }
        @Override public RouteView observe(MarketAPI market, IntelInfoPlugin pinned, CampaignFleetAPI actor) {
            return launched(market, pinned) ? new RouteView(null, null, task, commissioned, actor, target, patrol, home, phase, position) : null;
        }
        @Override public boolean assign(RouteView view, Action action) {
            assignments++;
            target = view.destination(action);
            phase = action == Action.PATROL ? "PATROL" : "WAIT_ORBIT";
            task = new Object();
            return true;
        }
    }

    private static <T> T proxy(Class<T> type, Function<String, Object> get) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if ("equals".equals(method.getName())) return proxy == args[0];
            if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
            Object value = get.apply(method.getName());
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}
