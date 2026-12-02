package coop.rewards;
import org.junit.jupiter.api.Test;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import static coop.rewards.CoopD11DMNativeMissionAccessTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11DNMissionPolicyTest {
    static final String M="com.fs.starfarer.api.impl.campaign.missions.";
    @Test void narrativeClassificationRefersToRealVanillaClasses()throws Exception{assertEquals(20,CoopMissionPolicy.storyTasks().size());for(var name:CoopMissionPolicy.storyTasks())assertTrue(BaseHubMission.class.isAssignableFrom(Class.forName(name,false,getClass().getClassLoader())),name);}
    @Test void narrativeClassificationDoesNotAutomaticallyEnableUnauditedFinancialPaths(){for(var name:CoopMissionPolicy.storyTasks()){var policy=CoopMissionPolicy.forClass(name);if(policy!=null)assertEquals(CoopMissionPolicy.Kind.STORY_REWARD,policy);assertFalse(CoopMissionPolicy.acceptsSpec(name,"gaData"));}}
    @Test void auditedOrdinaryContractsAreEnabled(){assertEquals(CoopMissionPolicy.Kind.MILITARY,CoopMissionPolicy.forClass(M+"SpySatDeployment"));assertEquals(CoopMissionPolicy.Kind.PASSENGERS,CoopMissionPolicy.forClass(M+"JailbreakMission"));assertEquals(CoopMissionPolicy.Kind.EXPLORATION,CoopMissionPolicy.forClass(M+"academy.GABuyArtifact"));assertEquals(CoopMissionPolicy.Kind.CARGO,CoopMissionPolicy.forClass(M+"ProcurementMission"));assertEquals(CoopMissionPolicy.Kind.CARGO,CoopMissionPolicy.forClass("com.fs.starfarer.api.impl.campaign.intel.ProcurementMissionIntel"));}
    @Test void privateOrdersAndPaidServicesNeverBecomeSharedRewardMissions(){for(var name:new String[]{"CommodityProductionMission","CustomProductionContract","HijackingMission","SecurityCodes"})assertEquals(CoopMissionPolicy.Kind.PRIVATE,CoopMissionPolicy.forClass(M+name));}
    @Test void aModOrStorySpecCannotReuseAnAuditedClassToEnableGenericRewardSharing(){assertTrue(CoopMissionPolicy.acceptsSpec(M+"academy.GADataFromRuins","gaData"));assertFalse(CoopMissionPolicy.acceptsSpec(M+"academy.GADataFromRuins","gaATG"));assertFalse(CoopMissionPolicy.acceptsSpec(M+"academy.GADataFromRuins","mod_story_reward"));assertFalse(CoopMissionPolicy.acceptsSpec(M+"academy.GADataFromRuins",null));}
    @Test void nativeReaderExcludesRepurposedStorySpecBeforeAnyRewardOrTargetReads()throws Exception{var mission=(GADataFromRuins)blank(GADataFromRuins.class);mission.setMissionId("gaATG");assertNull(new CoopSharedMissionRewards.NativeEngine().read(mission));}
    @Test void narrativeSharedContractsAreLimitedToTheirAuditedFinancialComponent(){for(var entry:CoopMissionPolicy.supported().entrySet())if(CoopMissionPolicy.isStoryTask(entry.getKey())){assertEquals(CoopMissionPolicy.Kind.STORY_REWARD,entry.getValue());assertFalse(CoopMissionPolicy.sharesComponent(entry.getKey(),CoopMissionPolicy.Component.PROGRESSION_ITEM));assertFalse(CoopMissionPolicy.sharesComponent(entry.getKey(),CoopMissionPolicy.Component.ABILITY_UNLOCK));}}
}
