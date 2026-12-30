package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.*;
import coop.campaign.CoopPersonalReputation;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import java.lang.invoke.*;
import java.util.*;
import java.util.function.BiPredicate;
import static coop.compat.CoopNexCommandLedger.json;

/** Old comm-relay procurement orders use a different mission and stock trade accounting from hub missions. */
final class CareerLegacyProcurement {
    static final String PREFIX="legacyBuy.", REP="LEGACY_BUY_STANDING";
    private static final class Access {
        private static final MethodHandles.Lookup LOOKUP=lookup();
        private static MethodHandles.Lookup lookup(){try{return MethodHandles.privateLookupIn(ProcurementMissionIntel.class,MethodHandles.lookup());}catch(IllegalAccessException ex){return null;}}
        private static VarHandle field(String name,Class<?> type) {try{return LOOKUP==null?null:LOOKUP.findVarHandle(ProcurementMissionIntel.class,name,type);}
            catch(ReflectiveOperationException ex){return null;}}
        private static final VarHandle MARKET=field("market",MarketAPI.class),PERSON=field("contact",PersonAPI.class),
                GOODS=field("commodity",CommodityOnMarketAPI.class),COUNT=field("quantity",float.class),REWARD=field("baseReward",float.class);
        private static final MethodHandle TRADE=trade();
        private static MethodHandle trade(){try{return LOOKUP==null?null:LOOKUP.findVirtual(ProcurementMissionIntel.class,"applyTradeValueImpact",MethodType.methodType(void.class,float.class));}
            catch(ReflectiveOperationException ex){return null;}}
    }
    private record Terms(MarketAPI market,PersonAPI contact,CommodityOnMarketAPI goods,int count,int reward,float rep) {}
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String,String> dock;
    private final Map<String,String> orders;
    private final Map<String,ProcurementMissionIntel> refs;
    @SuppressWarnings("unchecked")
    CareerLegacyProcurement(SectorAPI s,String host,CareerTransfers transfers,BiPredicate<String,String> dock) {
        sector=s;this.host=host;this.transfers=transfers;this.dock=dock;
        orders=CareerBoard.table(s.getPersistentData(),"legacyProcurement");
        refs=(Map<String,ProcurementMissionIntel>)s.getPersistentData().computeIfAbsent("coop.career.legacyProcurementRefs.v1",k->new LinkedHashMap<>());
    }
    private static Terms terms(ProcurementMissionIntel m) {
        if(m==null || m.getClass()!=ProcurementMissionIntel.class || Access.MARKET==null || Access.PERSON==null || Access.GOODS==null
                || Access.COUNT==null || Access.REWARD==null || Access.TRADE==null)return null;
        var market=(MarketAPI)Access.MARKET.get(m);var person=(PersonAPI)Access.PERSON.get(m);var goods=(CommodityOnMarketAPI)Access.GOODS.get(m);
        float qty=(float)Access.COUNT.get(m),base=(float)Access.REWARD.get(m);
        if(market==null || !market.isInEconomy() || market.getPrimaryEntity()==null || market.getCommDirectory()==null || person==null
                || person.getFaction()==null || NativeKantaParley.Contact.capture(person)==null || goods==null || goods.getMarket()!=market
                || qty!=(int)qty || qty<1 || qty>1000000 || !Float.isFinite(base) || base<1 || base>100000000)return null;
        return new Terms(market,person,goods,(int)qty,(int)base,Math.max(.01f,Math.min(.05f,.01f*base/100000f)));
    }
    private static boolean posted(ProcurementMissionIntel m) {
        var manager=GenericMissionManager.getInstance();
        return m!=null && m.isPosted() && !m.isHidden() && !m.isEnded() && !m.isEnding() && m.getMissionResult()==null
                && m.getPlayerVisibleTimestamp()!=null && manager!=null && manager.getActive().contains(m)
                && !Global.getSector().getScripts().contains(m) && m.getDuration()!=null && closingReason(Global.getSector(),m)==null
                && terms(m)!=null;
    }

    private static String closingReason(SectorAPI sector, ProcurementMissionIntel mission) {
        if (mission == null) return "CANCELLED";
        if (mission.getDuration() != null && mission.getElapsedDays() >= mission.getDuration()) return "FAILED";
        var market = Access.MARKET == null ? null : (MarketAPI) Access.MARKET.get(mission);
        if (market == null || !market.isInEconomy() || sector.getEconomy() == null
                || sector.getEconomy().getMarket(market.getId()) != market) return "CANCELLED";
        if (mission.isAccepted()) {
            var buyer = Access.PERSON == null ? null : (PersonAPI) Access.PERSON.get(mission);
            var directory = market.getCommDirectory();
            var entry = directory == null || buyer == null ? null : directory.getEntryForPerson(buyer);
            if (entry == null || entry.getEntryData() != buyer) return "CANCELLED";
        }
        return null;
    }
    private static String signature(String market,String person,String item,int quantity,int payment) {
        return CareerBoard.hash(json(List.of(market,person,item,quantity,payment)));
    }
    static boolean guestManaged(ProcurementMissionIntel m,List<CareerBoard.Card> visible) {
        var t=terms(m);if(t==null)return false;
        String suffix="."+signature(t.market().getId(),t.contact().getId(),t.goods().getId(),t.count(),t.reward());
        return visible.stream().anyMatch(c->c.id().startsWith(PREFIX) && c.id().endsWith(suffix));
    }
    private boolean at(String actor,ProcurementMissionIntel m,Terms t) {
        var fleet=CoopGuestMirrorHandle.current(actor);
        if(t==null || fleet==null || fleet.getBattle()!=null || !fleet.isAlive() || fleet.isDespawning() || fleet.isInHyperspaceTransition()
                || !m.isAccepted() || m.isEnded() || m.isEnding() || closingReason(sector,m)!=null
                || t.contact().getMemoryWithoutUpdate().get("$mpm_eventRef")!=m
                || !dock.test(actor,t.market().getId()) || !NativeCareerMissions.near(fleet,t.market().getPrimaryEntity()))return false;
        var entry=t.market().getCommDirectory().getEntryForPerson(t.contact());
        return entry!=null && entry.getEntryData()==t.contact()
                && (!t.contact().getFaction().isHostileTo(t.market().getFaction()) || !fleet.isTransponderOn());
    }
    private String key(ProcurementMissionIntel m) {
        for(var e:refs.entrySet())if(e.getValue()==m)return e.getKey();
        String id = UUID.randomUUID().toString();
        refs.put(id, m);
        return id;
    }
    List<CareerBoard.Card> cards(String actor) {
        List<CareerBoard.Card> list=new ArrayList<>();if(host.equals(actor))return list;
        for(var intel:sector.getIntelManager().getIntel(ProcurementMissionIntel.class)){
            if(!(intel instanceof ProcurementMissionIntel m) || !posted(m))continue;
            var t=terms(m);String id=key(m);if(id==null || orders.containsKey(id))continue;
            list.add(CareerBoard.Card.of(PREFIX+id,4,"接取旧式采购委托",t.market().getName()+" · "+t.goods().getCommodity().getName()+" × "+t.count()
                    +"，酬金 "+t.reward(),actor,t.market().getId(),"可接取",id,List.of(new CareerBoard.Choice("take","由本人接单"))));
        }
        for(var e:orders.entrySet()){
            var r=CoopJson.parseObject(e.getValue());if(!actor.equals(r.get("actor")))continue;
            String phase=(String)r.get("phase");if(Set.of("DONE","FAILED","CANCELLED").contains(phase))continue;
            var m=refs.get(e.getKey());var t=terms(m);
            var options="ACTIVE".equals(phase) && at(actor,m,t)?List.of(new CareerBoard.Choice("deliver","交付本人货舱的货物")):List.<CareerBoard.Choice>of();
            String status=switch(phase){case "ACTIVE"->"等待交货";case "PAY"->"等待个人扣货回执";case "REFUND"->"退回已扣货物";default->"贸易结果待核对";};
            String signature=signature((String)r.get("market"),NativeKantaParley.Contact.read((List<?>)r.get("contact")).id(),
                    (String)r.get("item"),((Number)r.get("count")).intValue(),((Number)r.get("reward")).intValue());
            list.add(CareerBoard.Card.of(PREFIX+e.getKey()+"."+signature,4,"向 "+r.get("contactName")+" 交货",r.get("itemName")+" × "+r.get("count")+"，酬金 "+r.get("reward"),
                    actor,(String)r.get("market"),status,phase,options));
        }
        return list;
    }
    String execute(String actor,CareerBoard.Card card,String option) {
        if(host.equals(actor) || !actor.equals(card.owner())){if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","PROCUREMENT_GATE","CHECK","HOLD","NOT_OWNER","","",actor,"","target",coop.presence.Flight.hash("target",card.id()),"sideEffect","NO_EXECUTION");return "该委托属于其他玩家";}
        String id=card.id().substring(PREFIX.length()).split("\\.")[0];var m=refs.get(id);var t=terms(m);
        if(t==null){if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","PROCUREMENT_GATE","CHECK","HOLD","TERMS_CHANGED","","",actor,"","target",coop.presence.Flight.hash("target",card.id()),"sideEffect","NO_EXECUTION");return "原生委托已变化";}
        if(option.equals("take") && posted(m) && !orders.containsKey(id)) {
            var pool=GenericMissionManager.getInstance().getActive();int index=pool.indexOf(m);if(index<0){if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","PROCUREMENT_GATE","CHECK","HOLD","NO_OFFER","","",actor,"","target",coop.presence.Flight.hash("target",card.id()),"sideEffect","NO_EXECUTION");return "报价已失效";}
            var p=NativeKantaParley.Contact.capture(t.contact());var r=new LinkedHashMap<String,Object>();
            r.put("actor",actor);r.put("contact",p.wire());r.put("contactName",t.contact().getNameString());r.put("market",t.market().getId());
            r.put("item",t.goods().getId());r.put("itemName",t.goods().getCommodity().getName());r.put("count",t.count());r.put("reward",t.reward());r.put("rep",Float.toString(t.rep()));
            save(id,r,"STARTING");
            if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","PROCUREMENT","WRITE","INFO","STARTING","","",actor,"","target",coop.presence.Flight.hash("target",card.id()),"sideEffect","ORDER_WRITE","status","STARTING");
            m.setImportant(true);m.setMissionState(BaseMissionIntel.MissionState.ACCEPTED);m.missionAccepted();
            coop.presence.Flight.log("CAREER","PROCUREMENT","RETURN","INFO","NATIVE_ACCEPTED","","",actor,"","target",coop.presence.Flight.hash("target",card.id()));
            m.setHidden(true);pool.set(index,new Clock(id,m));save(id,r,"ACTIVE");
            if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","PROCUREMENT","WRITE","INFO","ACTIVE","","",actor,"","target",coop.presence.Flight.hash("target",card.id()),"sideEffect","ORDER_WRITE","status","ACTIVE");
            return "本人已接取旧式采购委托";
        }
        String raw=orders.get(id);if(raw==null){if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","PROCUREMENT_GATE","CHECK","HOLD","NOT_ACTIVE","","",actor,"","target",coop.presence.Flight.hash("target",card.id()),"sideEffect","NO_EXECUTION");return "委托未接取";}var r=CoopJson.parseObject(raw);
        if(!option.equals("deliver") || !actor.equals(r.get("actor")) || !"ACTIVE".equals(r.get("phase")) || !at(actor,m,t)){if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","PROCUREMENT_GATE","CHECK","HOLD","DELIVERY_CONDITIONS","","",actor,"","target",coop.presence.Flight.hash("target",card.id()),"sideEffect","NO_EXECUTION");return "发布人或交货条件已变化";}
        r.put("tx",UUID.randomUUID().toString());r.put("portDebit",1);
        save(id,r,"PAY");
            if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","PROCUREMENT","WRITE","INFO","PAY",r.get("tx") instanceof String tx?tx:"","",actor,"","target",coop.presence.Flight.hash("target",card.id()),"sideEffect","ORDER_WRITE","status","PAY");
            advanceOne(id,r,m);return "正在核对本人的采购货物";
    }
    boolean locked(Object m) {
        for(var e:refs.entrySet())if(e.getValue()==m && orders.containsKey(e.getKey()))return true;
        return false;
    }
    private void save(String id,Map<String,Object> r,String phase) {r.put("phase",phase);orders.put(id,json(r));}
    private static final class Clock implements EveryFrameScript {
        private final String id;private final ProcurementMissionIntel mission;
        Clock(String id,ProcurementMissionIntel m){this.id=id;mission=m;}
        public boolean runWhilePaused(){return false;}
        public boolean isDone(){return mission.isDone();}
        public void advance(float amount) {
            if(mission.isEnding() || mission.isEnded()){mission.advance(amount);return;}
            SectorAPI s=Global.getSector();var log=CareerBoard.table(s.getPersistentData(),"legacyProcurement");String raw=log.get(id);if(raw==null)return;
            var r=CoopJson.parseObject(raw);String phase=(String)r.get("phase");if(!Set.of("ACTIVE","PAY","REFUND").contains(phase))return;
            mission.setElapsedDays(mission.getElapsedDays()+s.getClock().convertToDays(amount));
            String reason = closingReason(s, mission);
            if (reason == null) return;
            if ("ACTIVE".equals(phase)) end(s, id, r, mission, reason);
            else if (!r.containsKey("expired")) {
                r.put("phase", "REFUND");
                r.put("expired", "FAILED".equals(reason) ? 1 : 0);
                log.put(id, json(r));
            }
        }
    }
    void advance() {
        for(var e:List.copyOf(orders.entrySet())){
            var r=CoopJson.parseObject(e.getValue());
            var mission = refs.get(e.getKey());
            if ("ACTIVE".equals(r.get("phase"))) {
                String reason = closingReason(sector, mission);
                if (reason != null) end(sector, e.getKey(), r, mission, reason);
            } else if (Set.of("PAY","REFUND","COMMIT","PAYOUT").contains(r.get("phase"))) advanceOne(e.getKey(),r,mission);
        }
    }
    private void advanceOne(String id,Map<String,Object> r,ProcurementMissionIntel m) {
        String actor=(String)r.get("actor"),tx=(String)r.get("tx"),item=(String)r.get("item"),cost=tx+".pay";
        int count=((Number)r.get("count")).intValue();String phase=(String)r.get("phase");
        if(phase.equals("COMMIT")){save(id,r,"REVIEW");return;}
        if(phase.equals("PAYOUT")){end(sector,id,r,m,"DONE");return;}
        String reason = closingReason(sector, m);
        if (reason != null && !r.containsKey("expired")) {
            r.put("expired", "FAILED".equals(reason) ? 1 : 0);
            phase = "REFUND";
            save(id, r, phase);
        }
        var t=terms(m);boolean valid=t!=null && t.count()==count && t.goods().getId().equals(item) && t.market().getId().equals(r.get("market"))
                && t.reward()==((Number)r.get("reward")).intValue() && at(actor,m,t);
        if(phase.equals("PAY") && !transfers.isQueued(cost)) {
            if(!valid){save(id,r,"ACTIVE");return;}
            boolean portDebit = ((Number)r.getOrDefault("portDebit",0)).intValue() == 1;
            transfers.queue(new CareerTransfers.Effect(cost,actor,portDebit ? NativeProcurementHandoff.DEBIT : "COMMODITY",
                    item,portDebit ? (String)r.get("market") : "",-count));
        }
        String paid=transfers.status(cost);
        if(phase.equals("REFUND") || !valid) {
            if(!phase.equals("REFUND"))save(id,r,"REFUND");
            if(transfers.isQueued(cost) && !Set.of("APPLIED","REFUSED").contains(paid))return;
            if(paid.equals("APPLIED")) {
                var refund = new CareerTransfers.Effect(tx + ".refund", actor, "COMMODITY", item, "", count);
                transfers.queue(refund);
                String refunded = transfers.status(refund.id());
                if (!"APPLIED".equals(refunded)) {
                    if (Set.of("REFUSED", "REVIEW").contains(refunded)) save(id, r, "REVIEW");
                    return;
                }
            }
            if(r.containsKey("expired"))end(sector,id,r,m,((Number)r.get("expired")).intValue()==1?"FAILED":"CANCELLED");
            else save(id,r,"ACTIVE");
            return;
        }
        if(paid.equals("REFUSED")){save(id,r,"ACTIVE");return;}
        if(!paid.equals("APPLIED"))return;
        save(id,r,"COMMIT");
        try{Access.TRADE.invokeExact(m,(float)t.reward());}
        catch(Throwable ex){if(ex instanceof Error fatal && !(ex instanceof LinkageError))throw fatal;save(id,r,"REVIEW");coop.util.CoopLog.warn(getClass(),"Unconfirmed trade at "+t.market().getId(),ex);return;}
        save(id,r,"PAYOUT");end(sector,id,r,m,"DONE");
    }
    private static void end(SectorAPI s,String id,Map<String,Object> r,ProcurementMissionIntel m,String outcome) {
        boolean ok=outcome.equals("DONE");String actor=(String)r.get("actor");
        if(ok)CareerTransfers.queue(s.getPersistentData(),new CareerTransfers.Effect(id+".buy.credits",actor,"CREDITS","","",((Number)r.get("reward")).intValue()));
        if(!outcome.equals("CANCELLED"))for(String who:List.of("faction","person")) {
            var payload=json(Map.of("contact",r.get("contact"),"market",r.get("market"),"delta",r.get("rep")));
            CareerTransfers.queue(s.getPersistentData(),new CareerTransfers.Effect(id+".buy."+who,actor,REP,who,payload,ok?1:-1));
        }
        if(m!=null && !m.isEnded() && !m.isEnding()){
            m.setMissionResult(new BaseMissionIntel.MissionResult(0,null));m.getMissionResult().custom="coop.legacyBuy/"+id;
            m.setMissionState(ok?BaseMissionIntel.MissionState.COMPLETED:BaseMissionIntel.MissionState.FAILED);m.endMission();
        }
        r.put("phase",outcome);CareerBoard.table(s.getPersistentData(),"legacyProcurement").put(id,json(r));
    }
    static boolean validRep(String id,String kind,String payload,int delta) {
        if(!Set.of("faction","person").contains(kind) || !id.matches("[a-f0-9-]{36}\\.buy\\."+kind) || Math.abs(delta)!=1)return false;
        try {var p=CoopJson.parseObject(payload);float amount=Float.parseFloat((String)p.get("delta"));
            return amount>=.01f && amount<=.05f && p.get("market") instanceof String market && !market.isBlank()
                    && market.length()<=200 && NativeKantaParley.Contact.read((List<?>)p.get("contact"))!=null;
        }catch(RuntimeException invalid){return false;}
    }
    static String applyRep(CareerTransfers.Effect e,String hash) {
        var s=Global.getSector();var r=CoopJson.parseObject(e.payload());var issuer=NativeKantaParley.Contact.read((List<?>)r.get("contact"));
        float delta=e.quantity()*Float.parseFloat((String)r.get("delta"));var limit=delta>0?RepLevel.WELCOMING:RepLevel.INHOSPITABLE;
        if(e.item().equals("faction"))return CoopPersonalReputation.applyFaction(s,e.player(),e.id(),hash,issuer.faction(),delta,limit);
        var market=s.getEconomy().getMarket((String)r.get("market"));
        var person=s.getImportantPeople().getPerson(issuer.id());
        if(person==null && market!=null){
            var directory=market.getCommDirectory();
            if(directory!=null)for(var entry:directory.getEntriesCopy())if(entry.getEntryData() instanceof PersonAPI local && issuer.id().equals(local.getId())){person=local;break;}
        }
        if(person==null && market!=null){
            person=issuer.mirror();person.setMarket(market);s.getImportantPeople().addPerson(person);
        }
        if(person==null || !issuer.faction().equals(person.getFaction().getId()))return "WAIT";
        return CoopPersonalReputation.applyPerson(s,e.player(),e.id(),hash,person,delta,limit);
    }
}
