package coop.colony;

import coop.time.CoopCampaignStamp;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MonthlyReport;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/** Authoritative allocation of the colony part of an already settled campaign month. */
public final class CoopColonyEarnings {
    private static final String CUTS="coop.colony.earningsHandoffs.v1";
    private static final String PLANS="coop.colony.earningsPlans.v1";
    private static final String LOCAL="coop.colony.earningsLocal.v1.";
    private static final String GRANTS="coop.colony.earningsGrants.v1.";
    private static final String APPLIED="coop.colony.earningsApplied.v1.";
    private static final String COMMON="";

    private CoopColonyEarnings() {}

    public record Plan(String period,float net,int markets,Map<String,Long> shares) {
        private String wire() {
            return CoopNexCommandLedger.json(Map.of("period",period,"net",Float.toHexString(net),"markets",markets,"shares",shares));
        }

        private static Plan read(String raw) {
            var row=CoopJson.parseObject(raw);
            var shares=new LinkedHashMap<String,Long>();
            CoopNexCommandLedger.map(row.get("shares")).forEach((id,value)->shares.put(id,((Number)value).longValue()));
            return new Plan((String)row.get("period"),Float.parseFloat((String)row.get("net")),((Number)row.get("markets")).intValue(),Map.copyOf(shares));
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String,String> journal(SectorAPI sector,String key) {
        return (Map<String,String>)sector.getPersistentData().computeIfAbsent(key,ignored->new LinkedHashMap<String,String>());
    }

    @SuppressWarnings("unchecked")
    private static Map<String,List<Object>> history(SectorAPI sector) {
        return (Map<String,List<Object>>)sector.getPersistentData().computeIfAbsent(CUTS,ignored->new LinkedHashMap<String,List<Object>>());
    }

    public static String period(SectorAPI sector,MonthlyReport report) {
        if (sector==null || report==null || sector.getClock()==null) return "";
        long stamp=report.getTimestamp();
        if (!CoopCampaignStamp.valid(stamp)) return "";
        var calendar=sector.getClock();
        // A legacy positive report may have a calendar converter but no current tick.
        // Real dated reports must have reached their settlement time.
        if (stamp<0 || calendar.getTimestamp()!=0) {
            if (!CoopCampaignStamp.seen(calendar,stamp)) return "";
        }
        var clock=calendar.createClock(stamp);
        if (clock==null || clock.getCycle()<=0 || clock.getMonth()<1 || clock.getMonth()>12) return "";
        String key=clock.getCycle()+"-"+clock.getMonth();
        return validPeriod(key)?key:"";
    }

    public static boolean validPeriod(String period) {
        return period!=null && period.matches("[1-9][0-9]{0,8}-(?:[1-9]|1[0-2])");
    }

    private static Map<String,MonthlyReport.FDNode> markets(MonthlyReport report) {
        if (report==null || report.getRoot()==null) return Map.of();
        var colonies=report.getRoot().getChildren().get(MonthlyReport.OUTPOSTS);
        return colonies==null?Map.of():colonies.getChildren();
    }

    private static double unsettledNet(MonthlyReport.FDNode node) {
        double result=node.income-node.upkeep;
        for (var child:node.getChildren().values()) result+=unsettledNet(child);
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Double> previousOwners(List<Object> row,MonthlyReport report,MarketAPI market) {
        return row!=null && row.get(0)==report && row.get(1)==market ? (Map<String,Double>)row.get(2) : Map.of();
    }

    public static void beforeHandoff(SectorAPI sector,MarketAPI market,String owner) {
        if (Global.getSector()!=sector) return;
        var data=SharedData.getData();
        if (data!=null) cut(sector,data.getCurrentReport(),market,owner);
    }

    static void cut(SectorAPI sector,MonthlyReport report,MarketAPI market,String owner) {
        var node=markets(report).get(market.getId());
        if (node==null || node.custom!=market) return;
        var history=history(sector);
        var allocated=new LinkedHashMap<>(previousOwners(history.get(market.getId()),report,market));
        double balance=unsettledNet(node)-allocated.values().stream().mapToDouble(Double::doubleValue).sum();
        if (!Double.isFinite(balance)) return;
        allocated.merge(Objects.toString(owner,COMMON),balance,Double::sum);
        history.put(market.getId(),new ArrayList<>(List.of(report,market,allocated)));
    }

    public static Plan prepare(SectorAPI sector,MonthlyReport report,String period,String host,Collection<String> participants) {
        var plans=journal(sector,PLANS);
        if (plans.containsKey(period)) return Plan.read(plans.get(period));
        var seats=new TreeSet<>(participants);
        seats.remove(host);
        var recipients=new ArrayList<String>();
        recipients.add(host);
        recipients.addAll(seats);
        var accounts=new TreeMap<String,Double>();
        var handoffs=history(sector);
        int count=0;
        for (var node:markets(report).values()) {
            if (!(node.custom instanceof MarketAPI market)) continue;
            double net=(double)node.totalIncome-node.totalUpkeep;
            if (!Double.isFinite(net)) continue;
            var previous=previousOwners(handoffs.get(market.getId()),report,market);
            previous.forEach((actor,amount)->accounts.merge(actor,amount,Double::sum));
            double balance=net-previous.values().stream().mapToDouble(Double::doubleValue).sum();
            accounts.merge(Objects.toString(CoopColonyProvenance.owner(market),COMMON),balance,Double::sum);
            count++;
        }
        var shares=new LinkedHashMap<String,Long>();
        double total=0;
        double shared=accounts.getOrDefault(COMMON,0d);
        for (var account:accounts.entrySet()) if (!account.getKey().isEmpty()) {
            double next=total+account.getValue();
            shares.put(account.getKey(),Math.round(next)-Math.round(total));
            total=next;
        }
        long common=Math.round(total+shared)-Math.round(total);
        long remainder=common%recipients.size();
        for (int i=0;i<recipients.size();i++) {
            long share=common/recipients.size()+(i<Math.abs(remainder)?Long.signum(remainder):0);
            shares.merge(recipients.get(i),share,Long::sum);
        }
        var plan=new Plan(period,(float)(total+shared),count,Map.copyOf(shares));
        plans.put(period,plan.wire());
        handoffs.entrySet().removeIf(row->row.getValue().get(0)==report);
        return plan;
    }

    public static List<Plan> replayPlans(SectorAPI sector,int offset,int limit) {
        var rows=new ArrayList<>(journal(sector,PLANS).values());
        if (rows.isEmpty()) return List.of();
        int start=Math.floorMod(offset,rows.size());
        var plans=new ArrayList<Plan>();
        for (int i=0;i<Math.min(limit,rows.size());i++) plans.add(Plan.read(rows.get((start+i)%rows.size())));
        return plans;
    }

    public static void observeLocal(SectorAPI sector,MonthlyReport report,String period,String actor) {
        if (journal(sector,APPLIED+actor).containsKey(period)) return;
        var root=report.getRoot();
        double personal=(double)root.totalIncome-root.totalUpkeep;
        for (var node:markets(report).values()) if (node.custom instanceof MarketAPI)
            personal-=(double)node.totalIncome-node.totalUpkeep;
        if (!Double.isFinite(personal)) return;
        long nativeAmount=(long)(int)(root.totalIncome-root.totalUpkeep)-(int)personal;
        journal(sector,LOCAL+actor).putIfAbsent(period,Long.toString(nativeAmount));
    }

    public static boolean waitingOnAllocation(SectorAPI sector,MonthlyReport report,String actor) {
        String period=period(sector,report);
        return !period.isEmpty() && sector.getPersistentData().get(LOCAL+actor) instanceof Map<?,?> local
                && local.containsKey(period);
    }

    public static boolean offer(SectorAPI sector,String period,String actor,long share) {
        if (!validPeriod(period) || share<Integer.MIN_VALUE || share>Integer.MAX_VALUE) return false;
        if (journal(sector,APPLIED+actor).containsKey(period)) return false;
        String offering=Long.toString(share);
        var prior=journal(sector,GRANTS+actor).putIfAbsent(period,offering);
        return prior==null || prior.equals(offering);
    }

    public record Receipt(long share,long corrected) {}

    public static List<Receipt> reconcile(SectorAPI sector,String actor) {
        var local=journal(sector,LOCAL+actor);
        var granted=journal(sector,GRANTS+actor);
        var applied=journal(sector,APPLIED+actor);
        var report=CoopColonyIncome.settledReport();
        var fleet=sector.getPlayerFleet();
        var wallet=fleet==null || fleet.getCargo()==null?null:fleet.getCargo().getCredits();
        if (report==null || wallet==null || !Float.isFinite(wallet.get()) || report.getDebt()<0) return List.of();
        var receipts=new ArrayList<Receipt>();
        // Only replace the colony component already paid by this local engine. The native deficit remains debt.
        for (var entry:local.entrySet()) {
            String period=entry.getKey();
            if (applied.containsKey(period) || !granted.containsKey(period)) continue;
            long share=Long.parseLong(granted.get(period));
            long correction=share-Long.parseLong(entry.getValue());
            double net=(double)wallet.get()-report.getDebt()+correction;
            if (!Double.isFinite(net) || net< -Integer.MAX_VALUE || net>Float.MAX_VALUE) continue;
            wallet.set((float)Math.max(0d,net));
            report.setDebt((int)Math.max(0d,-net));
            applied.put(period,Long.toString(share));
            receipts.add(new Receipt(share,correction));
        }
        local.keySet().removeAll(applied.keySet());
        granted.keySet().removeAll(applied.keySet());
        return receipts;
    }
}
