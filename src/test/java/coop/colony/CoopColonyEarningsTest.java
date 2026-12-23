package coop.colony;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MonthlyReport;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import com.fs.starfarer.api.util.MutableValue;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopColonyEarningsTest {
    @Test void fourSeatsConserveTheMonthAndKeepTheIncomeFromEachSideOfTheHandoff() {
        var prior=Global.getSector();
        var settings=Global.getSettings();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            var host=new Wallet(1221,0);
            var common=port("old-shared-colony",null);
            var handed=port("acquired-colony","A");
            var income=host.report.getNode(marketNode(host.report,handed),"industry");
            income.income=90;
            income.upkeep=10;
            CoopColonyEarnings.cut(host.sector,host.report,handed,"A");
            CoopColonyProvenance.record(handed,"B");
            income.income=130;
            marketNode(host.report,common).income=101;
            host.report.computeTotals();
            var plan=CoopColonyEarnings.prepare(host.sector,host.report,"207-4","H",List.of("C","B","A"));
            assertEquals(Map.of("H",26L,"A",105L,"B",65L,"C",25L),plan.shares());
            assertEquals(221L,plan.shares().values().stream().mapToLong(Long::longValue).sum());
            assertEquals(plan,CoopColonyEarnings.prepare(host.sector,host.report,"207-4","H",List.of("C")));
            assertEquals(plan,CoopColonyEarnings.replayPlans(host.sector,10,6).get(0));

            for (String seat:List.of("H","A","B","C")) {
                var player="H".equals(seat)?host:new Wallet(1221,0);
                if (player!=host) {
                    marketNode(player.report,common).income=101;
                    marketNode(player.report,handed).income=120;
                    player.report.computeTotals();
                }
                Global.setSector(player.sector);
                SharedData.getData().setPreviousReport(player.report);
                if ("B".equals(seat)) {
                    assertTrue(CoopColonyEarnings.offer(player.sector,"207-4",seat,65));
                    assertTrue(CoopColonyEarnings.reconcile(player.sector,seat).isEmpty());
                    assertFalse(CoopColonyEarnings.offer(player.sector,"207-4",seat,66));
                    assertEquals(1221f,player.credits.get());
                }
                CoopColonyEarnings.observeLocal(player.sector,player.report,"207-4",seat);
                if ("C".equals(seat)) {
                    assertTrue(CoopColonyEarnings.reconcile(player.sector,seat).isEmpty());
                    assertTrue(CoopColonyEarnings.waitingOnAllocation(player.sector,player.report,seat));
                    assertFalse(CoopColonyEarnings.waitingOnAllocation(player.sector,player.report,"B"));
                }
                assertTrue(CoopColonyEarnings.offer(player.sector,"207-4",seat,plan.shares().get(seat)));
                assertEquals(1,CoopColonyEarnings.reconcile(player.sector,seat).size());
                float expected=1000+plan.shares().get(seat);
                assertEquals(expected,player.credits.get());
                assertFalse(CoopColonyEarnings.waitingOnAllocation(player.sector,player.report,seat));
                assertFalse(CoopColonyEarnings.offer(player.sector,"207-4",seat,999));
                assertTrue(CoopColonyEarnings.reconcile(player.sector,seat).isEmpty());
                assertEquals(expected,player.credits.get());
            }
        } finally { Global.setSector(prior); Global.setSettings(settings); }
    }

    @Test void lossCorrectsNativeDebtAndAnOfflineOwnerKeepsTheOriginalShare() {
        var prior=Global.getSector();
        var settings=Global.getSettings();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            var host=new Wallet(0,70);
            var common=port("common",null);
            var personal=port("raid-damage", "C");
            marketNode(host.report,common).upkeep=100;
            marketNode(host.report,personal).upkeep=40;
            host.report.computeTotals();
            var plan=CoopColonyEarnings.prepare(host.sector,host.report,"207-5","H",List.of("A","B"));
            assertEquals(Map.of("H",-34L,"A",-33L,"B",-33L,"C",-40L),plan.shares());
            assertEquals(-140L,plan.shares().values().stream().mapToLong(Long::longValue).sum());
            Global.setSector(host.sector);
            SharedData.getData().setPreviousReport(host.report);
            CoopColonyEarnings.observeLocal(host.sector,host.report,"207-5","H");
            CoopColonyEarnings.offer(host.sector,"207-5","H",plan.shares().get("H"));
            assertEquals(List.of(new CoopColonyEarnings.Receipt(-34L,106L)),CoopColonyEarnings.reconcile(host.sector,"H"));
            assertEquals(36f,host.credits.get());
            assertEquals(0,host.report.getDebt());
        } finally { Global.setSector(prior); Global.setSettings(settings); }
    }

    private static MonthlyReport.FDNode marketNode(MonthlyReport report,MarketAPI port) {
        var node=report.getNode(MonthlyReport.OUTPOSTS,port.getId());
        node.custom=port;
        return node;
    }

    private static MarketAPI port(String id,String owner) {
        var flags=new LinkedHashMap<String,Object>();
        var market=proxy(MarketAPI.class,(key,args)->switch(key) {
            case "getId" -> id;
            case "getMemoryWithoutUpdate" -> proxy(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(method,params)->switch(method) {
                case "getString" -> flags.get(params[0]);
                case "set" -> flags.put((String)params[0],params[1]);
                default -> null;
            });
            default -> null;
        });
        CoopColonyProvenance.record(market,owner);
        return market;
    }

    private static final class Wallet {
        final MonthlyReport report=new MonthlyReport();
        final MutableValue credits;
        final SectorAPI sector;
        Wallet(float net,int debt) {
            credits=new MutableValue(net);
            report.setDebt(debt);
            report.setTimestamp(20704L);
            var cargo=proxy(CargoAPI.class,(key,args)->"getCredits".equals(key)?credits:null);
            var fleet=proxy(CampaignFleetAPI.class,(key,args)->"getCargo".equals(key)?cargo:null);
            var clock=proxy(CampaignClockAPI.class,(key,args)->switch(key) {
                case "getCycle" -> 207;
                case "getMonth" -> 4;
                default -> null;
            });
            Map<String,Object> save=new LinkedHashMap<>();
            sector=proxy(SectorAPI.class,(key,args)->switch(key) {
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> fleet;
                case "getClock" -> proxy(CampaignClockAPI.class,(method,params)->switch(method) {
                    case "getTimestamp" -> report.getTimestamp();
                    case "getElapsedDaysSince" -> (float)(report.getTimestamp()-(long)params[0]);
                    case "createClock" -> clock;
                    default -> null;
                });
                default -> null;
            });
        }
    }

    @Test void nativeAprilReportsShareOnePlanAcrossClocksDespiteDifferentLocalIncome() {
        var old=Global.getSector();
        var settings=Global.getSettings();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            var h=new Wallet(294583,0);
            var b=new Wallet(257174,0);
            for (var t:List.of(h,b)) {
                Global.setSector(t.sector);
                SharedData.getData().setPreviousReport(t.report);
                t.report.setTimestamp(t==h?-55658736000000L:-55658441700000L);
                marketNode(t.report,port("same-market",null)).income=t==h?44583:7174;
                t.report.computeTotals();
            }
            String p=CoopColonyEarnings.period(h.sector,h.report);
            assertEquals("207-4",p); // Wallet's clock fixture returns this cycle and month.
            assertEquals(p,CoopColonyEarnings.period(b.sector,b.report));
            var plan=CoopColonyEarnings.prepare(h.sector,h.report,p,"H",List.of("B"));
            assertEquals(Map.of("H",22292L,"B",22291L),plan.shares());
            for (String id:List.of("H","B")) {
                var t=id.equals("H")?h:b;
                Global.setSector(t.sector);
                CoopColonyEarnings.observeLocal(t.sector,t.report,p,id);
                assertTrue(CoopColonyEarnings.waitingOnAllocation(t.sector,t.report,id));
                assertTrue(CoopColonyEarnings.offer(t.sector,p,id,plan.shares().get(id)));
                assertFalse(CoopColonyEarnings.offer(t.sector,p,id,12));
                assertEquals(1,CoopColonyEarnings.reconcile(t.sector,id).size());
                assertFalse(CoopColonyEarnings.offer(t.sector,p,id,999999));
                CoopColonyEarnings.observeLocal(t.sector,t.report,p,id);
                assertTrue(CoopColonyEarnings.reconcile(t.sector,id).isEmpty());
                assertFalse(CoopColonyEarnings.waitingOnAllocation(t.sector,t.report,id));
            }
            assertEquals(544583f,h.credits.get()+b.credits.get());
            assertEquals(272291f,b.credits.get());
        } finally {Global.setSector(old);Global.setSettings(settings);}
    }

    @Test void missingAndImpossibleMonthStampsDoNotCreateAPlan() {
        var t=new Wallet(1,0);
        for (long stamp:new long[]{0,-1,Long.MIN_VALUE,Long.MAX_VALUE}) {
            t.report.setTimestamp(stamp);
            assertEquals("",CoopColonyEarnings.period(t.sector,t.report));
        }
        assertEquals("",CoopColonyEarnings.period(t.sector,null));
    }
}
