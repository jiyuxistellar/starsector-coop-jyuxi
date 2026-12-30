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
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void soloChildLootDismissedAfterOptionMustCreditOnlyDeployedParentOnce(boolean inline) throws Exception {
        replay(OptionId.CONTINUE_LOOT,null,true,true,inline);
    }
    private static void replay(OptionId first,OptionId next,boolean unusedB,boolean bound) throws Exception {
        replay(first,next,unusedB,bound,null);
    }
    private static void replay(OptionId first,OptionId next,boolean unusedB,boolean bound,Boolean dismissInline) throws Exception {
        try (var p=new CoopD11BKExperienceTest.Game(3)) {
            p.host.use();
            var service=p.host.rewards;
            var battle=Coop274RecoverySettlementTest.battle();
            var parent=Set.of(p.host.id(),p.a.id(),p.b.id());
            var child=dismissInline==null ? Set.of(p.host.id(),p.a.id()) : Set.of(p.host.id());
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
            var captured=new java.util.concurrent.atomic.AtomicReference<CoreInteractionListener>();
            var visual=api(VisualPanelAPI.class,(name,args)->{
                if(name.equals("showLoot")) {
                    captured.set((CoreInteractionListener)args[args.length-1]);
                    if(Boolean.TRUE.equals(dismissInline))captured.get().coreUIDismissed();
                }
                return null;
            });
            var dialog=api(InteractionDialogAPI.class,(name,args)->name.equals("getOptionPanel")?panel:
                    name.equals("getVisualPanel")?visual:null);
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
                choices.clear();
                if(dismissInline==null)p.xp(p.host).xp+=80384;
                else ((InteractionDialogAPI)cached).getVisualPanel().showLoot("Salvaged",null,true,
                        ()->p.xp(p.host).xp+=80384);
            });
            if (dismissInline!=null) {
                assertNotNull(captured.get());
                if(!dismissInline) {
                    assertEquals(0,p.xp(p.host).xp);
                    p.xp(p.host).xp+=100; // unrelated gain while picker visible
                    captured.get().coreUIDismissed();
                    p.xp(p.host).xp-=100;
                }
                captured.get().coreUIDismissed(); // repeated UI signal must not duplicate native or remote XP
                assertEquals(80384,p.xp(p.host).xp);
            }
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
