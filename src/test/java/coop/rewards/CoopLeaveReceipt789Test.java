package coop.rewards;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopLeaveReceipt789Test {
    @Test void reputationDetourAfterDefeatMustKeepFirstRoundExperienceForAbsentB() throws Exception {
        replay(OptionId.LEAVE, OptionId.CONTINUE_LEAVE, false);
    }
    @Test void lootThenLeaveCanOpenAnotherNativePanel() throws Exception {
        replay(OptionId.LOOT_THEN_LEAVE, OptionId.CONTINUE_LOOT, false);
    }
    @Test void nonDeployerMayNotInheritExperienceFromAnIntermediateMenu() throws Exception {
        replay(OptionId.LEAVE, OptionId.CONTINUE_LEAVE, true);
    }
    @Test void ordinaryFinalLeaveStillReleasesAndAccountsOnce() throws Exception {
        replay(OptionId.LEAVE, null, false);
    }

    @Test void lateNexInstallCannotLoseBWhenLeaveShowsContinue() throws Exception {
        replay(OptionId.LEAVE,OptionId.CONTINUE_LEAVE,false,false);
    }
    private static void replay(OptionId first,OptionId next,boolean unusedB) throws Exception {
        replay(first,next,unusedB,true);
    }
    private static void replay(OptionId first,OptionId next,boolean unusedB,boolean bound) throws Exception {
        try (var p=new CoopD11BKExperienceTest.Game(3)) {
            p.host.use();
            var service=p.host.rewards;
            var battle=Coop274RecoverySettlementTest.battle();
            var parent=Set.of(p.host.id(),p.a.id(),p.b.id());
            var child=Set.of(p.host.id(),p.a.id());
            service.bindRecoveryEncounter(battle,"parent",parent,"");
            if (unusedB) assertTrue(service.markUnusedSeat(battle,"parent",p.b.id()));
            service.nativeLosses(battle,List.of(CoopRoundCustody033Test.enemy("first-casualty")));
            service.finishRecoveryRound(battle);
            service.bindRecoveryEncounter(battle,"pursuit",child,"",true);
            service.finishRecoveryRound(battle);
            var original=Global.getFactory();
            FleetEncounterContext context;
            try {
                Global.setFactory(api(FactoryAPI.class,(name,args)->name.equals("createCargo")?api(CargoAPI.class,(m,a)->m.equals("getStacksCopy")?List.of():m.equals("getCredits")?new com.fs.starfarer.api.util.MutableValue(0):null):null));
                context=new FleetEncounterContext(){
                    @Override public DataForEncounterSide getDataFor(CampaignFleetAPI f){return null;}
                };
            } finally {Global.setFactory(original);}
            context.setBattle(battle);
            var plugin=api(InteractionDialogPlugin.class,(name,args)->name.equals("getContext")?context:null);
            var choices=new HashSet<OptionId>();
            var panel=api(OptionPanelAPI.class,(name,args)->name.equals("hasOption")&&choices.contains(args[0]));
            var dialog=api(InteractionDialogAPI.class,(name,args)->name.equals("getOptionPanel")?panel:null);
            var type=Class.forName("coop.compat.CoopNativeRewardHooks");
            // The normal RC8 dialog caches the wrapper during init. Late installation
            // uses a separate direct cargo transfer, tested in CoopD11AMLateRewardTest.
            var bind=type.getDeclaredMethod("bind",InteractionDialogPlugin.class,InteractionDialogAPI.class);
            bind.setAccessible(true);
            var cached=bound?bind.invoke(null,plugin,dialog):null;
            var hook=type.getDeclaredMethod("run",
                    InteractionDialogPlugin.class,InteractionDialogAPI.class,CoopSharedRewardService.class,Set.class,Object.class,String.class,Runnable.class);
            hook.setAccessible(true);
            boolean releasedEarly=false;
            if (next!=null) {
                hook.invoke(null,plugin,dialog,service,child,first,"",(Runnable)()->choices.add(next));
                releasedEarly=service.recoveryReleased(battle);
                assertEquals(0,p.xp(p.host).xp);
            }
            var terminal=next==null?first:next;
            hook.invoke(null,plugin,dialog,service,child,terminal,"",(Runnable)()->{
                choices.clear();p.xp(p.host).xp+=80384;
            });
            if (terminal==OptionId.CONTINUE_LOOT)
                hook.invoke(null,plugin,dialog,service,child,OptionId.LEAVE,"",(Runnable)()->{});
            java.lang.ref.Reference.reachabilityFence(cached);
            assertTrue(service.recoveryReleased(battle));
            p.deliverAll();
            p.deliverAll();
            assertEquals(80384,p.xp(p.host).xp);
            assertEquals(80384,p.xp(p.a).xp);
            assertEquals(unusedB?0:80384,p.xp(p.b).xp);
            assertEquals(unusedB?0:1,p.xp(p.b).adds);
            assertFalse(releasedEarly,"not a terminal return while RC8 still shows a follow-up");
        }
    }
}
