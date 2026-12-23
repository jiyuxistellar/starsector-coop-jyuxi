package coop.campaign;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.*;
import java.lang.invoke.*;
import java.util.*;

/** Undo only the actual losing borrower's new, unmodified loan. Native default and repayment have other consequences. */
final class CoopRejectedBarLoan {
    private static final String KEY="coop.bar.rejectedLoan.v1";
    private static VarHandle field(String name,Class<?> type) {
        try{return MethodHandles.privateLookupIn(TriTachLoanIntel.class,MethodHandles.lookup()).findVarHandle(TriTachLoanIntel.class,name,type);}
        catch(ReflectiveOperationException | RuntimeException ex){return null;}
    }
    private static final VarHandle MARKET=field("market",MarketAPI.class), EXTENDED=field("wasExtended",boolean.class),
            REPAID=field("loanRepaid",boolean.class),DAYS=field("daysRemaining",float.class);
    private CoopRejectedBarLoan() {}
    @SuppressWarnings("unchecked")
    private static Map<String,Object> row(SectorAPI s,String actor,boolean create) {
        String key=KEY+"."+actor;
        return (Map<String,Object>)(create?s.getPersistentData().computeIfAbsent(key,k->new LinkedHashMap<>()):s.getPersistentData().get(key));
    }
    static boolean undo(SectorAPI s,String actor,TriTachLoanBarEvent event) {
        if(s==null || actor==null || actor.isBlank() || s.getIntelManager()==null || s.getPlayerFleet()==null
                || MARKET==null || DAYS==null || REPAID==null || EXTENDED==null || event.getPerson()==null)return false;
        boolean major=event.getClass()==TriTachMajorLoanBarEvent.class;
        if(!major && event.getClass()!=TriTachLoanBarEvent.class)return false;
        var borrower=event.getPerson().getMemoryWithoutUpdate();
        if(!(borrower.get("$ttli_eventRef") instanceof TriTachLoanIntel loan) || loan.getEvent()!=event
                || loan.getClass()!=TriTachLoanIntel.class || major!=loan.isMajorLoan()
                || (boolean)EXTENDED.get(loan) || (boolean)REPAID.get(loan) || (float)DAYS.get(loan)<=0
                || loan.isEnding() || loan.isEnded() || !s.getIntelManager().hasIntel(loan))return false;
        var market=(MarketAPI)MARKET.get(loan);
        if(market==null || market.getCommDirectory()==null || market.getCommDirectory().getEntryForPerson(event.getPerson())==null
                || !market.getPeopleCopy().contains(event.getPerson()))return false;
        int principal=event.getLoanAmount();
        if (!freshTerms(principal, event.getRepaymentAmount())) return false;
        var wallet=s.getPlayerFleet().getCargo().getCredits();float before=wallet.get(),after=before-principal;
        if(!Float.isFinite(after) || after<0 || (double)before-after!=principal)return false;
        var tx=row(s,actor,true);if(!tx.isEmpty())return false;
        tx.put("loan",loan);tx.put("before",Float.toString(before));tx.put("after",Float.toString(after));tx.put("phase","DEBIT");
        return recover(s,actor);
    }

    static boolean freshTerms(int principal, int outstanding) {
        if (principal <= 0 || principal > 2_000_000) return false;
        int initial = (int)(principal * 1.5f);
        return outstanding == initial || outstanding == initial - (int)((initial - principal) * 0.5f);
    }
    static boolean recover(SectorAPI s,String actor) {
        if(s==null || s.getPersistentData()==null || s.getPlayerFleet()==null || s.getIntelManager()==null)return false;
        var tx=row(s,actor,false);
        if(tx==null || !(tx.get("loan") instanceof TriTachLoanIntel loan))return false;
        var wallet=s.getPlayerFleet().getCargo().getCredits();
        if("DEBIT".equals(tx.get("phase"))) {
            float before=Float.parseFloat((String)tx.get("before")),after=Float.parseFloat((String)tx.get("after"));
            if(Float.compare(wallet.get(),before)==0) {
                if(loan.isEnding() || loan.isEnded() || !s.getIntelManager().hasIntel(loan))return false;
                wallet.subtract(loan.getEvent().getLoanAmount());
            }
            if(Float.compare(wallet.get(),after)!=0)return false;
            tx.put("phase","REMOVE");
        }
        if(!"REMOVE".equals(tx.get("phase")))return false;
        if(!loan.isEnded())loan.endImmediately();
        if(s.getIntelManager().hasIntel(loan))s.getIntelManager().removeIntel(loan);
        var mem=loan.getPerson().getMemoryWithoutUpdate();
        if(!loan.isEnded() || s.getIntelManager().hasIntel(loan) || mem.get("$ttli_eventRef")==loan)return false;
        if(loan.isMajorLoan() && !mem.contains("$ttli_eventRef"))mem.unset("$ttli_isMajorLoan");
        tx.clear();return true;
    }
}
