package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.rewards.CoopSharedRewardService;
import exerelin.campaign.AllianceManager;
import exerelin.campaign.CovertOpsManager.CovertActionResult;
import exerelin.campaign.ExerelinReputationAdjustmentResult;
import exerelin.campaign.intel.agents.*;
import java.util.*;

/** Nex selects eligible stocks and resolves the original shipment delay. Delivery is addressed to the employer. */
final class NexAgentProcurement {
    record Product(String key,String label) {}
    interface Shipment { boolean ready(); List<CareerTransfers.Effect> goods(String order,String actor); }
    private static boolean commission(FactionAPI sponsor,FactionAPI target){
        return !target.getCustomBoolean(Factions.CUSTOM_OFFERS_COMMISSIONS) || sponsor==target
                || AllianceManager.areFactionsAllied(sponsor.getId(),target.getId(),false);
    }
    static List<Product> catalog(NexAgentRoster.Personal a,MarketAPI m,FactionAPI sponsor,boolean ships){
        if(ships){
            var probe=new Ship(a,m,sponsor,null);
            return ProcureShip.getEligibleTargets(m,probe).stream().filter(s->!s.isFighterWing())
                    .map(s->new Product(s.getHullId(),s.getHullSpec().getHullName())).distinct()
                    .sorted(Comparator.comparing(Product::key)).toList();
        }
        var probe=new Equipment(a,m,sponsor);
        return ProcureEquipment.getEligibleTargets(m,probe).stream().distinct().sorted()
                .map(id->{var wing=Global.getSettings().getFighterWingSpec(id);
                    return wing!=null ? new Product("F:"+id,wing.getWingName()) :
                            new Product("W:"+id,Global.getSettings().getWeaponSpec(id).getWeaponName());}).toList();
    }

    static CovertActionIntel make(NexAgentRoster.Personal a,MarketAPI m,FactionAPI sponsor,boolean ships,String key){
        if(ships){
            var probe=new Ship(a,m,sponsor,null);
            var member=ProcureShip.getEligibleTargets(m,probe).stream().filter(s->key.equals(s.getHullId())&&!s.isFighterWing()).findFirst().orElse(null);
            if(member==null)return null;
            probe.setShip(member);return probe;
        }
        var basket=NexEquipmentBasket.read(key);
        if(basket==null)return null;
        var result=new Equipment(a,m,sponsor);
        var eligible=new HashSet<>(ProcureEquipment.getEligibleTargets(m,result));
        var sample=m.getFaction().getProduction().clone();
        sample.clear();sample.setCostMult(result.getDef().baseCost);
        var cargo=Global.getFactory().createCargo(true);
        for(var line:basket.lines().entrySet()){
            String product=line.getKey(), id=product.substring(2);
            boolean fighter=product.startsWith("F:");
            if(!eligible.contains(id) || fighter!=(Global.getSettings().getFighterWingSpec(id)!=null))return null;
            var type=fighter ? FactionProductionAPI.ProductionItemType.FIGHTER : FactionProductionAPI.ProductionItemType.WEAPON;
            int count=line.getValue();
            if(!sample.addItem(type,id,count) || sample.getCount(type,id)!=count)return null;
            if(fighter)cargo.addFighters(id,count);else cargo.addWeapons(id,count);
        }
        int price=sample.getTotalCurrentCost();
        if(price<=0 || price>result.getDef().effect.one*result.getLevel())return null;
        result.setCargo(cargo);result.setCartPrice(price);result.manifest=basket.encode();
        return result;
    }

    static final class Ship extends ProcureShip implements Shipment {
        @Override protected ExerelinReputationAdjustmentResult adjustRelations(FactionAPI a,FactionAPI b,float min,float max,RepLevel best,RepLevel worst,RepLevel limit,boolean npc) {
            return NexAgentDiplomacy.apply(this,a,b,min,max,best,worst,limit,npc,()->super.adjustRelations(a,b,min,max,best,worst,limit,npc));
        }

        Ship(NexAgentRoster.Personal a,MarketAPI m,FactionAPI sponsor,FleetMemberAPI ship) {
            super(a,m,ship,sponsor,m.getFaction(),false,new LinkedHashMap<>());setDestination(m);
        }
        @Override public CovertActionResult execute() { return NexAgentRoster.completePersonalAction(this,super::execute); }
        @Override public MarketAPI pickDestination(){return market;}
        @Override protected boolean hasCommission(){return commission(agentFaction,targetFaction);}
        @Override protected void onFailure(){
            // The native implementation credits the singleplayer account. The personal ledger issues the same refund.
            adjustRepIfDetected(RepLevel.FAVORABLE,RepLevel.HOSTILE);reportEvent();endAfterDelay();
        }
        @Override protected void deliver(){delivered=true;timeToDeliver=null;endAfterDelay();}
        @Override public boolean ready(){return delivered;}
        @Override public List<CareerTransfers.Effect> goods(String order,String actor){
            return List.of(new CareerTransfers.Effect("agent.delivery."+order,actor,"SHIP",ship.getId(),CoopSharedRewardService.encodeCareerShip(ship),1));
        }
    }
    static final class Equipment extends ProcureEquipment implements Shipment {
        @Override protected ExerelinReputationAdjustmentResult adjustRelations(FactionAPI a,FactionAPI b,float min,float max,RepLevel best,RepLevel worst,RepLevel limit,boolean npc) {
            return NexAgentDiplomacy.apply(this,a,b,min,max,best,worst,limit,npc,()->super.adjustRelations(a,b,min,max,best,worst,limit,npc));
        }

        String kind,item,manifest;
        Equipment(NexAgentRoster.Personal a,MarketAPI m,FactionAPI sponsor){
            super(a,m,sponsor,m.getFaction(),false,new LinkedHashMap<>());setDestination(m);
        }
        @Override public CovertActionResult execute() { return NexAgentRoster.completePersonalAction(this,super::execute); }
        @Override public MarketAPI pickDestination(){return market;}
        @Override protected boolean hasCommission(){return commission(agentFaction,targetFaction);}
        @Override protected void deliver(){delivered=true;timeToDeliver=null;endAfterDelay();}
        @Override public boolean ready(){return delivered;}
        @Override public List<CareerTransfers.Effect> goods(String order,String actor){
            if(manifest==null)return List.of(new CareerTransfers.Effect("agent.delivery."+order,actor,kind,item,"",1));
            var basket=NexEquipmentBasket.read(manifest);
            return basket==null?List.of():basket.delivery(order,actor);
        }
    }
    private NexAgentProcurement() {}
}
