package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.colony.CoopColonyProvenance;
import coop.compat.CoopNexCrisisTarget;
import exerelin.campaign.PlayerFactionStore;
import exerelin.campaign.ai.StrategicAI;
import exerelin.campaign.ai.action.EnterAllianceAction;
import exerelin.campaign.ai.action.StrategicAction;
import exerelin.campaign.ai.action.StrategicActionDelegate.ActionStatus;
import exerelin.campaign.ai.action.TransferFleetPointsAction;
import exerelin.campaign.ai.action.TransferMarketAction;
import exerelin.campaign.ai.action.covert.CovertAction;
import exerelin.campaign.ai.action.fleet.BlockadeAction;
import exerelin.campaign.ai.action.industry.BuildIndustryAction;
import exerelin.campaign.intel.agents.CovertActionIntel;
import exerelin.campaign.intel.diplomacy.AllianceOfferIntel;
import exerelin.campaign.intel.diplomacy.RequestMarketIntel;
import exerelin.campaign.intel.fleets.BlockadeWrapperIntel;
import exerelin.campaign.intel.fleets.NexBlockadeFGI;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Reports D strategy actions whose results can be shown to the affected players. */
final class NexStrategicActivity {
    private final SectorAPI sector;
    private final String host;
    private final Map<String,StrategicAction> records;
    private final IdentityHashMap<StrategicAction,String> ids=new IdentityHashMap<>();
    private List<Map.Entry<String,Activity>> current=List.of();

    record Activity(String label,String details,String status,String sponsor,String recipient,MarketAPI market) {
        boolean visibleTo(String faction,String actor,String owner) {
            return faction.equals(sponsor) || faction.equals(recipient) || actor.equals(owner);
        }
    }

    @SuppressWarnings("unchecked")
    NexStrategicActivity(SectorAPI sector,String host) {
        this.sector=sector;this.host=host;
        records=(Map<String,StrategicAction>)sector.getPersistentData().computeIfAbsent("coop.nex.strategicActivityRefs.v1",
                unused->new LinkedHashMap<>());
        records.forEach((id,action)->ids.put(action,id));
    }

    void refresh() {
        Set<IntelInfoPlugin> published=Collections.newSetFromMap(new IdentityHashMap<>());
        if (sector.getIntelManager()!=null) published.addAll(sector.getIntelManager().getIntel());
        Set<StrategicAction> live=Collections.newSetFromMap(new IdentityHashMap<>());
        for (var ai:StrategicAI.getAIsMap().values()) {
            if (ai.getExecModule()==null || ai.isEnded()) continue;
            live.addAll(ai.getExecModule().getRecentActions());
            for (var concern:ai.getExistingConcerns()) live.add(concern.getCurrentAction());
        }
        for (var action:live) {
            if (action==null || ids.containsKey(action) || describe(sector,action,published)==null) continue;
            String id=UUID.randomUUID().toString();
            records.put(id,action);ids.put(action,id);
        }
        var snapshot=new ArrayList<Map.Entry<String,Activity>>();
        for (var entry:records.entrySet()) {
            var action=entry.getValue();
            var result=describe(sector,action,published);
            if (result!=null && (live.contains(action) || action.isEnded())) snapshot.add(Map.entry(entry.getKey(),result));
        }
        current=List.copyOf(snapshot);
    }

    List<CareerBoard.Card> cards(String actor) {
        String side=host.equals(actor)?PlayerFactionStore.getPlayerFactionId():PersonalCommissions.forPlayer(sector,actor);
        if (side.isBlank()) side=Factions.PLAYER;
        var cards=new ArrayList<CareerBoard.Card>();
        for (int index=current.size()-1;index>=0;index--) {
            var entry=current.get(index);
            var activity=entry.getValue();
            var port=activity.market();
            if (port!=null && (!port.isInEconomy() || port.isHidden() || sector.getEconomy()==null
                    || sector.getEconomy().getMarket(port.getId())!=port || port.getPrimaryEntity()==null
                    || port.getPrimaryEntity().isDiscoverable())) continue;
            var owner=CoopColonyProvenance.owner(port);
            if (!activity.visibleTo(side,actor,owner)) continue;
            String parties=(activity.sponsor().isEmpty()?"未识别来源":name(activity.sponsor()))
                    +(activity.recipient().isEmpty()?"":" → "+name(activity.recipient()));
            String id=entry.getKey();
            cards.add(CareerBoard.Card.of("nex.strategy.activity."+id,10,activity.label(),parties+" · "+activity.details(),actor,
                    port==null?"":port.getId(),activity.status(),id,List.of()));
        }
        return cards;
    }

    private String name(String id) {
        var faction=sector.getFaction(id);
        return faction==null?id:faction.getDisplayName();
    }

    static Activity describe(SectorAPI sector,StrategicAction action,Set<IntelInfoPlugin> published) {
        if (action.getAI()==null || action.getStatus()==null || action.getDelegate()==null) return null;
        String sponsor=action.getAI().getFactionId();
        String recipient=action.getFaction()==null?"":action.getFaction().getId();
        String status=label(action.getStatus());
        if (action.getClass()==TransferFleetPointsAction.class && action instanceof TransferFleetPointsAction support) {
            if (support.recipient==null || support.invPoints<0 || support.fleetReqPoints<0
                    || support.invPoints==0 && support.fleetReqPoints==0) return null;
            return new Activity("势力调拨舰队储备",support.invPoints+" 远征点 · "+support.fleetReqPoints+" 征调点",
                    status,sponsor,support.recipient.getId(),null);
        }
        if (action instanceof BuildIndustryAction construction && construction.getMarket()!=null && construction.getIndustryId()!=null) {
            var port=construction.getMarket();
            var industry=port.getIndustry(construction.getIndustryId());
            String name=industry==null?construction.getIndustryId():industry.getCurrentName();
            return new Activity("建设或升级市场产业",port.getName()+" · "+name,status,sponsor,"",port);
        }
        if (action.getClass()==TransferMarketAction.class && !(action.getDelegate() instanceof RequestMarketIntel)
                && action.getConcern()!=null && action.getConcern().getMarket()!=null) {
            var port=action.getConcern().getMarket();
            return new Activity("势力交还市场",port.getName(),status,sponsor,recipient,port);
        }
        if (action.getClass()==EnterAllianceAction.class && !(action.getDelegate() instanceof AllianceOfferIntel) && !recipient.isBlank()) {
            return new Activity("势力联盟变动","争霸 D 联盟行动",status,sponsor,recipient,null);
        }
        if (action instanceof BlockadeAction && action.getDelegate() instanceof BlockadeWrapperIntel wrapper
                && wrapper.fgi instanceof NexBlockadeFGI blockade && published.contains(blockade) && !blockade.isHidden()) {
            var target=CoopNexCrisisTarget.blockadeMarket(sector,blockade);
            if (target!=null) return new Activity("势力封锁",target.getName(),label(wrapper.getStrategicActionStatus()),sponsor,target.getFactionId(),target);
        }
        if (action instanceof CovertAction && action.getDelegate() instanceof CovertActionIntel event
                && published.contains(event) && !event.isHidden() && !event.isPlayerInvolved() && event.getResult()!=null
                && event.getTargetFaction()!=null && event.getAgentFaction()!=null) {
            String source=event.getResult().isDetected()?event.getAgentFaction().getId():"";
            var market=event.getMarket();
            var description=event.getDef();
            String detail=description!=null && description.name!=null?description.name:"已发布的秘密行动结果";
            return new Activity("势力秘密行动",detail,label(event.getStrategicActionStatus()),source,event.getTargetFaction().getId(),market);
        }
        return null;
    }

    private static String label(ActionStatus status) {
        return switch(status) {
            case STARTING -> "正在筹备";
            case IN_PROGRESS -> "正在执行";
            case SUCCESS -> "原生行动已完成";
            case FAILURE -> "原生行动失败";
            case CANCELLED -> "原生行动已取消";
        };
    }
}
