package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathCells;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathCellsIntel;
import exerelin.campaign.*;
import exerelin.campaign.CovertOpsManager.CovertActionResult;
import exerelin.campaign.intel.agents.*;
import exerelin.campaign.intel.rebellion.RebellionIntel;
import exerelin.utilities.NexConfig;
import coop.net.CoopJson;
import java.util.*;
import java.util.function.Supplier;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.career.NexAgentRoster.completePersonalAction;

/** Native action subclasses preserve world outcomes, routing only personal consequences to the employer. */
final class NexAgentDiplomacy {
    private NexAgentDiplomacy(){}
    static ExerelinReputationAdjustmentResult apply(CovertActionIntel action,FactionAPI first,FactionAPI second,
            float low,float high,RepLevel best,RepLevel worst,RepLevel limit,boolean npc,Supplier<ExerelinReputationAdjustmentResult> nativeChange) {
        if(first==null || second==null || first.getId().equals(second.getId()))return CovertActionIntel.NO_EFFECT;
        var sector=Global.getSector();
        var order=NexAgentRoster.verifiedOrder(sector,action);
        if(order==null)return CovertActionIntel.NO_EFFECT;
        String a=first.getId(),b=second.getId();
        var saved=CareerBoard.table(sector.getPersistentData(),"agentRelationOutcomes");
        String leg=CareerBoard.hash(json(List.of(order.id,a,b)));
        String old=saved.get(leg);
        if(old!=null){
            if("APPLYING".equals(old))return CovertActionIntel.NO_EFFECT;
            var r=CoopJson.parseObject(old);
            restore(sector,order.actor,r);
            return new ExerelinReputationAdjustmentResult(Float.parseFloat((String)r.get("delta")),(Long)r.get("before")==1L,(Long)r.get("after")==1L);
        }
        boolean personal=a.equals(Factions.PLAYER) || b.equals(Factions.PLAYER);
        var result=CovertActionIntel.NO_EFFECT;
        AgentStandingReceipt.Terms terms=null;
        if(personal){
            String target=a.equals(Factions.PLAYER)?b:a;
            float roll=org.lazywizard.lazylib.MathUtils.getRandomNumberInRange(low,high);
            if(npc && !action.isPlayerInvolved())roll*=CovertOpsManager.NPC_EFFECT_MULT;
            terms=new AgentStandingReceipt.Terms(order.id,target,roll,false,best,worst,limit);
        }else{
            saved.put(leg,"APPLYING");
            result=nativeChange.get();
            if(result==null)result=CovertActionIntel.NO_EFFECT;
            if(result.delta!=0 && (a.equals(order.sponsor) || b.equals(order.sponsor))){
                boolean aligned=a.equals(order.sponsor),sync=NexConfig.syncPlayerRelationsWithCommisioner;
                String target=aligned?b:a;
                float change=sync?(aligned?first:second).getRelationship(target):result.delta*DiplomacyManager.RELATIONSHIP_COMMISSIONER_DELTA_MULT;
                terms=new AgentStandingReceipt.Terms(order.id,target,change,sync,null,null,limit);
            }
        }
        var row=new LinkedHashMap<String,Object>();row.put("delta",Float.toHexString(result.delta));row.put("before",result.wasHostile?1:0);row.put("after",result.isHostile?1:0);
        if(terms!=null)row.put("personal",terms.wire());
        saved.put(leg,json(row));restore(sector,order.actor,row);
        return result;
    }
    private static void restore(SectorAPI sector,String actor,Map<String,Object> row){
        if(!(row.get("personal") instanceof String wire))return;
        var t=AgentStandingReceipt.Terms.read(wire);
        var e=new CareerTransfers.Effect(AgentStandingReceipt.key(t.order(),actor,t.faction()),actor,AgentStandingReceipt.KIND,"",wire,1);
        CareerTransfers.queue(sector.getPersistentData(),e);
    }
    static final class RaiseRelationsAction extends RaiseRelations {
        RaiseRelationsAction(AgentIntel agent,MarketAPI market,FactionAPI sponsor,FactionAPI target,FactionAPI third,boolean player,Map<String,Object> params){
            super(agent,market,sponsor,target,third,player,params);
        }
        @Override public CovertActionResult execute() { return completePersonalAction(this, super::execute); }
        @Override protected ExerelinReputationAdjustmentResult adjustRelations(FactionAPI a,FactionAPI b,float min,float max,RepLevel best,RepLevel worst,RepLevel limit,boolean npc) {
            return NexAgentDiplomacy.apply(this,a,b,min,max,best,worst,limit,npc,()->super.adjustRelations(a,b,min,max,best,worst,limit,npc));
        }
    }
    static final class LowerRelationsAction extends LowerRelations {
        LowerRelationsAction(AgentIntel agent,MarketAPI market,FactionAPI sponsor,FactionAPI target,FactionAPI third,boolean player,Map<String,Object> params){
            super(agent,market,sponsor,target,third,player,params);
        }
        @Override public CovertActionResult execute() { return completePersonalAction(this, super::execute); }
        @Override protected ExerelinReputationAdjustmentResult adjustRelations(FactionAPI a,FactionAPI b,float min,float max,RepLevel best,RepLevel worst,RepLevel limit,boolean npc) {
            return NexAgentDiplomacy.apply(this,a,b,min,max,best,worst,limit,npc,()->super.adjustRelations(a,b,min,max,best,worst,limit,npc));
        }
    }
    static final class DestabilizeMarketAction extends DestabilizeMarket {
        DestabilizeMarketAction(AgentIntel agent,MarketAPI market,FactionAPI sponsor,FactionAPI target,boolean player,Map<String,Object> params){
            super(agent,market,sponsor,target,player,params);
        }
        @Override public CovertActionResult execute() { return completePersonalAction(this, super::execute); }
        @Override protected ExerelinReputationAdjustmentResult adjustRelations(FactionAPI a,FactionAPI b,float min,float max,RepLevel best,RepLevel worst,RepLevel limit,boolean npc) {
            return NexAgentDiplomacy.apply(this,a,b,min,max,best,worst,limit,npc,()->super.adjustRelations(a,b,min,max,best,worst,limit,npc));
        }
    }
    static final class SabotageIndustryAction extends SabotageIndustry {
        SabotageIndustryAction(AgentIntel agent,MarketAPI market,Industry item,FactionAPI sponsor,FactionAPI target,boolean player,Map<String,Object> params){
            super(agent,market,item,sponsor,target,player,params);
        }
        @Override public CovertActionResult execute() {
            return completePersonalAction(this, () -> market.getIndustry(industry.getId()) == industry && industry.canBeDisrupted(), super::execute);
        }
        @Override protected ExerelinReputationAdjustmentResult adjustRelations(FactionAPI a,FactionAPI b,float min,float max,RepLevel best,RepLevel worst,RepLevel limit,boolean npc) {
            return NexAgentDiplomacy.apply(this,a,b,min,max,best,worst,limit,npc,()->super.adjustRelations(a,b,min,max,best,worst,limit,npc));
        }
    }
    static final class DestroyCommodityStocksAction extends DestroyCommodityStocks {
        DestroyCommodityStocksAction(AgentIntel agent,MarketAPI market,String item,FactionAPI sponsor,FactionAPI target,boolean player,Map<String,Object> params){
            super(agent,market,item,sponsor,target,player,params);
        }
        @Override public CovertActionResult execute() {
            return completePersonalAction(this, () -> {
                var commodity = market.getCommodityData(commodityId);
                return commodity != null && commodity.getAvailable() > 0;
            }, super::execute);
        }
        @Override protected ExerelinReputationAdjustmentResult adjustRelations(FactionAPI a,FactionAPI b,float min,float max,RepLevel best,RepLevel worst,RepLevel limit,boolean npc) {
            return NexAgentDiplomacy.apply(this,a,b,min,max,best,worst,limit,npc,()->super.adjustRelations(a,b,min,max,best,worst,limit,npc));
        }
    }
    static final class InstigateRebellionAction extends InstigateRebellion {
        InstigateRebellionAction(AgentIntel agent,MarketAPI market,FactionAPI sponsor,FactionAPI target,boolean player,Map<String,Object> params){
            super(agent,market,sponsor,target,player,params);
        }
        @Override public CovertActionResult execute() {
            return completePersonalAction(this, () -> RebellionIntel.getOngoingEvent(market) == null, super::execute);
        }
        @Override protected ExerelinReputationAdjustmentResult adjustRelations(FactionAPI a,FactionAPI b,float min,float max,RepLevel best,RepLevel worst,RepLevel limit,boolean npc) {
            return NexAgentDiplomacy.apply(this,a,b,min,max,best,worst,limit,npc,()->super.adjustRelations(a,b,min,max,best,worst,limit,npc));
        }
    }
    static final class CounterInsurgencyAction extends CounterInsurgency {
        private final RebellionIntel originalRebellion;
        CounterInsurgencyAction(AgentIntel agent,MarketAPI market,FactionAPI sponsor,FactionAPI target,boolean player,Map<String,Object> params){
            super(agent,market,sponsor,target,player,params);
            originalRebellion = RebellionIntel.getOngoingEvent(market);
        }
        @Override public CovertActionResult execute() {
            return completePersonalAction(this, () -> originalRebellion != null && originalRebellion == RebellionIntel.getOngoingEvent(market),
                    super::execute);
        }
        @Override protected ExerelinReputationAdjustmentResult adjustRelations(FactionAPI a,FactionAPI b,float min,float max,RepLevel best,RepLevel worst,RepLevel limit,boolean npc) {
            return NexAgentDiplomacy.apply(this,a,b,min,max,best,worst,limit,npc,()->super.adjustRelations(a,b,min,max,best,worst,limit,npc));
        }
    }

    static final class InfiltrateCellAction extends InfiltrateCell {
        private final LuddicPathCellsIntel originalCell;
        InfiltrateCellAction(AgentIntel agent, MarketAPI market, FactionAPI sponsor, FactionAPI target, Map<String,Object> params) {
            super(agent, market, sponsor, target, false, params);
            originalCell = cellAt(market);
        }
        private static LuddicPathCellsIntel cellAt(MarketAPI market) {
            var condition = market.getCondition(Conditions.PATHER_CELLS);
            return condition != null && condition.getPlugin() instanceof LuddicPathCells cells ? cells.getIntel() : null;
        }
        @Override public CovertActionResult execute() {
            return completePersonalAction(this, () -> originalCell != null && originalCell == cellAt(market)
                    && originalCell.getSleeperTimeout() <= MAX_SLEEPER_TIME_REMAINING, super::execute);
        }
        @Override protected ExerelinReputationAdjustmentResult adjustRelations(FactionAPI a, FactionAPI b, float min, float max,
                RepLevel best, RepLevel worst, RepLevel limit, boolean npc) {
            return NexAgentDiplomacy.apply(this,a,b,min,max,best,worst,limit,npc,()->super.adjustRelations(a,b,min,max,best,worst,limit,npc));
        }
    }
}
