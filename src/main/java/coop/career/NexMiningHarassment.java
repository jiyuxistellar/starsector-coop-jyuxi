package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.fleets.FleetParamsV3;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.raid.AssembleStage;
import com.fs.starfarer.api.util.Misc;
import exerelin.campaign.MiningHelperLegacy;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexUtilsAstro;
import exerelin.utilities.NexUtilsFleet;
import org.lazywizard.lazylib.MathUtils;
import java.util.Map;

/** Lets Nex D roll its original mining rewards and caches, with pursuit decided in the shared sector. */
final class NexMiningHarassment extends MiningHelperLegacy {
    private static NexMiningHarassment current;
    private final SectorAPI sector;
    private final Map<String,String> pressure;
    private boolean routing;
    private float nativeThreshold;
    private Object stockPressure;

    NexMiningHarassment(SectorAPI sector) {
        this.sector=sector;
        pressure=CareerBoard.table(sector.getPersistentData(),"nexMiningHarassPressure");
    }

    void attach() {
        if(routing || !enableMiningHarass)return;
        if(current!=null)current.release();
        if(!Float.isFinite(miningHarassThreshold))return;
        var memory=sector.getMemoryWithoutUpdate();
        stockPressure=memory.get(MINING_HARASS_KEY);
        nativeThreshold=miningHarassThreshold;
        // D adds one point plus one per cache before testing the threshold. Let it report that delta.
        miningHarassThreshold=Float.POSITIVE_INFINITY;
        routing=true;current=this;
    }

    void release() {
        if(!routing)return;
        miningHarassThreshold=nativeThreshold;
        routing=false;current=null;restoreCounter();
    }

    private void restoreCounter() {
        var memory=sector.getMemoryWithoutUpdate();
        if(stockPressure==null)memory.unset(MINING_HARASS_KEY);
        else memory.set(MINING_HARASS_KEY,stockPressure);
    }

    int takeRecordedPressure() {
        if(!routing)return 0;
        float prior=stockPressure instanceof Number points?points.floatValue():0;
        float gain=sector.getMemoryWithoutUpdate().getFloat(MINING_HARASS_KEY)-prior;
        restoreCounter();
        return Float.isFinite(gain) && gain>=1?Math.min(4,(int)gain):0;
    }

    boolean record(String owner,CampaignFleetAPI miner,LocationAPI location,int points) {
        if(!routing || points<1 || points>4 || miner==null || miner.getContainingLocation()!=location || location==null)return false;
        float threshold=nativeThreshold+getMiningHarassThresholdModifier(location);
        if(!advancePressure(pressure,owner,points,threshold,MathUtils.getRandomNumberInRange(-3,3)))return false;
        return spawn(owner,miner,location);
    }

    static boolean advancePressure(Map<String,String> pressure,String owner,int points,float threshold,int jitter) {
        int total=Integer.parseInt(pressure.getOrDefault(owner,"0"))+points;
        boolean encounter=total+jitter>=threshold;
        pressure.put(owner,encounter?"0":Integer.toString(total));
        return encounter;
    }

    private boolean spawn(String owner,CampaignFleetAPI miner,LocationAPI location) {
        var faction=getHostileFaction(location);
        if(faction==null)return false;
        var stats=miner.getCommanderStats();
        int cap=120+(stats==null?0:Math.round(stats.getLevel()*NexConfig.fleetBonusFpPerPlayerLevel));
        float power=NexUtilsFleet.calculatePowerLevel(miner)*0.4f;
        int combat=Math.min(cap,Math.round(power*MathUtils.getRandomNumberInRange(0.75f,0.9f)));
        if(Factions.REMNANTS.equals(faction.getId()))combat=(int)(combat*0.7f);
        String type=combat>AssembleStage.FP_LARGE?FleetTypes.PATROL_LARGE:
                combat>AssembleStage.FP_MEDIUM?FleetTypes.PATROL_MEDIUM:FleetTypes.PATROL_SMALL;
        var params=new FleetParamsV3(location.getLocation(),faction.getId(),null,type,combat,Math.round(combat/20f),
                Math.round(combat/30f),0f,0f,Math.round(combat/40f),0f);
        params.ignoreMarketFleetSizeMult=true;
        var patrol=NexUtilsFleet.customCreateFleet(faction,params);
        if(patrol==null)return false;
        if(patrol.getAI()==null)patrol.setAI(Global.getFactory().createFleetAI(patrol));
        var memory=patrol.getMemoryWithoutUpdate();
        memory.set(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE,true);
        memory.set(MemFlags.MEMORY_KEY_MAKE_HOSTILE,true);
        memory.set(MemFlags.MEMORY_KEY_LOW_REP_IMPACT,true);
        var distance=miner.getMaxSensorRangeToDetect(patrol)*MathUtils.getRandomNumberInRange(1.25f,1.6f);
        var position=MathUtils.getPointOnCircumference(miner.getLocation(),distance,NexUtilsAstro.getRandomAngle());
        patrol.setLocation(position.x,position.y);
        if(!CoopMissionPursuit.bindMining(patrol,owner))return false;
        location.addEntity(patrol);
        Misc.giveStandardReturnToSourceAssignments(patrol,false);
        return true;
    }
}
