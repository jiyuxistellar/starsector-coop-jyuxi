package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.impl.campaign.intel.bar.*;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.*;
import com.fs.starfarer.api.impl.campaign.intel.bases.*;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import coop.campaign.CoopBarSync;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import java.lang.invoke.*;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Only an original offer that still points at a living base at this port can reveal its location. */
final class CareerBaseRumors {
    static final String PREFIX="baseRumor.", CONTACT="PIRATE_RUMOR_CONTACT";
    static final String RECRUIT="recruitPather";
    private static VarHandle intel(Class<?> owner,Class<?> type) {
        try{return MethodHandles.privateLookupIn(owner,MethodHandles.lookup()).findVarHandle(owner,"intel",type);}
        catch(ReflectiveOperationException | RuntimeException e){return null;}
    }
    private static final VarHandle PIRATE=intel(PirateBaseRumorBarEvent.class,PirateBaseIntel.class),
            PATH=intel(LuddicPathBaseBarEvent.class,LuddicPathBaseIntel.class);
    private record Offer(BaseIntelPlugin intel,PortsideBarEvent event,SectorEntityToken station,String kind,long seed,int price) {}
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String,String> visitors=new HashMap<>();
    private final Map<String,String> purchases;
    private final Map<String,BaseIntelPlugin> pins;
    @SuppressWarnings("unchecked")
    CareerBaseRumors(SectorAPI sector,String host,CareerTransfers transfers) {
        this.sector=sector;this.host=host;this.transfers=transfers;
        purchases=CareerBoard.table(sector.getPersistentData(),"baseRumors");
        pins=(Map<String,BaseIntelPlugin>)sector.getPersistentData().computeIfAbsent("coop.career.baseRumorIntel.v1",k->new LinkedHashMap<>());
    }
    static void write(SectorAPI s,Map<String,Object> msg) {
        var dialog=s.getCampaignUI()==null?null:s.getCampaignUI().getCurrentInteractionDialog();
        if(dialog==null || dialog.getInteractionTarget()==null)return;
        if(!(dialog.getPlugin() instanceof BarCMD || dialog.getPlugin() instanceof BarEventDialogPlugin || CoopAcademyVipDelivery.localDock(s)!=null))return;
        var target=dialog.getInteractionTarget();var market=target.getMarket();
        if(market!=null && market.isInEconomy() && market.getPrimaryEntity()==target)msg.put("rumorPort",market.getId());
    }
    void visit(String actor,Map<String,Object> msg) {
        visitors.remove(actor);
        if(msg.get("rumorPort") instanceof String id && !id.isBlank() && id.length()<=200)visitors.put(actor,id);
    }
    private MarketAPI port(String actor) {
        if(!visitors.containsKey(actor))return null;
        var m=sector.getEconomy().getMarket(visitors.get(actor));var fleet=CoopGuestMirrorHandle.current(actor);
        return m!=null && m.isInEconomy() && m.getPrimaryEntity()!=null && m.getPrimaryEntity().getId()!=null
                && fleet!=null && fleet.isAlive() && fleet.getBattle()==null
                && NativeCareerMissions.near(fleet,m.getPrimaryEntity())?m:null;
    }
    private static SectorEntityToken station(BaseIntelPlugin intel) {
        if(intel instanceof PirateBaseIntel base)return base.getEntity();
        if(intel instanceof LuddicPathBaseIntel base)return base.getEntity();
        return null;
    }
    private boolean live(BaseIntelPlugin intel) {
        var t=station(intel);
        return t!=null && t.isAlive() && t.getId()!=null && !t.getId().isBlank() && t.getStarSystem()!=null
                && sector.getEntityById(t.getId())==t && !intel.isEnding() && !intel.isEnded();
    }
    private Map<String,Offer> offers(MarketAPI market) {
        Map<String,Offer> out=new LinkedHashMap<>();
        if(market==null || PortsideBarData.getInstance()==null)return out;
        Set<String> ambiguous=new HashSet<>();
        for(var e:PortsideBarData.getInstance().getEvents()) {
            if(e==null)continue;
            BaseIntelPlugin binding;String kind;int cost;long seed=0;
            if(e.getClass()==PirateBaseRumorBarEvent.class && PIRATE!=null) {
                binding=(BaseIntelPlugin)PIRATE.get(e);kind="pirate";cost=0;
                var source=CoopBarSync.readEventSeed(e);if(source==null)continue;seed=source;
            } else if(e.getClass()==LuddicPathBaseBarEvent.class && PATH!=null) {
                binding=(BaseIntelPlugin)PATH.get(e);kind="pather";cost=LuddicPathBaseBarEvent.COST;
                if(cost<=0)continue;
                var source=CoopBarSync.readEventSeed(e);if(source==null)continue;seed=source;
            } else continue;
            if(!live(binding) || binding.isPlayerVisible() || e.shouldRemoveEvent() || !e.shouldShowAtMarket(market))continue;
            var t=station(binding);String id=CareerBoard.hash(json(List.of(kind,t.getId())));
            if(out.putIfAbsent(id,new Offer(binding,e,t,kind,seed,cost))!=null)ambiguous.add(id);
        }
        ambiguous.forEach(out::remove);return out;
    }
    List<CareerBoard.Card> cards(String actor) {
        var result=new ArrayList<CareerBoard.Card>();
        var market=host.equals(actor)?null:port(actor);
        for(var e:offers(market).entrySet()) {
            if(purchases.containsKey(e.getKey()))continue;
            var o=e.getValue();String title=o.price()==0?"听取海盗基地传闻":"购买左径基地线索";
            var choices = new ArrayList<CareerBoard.Choice>();
            choices.add(new CareerBoard.Choice("ask","向消息人打听"));
            if ("pather".equals(o.kind()) && o.seed() != 0L)
                choices.add(new CareerBoard.Choice(RECRUIT,"花 1 剧情点招募叛逃军官并取得线索"));
            result.add(CareerBoard.Card.of(PREFIX+e.getKey(),5,title,market.getName()+" · "+(o.price()==0?"无需花费":o.price()+" 星币"),
                    actor,market.getId(),"可向酒馆打听",o.kind()+o.price()+"/"+o.seed(),choices));
        }
        for(var e:pins.entrySet()) {
            var intel=e.getValue();if(!live(intel) || !intel.isPlayerVisible())continue;
            var raw=purchases.get(e.getKey());if(raw==null)continue;
            var r=CoopJson.parseObject(raw);if(!"DONE".equals(r.get("phase")))continue;
            var t=station(intel);String title=intel instanceof PirateBaseIntel?"已发现海盗基地":"已发现左径基地";
            result.add(CareerBoard.Card.of(PREFIX+e.getKey(),5,title,t.getStarSystem().getName()+" · "+t.getName(),
                    (String)r.get("actor"),t.getId(),"已获得位置",e.getKey(),List.of()));
        }
        return result;
    }
    String execute(String actor,CareerBoard.Card card,String choice) {
        if(host.equals(actor) || !cards(actor).contains(card) || card.choices().stream().noneMatch(c -> choice.equals(c.id())))
            return "此处已没有这条传闻";
        String id=card.id().substring(PREFIX.length());var m=port(actor);var offer=offers(m).get(id);
        if(offer==null || purchases.containsKey(id))return "线索已变化";
        var row=new LinkedHashMap<String,Object>(Map.of("actor",actor,"market",m.getId(),"phase","PAY","tx",UUID.randomUUID().toString(),
                "price",offer.price(),"seed",offer.seed(),"kind",offer.kind(),"recruit",RECRUIT.equals(choice) ? 1 : 0));
        row.put("portBody",m.getPrimaryEntity().getId());
        pins.put(id,offer.intel());purchases.put(id,json(row));advanceOne(id,row,offer.intel());return "已向消息人询问";
    }
    void advance() {
        for(var e:List.copyOf(pins.entrySet())) {
            var raw=purchases.get(e.getKey());if(raw==null)continue;
            var row=CoopJson.parseObject(raw);
            if("DONE".equals(row.get("phase"))) {
                if(!live(e.getValue())){row.put("phase","CLOSED");purchases.put(e.getKey(),json(row));pins.remove(e.getKey());}
            } else advanceOne(e.getKey(),row,e.getValue());
        }
    }
    private void advanceOne(String id,Map<String,Object> row,BaseIntelPlugin intel) {
        String actor=(String)row.get("actor"),tx=(String)row.get("tx"),market=(String)row.get("market");
        int cost=((Number)row.get("price")).intValue();String phase=(String)row.get("phase");
        boolean recruit = ((Number) row.getOrDefault("recruit", 0)).intValue() == 1;
        var debit = recruit
                ? new CareerTransfers.Effect(tx+".rumor.recruit",actor,NativeStoryPointReceipt.KIND,CoopPatherDefector.STORY,market,-1)
                : cost > 0 ? new CareerTransfers.Effect(tx+".rumor.pay",actor,"CREDITS","","",-cost) : null;
        if("PAY".equals(phase)) {
            if(debit != null) {
                transfers.queue(debit);
                String paid=transfers.status(debit.id());
                if("REFUSED".equals(paid)){pins.remove(id);purchases.remove(id);return;}
                if(!"APPLIED".equals(paid))return;
            }
            var p=sector.getEconomy()==null ? null : sector.getEconomy().getMarket(market);
            var o=p==null || !p.isInEconomy() || p.getPrimaryEntity()==null
                    || row.containsKey("portBody") && !Objects.equals(row.get("portBody"),p.getPrimaryEntity().getId())
                    ? null : offers(p).get(id);
            if(o==null || o.intel()!=intel || o.price()!=cost || !o.kind().equals(row.get("kind"))
                    || ((Number) row.get("seed")).longValue() != o.seed()
                    || recruit && !"pather".equals(o.kind())) {
                refund(debit, recruit, tx, actor, cost);
                pins.remove(id);purchases.remove(id);return;
            }
            row.put("phase","COMMIT");purchases.put(id,json(row));
        }
        if(!live(intel)) {
            refund(debit, recruit, tx, actor, cost);
            pins.remove(id);purchases.remove(id);return;
        }
        if(!intel.isPlayerVisible()) {
            if(intel instanceof PirateBaseIntel b)b.makeKnown();
            if(intel instanceof LuddicPathBaseIntel b)b.makeKnown();
        }
        if(!intel.isPlayerVisible())return;
        if(intel instanceof PirateBaseIntel) {
            String body=json(Map.of("market",market,"seed",row.get("seed")));
            transfers.queue(new CareerTransfers.Effect(tx+".rumor.contact",actor,CONTACT,market,body,1));
        }
        if (recruit) transfers.queue(new CareerTransfers.Effect(tx+".rumor.defector",actor,CoopPatherDefector.AWARD,
                market,json(Map.of("seed", row.get("seed"))),1));
        row.put("phase","DONE");purchases.put(id,json(row));
    }

    private void refund(CareerTransfers.Effect debit, boolean recruit, String tx, String actor, int cost) {
        if (debit != null) transfers.queue(recruit ? NativeStoryPointReceipt.refund(debit)
                : new CareerTransfers.Effect(tx+".rumor.refund",actor,"CREDITS","","",cost));
    }
    static boolean validContact(String id,String market,String payload,int amount) {
        if(amount!=1 || !id.matches("[a-f0-9-]{36}\\.rumor\\.contact") || market.isEmpty() || market.length()>200)return false;
        try {var l=CoopJson.parseObject(payload);return market.equals(l.get("market")) && l.get("seed") instanceof Number;}
        catch(RuntimeException ex){return false;}
    }
    static String contact(CareerTransfers.Effect e,String hash,Map<String,String> receipts) {
        String saved=receipts.get(e.id());
        if(saved!=null){var r=CoopJson.parseObject(saved);return hash.equals(r.get("hash"))?(String)r.get("state"):"REVIEW";}
        var s=Global.getSector();var m=s.getEconomy().getMarket(e.item());if(m==null || !m.isInEconomy())return "WAIT";
        long seed=((Number)CoopJson.parseObject(e.payload()).get("seed")).longValue();
        var rng=new Random(seed+m.getId().hashCode());var gender=rng.nextFloat()>.5f?FullName.Gender.FEMALE:FullName.Gender.MALE;
        var person=s.getFaction(Factions.PIRATES).createRandomPerson(gender,rng);
        person.setPostId(Ranks.POST_MINORCRIMINAL);person.setImportanceAndVoice(PersonImportance.VERY_LOW,rng);person.addTag(Tags.CONTACT_UNDERWORLD);
        receipts.put(e.id(),json(Map.of("hash",hash,"state","REVIEW")));
        ContactIntel.addPotentialContact(person,m,null);
        receipts.put(e.id(),json(Map.of("hash",hash,"state","APPLIED")));return "APPLIED";
    }
}
