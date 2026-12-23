package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.rewards.CoopMissionPolicy.Component;
import coop.rewards.CoopRewardJson.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Component-level regressions: financial awards are independent of narrative tokens/abilities. */
class CoopD11DORewardComponentsTest {
    static final String TJ="com.fs.starfarer.api.impl.campaign.missions.academy.GATransverseJump",RH="com.fs.starfarer.api.impl.campaign.missions.academy.GAReturnHamatsu";
    @Test void narrativeContextAllowsAuditedNormalMoneyAndExperience(){for(String name:List.of(TJ,RH)){assertTrue(CoopMissionPolicy.isStoryTask(name));assertEquals(CoopMissionPolicy.Kind.STORY_REWARD,CoopMissionPolicy.forClass(name));assertTrue(CoopMissionPolicy.sharesComponent(name,Component.CREDITS));assertTrue(CoopMissionPolicy.sharesComponent(name,Component.EXPERIENCE));}}
    @Test void everySharedTaskWithholdsProgressionItemsAbilitiesAndNextStages(){for(String name:CoopMissionPolicy.supported().keySet())for(Component component:List.of(Component.PROGRESSION_ITEM,Component.ABILITY_UNLOCK,Component.STORY_PROGRESS))assertFalse(CoopMissionPolicy.sharesComponent(name,component),name+":"+component);}
    @Test void allTwoThreeFourPlayerRolesShareNarrativeScalarAwardsWithoutReplayingNativePayment(){for(String name:List.of(TJ,RH))for(int count=2;count<=4;count++)for(int actor=0;actor<count;actor++)try(var r=new CoopD11DMMissionRewardsTest.Rig(count)){
        var who=r.ends.get(actor);var task=r.begin(who,name,true);r.finish(who,task);r.assertPaid(8000,1200);assertEquals(0,r.game.get(who).awards);
    }}
    @Test void receiverRejectsProgressionPayloadEvenWhenMoneyAndAuthorityAreValid(){try(var r=new CoopD11DMMissionRewardsTest.Rig(3)){
        var task=r.begin(r.party.a,TJ,true);r.finish(r.party.a,task);var p=r.hostRow();
        for(String field:CoopMissionPolicy.forbiddenGrantFields()){
            var bad=new ObjectValue(p.toString()).put("action","TASK_GRANT").put("player",r.party.b.id()).put(field,new ArrayValue(List.of("fracture_jump","gate_travel","quest_only_token")));
            assertThrows(IllegalArgumentException.class,()->r.managers.get(r.party.b).handle("TASK_GRANT",bad,r.party.host.id()),field);
        }
        r.assertPaid(8000,1200);
    }}
    @Test void hostRejectsObjectBearingRegistrationBeforeAnyGrantIsCreated(){try(var r=new CoopD11DMMissionRewardsTest.Rig(3)){
        var task=r.begin(r.party.a,RH,true);r.finish(r.party.a,task);var p=r.hostRow();int size=r.game.get(r.party.host).store(CoopSharedMissionRewards.HOST).size();
        for(String field:CoopMissionPolicy.forbiddenGrantFields()){
            var bad=new ObjectValue(p.toString()).put("id",UUID.randomUUID().toString()).put("credits",0).put("xp",0).put(field,new ArrayValue());
            assertThrows(IllegalArgumentException.class,()->r.managers.get(r.party.host).handle("TASK_REGISTER",bad,r.party.a.id()),field);
        }
        assertEquals(size,r.game.get(r.party.host).store(CoopSharedMissionRewards.HOST).size());
    }}
    @Test void nativeFinancialApplicationCannotWriteCargoAbilitiesSkillsOrWorldFlags(){var before=Global.getSector();try{
        var credits=new MutableValue(0);long[] xp={0};var calls=new ArrayList<String>();
        var cargo=api(CargoAPI.class,(m,a)->{if(m.equals("getCredits"))return credits;throw new AssertionError("financial grant touched cargo objects: "+m);});
        var fleet=api(CampaignFleetAPI.class,(m,a)->{if(m.equals("getCargo"))return cargo;throw new AssertionError("financial grant touched fleet state: "+m);});
        var stats=api(MutableCharacterStatsAPI.class,(m,a)->switch(m){case "addXP"->{
            assertEquals(List.of(true,true,false),Arrays.asList(a[2],a[3],a[4]));
            xp[0]+=(long)a[0];calls.add("addXP");yield null;
        }case "levelUpIfNeeded"->{calls.add("levelUpIfNeeded");yield null;}default->throw new AssertionError("financial grant touched a skill: "+m);});
        Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->fleet;case "getPlayerStats"->stats;default->throw new AssertionError("financial grant touched progression/world state: "+m);}));
        var payout = new CoopSharedMissionRewards.NativeEngine();
        payout.addCredits(8000);
        payout.addExperience(1200);
        payout.finishExperience();
        assertEquals(8000,credits.get());assertEquals(1200,xp[0]);assertEquals(List.of("addXP","levelUpIfNeeded"),calls);
    }finally{Global.setSector(before);}}
    @Test void unknownStoryPaymentPathRemainsPendingRatherThanAutomaticallyEnablingWholeMission(){String gates="com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates";assertTrue(CoopMissionPolicy.isStoryTask(gates));assertNull(CoopMissionPolicy.forClass(gates));assertFalse(CoopMissionPolicy.sharesComponent(gates,Component.ABILITY_UNLOCK));}
    @Test void ordinaryPrivateTransactionsKeepTheirExistingMoneyOwnership(){for(String name:CoopMissionPolicy.supported().keySet())if(CoopMissionPolicy.forClass(name)==CoopMissionPolicy.Kind.PRIVATE){assertFalse(CoopMissionPolicy.sharesComponent(name,Component.CREDITS));assertFalse(CoopMissionPolicy.sharesComponent(name,Component.EXPERIENCE));}}
}
