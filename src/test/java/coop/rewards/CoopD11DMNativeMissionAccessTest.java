package coop.rewards;
import com.fs.starfarer.api.impl.campaign.intel.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.BlueprintIntel;
import coop.presence.CoopMissionResultAccess;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Supplied native types and fields; this does not run native mission creation or a game session. */
class CoopD11DMNativeMissionAccessTest {
    com.fs.starfarer.api.SettingsAPI previousSettings;
    @org.junit.jupiter.api.BeforeEach void setupNativeSettings(){previousSettings=com.fs.starfarer.api.Global.getSettings();com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @org.junit.jupiter.api.AfterEach void restoreNativeSettings(){com.fs.starfarer.api.Global.setSettings(previousSettings);}

    static Object blank(Class<?> type)throws Exception{var f=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");f.setAccessible(true);return ((sun.misc.Unsafe)f.get(null)).allocateInstance(type);}
    static void set(Class<?> type,Object target,String name,Object value)throws Exception{var f=type.getDeclaredField(name);f.setAccessible(true);f.set(target,value);}
    @Test void everyAllowlistedClassMatchesItsRuntimeProfile()throws Exception{
        boolean d=System.getProperty("coop.test.nexConfig")!=null;
        for (var name:CoopMissionPolicy.supported().keySet()) {
            if(!d && name.startsWith("exerelin.")){
                assertThrows(ClassNotFoundException.class,()->Class.forName(name),name);
            } else assertTrue(BaseIntelPlugin.class.isAssignableFrom(Class.forName(name)),name);
        }
    }
    @Test void typedAccessReadsActualNativePaidResultWithoutChangingIt()throws Exception{var mission=(GADataFromRuins)blank(GADataFromRuins.class);var result=new BaseHubMission.HubMissionResult();result.success=true;result.reward=8000;result.xp=1200;set(BaseHubMission.class,mission,"result",result);assertSame(result,CoopMissionResultAccess.result(mission));assertTrue(CoopMissionResultAccess.result(mission).success);assertEquals(8000,CoopMissionResultAccess.result(mission).reward);assertEquals(1200,CoopMissionResultAccess.result(mission).xp);}
    @Test void unfinishedNativeMissionHasNoPaidResult()throws Exception{var mission=(GADataFromRuins)blank(GADataFromRuins.class);assertNull(CoopMissionResultAccess.result(mission));set(BaseHubMission.class,mission,"isBarEvent",true);assertTrue(CoopMissionResultAccess.bar(mission));}
    @Test void legacySurveyAndScanRewardReadersUseTheirOwnNativeFields()throws Exception{var survey=(SurveyPlanetMissionIntel)blank(SurveyPlanetMissionIntel.class);var scan=(AnalyzeEntityMissionIntel)blank(AnalyzeEntityMissionIntel.class);set(SurveyPlanetMissionIntel.class,survey,"reward",4000);set(AnalyzeEntityMissionIntel.class,scan,"reward",9000);assertEquals(4000,CoopMissionResultAccess.explorationReward(survey));assertEquals(9000,CoopMissionResultAccess.explorationReward(scan));}
    @Test void absentInformationTargetDoesNotFabricateAnEntity()throws Exception{var mission=(BlueprintIntel)blank(BlueprintIntel.class);assertNull(CoopMissionResultAccess.informationTarget(mission));}
    @Test void blueprintSystemClueRemainsShareableWithoutAnExactEntity()throws Exception{
        var mission=(BlueprintIntel)blank(BlueprintIntel.class);
        var center=coop.rewards.CoopSharedRewardServiceTest.api(com.fs.starfarer.api.campaign.SectorEntityToken.class,(m,a)->null);
        var system=coop.rewards.CoopSharedRewardServiceTest.api(com.fs.starfarer.api.campaign.StarSystemAPI.class,(m,a)->m.equals("getCenter")?center:null);
        set(BlueprintIntel.class,mission,"system",system);assertSame(center,CoopMissionResultAccess.informationTarget(mission));
    }
    @Test void sharedInformationMapFallsBackToKnownSystemWithoutSpawningTarget(){
        var old=com.fs.starfarer.api.Global.getSector();try{
            var center=coop.rewards.CoopSharedRewardServiceTest.api(com.fs.starfarer.api.campaign.SectorEntityToken.class,(m,a)->null);
            var system=coop.rewards.CoopSharedRewardServiceTest.api(com.fs.starfarer.api.campaign.StarSystemAPI.class,(m,a)->switch(m){case "getCenter"->center;case "getId"->"known-system";default->null;});
            com.fs.starfarer.api.Global.setSector(coop.rewards.CoopSharedRewardServiceTest.api(com.fs.starfarer.api.campaign.SectorAPI.class,(m,a)->m.equals("getStarSystems")?java.util.List.of(system):null));
            var intel=new CoopMissionInformationIntel("clue","蓝图线索","not-generated-yet","目标 · 星系","玩家A","位置情报","known-system");assertSame(center,intel.getMapLocation(null));
        }finally{com.fs.starfarer.api.Global.setSector(old);}
    }

}
