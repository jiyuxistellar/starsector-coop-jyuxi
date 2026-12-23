package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.econ.RecentUnrest;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_IsBaseOfficial;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_StabilizePackage;
import coop.campaign.CoopPersonalReputation;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import exerelin.campaign.DiplomacyManager;
import exerelin.campaign.PlayerFactionStore;
import exerelin.utilities.NexUtilsReputation;
import exerelin.utilities.StringHelper;
import java.util.*;
import java.util.function.BiPredicate;
import static coop.compat.CoopNexCommandLedger.json;

/** One market receives a package once. Every commodity, credit and reputation receipt belongs to the visitor. */
final class NexStabilityPackages {
    static final String PREFIX=NexMissionWork.PREFIX+"stability.", REP="NEX_STABILITY_REP";
    static final String CHOICE="nex_stabilizePackage_proceed";
    private static final String MARK="$coopNexReliefTransaction",COOLDOWN=Nex_StabilizePackage.MEMORY_KEY_RECENT;
    private static final class NativeAccess extends Nex_StabilizePackage {
        static boolean available(MarketAPI m) {return isAllowed(m);}
    }
    private record Desk(String market,String person) {}
    private final SectorAPI sector;
    private final BiPredicate<String,String> dock;
    private final CareerTransfers transfers;
    private final Map<String,Desk> visitors=new HashMap<>();
    private final Map<String,String> orders,locks;
    NexStabilityPackages(SectorAPI sector,BiPredicate<String,String> dock,CareerTransfers transfers) {
        this.sector=sector;this.dock=dock;this.transfers=transfers;
        orders=CareerBoard.table(sector.getPersistentData(),"stabilityPackages");
        locks=CareerBoard.table(sector.getPersistentData(),"stabilityPackageLocks");
    }
    private static boolean official(PersonAPI p,MarketAPI m) {
        return p!=null && m!=null && m.getFaction()!=null && !Factions.PLAYER.equals(m.getFactionId())
                && p.getId()!=null && !p.getId().isBlank() && p.getFaction()==m.getFaction() && p.getMarket()==m
                && Nex_IsBaseOfficial.isOfficial(p.getPostId(),"any")
                && m.getCommDirectory()!=null && m.getCommDirectory().getEntryForPerson(p)!=null;
    }
    static boolean stock(String option,SectorEntityToken site) {
        return CHOICE.equals(option) && site!=null && official(site.getActivePerson(),site.getMarket());
    }
    static void write(SectorAPI sector,Map<String,Object> msg) {
        var dialog=sector.getCampaignUI().getCurrentInteractionDialog();
        if(dialog==null || dialog.getOptionPanel()==null)return;
        var site=dialog.getInteractionTarget();
        if(site==null || site.getMarket()==null)return;
        if(stock(CHOICE,site) && (dialog.getOptionPanel().hasOption(CHOICE) || dialog.getOptionPanel().hasOption("nex_stabilizePackage_main")))
            msg.put("stabilityOfficial",site.getActivePerson().getId());
        if(msg.get("dockMarket") instanceof String m && m.equals(site.getMarket().getId()))
            msg.put("stabilityState",localState(site.getMarket()));
    }
    void visit(String actor,Map<String,Object> msg) {
        visitors.remove(actor);
        if(msg.get("dockMarket") instanceof String market && market.length()<=200 && !market.isBlank()
                && msg.get("stabilityOfficial") instanceof String person && person.length()<=200 && !person.isBlank())
            visitors.put(actor,new Desk(market,person));
    }
    private PersonAPI person(Desk desk) {
        var market=sector.getEconomy().getMarket(desk.market());
        if(market==null || !market.isInEconomy())return null;
        for(var p:market.getPeopleCopy())if(desk.person().equals(p.getId()) && official(p,market))return p;
        return null;
    }
    private Map<String,Object> terms(String actor) {
        var d=visitors.get(actor);if(d==null)return Map.of();
        var p=person(d);var m=p==null?null:p.getMarket();var fleet=CoopGuestMirrorHandle.current(actor);
        if(p==null || fleet==null || !fleet.isAlive() || fleet.getBattle()!=null
                || !NexMissionSite.correctPort(actor,fleet,p,m,sector,dock))return Map.of();
        return quote(d, m);
    }
    private Map<String,Object> quote(Desk d,MarketAPI m) {
        if (m.getMemoryWithoutUpdate().getBoolean(COOLDOWN) || !NativeAccess.available(m)) return Map.of();
        var prices=new TreeMap<String,Integer>();
        int cash=Nex_StabilizePackage.getNeededCredits(m);if(cash<=0)return Map.of();
        prices.put("@credits",cash);
        for(String item:Nex_StabilizePackage.getCommodityTypes(m)) {
            int cost=Nex_StabilizePackage.getNeededCommodityAmount(m,item);
            if(cost<=0 || prices.putIfAbsent(item,cost)!=null)return Map.of();
        }
        return Map.of("market",d.market(),"person",d.person(),"faction",m.getFactionId(),"costs",prices,
                "effect",Nex_StabilizePackage.getStabilizePackageEffect(m),"unrest",RecentUnrest.getPenalty(m),
                "rep",Float.toString(Nex_StabilizePackage.getReputation(m)),"size",m.getSize(),"method",Nex_StabilizePackage.getStabilizeMethod(m));
    }
    private boolean originalQuote(Map<String,Object> row) {
        var desk = new Desk((String)row.get("market"),(String)row.get("person"));
        var official = person(desk);
        return official != null && row.get("quote").equals(digest(quote(desk,official.getMarket())));
    }
    boolean reserved(Object site) {
        return site instanceof SectorEntityToken t && t.getMarket()!=null && locks.containsKey(t.getMarket().getId());
    }
    private static String digest(Map<String,Object> terms) {return CareerBoard.hash(json(new TreeMap<>(terms)));}
    List<CareerBoard.Card> cards(String actor) {
        var t=terms(actor);if(t.isEmpty())return List.of();String market=(String)t.get("market");
        if(locks.containsKey(market))return List.of();
        var need=new ArrayList<String>();costs(t).forEach((key,q)->need.add(("@credits".equals(key)?"星币":Global.getSettings().getCommoditySpec(key).getName())+" × "+q));
        return List.of(CareerBoard.Card.of(PREFIX+market,10,"repression".equals(t.get("method"))?"提供维稳物资":"提供救济物资",
                sector.getEconomy().getMarket(market).getName()+" · "+String.join("、",need),actor,market,"由本人支付",digest(t),
                List.of(new CareerBoard.Choice("deliver","确认向这位官员交付"))));
    }
    static Map<String,Integer> costs(Map<String,Object> row) {
        var out=new TreeMap<String,Integer>();((Map<?,?>)row.get("costs")).forEach((k,q)->out.put((String)k,((Number)q).intValue()));return out;
    }
    String execute(String actor,CareerBoard.Card card,String choice) {
        if(!"deliver".equals(choice) || !cards(actor).contains(card))return "港口、官员或报价已变化";
        var t=new LinkedHashMap<>(terms(actor));if(t.isEmpty())return "现场已变化";
        var market=(String)t.get("market");String id=UUID.randomUUID().toString();
        if(locks.putIfAbsent(market,id)!=null)return "该市场已有人交付";
        String quote=digest(t);t.put("actor",actor);t.put("quote",quote);t.put("phase","PAY");orders.put(id,json(t));return "正在核对本人货舱与星币";
    }
    void advance() {
        for(String id:List.copyOf(locks.values()))if(orders.containsKey(id))advance(id,CoopJson.parseObject(orders.get(id)));
    }
    private void state(String id,Map<String,Object> r,String phase) {r.put("phase",phase);orders.put(id,json(r));}
    private void finish(String id,Map<String,Object> r,String phase) {state(id,r,phase);locks.remove((String)r.get("market"),id);}
    private void advance(String id,Map<String,Object> r) {
        String actor=(String)r.get("actor"),key=(String)r.get("market"),phase=(String)r.get("phase");
        var market=sector.getEconomy().getMarket(key);
        if("PAY".equals(phase) && !originalQuote(r)) {state(id,r,"REFUND");phase="REFUND";}
        if("PAY".equals(phase) || "REFUND".equals(phase)) {
            boolean refund="REFUND".equals(phase),ready=true;
            for(var e:costs(r).entrySet()) {
                String token=e.getKey(),kind="@credits".equals(token)?"CREDITS":"COMMODITY",item="@credits".equals(token)?"":token;
                String debit=id+".pay."+token;
                if(!refund)transfers.queue(new CareerTransfers.Effect(debit,actor,kind,item,"",-e.getValue()));
                if(!transfers.isQueued(debit))continue;
                var reply=transfers.status(debit);
                if(!refund && "REFUSED".equals(reply)){state(id,r,"REFUND");return;}
                if(refund && "APPLIED".equals(reply)) {
                    String back=id+".refund."+token;
                    transfers.queue(new CareerTransfers.Effect(back,actor,kind,item,"",e.getValue()));
                    ready&="APPLIED".equals(transfers.status(back));
                } else ready&="APPLIED".equals(reply) || refund && "REFUSED".equals(reply);
            }
            if(!ready)return;
            if(refund){finish(id,r,"REFUNDED");return;}
            state(id,r,"COMMIT");phase="COMMIT";
        }
        if(!"COMMIT".equals(phase) || market==null)return;
        var mem=market.getMemoryWithoutUpdate();
        int before=((Number)r.get("unrest")).intValue(),effect=((Number)r.get("effect")).intValue();
        if(!id.equals(mem.getString(MARK))) {
            if(!originalQuote(r)){state(id,r,"REFUND");return;}
            mem.set(MARK,id);
        }
        int unrest=RecentUnrest.getPenalty(market);
        if(unrest==before) {
            var condition=RecentUnrest.get(market,false);if(condition==null)return;
            condition.add(-effect,StringHelper.getString("exerelin_markets","stabilizeRecentUnrestEntry"));
        } else if(Math.max(0,unrest)!=Math.max(0,before-effect))return;
        mem.set(COOLDOWN,true,Nex_StabilizePackage.STABILIZE_INTERVAL);
        for(String target:List.of("faction","person")) {
            String payload=json(Map.of("market",key,"person",r.get("person"),"faction",r.get("faction"),"rep",r.get("rep"),"size",r.get("size")));
            transfers.queue(new CareerTransfers.Effect(id+".stability."+target,actor,REP,target,payload,1));
        }
        finish(id,r,"DONE");
    }
    private static Map<String,Object> localState(MarketAPI m) {
        var mem=m.getMemoryWithoutUpdate();
        int days=mem.getBoolean(COOLDOWN)?Math.max(1,(int)Math.ceil(mem.getExpire(COOLDOWN))):0;
        return Map.of("market",m.getId(),"faction",m.getFactionId(),"unrest",Math.max(0,RecentUnrest.getPenalty(m)),"cooldown",days);
    }
    Map<String,Object> snapshot(String actor,Map<String,Object> msg) {
        if(!(msg.get("dockMarket") instanceof String id) || !dock.test(actor,id) || !(msg.get("stabilityState") instanceof Map<?,?> old))return Map.of();
        var m=sector.getEconomy().getMarket(id);if(m==null || !m.isInEconomy() || !(m.getMemoryWithoutUpdate().contains(MARK) || m.getMemoryWithoutUpdate().getBoolean(COOLDOWN)))return Map.of();
        var current=localState(m);
        if(id.equals(old.get("market")) && m.getFactionId().equals(old.get("faction")) && old.get("unrest") instanceof Number u
                && old.get("cooldown") instanceof Number c && u.longValue()==((Number)current.get("unrest")).longValue()
                && c.longValue()==((Number)current.get("cooldown")).longValue())return Map.of();
        return current;
    }
    static void mirror(SectorAPI s,Map<String,Object> msg) {
        var local=CoopAcademyVipDelivery.localDock(s);
        if(local==null || !local.market().equals(msg.get("market")))return;
        var m=s.getEconomy().getMarket(local.market());
        if(m==null || !m.isInEconomy() || !m.getFactionId().equals(msg.get("faction"))
                || !(msg.get("unrest") instanceof Number u) || !(msg.get("cooldown") instanceof Number c)
                || u.longValue()<0 || u.longValue()>200 || c.longValue()<0 || c.longValue()>Nex_StabilizePackage.STABILIZE_INTERVAL)return;
        int current=RecentUnrest.getPenalty(m);
        if(current!=u.intValue())RecentUnrest.get(m).add(u.intValue()-current,StringHelper.getString("exerelin_markets","stabilizeRecentUnrestEntry"));
        if(c.intValue()==0)m.getMemoryWithoutUpdate().unset(COOLDOWN);
        else m.getMemoryWithoutUpdate().set(COOLDOWN,true,c.intValue());
    }
    static boolean validRep(String id,String target,String payload,int amount) {
        if(amount!=1 || !Set.of("faction","person").contains(target) || !id.matches("[a-f0-9-]{36}\\.stability\\."+target))return false;
        try {
            var data=CoopJson.parseObject(payload);
            float delta=Float.parseFloat((String)data.get("rep"));
            return data.get("size") instanceof Number size && size.intValue()>0 && size.intValue()<32
                    && delta==Math.scalb(.01f,size.intValue()-3) && List.of("market","person","faction").stream()
                    .allMatch(k->data.get(k) instanceof String v && !v.isBlank() && v.length()<=200);
        }catch(RuntimeException ex){return false;}
    }
    static String award(CareerTransfers.Effect e,String hash) {
        var s=Global.getSector();var r=CoopJson.parseObject(e.payload());String faction=(String)r.get("faction");
        float delta=Float.parseFloat((String)r.get("rep"));if(!NexInvasionReceipts.enabled(s))return "WAIT";
        if(e.item().equals("faction")) {
            String aligned=PlayerFactionStore.getPlayerFactionId();
            if(!DiplomacyManager.haveRandomRelationships(aligned,faction))delta=NexUtilsReputation.getClampedRelationshipDelta(aligned,faction,delta);
            return CoopPersonalReputation.applyFaction(s,e.player(),e.id(),hash,faction,delta,null);
        }
        var m=s.getEconomy().getMarket((String)r.get("market"));var person=s.getImportantPeople().getPerson((String)r.get("person"));
        if(person==null && m!=null)for(var p:m.getPeopleCopy())if(r.get("person").equals(p.getId())){person=p;break;}
        if(person==null || !person.getFaction().getId().equals(faction))return "WAIT";
        return CoopPersonalReputation.applyPerson(s,e.player(),e.id(),hash,person,1.5f*delta,null);
    }
}
