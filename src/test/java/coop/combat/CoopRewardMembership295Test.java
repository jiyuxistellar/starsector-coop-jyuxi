package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.CoopFleetInteractionCampaignPlugin;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.net.CoopMessages;
import coop.rewards.CoopSharedRewardService;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.json.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite native-encounter/bridge/reward-service composition, not real multi-machine gameplay. */
class CoopRewardMembership295Test {
    final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();
    @BeforeEach void setup(){ settings.setup(); }
    @AfterEach void restore(){ settings.reset(); }

    static final class Scene implements AutoCloseable {
        final Rig room; final List<End> all; final View view; final CoopBattleBridge bridge;
        final AtomicReference<BattleAPI> nativeBattle;
        final MutableValue credits = new MutableValue(1_000);
        final CargoAPI cargo = api(CargoAPI.class,(m,a)->m.equals("getCredits")?credits:null);
        final CoopD11BFContinuationTest.Menu menu;
        final CoopFleetInteractionDialogWrapper wrapper;
        final SectorAPI sector;
        Scene(Rig room,int count){
            this.room=room;all=trim(room,count);view=new View(room.h,room);bridge=view.bridge;
            nativeBattle=new AtomicReference<>(((FleetEncounterContextPlugin)view.menu.getContext()).getBattle());
            menu=new CoopD11BFContinuationTest.Menu(api(FleetEncounterContextPlugin.class,
                    (m,a)->m.equals("getBattle")?nativeBattle.get():null));
            wrapper=CoopFleetInteractionCampaignPlugin.wrap(bridge,menu);
            view.dialog.setPlugin(wrapper);wrapper.attachExisting(view.dialog);
            var location=api(LocationAPI.class,(m,a)->switch(m){
                case "getId" -> "corvus";
                case "getName","getNameWithLowercaseType" -> "Corvus";
                default -> null;
            });
            var player=(CampaignFleetAPI)Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),new Class<?>[]{CampaignFleetAPI.class},
                    (p,m,a)->switch(m.getName()){
                        case "getBattle" -> nativeBattle.get();
                        case "getCargo" -> cargo;
                        case "getContainingLocation" -> location;
                        default -> m.invoke(view.sector.getPlayerFleet(),a);
                    });
            sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class<?>[]{SectorAPI.class},
                    (p,m,a)->switch(m.getName()){
                        case "getPlayerFleet" -> player;
                        case "getCurrentLocation" -> location;
                        default -> m.invoke(view.sector,a);
                    });
            use();
        }
        void use(){ Global.setSector(sector); }
        void offer() throws Exception {
            use();wrapper.optionSelected("Attack",OptionId.ENGAGE);
            assertNotNull(model());assertEquals(CoopBattleTransition.Phase.OFFERED,model().phase());
        }
        CoopBattleTransition model() throws Exception { return (CoopBattleTransition)get(bridge,"sharedBattleTransition"); }
        void reply(End end,CoopMessages.BattleTransitionAction action,String reason) throws Exception {
            use();bridge.handle(message(room,model(),end,action,reason));
        }
        void observe(){ use();bridge.ensureGuestEncounterWrapped(sector); }
        void commit(Set<String> actual) throws Exception {
            for(End remote:all.subList(1,all.size()))reply(remote,
                    actual.contains(remote.id())?CoopMessages.BattleTransitionAction.ACCEPT:CoopMessages.BattleTransitionAction.ABORT,
                    actual.contains(remote.id())?"explicit join":"participant declined battle invitation");
            assertEquals(CoopBattleTransition.Phase.STARTING,model().phase());
            // A real local-scene witness at this API boundary lets the normal SCENE_READY
            // handler commit; it never fabricates a second engine or native reward callback.
            set(bridge,"localBattleId",model().battleId());set(bridge,"localBattleActive",true);
            set(bridge,"sawCombatFrame",true);set(bridge,"localBattleLocationName",get(bridge,"sharedTransitionLocationName"));
            ((List<String>)get(bridge,"localBattleNpcFleetIds")).add("npc");
            for(End remote:all.subList(1,all.size()))if(actual.contains(remote.id()))
                reply(remote,CoopMessages.BattleTransitionAction.SCENE_READY,"matching local native scene ready");
            assertEquals(CoopBattleTransition.Phase.ACTIVE,model().phase(),"COMMIT abort reason="+model().abortReason());
            set(bridge,"localBattleActive",false);use();
        }
        void closeRound() throws Exception {
            var m=model();m.apply(CoopBattleTransition.Action.RETURN_BEGIN,room.h.id(),"WIN",room.now.get());
            for(String id:m.committedParticipantPlayerIds())m.apply(CoopBattleTransition.Action.RETURN_READY,id,"campaign",room.now.get());
            m.apply(CoopBattleTransition.Action.RETURN_COMMIT,room.h.id(),"all returned",room.now.get());
            assertEquals(CoopBattleTransition.Phase.CLOSED,m.phase());
        }
        @Override public void close(){ view.close(); }
    }

    static Set<String> ids(JSONArray list) throws JSONException {
        var result=new LinkedHashSet<String>();for(int i=0;i<list.length();i++)result.add(list.getString(i));return result;
    }
    @SuppressWarnings("unchecked") static JSONObject onlyPool(Rig room) throws JSONException {
        var values=(Map<String,String>)room.saved.get("coop.sharedRewardPools.v1");
        assertNotNull(values);assertEquals(1,values.size());return new JSONObject(values.values().iterator().next());
    }
    static CoopMessages.Message claim(Scene scene,End actor,String pool,String action,Set<String> wanted) throws JSONException {
        var body=new JSONObject().put("action",action).put("id",pool).put("items",new JSONArray(wanted));
        return new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,scene.room.h.session.sessionId(),900,1,
                new JSONObject().put("body",body.toString()).toString(),actor.id());
    }
    static Set<String> stateRecipients(Rig room) throws JSONException {
        var result=new LinkedHashSet<String>();
        for(var wire:room.h.net.wire)if(wire.m().type()==CoopMessages.Type.REWARD_POOL){
            var body=new JSONObject(CoopMessages.payload(wire.m()).requiredString("body"));
            if(body.getString("action").equals("STATE"))result.add(wire.to());
        }
        return result;
    }
    static void actualCreditPool(Scene scene,Set<String> expected) throws Exception {
        scene.use();assertEquals(expected,scene.bridge.rewardPlayers(scene.view.dialog));
        var service=scene.bridge.sharedRewards(scene.view.dialog);assertNotNull(service,"native host rewards and repair hooks need an owner context");
        scene.room.h.net.wire.clear();service.captureGeneratedCredits(50,scene.bridge.rewardPlayers(scene.view.dialog));
        var state=onlyPool(scene.room);String pool=state.getString("id");
        assertEquals(expected,ids(state.getJSONArray("players")));
        var remotes=new LinkedHashSet<>(expected);remotes.remove(scene.room.h.id());assertEquals(remotes,stateRecipients(scene.room));
        for(End end:scene.all.subList(1,scene.all.size()))if(!expected.contains(end.id())){
            String before=onlyPool(scene.room).toString();service.handle(claim(scene,end,pool,"CLAIM",Set.of("credits")));
            assertEquals(before,onlyPool(scene.room).toString(),"a nonparticipant must not seal a choice or receive an award");
            var guestSaved=new LinkedHashMap<String,Object>();
            var guestSector=api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?guestSaved:null);
            var receiver=new CoopSharedRewardService(end.net,end.session);Global.setSector(guestSector);
            var stateBody=new JSONObject().put("action","STATE").put("pool",state);
            receiver.handle(new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,end.session.sessionId(),901,1,
                    new JSONObject().put("body",stateBody.toString()).toString(),scene.room.h.id()));
            assertFalse(guestSaved.containsKey("coop.sharedRewardPools.v1"),"even a replayed foreign pool cannot create a guest reward notice");
            scene.use();
        }
        if(expected.size()==1){
            assertTrue(state.getBoolean("resolved"));assertEquals(scene.room.h.id(),state.getJSONArray("awards").getJSONObject(0).getString("winner"));
            assertEquals(1_000,scene.credits.get(),"solo native-generated credits stay with the actual host owner");
        }else{
            service.submitChoice(pool,Set.of());End winner=scene.all.stream().filter(e->e!=scene.room.h&&expected.contains(e.id())).findFirst().orElseThrow();
            for(End end:scene.all.subList(1,scene.all.size()))if(expected.contains(end.id()))
                service.handle(claim(scene,end,pool,"CLAIM",end==winner?Set.of("credits"):Set.of()));
            state=onlyPool(scene.room);assertTrue(state.getBoolean("resolved"));
            assertEquals(winner.id(),state.getJSONArray("awards").getJSONObject(0).getString("winner"));
            assertEquals(950,scene.credits.get());
        }
    }

    @TestFactory Collection<DynamicTest> invitationsAndUncommittedAcceptancesNeverGrantGuestRewards(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(String state:List.of("silent","declined","accepted-without-commit")){
            int players=count;tests.add(DynamicTest.dynamicTest(players+"p host-only "+state,()->{
                try(var room=new Rig();var scene=new Scene(room,players)){
                    scene.offer();scene.observe();
                    if(!state.equals("silent"))for(End end:scene.all.subList(1,scene.all.size()))scene.reply(end,
                            state.equals("declined")?CoopMessages.BattleTransitionAction.ABORT:CoopMessages.BattleTransitionAction.ACCEPT,
                            state.equals("declined")?"participant declined battle invitation":"explicit join without committed native scene");
                    scene.observe();assertFalse(scene.model().acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT));
                    actualCreditPool(scene,Set.of(room.h.id()));
                }
            }));
        }
        return tests;
    }

    @TestFactory Collection<DynamicTest> commitReplacesTheEarlierSoloCacheWithOnlyActualParticipants(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int mask=1;mask<(1<<(count-1));mask++){
            int players=count,selected=mask;tests.add(DynamicTest.dynamicTest(players+"p committed guest-mask="+mask,()->{
                try(var room=new Rig();var scene=new Scene(room,players)){
                    scene.offer();scene.observe();assertEquals(Set.of(room.h.id()),scene.bridge.rewardPlayers(scene.view.dialog));
                    var actual=new LinkedHashSet<String>();actual.add(room.h.id());
                    for(int i=1;i<players;i++)if((selected&(1<<(i-1)))!=0)actual.add(scene.all.get(i).id());
                    scene.commit(actual);scene.observe();actualCreditPool(scene,actual);
                }
            }));
        }
        return tests;
    }

    @TestFactory Collection<DynamicTest> aReturnedNativeBattleReplacementKeepsItsSealedSubset(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4)){int players=count;tests.add(DynamicTest.dynamicTest(players+"p replaced native Battle",()->{
            try(var room=new Rig();var scene=new Scene(room,players)){
                scene.offer();scene.observe();var actual=Set.of(room.h.id(),room.a.id());scene.commit(actual);scene.closeRound();
                scene.nativeBattle.set(api(BattleAPI.class,(m,a)->m.equals("isInvolved")?true:null));
                scene.observe();actualCreditPool(scene,actual);
            }
        }));}
        return tests;
    }

    @TestFactory Collection<DynamicTest> aDifferentNativeDialogCannotBorrowAnOldClosedRoster(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4)){int players=count;tests.add(DynamicTest.dynamicTest(players+"p old CLOSED same-owner permissions",()->{
            try(var room=new Rig();var scene=new Scene(room,players)){
                scene.offer();scene.commit(Set.of(room.h.id(),room.a.id()));scene.closeRound();
                try(var next=new View(room.h,room)){
                    // A native replacement can leave old menu-permission metadata. That is
                    // not proof this unrelated native Battle shared the completed round.
                    ((Map<InteractionDialogAPI,String>)get(scene.bridge,"encounterDialogInitiators")).put(next.dialog,room.h.id());
                    ((Map<InteractionDialogAPI,Set<String>>)get(scene.bridge,"encounterDialogPlayers")).put(next.dialog,new LinkedHashSet<>(scene.all.stream().map(End::id).toList()));
                    Global.setSector(next.sector);scene.bridge.ensureGuestEncounterWrapped(next.sector);
                    assertEquals(Set.of(room.h.id()),scene.bridge.rewardPlayers(next.dialog));
                    assertNotNull(scene.bridge.sharedRewards(next.dialog));
                }
            }
        }));}
        return tests;
    }

    @org.junit.jupiter.api.Test void aFullSessionEndRetiresTheEphemeralRosterEvenWhenTheNativeBattleSurvives() throws Exception {
        try(var room=new Rig();var scene=new Scene(room,2)){
            scene.offer();var previousPlayers=Set.of(room.h.id(),room.a.id());scene.commit(previousPlayers);scene.closeRound();
            actualCreditPool(scene,previousPlayers);
            String oldPool=onlyPool(room).toString(),oldId=onlyPool(room).getString("id"),oldSession=room.h.session.sessionId(),host=room.h.id();
            String oldRaw=((Map<String,String>)room.saved.get("coop.sharedRewardPools.v1")).get(oldId);
            var exactNativeBattle=scene.nativeBattle.get();
            // This is a full session lifecycle edge, not a temporary transport outage.
            room.h.session.reset();
            call(scene.bridge,"onSessionEnded",new Class<?>[]{SectorAPI.class},scene.sector);
            room.h.session.startHost("H");room.h.session.adoptLocalPlayerId(host);
            room.h.session.hostAcceptGuest(new coop.session.CoopPlayerInfo(room.a.id(),"G"));
            room.h.session.hostAcceptHandshakeForPeer(room.a.id());
            room.h.session.peerRegistry().recordSeedLock(room.a.id(),123,"seed","fp");
            room.h.session.recordSeedLock(123,"seed","fp");
            assertNotEquals(oldSession,room.h.session.sessionId());assertSame(exactNativeBattle,scene.nativeBattle.get());
            scene.observe();assertEquals(Set.of(host),scene.bridge.rewardPlayers(scene.view.dialog));
            assertEquals(oldPool,onlyPool(room).toString(),"retiring the ephemeral roster must preserve the durable previous pool");
            room.h.net.wire.clear();scene.bridge.sharedRewards(scene.view.dialog).captureGeneratedCredits(25,scene.bridge.rewardPlayers(scene.view.dialog));
            var saved=(Map<String,String>)room.saved.get("coop.sharedRewardPools.v1");assertEquals(2,saved.size());
            var current=saved.values().stream().map(raw->{try{return new JSONObject(raw);}catch(JSONException e){throw new AssertionError(e);}})
                    .filter(pool->{try{return !pool.getString("id").equals(oldId);}catch(JSONException e){throw new AssertionError(e);}}).findFirst().orElseThrow();
            assertEquals(Set.of(host),ids(current.getJSONArray("players")));assertTrue(stateRecipients(room).isEmpty());
            assertEquals(oldRaw,saved.get(oldId),"previous awards remain in the journal after a new room starts");
        }
    }
}
