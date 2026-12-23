package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import coop.net.CoopJson;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexDecivTransactionsTest {
    private static final String CONTRACT = "88888888-1888-4888-8888-888888888888";
    private static final String P = NexDecivView.P;

    @Test void aBarterGrantsOnlyItsOriginalCustomerTheNativeAchievement() {
        withWorld(world -> {
            world.offer("barter", 8, 12, "2");
            world.order("barter", "PAY", "B", "2", 8, 12);
            world.transactions.advance();
            var debit = world.transfers.pending("B").get(0);
            assertEquals(CONTRACT + ".pay", debit.id());
            world.transfers.acknowledge("A", debit.id(), "APPLIED");
            world.transactions.advance();
            assertEquals("PAY", world.phase());
            world.transfers.acknowledge("B", debit.id(), "APPLIED");
            world.transactions = new NexDecivTransactions(world.sector, world.transfers);
            world.transactions.advance();
            world.transactions.advance();
            var prize = world.transfers.pending("B");
            assertEquals(1, prize.stream().filter(e -> "nex_oneMansTrash".equals(e.item())).count());
            assertEquals(8, prize.stream().filter(e -> Commodities.SUPPLIES.equals(e.item())).findFirst().orElseThrow().quantity());
            assertEquals("DONE", world.phase());
            for (String other : List.of("A", "C", "H")) assertTrue(world.transfers.pending(other).isEmpty());
        });
    }

    @Test void anExpiredOfferCannotPayItsRewardWhenTheOldDebitFinallyArrives() {
        withWorld(world -> {
            world.offer("barter",8,12,"2");
            world.order("barter","CONSUME","B","1",8,12);
            var debit = new CareerTransfers.Effect(CONTRACT+".pay","B","COMMODITY",Commodities.FUEL,"",-12);
            world.transfers.queue(debit);
            world.transfers.acknowledge("A",debit.id(),"APPLIED");
            world.transactions.advance();
            assertEquals("REFUND",world.phase());
            assertEquals(List.of(debit),world.transfers.pending("B"));
            world.transfers.acknowledge("B",debit.id(),"APPLIED");
            world.transactions = new NexDecivTransactions(world.sector,world.transfers);
            world.transactions.advance();
            var refund = world.transfers.pending("B").get(0);
            assertEquals(CONTRACT+".refund",refund.id());
            assertEquals(12,refund.quantity());
            assertTrue(Boolean.TRUE.equals(world.flags.get(P+"hasEvent")));
            for (String player : List.of("H","A","C")) assertTrue(world.transfers.pending(player).isEmpty());
            world.transfers.acknowledge("B",refund.id(),"APPLIED");
            world.transactions.advance();
            assertEquals("EXPIRED",world.phase());
            assertTrue(world.transfers.pending("B").isEmpty());
        });
    }

    @Test void theNativeSettlementRaidNeedsTheAssignedPlayersReceipt() {
        withWorld(world -> {
            world.offer("raid",30,0,"7");
            world.order("raid","PAY","C","7",30,0);
            world.transactions.advance();
            var grant = world.transfers.pending("C").get(0);
            assertEquals(CoopAcademyRuinsGroundRaid.NEX_SETTLEMENT,grant.kind());
            assertEquals("deciv.40",grant.item());
            world.transfers.acknowledge("H",grant.id(),"APPLIED");
            world.transfers.acknowledge("B",grant.id(),"APPLIED");
            world.transactions.advance();
            assertEquals("PAY",world.phase());
            world.transfers.acknowledge("C",grant.id(),"APPLIED");
            world.transactions.advance();
            var prize = world.transfers.pending("C").get(0);
            assertEquals(CONTRACT+".give",prize.id());
            assertEquals(30,prize.quantity());
            assertFalse(Boolean.TRUE.equals(world.flags.get(P+"hasEvent")));
            for (String player : List.of("H","A","B")) assertTrue(world.transfers.pending(player).isEmpty());
            world.transactions.advance();
            assertEquals(List.of(prize),world.transfers.pending("C"));
        });
    }

    private static void withWorld(java.util.function.Consumer<World> action) {
        var previousSector=Global.getSector();
        var previousSettings=Global.getSettings();
        var world=new World();
        try {
            Global.setSector(world.sector);
            Global.setSettings(proxy(SettingsAPI.class,(name,args) -> name.equals("getAllCommoditySpecs")
                    ? List.of(commodity(Commodities.SUPPLIES),commodity(Commodities.FUEL)) : null));
            action.accept(world);
        } finally {
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }

    private static CommoditySpecAPI commodity(String id) {
        return proxy(CommoditySpecAPI.class,(name,args) -> name.equals("getId") ? id : null);
    }

    private static final class World {
        final Map<String,Object> save=new HashMap<>(), flags=new HashMap<>();
        final MemoryAPI memory=proxy(MemoryAPI.class,(name,args) -> switch(name) {
            case "get", "getString" -> flags.get(args[0]);
            case "getLong" -> flags.get(args[0]) instanceof Number number ? number.longValue() : 0L;
            case "contains" -> flags.containsKey(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(flags.get(args[0]));
            case "getExpire" -> 15f;
            case "set" -> {flags.put((String)args[0],args[1]); yield null;}
            case "unset" -> {flags.remove(args[0]); yield null;}
            default -> null;
        });
        PlanetAPI site;
        final MarketAPI market=proxy(MarketAPI.class,(name,args) -> switch(name) {
            case "getPrimaryEntity" -> site;
            case "isPlanetConditionMarketOnly" -> true;
            case "hasCondition" -> Conditions.DECIVILIZED.equals(args[0]);
            case "getMemoryWithoutUpdate" -> memory;
            default -> null;
        });
        final SectorAPI sector=proxy(SectorAPI.class,(name,args) -> switch(name) {
            case "getPersistentData" -> save;
            case "getEntityById" -> "site".equals(args[0]) ? site : null;
            default -> null;
        });
        final CareerTransfers transfers=new CareerTransfers(save,"H");
        NexDecivTransactions transactions=new NexDecivTransactions(sector,transfers);

        World() {
            site=proxy(PlanetAPI.class,(name,args) -> switch(name) {
                case "getMarket" -> market;
                case "getId" -> "site";
                case "isAlive" -> true;
                default -> null;
            });
        }
        void offer(String type,int reward,int cost,String revision) {
            flags.put(P+"hasEvent",true);
            flags.put(P+"type",type);
            flags.put(P+"giveItem",Commodities.SUPPLIES);
            flags.put(P+"giveCount",reward);
            flags.put(P+"takeItem",Commodities.FUEL);
            flags.put(P+"takeCount",cost);
            flags.put(NexDecivView.EPOCH,revision);
        }
        void order(String type,String phase,String actor,String revision,int reward,int cost) {
            var row=new LinkedHashMap<String,Object>();
            row.put("site","site");row.put("actor",actor);row.put("phase",phase);row.put("version",revision);
            row.put("type",type);row.put("give",Commodities.SUPPLIES);row.put("amount",reward);
            row.put("take",cost==0 ? "" : Commodities.FUEL);row.put("cost",cost);row.put("difficulty",40);
            CareerBoard.table(save,"decivTransactions").put(CONTRACT,json(row));
            CareerBoard.table(save,"decivReservations").put("site",CONTRACT);
        }
        String phase() {return (String)CoopJson.parseObject(CareerBoard.table(save,"decivTransactions").get(CONTRACT)).get("phase");}
    }
}
