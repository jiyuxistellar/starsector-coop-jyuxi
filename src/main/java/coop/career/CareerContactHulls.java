package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.missions.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.*;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.util.Misc;
import coop.rewards.CoopSharedRewardService;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopShipLoadout;
import coop.net.CoopJson;
import coop.util.CoopLog;
import java.lang.invoke.*;
import java.util.*;
import java.util.function.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Uses the stock contact's rolled member and price. All contributors use the regular order ledger. */
final class CareerContactHulls {
    static final String MARINE_PROOF="HIJACK_MARINES";
    static final String PREFIX="contactHull.", ITEM="contactHullOrder.";
    private static final Map<String,String> REFS=Map.ofEntries(
            Map.entry("sShip","$sShip_ref"), Map.entry("nex_sShipRem","$sShip_ref"), Map.entry("hmdf","$hmdf_ref"),
            Map.entry("hijack","$hijack_ref"), Map.entry("cpc","$cpc_ref"), Map.entry("nex_cpcRem","$cpc_ref"),
            Map.entry("psb","$psb_ref"), Map.entry("nex_msb","$nex_msb_ref"), Map.entry("ssat",NativeSpySatDeployment.REFERENCE),
            Map.entry("rdsm","$rdsm_ref"), Map.entry("rsom","$rsom_ref"));
    private final SectorAPI sector;
    private final String host;
    final CareerContactProduction production;
    private final CareerOrders orders;
    private final CareerTransfers transfers;
    private final BiPredicate<String,String> dock;
    private final Supplier<Map<String,String>> room;
    private final CareerBarMarketOffers bar;
    private final BarCommodityPurchases commodityPurchases;
    private final Map<String,Visit> visits=new HashMap<>();
    private final IdentityHashMap<BaseHubMission,String> previews=new IdentityHashMap<>();
    private final Map<String,BaseHubMission> pins;
    private final Map<String,String> receipts;
    private final Map<String,List<HubMission>> generated;
    private record Visit(String market,String person,List<String> offers,String production,Map<CareerContactMissions,String> missions){}
    private record Quote(FleetMemberAPI member,int price,int marines,String label,String payload){
        String proof(){return CareerBoard.hash(json(List.of(member.getId(),price,marines,payload)));}
    }
    private record Contact(PersonAPI person,BaseMissionHub hub,Visit visit){}
    private record Fields(VarHandle member,VarHandle price){
        static Fields read(Class<?> cls){
            try {var lookup=MethodHandles.privateLookupIn(cls,MethodHandles.lookup());
                return new Fields(lookup.findVarHandle(cls,"member",FleetMemberAPI.class),lookup.findVarHandle(cls,"price",int.class));
            }catch(ReflectiveOperationException unavailable){return null;}
        }
    }
    private static final Fields SURPLUS=Fields.read(SurplusShipHull.class), FREIGHTER=Fields.read(HandMeDownFreighter.class), HIJACK=Fields.read(HijackingMission.class);
    private static final VarHandle MARINES=marineField();
    private static VarHandle marineField(){
        try{return MethodHandles.privateLookupIn(HijackingMission.class,MethodHandles.lookup()).findVarHandle(HijackingMission.class,"marines",int.class);}
        catch(ReflectiveOperationException unsupported){return null;}
    }
    static boolean marineProof(String id,String item,String payload,int qty){
        return id.matches("[a-f0-9-]{36}\\.hijack\\.marines") && item.isEmpty() && payload.isEmpty() && qty>0 && qty<=100000;
    }
    @SuppressWarnings("unchecked")
    CareerContactHulls(SectorAPI sector,String host,CareerOrders orders,CareerTransfers transfers,BiPredicate<String,String> dock,Supplier<Map<String,String>> room){
        this.sector=sector;this.host=host;this.orders=orders;this.transfers=transfers;this.dock=dock;this.room=room;
        production=new CareerContactProduction(sector,orders,transfers);
        bar=new CareerBarMarketOffers(sector,host,dock);
        commodityPurchases = new BarCommodityPurchases(sector, host, transfers);
        var data=sector.getPersistentData();
        pins=(Map<String,BaseHubMission>)data.computeIfAbsent("coop.contactHulls.pins.v1",ignored->new LinkedHashMap<>());
        receipts=CareerBoard.table(data,"contactHullReceipts");
        generated=(Map<String,List<HubMission>>)data.computeIfAbsent("coop.contactHulls.opened.v1",ignored->new LinkedHashMap<>());
    }
    static boolean supported(BaseHubMission m){
        return CareerContactMissions.of(m)!=null || m instanceof ContactProduction.Stock && Set.of("cpc","nex_cpcRem").contains(m.getMissionId()) || "hijack".equals(m.getMissionId()) && m.getClass()==HijackingMission.class || "sShip".equals(m.getMissionId()) && m.getClass()==SurplusShipHull.class ||
                "hmdf".equals(m.getMissionId()) && m.getClass()==HandMeDownFreighter.class ||
                "nex_sShipRem".equals(m.getMissionId()) && m.getClass().getName().equals("exerelin.campaign.intel.missions.remnant.RemnantSurplusShipHull");
    }
    static boolean saleStillAllowed(BaseHubMission mission,MarketAPI market) {
        if (market==null || !market.isInEconomy()) return false;
        if (mission.getClass()==HijackingMission.class) return !market.isPlayerOwned();
        return mission.getClass()!=SurplusShipHull.class || !market.isPlayerOwned() && (market.getSize()>=7 || Misc.isMilitary(market));
    }
    private static Quote quote(BaseHubMission m){
        if(!supported(m) || m instanceof ContactProduction.Stock || CareerContactMissions.of(m)!=null)return null;
        var fields=m instanceof HijackingMission?HIJACK:m instanceof HandMeDownFreighter?FREIGHTER:SURPLUS;
        if(fields==null)return null;
        var member=(FleetMemberAPI)fields.member.get(m);int cost=(int)fields.price.get(m);
        if(member==null || member.getId()==null || member.getId().isBlank() || member.isFighterWing() || member.getHullSpec()==null
                || member.getVariant()==null || member.getStatus()==null || member.getRepairTracker()==null || cost<=0 || cost>100_000_000)return null;
        String wire=CoopSharedRewardService.encodeCareerShip(member);
        if(wire.isBlank() || wire.length()>24000)return null;
        int marines=0;
        if(m instanceof HijackingMission){
            if(MARINES==null)return null;
            marines=(int)MARINES.get(m);
            if(marines<=0 || marines>100000)return null;
        }
        return new Quote(member,cost,marines,member.getHullSpec().getHullNameWithDashClass(),wire);
    }
    static String barQuote(BaseHubMission mission) {
        var quote=quote(mission);
        if (quote==null) return null;
        var ship=quote.member();
        String fit=CareerBoard.hash(json(List.of(CoopShipLoadout.capture(ship.getVariant()),
                new TreeSet<>(ship.getVariant().getSMods()).stream().toList(),
                Float.toHexString(ship.getStatus().getHullFraction()),Float.toHexString(ship.getRepairTracker().getCR()))));
        // Each engine allocates a member ID independently while previewing. That ID is pinned only on the authority.
        return json(Map.of("hull",ship.getHullSpec().getHullId(),"cost",quote.price(),"marines",quote.marines(),"fit",fit));
    }
    private static Visit local(SectorAPI sector){
        var ui=sector.getCampaignUI();var dialog=ui==null?null:ui.getCurrentInteractionDialog();
        var site=dialog==null?null:dialog.getInteractionTarget(); var person=site==null?null:site.getActivePerson();
        if(person==null || person.getId()==null || person.getMarket()==null || person.getMarket()!=site.getMarket()
                || !(BaseMissionHub.get(person) instanceof BaseMissionHub hub) || hub.getPerson()!=person || hub.getOfferedMissions()==null)return null;
        var ids=hub.getOfferedMissions().stream().filter(m->m instanceof BaseHubMission b && supported(b) && !barOnly(b))
                .map(HubMission::getMissionId).distinct().toList();
        var selected=person.getMemoryWithoutUpdate().get("$cpc_ref");
        String manifest=selected instanceof ContactProduction.Stock stock && stock.selected()!=null?stock.selected().wire():"";
        var missions=new EnumMap<CareerContactMissions,String>(CareerContactMissions.class);
        for (var type:CareerContactMissions.values()) {
            if (type.barOnly()) continue;
            if (contactReference(sector, person, type.spec) instanceof BaseHubMission mission
                    && hub.getOfferedMissions().contains(mission)) {
                String proof=type.proof(mission);
                if(proof!=null)missions.put(type,proof);
            }
        }
        return ids.isEmpty()?null:new Visit(site.getMarket().getId(),person.getId(),ids,manifest,missions);
    }
    static void advertise(SectorAPI sector,Map<String,Object> message){
        CareerBarMarketOffers.advertise(sector,message);
        Visit visit=local(sector);
        if(visit!=null){
            message.put("contactHulls",List.of(visit.person,visit.offers));
            if(!visit.production.isEmpty())message.put("contactProduction",visit.production);
            visit.missions.forEach((type,proof)->message.put(type.report,proof));
        }
    }
    void observe(String actor,Map<String,Object> message){
        bar.observe(actor,message);
        visits.remove(actor);
        if(!(message.get("dockMarket") instanceof String market) || !(message.get("contactHulls") instanceof List<?> row) || row.size()!=2
                || !(row.get(0) instanceof String person) || person.isBlank() || person.length()>160 || !(row.get(1) instanceof List<?> ids)
                || ids.isEmpty() || ids.size()>REFS.size() || !REFS.keySet().containsAll(ids))return;
        String production=message.get("contactProduction") instanceof String s && ContactProduction.Selection.parse(s)!=null?s:"";
        var missions=new EnumMap<CareerContactMissions,String>(CareerContactMissions.class);
        for(var type:CareerContactMissions.values()) if(!type.barOnly() && message.get(type.report) instanceof String s && s.matches("[a-f0-9-]{36}"))
            missions.put(type,s);
        visits.put(actor,new Visit(market,person,ids.stream().map(String.class::cast).toList(),production,missions));
    }
    private Contact context(String actor){
        var visit=host.equals(actor)?local(sector):visits.get(actor);
        if(visit==null || !dock.test(actor,visit.market) || sector.getImportantPeople()==null || sector.getEconomy()==null)return null;
        var market=sector.getEconomy().getMarket(visit.market);
        var person=sector.getImportantPeople().getPerson(visit.person);
        if(person==null && market!=null)person=market.getPeopleCopy().stream().filter(p->visit.person.equals(p.getId())).findFirst().orElse(null);
        if(market==null || !market.isInEconomy() || person==null || person.getMarket()!=market || !market.getPeopleCopy().contains(person)
                || person.getMemoryWithoutUpdate().getBoolean(BaseMissionHub.CONTACT_SUSPENDED)
                || !(BaseMissionHub.get(person) instanceof BaseMissionHub hub) || hub.getPerson()!=person || hub.getOfferedMissions()==null)return null;
        if(!host.equals(actor) && !NativeCareerMissions.near(CoopGuestMirrorHandle.current(actor),market.getPrimaryEntity()))return null;
        return new Contact(person,hub,visit);
    }
    private boolean active(BaseHubMission m){
        if(m==null || !supported(m) || barOnly(m) || m.getPerson()==null || !(m.getHub() instanceof BaseMissionHub hub) || hub.getPerson()!=m.getPerson()
                || m.getCurrentStage()!=null || m.isMissionCreationAborted() || m.getPerson().getMarket()==null
                || contactReference(sector, m.getPerson(), m.getMissionId())!=m || hub.getOfferedMissions()==null)return false;
        if (m.getClass()==HijackingMission.class && !saleStillAllowed(m,m.getPerson().getMarket())) return false;
        if (m instanceof SurplusShipHull) {
            var seller=m.getPerson();
            var market=seller.getMarket();
            if (!saleStillAllowed(m,market) || !market.getPeopleCopy().contains(seller)
                    || seller.getMemoryWithoutUpdate().getBoolean(BaseMissionHub.CONTACT_SUSPENDED)) return false;
        }
        return hub.getOfferedMissions().contains(m) && hub.getOfferedMissions().stream().filter(other->m.getMissionId().equals(other.getMissionId())).count()==1;
    }
    boolean locked(Object mission){return pins.containsValue(mission) || production.reserved(mission);}
    static boolean reserved(SectorAPI sector,Object mission){
        return sector.getPersistentData().get("coop.contactProduction.pins.v1") instanceof Map<?,?> batch && batch.containsValue(mission) || sector.getPersistentData().get("coop.contactHulls.pins.v1") instanceof Map<?,?> stock && stock.containsValue(mission);
    }
    private boolean reservedByAnotherContactOrder(HubMission mission){
        // The optional Nex ledger can reserve another offer from this same generated contact page.
        return sector.getPersistentData().get("coop.nex.omegaStock.v1") instanceof Map<?,?> stock && stock.containsValue(mission);
    }
    static Object dialogOffer(InteractionDialogAPI dialog,String missionId){
        if(missionId==null || !REFS.containsKey(missionId) || dialog.getInteractionTarget()==null)return null;
        var person=dialog.getInteractionTarget().getActivePerson();
        if(person==null)return null;
        var value=contactReference(com.fs.starfarer.api.Global.getSector(),person,missionId);
        return value instanceof BaseHubMission m && supported(m) && m.getPerson()==person && missionId.equals(m.getMissionId())?m:null;
    }
    private static Object contactReference(SectorAPI sector, PersonAPI person, String missionId) {
        var contact = CareerContactMissions.bySpec(missionId);
        if (contact != null && contact.globalReference())
            return sector == null ? null : sector.getMemoryWithoutUpdate().get(REFS.get(missionId));
        return person.getMemoryWithoutUpdate().get(REFS.get(missionId));
    }
    private static boolean barOnly(BaseHubMission mission) {
        var type=CareerContactMissions.bySpec(mission.getMissionId());
        return type!=null && type.barOnly();
    }
    List<CareerBoard.Card> cards(String actor){
        var rows=new ArrayList<>(commodityPurchases.cards(actor));
        var offer=bar.report(actor);
        if (bar.available(actor,offer)) {
            var type=offer.contactMission();
            if (type!=null) {
                rows.add(contactMissionCard(type,offer.id(),actor,offer.market(),CareerBarMarketOffers.basis(offer),offer.quote()));
            } else if (offer.commodities()) {
                if (commodityPurchases.available(offer)) {
                    boolean remote = offer.remoteCommodity() != null;
                    var choice = remote ? new CareerBoard.Choice("ACCEPT_REMOTE", "接取异地报价，到港后付款")
                            : new CareerBoard.Choice("BUY", "用本人货款购买");
                    rows.add(CareerBoard.Card.of(offer.id(), 6, remote ? "酒馆异地低价货物" : "酒馆低价货物",
                            CareerBarMarketOffers.basis(offer), actor, offer.market(), remote ? "可接取" : "可购买",
                            CareerBoard.hash(offer.quote()), List.of(choice)));
                }
            } else {
                rows.add(CareerBoard.Card.of(offer.id(),6,offer.production()?"酒馆定制生产":"酒馆舰体报价",
                        CareerBarMarketOffers.basis(offer),actor,offer.market(),"可认购",CareerBoard.hash(offer.quote()),recipients(actor)));
            }
        }
        var ctx=context(actor);if(ctx==null)return rows;
        if(ctx.hub.getOfferedMissions().isEmpty() && !generated.containsKey(ctx.visit.person)){
            rows.add(CareerBoard.Card.of(PREFIX+"open."+CareerBoard.hash(ctx.visit.person),6,"查看联系人的舰船报价",ctx.person.getNameString(),
                    actor,ctx.visit.market,"可查询",json(ctx.visit.offers),List.of(new CareerBoard.Choice("OPEN","查询原单舰体"))));
        }
        for(var entry:ctx.hub.getOfferedMissions()){
            if(!(entry instanceof BaseHubMission m) || !active(m) || locked(m) || !ctx.visit.offers.contains(m.getMissionId()))continue;
            var type=CareerContactMissions.of(m);
            if(type!=null) {
                String proof=type.proof(m);
                if (proof!=null && proof.equals(ctx.visit.missions.get(type))) {
                    String key=previews.computeIfAbsent(m,unused->UUID.randomUUID().toString());
                    rows.add(contactMissionCard(type,PREFIX+key,actor,ctx.visit.market,type.detail(m),proof));
                }
                continue;
            }
            if(m instanceof ContactProduction.Stock stock){
                var spec=ContactProduction.Selection.parse(ctx.visit.production);
                if(spec==null || ContactProduction.verify(sector,stock,spec)==null)continue;
                String key=previews.computeIfAbsent(m,unused->UUID.randomUUID().toString());
                rows.add(CareerBoard.Card.of(PREFIX+key,6,"联系人定制生产",ctx.person.getNameString()+" · "+spec.products().size()+" 种货物 · "+spec.price()+" 信用点",actor,ctx.visit.market,
                        "待确认生产清单",CareerBoard.hash(spec.wire()),recipients(actor)));
                continue;
            }
            Quote q=quote(m); if(q==null)continue;
            String key=previews.computeIfAbsent(m,unused->UUID.randomUUID().toString());
            rows.add(CareerBoard.Card.of(PREFIX+key,6,q.label,ctx.person.getNameString()+" · 原舰售价 "+q.price+" 信用点"+(q.marines>0?" · 发起人须有 "+q.marines+" 名陆战队员":""),actor,ctx.visit.market,
                    "原生舰船报价",q.proof(),recipients(actor)));
        }
        return rows;
    }
    private static CareerBoard.Card contactMissionCard(CareerContactMissions type,String id,String actor,String market,String detail,String proof) {
        return CareerBoard.Card.of(id,5,type.title,detail,actor,market,"可接取",proof,
                List.of(new CareerBoard.Choice(type.choice,"接下"+type.title)));
    }
    private List<CareerBoard.Choice> recipients(String actor) {
        return room.get().entrySet().stream().map(e->new CareerBoard.Choice("FOR."+CareerBoard.hash(e.getKey()),
                "开放认购，由"+(actor.equals(e.getKey())?"本人":e.getValue())+"领取")).toList();
    }
    String execute(String actor,CareerBoard.Card card,String choice){
        if (commodityPurchases.handles(card)) return commodityPurchases.recheck(actor, card, choice);
        if (card.id().startsWith(CareerBarMarketOffers.PREFIX)) return reserveBar(actor,card,choice);
        var ctx=context(actor);
        if(ctx==null || !actor.equals(card.owner()) || !cards(actor).contains(card))return "联系人或报价已变化";
        if(choice.equals("OPEN") && card.id().startsWith(PREFIX+"open.") && ctx.hub.getOfferedMissions().isEmpty()){
            var mem=ctx.person.getMemoryWithoutUpdate();
            ctx.hub.updateOfferedMissions(null,Map.of(MemKeys.LOCAL,mem,MemKeys.ENTITY,ctx.person.getMarket().getPrimaryEntity().getMemoryWithoutUpdate()));
            generated.put(ctx.visit.person,new ArrayList<>(ctx.hub.getOfferedMissions()));return "已读取联系人当前报价";
        }
        for(var raw:ctx.hub.getOfferedMissions())if(raw instanceof BaseHubMission m && active(m) && !locked(m)
                && card.id().equals(PREFIX+previews.get(m))){
            var type=CareerContactMissions.of(m);
            if (type!=null) return acceptContactMission(actor,choice,m,null,type);
            String recipient=recipient(choice);
            if(recipient==null)return "接收人已离开";
            if(m instanceof ContactProduction.Stock)return production.reserve(actor,recipient,m,ContactProduction.Selection.parse(ctx.visit.production),ctx.visit.market);
            return reserveHull(actor,recipient,ctx.visit.market,m,null);
        }
        return "该舰已经售出或有其他人认购";
    }
    private String recipient(String choice) {
        return room.get().keySet().stream().filter(id->choice.equals("FOR."+CareerBoard.hash(id))).findFirst().orElse(null);
    }
    private String reserveBar(String actor,CareerBoard.Card card,String choice) {
        if (!actor.equals(card.owner()) || !cards(actor).contains(card) || card.choices().stream().noneMatch(c->choice.equals(c.id())))
            return "港口、酒馆或原生报价已变化";
        var report=bar.report(actor);
        if (report==null || !card.id().equals(report.id())) return "接收人或酒馆报价已变化";
        var contactMission=report.contactMission();
        String recipient=report.commodities() || contactMission!=null?actor:recipient(choice);
        if (recipient==null) return "接收人或酒馆报价已变化";
        var stock=bar.resolve(actor,report);
        if (stock==null) return "原生酒馆报价已变化或正在使用，请重新查看";
        try {
            if (contactMission!=null) return acceptContactMission(actor,choice,stock.mission(),stock,contactMission);
            if (report.commodities()) return commodityPurchases.reserve(actor, report, stock);
            return report.production()
                    ? production.reserve(actor,recipient,stock.mission(),ContactProduction.Selection.parse(report.quote()),report.market(),stock)
                    : reserveHull(actor,recipient,report.market(),stock.mission(),stock);
        } finally {
            if (contactMission==null || stock.mission().getCurrentStage()==null) stock.abortIfGenerated();
        }
    }

    private String acceptContactMission(String actor,String choice,BaseHubMission mission,CareerBarMarketOffers.Stock stock,CareerContactMissions type) {
        if (!type.choice.equals(choice) || type.proof(mission)==null) return "原委托已变化";
        try {
            if (stock==null) ((BaseMissionHub)mission.getHub()).accept(null,null,mission.getMissionId());
            else mission.accept(null,null);
            if (!type.started(sector,mission) || !NativeCareerMissions.registerContactMission(sector,mission,actor))
                return "原委托接取待核对";
            if (mission instanceof SpySatDeployment spy && !host.equals(actor)
                    && !NativeSpySatDeployment.assign(sector,NativeCareerMissions.savedIdentity(sector,mission),spy,actor))
                return "原委托的报酬待核对";
            if (stock!=null) CareerBarMarketOffers.finishContactMission(stock);
            return "已接下"+type.title;
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(CareerContactHulls.class,"Could not finish original contact mission acceptance",failure);
            return "原委托接取待核对";
        }
    }
    private String reserveHull(String actor,String recipient,String market,BaseHubMission mission,CareerBarMarketOffers.Stock stock) {
        var quote=quote(mission);
        String rep=CoopGuestMilitaryBountyStanding.nativeTerms(mission);
        if (quote==null || rep==null) return "舰体或联系人身份已经变化";
        String key=previews.computeIfAbsent(mission,unused->UUID.randomUUID().toString());
        var order=orders.open(market,"SHIP",ITEM+key,quote.label,1,quote.price,actor,Map.of(recipient,1),sector.getClock().getTimestamp());
        if (stock!=null) CareerBarMarketOffers.hold(sector,order.id(),stock);
        pins.put(order.id(),mission);
        receipts.put(order.id(),json(Map.of("state","HELD","proof",quote.proof(),"ship",quote.payload,"member",quote.member.getId(),"rep",rep)));
        return "原单舰体已保留，房间成员可以分别出资";
    }
    static boolean handles(CareerOrders.Order order){return order.type().equals("SHIP") && order.item().startsWith(ITEM);}
    // A partially restored native acceptance must remain reserved until its receipt is readable.
    private Map<String,Object> receipt(String id){
        String saved=receipts.get(id);
        if(saved==null)return null;
        try {
            var row=CoopJson.parseObject(saved);
            for(String field:List.of("state","proof","member","ship","rep"))
                if(!(row.get(field) instanceof String value) || value.isBlank())return null;
            return Set.of("HELD","ACCEPTING","ACCEPTED").contains(row.get("state")) ? row : null;
        } catch(IllegalArgumentException invalid) {
            return null;
        }
    }
    CareerOrders.Manifest purchase(CareerOrders.Order order){
        var m=pins.get(order.id());var r=receipt(order.id());
        if(m==null || r==null)throw new CareerOrders.UncertainPurchase(null);
        var bar=CareerBarMarketOffers.reserved(sector,order.id());
        var market=m.getPerson()==null?null:m.getPerson().getMarket();
        String state=(String)r.get("state");
        if("HELD".equals(state)){
            if(market==null || !order.market().equals(market.getId()) ||
                    !(bar==null?active(m):market.isInEconomy() && CareerBarMarketOffers.stillOpen(bar,m,market)))
                throw new IllegalStateException("native offer withdrawn");
            var q=quote(m);
            if(q==null || q.price!=order.price() || !q.proof().equals(r.get("proof")))throw new IllegalStateException("native hull changed");
            if(q.marines>0){
                String id=order.id()+".hijack.marines";
                transfers.queue(new CareerTransfers.Effect(id,order.creator(),MARINE_PROOF,"","",q.marines));
                String outcome=transfers.status(id);
                if("PENDING".equals(outcome))throw new CareerOrders.PendingPurchase();
                if(!"APPLIED".equals(outcome) || !dock.test(order.creator(),order.market()))throw new IllegalStateException("hijack party unavailable");
            }
            r.put("state","ACCEPTING");receipts.put(order.id(),json(r));
        }
        if("ACCEPTING".equals(r.get("state")) && m.getCurrentStage()==null){
            if (bar==null && !active(m)) throw new CareerOrders.UncertainPurchase(null);
            try {
                if (bar!=null) m.accept(null,null);
                else ((BaseMissionHub)m.getHub()).accept(null,null,m.getMissionId());
            }
            catch(RuntimeException | LinkageError ex){throw new CareerOrders.UncertainPurchase(ex);}
        }
        if(m.getCurrentStage()==null || bar==null && (!(m.getHub() instanceof BaseMissionHub hub)
                || hub.getOfferedMissions()==null || hub.getOfferedMissions().contains(m)))
            throw new CareerOrders.UncertainPurchase(null);
        try {
            if (bar!=null) CareerBarMarketOffers.finish(bar);
            CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),order.id(),order.creator(),(String)r.get("rep"),true);
        }catch(RuntimeException | LinkageError ex){throw new CareerOrders.UncertainPurchase(ex);}
        r.put("state","ACCEPTED");receipts.put(order.id(),json(r));
        return new CareerOrders.Manifest((String)r.get("member"),(String)r.get("ship"));
    }
    void advance(){
        commodityPurchases.advance();
        production.advance();
        for(String id:List.copyOf(pins.keySet())){
            var order=orders.get(id);
            if(order==null)continue;
            var bar=CareerBarMarketOffers.reserved(sector,id);
            var mission=pins.get(id);
            var market=mission.getPerson()==null?null:mission.getPerson().getMarket();
            boolean available=bar==null?active(mission):market!=null && market.isInEconomy() && CareerBarMarketOffers.stillOpen(bar,mission,market);
            if(order.canFund() && !available){
                var saved=receipt(id);
                if(saved!=null && "HELD".equals(saved.get("state")))orders.cancel(order,order.creator());
            }
            if(order.state().equals("已退款") || order.state().equals("已交付")){
                if (bar!=null && order.state().equals("已退款") && mission.getCurrentStage()==null) mission.abort();
                CareerBarMarketOffers.release(sector,id);
                pins.remove(id);receipts.remove(id);
            }
        }
        previews.keySet().removeIf(m->!locked(m) && !active(m));
        for(var key:List.copyOf(generated.keySet())){
            if(visits.entrySet().stream().anyMatch(e->e.getValue().person.equals(key) && context(e.getKey())!=null))continue;
            var ui=sector.getCampaignUI();var dialog=ui==null?null:ui.getCurrentInteractionDialog();
            if(dialog!=null && dialog.getInteractionTarget()!=null && dialog.getInteractionTarget().getActivePerson()!=null
                    && key.equals(dialog.getInteractionTarget().getActivePerson().getId()))continue;
            var batch=generated.get(key);
            if(batch.stream().anyMatch(m->locked(m) || reservedByAnotherContactOrder(m)))continue;
            for(var offer:batch)if(offer instanceof BaseHubMission m && m.getCurrentStage()==null && m.getHub() instanceof BaseMissionHub hub
                    && hub.getOfferedMissions()!=null && hub.getOfferedMissions().remove(m))m.abort();
            generated.remove(key);
        }
    }
}
