package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.econ.RecentUnrest;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_BuyColony;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_GrantAutonomy;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_IsBaseOfficial;
import com.fs.starfarer.api.util.Misc;
import coop.colony.CoopColonyProvenance;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import exerelin.campaign.ColonyManager;
import exerelin.campaign.intel.BuyColonyIntel;
import java.util.*;
import java.util.function.BiPredicate;
import static coop.compat.CoopNexCommandLedger.json;

/** A governorship belongs to the payer and their commission, including while that player is offline. */
final class NexColonyAdministration {
    static final String PREFIX = NexMissionWork.PREFIX + "government.";
    private static final String STAMP = "$coopNexGovernmentReceipt";
    enum Change {
        BUY("nex_buyColony","购买管理权"), CEDE("nex_cedeColony","放弃管理权"),
        GRANT("nex_grantAutonomy","授予自治权"), REVOKE("nex_revokeAutonomy","撤销自治权");
        final String option, label;
        Change(String option,String label) { this.option=option; this.label=label; }
        boolean ownedAfter() { return this==BUY || this==REVOKE; }
    }
    private record Desk(String market,String official,boolean canBuy) {}
    private record Quote(String actor,String market,String official,String faction,String holder,String commission,Change action,int fee) {
        String identity() { return CareerBoard.hash(json(List.of(actor,market,official,faction,holder,commission,action.name(),fee))); }
    }
    private final SectorAPI sector;
    private final BiPredicate<String,String> dock;
    private final CareerTransfers transfers;
    private final Map<String,Desk> visitors = new HashMap<>();
    private final Map<String,String> orders,locks;
    NexColonyAdministration(SectorAPI sector,BiPredicate<String,String> dock,CareerTransfers transfers) {
        this.sector=sector; this.dock=dock; this.transfers=transfers;
        orders=CareerBoard.table(sector.getPersistentData(),"governmentOrders");
        locks=CareerBoard.table(sector.getPersistentData(),"governmentLocks");
    }
    static boolean official(PersonAPI person,MarketAPI m) {
        return person!=null && m!=null && person.getId()!=null && person.getMarket()==m && person.getFaction()==m.getFaction()
                && Nex_IsBaseOfficial.isOfficial(person.getPostId(),"admin") && m.getCommDirectory()!=null
                && m.getCommDirectory().getEntryForPerson(person)!=null;
    }
    static boolean stock(String option,SectorEntityToken site) {
        for (var action:Change.values()) if ((action.option+"_confirm").equals(option))
            return site!=null && official(site.getActivePerson(),site.getMarket());
        return false;
    }
    static void write(SectorAPI sector,Map<String,Object> msg) {
        var dialog=sector.getCampaignUI().getCurrentInteractionDialog();
        var site=dialog==null ? null : dialog.getInteractionTarget();
        if(site==null || site.getMarket()==null || !site.getMarket().getId().equals(msg.get("dockMarket")))return;
        var m=site.getMarket(); var p=site.getActivePerson();
        if (official(p,m)) {
            msg.put("governmentOfficial",p.getId());
            // This eligibility calculation reads the visiting character's personal standing.
            if (!Factions.PLAYER.equals(m.getFactionId()) && !m.isPlayerOwned())
                msg.put("governmentCanBuy",Boolean.toString(Nex_BuyColony.canBuy(m)));
        }
        msg.put("governmentState",view(m));
    }
    void visit(String actor,Map<String,Object> msg) {
        visitors.remove(actor);
        if(msg.get("dockMarket") instanceof String m && !m.isBlank() && m.length()<=200
                && msg.get("governmentOfficial") instanceof String p && !p.isBlank() && p.length()<=200)
            visitors.put(actor,new Desk(m,p,"true".equals(msg.get("governmentCanBuy"))));
    }
    static Change eligible(String actor,String owner,boolean personalFaction,boolean owned,boolean suspended,
                           boolean commission,boolean canBuy,boolean existing) {
        if (suspended) return null;
        if (personalFaction) return actor.equals(owner) ? (owned?Change.GRANT:Change.REVOKE) : null;
        if (!commission) return null;
        if (owned) return actor.equals(owner) && existing ? Change.CEDE : null;
        return owner==null && !existing && canBuy ? Change.BUY : null;
    }
    MarketAPI verifiedPort(String actor) {
        var d=visitors.get(actor);
        if(d==null || sector.getEconomy()==null)return null;
        MarketAPI m=sector.getEconomy().getMarket(d.market());
        var fleet=CoopGuestMirrorHandle.current(actor);
        if(!NexMissionSite.current(m,sector) || fleet==null || !fleet.isAlive() || fleet.getBattle()!=null) return null;
        var p=m.getPeopleCopy().stream().filter(v->v!=null && d.official().equals(v.getId()) && official(v,m)).findFirst().orElse(null);
        if(!NexMissionSite.correctPort(actor,fleet,p,m,sector,dock))return null;
        return m;
    }
    private Quote quote(String actor) {
        var m=verifiedPort(actor);if(m==null)return null;
        var d=visitors.get(actor);
        String faction=m.getFactionId(), owner=CoopColonyProvenance.owner(m);
        String commission=PersonalCommissions.activeContract(sector,actor,faction);
        var intel=BuyColonyIntel.getOngoingIntel(m);
        boolean personal=Factions.PLAYER.equals(faction);
        boolean allowed=d.canBuy() && !m.isHidden() && !m.getMemoryWithoutUpdate().getBoolean(Nex_BuyColony.MEMORY_KEY_NO_BUY);
        var action=eligible(actor,owner,personal,m.isPlayerOwned(),m.getMemoryWithoutUpdate().getBoolean(Nex_GrantAutonomy.MEMORY_KEY_SUSPEND)
                || m.getMemoryWithoutUpdate().contains(ColonyManager.MEMORY_KEY_RULER_TEMP_OWNERSHIP),
                !commission.isEmpty(),allowed,intel!=null);
        if(action==null || action==Change.CEDE && (!(intel instanceof PersonalGovernorship g) || !actor.equals(g.owner)))return null;
        int fee=action==Change.BUY ? Math.max(0,Nex_BuyColony.getValue(m,false,true).getModifiedInt()) : 0;
        if(fee>100_000_000)return null;
        return new Quote(actor,m.getId(),d.official(),faction,Objects.toString(owner,""),commission,action,fee);
    }
    record Confirmation(SectorEntityToken site) {}
    boolean reserved(Object value) {
        if(!(value instanceof Confirmation c) || c.site().getMarket()==null)return false;
        var site=c.site();
        var m=site.getMarket();
        String owner=CoopColonyProvenance.owner(m);
        return locks.containsKey(m.getId()) || owner!=null && !owner.equals(sector.getPersistentData().get(coop.seed.CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID));
    }
    List<CareerBoard.Card> cards(String actor) {
        var rows=new java.util.ArrayList<CareerBoard.Card>();
        for (String id : locks.values()) {
            var raw=orders.get(id);
            if (raw==null) continue;
            var row=CoopJson.parseObject(raw);
            if (!actor.equals(row.get("actor")) || !"REVIEW".equals(row.get("phase"))) continue;
            rows.add(CareerBoard.Card.of(PREFIX+"receipt."+id,8,"殖民地管理权回执","按原市场和原付款凭据复核",
                    actor,(String)row.get("market"),"待核对",raw,List.of(new CareerBoard.Choice("RECHECK","复核本人的管理权申请"))));
        }
        var q=quote(actor);
        if(q!=null && !locks.containsKey(q.market())) rows.add(CareerBoard.Card.of(PREFIX+CareerBoard.hash(q.market()),8,q.action.label,
                sector.getEconomy().getMarket(q.market()).getName()+(q.action==Change.BUY?" · 本人支付 "+q.fee+" 星币":""),
                actor,q.market(),q.action.label,q.identity(),List.of(new CareerBoard.Choice(q.action.name(),"向在场行政官确认"))));
        return rows;
    }
    String execute(String actor,CareerBoard.Card card,String choice) {
        if(!cards(actor).contains(card))return "港口、行政官或管理权已变化";
        if ("RECHECK".equals(choice) && card.id().startsWith(PREFIX+"receipt.")) {
            String id=card.id().substring((PREFIX+"receipt.").length());
            var row=CoopJson.parseObject(orders.get(id));
            int fee=((Number)row.get("fee")).intValue();
            String resume=(String)row.get("resume");
            var market=sector.getEconomy().getMarket(card.target());
            boolean stamped=market!=null && id.equals(market.getMemoryWithoutUpdate().getString(STAMP));
            if (resume==null && stamped) resume="COMMIT";
            if (resume==null || "COMMIT".equals(resume) && Boolean.TRUE.equals(row.get("started")) && !stamped)
                return "原行政交接标识缺失，暂无法确认交接结果";
            if (fee>0) {
                transfers.recheck(new CareerTransfers.Effect(id+".government.pay",actor,"CREDITS","","",-fee));
                transfers.recheck(new CareerTransfers.Effect(id+".government.refund",actor,"CREDITS","","",fee));
            }
            phase(id,row,resume);
            return "已提交原行政交接回执复核";
        }
        var q=quote(actor);
        if(q==null || !q.action.name().equals(choice))return "管理条款已变化";
        String id=UUID.randomUUID().toString();
        if(locks.putIfAbsent(q.market,id)!=null)return "另有一份申请正在结算";
        var r=new LinkedHashMap<String,Object>(Map.of("actor",actor,"market",q.market,"faction",q.faction,"fee",q.fee,
                "action",choice,"quote",q.identity(),"phase","PAY","commission",q.commission));
        orders.put(id,json(r));
        return "已登记，等待市场和本人款项确认";
    }
    private void phase(String id,Map<String,Object> r,String next) {
        if ("REVIEW".equals(next) && !"REVIEW".equals(r.get("phase"))) r.put("resume",r.get("phase"));
        r.put("phase",next); orders.put(id,json(r));
        if(next.equals("DONE") || next.equals("REFUNDED"))locks.remove((String)r.get("market"),id);
    }
    void advance() {
        for(String id:List.copyOf(locks.values())) {
            var raw=orders.get(id); if(raw==null)continue;
            var r=CoopJson.parseObject(raw);
            var action=Change.valueOf((String)r.get("action"));
            String actor=(String)r.get("actor"), step=(String)r.get("phase"), market=(String)r.get("market");
            var m=sector.getEconomy().getMarket(market);
            int fee=((Number)r.get("fee")).intValue();
            String debit=id+".government.pay";
            if(step.equals("PAY")) {
                var q=quote(actor);
                if(q==null || !q.identity().equals(r.get("quote"))) {phase(id,r,"REFUND");continue;}
                if(fee>0) {
                    transfers.queue(new CareerTransfers.Effect(debit,actor,"CREDITS","","",-fee));
                    var receipt=transfers.status(debit);
                    if(receipt.equals("REFUSED"))phase(id,r,"REFUND");
                    if(receipt.equals("REVIEW"))phase(id,r,"REVIEW");
                    if(!receipt.equals("APPLIED"))continue;
                }
                phase(id,r,"COMMIT"); step="COMMIT";
            }
            if(step.equals("REFUND")) {
                if(fee>0 && transfers.isQueued(debit)) {
                    var result=transfers.status(debit);
                    if(result.equals("APPLIED")) {
                        String back=id+".government.refund";
                        transfers.queue(new CareerTransfers.Effect(back,actor,"CREDITS","","",fee));
                        var restored=transfers.status(back);
                        if (java.util.Set.of("REVIEW","REFUSED").contains(restored)) phase(id,r,"REVIEW");
                        if(!restored.equals("APPLIED"))continue;
                    } else if(!result.equals("REFUSED")) {
                        if ("REVIEW".equals(result)) phase(id,r,"REVIEW");
                        continue;
                    }
                }
                phase(id,r,"REFUNDED");continue;
            }
            if(!step.equals("COMMIT"))continue;
            if(m==null || !m.isInEconomy()) {phase(id,r,Boolean.TRUE.equals(r.get("started"))?"REVIEW":"REFUND");continue;}
            var memory=m.getMemoryWithoutUpdate();
            if(!id.equals(memory.getString(STAMP))) {
                if (Boolean.TRUE.equals(r.get("started"))) {phase(id,r,"REVIEW");continue;}
                var q=quote(actor);
                if(q==null || !q.identity().equals(r.get("quote"))) {phase(id,r,"REFUND");continue;}
                memory.set(STAMP,id);
            }
            if(!m.getFactionId().equals(r.get("faction"))) {phase(id,r,"REVIEW");continue;}
            r.put("started",true);
            phase(id,r,"COMMIT");
            if(m.isPlayerOwned()!=action.ownedAfter()) {
                switch(action) {
                    case BUY -> Nex_BuyColony.setColonyPlayerOwned(m,true,0,null);
                    case CEDE -> Nex_BuyColony.setColonyPlayerOwned(m,false,0,null);
                    case GRANT -> Nex_GrantAutonomy.grantAutonomy(m);
                    case REVOKE -> Nex_GrantAutonomy.revokeAutonomy(m);
                }
            }
            if(action==Change.BUY) {
                var intel=BuyColonyIntel.getOngoingIntel(m);
                if(intel==null)new PersonalGovernorship(m,actor,(String)r.get("commission")).init();
                else if(!(intel instanceof PersonalGovernorship g) || !actor.equals(g.owner)){phase(id,r,"REVIEW");continue;}
                CoopColonyProvenance.record(m,actor);
            } else if(action==Change.CEDE) {
                var intel=BuyColonyIntel.getOngoingIntel(m);
                if(intel instanceof PersonalGovernorship g && actor.equals(g.owner))g.cancel(BuyColonyIntel.Status.QUIT);
                CoopColonyProvenance.clear(m);
            }
            phase(id,r,"DONE");
        }
    }
    static class PersonalGovernorship extends BuyColonyIntel {
        String owner, contract;
        private com.fs.starfarer.api.impl.campaign.intel.FactionCommissionIntel nativeContract;
        PersonalGovernorship(MarketAPI m,String owner,String contract) {super(m.getFactionId(),m);this.owner=owner;this.contract=contract;}
        void handoff(String recipient,NexGovernorshipHandoff.Authority authority) {
            owner=recipient;contract=authority.contract();nativeContract=authority.nativeContract();
        }
        private boolean hasCommission() {
            if (nativeContract!=null) return Misc.getCommissionIntel()==nativeContract && factionId.equals(Misc.getCommissionFactionId());
            return contract!=null && !contract.isEmpty() && contract.equals(PersonalCommissions.activeContract(Global.getSector(),owner,factionId));
        }
        @Override protected void checkCancel() {
            if(!market.isInEconomy()) cancel(Status.DESTROYED);
            else if(!hasCommission()) cancel(Status.RESIGNED_COMMISSION);
            else if(status==Status.ACTIVE && market.isPlayerOwned() && factionId.equals(market.getFactionId()))CoopColonyProvenance.record(market,owner);
        }
        @Override public void reportMarketTransfered(MarketAPI target, com.fs.starfarer.api.campaign.FactionAPI next,
                com.fs.starfarer.api.campaign.FactionAPI previous, boolean involved, boolean captured,
                List<String> notify, float strength) {
            if (target != market || isEnding() || isEnded()) return;
            super.reportMarketTransfered(target,next,previous,involved,captured,notify,strength);
            if (!factionId.equals(next.getId())) {
                if (owner.equals(CoopColonyProvenance.owner(market))) CoopColonyProvenance.clear(market);
            } else checkCancel();
        }
        @Override public void cancel(Status reason) {
            if(isEnded() || isEnding())return;
            String current=CoopColonyProvenance.owner(market);
            if (current!=null && !owner.equals(current)) {
                status=reason;
                endAfterDelay();
                sendUpdateIfPlayerHasIntel(EXPIRED_UPDATE,false);
                return;
            }
            super.cancel(reason);
            if(owner.equals(CoopColonyProvenance.owner(market)))CoopColonyProvenance.clear(market);
        }
    }
    static void noteHandoff(MarketAPI market,String receipt) {market.getMemoryWithoutUpdate().set(STAMP,receipt);}
    private static Map<String,Object> view(MarketAPI m) {
        return Map.of("market",m.getId(),"faction",m.getFactionId(),"owned",Boolean.toString(m.isPlayerOwned()),"owner",Objects.toString(CoopColonyProvenance.owner(m),""),
                "unrest",Math.max(0,RecentUnrest.getPenalty(m)), "donatedAdmin", NexAdminDonation.state(m));
    }
    Map<String,Object> snapshot(String actor,Map<String,Object> msg) {
        if(!(msg.get("dockMarket") instanceof String market) || !dock.test(actor,market) || !(msg.get("governmentState") instanceof Map<?,?> old))return Map.of();
        var m=sector.getEconomy().getMarket(market);
        if(!NexMissionSite.current(m,sector) || !m.getMemoryWithoutUpdate().contains(STAMP))return Map.of();
        var state=view(m);
        if(state.get("market").equals(old.get("market")) && state.get("faction").equals(old.get("faction")) && state.get("owner").equals(old.get("owner"))
                && state.get("owned").equals(old.get("owned")) && old.get("unrest") instanceof Number n && n.intValue()==(int)state.get("unrest")
                && state.get("donatedAdmin").equals(old.getOrDefault("donatedAdmin",null)))return Map.of();
        return state;
    }
    static void mirror(SectorAPI s,Map<String,Object> state) {
        var dock=CoopAcademyVipDelivery.localDock(s);
        if(dock==null || !dock.market().equals(state.get("market")))return;
        var m=s.getEconomy().getMarket(dock.market());
        if(!NexMissionSite.current(m,s) || !m.getFactionId().equals(state.get("faction")) || !("true".equals(state.get("owned")) || "false".equals(state.get("owned")))
                || !(state.get("owner") instanceof String owner) || owner.length()>160 || !(state.get("unrest") instanceof Number n) || n.longValue()<0 || n.longValue()>200)return;
        boolean owned="true".equals(state.get("owned"));
        if(m.isPlayerOwned()!=owned) {
            if(Factions.PLAYER.equals(m.getFactionId())) {
                m.setPlayerOwned(owned);
                ColonyManager.reassignAdminIfNeeded(m,s.getPlayerFaction(),s.getPlayerFaction());
            } else Nex_BuyColony.setColonyPlayerOwned(m,owned,0,null);
        }
        if(owner.isEmpty())CoopColonyProvenance.clear(m); else CoopColonyProvenance.record(m,owner);
        int difference=n.intValue()-RecentUnrest.getPenalty(m);
        if(difference!=0)RecentUnrest.get(m,true).add(difference,exerelin.utilities.StringHelper.getString("nex_colonies","autonomyRevoked"));
        NexAdminDonation.mirror(s, m, state.get("donatedAdmin"));
    }
}
