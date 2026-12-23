package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.hub.*;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.util.CoopLog;
import exerelin.campaign.intel.missions.remnant.OmegaWeapons;
import exerelin.campaign.intel.missions.remnant.RemnantSalvation;
import exerelin.campaign.intel.missions.remnant.SellAICore;
import java.util.*;
import java.util.function.BiPredicate;
import static coop.compat.CoopNexCommandLedger.json;

/** A purchase consumes the generated contact offer exactly once. A stale or lost offer releases the buyer's payment. */
final class NexPrivateOffers {
    interface Accept { String run(String actor,BaseHubMission mission,BaseMissionHub hub); }
    private record Seen(String market,String person,List<String> ids,List<String> weapons,String coreQuote) {}
    private record Context(PersonAPI person,BaseMissionHub hub,Seen seen) {}
    private static final String PREFIX=NexMissionWork.PREFIX+"offer.";
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String,String> dock;
    private final Accept accept;
    private final Map<String,Seen> seen=new HashMap<>();
    private final Map<BaseHubMission,String> ids=new IdentityHashMap<>();
    private final Map<String,String> payments;
    private final Set<String> activePayments=new LinkedHashSet<>();
    private final Map<String,BaseHubMission> stock;
    private final Map<String,List<HubMission>> opened;

    @SuppressWarnings("unchecked")
    NexPrivateOffers(SectorAPI sector,String host,CareerTransfers transfers,BiPredicate<String,String> dock,Accept accept) {
        this.sector=sector;this.host=host;this.transfers=transfers;this.dock=dock;this.accept=accept;
        var data=sector.getPersistentData();
        payments=CareerBoard.table(data,"nexOmegaOrders");
        payments.forEach((id,raw)->{if (pending(CoopJson.parseObject(raw).get("state"))) activePayments.add(id);});
        stock=(Map<String,BaseHubMission>)data.computeIfAbsent("coop.nex.omegaStock.v1",unused->new LinkedHashMap<>());
        opened=(Map<String,List<HubMission>>)data.computeIfAbsent("coop.nex.pendingHubPreview.v1",unused->new LinkedHashMap<>());
    }
    private static List<String> ids(Object raw,int limit) {
        if (!(raw instanceof List<?> input) || input.size()>limit) return List.of();
        List<String> out=new ArrayList<>();
        for (var item:input) {
            if (!(item instanceof String text) || text.isBlank() || text.length()>140) return List.of();
            out.add(text);
        }
        return List.copyOf(out);
    }
    void contact(String actor,Map<String,Object> msg) {
        if (msg.get("dockMarket") instanceof String market && market.length()<=200 && msg.get("nexContact") instanceof String person
                && person.length()<=160 && !person.isBlank()) {
            var offered=ids(msg.get("nexContactOffers"),NexMissionWork.IDS.size());
            if (!offered.isEmpty() && NexMissionWork.IDS.containsAll(offered)) {
                seen.put(actor,new Seen(market,person,offered,ids(msg.get("nexOmegaItems"),3),
                        msg.get("nexCoreQuote") instanceof String proof && proof.length()==36 ? proof : ""));return;
            }
        }
        seen.remove(actor);
    }
    private Context context(String actor) {
        var s=seen.get(actor);
        if (s==null || host.equals(actor) || sector.getImportantPeople()==null || sector.getEconomy()==null) return null;
        var person=sector.getImportantPeople().getPerson(s.person());var market=sector.getEconomy().getMarket(s.market());
        if (!NexMissionSite.correctPort(actor,CoopGuestMirrorHandle.current(actor),person,market,sector,dock)
                || !(BaseMissionHub.get(person) instanceof BaseMissionHub hub) || hub.getPerson()!=person
                || person.getMemoryWithoutUpdate().getBoolean(BaseMissionHub.CONTACT_SUSPENDED) || hub.getOfferedMissions()==null) return null;
        var ui=sector.getCampaignUI();
        var dialog=ui==null?null:ui.getCurrentInteractionDialog();
        if (dialog!=null && dialog.getInteractionTarget()!=null && dialog.getInteractionTarget().getActivePerson()==person) return null;
        return new Context(person,hub,s);
    }
    private boolean offered(Context ctx,BaseHubMission m) {
        if (ctx==null || m.getMissionId()==null || !ctx.seen().ids().contains(m.getMissionId()) || m.getPerson()!=ctx.person() || m.getHub()!=ctx.hub()
                || m.getCurrentStage()!=null || m.isMissionCreationAborted() || !ctx.hub().getOfferedMissions().contains(m)) return false;
        if (NativeDeadDrops.REMNANT_ID.equals(m.getMissionId()))
            return NativeDeadDrops.remnant(m) && ctx.person().getMemoryWithoutUpdate().get(NativeDeadDrops.REFERENCE) == m;
        if (NexMissionWork.LOST_SCIENTIST.equals(m.getMissionId()))
            return NexScientistJourney.original(m) && sector.getMemoryWithoutUpdate().get(NexScientistJourney.REF) == m;
        if (NexMissionWork.REMNANT_FRAGMENTS.equals(m.getMissionId()))
            return NexFragmentsField.original(m) && sector.getMemoryWithoutUpdate().get(NexFragmentsField.REF) == m;
        if (NexMissionWork.REMNANT_BRAWL.equals(m.getMissionId()))
            return m instanceof CoopRemnantBrawl battle && battle.original(sector);
        if (NexMissionWork.REMNANT_SALVATION.equals(m.getMissionId()))
            return m instanceof RemnantSalvation salvation && NexSalvationJourney.original(sector,salvation);
        if ("nex_omegaWep".equals(m.getMissionId()) && (m.getClass()!=OmegaWeapons.class || ctx.person().getFaction()==null
                || !Factions.REMNANTS.equals(ctx.person().getFaction().getId()))) return false;
        return m.getMissionId().equals("nex_gbTut") ? sector.getMemoryWithoutUpdate().get("$nex_gbTut_ref")==m
                : ctx.person().getMemoryWithoutUpdate().get("$"+m.getMissionId()+"_ref")==m;
    }
    private String key(BaseHubMission m) { return ids.computeIfAbsent(m,k->UUID.randomUUID().toString()); }
    boolean locked(Object mission) { return stock.containsValue(mission); }
    boolean owns(CareerBoard.Card card) { return card.id().startsWith(PREFIX); }
    private static Map<String,Integer> basket(OmegaWeapons m,List<String> actual,int mask) {
        if (!(NexMissionSite.WEAPONS.get(m) instanceof List<?> weapons) || weapons.isEmpty() || weapons.size()>3 || mask<=0 || mask>=(1<<weapons.size())) return Map.of();
        List<String> remaining=new ArrayList<>(actual);Map<String,Integer> units=new TreeMap<>();
        for (int i=0;i<weapons.size();i++) if ((mask&(1<<i))!=0) {
            if (!(weapons.get(i) instanceof String weapon) || !remaining.remove(weapon)) return Map.of();
            units.merge(weapon,1,Integer::sum);
        }
        return units;
    }
    private static int price(Map<String,Integer> units) {
        float total=0;
        for (var e:units.entrySet()) total+=Global.getSettings().getWeaponSpec(e.getKey()).getBaseValue()*e.getValue();
        total*=OmegaWeapons.COST_MULT;
        return total>0 && total<=100000000 && total==(int)total?(int)total:0;
    }
    List<CareerBoard.Card> cards(String actor) {
        List<CareerBoard.Card> rows=new ArrayList<>();
        for (var e:payments.entrySet()) {
            var r=CoopJson.parseObject(e.getValue());
            if (!actor.equals(r.get("actor"))) continue;
            String state=(String)r.get("state");
            rows.add(CareerBoard.Card.of(PREFIX+"receipt."+e.getKey(),11,r.containsKey("coreQuote")?"余晖 AI 核心订单":"欧米伽武器订单","本人订单 · "+r.get("cost")+" 信用点",actor,"",
                    switch(state) { case "PAY" -> "核对付款";case "REFUND" -> "退款中";case "GOODS" -> "交货中";case "DONE" -> "本人已收货";default -> "原生结果待核对";},e.getValue(),
                    "REVIEW".equals(state) ? List.of(new CareerBoard.Choice("RECHECK","续查本人付款和未到账物品")) : List.of()));
        }
        var ctx=context(actor);if (ctx==null) return rows;
        if (ctx.hub().getOfferedMissions().isEmpty() && !opened.containsKey(ctx.seen().person())) {
            rows.add(CareerBoard.Card.of(PREFIX+"open."+CareerBoard.hash(ctx.seen().person()),10,"查看联系人的当前委托",
                    ctx.person().getNameString(),actor,ctx.seen().market(),"可查询",json(ctx.seen().ids()),List.of(new CareerBoard.Choice("open","查看本人会谈中的委托"))));
        }
        for (var offer:ctx.hub().getOfferedMissions()) if (offer instanceof BaseHubMission m && offered(ctx,m)) {
            List<CareerBoard.Choice> opts=new ArrayList<>();String detail=ctx.person().getNameString();
            if (m instanceof SellAICore) {
                var sale = NexCoreSale.read(m);
                if (stock.containsValue(m) || sale == null || !sale.fingerprint().equals(ctx.seen().coreQuote())) continue;
                opts.add(new CareerBoard.Choice("cores."+sale.fingerprint(), sale.label()));
            } else if (m instanceof OmegaWeapons om) {
                if (stock.containsValue(om)) continue;
                for (int mask=1;mask<8;mask++) {
                    var units=basket(om,ctx.seen().weapons(),mask);int price=price(units);
                    if (price==0) continue;
                    String items=String.join("、",units.entrySet().stream().map(e->Global.getSettings().getWeaponSpec(e.getKey()).getWeaponName()+" × "+e.getValue()).toList());
                    opts.add(new CareerBoard.Choice("buy."+mask+"."+price,items+" · "+price+" 信用点"));
                }
            } else {
                opts.add(new CareerBoard.Choice("accept","以本人身份接取"));
                detail+=" · "+m.getCreditsReward()+" 信用点";
            }
            if (!opts.isEmpty()) rows.add(CareerBoard.Card.of(PREFIX+key(m),10,m instanceof SellAICore?"从余晖联系人购买 AI 核心":m instanceof OmegaWeapons?"欧米伽武器采购":m.getBaseName(),
                    detail,actor,ctx.seen().market(),"原生报价",key(m),opts));
        }
        return rows;
    }
    String execute(String actor,CareerBoard.Card card,String option) {
        if ("RECHECK".equals(option) && card.id().startsWith(PREFIX+"receipt.")) return recheck(actor,card);
        var ctx=context(actor);if (ctx==null) return "联系人或停靠状态已变化";
        if ("open".equals(option) && ctx.hub().getOfferedMissions().isEmpty() && !opened.containsKey(ctx.seen().person())) {
            var mem=ctx.person().getMemoryWithoutUpdate();
            ctx.hub().updateOfferedMissions(null,Map.of(MemKeys.LOCAL,mem,MemKeys.ENTITY,ctx.person().getMarket().getPrimaryEntity().getMemoryWithoutUpdate()));
            opened.put(ctx.seen().person(),new ArrayList<>(ctx.hub().getOfferedMissions()));return "已查询原生委托目录";
        }
        for (var entry:List.copyOf(ctx.hub().getOfferedMissions())) {
            if (!(entry instanceof BaseHubMission m) || !card.id().equals(PREFIX+ids.get(m)) || !offered(ctx,m)) continue;
            if (m instanceof SellAICore) {
                var sale = NexCoreSale.read(m);
                if (sale == null || stock.containsValue(m) || !sale.fingerprint().equals(ctx.seen().coreQuote())
                        || !option.equals("cores."+sale.fingerprint())) break;
                String rep = CoopGuestMilitaryBountyStanding.nativeTerms(m);
                if (rep == null) return "联系人身份尚未就绪";
                String tx = UUID.randomUUID().toString();
                stock.put(tx,m);
                activePayments.add(tx);
                payments.put(tx,json(Map.of("actor",actor,"state","PAY","market",ctx.seen().market(),"person",ctx.seen().person(),
                        "coreQuote",sale.fingerprint(),"cost",sale.credits(),"goods",sale.quantities(),"rep",rep)));
                return "已按当前余晖联系人的报价登记核心订单";
            }
            if (!(m instanceof OmegaWeapons om)) return "accept".equals(option)?accept.run(actor,m,ctx.hub()):"委托选项已变化";
            if (stock.containsValue(om)) break;
            for (int mask=1;mask<8;mask++) {
                var units=basket(om,ctx.seen().weapons(),mask);int cost=price(units);
                if (cost<=0 || !option.equals("buy."+mask+"."+cost)) continue;
                String tx=UUID.randomUUID().toString();stock.put(tx,om);activePayments.add(tx);
                payments.put(tx,json(Map.of("actor",actor,"state","PAY","market",ctx.seen().market(),"person",ctx.seen().person(),
                        "mask",mask,"cost",cost,"goods",units)));return "个人订单已登记";
            }
        }
        return "原生报价已变化";
    }
    private static boolean pending(Object state) { return !Set.of("REVIEW","DONE").contains(state); }
    private void close(String id) {payments.remove(id);stock.remove(id);activePayments.remove(id);}
    private void set(String id,Map<String,Object> r,String state) {
        if ("REVIEW".equals(state) && !"REVIEW".equals(r.get("state"))) r.put("resume",r.get("state"));
        r.put("state",state);payments.put(id,json(r));
        if (pending(state)) activePayments.add(id);
        else activePayments.remove(id);
    }

    private static boolean accepted(BaseHubMission m) {
        return m!=null && m.getCurrentStage()!=null && m.getHub() instanceof BaseMissionHub hub && !hub.getOfferedMissions().contains(m);
    }

    private String recheck(String actor,CareerBoard.Card card) {
        String id=card.id().substring((PREFIX+"receipt.").length());
        String raw=payments.get(id);
        if (raw==null || !cards(actor).contains(card)) return "订单回执已变化";
        var row=CoopJson.parseObject(raw);
        if (!actor.equals(row.get("actor")) || !"REVIEW".equals(row.get("state"))) return "订单回执已变化";
        var m=stock.get(id);
        boolean cores=row.containsKey("coreQuote");
        String prefix=id+(cores?".coreSale.":".omega.");
        int cost=((Number)row.get("cost")).intValue();
        var debit=new CareerTransfers.Effect(prefix+"cost",actor,cores?"CREDITS":"OMEGA_CREDITS","","",-cost);
        var refund=new CareerTransfers.Effect(prefix+"refund",actor,"CREDITS","","",cost);
        var goods=goods(row,actor,prefix,cores);
        String resume=(String)row.get("resume");
        if (transfers.isQueued(refund.id())) resume="REFUND";
        else if ("APPLIED".equals(transfers.status(debit.id())) && (accepted(m)
                || goods.stream().anyMatch(effect->transfers.isQueued(effect.id())))) resume="GOODS";
        else if (m!=null && "REVIEW".equals(transfers.status(debit.id()))) resume="PAY";
        else if (!"REFUND".equals(resume) && !"PAY".equals(resume)) return "缺少原生接单结果或付款凭据，暂保留原订单";
        transfers.recheck(debit);
        transfers.recheck(refund);
        if ("GOODS".equals(resume)) goods.forEach(transfers::recheck);
        set(id,row,resume);
        return "已提交原订单，按逐项交货回执续办";
    }

    private static List<CareerTransfers.Effect> goods(Map<String,Object> row,String actor,String prefix,boolean cores) {
        return ((Map<?,?>)row.get("goods")).entrySet().stream().map(e ->
                new CareerTransfers.Effect(prefix+e.getKey(),actor,cores?"COMMODITY":"WEAPON",(String)e.getKey(),"",((Number)e.getValue()).intValue())).toList();
    }

    void advance() {
        for (var id:List.copyOf(activePayments)) {
            var r=CoopJson.parseObject(payments.get(id));
            try {advance(id,r);} catch (RuntimeException ex) {set(id,r,"REVIEW");CoopLog.warn(getClass(),"Unconfirmed native contact purchase "+id,ex);}
        }
        discard(false);
    }
    private void advance(String id,Map<String,Object> r) {
        var m=stock.get(id); String state=(String)r.get("state"),actor=(String)r.get("actor");
        if ("REVIEW".equals(state) || "DONE".equals(state)) return;
        boolean cores = r.containsKey("coreQuote");
        String prefix = id + (cores ? ".coreSale." : ".omega.");
        int cost=((Number)r.get("cost")).intValue();
        if ("COMMIT".equals(state)) {
            if (!accepted(m)) {set(id,r,"REVIEW");return;}
            set(id,r,"GOODS");state="GOODS";
        }
        if ("GOODS".equals(state)) {
            boolean done=true;
            for (var effect:goods(r,actor,prefix,cores)) {
                transfers.queue(effect);
                String result = transfers.status(effect.id());
                if ("REFUSED".equals(result) || "REVIEW".equals(result)) { set(id,r,"REVIEW"); return; }
                done&="APPLIED".equals(result);
            }
            if (done) {
                if (cores) CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),id,actor,(String)r.get("rep"),true);
                set(id,r,"DONE");
                stock.remove(id);
            }
            return;
        }
        String debit=prefix+"cost";
        var ctx=context(actor);
        boolean valid=m!=null && ctx!=null && offered(ctx,m) && ctx.seen().market().equals(r.get("market")) && ctx.seen().person().equals(r.get("person"));
        if (valid && cores) {
            var sale = NexCoreSale.read(m);
            valid = sale != null && sale.credits() == cost && sale.fingerprint().equals(ctx.seen().coreQuote())
                    && sale.fingerprint().equals(r.get("coreQuote")) && sale.quantities().size()==((Map<?,?>)r.get("goods")).size()
                    && sale.items().stream().allMatch(k -> ((Map<?,?>)r.get("goods")).get(k) instanceof Number n && n.intValue()==1);
        } else if (valid && m instanceof OmegaWeapons omega) {
            var items=basket(omega,ctx.seen().weapons(),((Number)r.get("mask")).intValue());
            valid=price(items)==cost && json(items).equals(json(r.get("goods")));
        }
        if ("PAY".equals(state) && valid) transfers.queue(new CareerTransfers.Effect(debit,actor,cores ? "CREDITS" : "OMEGA_CREDITS","","",-cost));
        else if (!transfers.isQueued(debit)) {close(id);return;}
        else {set(id,r,"REFUND");state="REFUND";}
        String paid=transfers.status(debit);
        if ("REFUSED".equals(paid)) {close(id);return;}
        if ("REVIEW".equals(paid)) {set(id,r,"REVIEW");return;}
        if (!"APPLIED".equals(paid)) return;
        if ("REFUND".equals(state)) {
            var refund=prefix+"refund";transfers.queue(new CareerTransfers.Effect(refund,actor,"CREDITS","","",cost));
            if ("APPLIED".equals(transfers.status(refund))) close(id);
            else if (Set.of("REVIEW","REFUSED").contains(transfers.status(refund))) set(id,r,"REVIEW");
            return;
        }
        if (ctx.hub().getOfferedMissions().stream().filter(off -> m.getMissionId().equals(off.getMissionId())).count() != 1) {set(id,r,"REFUND");return;}
        set(id,r,"COMMIT");ctx.hub().accept(null,null,m.getMissionId());
        if (m.getCurrentStage()!=null && !ctx.hub().getOfferedMissions().contains(m)) set(id,r,"GOODS"); else set(id,r,"REVIEW");
    }

    void clear() { seen.clear();discard(true); }
    private void discard(boolean all) {
        var dialog=sector.getCampaignUI()==null?null:sector.getCampaignUI().getCurrentInteractionDialog();
        for (String person:List.copyOf(opened.keySet())) {
            if (!all && seen.keySet().stream().map(this::context).filter(Objects::nonNull).anyMatch(c->person.equals(c.person().getId()))) continue;
            if (dialog!=null && dialog.getInteractionTarget()!=null && dialog.getInteractionTarget().getActivePerson()!=null
                    && person.equals(dialog.getInteractionTarget().getActivePerson().getId())) continue;
            var rows=opened.get(person);boolean keep=false;
            for (var entry:List.copyOf(rows)) {
                if (!(entry instanceof BaseHubMission m)) continue;
                if (stock.containsValue(m) || CareerContactHulls.reserved(sector,m)) {keep=true;continue;}
                if (m.getCurrentStage()==null && !sector.getIntelManager().hasIntel(m) && !m.isMissionCreationAborted()) {
                    if (m.getHub() instanceof BaseMissionHub h && h.getOfferedMissions()!=null) h.getOfferedMissions().remove(m);
                    m.abort();
                }
                rows.remove(entry);ids.remove(m);
            }
            if (!keep) opened.remove(person);
        }
        ids.keySet().removeIf(m->m.getCurrentStage()!=null || m.isMissionCreationAborted() || !(m.getHub() instanceof BaseMissionHub hub)
                || hub.getOfferedMissions()==null || !hub.getOfferedMissions().contains(m));
    }
}
