package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.input.InputEventAPI;
import coop.fleet.CoopMirrorTags;
import coop.net.*;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Native scene ownership, real Bridge callbacks and authenticated lifecycle messages. */
class CoopCombatAuthorityExit281Test {
    static com.fs.starfarer.api.SettingsAPI oldSettings;
    @BeforeAll static void settings(){oldSettings=Global.getSettings();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @AfterAll static void restoreSettings(){Global.setSettings(oldSettings);}
    static class Engine {
        float timer;int holds,ends;boolean paused,simulation,failHold;String target="npc";
        final CombatEngineAPI api=api(CombatEngineAPI.class,(m,a)->switch(m){
            case "isInCampaign"->true;case "isSimulation"->simulation;
            case "isPaused"->paused;case "setPaused"->{paused=(boolean)a[0];yield null;}
            case "getContext"->new BattleCreationContext(null,FleetGoal.ATTACK,enemy(target),FleetGoal.ESCAPE);
            case "setCombatNotOverForAtLeast"->{holds++;if(failHold)throw new IllegalStateException("timer unavailable");timer=Math.max(timer,(float)a[0]);yield null;}
            case "setCombatNotOverFor"->{timer=(float)a[0];yield null;}
            case "getCombatNotOverFor"->timer;case "endCombat"->{ends++;yield null;}
            case "getShips","getMissiles","getProjectiles","getBeams"->List.of();
            default->null;
        });
    }
    static CampaignFleetAPI enemy(String id){
        var memory=api(MemoryAPI.class,(m,a)->switch(m){case "contains"->CoopMirrorTags.NPC_MIRROR_TAG.equals(a[0]);case "get","getString"->CoopMirrorTags.NPC_MIRROR_TAG.equals(a[0])?id:null;default->null;});
        return api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->id;case "getMemoryWithoutUpdate"->memory;default->null;});
    }
    static void location(Map<String,Object> saved,String name){
        var at=api(LocationAPI.class,(m,a)->m.equals("getName")?name:null);
        var fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getContainingLocation")?at:null);
        Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->fleet;case "getPersistentData"->saved;default->null;}));
    }
    @SuppressWarnings("unchecked") static void match(CoopBattleBridge b)throws Exception{
        set(b,"sharedTransitionLocationName","Corvus");set(b,"localBattleLocationName","Corvus");
        ((Collection<String>)get(b,"sharedTransitionNpcFleetIds")).add("npc");((Collection<String>)get(b,"localBattleNpcFleetIds")).add("npc");
    }
    @SuppressWarnings("unchecked") static Deque<String> banners(CoopBattleBridge b)throws Exception{return (Deque<String>)get(b,"pendingBanners");}
    static void committed(CoopBattleBridge b,Engine e)throws Exception{
        var t=(CoopBattleTransition)get(b,"sharedBattleTransition");set(b,"localBattleId",t.battleId()+"-native");
        var method=CoopBattleBridge.class.getDeclaredMethod("rememberCommittedScene",CombatEngineAPI.class,String.class);method.setAccessible(true);method.invoke(b,e.api,((coop.session.CoopSessionState)get(b,"session")).localPlayerId());
        set(b,"authorityReplicaEngine",e.api);set(b,"authorityEngineReplicaBattle",t.battleId());
    }
    static InputEventAPI esc(AtomicBoolean consumed){return api(InputEventAPI.class,(m,a)->switch(m){case "isConsumed"->consumed.get();case "consume"->{consumed.set(true);yield null;}case "isKeyDownEvent"->true;case "getEventValue"->org.lwjgl.input.Keyboard.KEY_ESCAPE;default->null;});}
    @TestFactory Collection<DynamicTest> onlyActualAuthorityKeepsNativeVictoryForTwoThreeFourPlayers(){var tests=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++){int count=n;tests.add(DynamicTest.dynamicTest(n+" players",()->{try(var p=new CoopCombatPause280Test.Party(count)){
        location(p.room.saved,"Corvus");for(var actor:p.players){var b=p.bridges.get(actor);match(b);var e=new Engine();b.prepareCombatScene(e.api);
            assertEquals(actor==p.room.h?0:1,e.timer);var consumed=new AtomicBoolean();b.captureCombatInputEvents(e.api,List.of(esc(consumed)));assertFalse(consumed.get(),"ordinary ESC retains its native menu");assertEquals(0,e.ends);
            if(actor!=p.room.h){e.timer=8;b.captureCombatInputEvents(e.api,List.of());assertEquals(8,e.timer,"other mod's longer hold remains");}
        }
    }}));}return tests;}
    @TestFactory Collection<DynamicTest> delegatedAOwnsVictoryWhileBAndCRemainReplicas(){var tests=new ArrayList<DynamicTest>();for(int n:new int[]{2,3})tests.add(DynamicTest.dynamicTest("delegated "+n,()->{try(var p=new CoopCombatPause280Test.DelegatedParty(n)){
        location(p.room.saved,"Corvus");for(var actor:p.players){var b=p.bridges.get(actor);match(b);var e=new Engine();b.prepareCombatScene(e.api);assertEquals(actor==p.room.a?0:1,e.timer);
            if(actor!=p.room.a){committed(b,e);actor.co.reportFault("fixture fault");e.timer=0;b.onCombatFrame(e.api,200);assertEquals(1,e.timer,"fault hold must not reveal replica victory");}
        }
    }}));return tests;}
    @Test void actualCombatPluginInitializesLeaseBeforeFirstBannerAndRefreshesPreCore()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.bridges.get(p.room.a);assertSame(b,CoopBattleBridge.active());location(p.room.saved,"Corvus");match(b);var e=new Engine();var plugin=new CoopBattleStatusCombatPlugin();
        plugin.init(e.api);assertEquals(1,e.timer);e.timer=0;var consumed=new AtomicBoolean();plugin.processInputPreCoreControls(1/60f,List.of(esc(consumed)));assertEquals(1,e.timer);assertFalse(consumed.get());
        var t=CoopCombatPause280Test.transition(b);t.apply(CoopBattleTransition.Action.RETURN_BEGIN,p.room.h.id(),"WIN",100);plugin.processInputPreCoreControls(1/60f,List.of());assertEquals(0,e.timer);assertEquals(1,e.ends);
    }}

    @Test
    void callbacksFromAnUnloadedCombatEngineCannotAcquireTheNewSessionsVictoryHold() throws Exception {
        try (var room = new Rig(2);
             var outgoing = new CoopBattleBridge(room.a.net, room.a.session, room.now::get, new CoopSharedPauseCoordinator())) {
            var replicas = Set.of(room.a.id());
            room.h.session.recordSeedLock(123, "seed", "fp");
            String session = room.h.session.sessionId();
            CoopCombatPause280Test.activate(outgoing, room.a.session, room.h.id(), replicas,
                    CoopBattleIdentity.createId(session, room.h.id(), 1));
            location(room.saved, "Corvus");
            match(outgoing);
            var oldEngine = new Engine();
            var oldPlugin = new CoopBattleStatusCombatPlugin();
            oldPlugin.init(oldEngine.api);
            assertEquals(1, oldEngine.timer);

            try (var active = new CoopBattleBridge(room.a.net, room.a.session, room.now::get, new CoopSharedPauseCoordinator())) {
                CoopCombatPause280Test.activate(active, room.a.session, room.h.id(), replicas,
                        CoopBattleIdentity.createId(session, room.h.id(), 2));
                match(active);
                assertSame(active, CoopBattleBridge.active());
                outgoing.close();
                outgoing.close();
                oldEngine.timer = 0;
                oldPlugin.init(oldEngine.api);
                oldPlugin.processInputPreCoreControls(0, List.of());
                oldPlugin.advance(0, List.of());
                oldPlugin.renderInUICoords(null);
                assertEquals(0, oldEngine.timer);
                assertEquals(0, oldEngine.ends);
                assertSame(active, CoopBattleBridge.active());

                var freshEngine = new Engine();
                var freshPlugin = new CoopBattleStatusCombatPlugin();
                freshPlugin.init(freshEngine.api);
                assertEquals(1, freshEngine.timer);
            }
        }
    }
    @Test void firstSceneRequiresAcceptedConsentAndMatchingActualTargetAndLocation()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.bridges.get(p.room.a);var original=CoopCombatPause280Test.transition(b);location(p.room.saved,"Corvus");match(b);set(b,"localBattleActive",false);set(b,"localBattleSharesTransition",false);
        var t=new CoopBattleTransition(original.sessionId(),"early",original.battleId(),p.room.h.id(),Set.of(p.room.a.id()),1);set(b,"sharedBattleTransition",t);t.apply(CoopBattleTransition.Action.OFFER,p.room.h.id(),"",1);
        var e=new Engine();b.prepareCombatScene(e.api);assertEquals(0,e.holds);t.apply(CoopBattleTransition.Action.ACCEPT,p.room.a.id(),"",1);b.prepareCombatScene(e.api);assertEquals(0,e.holds);
        t.apply(CoopBattleTransition.Action.START,p.room.h.id(),"",1);e.target="wrong";b.prepareCombatScene(e.api);assertEquals(0,e.holds);e.target="";b.prepareCombatScene(e.api);assertEquals(0,e.holds);
        e.target="npc";location(p.room.saved,"wrong");b.prepareCombatScene(e.api);assertEquals(0,e.holds);location(p.room.saved,"Corvus");e.simulation=true;b.prepareCombatScene(e.api);assertEquals(0,e.holds);
        e.simulation=false;b.prepareCombatScene(e.api);assertEquals(1,e.timer);var unrelated=new Engine();b.prepareCombatScene(unrelated.api);assertEquals(0,unrelated.timer,"same target cannot acquire a second engine");
    }}
    @Test void boundFirstSceneSurvivesCanonicalDisconnectBeforeCommitOrReplicaCreation()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.bridges.get(p.room.a);location(p.room.saved,"Corvus");match(b);set(b,"localBattleActive",false);set(b,"localBattleSharesTransition",false);
        var old=CoopCombatPause280Test.transition(b);var t=new CoopBattleTransition(old.sessionId(),"early",old.battleId(),p.room.h.id(),Set.of(p.room.a.id()),1);t.apply(CoopBattleTransition.Action.OFFER,p.room.h.id(),"",1);t.apply(CoopBattleTransition.Action.ACCEPT,p.room.a.id(),"",1);t.apply(CoopBattleTransition.Action.START,p.room.h.id(),"",1);set(b,"sharedBattleTransition",t);
        var e=new Engine();b.prepareCombatScene(e.api);assertEquals(1,e.timer);assertNull(get(b,"authorityEngineReplica"));p.room.a.net.online=false;p.room.a.session.onChannelDisconnected();
        for(int i=0;i<20;i++){e.timer=0;b.captureCombatInputEvents(e.api,List.of());b.onCombatFrame(e.api,100+i);assertEquals(1,e.timer);}
        var other=new Engine();b.onCombatFrame(other.api,200);assertEquals(0,other.timer);t.apply(CoopBattleTransition.Action.ABORT,p.room.h.id(),"cancel",201);e.timer=0;b.captureCombatInputEvents(e.api,List.of());assertEquals(0,e.timer);
    }}
    @Test void authenticatedReturnClearsTimerBeforePauseAndStreamFaultAndNeverRearms()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.bridges.get(p.room.a);location(p.room.saved,"Corvus");match(b);var e=new Engine();b.prepareCombatScene(e.api);committed(b,e);set(b,"replicaStreamPaused",true);e.paused=true;
        var t=CoopCombatPause280Test.transition(b);t.apply(CoopBattleTransition.Action.RETURN_BEGIN,p.room.h.id(),"WIN",100);p.room.a.net.online=false;p.room.a.session.onChannelDisconnected();
        for(int i=0;i<20;i++){b.captureCombatInputEvents(e.api,List.of());b.onCombatFrame(e.api,100+i);assertEquals(0,e.timer);assertFalse(e.paused);}assertEquals(1,e.ends);
    }}
    @Test void terminalReturnWorksWithoutEverCreatingAReplicaAndOrdinaryHoldFailureKeepsInputPath()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.bridges.get(p.room.a);location(p.room.saved,"Corvus");match(b);var e=new Engine();e.failHold=true;b.prepareCombatScene(e.api);long before=(long)get(b,"capturedInputCalls");b.captureCombatInputEvents(e.api,List.of());assertEquals(before+1,get(b,"capturedInputCalls"));
        var t=CoopCombatPause280Test.transition(b);t.apply(CoopBattleTransition.Action.RETURN_BEGIN,p.room.h.id(),"LOSS",100);b.onCombatFrame(e.api,100);assertEquals(1,e.ends);assertEquals(0,e.timer);assertNull(get(b,"authorityEngineReplica"));
    }}
    @Test void newCanonicalSessionCannotRenewOldNativeScene()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.bridges.get(p.room.a);location(p.room.saved,"Corvus");match(b);var e=new Engine();b.prepareCombatScene(e.api);p.room.a.session.guestAcceptHandshake("foreign-canonical","new-lease");e.timer=0;b.captureCombatInputEvents(e.api,List.of());assertEquals(0,e.timer);
    }}
    @Test void closedSceneAndUnacceptedActiveParticipantCannotAcquireVictoryHold()throws Exception{try(var p=new CoopCombatPause280Test.Party(3)){
        var b=p.bridges.get(p.room.b);location(p.room.saved,"Corvus");match(b);var original=CoopCombatPause280Test.transition(b);
        CoopCombatPause280Test.activate(b,p.room.b.session,p.room.h.id(),Set.of(p.room.a.id()),original.battleId());var e=new Engine();b.prepareCombatScene(e.api);assertEquals(0,e.timer);
        set(b,"sharedBattleTransition",original);b.prepareCombatScene(e.api);assertEquals(1,e.timer);b.close();e.timer=0;b.prepareCombatScene(e.api);b.captureCombatInputEvents(e.api,List.of());assertEquals(0,e.timer);
    }}
    @Test void campaignTeardownReleasesPreparedSceneAndFreshPursuitBindsOnlyItsOwnEngine()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.bridges.get(p.room.a);location(p.room.saved,"Corvus");match(b);var old=new Engine();b.prepareCombatScene(old.api);assertEquals(1,old.timer);
        var cleanup=CoopBattleBridge.class.getDeclaredMethod("onSessionEnded",SectorAPI.class);cleanup.setAccessible(true);cleanup.invoke(b,Global.getSector());old.timer=0;b.captureCombatInputEvents(old.api,List.of());assertEquals(0,old.timer);
        CoopCombatPause280Test.activate(b,p.room.a.session,p.room.h.id(),Set.of(p.room.a.id()),CoopBattleIdentity.createId(p.room.h.session.sessionId(),p.room.h.id(),100));match(b);var next=new Engine();b.prepareCombatScene(next.api);assertEquals(1,next.timer);b.captureCombatInputEvents(old.api,List.of());assertEquals(0,old.timer,"late old engine callback cannot acquire current pursuit");
    }}
    static CoopMessages.Message begin(End e,String id,String target){return CoopMessages.battleBegin(e.session.sessionId(),1,1,id,e.id(),"Corvus","enemy",target,CoopMessages.BattleKind.PLAYER).withSenderId(e.id());}
    static CoopMessages.Message end(End e,String id){return CoopMessages.battleEnd(e.session.sessionId(),2,2,id,e.id(),"WIN").withSenderId(e.id());}
    @Test void sharedEndOmitsOnlyBannerAndRetainsConcludedLedgerAndLateEventGuards()throws Exception{try(var p=new CoopCombatPause280Test.Party(3)){
        var b=p.host();match(b);String first=CoopBattleIdentity.createId(p.room.a.session.sessionId(),p.room.a.id(),20);var concluded=new ArrayList<List<String>>();b.setBattleFleetSink(new CoopBattleBridge.BattleFleetListener(){public void onLocalBattleBegun(List<String> ids){}public void onBattleConcluded(List<String> ids,boolean local){concluded.add(ids);}});
        b.handle(begin(p.room.a,first,"npc"));banners(b).clear();b.handle(end(p.room.a,first));assertTrue(banners(b).isEmpty());assertEquals(List.of(List.of("npc")),concluded);
        b.handle(begin(p.room.a,first,"npc"));b.handle(end(p.room.a,first));assertTrue(banners(b).isEmpty());assertEquals(1,concluded.size());
        String solo=CoopBattleIdentity.createId(p.room.a.session.sessionId(),p.room.a.id(),21);b.handle(begin(p.room.a,solo,"independent"));banners(b).clear();b.handle(end(p.room.a,first));assertTrue(banners(b).isEmpty());b.handle(end(p.room.a,solo));assertEquals(1,banners(b).size(),"solo guest keeps original result notice");assertEquals(List.of("independent"),concluded.get(1));
    }}
    @Test void authenticatedCommitUpgradesOnlyMatchingEarlierBeginOnTheSameLease()throws Exception{try(var p=new CoopCombatPause280Test.Party(3)){
        var b=p.host();var original=CoopCombatPause280Test.transition(b);match(b);set(b,"sharedBattleTransition",null);
        String a=CoopBattleIdentity.createId(p.room.a.session.sessionId(),p.room.a.id(),30),c=CoopBattleIdentity.createId(p.room.b.session.sessionId(),p.room.b.id(),31);
        b.handle(begin(p.room.a,a,"npc"));b.handle(begin(p.room.b,c,"independent"));banners(b).clear();
        var t=new CoopBattleTransition(original.sessionId(),"later",original.battleId(),p.room.h.id(),Set.of(p.room.a.id(),p.room.b.id()),1);t.apply(CoopBattleTransition.Action.OFFER,p.room.h.id(),"",1);for(var e:List.of(p.room.a,p.room.b))t.apply(CoopBattleTransition.Action.ACCEPT,e.id(),"",1);t.apply(CoopBattleTransition.Action.START,p.room.h.id(),"",1);for(var e:List.of(p.room.a,p.room.b))t.apply(CoopBattleTransition.Action.SCENE_READY,e.id(),"",1);set(b,"sharedBattleTransition",t);
        var commit=CoopBattleBridge.class.getDeclaredMethod("applyTransitionAction",CoopBattleTransition.Action.class,String.class,String.class,long.class,String.class);commit.setAccessible(true);assertEquals(true,commit.invoke(b,CoopBattleTransition.Action.COMMIT,p.room.h.id(),"joined",2L,"test"));
        b.handle(end(p.room.a,a));assertTrue(banners(b).isEmpty());b.handle(end(p.room.b,c));assertEquals(1,banners(b).size());
    }}
    @Test void earlierBeginFromRetiredLeaseDoesNotInheritNewCommitNotificationRole()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.host();var original=CoopCombatPause280Test.transition(b);match(b);set(b,"sharedBattleTransition",null);String id=CoopBattleIdentity.createId(p.room.a.session.sessionId(),p.room.a.id(),35);b.handle(begin(p.room.a,id,"npc"));banners(b).clear();
        p.room.h.session.hostAcceptHandshakeForPeer(p.room.a.id());p.room.h.session.peerRegistry().recordSeedLock(p.room.a.id(),123,"seed","fp");set(b,"sharedBattleTransition",original);
        var upgrade=CoopBattleBridge.class.getDeclaredMethod("upgradeSharedReplicaNotices");upgrade.setAccessible(true);upgrade.invoke(b);b.handle(end(p.room.a,id));assertEquals(1,banners(b).size(),"new lease cannot acquire old BEGIN's classification");
    }}
    @Test void delegatedHostObserverSuppressesOnlyBoundReplicaAndAuthorityStillReports()throws Exception{try(var r=new Rig()){
        r.h.session.recordSeedLock(123,"seed","fp");String shared=r.invite();r.active(shared);var b=new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new CoopSharedPauseCoordinator());try{
            set(b,"delegated",r.h.co);String replica=CoopBattleIdentity.createId(r.b.session.sessionId(),r.b.id(),40);b.handle(begin(r.b,replica,"npc"));banners(b).clear();b.handle(end(r.b,replica));assertTrue(banners(b).isEmpty());
            b.handle(begin(r.a,shared,"npc"));banners(b).clear();b.handle(end(r.a,shared));assertEquals(1,banners(b).size());
            String solo=CoopBattleIdentity.createId(r.c.session.sessionId(),r.c.id(),41);b.handle(begin(r.c,solo,"npc"));banners(b).clear();b.handle(end(r.c,solo));assertEquals(1,banners(b).size());
        }finally{b.close();}
    }}
}
