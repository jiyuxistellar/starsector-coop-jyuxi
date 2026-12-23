package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Nex_DecivEvent;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.*;
import static coop.career.NexDecivView.*;
import static coop.compat.CoopNexCommandLedger.json;

/** A planet's one native offer can have one payer, including when two guests arrive together. */
final class NexDecivTransactions {
    static final String PREFIX=NexMissionWork.PREFIX+"deciv.";
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String,String> transactions,locks,versions,detachedRefunds;
    private final Map<String,Visit> visits=new HashMap<>();
    private final Map<String,Integer> pages=new HashMap<>();
    private static final String CONSUMED = "$coopDecivConsumedBy";
    private record Visit(String site,long time) {}
    NexDecivTransactions(SectorAPI sector,CareerTransfers transfers) {
        this.sector=sector;this.transfers=transfers;var save=sector.getPersistentData();
        transactions=CareerBoard.table(save,"decivTransactions");locks=CareerBoard.table(save,"decivReservations");
        versions=CareerBoard.table(save,"decivVersions");
        detachedRefunds=CareerBoard.table(save,"decivDetachedRefunds");
    }
    private static boolean safeToLand(CampaignFleetAPI visitor,SectorEntityToken site) {
        if(visitor==null || !visitor.isAlive() || visitor.isDespawning() || visitor.isInHyperspaceTransition()
                || visitor.getBattle()!=null || !NativeCareerMissions.near(visitor,site))return false;
        for(var fleet:visitor.getContainingLocation().getFleets()) {
            if(fleet==visitor || fleet.getAI()==null || fleet.getFaction().isPlayerFaction() || fleet.isStationMode()
                    || !fleet.isHostileTo(visitor) || fleet.getBattle()!=null || Misc.isInsignificant(fleet)
                    || visitor.getVisibilityLevelTo(fleet)==SectorEntityToken.VisibilityLevel.NONE
                    || fleet.getFleetData().getMembersListCopy().isEmpty() || Misc.getDistance(visitor,fleet)>1500f)continue;
            if(fleet.getAI() instanceof ModularFleetAIAPI ai && ai.getTacticalModule()!=null) {
                var tactical=ai.getTacticalModule();
                if(tactical.isFleeing() || tactical.isMaintainingContact() || tactical.isStandingDown())continue;
            }
            return false;
        }
        return true;
    }
    private static final class Generator extends Nex_DecivEvent {
        private final CargoAPI cargo;
        Generator(SectorEntityToken target,CampaignFleetAPI actor) {entity=target;memory=target.getMarket().getMemoryWithoutUpdate();cargo=actor.getCargo();}
        void ensure() {hasEvent(entity.getMarket());}
        @Override protected void setupBarterEvent() {
            reloadPickers();
            for(int attempt=1;attempt<=10;attempt++) {
                String give=givePicker.pick(),take;
                do {if(takePicker.isEmpty())reloadPickers();take=takePicker.pickAndRemove();}
                while(attempt<10 && (take==null || take.equals(give)));
                if(take==null)continue;
                if(attempt<10 && cargo.getCommodityQuantity(take)<=0)continue;
                float scale=(int)(Math.max(100f,Math.min(1000f,cargo.getMaxCapacity()))/100f)*10f;
                scale*=0.25f*org.lazywizard.lazylib.MathUtils.getRandomNumberInRange(2,8);
                setupCommodities(give,take,scale,1.25f,1f);
                if(cargo.getCommodityQuantity(take)>=memory.getLong(MEM_KEY_TAKE_COUNT) || attempt==10)break;
            }
        }
        @Override protected void setupRefugeeEvent() {
            int limit=Math.max(10,Math.min(200,cargo.getFreeCrewSpace()));
            setMem(MEM_KEY_GIVE_ID,"crew");
            setMem(MEM_KEY_GIVE_COUNT,org.lazywizard.lazylib.MathUtils.getRandomNumberInRange(5,limit));
        }
    }
    void visit(String actor,Map<String,Object> r) {
        visits.remove(actor);
        if(!(r.get("decivSite") instanceof String address) || address.isBlank() || address.length()>240)return;
        var site=CoopWorldIdentityRegistry.resolveEntity(sector,address);var fleet=CoopGuestMirrorHandle.current(actor);
        if(!eligibleSite(site) || !address.equals(key(site)) || !safeToLand(fleet,site))return;
        visits.put(actor,new Visit(address,System.nanoTime()));
        new Generator(site,fleet).ensure();
    }
    private SectorEntityToken visiting(String actor) {
        var v=visits.get(actor);
        if(v==null || System.nanoTime()-v.time()>5_000_000_000L)return null;
        var site=CoopWorldIdentityRegistry.resolveEntity(sector,v.site());
        return eligibleSite(site) && safeToLand(CoopGuestMirrorHandle.current(actor),site)?site:null;
    }
    private String version(SectorEntityToken site) {
        var mem=site.getMarket().getMemoryWithoutUpdate();String addr=key(site);
        String seen=mem.getString(EPOCH);
        var terms=Terms.read(mem);
        String shape=terms==null?Boolean.toString(mem.getBoolean(P+"hasEvent")):json(terms.wire());
        if(seen!=null && shape.equals(mem.getString(EPOCH+"Shape")))return seen;
        long next=1+Long.parseLong(versions.getOrDefault(addr,"0"));
        seen=Long.toString(next);versions.put(addr,seen);
        float left=mem.getExpire(P+"hasEvent");
        if(left<=0)return "";
        mem.set(EPOCH,seen,left);mem.set(EPOCH+"Shape",shape,left);return seen;
    }
    private Map<String,Object> localOffer(String actor) {
        var site=visiting(actor);if(site==null)return Map.of();
        var mem=site.getMarket().getMemoryWithoutUpdate();var terms=Terms.read(mem);
        if(!mem.contains(P+"hasEvent") || terms==null && mem.getBoolean(P+"hasEvent"))return Map.of();
        String ver=version(site);if(ver.isEmpty())return Map.of();
        var r=new LinkedHashMap<String,Object>();
        r.put("site",key(site));r.put("version",Long.parseLong(ver));r.put("available",Boolean.toString(terms!=null));
        r.put("days",Float.toString(mem.getExpire(P+"hasEvent")));
        if(terms!=null)r.putAll(terms.wire());
        return r;
    }
    Map<String,Object> snapshot(String actor) {
        var state = new LinkedHashMap<>(localOffer(actor));
        var completed = transactions.entrySet().stream().filter(entry -> entry.getValue().contains("\"phase\":\"REVIVED\""))
                .map(entry -> Map.entry(entry.getKey(),CoopJson.parseObject(entry.getValue()))).toList();
        if (completed.isEmpty()) return state;
        int start = Math.floorMod(pages.getOrDefault(actor,0),completed.size());
        var revivals = new ArrayList<String>();
        for (int i=0;i<Math.min(12,completed.size());i++) {
            var entry=completed.get((start+i)%completed.size());
            var site=CoopWorldIdentityRegistry.resolveEntity(sector,(String)entry.getValue().get("site"));
            String current=NexDecivRevival.snapshot(sector,site,entry.getKey());
            if(current!=null)revivals.add(current);
        }
        pages.put(actor,start+12);
        if(!revivals.isEmpty())state.put("revivals",revivals);
        return state;
    }
    boolean reserved(Object value) {return value instanceof SectorEntityToken site && eligibleSite(site) && locks.containsKey(key(site));}
    List<CareerBoard.Card> cards(String actor) {
        var rows=new ArrayList<CareerBoard.Card>();
        for (var entry:transactions.entrySet()) {
            var row=CoopJson.parseObject(entry.getValue());
            if (!actor.equals(row.get("actor"))) continue;
            String id=entry.getKey(), phase=(String)row.get("phase");
            boolean disputedDelivery="DONE".equals(phase) && Set.of("REFUSED","REVIEW").contains(transfers.status(id+".give"));
            if (!"REVIEW".equals(phase) && !disputedDelivery) continue;
            rows.add(CareerBoard.Card.of(PREFIX+"receipt."+id,8,"衰落殖民地交易回执",(String)row.get("site"),actor,"",
                    disputedDelivery?"本人交付物待核对":"交易待核对",entry.getValue(),
                    List.of(new CareerBoard.Choice("RECHECK","复核原交易和本人钱物"))));
        }
        var site=visiting(actor);if(site==null || reserved(site))return rows;
        var terms=Terms.read(site.getMarket().getMemoryWithoutUpdate());if(terms==null)return rows;
        String revision=version(site);if(revision.isEmpty())return rows;
        boolean colony=terms.type().equals("foundColony"), raid=terms.type().equals("raid");
        if (colony && !NexDecivRevival.offered(site) || raid && raidDifficulty(site)<=0) return rows;
        String label=switch(terms.type()){
            case "barter"->"与衰落殖民地以物易物";
            case "bomb"->"为地面工程提供燃料";
            case "raid"->"派陆战队追回幸存者的物品";
            case "foundColony"->"出资协助幸存者复兴殖民地";
            default->"接收衰落殖民地难民";
        };
        String note=colony ? "交付 "+Nex_DecivEvent.SUPPLIES_TO_COLONIZE+" 补给和 "+Nex_DecivEvent.MACHINERY_TO_COLONIZE+" 重型机械。该殖民地由独立势力管理。"
                : "获得 "+Global.getSettings().getCommoditySpec(terms.give()).getName()+" × "+terms.amount();
        if(terms.cost()>0)note+="，交付 "+Global.getSettings().getCommoditySpec(terms.take()).getName()+" × "+terms.cost();
        String id=PREFIX+CareerBoard.hash(key(site)+"|"+revision+"|"+json(terms.wire()));
        rows.add(CareerBoard.Card.of(id,8,label,note,actor,"",site.getName(),revision,List.of(new CareerBoard.Choice("accept","本人确认"))));
        return rows;
    }
    String execute(String actor,CareerBoard.Card card,String option) {
        if ("RECHECK".equals(option) && card.id().startsWith(PREFIX+"receipt.")) return recheck(actor,card);
        if(!option.equals("accept") || cards(actor).stream().noneMatch(c->c.equals(card)))return "报价或停靠状态已变化";
        var site=visiting(actor);var terms=Terms.read(site.getMarket().getMemoryWithoutUpdate());
        String addr=key(site),id=UUID.randomUUID().toString();
        var r=new LinkedHashMap<String,Object>(terms.wire());r.put("actor",actor);r.put("site",addr);
        r.put("version",version(site));r.put("phase","PAY");
        if (terms.type().equals("raid")) r.put("difficulty",raidDifficulty(site));
        if(locks.putIfAbsent(addr,id)!=null)return "现场报价已由另一位玩家占用";
        transactions.put(id,json(r));
        return "已提交本人的交易";
    }
    private String recheck(String actor,CareerBoard.Card card) {
        String id=card.id().substring((PREFIX+"receipt.").length()),raw=transactions.get(id);
        if (raw==null || !cards(actor).contains(card)) return "原交易回执已变化";
        var row=CoopJson.parseObject(raw);
        if (!actor.equals(row.get("actor"))) return "原交易回执已变化";
        var terms=Terms.parse(row);
        var phase=(String)row.get("phase");
        if ("DONE".equals(phase)) {
            return transfers.recheck(grant(id,actor,terms)) ? "已复核原交易的个人入舱记录" : "交付回执已变化";
        }
        if (!"REVIEW".equals(phase)) return "原交易回执已变化";
        String addr=(String)row.get("site"), resume=(String)row.get("resume");
        var site=CoopWorldIdentityRegistry.resolveEntity(sector,addr);
        var mem=site==null || site.getMarket()==null ? null : site.getMarket().getMemoryWithoutUpdate();
        if (terms.type().equals("foundColony")) {
            String original=NexDecivRevival.recover(sector,site,id);
            if (original!=null) {publishRevival(id,addr,actor,row,original);return "已按原复兴记录恢复交付";}
        }
        var debits=costs(id,actor,terms);
        if (debits.stream().anyMatch(effect->transfers.isQueued(reversal(id,effect).id()))) resume="REFUND";
        else if (mem!=null && id.equals(mem.getString(CONSUMED))) {
            transfers.queue(grant(id,actor,terms));
            transfers.recheck(grant(id,actor,terms));
            finish(id,addr,row,"DONE");
            return "已按原现场消费记录恢复交付";
        }
        if ("REFUND".equals(resume)) {
            debits.forEach(effect->{transfers.recheck(effect);transfers.recheck(reversal(id,effect));});
            refund(id,addr,row,debits);
            return "正在按原单核对本人的退货";
        }
        if ("PAY".equals(resume) || resume==null && debits.stream().anyMatch(effect->"REVIEW".equals(transfers.status(effect.id())))) {
            boolean exact=eligibleSite(site) && mem!=null && row.get("version").equals(mem.getString(EPOCH)) && terms.equals(Terms.read(mem));
            if (exact && locks.putIfAbsent(addr,id)!=null) return "该地点正在执行另一个交易";
            debits.forEach(transfers::recheck);
            if (exact && terms.type().equals("raid")) {
                int difficulty=((Number)row.getOrDefault("difficulty",0)).intValue();
                if (difficulty>0) transfers.recheck(CoopAcademyRuinsGroundRaid.settlementPermit(id,actor,addr,difficulty));
            }
            if (exact) rPhase(id,row,"PAY");
            else refund(id,addr,row,debits);
            return "已提交原交易费用复核";
        }
        return "缺少原交易的现场结果，保留本人回执";
    }

    private static CareerTransfers.Effect grant(String id,String actor,Terms terms) {
        return new CareerTransfers.Effect(id+".give",actor,"COMMODITY",terms.give(),"",terms.amount());
    }

    private static CareerTransfers.Effect reversal(String id,CareerTransfers.Effect debit) {
        String refundId=debit.id().equals(id+".pay") ? id+".refund" : debit.id()+".refund";
        return new CareerTransfers.Effect(refundId,debit.player(),debit.kind(),debit.item(),debit.payload(),-debit.quantity());
    }

    private static int raidDifficulty(SectorEntityToken site) {
        if (site == null || site.getMemoryWithoutUpdate() == null) return 0;
        float value=site.getMemoryWithoutUpdate().getFloat("$raidDifficulty");
        return value==30 || value==40 || value==50 ? (int)value : 0;
    }
    void advance() {
        var pending=new LinkedHashSet<>(locks.values());
        pending.addAll(detachedRefunds.keySet());
        for (String id:pending) {
            String saved=transactions.get(id);
            if (saved==null) continue;
            var row=CoopJson.parseObject(saved);
            try {
                advanceOne(id,row);
            } catch (RuntimeException | LinkageError ex) {
                finish(id,(String)row.get("site"),row,"REVIEW");
                coop.util.CoopLog.warn(getClass(),"Original decivilized trade needs reconciliation "+id,ex);
            }
        }
    }
    private void advanceOne(String id,Map<String,Object> r) {
        String actor=(String)r.get("actor"),addr=(String)r.get("site");var terms=Terms.parse(r);
        if ("REFUND".equals(r.get("phase"))) {
            refund(id,addr,r,costs(id,actor,terms));
            return;
        }
        var site=CoopWorldIdentityRegistry.resolveEntity(sector,addr);
        var mem=eligibleSite(site)?site.getMarket().getMemoryWithoutUpdate():null;
        if("FOUNDING".equals(r.get("phase"))) {
            String snapshot=NexDecivRevival.recover(sector,site,id);
            if (snapshot==null && mem!=null && r.get("version").equals(mem.getString(EPOCH)) && terms.equals(Terms.read(mem)))
                snapshot=NexDecivRevival.create(sector,site,id);
            if (snapshot==null) finish(id,addr,r,"REVIEW");
            else publishRevival(id,addr,actor,r,snapshot);
            return;
        }
        boolean exact=mem!=null && r.get("version").equals(mem.getString(EPOCH)) && terms.equals(Terms.read(mem));
        if(terms.type().equals("foundColony")) exact &= NexDecivRevival.offered(site);
        if(terms.type().equals("raid")) {
            int difficulty=((Number)r.getOrDefault("difficulty",0)).intValue();
            if (difficulty==0) { finish(id,addr,r,"REVIEW"); return; }
            var permit=CoopAcademyRuinsGroundRaid.settlementPermit(id,actor,addr,difficulty);
            if(!exact && !"APPLIED".equals(transfers.status(permit.id()))) {
                if(transfers.isQueued(permit.id())) transfers.queue(CoopAcademyRuinsGroundRaid.settlementRevocation(permit));
                finish(id,addr,r,"EXPIRED");
                return;
            }
            transfers.queue(permit);
            if("REFUSED".equals(transfers.status(permit.id()))) {finish(id,addr,r,"REFUSED");return;}
            if("REVIEW".equals(transfers.status(permit.id()))) {finish(id,addr,r,"REVIEW");return;}
            if(!"APPLIED".equals(transfers.status(permit.id())))return;
            if(!exact) {finish(id,addr,r,"REVIEW");return;}
        }
        List<CareerTransfers.Effect> costs=costs(id,actor,terms);
        if(!exact && !"CONSUME".equals(r.get("phase"))) {
            refund(id,addr,r,costs);
            return;
        }
        if("PAY".equals(r.get("phase"))) {
            costs.forEach(transfers::queue);
            if(costs.stream().anyMatch(effect->"REVIEW".equals(transfers.status(effect.id())))) {finish(id,addr,r,"REVIEW");return;}
            if(costs.stream().anyMatch(effect->"PENDING".equals(transfers.status(effect.id()))))return;
            if(costs.stream().anyMatch(effect->"REFUSED".equals(transfers.status(effect.id())))){refund(id,addr,r,costs);return;}
            r.put("phase",terms.type().equals("foundColony")?"FOUNDING":"CONSUME");transactions.put(id,json(r));
            if(terms.type().equals("foundColony")) {
                String snapshot=NexDecivRevival.create(sector,site,id);
                if(snapshot==null){
                    if (NexDecivRevival.founding(site,id)) finish(id,addr,r,"REVIEW");
                    else refund(id,addr,r,costs);
                    return;
                }
                publishRevival(id,addr,actor,r,snapshot);
                return;
            }
        }
        if("CONSUME".equals(r.get("phase"))) {
            if(exact) {
                mem.set(CONSUMED,id);
                mem.set(P+"hasEvent",false,Nex_DecivEvent.EVENT_TIME);mem.unset(EPOCH);
                version(site);site.setActivePerson(null);
            } else if(mem==null || !id.equals(mem.getString(CONSUMED))) {
                if(transfers.isQueued(id+".give")) finish(id,addr,r,"DONE");
                else if(terms.type().equals("raid")) finish(id,addr,r,"REVIEW");
                else refund(id,addr,r,costs);
                return;
            }
            transfers.queue(grant(id,actor,terms));
            if(terms.type().equals("barter"))NexActorMerits.queue(sector,actor,"nex_oneMansTrash");
            finish(id,addr,r,"DONE");
        }
    }
    private static List<CareerTransfers.Effect> costs(String id,String actor,Terms terms) {
        if(terms.type().equals("foundColony")) return List.of(
                new CareerTransfers.Effect(id+".supplies",actor,"COMMODITY",Commodities.SUPPLIES,"",-Nex_DecivEvent.SUPPLIES_TO_COLONIZE),
                new CareerTransfers.Effect(id+".equipment",actor,"COMMODITY",Commodities.HEAVY_MACHINERY,"",-Nex_DecivEvent.MACHINERY_TO_COLONIZE));
        return terms.cost()<=0 ? List.of() : List.of(new CareerTransfers.Effect(id+".pay",actor,"COMMODITY",terms.take(),"",-terms.cost()));
    }
    private void refund(String id,String addr,Map<String,Object> row,List<CareerTransfers.Effect> debits) {
        rPhase(id,row,"REFUND");
        if (!id.equals(locks.get(addr))) detachedRefunds.put(id,addr);
        boolean pending=false;
        for(var debit:debits) {
            if(!transfers.isQueued(debit.id())) continue;
            switch(transfers.status(debit.id())) {
                case "PENDING" -> pending=true;
                case "REVIEW" -> {finish(id,addr,row,"REVIEW");return;}
                case "APPLIED" -> {
                    var credit=reversal(id,debit);
                    transfers.queue(credit);
                    String status=transfers.status(credit.id());
                    if ("REVIEW".equals(status) || "REFUSED".equals(status)) {finish(id,addr,row,"REVIEW");return;}
                    if(!"APPLIED".equals(status))pending=true;
                }
            }
        }
        if(!pending)finish(id,addr,row,"EXPIRED");
    }
    private void publishRevival(String id,String addr,String actor,Map<String,Object> row,String snapshot) {
        transfers.queue(new CareerTransfers.Effect("nex.deciv."+id+".standing",actor,NexDecivRevival.STANDING,addr,snapshot,1));
        finish(id,addr,row,"REVIVED");
    }
    private void rPhase(String id,Map<String,Object> row,String phase) {
        if ("REVIEW".equals(phase) && !"REVIEW".equals(row.get("phase"))) row.put("resume",row.get("phase"));
        row.put("phase",phase);transactions.put(id,json(row));
    }
    private void finish(String id,String addr,Map<String,Object> row,String phase) {
        rPhase(id,row,phase);locks.remove(addr,id);detachedRefunds.remove(id);
    }
}
