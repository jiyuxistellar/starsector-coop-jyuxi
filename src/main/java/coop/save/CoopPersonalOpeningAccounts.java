package coop.save;

import coop.time.CoopCampaignStamp;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.listeners.EconomyTickListener;
import com.fs.starfarer.api.impl.campaign.CoreScript;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import com.fs.starfarer.api.impl.campaign.tutorial.GalatianAcademyStipend;
import com.fs.starfarer.api.impl.campaign.tutorial.SpacerObligation;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.*;
import java.util.function.Supplier;

/** Restore the same character's native monthly entitlements without generating a catch-up payment. */
final class CoopPersonalOpeningAccounts {
    private static final String STIPEND_FLAG="$playerReceivingGAStipend";
    private static final String MONTHLY_DEBT = "previousMonthlyDebt";
    private record Account(String key,Class<? extends EconomyTickListener> type,VarHandle start,Supplier<EconomyTickListener> open) {}
    private static final List<Account> ACCOUNTS=List.of(
            account("stipend",GalatianAcademyStipend.class,GalatianAcademyStipend::new),
            account("debt",SpacerObligation.class,SpacerObligation::new));
    private static final class NexDebt {
        static final Account ACCOUNT=new Account("nexDebt",exerelin.campaign.customstart.Nex_SpacerObligation.class,
                ACCOUNTS.get(1).start(),exerelin.campaign.customstart.Nex_SpacerObligation::new);
        static final Account BACKGROUND=new Account("nexHeavyDebt",exerelin.campaign.backgrounds.scripts.HeavyDebtObligation.class,
                ACCOUNTS.get(1).start(),exerelin.campaign.backgrounds.scripts.HeavyDebtObligation::new);
    }
    private static List<Account> available() {
        var manager=Global.getSettings().getModManager();
        if (manager==null || !manager.isModEnabled("nexerelin")) return ACCOUNTS;
        return CoopGuestCareerKnowledge.hasNexCareerD() ? List.of(ACCOUNTS.get(0),ACCOUNTS.get(1),NexDebt.ACCOUNT,NexDebt.BACKGROUND)
                : List.of(ACCOUNTS.get(0),ACCOUNTS.get(1),NexDebt.ACCOUNT);
    }
    private static boolean debt(Account a) {return SpacerObligation.class.isAssignableFrom(a.type());}
    private CoopPersonalOpeningAccounts() {}
    private static Account account(String name,Class<? extends EconomyTickListener> type,Supplier<EconomyTickListener> open) {
        try {
            return new Account(name,type,MethodHandles.privateLookupIn(type,MethodHandles.lookup()).findVarHandle(type,"startTime",long.class),open);
        } catch(ReflectiveOperationException | RuntimeException e) {
            return new Account(name,type,null,open);
        }
    }
    private static List<? extends EconomyTickListener> entries(SectorAPI sector,Account account) {
        return sector.getListenerManager().getListeners(account.type()).stream().filter(v->v.getClass()==account.type()).toList();
    }
    static Map<String,Object> capture(SectorAPI sector) {
        if(sector.getListenerManager()==null || sector.getClock()==null || sector.getMemoryWithoutUpdate()==null)return Map.of();
        Map<String,Object> data=new LinkedHashMap<>();
        for(var account:available()) {
            if(account.start()==null)return Map.of();
            var all=entries(sector,account);
            if(all.size()>1)return Map.of();
            data.put(account.key(),all.isEmpty()?List.of():List.of((long)account.start().get(all.get(0))));
        }
        if (List.of("debt","nexDebt","nexHeavyDebt").stream()
                .filter(key -> data.get(key) instanceof List<?> rows && !rows.isEmpty()).count() > 1) return Map.of();
        var memory=sector.getMemoryWithoutUpdate();
        data.put("stipendFlag",memory.contains(STIPEND_FLAG)?Boolean.toString(memory.getBoolean(STIPEND_FLAG)):"absent");
        var shared = sector.getPersistentData().get(CoreScript.SHARED_DATA_KEY);
        if (shared instanceof SharedData nativeReports
                && CoopCampaignStamp.seen(sector.getClock(), nativeReports.getPreviousReport().getTimestamp())) {
            var previous = nativeReports.getPreviousReport();
            data.put(MONTHLY_DEBT, List.of(previous.getTimestamp(), previous.getDebt()));
        } else {
            data.put(MONTHLY_DEBT, List.of());
        }
        return data;
    }
    static void apply(SectorAPI sector,Map<?,?> data,boolean undo) {
        if(data.isEmpty())return;
        if(Global.getSector()!=sector || sector.getClock()==null || sector.getListenerManager()==null)
            throw new IllegalStateException("个人收支所属战役已变化");
        Object flag=data.get("stipendFlag");
        if(!Set.of("absent","true","false").contains(flag))throw new IllegalArgumentException("学院津贴标记无效");
        var previous = monthlyDebt(sector, data, undo);
        for(var account:available()) {
            if(account.key().startsWith("nex") && !data.containsKey(account.key()))continue;
            if(!(data.get(account.key()) instanceof List<?> starts) || starts.size()>1 || account.start()==null)
                throw new IllegalArgumentException("个人开局收支记录无效");
            var local=entries(sector,account);
            if(local.size()>1)throw new IllegalStateException("本地有重复的原生月报监听器");
            if(starts.isEmpty()) {
                if(undo && !local.isEmpty())sector.getListenerManager().removeListener(local.get(0));
                continue;
            }
            if(!(starts.get(0) instanceof Long || starts.get(0) instanceof Integer))throw new IllegalArgumentException("原生起算日无效");
            long start=((Number)starts.get(0)).longValue();
            if (!undo && "nexHeavyDebt".equals(account.key()) && NexOpeningBackground.alreadySettled(sector)) continue;
            if(!undo && (!local.isEmpty() || debt(account) && available().stream()
                    .anyMatch(other->other!=account && debt(other) && !entries(sector,other).isEmpty())))continue;
            if(!undo) {
                float days=sector.getClock().getElapsedDaysSince(start);
                if(!Float.isFinite(days) || days<0)continue;
                if(account.type()==GalatianAcademyStipend.class && (days>GalatianAcademyStipend.DURATION
                        || sector.getEconomy()==null || sector.getEconomy().getMarket("ancyra_market")==null))continue;
            }
            var nativeAccount=local.isEmpty()?account.open().get():local.get(0);
            account.start().set(nativeAccount,start);
            if((long)account.start().get(nativeAccount)!=start || !sector.getListenerManager().hasListener(nativeAccount))
                throw new IllegalStateException("原生月报监听器未恢复");
        }
        if(undo) {
            var memory=sector.getMemoryWithoutUpdate();
            if("absent".equals(flag))memory.unset(STIPEND_FLAG);
            else memory.set(STIPEND_FLAG,"true".equals(flag));
        }
        if (previous != null) previous.restore(undo);
    }

    private static MonthlyDebt monthlyDebt(SectorAPI sector, Map<?,?> data, boolean undo) {
        if (!data.containsKey(MONTHLY_DEBT)) return null;
        if (!(data.get(MONTHLY_DEBT) instanceof List<?> row))
            throw new IllegalArgumentException("上期月报欠款无效");
        if (row.isEmpty() && !undo) return null;
        long date = 0;
        int debt = 0;
        if (!row.isEmpty()) {
            if (row.size() != 2 || !(row.get(0) instanceof Integer || row.get(0) instanceof Long)
                    || !(row.get(1) instanceof Integer || row.get(1) instanceof Long))
                throw new IllegalArgumentException("上期月报欠款无效");
            date = ((Number) row.get(0)).longValue();
            long due = ((Number) row.get(1)).longValue();
            if (!CoopCampaignStamp.seen(sector.getClock(), date) || due < 0 || due > Integer.MAX_VALUE)
                throw new IllegalArgumentException("上期月报欠款无效");
            debt = (int) due;
        }
        return new MonthlyDebt(date, debt);
    }

    private record MonthlyDebt(long date, int debt) {
        void restore(boolean undo) {
            var report = SharedData.getData().getPreviousReport();
            // Empty has no chronological order. Equal or newer native balances win on replay.
            if (undo || report.getTimestamp() == 0L || report.getTimestamp() < date) {
                report.setTimestamp(date);
                report.setDebt(debt);
            }
        }
    }
}
