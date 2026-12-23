package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.CheapCommodityMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddRemoveCommodity;
import com.fs.starfarer.api.util.Misc;
import java.lang.invoke.*;
import java.util.*;

public final class CheapCommodityTrade {
    private static final String STANDING = "remoteCommodityStanding";
    private static final VarHandle TYPE=field("variation",CheapCommodityMission.Variation.class);
    private static final VarHandle GOODS=field("commodityId",String.class), COUNT=field("quantity",int.class), PRICE=field("pricePerUnit",int.class);
    private static final VarHandle REMOTE_MARKET = field("remoteMarket", MarketAPI.class);
    private static final VarHandle REMOTE_CONTACT = field("remoteContact", PersonAPI.class);
    private static VarHandle field(String name,Class<?> type){
        try{return MethodHandles.privateLookupIn(CheapCommodityMission.class,MethodHandles.lookup()).findVarHandle(CheapCommodityMission.class,name,type);}
        catch(ReflectiveOperationException unavailable){return null;}
    }
    record Quote(String goods,int count,int cost){
        Quote {
            CareerBoard.word(goods, 200);
            if (count <= 0 || count > 100_000_000 || cost <= 0 || cost > 100_000_000)
                throw new IllegalArgumentException("commodity quote");
        }
        String wire() { return coop.compat.CoopNexCommandLedger.json(List.of(goods, count, cost)); }
        static Quote read(String raw) {
            var row = (List<?>) coop.net.CoopJson.parse(raw);
            if (row.size() != 3) throw new IllegalArgumentException("commodity quote");
            return new Quote((String) row.get(0), Math.toIntExact(((Number) row.get(1)).longValue()),
                    Math.toIntExact(((Number) row.get(2)).longValue()));
        }
        String terms() { return goods + " × " + count + " · " + cost + " 信用点"; }
    }
    static Quote localQuote(BaseHubMission mission) {
        return mission != null && mission.getClass() == CheapCommodityMission.class
                ? quote((CheapCommodityMission) mission, CheapCommodityMission.Variation.LOCAL) : null;
    }

    record RemoteQuote(Quote goods, String destination) {
        RemoteQuote { CareerBoard.word(destination, 160); }

        String wire() {
            return coop.compat.CoopNexCommandLedger.json(List.of(goods.wire(), destination));
        }

        static RemoteQuote read(String raw) {
            var row = (List<?>) coop.net.CoopJson.parse(raw);
            if (row.size() != 2) throw new IllegalArgumentException("remote commodity quote");
            return new RemoteQuote(Quote.read((String) row.get(0)), (String) row.get(1));
        }
    }

    static RemoteQuote remoteQuote(BaseHubMission mission) {
        if (mission == null || mission.getClass() != CheapCommodityMission.class) return null;
        var cheap = (CheapCommodityMission) mission;
        var market = remoteMarket(cheap);
        var contact = remoteContact(cheap);
        var goods = quote(cheap, CheapCommodityMission.Variation.REMOTE);
        if (goods == null || market == null || contact == null || market.getId() == null
                || market.getId().isBlank() || market.getId().length() > 160) return null;
        return new RemoteQuote(goods, market.getId());
    }

    static MarketAPI remoteMarket(CheapCommodityMission mission) {
        return REMOTE_MARKET == null ? null : (MarketAPI) REMOTE_MARKET.get(mission);
    }

    static PersonAPI remoteContact(CheapCommodityMission mission) {
        return REMOTE_CONTACT == null ? null : (PersonAPI) REMOTE_CONTACT.get(mission);
    }

    static boolean atOriginalSeller(CheapCommodityMission mission, PersonAPI contact, MarketAPI market) {
        return contact != null && market != null && market == remoteMarket(mission) && contact == remoteContact(mission)
                && contact.getMarket() == market && market.isInEconomy() && market.getPeopleCopy().contains(contact);
    }

    static String deliveryId(String transaction) { return "cheap.remote." + transaction + ".cargo"; }

    static boolean isDelivery(CareerTransfers.Effect effect) {
        return "COMMODITY".equals(effect.kind()) && effect.quantity() > 0 && effect.payload().isEmpty()
                && effect.id().matches("cheap\\.remote\\.[a-f0-9-]{36}\\.cargo");
    }

    static void bindStanding(SectorAPI sector, CheapCommodityMission mission, String id, String standing) {
        CareerBoard.table(sector.getPersistentData(), STANDING).putIfAbsent(id, standing);
        muteHostSettlement(mission);
    }

    static void muteHostSettlement(CheapCommodityMission mission) {
        mission.setRepPersonChangesNone();
        mission.setRepFactionChangesNone();
        mission.setDoNotAutoAddPotentialContactsOnSuccess();
    }

    static String standing(SectorAPI sector, CheapCommodityMission mission, String id) {
        String standing = CareerBoard.table(sector.getPersistentData(), STANDING).get(id);
        return standing == null ? CoopGuestMilitaryBountyStanding.nativeTerms(mission) : standing;
    }

    static void settleStanding(SectorAPI sector, Map<String, IntelInfoPlugin> intel, Map<String, String> owners) {
        var standing = CareerBoard.table(sector.getPersistentData(), STANDING);
        for (String id : List.copyOf(standing.keySet())) {
            if (!(intel.get(id) instanceof CheapCommodityMission cheap) || cheap.getResult() == null) continue;
            String owner = owners.get(id);
            if (owner == null) continue;
            if (!cheap.getResult().success && cheap.getCurrentStage() == CheapCommodityMission.Stage.FAILED)
                CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(), id, owner, standing.get(id), false);
            if (cheap.isEnding() || cheap.isEnded()) standing.remove(id);
        }
    }

    static boolean blocksRemotePickup(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        if (sector == null || dialog == null || scopes == null) return false;
        var local = scopes.get(MemKeys.LOCAL);
        boolean room = roomGuest(sector) || CoopCareerIntel.activeLocalPlayer(sector) != null;
        if (local == null || !(local.get("$cheapCom_ref") instanceof CheapCommodityMission mission)) return room;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        String owner = id == null ? null : CareerBoard.table(sector.getPersistentData(), "owners").get(id);
        if (owner != null && CoopCareerIntel.remoteAssignment(sector, owner)) return true;
        if (!room) return false;
        var site = dialog.getInteractionTarget();
        return site == null || remoteQuote(mission) == null || !atOriginalSeller(mission, site.getActivePerson(), site.getMarket())
                || local != site.getActivePerson().getMemoryWithoutUpdate()
                || mission.getCurrentStage() != CheapCommodityMission.Stage.TALK_TO_PERSON || mission.isEnding() || mission.isEnded()
                || !local.getBoolean("$cheapCom_hasCommodity") || local.getBoolean("$cheapCom_completed");
    }
    public static boolean roomBarPurchase(SectorAPI sector, HubMissionBarEventWrapper event) {
        return BarCommodityPurchases.registered(sector, event);
    }

    static boolean roomGuest(SectorAPI sector) {
        var memory = sector == null ? null : sector.getMemoryWithoutUpdate();
        return memory != null && memory.getBoolean(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG);
    }
    static Quote quote(CheapCommodityMission mission,CheapCommodityMission.Variation mode){
        if(TYPE==null || GOODS==null || COUNT==null || PRICE==null || TYPE.get(mission)!=mode)return null;
        String id=(String)GOODS.get(mission);int count=(int)COUNT.get(mission),unit=(int)PRICE.get(mission);
        long cost=(long)unit*count;
        return id!=null && !id.isBlank() && id.length()<=200 && count>0 && count<=100_000_000 && unit>0
                && cost<=100_000_000?new Quote(id,count,(int)cost):null;
    }
    @SuppressWarnings("unchecked")
    public static boolean checkout(InteractionDialogAPI d,Map<String,MemoryAPI> scopes,boolean check){
        var sector=Global.getSector();String actor=CoopCareerIntel.activeLocalPlayer(sector);
        if((actor==null && !roomGuest(sector)) || d==null || scopes==null || d.getInteractionTarget()==null)return false;
        var local=scopes.get(MemKeys.LOCAL);
        if(local==null || !"cheapCom".equals(local.getString("$missionId"))
                || !(local.get("$cheapCom_ref2") instanceof CheapCommodityMission m) || m.getClass()!=CheapCommodityMission.class
                || m.getPerson()==null || m.getPerson().getMarket()==null || m.getPerson().getMarket()!=d.getInteractionTarget().getMarket())return false;
        var q=quote(m,CheapCommodityMission.Variation.LOCAL);
        if(q==null || (actor==null && !m.isBarEvent()))return false;
        if(check)return true;
        if (m.isBarEvent()) {
            d.getTextPanel().addPara("这份酒馆报价由房间登记。请在联机生涯情报确认本人的订单。");
            return true;
        }
        var save=sector.getPersistentData();
        var receipts=(Map<CheapCommodityMission,List<String>>)save.computeIfAbsent("coop.cheapCommodity.local.v1",key->new LinkedHashMap<>());
        var row=receipts.computeIfAbsent(m,key->List.of(actor,UUID.randomUUID().toString(),"STARTED"));
        if(!actor.equals(row.get(0)) || "DONE".equals(row.get(2)))return true;
        var transfers=new CareerTransfers(save,"cheapCom."+actor);
        var fleet=sector.getPlayerFleet();
        var key=row.get(1);
        var debit=new CareerTransfers.Effect(key+".price",actor,"CREDITS","","",-q.cost);
        String paid=transfers.apply(actor,debit,fleet);
        if(!"APPLIED".equals(paid)){d.getTextPanel().addPara("REFUSED".equals(paid)?"余额不足，本次报价未成交。":"正在核对原报价付款。");return true;}
        var delivery=new CareerTransfers.Effect(key+".goods",actor,"COMMODITY",q.goods,"",q.count);
        if(!"APPLIED".equals(transfers.apply(actor,delivery,fleet))){d.getTextPanel().addPara("货款已扣，正在核对交货。");return true;}
        m.callEvent("cheapComPostAccept",d,Misc.tokenize("repSuccess"),scopes);
        m.callEvent("cheapComPostAccept",d,Misc.tokenize("addContacts"),scopes);
        receipts.put(m,List.of(actor,key,"DONE"));
        AddRemoveCommodity.addCreditsLossText(q.cost,d.getTextPanel());
        AddRemoveCommodity.addCommodityGainText(q.goods,q.count,d.getTextPanel());
        return true;
    }
}
