package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopPursuitContextGuardTest {
    com.fs.starfarer.api.FactoryAPI previous;
    com.fs.starfarer.api.SettingsAPI oldSettings;
    SectorAPI oldSector;
    @org.junit.jupiter.api.BeforeEach void factory(){oldSector=com.fs.starfarer.api.Global.getSector();
        var data=api(FleetDataAPI.class,n->n.equals("getMembersListCopy")?java.util.List.of():null);var fleet=api(CampaignFleetAPI.class,n->n.equals("getFleetData")?data:null);com.fs.starfarer.api.Global.setSector(api(SectorAPI.class,n->n.equals("getPlayerFleet")?fleet:null));
        oldSettings=com.fs.starfarer.api.Global.getSettings();com.fs.starfarer.api.Global.setSettings(api(com.fs.starfarer.api.SettingsAPI.class,n->null));previous=com.fs.starfarer.api.Global.getFactory();com.fs.starfarer.api.Global.setFactory(api(com.fs.starfarer.api.FactoryAPI.class,n->n.equals("createCargo")?api(CargoAPI.class,k->null):null));}
    @org.junit.jupiter.api.AfterEach void restore(){com.fs.starfarer.api.Global.setFactory(previous);com.fs.starfarer.api.Global.setSettings(oldSettings);com.fs.starfarer.api.Global.setSector(oldSector); }
    interface Call{Object get(String name);}
    @SuppressWarnings("unchecked") static <T>T api(Class<T> c,Call call){return (T)Proxy.newProxyInstance(c.getClassLoader(),new Class[]{c},(p,m,a)->{Object v=call.get(m.getName());if(v!=null)return v;if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==int.class)return 0;if(m.getReturnType()==float.class)return 0f;return null;});}
    static class Native extends FleetInteractionDialogPluginImpl{
        Object context;int calls;
        @Override public Object getContext(){return context;}
        @Override public void optionSelected(String id,Object data){calls++;}
    }
    @Test void pursuitWithoutACombinedPlayerFleetNeverReachesNativeStartBattle(){var nativePlugin=new Native();nativePlugin.context=api(FleetEncounterContextPlugin.class,n->n.equals("getBattle")?api(BattleAPI.class,k->k.equals("isPlayerInvolved")?true:null):null);var wrapper=new CoopFleetInteractionDialogWrapper(nativePlugin,(d,i,o,c)->false);wrapper.optionSelected("追杀",FleetInteractionDialogPluginImpl.OptionId.PURSUE);assertEquals(0,nativePlugin.calls);}
    @Test void continueIntoBattleWithMissingContextIsAlsoBlocked(){var p=new Native();var wrapper=new CoopFleetInteractionDialogWrapper(p,(d,i,o,c)->false);wrapper.optionSelected("继续",FleetInteractionDialogPluginImpl.OptionId.CONTINUE_INTO_BATTLE);assertEquals(0,p.calls);}
    @Test void aValidRebuiltPursuitStillForwardsTheNativeOption(){
        var fleetData=api(com.fs.starfarer.api.campaign.FleetDataAPI.class,n->n.equals("getNumMembers")?1:null);
        var fleet=api(CampaignFleetAPI.class,n->n.equals("getFleetData")?fleetData:null);
        var battle=api(BattleAPI.class,n->n.equals("isPlayerInvolved")?true:n.equals("getPlayerCombined")||n.equals("getNonPlayerCombined")?fleet:null);
        var p=new Native();p.context=api(FleetEncounterContextPlugin.class,n->n.equals("getBattle")?battle:null);
        var wrapper=new CoopFleetInteractionDialogWrapper(p,(d,i,o,c)->false);wrapper.optionSelected("追杀",FleetInteractionDialogPluginImpl.OptionId.PURSUE);assertEquals(1,p.calls);
    }
    @Test void pursueRequiresFreshBattleConsentButAutoresolveDoesNotBecomeAnEngage(){assertTrue(CoopNexerelinCompat.isBattleStartOption(FleetInteractionDialogPluginImpl.OptionId.PURSUE));assertFalse(CoopNexerelinCompat.isBattleStartOption(FleetInteractionDialogPluginImpl.OptionId.AUTORESOLVE_PURSUE));}
}
