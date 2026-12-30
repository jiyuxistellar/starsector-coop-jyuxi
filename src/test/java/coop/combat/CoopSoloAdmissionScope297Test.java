package coop.combat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.*;
import coop.net.CoopMessages;
import coop.rewards.CoopSharedRewardService;
import java.util.*;
import org.junit.jupiter.api.*;
import org.json.JSONObject;
import org.json.JSONArray;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static org.junit.jupiter.api.Assertions.*;

/** S53 draft addendum v3. Finite first-native-frame/dialog/actual-consent composition;
 * native first-frame and returned-outcome API boundaries are supplied, without a combat engine. */
class CoopSoloAdmissionScope297Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    @BeforeEach void setup(){settings.setup();}
    @AfterEach void restore(){settings.reset();}

    static CoopBattleTransition model(CoopBattleBridge bridge) throws Exception {
        return (CoopBattleTransition)get(bridge,"sharedBattleTransition");
    }
    static List<Wire> offers(Rig room){return room.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION
            &&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.OFFER).toList();}
    static void begin(CoopFreshPursuitInvitation297Test.Host host,CoopBattleBridge bridge,String target) throws Exception {
        host.use();call(bridge,"beginLocalBattle",new Class<?>[]{CombatEngineAPI.class,CoopMessages.BattleKind.class,String.class,List.class},
                null,CoopMessages.BattleKind.PLAYER,"enemy",List.of(target));
        assertEquals(true,get(bridge,"localBattleActive"),"this is the actual native first-frame observer, not a manually constructed OFFER");
    }
    static List<CoopInvitationConsent294Test.Screen> prompts(CoopFreshPursuitInvitation297Test.Host host,CoopBattleBridge source) throws Exception {
        var screens=new ArrayList<CoopInvitationConsent294Test.Screen>();String id=model(source).transitionId();
        assertEquals(CoopBattleTransition.Phase.OFFERED,model(source).phase());
        assertEquals(new LinkedHashSet<>(host.all.subList(1,host.all.size()).stream().map(End::id).toList()),
                new LinkedHashSet<>(offers(host.room).stream().map(host::recipient).toList()));
        for(End guest:host.all.subList(1,host.all.size())){
            var actual=offers(host.room).stream().filter(w->host.recipient(w).equals(guest.id())
                    &&CoopMessages.parseBattleTransition(w.m()).transitionId().equals(id)).map(Wire::m).reduce((a,b)->b).orElseThrow();
            var screen=new CoopInvitationConsent294Test.Screen(guest,host.room,false);screens.add(screen);
            screen.show();screen.bridge.handle(actual);CoopInvitationConsent294Test.waiting(screen,guest);screen.prompt();
            assertEquals(1,screen.prompts.size());
        }
        host.use();return screens;
    }
    static void declineAll(CoopFreshPursuitInvitation297Test.Host host,CoopBattleBridge source,List<CoopInvitationConsent294Test.Screen> screens) throws Exception {
        for(int i=1;i<host.all.size();i++){
            var screen=screens.get(i-1);var guest=host.all.get(i);screen.show();
            screen.prompts.get(0).optionSelected("明确拒绝",CoopBattleJoinDialog.DECLINE);
            assertEquals(1,CoopInvitationConsent294Test.actions(guest,CoopMessages.BattleTransitionAction.ABORT));
            host.use();for(var wire:new ArrayList<>(guest.net.wire))if(wire.m().type()==CoopMessages.Type.BATTLE_TRANSITION)source.handle(wire.m());
        }
        assertEquals(CoopBattleTransition.Phase.ABORTED,model(source).phase());host.use();
    }
    static void declineAnUnstartedEncounter(CoopFreshPursuitInvitation297Test.Host host,CoopFreshPursuitInvitation297Test.Stage stage) throws Exception {
        host.use();stage.page.show(OptionId.ENGAGE,OptionId.LEAVE);stage.wrapper.optionSelected("普通接敌",OptionId.ENGAGE);
        var screens=prompts(host,host.bridge);try{declineAll(host,host.bridge,screens);}finally{CoopFreshPursuitInvitation297Test.closeScreens(screens);}
        // No native first frame has occurred. Closing now must not leave a room-wide
        // exemption that can be consumed by a different Battle or next encounter.
        assertEquals(false,get(host.bridge,"localBattleActive"));assertTrue(stage.menu.selected.isEmpty());
        host.use();stage.dialog.dismiss();assertNull(host.current.get());host.room.h.net.wire.clear();
    }

    @TestFactory Collection<DynamicTest> anUnstartedDeclinedEncounterCannotSuppressTheNextLateOnlyOffer(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(boolean sameTarget:List.of(false,true)){
            int size=count;tests.add(DynamicTest.dynamicTest(size+"p stale declined scope, late-only same target="+sameTarget,()->{
                try(var room=new Rig();var host=new CoopFreshPursuitInvitation297Test.Host(room,size)){
                    var old=host.stage("npc");declineAnUnstartedEncounter(host,old);
                    var next=host.stage(sameTarget?"npc":"other-npc");assertNotSame(old.battle,next.battle);
                    begin(host,host.bridge,next.targetId);
                    var screens=prompts(host,host.bridge);try{
                        assertEquals(0,next.menu.pursuits());
                        for(var wire:offers(room))assertEquals("host battle scene started",CoopMessages.parseBattleTransition(wire.m()).reason());
                    }finally{CoopFreshPursuitInvitation297Test.closeScreens(screens);}
                }
            }));
        }
        return tests;
    }

    @TestFactory Collection<DynamicTest> aFreshNormalOfferRetiresTheOldDeclinedAdmission(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(boolean sameTarget:List.of(false,true)){
            int size=count;tests.add(DynamicTest.dynamicTest(size+"p old decline then normal fresh offer, same target="+sameTarget,()->{
                try(var room=new Rig();var host=new CoopFreshPursuitInvitation297Test.Host(room,size)){
                    var old=host.stage("npc");declineAnUnstartedEncounter(host,old);
                    var next=host.stage(sameTarget?"npc":"other-npc");next.page.show(OptionId.ENGAGE,OptionId.LEAVE);
                    host.use();next.wrapper.optionSelected("新的普通接敌",OptionId.ENGAGE);
                    var screens=prompts(host,host.bridge);try{
                        assertTrue(next.menu.selected.isEmpty());assertTrue(next.wrapper.hasDeferredEngage());
                        assertEquals("",get(host.bridge,"hostSoloDeclinedBattleId"),"a new ordinary OFFER must retire the previous declined admission marker");
                    }finally{CoopFreshPursuitInvitation297Test.closeScreens(screens);}
                }
            }));
        }
        return tests;
    }

    @TestFactory Collection<DynamicTest> decliningALateOfferSealsTheActualSoloEncounterForItsReturn(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4)){int size=count;tests.add(DynamicTest.dynamicTest(size+"p late offer explicitly declined, actual solo return",()->{
            try(var room=new Rig();var host=new CoopFreshPursuitInvitation297Test.Host(room,size)){
                var stage=host.stage("npc");begin(host,host.bridge,stage.targetId);
                var screens=prompts(host,host.bridge);try{
                    declineAll(host,host.bridge,screens);assertEquals(true,get(host.bridge,"localBattleActive"));
                    assertSame(stage.battle,host.player.getBattle());
                    set(host.bridge,"localBattleActive",false); // Observed native tactical return, no new Battle object.
                    stage.context.set(new CoopFreshPursuitInvitation297Test.ReturnedContext(stage.battle));
                    stage.page.show(OptionId.PURSUE,OptionId.LET_THEM_GO);
                    host.use();host.bridge.onSharedGuestSettlement(stage.dialog,api(EngagementResultAPI.class,(m,a)->null));
                    room.h.net.wire.clear();stage.wrapper.optionSelected("本次已明确拒绝后的原生追击",OptionId.PURSUE);
                    assertEquals(1,stage.menu.pursuits());assertTrue(offers(room).isEmpty());
                    assertEquals(Set.of(room.h.id()),host.bridge.rewardPlayers(stage.dialog));
                }finally{CoopFreshPursuitInvitation297Test.closeScreens(screens);}
            }
        }));}
        return tests;
    }

    @TestFactory Collection<DynamicTest> marketAdmissionWaitsForItsOwnDialogNativeBattleAndTarget(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(String path:List.of("matching","different-dialog","different-target")){
            int size=count;tests.add(DynamicTest.dynamicTest(size+"p mktEngage no Battle yet, native first frame "+path,()->{
                try(var room=new Rig();var host=new CoopFreshPursuitInvitation297Test.Host(room,size)){
                    var market=new CoopD11CSStationInitialTest.UI(room.h,room,"market");
                    host.currentBattle.set(null);host.current.set(market.dialog);host.use();
                    assertNull(host.player.getBattle(),"the market entry has no preconstructed native player Battle");
                    market.wrapper.optionSelected("进攻空间站", "mktEngage");
                    String target=((List<String>)get(market.bridge,"sharedTransitionNpcFleetIds")).get(0);
                    var screens=prompts(host,market.bridge);try{declineAll(host,market.bridge,screens);}finally{CoopFreshPursuitInvitation297Test.closeScreens(screens);}
                    market.wrapper.advance(.016f);assertTrue(market.nativeCalls.contains("mktEngage"));
                    assertNull(host.player.getBattle());assertEquals(false,get(market.bridge,"localBattleActive"));
                    var nativeStage=host.stage(path.equals("different-target")?"other-npc":target);
                    // The native market may replace its rule plugin with a fleet plugin in
                    // this same dialog only after acceptance/decline has completed.
                    var nativeWrapper=CoopFleetInteractionCampaignPlugin.wrap(market.bridge,nativeStage.menu);
                    if(path.equals("different-dialog")){
                        nativeStage.page.plugin.set(nativeWrapper);nativeWrapper.attachExisting(nativeStage.dialog);host.current.set(nativeStage.dialog);
                    }else{
                        market.dialog.setPlugin(nativeWrapper);nativeWrapper.attachExisting(market.dialog);host.current.set(market.dialog);
                    }
                    room.h.net.wire.clear();begin(host,market.bridge,nativeStage.targetId);
                    if(path.equals("matching")){
                        assertTrue(offers(room).isEmpty(),"only the exact market dialog's later native Battle consumes its explicit-decline admission");
                        assertEquals(Set.of(room.h.id()),market.bridge.rewardPlayers(market.dialog));
                    }else{
                        var nextScreens=prompts(host,market.bridge);CoopFreshPursuitInvitation297Test.closeScreens(nextScreens);
                    }
                    market.bridge.close();
                }
            }));
        }
        return tests;
    }

    static JSONObject oldPool(Rig room,String id) throws Exception {
        return new JSONObject(((Map<String,String>)room.saved.get("coop.sharedRewardPools.v1")).get(id));
    }
    static Set<String> poolPlayers(JSONObject pool) throws Exception {
        var ids=new LinkedHashSet<String>();var array=pool.getJSONArray("players");
        for(int i=0;i<array.length();i++)ids.add(array.getString(i));return ids;
    }
    static CoopMessages.Message stateFor(Rig room,String player,String pool) throws Exception {
        CoopMessages.Message latest=null;
        for(var wire:room.h.net.wire)if(wire.to().equals(player)&&wire.m().type()==CoopMessages.Type.REWARD_POOL){
            var body=new JSONObject(CoopMessages.payload(wire.m()).requiredString("body"));
            if(body.getString("action").equals("STATE")&&body.getJSONObject("pool").getString("id").equals(pool))latest=wire.m();
        }
        assertNotNull(latest,"the old actual participant receives its original pool state");return latest;
    }

    @TestFactory Collection<DynamicTest> soloPursuitAdmissionPreservesTheCompletedSharedPoolUntilTheActualNewScene(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(boolean realBinding:List.of(false,true)){int size=count;boolean bound=realBinding;tests.add(DynamicTest.dynamicTest(size+"p old HG pool, returned G withdrawn, binding="+bound+" dialog fallback="+(count==3),()->{
            try(var room=new Rig();var host=new CoopFreshPursuitInvitation297Test.Host(room,size)){
                var stage=host.stage("npc");var oldPlayers=Set.of(room.h.id(),room.a.id());
                host.sealPrior(stage,room.h.id(),oldPlayers,Set.of(room.a.id()));host.use();
                assertEquals(Set.of(room.a.id()),host.model().committedParticipantPlayerIds());
                assertTrue(host.model().participantPlayerIds().isEmpty(),"return withdrawal never erases the previous committed participant entitlement");
                var rewards=host.bridge.sharedRewards(stage.dialog);assertNotNull(rewards);
                String oldRound=host.model().battleId();
                if(bound){
                    // The existing fixture supplies the completed COMMIT/RETURN boundary.
                    // Add the real service binding and sealed old outcomes that an actual
                    // shared combat frame produces; do not remove it to expose Bridge maps.
                    rewards.bindRecoveryEncounter(stage.battle,oldRound,oldPlayers,"",false);
                    assertTrue(rewards.hasRecoveryBinding(stage.battle));
                    assertEquals(oldPlayers,rewards.boundRecoveryPlayers(stage.battle));
                    assertEquals(Set.of(room.a.id()),new LinkedHashSet<>(rewards.finishRecoveryRound(stage.battle)
                            .stream().map(coop.combat.CoopAllyBattleOutcome::ownerPlayerId).toList()));
                }
                var stock=new ArrayList<CargoStackAPI>();stock.add(api(CargoStackAPI.class,(m,a)->switch(m){
                    case "getSize"->5f;case "getType"->CargoAPI.CargoItemType.RESOURCES;case "getData","getDisplayName"->"supplies";default->null;
                }));
                var credits=new MutableValue(0);var loot=api(CargoAPI.class,(m,a)->switch(m){
                    case "getCredits"->credits;case "getStacksCopy"->new ArrayList<>(stock);case "clear"->{stock.clear();yield null;}default->null;
                });
                rewards.captureCargo(loot,()->{},oldPlayers);assertTrue(stock.isEmpty());
                var saved=(Map<String,String>)room.saved.get("coop.sharedRewardPools.v1");assertEquals(1,saved.size());String id=saved.keySet().iterator().next();
                assertEquals(oldPlayers,poolPlayers(oldPool(room,id)));assertFalse(oldPool(room,id).getBoolean("resolved"));
                room.h.net.connected.remove(room.a.id());room.h.net.wire.clear();
                room.h.session.peerRegistry().markDisconnected(room.a.id());
                if(size==3){
                    // Both caches predate 297. This branch removes only Battle-keyed cache,
                    // retaining the exact dialog's already sealed HG membership.
                    ((Map<BattleAPI,Set<String>>)get(host.bridge,"rewardParticipants")).remove(stage.battle);
                }
                host.use();stage.wrapper.optionSelected("本轮返回已退出的G不参加下一场，H继续追击",OptionId.PURSUE);
                assertEquals(1,stage.menu.pursuits());assertTrue(offers(room).isEmpty());
                assertEquals(oldPlayers,host.bridge.rewardPlayers(stage.dialog),"pending solo admission has not entered a new scene; retain the completed HG entitlement");
                if(bound)assertEquals(oldPlayers,rewards.boundRecoveryPlayers(stage.battle));
                assertEquals(oldPlayers,poolPlayers(oldPool(room,id)));
                begin(host,host.bridge,stage.targetId);
                assertEquals(Set.of(room.h.id()),host.bridge.rewardPlayers(stage.dialog),"only the matching actual first native frame seals the new H-only scene");
                if(bound){
                    assertEquals(Set.of(room.h.id()),rewards.boundRecoveryPlayers(stage.battle),"the binding-first lookup itself must switch to this solo scene");
                    assertNotEquals(oldRound,get(host.bridge,"recoveryRound"));
                    assertEquals(get(host.bridge,"localBattleId"),get(host.bridge,"recoveryRound"));
                    assertSame(stage.battle,get(host.bridge,"recoveryBattle"));
                    assertEquals(oldPlayers,rewards.recoveryPlayers(stage.battle,Set.of(room.h.id())),"finished old HG rounds retain historical recovery rights");
                    assertTrue(rewards.finishRecoveryRound(stage.battle).isEmpty(),"finishing the new H-only round must not return an old A participant outcome again");
                }
                assertTrue(offers(room).isEmpty());assertEquals(oldPlayers,poolPlayers(oldPool(room,id)),"new scene roster cannot rewrite a persisted old pool");

                // Rejoin and claim the real old pool through production guest intent and
                // host CLAIM/STATE handling. No fabricated award or receipt is inserted.
                room.h.net.connected.add(room.a.id());host.use();rewards.submitChoice(id,Set.of());
                var guestSaved=new LinkedHashMap<String,Object>();var received=new LinkedHashMap<String,Float>();
                var guestCredits=new MutableValue(0);var guestCargo=api(CargoAPI.class,(m,a)->switch(m){
                    case "getCredits"->guestCredits;case "getStacksCopy"->CoopOrderedPairFlow297Test.resourceStacks(received);
                    case "addItems"->{assertEquals(CargoAPI.CargoItemType.RESOURCES,a[0]);received.merge((String)a[1],((Number)a[2]).floatValue(),Float::sum);yield null;}default->null;
                });
                var guestData=api(FleetDataAPI.class,(m,a)->switch(m){case "getSnapshot"->new ArrayList<>();case "getMembersListCopy"->List.of();default->null;});
                var guestFleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getCargo")?guestCargo:m.equals("getFleetData")?guestData:null);
                var guestSector=api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?guestSaved:m.equals("getPlayerFleet")?guestFleet:null);
                var receiver=new CoopSharedRewardService(room.a.net,room.a.session);
                com.fs.starfarer.api.Global.setSector(guestSector);receiver.handle(stateFor(room,room.a.id(),id));receiver.submitChoice(id,Set.of("cargo-0"));
                host.use();
                for(var wire:new ArrayList<>(room.a.net.wire))if(wire.m().type()==CoopMessages.Type.REWARD_POOL){
                    var body=new JSONObject(CoopMessages.payload(wire.m()).requiredString("body"));
                    if(body.getString("action").equals("CLAIM"))rewards.handle(wire.m());
                }
                var resolved=oldPool(room,id);assertTrue(resolved.getBoolean("resolved"));assertEquals(oldPlayers,poolPlayers(resolved));
                assertEquals(room.a.id(),resolved.getJSONArray("awards").getJSONObject(0).getString("winner"));
                com.fs.starfarer.api.Global.setSector(guestSector);var state=stateFor(room,room.a.id(),id);receiver.handle(state);receiver.handle(state);
                assertEquals(Map.of("supplies",5f),received);
                assertEquals("APPLIED",((Map<?,?>)guestSaved.get("coop.sharedRewardReceipts.v1")).get(id+":cargo-0"));
                host.use();assertEquals(Set.of(room.h.id()),host.bridge.rewardPlayers(stage.dialog));assertEquals(oldPlayers,poolPlayers(oldPool(room,id)));
            }
        }));}
        return tests;
    }
}
