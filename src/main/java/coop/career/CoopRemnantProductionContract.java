package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.intel.misc.ProductionReportIntel.ProductionData;
import com.fs.starfarer.api.util.Misc.Token;
import java.util.*;

/** Keeps the original mission class's stock generation and normal single-player checkout. */
public final class CoopRemnantProductionContract extends exerelin.campaign.intel.missions.remnant.RemnantCustomProductionContract implements ContactProduction.Stock {
    private String pooledOrder;
    private boolean playerBlueprints;
    private String selection;
    @Override public ContactProduction.Selection selected(){return ContactProduction.Selection.parse(selection);}
    @Override public boolean acceptsPersonal(){return !armsDealer;}
    @Override public int capacity(){return maxCapacity;}
    @Override public float multiplier(){return costMult;}
    @Override public ProductionData output(){return data;}
    @Override public String escrow(){return pooledOrder;}
    @Override public void escrow(String order){pooledOrder=order;}
    @Override public boolean knows(ContactProduction.Product p) {
        return switch(p.type()) {case SHIP->ships!=null && ships.contains(p.id());case FIGHTER->fighters!=null && fighters.contains(p.id());case WEAPON->weapons!=null && weapons.contains(p.id());};
    }
    @Override protected boolean callAction(String action,String rule,InteractionDialogAPI dialog,List<Token> args,Map<String,MemoryAPI> scopes){
        if("pickPlayerBP".equals(action) || "pickContactBP".equals(action))playerBlueprints="pickPlayerBP".equals(action);
        return super.callAction(action,rule,dialog,args,scopes);
    }
    @Override protected void convertProdToCargo(FactionProductionAPI plan) {
        super.convertProdToCargo(plan);
        try{var chosen=ContactProduction.Selection.capture(playerBlueprints,plan);selection=chosen==null?null:chosen.wire();}catch(IllegalArgumentException unsupported){selection=null;}
    }
    @Override public void build(FactionProductionAPI plan,boolean personal){playerBlueprints=personal;convertProdToCargo(plan);}
    @Override public void acceptImpl(InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes) {
        if(pooledOrder==null){super.acceptImpl(dialog,scopes);return;}
        setRepPersonChangesNone();setRepFactionChangesNone();potentialContactsOnMissionSuccess=null;
        ships=null;fighters=null;weapons=null;
    }
    @Override public void setCurrentStage(Object stage,InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes) {
        if(pooledOrder==null || stage!=Stage.DELIVERED){super.setCurrentStage(stage,dialog,scopes);return;}
        var manifest=data;
        data=new ProductionData();
        try{ContactProduction.deliver(market,()->super.setCurrentStage(stage,dialog,scopes));}
        finally{data=manifest;}
    }
}
