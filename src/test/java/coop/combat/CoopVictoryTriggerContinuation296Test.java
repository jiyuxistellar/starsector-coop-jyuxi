package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.*;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.CrewCompositionAPI;
import com.fs.starfarer.api.impl.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.*;
import coop.net.*;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite native FID option/Bridge/controller composition. The initial page is the
 * observed output boundary after native victory triggers; rule-script execution,
 * graphical controls, combat simulation and multiple computers are not claimed. */
class CoopVictoryTriggerContinuation296Test {
    static final OptionId TRIGGER_CONTINUE=OptionId.CONTINUE_FROM_VICTORY_TRIGGERS;

    static final class Context extends FleetEncounterContext {
        final CampaignFleetAPI player,enemy;
        final DataForEncounterSide friendly,hostile;
        final CargoAPI cargo;
        int generations,reputation;
        Context(CampaignFleetAPI player,CampaignFleetAPI enemy,BattleAPI battle,CargoAPI cargo){
            this.player=player;this.enemy=enemy;this.cargo=cargo;
            friendly=new DataForEncounterSide(player);hostile=new DataForEncounterSide(enemy);setBattle(battle);
        }
        @Override public DataForEncounterSide getDataFor(CampaignFleetAPI fleet){return fleet==player?friendly:hostile;}
        @Override public DataForEncounterSide getWinnerData(){return friendly;}
        @Override public DataForEncounterSide getLoserData(){return hostile;}
        @Override public boolean didPlayerWinLastEngagement(){return true;}
        @Override public boolean didPlayerWinMostRecentBattleOfEncounter(){return true;}
        @Override public boolean hasWinnerAndLoser(){return true;}
        @Override public boolean isBattleOver(){return true;}
        @Override public boolean isEngagedInHostilities(){return true;}
        @Override public EngagementOutcome getLastEngagementOutcome(){return EngagementOutcome.BATTLE_PLAYER_WIN;}
        @Override public CargoAPI getLoot(){return cargo;}
        @Override public int getCreditsLooted(){return 0;}
        @Override public void generateLoot(List<com.fs.starfarer.api.fleet.FleetMemberAPI> recovered,boolean credits){generations++;}
        @Override public boolean adjustPlayerReputation(InteractionDialogAPI dialog,String text,boolean allies,boolean enemies){reputation++;return false;}
        @Override public void setTextPanelForXPGain(TextPanelAPI text){}
    }

    static final class Scene implements AutoCloseable {
        final SettingsAPI oldSettings=Global.getSettings();final FactoryAPI oldFactory=Global.getFactory();
        final Rig room;final List<End> players;final End origin;
        final AtomicReference<InteractionDialogAPI> current=new AtomicReference<>();
        final CoopRemoteHostMenu288Test.Page page=new CoopRemoteHostMenu288Test.Page(current);
        final MutableValue credits=new MutableValue(0),lootCredits=new MutableValue(0);
        final List<CargoStackAPI> stacks=new ArrayList<>();
        final CargoAPI playerCargo,loot;final CampaignFleetAPI player,enemy;
        final BattleAPI battle;final Context context;
        final FleetInteractionDialogPluginImpl nativeMenu;
        final CoopBattleBridge bridge;final CoopFleetInteractionDialogWrapper wrapper;
        final CampaignUIAPI campaign;final SectorAPI sector;
        Scene(int count,int originIndex,boolean shared,boolean hasLoot) throws Exception {
            Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){
                case "getString" -> "Native encounter text";
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            }));
            room=new Rig(count);
            players=room.ends;
            origin=players.get(originIndex);
            room.h.session.recordSeedLock(123,"seed","fp");
            playerCargo=api(CargoAPI.class,(m,a)->switch(m){case "getCredits"->credits;case "getStacksCopy"->List.of();case "isEmpty"->true;default->null;});
            if(hasLoot)stacks.add(api(CargoStackAPI.class,(m,a)->switch(m){
                case "getSize"->20f;case "getType"->CargoAPI.CargoItemType.RESOURCES;case "getData","getDisplayName"->"supplies";default->null;
            }));
            loot=api(CargoAPI.class,(m,a)->switch(m){
                case "getCredits"->lootCredits;case "getStacksCopy"->new ArrayList<>(stacks);case "isEmpty"->stacks.isEmpty();
                case "clear"->{stacks.clear();yield null;}default->null;
            });
            Global.setFactory(api(FactoryAPI.class,(m,a)->switch(m){
                case "createCargo"->loot;case "createCrewComposition"->api(CrewCompositionAPI.class,(n,b)->null);default->null;
            }));
            var data=api(FleetDataAPI.class,(m,a)->switch(m){
                case "getMembersListCopy","getCombatReadyMembersListCopy"->List.of();case "getSnapshot"->new ArrayList<>();default->null;
            });
            var faction=api(FactionAPI.class,(m,a)->Set.of("getEntityNamePrefix","getDisplayName").contains(m)?"Test faction":null);
            var commander=api(PersonAPI.class,(m,a)->m.equals("getName")?new FullName("Test","Captain",FullName.Gender.ANY):null);
            player=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getId"->"player";case "getFleetData"->data;case "getCargo"->playerCargo;case "getFaction"->faction;
                case "getCommander"->commander;case "getName"->"Player fleet";case "isPlayerFleet","isValidPlayerFleet"->true;default->null;
            });
            enemy=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getId"->"npc";case "getFleetData"->data;case "getCargo"->playerCargo;case "getFaction"->faction;
                case "getCommander"->commander;case "getName"->"Enemy fleet";default->null;
            });
            battle=api(BattleAPI.class,(m,a)->switch(m){
                case "getPlayerSide","getPlayerSideSnapshot"->List.of(player);
                case "getNonPlayerSide","getNonPlayerSideSnapshot"->List.of(enemy);
                case "getPlayerCombined"->player;case "getNonPlayerCombined"->enemy;
                case "isPlayerInvolved","isInvolved"->true;default->null;
            });
            campaign=api(CampaignUIAPI.class,(m,a)->switch(m){
                case "getCurrentInteractionDialog"->current.get();case "isShowingDialog"->current.get()!=null;default->null;
            });
            sector=api(SectorAPI.class,(m,a)->switch(m){
                case "getPlayerFleet"->player;case "getCampaignUI"->campaign;case "getPersistentData"->room.saved;default->null;
            });
            Global.setSector(sector);context=new Context(player,enemy,battle,loot);
            var config=new FleetInteractionDialogPluginImpl.FIDConfig();config.printXPToDialog=false;config.withSalvage=true;config.lootCredits=false;
            nativeMenu=new FleetInteractionDialogPluginImpl(config);
            set(nativeMenu,"context",context);set(nativeMenu,"dialog",page.dialog);set(nativeMenu,"options",page.panel);
            set(nativeMenu,"textPanel",page.text);set(nativeMenu,"playerFleet",player);set(nativeMenu,"otherFleet",enemy);
            set(nativeMenu,"creditsLooted","0");
            set(nativeMenu,"firedVictoryTriggers",true);set(nativeMenu,"recoveredCrew",true);set(nativeMenu,"didRecoveryCheck",true);
            set(nativeMenu,"recoverableShips",new ArrayList<>());set(nativeMenu,"storyRecoverableShips",new ArrayList<>());
            bridge=new CoopBattleBridge(room.h.net,room.h.session,room.now::get,new CoopSharedPauseCoordinator());
            wrapper=CoopFleetInteractionCampaignPlugin.wrap(bridge,nativeMenu);page.plugin.set(wrapper);page.target.set(enemy);current.set(page.dialog);
            // This is the native trigger page before its explicit Continue. Nothing adds
            // pursuit/loot options after selection; the concrete native FID does that.
            page.lookupConfirmation=true;page.show(TRIGGER_CONTINUE);wrapper.attachExisting(page.dialog);
            if(shared){
                var replicas=new LinkedHashSet<String>();players.stream().skip(1).forEach(e->replicas.add(e.id()));
                String id=CoopBattleIdentity.createId(room.h.session.sessionId(),room.h.id(),1);
                var transition=CoopCombatPause280Test.activate(bridge,room.h.session,room.h.id(),replicas,id);
                transition.apply(CoopBattleTransition.Action.RETURN_BEGIN,room.h.id(),"WIN",room.now.get());
                for(String replica:replicas)transition.apply(CoopBattleTransition.Action.RETURN_READY,replica,"campaign",room.now.get());
                transition.apply(CoopBattleTransition.Action.RETURN_COMMIT,room.h.id(),"campaign return committed",room.now.get());
                set(bridge,"localBattleId",id);set(bridge,"localBattleActive",false);set(bridge,"sharedEncounterInitiator",origin.id());
                ((Deque<BattleAPI>)get(bridge,"sharedCampaignBattles")).add(battle);
                bridge.onSharedGuestSettlement(page.dialog,api(EngagementResultAPI.class,(m,a)->null));
                assertEquals(new LinkedHashSet<>(players.stream().map(End::id).toList()),bridge.rewardPlayers(page.dialog));
            }else{
                assertEquals(0,originIndex);assertNull(get(bridge,"sharedBattleTransition"));
                assertEquals(Set.of(room.h.id()),bridge.rewardPlayers(page.dialog));
            }
            room.h.net.wire.clear();bridge.refreshEncounterContinuation(page.dialog);
        }
        void use(){Global.setSector(sector);}
        List<Wire> offers(){return room.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION
                &&CoopMessages.payload(w.m()).requiredString("action").equals("OFFER")).toList();}
        CoopMessages.Message offer(){return offers().stream().map(Wire::m).reduce((a,b)->b).orElseThrow(()->new AssertionError("the actual native stage must be offered to its guest initiator"));}
        CoopMessages.Message choose(OptionId choice){
            var guest=new CoopEncounterContinuation(origin.net,origin.session);guest.handle(offer());
            var guestCurrent=new AtomicReference<InteractionDialogAPI>();var guestPage=new CoopRemoteHostMenu288Test.Page(guestCurrent);
            var guestUi=api(CampaignUIAPI.class,(m,a)->{
                if(m.equals("getCurrentInteractionDialog"))return guestCurrent.get();
                if(m.equals("showInteractionDialog")){guestPage.plugin.set((InteractionDialogPlugin)a[0]);guestCurrent.set(guestPage.dialog);guestPage.plugin.get().init(guestPage.dialog);return true;}return null;
            });
            guest.tick(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?guestUi:null));
            assertNotNull(guestPage.plugin.get());assertTrue(guestPage.choices.containsKey(choice));
            guestPage.plugin.get().optionSelected("发起者明确继续",choice);
            return origin.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.ENCOUNTER_CONTINUATION
                    &&CoopMessages.payload(m).requiredString("action").equals("SELECT")).reduce((a,b)->b).orElseThrow();
        }
        @Override public void close(){bridge.close();room.close();Global.setSettings(oldSettings);Global.setFactory(oldFactory);}
    }

    @TestFactory Collection<DynamicTest> everyGuestInitiatorCanAdvanceTheRealNativeVictoryTriggerStage(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3))for(int owner=1;owner<count;owner++)for(boolean loot:List.of(false,true)){
            int size=count,seat=owner;boolean hasLoot=loot;
            tests.add(DynamicTest.dynamicTest(size+"p initiator="+"HABC".charAt(seat)+" host authority loot="+loot,()->{
                try(var scene=new Scene(size,seat,true,hasLoot)){
                    scene.page.waiting();assertEquals(1,scene.offers().size());
                    assertTrue(scene.offers().stream().allMatch(w->w.to().equals(scene.origin.id())),"only the encounter initiator receives the intermediate stage");
                    var first=scene.offer();String oldToken=CoopMessages.payload(first).requiredString("token");
                    assertEquals(List.of(TRIGGER_CONTINUE.name()),CoopCombatEngineReplica.unpack(CoopMessages.payload(first).requiredString("choices")));
                    scene.wrapper.optionSelected("主机不能替发起者选择",TRIGGER_CONTINUE);
                    assertEquals(0,scene.context.generations);assertEquals(0,scene.context.reputation);scene.page.waiting();
                    var selection=scene.choose(TRIGGER_CONTINUE);scene.use();scene.bridge.handle(selection);
                    assertEquals(1,scene.context.generations,"the concrete native winning path generates loot once after explicit guest choice");
                    assertEquals(1,scene.context.reputation);scene.page.waiting();
                    scene.wrapper.advance(.1f); // The next UI frame publishes the new native page after SELECT exits.
                    assertEquals(2,scene.offers().size(),"the real output page needs its own next decision offer");
                    var next=scene.offer();assertNotEquals(oldToken,CoopMessages.payload(next).requiredString("token"));
                    assertEquals(List.of(hasLoot?"CONTINUE_LOOT":"CONTINUE_LEAVE"),CoopCombatEngineReplica.unpack(CoopMessages.payload(next).requiredString("choices")));
                    scene.bridge.handle(selection);scene.bridge.handle(selection);scene.bridge.refreshEncounterContinuation(scene.page.dialog);
                    assertEquals(1,scene.context.generations);assertEquals(1,scene.context.reputation);assertEquals(2,scene.offers().size());scene.page.waiting();
                    assertEquals(hasLoot?1:0,scene.stacks.size(),"the intermediate Continue does not choose or escrow cargo on the owner's behalf");
                }
            }));
        }
        return tests;
    }

    @TestFactory Collection<DynamicTest> hostInitiatedSharedAndUncommittedSoloEncountersKeepTheNativeContinue(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3))for(boolean shared:List.of(false,true))for(boolean loot:List.of(false,true)){
            int size=count;boolean committed=shared,hasLoot=loot;
            tests.add(DynamicTest.dynamicTest(size+"p H initiator shared="+shared+" loot="+loot,()->{
                try(var scene=new Scene(size,0,committed,hasLoot)){
                    assertEquals(Set.of(TRIGGER_CONTINUE),scene.page.choices.keySet());assertTrue(scene.offers().isEmpty());
                    assertEquals(0,scene.context.generations);scene.wrapper.optionSelected("继续",TRIGGER_CONTINUE);
                    assertEquals(1,scene.context.generations);assertEquals(1,scene.context.reputation);
                    assertEquals(Set.of(hasLoot?OptionId.CONTINUE_LOOT:OptionId.LEAVE),scene.page.choices.keySet());
                    assertFalse(scene.page.choices.containsKey("coop.awaitInitiator"));assertTrue(scene.offers().isEmpty());
                    assertTrue(scene.room.h.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.REWARD_POOL));
                }
            }));
        }
        return tests;
    }

    @Test void customConfirmationAndNativeShipPickerDoNotBecomeRemoteFreeOptions() throws Exception {
        try(var scene=new Scene(2,0,false,true)){
            assertTrue(scene.wrapper.canRelayContinuationOption(TRIGGER_CONTINUE),"stock option lookup alone is not a real confirmation");
            scene.page.show(TRIGGER_CONTINUE,OptionId.RECOVERY_SELECT);
            assertFalse(scene.wrapper.canRelayContinuationOption(OptionId.RECOVERY_SELECT));
            var customPage=new CoopRemoteHostMenu288Test.Page(scene.current);scene.current.set(customPage.dialog);
            var custom=new CoopD11BFContinuationTest.Menu(scene.nativeMenu.getContext());
            var wrapper=new CoopFleetInteractionDialogWrapper(custom,null);customPage.plugin.set(wrapper);
            customPage.lookupConfirmation=true;customPage.show(TRIGGER_CONTINUE);wrapper.attachExisting(customPage.dialog);
            assertFalse(wrapper.canRelayContinuationOption(TRIGGER_CONTINUE),"a custom confirmation keeps its native owner");
            var controller=new CoopEncounterContinuation(scene.room.h.net,scene.room.h.session);
            assertFalse(controller.offerCopy(customPage.dialog,scene.room.a.id()));assertEquals(0,custom.calls);
            assertEquals(Set.of(TRIGGER_CONTINUE),customPage.choices.keySet());assertTrue(scene.offers().isEmpty());
        }
    }
}
