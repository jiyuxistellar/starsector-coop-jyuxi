package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.econ.ReinforcedDefenses;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexDefenseReinforcementTest {
    @Test void onlyThePayerCanWithdrawAndLateDebitsReturnAfterReadingTheOrderAgain() {
        var old = Global.getSector();
        try {
            var w = new Market("A");
            Global.setSector(w.sector);
            var board = w.adapter();
            board.choose("A", board.cards("A").get(0), "DEPLOY");
            board.advance();
            var debits = List.copyOf(w.transfers.pending("A"));
            assertEquals(4, debits.size());
            var pending = board.cards("A").stream().filter(c -> c.choices().stream()
                    .anyMatch(choice -> "CANCEL".equals(choice.id()))).findFirst().orElseThrow();
            assertNotEquals("已登记撤销，等待本人原付款结算", board.choose("B", pending, "CANCEL"));
            assertEquals("已登记撤销，等待本人原付款结算", board.choose("A", pending, "CANCEL"));
            for (var debit : debits) w.transfers.acknowledge("A", debit.id(), "APPLIED");
            var reopened = w.adapter();
            reopened.advance();
            reopened.advance();
            var refunds = w.transfers.pending("A");
            assertEquals(4, refunds.size());
            for (var debit : debits) {
                var refund = refunds.stream().filter(e -> e.id().equals(debit.id() + ".refund")).findFirst().orElseThrow();
                assertEquals(-debit.quantity(), refund.quantity());
                w.transfers.acknowledge("A", refund.id(), "APPLIED");
            }
            assertTrue(w.transfers.pending("B").isEmpty());
            reopened.advance();
            assertEquals(0, w.installations.get());
            assertTrue(CareerBoard.table(w.save,"nexColonyReinforcement").isEmpty());
        } finally { CoopGuestMirrorHandle.clear(); Global.setSector(old); }
    }

    @Test void aReplacementMarketWithTheSameIdCannotReceiveTheOriginalPaidDefense() {
        var old = Global.getSector();
        try {
            var a = new Market("A");
            Global.setSector(a.sector);
            var board = a.adapter();
            board.choose("A", board.cards("A").get(0), "DEPLOY");
            board.advance();
            for (var debit : a.transfers.pending("A")) a.transfers.acknowledge("A", debit.id(), "APPLIED");
            var replacement = new Market("B");
            a.currentMarket = replacement.market;
            assertEquals(a.market.getId(), replacement.market.getId());
            assertEquals(a.market.getFactionId(), replacement.market.getFactionId());
            assertNotSame(a.market, replacement.market);
            var reopened = a.adapter();
            reopened.advance();
            assertEquals(0, a.installations.get());
            assertEquals(0, replacement.installations.get());
            assertEquals(4, a.transfers.pending("A").size());
            assertTrue(a.transfers.pending("B").isEmpty());
        } finally { CoopGuestMirrorHandle.clear(); Global.setSector(old); }
    }

    @Test void twoPaidTermsExtendOneNativeConditionUntilItsActualExpiry() {
        var old = Global.getSector();
        try {
            var w = new Market("A");
            Global.setSector(w.sector);
            for (String actor : List.of("A", "B")) {
                var adapter = w.adapter();
                adapter.choose(actor, adapter.cards(actor).get(0), "DEPLOY");
                adapter.advance();
                assertEquals(4, w.transfers.pending(actor).size());
                for (var debit : w.transfers.pending(actor)) w.transfers.acknowledge(actor, debit.id(), "APPLIED");
                w.adapter().advance();
                assertEquals(1, w.installations.get());
            }
            w.defense.advance(2 * ReinforcedDefenses.BASE_TIME - 1f);
            assertTrue(w.defenseInstalled);
            w.defense.advance(1f);
            assertFalse(w.defenseInstalled);
        } finally { CoopGuestMirrorHandle.clear(); Global.setSector(old); }
    }

    @Test void allFourSeatsCanPayTheirOwnNativePackageButOnlyOneCanExtendAnOrder() {
        var old=Global.getSector();
        try {
            for (String actor:List.of("H","A","B","C")) {
                var w=new Market(actor);
                Global.setSector(w.sector);
                var adapter=w.adapter();
                var quoted=NexDefenseReinforcement.costs(w.market);
                assertEquals(Map.of("credits",4000,Commodities.SUPPLIES,40,Commodities.MARINES,50,Commodities.HAND_WEAPONS,10),quoted);
                String other=actor.equals("B")?"C":"B";
                var command=adapter.cards(actor).get(0);
                var competing=adapter.cards(other).get(0);
                adapter.choose(actor,command,"DEPLOY");
                adapter.choose(other,competing,"DEPLOY");
                adapter.advance();
                assertTrue(w.transfers.pending(other).isEmpty());
                assertEquals(0,w.installations.get());
                var all=w.transfers.pending(actor);
                assertEquals(4,all.size());
                for (var payment:all) {
                    w.transfers.acknowledge(other,payment.id(),"APPLIED");
                    assertEquals("PENDING",w.transfers.status(payment.id()));
                    assertEquals(-quoted.get(payment.item()),payment.quantity());
                    w.transfers.acknowledge(actor,payment.id(),"APPLIED");
                }
                var reloaded=w.adapter();
                reloaded.advance();
                reloaded.advance();
                assertEquals(1,w.installations.get());
                assertTrue(w.transfers.pending(actor).isEmpty());
                assertTrue(CareerBoard.table(w.save,"nexColonyReinforcement").isEmpty());
                CoopGuestMirrorHandle.clear();
            }
        } finally {CoopGuestMirrorHandle.clear();Global.setSector(old);}
    }

    private static final class Market {
        final Map<String,Object> save=new HashMap<>();
        final CareerTransfers transfers=new CareerTransfers(save,"room");
        final AtomicInteger installations=new AtomicInteger();
        final SectorAPI sector;
        final MarketAPI market;
        final ReinforcedDefenses defense=new ReinforcedDefenses();
        MarketAPI currentMarket;
        boolean defenseInstalled;
        Market(String actor) {
            var loc=proxy(LocationAPI.class,(name,args) -> null);
            var point=new Vector2f(50,0);
            var entity=proxy(SectorEntityToken.class,(name,args) -> switch (name) {
                case "getContainingLocation" -> loc;
                case "getLocation" -> point;
                default -> null;
            });
            var fleet=proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
                case "getContainingLocation" -> loc;
                case "getLocation" -> point;
                case "isAlive" -> true;
                default -> null;
            });
            var condition=proxy(MarketConditionAPI.class,(name,args) -> switch (name) {
                case "getPlugin" -> defense;
                case "getIdForPluginModifications" -> "native_1";
                default -> null;
            });
            var memoryValues=new HashMap<String,Object>();
            var memory=proxy(MemoryAPI.class,(name,args)->switch(name) {
                case "set" -> {memoryValues.put((String)args[0],args[1]);yield null;}
                case "get","getString" -> memoryValues.get(args[0]);
                default -> null;
            });
            market=proxy(MarketAPI.class,(name,args) -> switch (name) {
                case "getId" -> "market";
                case "getFactionId" -> "persean";
                case "getName" -> "Original market";
                case "getSize" -> 4;
                case "getPrimaryEntity" -> entity;
                case "isInEconomy" -> true;
                case "getCondition" -> defenseInstalled?condition:null;
                case "getMemoryWithoutUpdate" -> memory;
                case "addCondition" -> {installations.incrementAndGet();defenseInstalled=true;yield "native_1";}
                case "removeSpecificCondition" -> {defenseInstalled=false;yield null;}
                default -> null;
            });
            defense.init(market, condition);
            currentMarket = market;
            var economy=proxy(EconomyAPI.class,(name,args) -> switch (name) {
                case "getMarketsCopy" -> List.of(currentMarket);
                case "getMarket" -> "market".equals(args[0])?currentMarket:null;
                default -> null;
            });
            sector=proxy(SectorAPI.class,(name,args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                case "getPlayerFleet" -> fleet;
                case "getClock" -> proxy(CampaignClockAPI.class,(method,values) -> "convertToDays".equals(method) ? values[0] : null);
                default -> null;
            });
            for (String seat:List.of("A","B","C"))
                CoopGuestMirrorHandle.publish(seat,seat.equals(actor)?fleet:proxy(CampaignFleetAPI.class,(name,args) -> switch(name) {
                    case "getContainingLocation" -> loc;
                    case "getLocation" -> point;
                    case "isAlive" -> true;
                    default -> null;
                }));
        }
        NexDefenseReinforcement adapter() {return new NexDefenseReinforcement(sector,"H",transfers,(seat,target) -> true);}
    }
}
