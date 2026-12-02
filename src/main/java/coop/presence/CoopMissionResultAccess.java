package coop.presence;

import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.BlueprintIntel;
import com.fs.starfarer.api.impl.campaign.missions.RuinsDataSwapMission;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import java.lang.reflect.Field;

/** Narrow native reads in the system loader. Never invokes, replaces or completes a mission. */
public final class CoopMissionResultAccess {
    private static Field field(Class<?> type,String name){try{var f=type.getDeclaredField(name);f.setAccessible(true);return f;}catch(ReflectiveOperationException ex){throw new ExceptionInInitializerError(ex);}}
    private static final Field SURVEY_REWARD=field(com.fs.starfarer.api.impl.campaign.intel.SurveyPlanetMissionIntel.class,"reward"),ANALYZE_REWARD=field(com.fs.starfarer.api.impl.campaign.intel.AnalyzeEntityMissionIntel.class,"reward");
    public static int explorationReward(com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel mission){try{return (mission instanceof com.fs.starfarer.api.impl.campaign.intel.SurveyPlanetMissionIntel?SURVEY_REWARD:ANALYZE_REWARD).getInt(mission);}catch(IllegalAccessException ex){throw new IllegalStateException(ex);}}
    private static final Field PROCUREMENT_QUANTITY=field(com.fs.starfarer.api.impl.campaign.missions.ProcurementMission.class,"quantity"),
        PROCUREMENT_PRICE=field(com.fs.starfarer.api.impl.campaign.missions.ProcurementMission.class,"pricePerUnit"),
        PROCUREMENT_BASE=field(com.fs.starfarer.api.impl.campaign.intel.ProcurementMissionIntel.class,"baseReward");
    /** The native proComDeliverOptionSel pays this exact quantity * unit price before updateStage.
     * It is outside BaseHubMission.result.reward and must be included only after native success. */
    public static int procurementContractPayment(com.fs.starfarer.api.impl.campaign.missions.ProcurementMission mission){try{return Math.multiplyExact(PROCUREMENT_QUANTITY.getInt(mission),PROCUREMENT_PRICE.getInt(mission));}catch(IllegalAccessException ex){throw new IllegalStateException(ex);}}
    public static int procurementIntelPayment(com.fs.starfarer.api.impl.campaign.intel.ProcurementMissionIntel mission){try{return (int)PROCUREMENT_BASE.getFloat(mission);}catch(IllegalAccessException ex){throw new IllegalStateException(ex);}}
    private static final Field RESULT=field(BaseHubMission.class,"result"),BAR=field(BaseHubMission.class,"isBarEvent"),
        BLUEPRINT=field(BlueprintIntel.class,"entity"),BLUEPRINT_SYSTEM=field(BlueprintIntel.class,"system"),RUINS=field(RuinsDataSwapMission.class,"planet");
    public static BaseHubMission.HubMissionResult result(BaseHubMission mission){try{return (BaseHubMission.HubMissionResult)RESULT.get(mission);}catch(IllegalAccessException ex){throw new IllegalStateException(ex);}}
    public static boolean bar(BaseHubMission mission){try{return BAR.getBoolean(mission);}catch(IllegalAccessException ex){throw new IllegalStateException(ex);}}
    public static SectorEntityToken informationTarget(BaseHubMission mission){try{
        if(mission instanceof BlueprintIntel){var target=(SectorEntityToken)BLUEPRINT.get(mission);if(target!=null)return target;
            var system=(com.fs.starfarer.api.campaign.StarSystemAPI)BLUEPRINT_SYSTEM.get(mission);return system==null?null:system.getCenter();}
        if(mission instanceof RuinsDataSwapMission)return (SectorEntityToken)RUINS.get(mission);
        return null;
    }catch(IllegalAccessException ex){throw new IllegalStateException(ex);}}
    private CoopMissionResultAccess(){}
}
