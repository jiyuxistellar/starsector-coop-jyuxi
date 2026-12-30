package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.EngagementOutcome;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.*;
import coop.net.CoopMessages;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite wrapper/Bridge/actual Join-dialog composition. Native scene entry is an
 * observable FID API boundary; this does not construct a combat engine or renderer. */
class CoopFreshPursuitInvitation297Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    @BeforeEach void setup(){settings.setup();}
    @AfterEach void restore(){settings.reset();}

    static final class ReturnedContext extends FleetEncounterContext {
        ReturnedContext(BattleAPI battle){setBattle(battle);lastOutcome=EngagementOutcome.BATTLE_PLAYER_WIN;}
        @Override public boolean isBattleOver(){return false;}
    }
    static final class NativeMenu extends FleetInteractionDialogPluginImpl {
        final AtomicReference<Object> context;
        final List<Object> selected=new ArrayList<>();
        NativeMenu(AtomicReference<Object> context){this.context=context;}
        @Override public Object getContext(){return context.get();}
        @Override public List<FleetMemberAPI> getPursuitCapablePlayerShips(){return List.of(api(FleetMemberAPI.class,(m,a)->null));}
        @Override public void optionSelected(String text,Object data){selected.add(data);}
        @Override public void advance(float amount){}
        int pursuits(){return Collections.frequency(selected,OptionId.PURSUE);}
    }
    static final class Host implements AutoCloseable {
        final Rig room;final List<End> all;final CoopBattleBridge bridge;
        final AtomicReference<InteractionDialogAPI> current=new AtomicReference<>();
        final AtomicReference<BattleAPI> currentBattle=new AtomicReference<>();
        static LocationAPI independentTarget(){
            var data=api(FleetDataAPI.class,(m,a)->switch(m){
                case "getNumMembers"->1;
                case "getMembersListCopy"->List.of(CoopD11CEDeploymentTest.member("escort-01"));
                default->null;});
            var group=new ArrayList<CampaignFleetAPI>();
            var location=api(LocationAPI.class,(m,a)->switch(m){
                case "getFleets"->group; case "getName","getNameWithLowercaseType"->"Corvus"; default->null;});
            group.add(api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getId","getName"->"npc";case "isAlive"->true;
                case "getFleetData"->data;case "getContainingLocation"->location;default->null;}));
            return location;
        }
        final SectorAPI sector;final CampaignFleetAPI player;final FleetDataAPI fleetData;
        Host(Rig room,int count){
            this.room=room;all=trim(room,count);
            fleetData=api(FleetDataAPI.class,(m,a)->switch(m){
                case "getNumMembers"->1;case "getMembersListCopy","getCombatReadyMembersListCopy"->List.of();
                case "getSnapshot"->new ArrayList<>();default->null;
            });
            var credits=new MutableValue(0);var cargo=api(CargoAPI.class,(m,a)->m.equals("getCredits")?credits:null);
            var location=api(LocationAPI.class,(m,a)->switch(m){case "getId"->"corvus";case "getName","getNameWithLowercaseType"->"Corvus";default->null;});
            player=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getId"->"player";case "getBattle"->currentBattle.get();case "getContainingLocation"->location;
                case "getFleetData"->fleetData;case "getCargo"->cargo;case "isHostileTo","isPlayerFleet"->true;default->null;
            });
            var ui=api(CampaignUIAPI.class,(m,a)->switch(m){case "getCurrentInteractionDialog"->current.get();case "isShowingDialog"->current.get()!=null;default->null;});
            var elsewhere=independentTarget();
            sector=api(SectorAPI.class,(m,a)->switch(m){case "getAllLocations"->List.of(elsewhere);case "getPlayerFleet"->player;case "getCurrentLocation"->location;case "getCampaignUI"->ui;case "getPersistentData"->room.saved;default->null;});
            bridge=new CoopBattleBridge(room.h.net,room.h.session,room.now::get,new CoopSharedPauseCoordinator());use();
        }
        void use(){Global.setSector(sector);}
        CoopBattleTransition model() throws Exception{return (CoopBattleTransition)get(bridge,"sharedBattleTransition");}
        List<Wire> offers(){return room.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION
                &&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.OFFER).toList();}
        String recipient(Wire wire){
            if(!wire.to().isBlank())return wire.to();
            var peers=room.h.session.peerRegistry().snapshot();
            assertEquals(1,peers.size(),"an implicit single connection belongs to the sole registered guest");
            return peers.get(0).playerId();
        }
        Stage stage(String target){use();return new Stage(this,target);}
        void freshPursue(Stage stage) throws Exception {
            use();stage.wrapper.optionSelected("追击开场逃跑的敌舰",OptionId.PURSUE);
            assertNotNull(model(),"fresh native PURSUE must allocate a new invitation before scene entry");
            assertEquals(CoopBattleTransition.Phase.OFFERED,model().phase());
            assertEquals(0,stage.menu.pursuits());assertTrue(stage.wrapper.hasDeferredEngage());
            assertEquals("",get(bridge,"hostSoloDeclinedBattleId"),"absence of previous participants is not an explicit refusal");
            assertEquals(new LinkedHashSet<>(all.subList(1,all.size()).stream().map(End::id).toList()),
                    new LinkedHashSet<>(offers().stream().map(this::recipient).toList()));
            for(var wire:offers())assertEquals(room.h.id(),CoopMessages.payload(wire.m()).requiredString("encounterInitiator"));
        }
        CoopMessages.Message offered(End guest) throws Exception {
            String transition=model().transitionId();return offers().stream().filter(w->recipient(w).equals(guest.id())
                    &&CoopMessages.parseBattleTransition(w.m()).transitionId().equals(transition)).map(Wire::m).reduce((a,b)->b).orElseThrow();
        }
        void forward(End guest){use();for(var wire:new ArrayList<>(guest.net.wire))if(wire.m().type()==CoopMessages.Type.BATTLE_TRANSITION)bridge.handle(wire.m());}
        List<CoopInvitationConsent294Test.Screen> askAll() throws Exception {
            var screens=new ArrayList<CoopInvitationConsent294Test.Screen>();
            for(End guest:all.subList(1,all.size())){
                var screen=new CoopInvitationConsent294Test.Screen(guest,room,false);screens.add(screen);
                screen.show();var actual=offered(guest);screen.bridge.handle(actual);CoopInvitationConsent294Test.waiting(screen,guest);
                screen.prompt();screen.bridge.handle(actual);screen.drive();
                assertEquals(1,screen.prompts.size(),"duplicate outbound delivery cannot create a second Join page");
                assertInstanceOf(CoopBattleJoinDialog.class,screen.current().getPlugin());
                assertEquals(0,CoopInvitationConsent294Test.actions(guest,CoopMessages.BattleTransitionAction.ACCEPT));
            }
            use();return screens;
        }
        void decide(CoopInvitationConsent294Test.Screen screen,End guest,boolean join) throws Exception {
            screen.show();var prompt=screen.prompts.get(0);prompt.optionSelected("明确决定",join?CoopBattleJoinDialog.JOIN:CoopBattleJoinDialog.DECLINE);
            prompt.optionSelected("迟到重复点击",CoopBattleJoinDialog.JOIN);
            assertEquals(join?1:0,CoopInvitationConsent294Test.actions(guest,CoopMessages.BattleTransitionAction.ACCEPT));
            assertEquals(join?0:1,CoopInvitationConsent294Test.actions(guest,CoopMessages.BattleTransitionAction.ABORT));
            forward(guest);forward(guest); // Actual reply replay must remain idempotent.
        }
        /** A valid already completed prior scene, scoped to this exact native Battle.
         * Initial invitations are tested separately; public model actions represent the
         * accepted/committed/returned scene boundary, never a fabricated outbound OFFER. */
        void sealPrior(Stage stage,String initiator,Set<String> actual) throws Exception {
            sealPrior(stage,initiator,actual,Set.of());
        }
        void sealPrior(Stage stage,String initiator,Set<String> actual,Set<String> withdrawnOnReturn) throws Exception {
            use();var remotes=new LinkedHashSet<>(actual);remotes.remove(room.h.id());
            String id=CoopBattleIdentity.createId(room.h.session.sessionId(),room.h.id(),77);
            var model=CoopCombatPause280Test.activate(bridge,room.h.session,room.h.id(),remotes,id);
            model.apply(CoopBattleTransition.Action.RETURN_BEGIN,room.h.id(),"WIN",room.now.get());
            for(String remote:remotes){
                if(withdrawnOnReturn.contains(remote))assertTrue(model.withdrawParticipant(remote,room.now.get()));
                else model.apply(CoopBattleTransition.Action.RETURN_READY,remote,"campaign",room.now.get());
            }
            model.apply(CoopBattleTransition.Action.RETURN_COMMIT,room.h.id(),"returned",room.now.get());
            set(bridge,"localBattleId",id);set(bridge,"localBattleActive",false);set(bridge,"sharedEncounterInitiator",initiator);
            ((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add(stage.targetId);
            ((Deque<BattleAPI>)get(bridge,"sharedCampaignBattles")).add(stage.battle);
            stage.context.set(new ReturnedContext(stage.battle));
            bridge.onSharedGuestSettlement(stage.dialog,api(EngagementResultAPI.class,(m,a)->null));
            assertEquals(actual,bridge.rewardPlayers(stage.dialog));
            set(bridge,"pendingEncounterInitiator","");room.h.net.wire.clear();
        }
        @Override public void close(){bridge.close();}
    }
    static final class Stage {
        final String targetId;final CampaignFleetAPI target;final BattleAPI battle;
        boolean done, released;
        int finishCalls;
        final AtomicReference<Object> context=new AtomicReference<>();final NativeMenu menu;
        final CoopRemoteHostMenu288Test.Page page;
        final InteractionDialogAPI dialog;final CoopFleetInteractionDialogWrapper wrapper;
        Stage(Host host,String targetId){this(host,targetId,false);}
        Stage(Host host,String targetId,boolean compositeSides){
            this.targetId=targetId;page=new CoopRemoteHostMenu288Test.Page(host.current);
            var battleRef=new AtomicReference<BattleAPI>();
            var memory=coop.testing.ApiProxies.memory(new HashMap<>(Map.of("$coopNpcFleetId",targetId)));
            target=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getId","getName"->targetId;case "getBattle"->battleRef.get();case "getFleetData"->host.fleetData;
                case "getMemoryWithoutUpdate"->memory;case "isHostileTo"->true;default->null;
            });
            // RC8 may create two synthetic sides without the source fleets' identifiers.
            var playerSide=compositeSides?api(CampaignFleetAPI.class,(m,a)->m.equals("getId")?"combinedH":null):host.player;
            var enemySide=compositeSides?api(CampaignFleetAPI.class,(m,a)->m.equals("getId")?"combinedEnemy":null):target;
            battle=api(BattleAPI.class,(m,a)->switch(m){
                case "getPlayerCombined"->playerSide;case "getNonPlayerCombined"->enemySide;
                case "getPlayerSide","getPlayerSideSnapshot"->List.of(host.player);
                case "getNonPlayerSide","getNonPlayerSideSnapshot"->List.of(target);
                case "isPlayerInvolved","isInvolved"->!released;
                case "isDone"->done;
                case "finish"->{ finishCalls++; yield null; }
                default->null;
            });battleRef.set(battle);host.currentBattle.set(battle);
            context.set(api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null));
            menu=new NativeMenu(context);dialog=page.dialog;wrapper=CoopFleetInteractionCampaignPlugin.wrap(host.bridge,menu);
            page.plugin.set(wrapper);page.target.set(target);page.show(OptionId.PURSUE,OptionId.LEAVE);host.current.set(dialog);wrapper.attachExisting(dialog);
        }
    }
    static void closeScreens(List<CoopInvitationConsent294Test.Screen> screens){for(var screen:screens)screen.close();}

    @TestFactory Collection<DynamicTest> freshPursuitAsksEveryGuestAndUsesTheirActualJoinOrDecline(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int seat=1;seat<count;seat++)for(boolean join:List.of(false,true)){
            int size=count,actor=seat;tests.add(DynamicTest.dynamicTest(size+"p fresh H→"+"HABC".charAt(seat)+" join="+join,()->{
                try(var room=new Rig();var host=new Host(room,size)){
                    var stage=host.stage("new-npc");host.freshPursue(stage);var screens=host.askAll();
                    try{for(int i=1;i<size;i++){
                        host.decide(screens.get(i-1),host.all.get(i),i==actor&&join);
                        if(i<size-1){host.use();stage.wrapper.advance(.016f);assertEquals(0,stage.menu.pursuits(),"one unanswered participant keeps native Pursue held");}
                    }
                    host.use();stage.wrapper.advance(.016f);assertEquals(1,stage.menu.pursuits());
                    assertEquals(join?CoopBattleTransition.Phase.STARTING:CoopBattleTransition.Phase.ABORTED,host.model().phase());
                    if(join)assertEquals(Set.of(host.all.get(actor).id()),host.model().participantPlayerIds());
                    }finally{closeScreens(screens);}
                }
            }));
        }
        return tests;
    }

    @TestFactory Collection<DynamicTest> aSilentGuestNeverTurnsFreshPursuitIntoHostSolo(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int silent=1;silent<count;silent++){
            int size=count,seat=silent;tests.add(DynamicTest.dynamicTest(size+"p silent="+"HABC".charAt(silent),()->{
                try(var room=new Rig();var host=new Host(room,size)){
                    var stage=host.stage("new-npc");host.freshPursue(stage);var screens=host.askAll();
                    try{for(int i=1;i<size;i++)if(i!=seat)host.decide(screens.get(i-1),host.all.get(i),true);
                        host.use();stage.wrapper.advance(.016f);assertEquals(0,stage.menu.pursuits());
                        room.now.addAndGet(60_002);call(host.bridge,"expirePendingPreEngageIfNeeded",new Class<?>[]{long.class},room.now.get());
                        stage.wrapper.advance(.016f);assertEquals(0,stage.menu.pursuits());assertEquals(CoopBattleTransition.Phase.ABORTED,host.model().phase());
                        assertEquals("",get(host.bridge,"hostSoloDeclinedBattleId"));
                    }finally{closeScreens(screens);}
                }
            }));
        }
        return tests;
    }

    @TestFactory Collection<DynamicTest> aCompletedOtherEncounterDoesNotGiveFreshPursuitInheritedConsent(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int source=0;source<count;source++)for(boolean sameTarget:List.of(false,true)){
            int size=count,owner=source;tests.add(DynamicTest.dynamicTest(size+"p old source="+"HABC".charAt(source)+" same target="+sameTarget,()->{
                try(var room=new Rig();var host=new Host(room,size)){
                    var previous=host.stage("npc");host.sealPrior(previous,host.all.get(owner).id(),new LinkedHashSet<>(host.all.stream().map(End::id).toList()));
                    var next=host.stage(sameTarget?"npc":"other-npc");assertNotSame(previous.battle,next.battle);
                    host.freshPursue(next);var screens=host.askAll();try{
                        for(var wire:host.offers())assertFalse(CoopMessages.parseBattleTransition(wire.m()).reason().startsWith("pursuit:"));
                        assertEquals(0,next.menu.pursuits());
                    }finally{closeScreens(screens);}
                }
            }));
        }
        return tests;
    }

    @TestFactory Collection<DynamicTest> theExactReturnedSharedEncounterKeepsOnlyItsSealedPursuitRoster(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4)){int size=count;tests.add(DynamicTest.dynamicTest(size+"p real inherited H+A, excluded room members stay out",()->{
            try(var room=new Rig();var host=new Host(room,size)){
                var stage=host.stage("npc");host.sealPrior(stage,room.h.id(),Set.of(room.h.id(),room.a.id()));
                host.use();stage.wrapper.optionSelected("上场战斗的追击",OptionId.PURSUE);
                assertEquals(Set.of(room.a.id()),host.model().participantPlayerIds());assertEquals(0,stage.menu.pursuits());
                assertTrue(host.offers().stream().allMatch(w->host.recipient(w).equals(room.a.id())));assertEquals(1,host.offers().size());
                assertTrue(CoopMessages.parseBattleTransition(host.offered(room.a)).reason().startsWith("pursuit:"));
            }
        }));}
        return tests;
    }

    @TestFactory Collection<DynamicTest> hostPursuitWaitsForTheOriginalGuestsReconnectWindow() {
        return List.of(true, false).stream().map(rejoins -> DynamicTest.dynamicTest(
                rejoins ? "original guest reconnects" : "original guest's grace expires", () -> {
                    try (var room = new Rig(3); var host = new Host(room, 3)) {
                        var stage = host.stage("npc");
                        host.sealPrior(stage, room.h.id(), Set.of(room.h.id(), room.a.id(), room.b.id()));
                        String parent = host.model().battleId();
                        room.h.net.connected.remove(room.b.id());
                        room.h.session.peerRegistry().markReconnecting(room.b.id());

                        stage.wrapper.optionSelected("追击", OptionId.PURSUE);
                        assertTrue(host.offers().isEmpty(), "don't offer a reduced child encounter while the lease is reserved");
                        assertEquals(parent, host.model().battleId());
                        stage.wrapper.advance(.016f);
                        assertEquals(0, stage.menu.pursuits());
                        assertTrue(stage.wrapper.hasDeferredEngage());

                        if (rejoins) CoopMultiplayerLifecycle285Test.renew(room, room.b);
                        else {
                            assertTrue(room.h.session.removePeer(room.b.id()));
                            // Removing a transport record cannot advance a reserved seat's deadline.
                            long until=room.now.get()+100;
                            host.bridge.observeDelegatedDrop(room.h.session.sessionId(),room.b.id(),room.b.session.peerSessionId(),until);
                            room.now.set(until-1);
                            stage.wrapper.advance(.016f);
                            assertTrue(stage.wrapper.hasDeferredEngage());
                            assertTrue(host.offers().isEmpty());
                            room.now.set(until);
                        }
                        stage.wrapper.advance(.016f);

                        assertNotEquals(parent, host.model().battleId());
                        assertEquals(rejoins ? Set.of(room.a.id(), room.b.id()) : Set.of(room.a.id()),
                                host.model().participantPlayerIds());
                        assertEquals(0, stage.menu.pursuits(), "still wait for the actual new scene agreement");
                        assertEquals("pursuit:" + parent,
                                CoopMessages.parseBattleTransition(host.offered(room.a)).reason());
                        if (rejoins) {
                            var forReturningGuest = room.h.net.wire.stream().filter(wire -> wire.to().equals(room.b.id()))
                                    .map(Wire::m).filter(message -> message.type() == CoopMessages.Type.BATTLE_TRANSITION)
                                    .map(CoopMessages::parseBattleTransition).toList();
                            assertEquals(List.of(CoopMessages.BattleTransitionAction.RETURN_COMMIT,
                                            CoopMessages.BattleTransitionAction.OFFER),
                                    forReturningGuest.stream().map(CoopMessages.BattleTransitionData::action).toList());
                            assertEquals(parent, forReturningGuest.get(0).battleId());
                        } else {
                            assertEquals(List.of(room.a.id()), host.offers().stream().map(host::recipient).toList());
                        }
                    }
                })).toList();
    }

    @Test void reusingTheDialogForADifferentNativeBattleCancelsItsHeldPursuit() throws Exception {
        try (var room = new Rig(3); var host = new Host(room, 3)) {
            var stage = host.stage("npc");
            host.sealPrior(stage, room.h.id(), Set.of(room.h.id(), room.a.id(), room.b.id()));
            String parent = host.model().battleId();
            room.h.net.connected.remove(room.b.id());
            room.h.session.peerRegistry().markReconnecting(room.b.id());
            stage.wrapper.optionSelected("追击", OptionId.PURSUE);
            assertTrue(stage.wrapper.hasDeferredEngage());
            var pending = (CoopHostedTransfer) get(host.bridge, "hostedTransfer");
            assertNotNull(pending);
            var before = CoopPursuitOrders.read(room.saved, pending.target, parent);
            assertEquals(CoopPursuitOrders.PENDING, before.get("phase"));

            stage.context.set(new ReturnedContext(api(BattleAPI.class, (name, args) -> null)));
            stage.wrapper.advance(.016f);
            assertFalse(stage.wrapper.hasDeferredEngage());
            assertEquals(parent, host.model().battleId());
            assertEquals(0, stage.menu.pursuits());
            assertTrue(host.offers().isEmpty());
            assertNull(get(host.bridge, "hostedTransfer"));
            var review = CoopPursuitOrders.read(room.saved, pending.target, parent);
            assertEquals("NATIVE_SCENE_CHANGED", review.get("reason"));
            assertEquals(CoopPursuitOrders.REVIEW, review.get("phase"));
            assertEquals(pending.child, review.get("next"));
            CoopMultiplayerLifecycle285Test.renew(room, room.b);
            stage.wrapper.advance(.016f);
            assertEquals(parent, host.model().battleId());
            assertTrue(host.offers().isEmpty());
            assertEquals(review, CoopPursuitOrders.read(room.saved, pending.target, parent));
        }
    }

    @TestFactory Collection<DynamicTest> anExplicitlyDeclinedSoloEncounterDoesNotInviteAgainOnItsActualReturn(){
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(2,3,4)){int size=count;
            tests.add(DynamicTest.dynamicTest(size+"p first invitation explicitly declined, exact solo return",()->{
                try(var room=new Rig();var host=new Host(room,size)){
                    var stage=host.stage("npc");host.use();stage.page.show(OptionId.ENGAGE,OptionId.LEAVE);
                    stage.wrapper.optionSelected("第一场普通接敌",OptionId.ENGAGE);
                    assertEquals(CoopBattleTransition.Phase.OFFERED,host.model().phase());
                    assertTrue(stage.menu.selected.isEmpty());var screens=host.askAll();
                    try{for(int i=1;i<size;i++)host.decide(screens.get(i-1),host.all.get(i),false);
                        host.use();stage.wrapper.advance(.016f);assertEquals(List.of(OptionId.ENGAGE),stage.menu.selected);
                        assertEquals(CoopBattleTransition.Phase.ABORTED,host.model().phase());
                        assertEquals(host.model().battleId(),get(host.bridge,"hostSoloDeclinedBattleId"));
                        stage.context.set(new ReturnedContext(stage.battle));stage.page.show(OptionId.PURSUE,OptionId.LET_THEM_GO);room.h.net.wire.clear();
                        stage.wrapper.optionSelected("同一原生遭遇实际战后追击",OptionId.PURSUE);
                        assertEquals(1,stage.menu.pursuits());assertTrue(host.offers().isEmpty());
                    }finally{closeScreens(screens);}
                }
            }));
        }return tests;
    }
}
