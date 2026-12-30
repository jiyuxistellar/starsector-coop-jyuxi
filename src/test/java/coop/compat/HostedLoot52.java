package coop.compat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.combat.CoopBattleBridge;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

/** Stub the engine side of the panel, retain the actual bound reward delegate. */
public final class HostedLoot52 {
    public static CoreInteractionListener dismiss(CoopBattleBridge host, BattleAPI battle,String owner,Runnable action)throws Exception{
        CoopD11BDRecoveryTest.initialize();
        var old=Global.getFactory();
        FleetEncounterContext context;
        try{
            Global.setFactory(proxy(FactoryAPI.class,(m,a)->m.equals("createCargo")?proxy(CargoAPI.class,(n,b)->null):null));
            context=new FleetEncounterContext(){
            @Override public boolean didPlayerWinLastEngagement(){return true;}
            @Override public FleetEncounterContextPlugin.DataForEncounterSide getDataFor(CampaignFleetAPI fleet){return null;}
            };
        }finally{Global.setFactory(old);}
        context.setBattle(battle);
        var plugin=proxy(InteractionDialogPlugin.class,(m,a)->m.equals("getContext")?context:null);
        var dismissal=new AtomicReference<CoreInteractionListener>();
        var panel=proxy(VisualPanelAPI.class,(m,a)->{
            if(m.equals("showLoot"))dismissal.set((CoreInteractionListener)a[a.length-1]);
            return null;
        });
        var dialog=proxy(InteractionDialogAPI.class,(m,a)->switch(m){
            case "getPlugin"->plugin;
            case "getVisualPanel"->panel;
            default->null;
        });
        var wrapped=CoopNativeRewardHooks.bind(plugin,dialog);
        assertEquals(Set.of(owner),host.rewardPlayers(dialog));
        var rewards=host.sharedRewards(dialog);
        assertNotNull(rewards);
        CoopNativeRewardHooks.run(plugin,dialog,rewards,host.rewardPlayers(dialog),OptionId.CONTINUE_LOOT,"",
                ()->wrapped.getVisualPanel().showLoot("loot",proxy(CargoAPI.class,(m,a)->null),true,action::run));
        assertNotNull(dismissal.get(),"host-only victory must keep the native picker");
        dismissal.get().coreUIDismissed();dismissal.get().coreUIDismissed();
        assertFalse(CoopRewardUiGuard.active(dialog));
        return dismissal.get();
    }
}
