package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopFleetInteractionCampaignPlugin;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopDefeatPromptLifecycle121Test.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** F18/F30/F37 host return. Offline RC8 terminal effects, not a native campaign respawn. */
class CoopWipedHostSurvivorReturnTest {
    @ParameterizedTest @ValueSource(strings={"LOSS","LOSS-REP","DISENGAGED","LOSS-MIXED","LOSS-DROP"})
    void mandatoryExitOnlyAfterLossAndNoPersonalChoice(String path)throws Exception{
        String version=System.getProperty("coop.test.nexConfig")==null?"":"0.12.2d";
        for(int seats:List.of(2,3))one(version,seats,path);
    }
    private void one(String version,int seats,String path)throws Exception{
        try(var scene=new CoopRemoteHostMenu288Test.Scene(seats,true)){
            if(seats==2){scene.room.h.session.removePeer(scene.room.b.id());scene.room.h.session.removePeer(scene.room.c.id());}
            installSettings(version);
            var h=scene.room.h;var a=scene.room.a;
            var player=fleet("wiped host",false);var enemy=fleet("surviving enemy",true);
            var sector=api(SectorAPI.class,(m,v)->switch(m){
                case "getPlayerFleet"->player;case "getCampaignUI"->scene.ui;
                case "getPersistentData"->scene.room.saved;default->null;
            });
            Global.setSector(sector);
            var effects=new int[2];
            boolean rep=path.equals("LOSS-REP"),retreat=path.equals("DISENGAGED"),mixed=path.equals("LOSS-MIXED");
            var context=new FleetEncounterContext(){
                @Override public boolean adjustPlayerReputation(InteractionDialogAPI d,String text,boolean allies,boolean enemies){
                    effects[0]++;return rep;
                }
                @Override public boolean isBattleOver(){return true;}
                @Override public boolean hasWinnerAndLoser(){return true;}
                @Override public EngagementOutcome getLastEngagementOutcome(){return EngagementOutcome.BATTLE_ENEMY_WIN;}
                @Override public void setTextPanelForXPGain(TextPanelAPI text){}
                @Override public void applyAfterBattleEffectsIfThereWasABattle(){effects[1]++;}
            };
            context.setBattle(scene.battle);
            var conf=new FleetInteractionDialogPluginImpl.FIDConfig();conf.printXPToDialog=false;conf.dismissOnLeave=true;
            var nativePlugin=nativeMenu(version,conf);
            set(nativePlugin,"context",context);set(nativePlugin,"dialog",scene.page.dialog);
            set(nativePlugin,"options",scene.page.panel);set(nativePlugin,"textPanel",scene.page.text);
            set(nativePlugin,"playerFleet",player);set(nativePlugin,"otherFleet",enemy);
            set(nativePlugin,"creditsLooted","0");set(nativePlugin,"cleanedUp",true);
            var wrapper=CoopFleetInteractionCampaignPlugin.wrap(scene.bridge,nativePlugin);
            scene.page.plugin.set(wrapper);scene.page.target.set(enemy);wrapper.attachExisting(scene.page.dialog);
            scene.page.show(OptionId.LEAVE);scene.bridge.refreshEncounterContinuation(scene.page.dialog);
            assertEquals(0,effects[1]);assertEquals(0,scene.offers());
            scene.returned(retreat?"DISENGAGED":"LOSS");
            String round=(String)get(scene.bridge,"localBattleId");
            var rewards=scene.bridge.sharedRewards(scene.page.dialog);
            var transition=(CoopBattleTransition)get(scene.bridge,"sharedBattleTransition");
            rewards.bindRecoveryEncounter(scene.battle,round,transition.committedRound().rewardPlayers(),"");
            set(scene.bridge,"recoveryBattle",scene.battle);set(scene.bridge,"recoveryRound",round);
            var survivor=api(FleetMemberAPI.class,(m,v)->m.equals("getId")?"A-mirror":null);
            var ship=api(ShipAPI.class,(m,v)->switch(m){
                case "getFleetMember"->survivor;case "getHitpoints"->53f;case "getMaxHitpoints"->100f;
                case "getCurrentCR"->.61f;default->null;
            });
            rewards.observeRecoveryParticipant(scene.battle,round,new CoopBattleEntityId(a.id(),"fleet-member:A-home").wireKey(),ship);
            var side=api(EngagementResultForFleetAPI.class,(m,v)->switch(m){
                case "getRetreated"->List.of(survivor);case "getDestroyed","getDisabled","getDeployed"->List.of();default->null;
            });
            var result=api(EngagementResultAPI.class,(m,v)->switch(m){
                case "getBattle"->scene.battle;case "getLoserResult"->side;default->null;
            });
            if(path.equals("LOSS-DROP")){
                scene.bridge.observeDelegatedDrop(h.session.sessionId(),a.id(),a.session.peerSessionId(),65000);
                h.net.connected.remove(a.id());h.session.peerRegistry().markReconnecting(a.id());
            }
            scene.bridge.onSharedGuestSettlement(scene.page.dialog,result);
            var sealed=rewards.finishRecoveryRound(scene.battle);
            assertEquals(List.of(new CoopAllyBattleOutcome.Survivor("A-home",.53f,.61f)),sealed.stream()
                    .filter(o->o.ownerPlayerId().equals(a.id())).findFirst().orElseThrow().survivors());
            String ledger="shared:"+round+":"+a.id();
            var first=Map.copyOf((Map<?,?>)scene.room.saved.get("coop.ownerLossOutbox.v1"));
            var proof=new org.json.JSONObject((String)first.get(ledger));
            var actual=new org.json.JSONObject(proof.getString("payload"));
            assertEquals(ledger,actual.getString("ledgerId"));
            assertEquals(a.id(),actual.getString("ownerPlayerId"));assertEquals(h.id(),actual.getString("pilotPlayerId"));
            assertEquals(List.of("A-home","0.53","0.61"),coop.campaign.CoopDelimited.split(actual.getString("survivors")));
            assertEquals("",actual.getString("destroyed"));
            set(scene.bridge,"localBattleActive",false);
            wrapper.runNativeCall(false,()->{
                if(mixed)scene.page.show(OptionId.LEAVE,OptionId.RECOVERY_SELECT);
                else scene.page.show(OptionId.LEAVE);
            });
            for(int frame=0;frame<3;frame++)scene.bridge.refreshEncounterContinuation(scene.page.dialog);
            if(retreat||mixed){
                assertEquals(0,effects[1],"a retreat or unresolved personal choice does not prove a mandatory exit");
                assertSame(scene.page.dialog,scene.current.get());
                if(retreat){
                    scene.page.waiting();
                    var select=scene.select(OptionId.CONTINUE_LEAVE);
                    wrapper.optionSelected("late H",OptionId.LEAVE);assertEquals(0,effects[1]);
                    scene.bridge.handle(select);scene.bridge.handle(select);
                    assertEquals(1,effects[0]);assertEquals(1,effects[1]);assertEquals(1,scene.page.dismissed);
                }
            }else {
                assertEquals(1,effects[1],"wiped host must complete only the mandatory terminal effects");
                assertEquals(1,effects[0]);assertEquals(1,scene.page.dismissed);
                assertEquals(0,scene.offers(),"mandatory exit cannot require a returned guest to choose");
            }
            rewards.finishRecoveryRound(scene.battle);
            assertEquals(first,scene.room.saved.get("coop.ownerLossOutbox.v1"));
            System.out.println("F37 seats="+seats+" nex="+version+" case="+path+" terminal="+effects[1]+" survivor=.53/.61");
        }
    }
}
