package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import coop.net.CoopMessages;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static coop.combat.CoopBattleTransition.Action.*;
import static org.junit.jupiter.api.Assertions.*;

import static coop.combat.CoopFreshPursuitInvitation297Test.*;
import static coop.combat.CoopPursuitOrders.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import static coop.net.CoopMessages.BattleTransitionAction;
import coop.combat.CoopAcceptedNativeEntry292Test.NativeUI;
import static coop.combat.CoopRemotePursuit55Test.*;
import static coop.combat.CoopBattleTransition.Phase.ACTIVE;
import static coop.combat.CoopBattleTransition.Phase.STARTING;
import static coop.combat.CoopBattleTransition.Phase.ACCEPTED;
import static coop.combat.CoopBattleTransition.Phase.ABORTED;
import org.junit.jupiter.params.provider.ValueSource;
import com.fs.starfarer.api.campaign.listeners.ListenerUtil;

@org.junit.jupiter.api.parallel.ResourceLock("java.lang.System.properties")
class CoopRemoteEntry56Test {
    final String flag="coop.remoteBattleControl",prior=System.getProperty(flag);
    final CoopAcceptedNativeEntry292Test setup=new CoopAcceptedNativeEntry292Test();
    final boolean nex=System.getProperty("coop.test.nexConfig")!=null;
    CombatEngineAPI previous;
    @BeforeEach void install()throws Exception{
        previous=Global.getCombatEngine();Global.setCombatEngine(null);
        System.setProperty(flag,"true");setup.setup();
        if(nex)call(setup,"installNexVersion",new Class<?>[]{String.class},"0.12.2d");
    }
    @AfterEach void release(){
        Global.setCombatEngine(previous);setup.restore();
        if(prior==null)System.clearProperty(flag);else System.setProperty(flag,prior);
    }
    static class Match extends Rig {
        Match(int n){super(n); h.net=new Link(h);h.session.recordSeedLock(123,"seed","fp");h.session.releaseLobby();
            for(End g:ends.subList(1,n)) {g.session.releaseLobby();confirm(g);}
        }
        void confirm(End g){
            String lease=g.session.peerSessionId(),sid=h.session.sessionId();
            assertTrue(h.session.confirmRemoteBattleCapability(g.id(),sid,lease));
            assertTrue(g.session.confirmRemoteBattleCapability(h.id(),sid,lease));
            assertTrue(h.session.remoteControlAgreed(g.id()));assertTrue(g.session.remoteControlAgreed(h.id()));
        }
    }
    static List<CoopMessages.Message> packets(End from,End to,String action) {
        return from.net.wire.stream().filter(w->w.to().isEmpty()||w.to().equals(to.id())).map(Wire::m)
            .filter(m->m.type()==CoopMessages.Type.REMOTE_CONTROL && action.equals(CoopRemoteControlRound.body(m).get("action"))).toList();
    }
    static CoopMessages.Message msg(End from,End to,String action){
        var l=packets(from,to,action);assertFalse(l.isEmpty(),action);
        return l.get(l.size()-1);
    }
    static CoopRemoteControlRound control(CoopBattleBridge b)throws Exception{
        return (CoopRemoteControlRound)get(b,"controls");
    }
    static void tick(CoopBattleBridge b,long now)throws Exception{
        call(b,"remoteCampaign",new Class<?>[]{long.class,boolean.class},now,true);
    }
    // Synthetic SDK, roster and drawing surface. The actual FID wrappers, overlay,
    // listener callbacks, receipts and authority state machine are not replaced.
    static class Panel implements CoopBattleBridge.PilotEnvironment {
        final CoopRemoteControlView56Test screen=new CoopRemoteControlView56Test();
        final SectorAPI sector;
        final NativeUI guest;
        boolean changed;
        Panel(NativeUI g)throws Exception{
            guest=g;g.trackRelease();g.show();var base=Global.getSector();
            screen.install();
            sector=(SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class<?>[]{SectorAPI.class},
                    (obj,m,a)->m.getName().equals("getListenerManager")?screen.sector.getListenerManager():m.invoke(base,a));
            set(g.bridge,"pilots",this);
        }
        public Map<String,Integer> roster(String id){return Map.of("native-member",changed?16:15);}
        boolean failBudget;
        public int budget(){
            if(failBudget)throw new IllegalStateException("budget unavailable");
            return 600;
        }
        public CoopRemoteDesk open(String s,String r,String h,String p,String l,Map<String,Integer> costs,int b) {
            return new CoopRemoteControlView(s,r,h,p,l,costs,b,new CoopRemoteControlView.Output(){
                public boolean valid(){return guest.local.net.online;}
                public boolean pilot(CoopCombatInputCommand c){throw new AssertionError("unauthorized");}
                public boolean order(CoopFleetCommand.Action a,String id,String t){throw new AssertionError("unauthorized");}
            },screen.surface);
        }
        boolean sampledCampaign;
        CombatEngineAPI campaignEngine;
        void use(){Global.setCombatEngine(campaignEngine);Global.setSector(sector);}
        void render(Rig room)throws Exception{
            var prior=List.copyOf(screen.entries);
            assertTrue(prior.stream().noneMatch(CoopRemoteControlView.class::isInstance));
            use();guest.bridge.handle(msg(room.h,guest.local,"PREPARE"));
            assertEquals(STARTING,model(guest).phase());
            if(!sampledCampaign)assertEquals(1,screen.entries.size());
            assertTrue(screen.entries.containsAll(prior));
            assertEquals(prior.size()+1,screen.entries.size());
            assertEquals(1,screen.entries.stream().filter(CoopRemoteControlView.class::isInstance).count());
            guest.wrapper.advance(.01f);
            assertTrue(guest.starts.isEmpty());assertFalse(guest.bridge.prepareNativeStation(guest.dialog));
            ListenerUtil.processCampaignInputPreCore(List.of());
            assertFalse(control(guest.bridge).desk.ready());
            screen.draw();tick(guest.bridge,room.now.get());
            assertTrue(control(guest.bridge).desk.ready());
            assertTrue(events(guest.local,room.h,BattleTransitionAction.SCENE_READY).isEmpty());
        }
        void active(Rig room)throws Exception{
            use();
            var active=msg(room.h,guest.local,"ACTIVE");
            guest.bridge.handle(active);guest.bridge.handle(active);
            assertEquals(ACTIVE,model(guest).phase());
            assertTrue(guest.starts.isEmpty());
            assertEquals("ACTIVE",guest.bridge.saveHold("",""));
        }
        void cut(Rig room)throws Exception{
            use();guest.local.net.online=false;
            tick(guest.bridge,room.now.incrementAndGet());
            assertTrue(screen.entries.isEmpty());assertTrue(guest.starts.isEmpty());
            assertFalse(guest.bridge.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",room.now.get()));
        }
    }
    static void preparePilot(Rig r,Host host,NativeUI ui,CoopHostedTransfer tx)throws Exception{
        var seat=ui.local; var sid=r.h.session.sessionId();
        ui.bridge.setBattleEntryFleetSync(f->null,(set,at)->set.equals(coop.fleet.CoopNpcFleetSetSnapshot.create(List.of(roster("npc")))),()->100);
        var parent=new CoopBattleTransition(sid,"st1."+tx.parent,tx.parent,r.h.id(),seat.id(),1);
        for(var action:List.of(OFFER,ACCEPT,START,SCENE_READY,COMMIT,RETURN_BEGIN,RETURN_READY,RETURN_COMMIT))
            assertTrue(parent.apply(action,action==ACCEPT||action==SCENE_READY||action==RETURN_READY?seat.id():r.h.id(),
                    action==RETURN_BEGIN?"WIN":"",1));
        set(ui.bridge,"sharedBattleTransition",parent);
        ((List<String>)get(ui.bridge,"sharedTransitionNpcFleetIds")).add("npc");
        ui.show();ui.bridge.handle(host.offered(seat));
        assertEquals(ACCEPTED,model(ui).phase());
        assertTrue(ui.bridge.dispatchInheritedPursuitEntry(ui.dialog));
        host.use();host.bridge.handle(events(seat,r.h,BattleTransitionAction.ACCEPT).get(0));
        ((Panel)get(ui.bridge,"pilots")).use();ui.bridge.handle(last(r.h,seat,CoopMessages.Type.BATTLE_ENTRY));
        call(ui.bridge,"driveBattleEntryReady",new Class<?>[]{SectorAPI.class,long.class},Global.getSector(),r.now.get());
        host.use();host.bridge.handle(last(seat,r.h,CoopMessages.Type.BATTLE_ENTRY));
    }
    @ParameterizedTest @ValueSource(strings={"early","pendingB","lastB","bothReady","changed","revokeResume","lostAbort","cutAfterDispatch","withdrawBeforeFrame","slowEngine","complete","lostReceipt","renew","renewWithoutDesk","renewAtDeadline","expires"})
    void inheritedPursuit(String mode)throws Exception {
        try(var r=new Match(3);var host=new Host(r,3);var a=new NativeUI(r,r.a,false,null,nex);var b=new NativeUI(r,r.b,false,null,nex)){
            var aa=new Panel(a);var bb=new Panel(b);
            set(host.bridge,"pilots",aa);
            var h=r.h;String sid=h.session.sessionId();
            var stage=host.stage("npc");var roster=Set.of(h.id(),r.a.id(),r.b.id());
            host.sealPrior(stage,r.a.id(),roster);
            host.bridge.setBattleEntryFleetSync(f->roster(f.getId()),(set,time)->false,()->100);
            var prior=host.model();
            coop.career.CoopEncounterRounds.seal(r.saved,prior.battleId(),"",r.a.id(),h.id(),prior.committedRound().rewardPlayers(),List.of("npc"));
            var src=(CoopEncounterContinuation)call(host.bridge,"continuation",new Class<?>[0]);
            var client=(CoopEncounterContinuation)call(a.bridge,"continuation",new Class<?>[0]);
            assertTrue(src.offerCopy(stage.dialog,r.a.id()));
            a.show();a.bridge.handle(last(h,r.a,CoopMessages.Type.ENCOUNTER_CONTINUATION));
            call(client,"queueSelection",new Class<?>[]{OptionId.class},OptionId.PURSUE);client.tick(null);
            host.use();host.bridge.handle(last(r.a,h,CoopMessages.Type.ENCOUNTER_CONTINUATION));
            var tx=(CoopHostedTransfer)get(host.bridge,"hostedTransfer");assertNotNull(tx);
            preparePilot(r,host,b,tx);preparePilot(r,host,a,tx);
            assertEquals(STARTING,host.model().phase());
            assertTrue(events(h,r.b,BattleTransitionAction.START).isEmpty());
            aa.render(r);
            var proofA=msg(r.a,h,"DESK_READY");
            host.use();if(!mode.equals("early"))host.bridge.handle(proofA);
            stage.wrapper.advance(.01f);assertEquals(0,stage.menu.pursuits());
            if(!mode.equals("pendingB")&&!mode.equals("early"))bb.render(r);
            host.use();
            if(!mode.equals("pendingB")&&!mode.equals("lastB")&&!mode.equals("early"))
                host.bridge.handle(msg(r.b,h,"DESK_READY"));
            if(Set.of("early","pendingB","lastB","bothReady","changed","revokeResume","lostAbort").contains(mode)){
                if(mode.equals("changed")) {
                    aa.changed=true;
                    assertFalse(host.bridge.prepareNativeStation(stage.dialog));
                    aa.changed=false;
                }
                aa.cut(r);host.use();h.net.connected.remove(r.a.id());
                host.bridge.observeDelegatedDrop(sid,r.a.id(),r.a.session.peerSessionId(),60001);
                assertEquals(ABORTED,host.model().phase());
                host.bridge.handle(proofA);
                assertEquals(0,stage.menu.pursuits());
                assertTrue(prior.returnedVictory());
                var order=read(r.saved,tx.target,tx.parent);
                assertEquals(REVIEW,order.get("phase"));assertEquals(tx.operation,order.get("operation"));
                assertTrue(packets(h,r.b,"ACTIVE").isEmpty());
                bb.use();var abort=events(h,r.b,BattleTransitionAction.ABORT).get(0);
                if(mode.equals("lostAbort")){
                    int sent=events(h,r.b,BattleTransitionAction.ABORT).size();
                    r.now.addAndGet(1001);
                    tick(b.bridge,r.now.get());
                    var repeated=msg(r.b,h,"DESK_READY");
                    host.use();
                    host.bridge.handle(repeated);
                    assertEquals(sent+1,events(h,r.b,BattleTransitionAction.ABORT).size());
                    assertEquals(0,stage.menu.pursuits());
                    assertTrue(prior.returnedVictory());
                    abort=events(h,r.b,BattleTransitionAction.ABORT).get(sent);
                    bb.use();
                }
                b.bridge.handle(abort);b.bridge.handle(abort);b.wrapper.advance(.02f);
                assertTrue(bb.screen.entries.isEmpty());assertEquals(ABORTED,model(b).phase());
                assertTrue(b.starts.isEmpty());assertFalse(b.wrapper.hasDeferredEngage());
                assertNull(b.activeDialog);assertNull(b.own.getBattle());assertEquals(1,b.dismissals);
                assertFalse(b.bridge.needsOriginalSceneForSave());
                if(mode.equals("revokeResume")){
                    host.use();CoopMultiplayerLifecycle285Test.renew(r,r.a);r.a.net.online=true;r.confirm(r.a);
                    int before=events(h,r.a,BattleTransitionAction.ABORT).size();
                    host.bridge.replayConfirmedReturn(r.a.id());
                    assertEquals(before+1,events(h,r.a,BattleTransitionAction.ABORT).size());
                    aa.use();a.bridge.handle(events(h,r.a,BattleTransitionAction.ABORT).get(before));
                }else{
                    aa.use();a.bridge.expireGuestPursuit();
                }
                a.wrapper.advance(.02f);
                assertTrue(a.starts.isEmpty());assertFalse(a.wrapper.hasDeferredEngage());
                assertNull(a.activeDialog);assertNull(a.own.getBattle());assertEquals(1,a.dismissals);
                assertEquals(ABORTED,model(a).phase());
                System.out.println("F38 "+mode+" real A/B FID and campaign desk; no native call on H/A/B; A without ABORT detached; B revoked; WIN and original REVIEW");
                return;
            }
            var stats=api(com.fs.starfarer.api.characters.MutableCharacterStatsAPI.class,(n,x)->n.equals("getStoryPoints")?20:null);
            var main=(SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class<?>[]{SectorAPI.class},
                    (p,m,x)->m.getName().equals("getPlayerStats")?stats:m.invoke(host.sector,x));
            Global.setSector(main);stage.wrapper.advance(.01f);
            assertEquals(1,stage.menu.pursuits());
            // Stock H menu is a recording stub in this inherited scenario. Drive
            // the wrapper's actual pre-CONTINUE checks; no synthetic guest engine.
            host.use();
            assertTrue(host.bridge.prepareNativeStation(stage.dialog));
            host.bridge.observeNativeDispatch(stage.dialog);
            assertFalse(host.bridge.prepareNativeStation(stage.dialog));
            assertTrue(packets(h,r.a,"ACTIVE").isEmpty());
            if(mode.equals("withdrawBeforeFrame")){
                aa.use();
                control(a.bridge).desk.close();
                tick(a.bridge,r.now.incrementAndGet());
                assertTrue(aa.screen.entries.isEmpty());
                host.use();host.bridge.handle(msg(r.a,h,"WITHDRAW"));
                host.bridge.handle(proofA);
                assertTrue(control(host.bridge).seats.get(r.a.id()).reopen);
            }
            if(mode.equals("cutAfterDispatch")){
                aa.cut(r);host.use();h.net.connected.remove(r.a.id());
                host.bridge.observeDelegatedDrop(sid,r.a.id(),r.a.session.peerSessionId(),60001);
                host.bridge.handle(msg(r.b,h,"DESK_READY"));
                host.bridge.tickCampaign(host.sector,false,r.now.get());
                assertFalse(control(host.bridge).retired);
                assertEquals("NATIVE_RETURN",host.bridge.saveHold("",""));
            }
            if(mode.equals("slowEngine")) {
                r.now.set(61002);
                for(var pilot:List.of(aa,bb)){
                    pilot.use();
                    call(pilot.guest.bridge,"driveSharedTransitionInCombat",new Class<?>[]{long.class},r.now.get());
                    assertEquals(STARTING,model(pilot.guest).phase());
                }
                host.use();tick(host.bridge,r.now.get());
                assertEquals("NATIVE_RETURN",host.bridge.saveHold("",""));
                assertEquals(STARTING,host.model().phase());
            }
            var he=frame(host.bridge,new BattleCreationContext(host.player,FleetGoal.ATTACK,stage.target,FleetGoal.ESCAPE),r.now.get());
            assertEquals(ACTIVE,host.model().phase());
            assertFalse(host.model().acceptedActions().containsKey(SCENE_READY));
            assertEquals(ENTERED,read(r.saved,tx.target,tx.parent).get("phase"));
            assertTrue(prior.returnedVictory());
            bb.active(r);host.use();Global.setCombatEngine(he);host.bridge.handle(msg(r.b,h,"ACTIVE_ACK"));
            if(mode.equals("withdrawBeforeFrame")){
                assertTrue(packets(h,r.a,"ACTIVE").isEmpty());
                assertTrue(packets(h,r.a,"PREPARE").size()>=2);
                aa.render(r);host.use();Global.setCombatEngine(he);
                host.bridge.handle(msg(r.a,h,"DESK_READY"));
                assertFalse(control(host.bridge).seats.get(r.a.id()).reopen);
                host.bridge.handle(msg(r.a,h,"WITHDRAW"));
                assertFalse(control(host.bridge).seats.get(r.a.id()).reopen);
            }
            if(mode.equals("cutAfterDispatch")){
                assertTrue(packets(h,r.a,"ACTIVE").isEmpty());assertEquals(ACTIVE,host.model().phase());
            }else{
                if(mode.equals("lostReceipt")){
                    r.now.addAndGet(1001);host.bridge.handle(proofA);
                    assertEquals(2,packets(h,r.a,"ACTIVE").size());
                }
                aa.active(r);host.use();Global.setCombatEngine(he);host.bridge.handle(msg(r.a,h,"ACTIVE_ACK"));
                if(mode.startsWith("renew")||mode.equals("expires")){
                    disconnect(r,aa,host.bridge,he,mode,host.sector);
                }
            }
            assertEquals(1,stage.menu.pursuits());
            assertEquals(0,a.starts.size()+b.starts.size());
            System.out.println("F38 "+mode+" H actual original frame boundary -> ACTIVE, A/B native=0; no native SCENE_READY, original child ENTERED");
        }
    }
    static void disconnect(Match r,Panel a,CoopBattleBridge bridge,CombatEngineAPI he,boolean renew,SectorAPI sector)throws Exception{
        disconnect(r,a,bridge,he,renew?"renew":"expires",sector);
    }
    static void disconnect(Match r,Panel a,CoopBattleBridge bridge,CombatEngineAPI he,String mode,SectorAPI sector)throws Exception{
        String id=r.a.id(),old=r.a.session.peerSessionId();
        var round=control(bridge).round;
        var oldReady=msg(r.a,r.h,"DESK_READY");
        var oldActive=msg(r.h,r.a,"ACTIVE");
        var oldAck=msg(r.a,r.h,"ACTIVE_ACK");
        a.cut(r);Global.setSector(sector);Global.setCombatEngine(he);
        r.h.net.connected.remove(id);long due=r.now.get()+60000;
        bridge.observeDelegatedDrop(r.h.session.sessionId(),id,old,due);
        assertEquals(ACTIVE,round.phase());assertTrue(round.isParticipant(id));
        if(mode.startsWith("renew")){
            r.now.set(due-1);
            CoopMultiplayerLifecycle285Test.renew(r,r.a);r.a.net.online=true;r.confirm(r.a);
            bridge.onCombatFrame(he,r.now.get());
            if(mode.equals("renewWithoutDesk")){
                assertTrue(round.isParticipant(id));
                r.now.set(due);bridge.onCombatFrame(he,due);
                assertFalse(round.isParticipant(id));
                assertFalse(round.committedRound().rewardPlayers().contains(id));
                return;
            }
            a.use();a.guest.bridge.handle(oldActive);
            assertTrue(a.screen.entries.isEmpty());
            Global.setSector(sector);Global.setCombatEngine(he);
            bridge.handle(oldReady);bridge.handle(oldAck);
            call(bridge,"pollRemoteHost",new Class<?>[]{long.class,boolean.class},r.now.get(),true);
            a.use();a.guest.bridge.handle(msg(r.h,r.a,"PREPARE"));
            ListenerUtil.processCampaignInputPreCore(List.of());a.screen.draw();tick(a.guest.bridge,r.now.get());
            Global.setSector(sector);Global.setCombatEngine(he);
            bridge.handle(msg(r.a,r.h,"DESK_READY"));
            a.active(r);
            if(mode.equals("renewAtDeadline"))r.now.set(due);
            Global.setSector(sector);Global.setCombatEngine(he);bridge.handle(msg(r.a,r.h,"ACTIVE_ACK"));
            if(mode.equals("renewAtDeadline")){
                assertFalse(control(bridge).seats.get(id).accepted);
                bridge.onCombatFrame(he,due);
                assertFalse(round.isParticipant(id));
                assertFalse(round.committedRound().rewardPlayers().contains(id));
                var notice=msg(r.h,r.a,"SEAT_EXPIRED");
                var delayed=msg(r.h,r.a,"ACTIVE");
                var stalePrepare=msg(r.h,r.a,"PREPARE");
                a.use();
                a.guest.bridge.handle(notice);
                a.guest.bridge.handle(notice);
                a.guest.bridge.handle(stalePrepare);
                a.guest.bridge.handle(delayed);
                a.guest.wrapper.advance(.01f);
                assertTrue(control(a.guest.bridge).localExpired);
                assertNull(a.guest.activeDialog);
                assertNull(a.guest.own.getBattle());
                assertTrue(a.screen.entries.isEmpty());
                assertEquals(1,a.guest.dismissals);
                assertEquals(ACTIVE,round.phase());
                assertTrue(round.committedRound().rewardPlayers().contains(r.h.id()));
                return;
            }
            assertTrue(control(bridge).seats.get(id).accepted);
            assertNotEquals(old,control(bridge).seats.get(id).lease);
        }else{
            r.now.set(due);bridge.onCombatFrame(he,due);
            assertEquals(ACTIVE,round.phase());assertFalse(round.isParticipant(id));
            assertFalse(round.committedRound().rewardPlayers().contains(id));
            assertTrue(round.committedRound().rewardPlayers().contains(r.h.id()));
            bridge.handle(oldReady);bridge.handle(oldAck);
            a.use();a.guest.bridge.expireGuestPursuit();
            a.guest.wrapper.advance(.01f);
            assertFalse(a.guest.wrapper.hasDeferredEngage());
            assertTrue(a.screen.entries.isEmpty());
            assertTrue(a.guest.starts.isEmpty());
            assertTrue(control(a.guest.bridge).retired);
            assertNull(a.guest.activeDialog);
            assertNull(a.guest.own.getBattle());assertEquals(1,a.guest.dismissals);
            a.guest.bridge.expireGuestPursuit();
            assertEquals(1,a.guest.dismissals);
            a.guest.bridge.tickCampaign(a.sector,false,due+1);
            assertNotEquals("ACTIVE",a.guest.bridge.saveHold("",""));
        }
    }
    private SectorAPI hostSector;
    private String clockCase;
    private final AtomicInteger offset=new AtomicInteger();
    private final AtomicReference<BattleCreationContext> sampleContext=new AtomicReference<>();
    private CombatEngineAPI residual(){
        var ship=api(ShipAPI.class,(m,x)->switch(m){
            case "getFleetMemberId" -> clockCase.equals("member")?"private-member":null;
            case "getOriginalOwner" -> 1;
            case "getFleetMember" -> throw new AssertionError("no lazy member lookup");
            default -> null;
        });
        return api(CombatEngineAPI.class,(m,x)->switch(m){
            case "getPlayerShip" -> throw new AssertionError("no lazy ship creation");
            case "getContext" -> sampleContext.get();
            case "getShips" -> switch(clockCase){
                case "member","preview" -> List.of(ship);
                case "unreadable" -> throw new IllegalStateException("ships");
                case "unknown" -> null;
                default -> List.of();
            };
            case "isMission" -> true;
            case "isInCampaign" -> clockCase.equals("combat");
            case "isSimulation" -> clockCase.equals("sim");
            case "isPaused" -> clockCase.equals("paused") || clockCase.equals("pausedAdvance");
            case "getTotalElapsedTime" -> {
                if(clockCase.equals("readFault"))throw new IllegalStateException("clock");
                if(clockCase.equals("nan"))yield Float.NaN;
                if(clockCase.equals("negative"))yield -1f;
                if(clockCase.equals("frame"))yield 0f;
                boolean all=(boolean)x[0];
                if(clockCase.equals("runningOnly"))yield all?0f:1f;
                yield all?21f+offset.get():clockCase.equals("total")?0f:11f;
            }
            case "getElapsedInLastFrame" -> Set.of("total","runningOnly").contains(clockCase)?0f:.016f;
            default -> null;
        });
    }
    private void sample(NativeUI ui, SectorAPI sector,Match r){
        if(clockCase==null)return;
        var before=Global.getSector();var old=Global.getCombatEngine();
        try{
            Global.setSector(sector);Global.setCombatEngine(idle);
            ui.bridge.tickCampaign(sector,true,r.now.incrementAndGet());
            if(clockCase.equals("single") || clockCase.equals("changedHostWait") && ui.local==r.h)return;
            if(clockCase.endsWith("Advance"))offset.incrementAndGet();
            ui.bridge.tickCampaign(sector,true,r.now.incrementAndGet());
            if(clockCase.endsWith("Advance"))offset.incrementAndGet();
        }finally{Global.setSector(before);Global.setCombatEngine(old);}
    }
    @ParameterizedTest @ValueSource(strings={"total","frame","fixed","paused","A-first","B-first","guest","veto","timeout","solo","retry",
            "runningOnly","readFault","member","preview","sim","combat","unknown","unreadable","nan","negative","timeAdvance","pausedAdvance",
            "changedClock","changedContext","changedEngine","covered","returnTitle","single",
            "changedBinding","changedHost","changedHostWait","changedGeneration","changedTarget","changedSector"})
    void campaignClock(String mode)throws Exception{
        clockCase=mode;installIdle();sampleContext.set(new BattleCreationContext(null,null,null,null));idle=residual();Global.setCombatEngine(idle);
        switch(mode){
            case "total","frame","fixed","paused" -> hostInvitationDoesNotDispatchOnFirstVoteOrDesk(false);
            case "A-first","B-first" -> {reverse=mode.equals("A-first");hostInvitationDoesNotDispatchOnFirstVoteOrDesk(true);}
            case "guest","retry" -> firstEngagement(mode.equals("guest")?"normal":"dismissFailure");
            case "timeout","veto","solo" -> hostCancellationCannotReplayTheOriginalEngage(switch(mode){
                case "timeout" -> "entryTimeout";case "veto" -> "veto";default -> "soloAfterVeto";});
            default -> {
                try(var r=new Match(2);var a=new NativeUI(r,r.a,false,null,nex);
                        var h=new NativeUI(r,r.h,false,null,nex).trackRelease()){
                    var panel=new Panel(a);bindIdle(panel);hostOffer(r,h,panel);
                    var prepare=guestJoin(r,h,panel);
                    panel.use();a.bridge.handle(prepare);a.bridge.dispatchAcceptedGuestEntry(a.dialog);
                    var entry=(CoopBattleEntryPreparation)get(a.bridge,"battleEntryPreparation");
                    var settings=Global.getSettings();
                    if(mode.equals("covered"))a.visibleTab=CoreUITabId.REFIT;
                    if(mode.equals("returnTitle"))Global.setSettings(api(SettingsAPI.class,(m,x)->m.equals("getCurrentState")?GameState.TITLE:null));
                    var sig=new Class[]{SectorAPI.class,long.class};
                    call(a.bridge,"driveBattleEntryReady",sig,panel.sector,r.now.get());
                    if(mode.equals("covered") || mode.equals("returnTitle")){
                        assertFalse(entry.locallyReady());a.visibleTab=null;Global.setSettings(settings);
                        call(a.bridge,"driveBattleEntryReady",sig,panel.sector,r.now.incrementAndGet());
                        assertTrue(entry.locallyReady());return;
                    }
                    if(!mode.startsWith("changed")){
                        assertFalse(entry.locallyReady());assertTrue(panel.screen.entries.stream().noneMatch(CoopRemoteControlView.class::isInstance));assertTrue(h.starts.isEmpty());return;
                    }
                    assertTrue(entry.locallyReady());
                    var ready=last(r.a,r.h,CoopMessages.Type.BATTLE_ENTRY);
                    Global.setSector(hostSector);h.bridge.handle(ready);
                    if(mode.equals("changedHostWait")){
                        assertEquals(ACCEPTED,model(h).phase());assertTrue(packets(r.h,r.a,"PREPARE").isEmpty());
                        h.bridge.tickCampaign(hostSector,true,r.now.incrementAndGet());
                        assertEquals(STARTING,model(h).phase());assertTrue(h.starts.isEmpty());
                        assertEquals(1,packets(r.h,r.a,"PREPARE").size());return;
                    }
                    var start=msg(r.h,r.a,"PREPARE");
                    panel.use();
                    if(mode.equals("changedHost")){
                        panel.render(r);Global.setSector(hostSector);
                        h.bridge.handle(msg(r.a,r.h,"DESK_READY"));h.wrapper.advance(.01f);
                        offset.incrementAndGet();
                        assertFalse(h.bridge.prepareNativeStation(h.dialog));assertFalse(control(h.bridge).dispatched);
                        assertTrue(h.starts.isEmpty());return;
                    }
                    if(mode.equals("changedBinding"))set(a.bridge,"deploymentEntryEngine",idle);
                    if(mode.equals("changedTarget"))a.attachedTarget=h.battle;
                    if(mode.equals("changedSector"))Global.setSector(hostSector);
                    if(mode.equals("changedGeneration")){
                        CoopMultiplayerLifecycle285Test.renew(r,r.a);r.a.net.online=true;r.confirm(r.a);
                        var generation=coop.net.CoopNetService.class.getDeclaredField("connectionGeneration");
                        generation.setAccessible(true);
                        generation.setLong(r.a.net,r.a.net.connectionGeneration()+1);
                        assertFalse(entry.stillPrepared(a.dialog,"npc"));
                        a.bridge.handle(start);assertTrue(packets(r.a,r.h,"DESK_READY").isEmpty());
                        assertTrue(panel.screen.entries.stream().noneMatch(CoopRemoteControlView.class::isInstance));return;
                    }
                    if(mode.equals("changedClock"))offset.incrementAndGet();
                    if(mode.equals("changedEngine"))Global.setCombatEngine(residual());
                    if(mode.equals("changedContext"))sampleContext.set(new BattleCreationContext(null,null,null,null));
                    assertFalse(entry.sendReady(a.dialog,"npc",r.now.get()));
                    a.bridge.handle(start);a.bridge.handle(start);
                    assertTrue(panel.screen.entries.stream().noneMatch(CoopRemoteControlView.class::isInstance));assertTrue(packets(r.a,r.h,"DESK_READY").isEmpty());
                }
            }
        }
    }

    private CombatEngineAPI idle;
    private boolean reverse;
    private void installIdle() {
        var base=Global.getSettings();
        Global.setSettings((SettingsAPI)java.lang.reflect.Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),
                new Class[]{SettingsAPI.class},(p,m,a)->m.getName().equals("getCurrentState")?GameState.CAMPAIGN:m.invoke(base,a)));
        idle=CoopRemoteCampaignRelease56Test.idleEngine();
        Global.setCombatEngine(idle);
    }
    private void bindIdle(Panel panel) {
        if(idle==null || panel==null)return;
        panel.campaignEngine=idle;
        panel.sampledCampaign=clockCase!=null;
        if(nex){
            panel.guest.additionalEnemy=api(CampaignFleetAPI.class,(m,a)->null);
            CoopAcceptedNativeEntry292Test.nativeField(panel.guest.nativeDialog,"ongoingBattle",true);
        }
    }
    @ParameterizedTest @ValueSource(strings={"host","B-first","A-first","guest","timeout","veto","solo","retry"})
    void retainedCampaignEngine(String path)throws Exception {
        installIdle();
        switch(path){
            case "guest","retry" -> firstEngagement(path.equals("guest")?"normal":"dismissFailure");
            case "host" -> hostInvitationDoesNotDispatchOnFirstVoteOrDesk(false);
            case "B-first","A-first" -> {
                reverse=path.equals("A-first");
                hostInvitationDoesNotDispatchOnFirstVoteOrDesk(true);
            }
            default -> hostCancellationCannotReplayTheOriginalEngage(switch(path){
                case "timeout" -> "entryTimeout";
                case "veto" -> "veto";
                default -> "soloAfterVeto";
            });
        }
    }

    @ParameterizedTest @ValueSource(strings={"retry","changed","target","late","expired","aborted","hostChanged"})
    void readyEngineEdges(String fault)throws Exception{
        installIdle();
        try(var r=new Match(2);var a=new NativeUI(r,r.a,false,null,nex);
                var h=new NativeUI(r,r.h,false,null,nex).trackRelease()){
            var panel=new Panel(a);
            bindIdle(panel);
            hostOffer(r,h,panel);
            var prepare=guestJoin(r,h,panel);
            panel.use();a.bridge.handle(prepare);a.bridge.dispatchAcceptedGuestEntry(a.dialog);
            var entry=(CoopBattleEntryPreparation)get(a.bridge,"battleEntryPreparation");
            var signature=new Class[]{SectorAPI.class,long.class};
            if(fault.equals("retry")){
                Global.setCombatEngine(api(CombatEngineAPI.class,(m,x)->m.equals("isSimulation")?true:null));
                call(a.bridge,"driveBattleEntryReady",signature,panel.sector,r.now.get());
                assertFalse(entry.locallyReady());
                panel.use();
            }
            call(a.bridge,"driveBattleEntryReady",signature,panel.sector,r.now.get());
            assertTrue(entry.locallyReady());
            var ready=last(r.a,r.h,CoopMessages.Type.BATTLE_ENTRY);
            Global.setSector(hostSector);
            if(fault.equals("expired")){
                r.now.addAndGet(CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS);
                h.bridge.handle(ready);h.bridge.handle(ready);
                assertTrue(packets(r.h,r.a,"PREPARE").isEmpty());
                assertTrue(h.starts.isEmpty());return;
            }
            h.bridge.handle(ready);h.bridge.handle(ready);
            var start=msg(r.h,r.a,"PREPARE");
            if(fault.equals("retry") || fault.equals("hostChanged")){
                panel.render(r);
                Global.setSector(hostSector);
                if(fault.equals("hostChanged"))Global.setCombatEngine(CoopRemoteCampaignRelease56Test.idleEngine());
                h.bridge.handle(msg(r.a,r.h,"DESK_READY"));h.wrapper.advance(.01f);
                if(h.options.containsKey(OptionId.CONTINUE_INTO_BATTLE))
                    h.wrapper.optionSelected("Continue",OptionId.CONTINUE_INTO_BATTLE);
                assertEquals(fault.equals("retry")?1:0,h.starts.size());return;
            }
            panel.use();
            if(fault.equals("late"))r.now.addAndGet(CoopBattleTransition.DEFAULT_JOIN_TIMEOUT_MILLIS);
            if(fault.equals("target"))a.attachedTarget=h.battle;
            if(fault.equals("changed") || fault.equals("aborted"))
                Global.setCombatEngine(CoopRemoteCampaignRelease56Test.idleEngine());
            if(fault.equals("aborted")){
                call(a.bridge,"driveBattleEntryReady",signature,panel.sector,r.now.get());
                assertEquals(ABORTED,model(a).phase());
                assertEquals("REPLICA_RETURN",a.bridge.saveHold("",""));
                panel.use();tick(a.bridge,r.now.get());tick(a.bridge,r.now.get());
                assertEquals(1,a.leaves);assertEquals(1,a.dismissals);
                assertEquals("",a.bridge.saveHold("",""));
            }
            a.bridge.handle(start);a.bridge.handle(start);
            assertTrue(packets(r.a,r.h,"DESK_READY").isEmpty());
            assertTrue(panel.screen.entries.isEmpty());
            assertFalse(model(a).acceptedActions().containsKey(START));
            assertTrue(a.starts.isEmpty());assertTrue(h.starts.isEmpty());
        }
    }

    private void hostOffer(Match r,NativeUI h,Panel panel)throws Exception{
        set(h.bridge,"pilots",panel);
        h.bridge.setBattleEntryFleetSync(f->roster(f.getId()),(set,at)->false,()->100);
        h.show();hostSector=Global.getSector();sample(h,hostSector,r);sample(panel.guest,panel.sector,r);h.wrapper.optionSelected("Attack",OptionId.ENGAGE);
        assertTrue(h.wrapper.hasDeferredEngage());assertTrue(h.starts.isEmpty());
        assertEquals(CoopBattleTransition.Phase.OFFERED,model(h).phase());
    }

    private CoopMessages.Message guestJoin(Match r,NativeUI h,Panel seat)throws Exception{
        var ui=seat.guest;
        ui.bridge.setBattleEntryFleetSync(f->null,(set,at)->set.equals(
                coop.fleet.CoopNpcFleetSetSnapshot.create(List.of(roster("npc")))),()->100);
        seat.use();
        ui.bridge.handle(events(r.h,ui.local,BattleTransitionAction.OFFER).get(0));
        assertTrue(ui.bridge.acceptBattleInvitation(model(ui).transitionId()));
        var accept=last(ui.local,r.h,CoopMessages.Type.BATTLE_TRANSITION);
        Global.setSector(hostSector);h.bridge.handle(accept);
        return last(r.h,ui.local,CoopMessages.Type.BATTLE_ENTRY);
    }

    private void confirmNative(Match r,NativeUI h,Panel seat,CoopMessages.Message prepare)throws Exception{
        var ui=seat.guest;seat.use();
        ui.bridge.handle(prepare);
        ui.bridge.dispatchAcceptedGuestEntry(ui.dialog);
        call(ui.bridge,"driveBattleEntryReady",new Class<?>[]{SectorAPI.class,long.class},Global.getSector(),r.now.get());
        assertTrue(ui.starts.isEmpty());
        var ready=last(ui.local,r.h,CoopMessages.Type.BATTLE_ENTRY);
        assertEquals("READY",CoopMessages.payload(ready).requiredString("action"));
        Global.setSector(hostSector);h.bridge.handle(ready);h.bridge.handle(ready);
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void hostInvitationDoesNotDispatchOnFirstVoteOrDesk(boolean three)throws Exception{
        try(var r=new Match(three?3:2);var a=new NativeUI(r,r.a,false,null,nex);
                var b=three?new NativeUI(r,r.b,false,null,nex):null;
                var h=new NativeUI(r,r.h,false,null,nex).trackRelease()){
            var aa=new Panel(a);var bb=three?new Panel(b):null;
            bindIdle(aa);
            hostOffer(r,h,aa);
            var t=model(h);
            if(three){
                bindIdle(bb);sample(bb.guest,bb.sector,r);
                var first=guestJoin(r,h,reverse?aa:bb);
                confirmNative(r,h,reverse?aa:bb,first);
                assertTrue(h.starts.isEmpty());assertTrue(packets(r.h,r.b,"PREPARE").isEmpty());
                r.now.addAndGet(1000);
            }
            var next=guestJoin(r,h,reverse?bb:aa);
            assertEquals(ACCEPTED,t.phase());assertTrue(h.starts.isEmpty());
            confirmNative(r,h,reverse?bb:aa,next);
            assertEquals(STARTING,t.phase());
            assertTrue(events(r.h,r.a,BattleTransitionAction.START).isEmpty());
            if(three){
                bb.render(r);Global.setSector(hostSector);
                var proofB=msg(r.b,r.h,"DESK_READY");
                h.bridge.handle(proofB);h.bridge.handle(proofB);h.wrapper.advance(.01f);
                assertTrue(h.starts.isEmpty());assertTrue(packets(r.h,r.a,"ACTIVE").isEmpty());
            }
            aa.render(r);Global.setSector(hostSector);
            var proof=msg(r.a,r.h,"DESK_READY");
            h.bridge.handle(proof);h.bridge.handle(proof);
            h.wrapper.advance(.01f);h.wrapper.advance(.01f);
            assertTrue(h.starts.isEmpty());
            assertTrue(h.options.containsKey(OptionId.CONTINUE_INTO_BATTLE));
            h.wrapper.optionSelected("Continue",OptionId.CONTINUE_INTO_BATTLE);
            assertEquals(1,h.starts.size());assertTrue(packets(r.h,r.a,"ACTIVE").isEmpty());
            hostDeployed(h.bridge,h.starts.get(0),r.now.get());
            assertEquals(ACTIVE,t.phase());
            aa.active(r);if(three)bb.active(r);
            assertTrue(a.starts.isEmpty());if(three)assertTrue(b.starts.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(strings={"inviteTimeout","entryTimeout","veto","soloAfterVeto"})
    void hostCancellationCannotReplayTheOriginalEngage(String mode)throws Exception{
        try(var r=new Match(2);var a=new NativeUI(r,r.a,false,null,nex);
                var h=new NativeUI(r,r.h,false,null,nex).trackRelease()){
            var aa=new Panel(a);
            bindIdle(aa);
            hostOffer(r,h,aa);
            var t=model(h);
            var sector=Global.getSector();
            if(mode.equals("inviteTimeout")){
                r.now.addAndGet(60001);
                call(h.bridge,"expirePendingPreEngageIfNeeded",new Class<?>[]{long.class},r.now.get());
            }else if(mode.equals("entryTimeout")){
                var prepare=guestJoin(r,h,aa);
                aa.use();a.bridge.handle(prepare);a.bridge.dispatchAcceptedGuestEntry(a.dialog);
                Global.setSector(sector);
                assertEquals(ACCEPTED,t.phase());
                r.now.addAndGet(45063);
                call(h.bridge,"expirePendingPreEngageIfNeeded",new Class<?>[]{long.class},r.now.get());
                var abort=last(r.h,r.a,CoopMessages.Type.BATTLE_TRANSITION);
                aa.use();a.bridge.handle(abort);a.bridge.handle(abort);
                assertTrue(a.starts.isEmpty());assertFalse(a.bridge.isAnyCoopBattleActive());
                assertEquals("",a.bridge.saveHold("",""));
                Global.setSector(sector);
            }else{
                aa.use();a.bridge.handle(events(r.h,r.a,BattleTransitionAction.OFFER).get(0));
                assertTrue(a.bridge.declineBattleInvitation(model(a).transitionId()));
                var veto=last(r.a,r.h,CoopMessages.Type.BATTLE_TRANSITION);
                Global.setSector(sector);h.bridge.handle(veto);h.bridge.handle(veto);
            }
            assertEquals(ABORTED,t.phase());
            h.wrapper.advance(.01f);h.wrapper.advance(.01f);
            assertTrue(h.starts.isEmpty());assertFalse(t.acceptedActions().containsKey(START));
            assertFalse(t.acceptedActions().containsKey(COMMIT));
            assertFalse(h.bridge.isAnyCoopBattleActive());
            assertTrue(r.h.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.BATTLE_BEGIN));
            assertEquals("",h.bridge.saveHold("",""));
            if(mode.equals("soloAfterVeto")){
                var key=h.options.keySet().stream().filter(k->k.toString().startsWith("coop.soloAfterDecline:"))
                        .findFirst().orElseThrow();
                h.wrapper.optionSelected("only me",key);
                h.wrapper.optionSelected("stale",key);
                if(nex){
                    assertTrue(h.starts.isEmpty());
                    assertTrue(h.options.containsKey(OptionId.ENGAGE));
                    h.wrapper.optionSelected("Attack",OptionId.ENGAGE);
                }
                if(h.dialog.getOptionPanel().hasOption(OptionId.CONTINUE_INTO_BATTLE))
                    h.wrapper.optionSelected("Continue",OptionId.CONTINUE_INTO_BATTLE);
                assertEquals(1,h.starts.size());assertTrue(a.starts.isEmpty());
                assertEquals(ABORTED,t.phase());
            }
        }
    }
    @Test void delegatedPendingKeepsOnlyTheOriginalRequest()throws Exception{
        try(var r=new Match(2);var a=new NativeUI(r,r.a,false,null,nex)){
            var aa=new Panel(a);aa.use();
            a.wrapper.optionSelected("Attack",OptionId.ENGAGE);
            assertTrue(a.wrapper.hasDeferredEngage());
            var q=CoopMessages.payload(last(r.a,r.h,CoopMessages.Type.BATTLE_INVITE_REQUEST));
            long n=q.requiredLong("requestSeq"),start=(long)get(a.bridge,"requestedGuestInviteAt");
            String sid=r.a.session.sessionId(),id=r.a.id(),lease=r.a.session.peerSessionId();
            String room=CoopBattleIdentity.createId(sid,id,710),old=CoopBattleIdentity.createId(sid,id,709);
            var p=new LinkedHashMap<>(Map.of("action","PENDING","battle",room,"target",q.requiredString("fleetId"),
                    "requestSeq",Long.toString(n),"lease",lease));
            AtomicLong seq=new AtomicLong(1000);
            Runnable send=()->a.bridge.handle(new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,
                    sid,seq.incrementAndGet(),r.now.get(),new org.json.JSONObject(p).toString()).withSenderId(r.h.id()));
            r.now.set(start+20);
            for(String field:List.of("target","requestSeq","lease")){
                String value=p.put(field,field.equals("requestSeq")?Long.toString(n+1):"wrong");
                send.run();p.put(field,value);
                assertEquals(start,(long)get(a.bridge,"requestedGuestInviteAt"));
            }
            var co=(CoopDelegatedBattleCoordinator)get(a.bridge,"delegated");
            assertFalse(co.needsOriginalScene());send.run();assertTrue(co.needsOriginalScene());
            assertEquals(start+20,(long)get(a.bridge,"requestedGuestInviteAt"));
            r.now.set(start+40);send.run();p.put("battle",old);send.run();
            p.put("action","FAULT");p.put("reason","retired");send.run();
            assertEquals(start+20,(long)get(a.bridge,"requestedGuestInviteAt"));
            assertTrue(co.needsOriginalScene());assertTrue(a.wrapper.hasDeferredEngage());
            p.put("battle",room);p.put("action","CANCEL");send.run();assertFalse(co.needsOriginalScene());
            p.put("action","PENDING");send.run();assertFalse(co.needsOriginalScene());
            assertEquals(start+20,(long)get(a.bridge,"requestedGuestInviteAt"));assertTrue(a.starts.isEmpty());
        }
    }

    @Test void delegatedVotesCannotBeSwappedByAnOldCancellation()throws Exception{
        try(var r=new Match(3);var ui=new NativeUI(r,r.b,false,null,nex)){
            ui.show();
            var co=(CoopDelegatedBattleCoordinator)call(ui.bridge,"delegation",new Class<?>[0]);
            String sid=r.b.session.sessionId(),a=r.a.id(),b=r.b.id();
            String x=CoopBattleIdentity.createId(sid,a,741),y=CoopBattleIdentity.createId(sid,a,742);
            var p=new LinkedHashMap<>(Map.of("action","INVITE","battle",x,"target","npc-x","authority",a,
                    "name","A","enemy","fleet","location","corvus"));
            AtomicLong seq=new AtomicLong(1000);
            Runnable send=()->co.handle(new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,sid,
                    seq.incrementAndGet(),r.now.get(),new org.json.JSONObject(p).toString()).withSenderId(r.h.id()));
            send.run();p.put("battle",y);p.put("target","npc-y");send.run();co.decide(x,true);co.decide(y,true);
            p.put("action","CANCEL");p.put("battle",x);send.run();send.run();assertTrue(co.needsOriginalScene());
            p.put("action","CONFIG");p.put("battle",y);p.put("target","npc-x");p.put("permit","permit");
            p.put("players",CoopCombatEngineReplica.pack(List.of(a,b)));
            p.put("leases",CoopCombatEngineReplica.pack(List.of(a,r.a.session.peerSessionId(),b,r.b.session.peerSessionId())));
            var ex=assertThrows(IllegalArgumentException.class,send::run);
            assertEquals("configuration changed the accepted invitation",ex.getMessage());assertFalse(co.active());
            p.put("action","CANCEL");send.run();assertFalse(co.needsOriginalScene());
            p.put("action","INVITE");send.run();assertFalse(co.needsOriginalScene());
        }
    }
    static CombatEngineAPI hostDeployed(CoopBattleBridge bridge,BattleCreationContext context,long now){
        var m=api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(method,args)->switch(method){
            case "getId"->"native-member";case "getDeploymentPointsCost"->36f;default->null;
        });
        var ship=api(ShipAPI.class,(method,args)->switch(method){
            case "getFleetMember"->m;
            case "getId","getFleetMemberId"->"native-member";
            case "getLocation","getVelocity"->new org.lwjgl.util.vector.Vector2f();
            case "isAlive"->true;
            default->null;
        });
        var ui=api(CombatUIAPI.class,(method,args)->null);
        var engine=api(CombatEngineAPI.class,(method,args)->switch(method){
            case "getContext"->context;case "isInCampaign"->true;case "getCombatUI"->ui;
            case "getShips"->List.of(ship);default->null;});
        Global.setCombatEngine(engine);
        bridge.prepareCombatScene(engine);
        bridge.onCombatFrame(engine,now);
        bridge.onCombatFrame(engine,now);
        return engine;
    }
    @ParameterizedTest @ValueSource(strings={"expire","resume","cutAfterStart","normal","overlayMissing","foreignReceipt",
            "wrongEngine","lateCommit","missedActive","dismissFailure","delayedCut",
            "rebuiltInitial","failBudget","lateAttachment","sameRoundRetry",
            "beforeRosterFrame","beforeDeskFrame","oldRoundMenu","foreignMenu","rosterRetry","changedBattle","unbound"})
    void firstEngagement(String mode)throws Exception {
        try(var r=new Match(2);var a=new NativeUI(r,r.a,false,null,nex);var h=new NativeUI(r,r.h,false,null,nex)){
            var aa=new Panel(a);
            bindIdle(aa);
            set(h.bridge,"pilots",aa);
            h.show();var base=Global.getSector();
            if(clockCase!=null)h.trackRelease();
            var owner=clockCase!=null?h.own:(CampaignFleetAPI)java.lang.reflect.Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),
                    new Class<?>[]{CampaignFleetAPI.class},(obj,m,args)->m.getName().equals("getBattle")?h.battle:m.invoke(h.own,args));
            var sector=(SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                    new Class<?>[]{SectorAPI.class},(obj,m,args)->m.getName().equals("getPlayerFleet")?owner:m.invoke(base,args));
            h.bridge.setBattleEntryFleetSync(fleet->roster(fleet.getId()),(set,at)->false,()->100);
            a.bridge.setBattleEntryFleetSync(f->null,(set,at)->set.equals(coop.fleet.CoopNpcFleetSetSnapshot.create(List.of(roster("npc")))),()->100);
            sample(a,aa.sector,r);sample(h,sector,r);
            a.show();a.wrapper.optionSelected("Attack",OptionId.ENGAGE);assertTrue(a.wrapper.hasDeferredEngage());
            h.acceptSupport(r.a);Global.setSector(sector);
            h.bridge.refreshEncounterContinuation(h.dialog);
            var host=model(h);
            a.show();a.bridge.handle(last(r.h,r.a,CoopMessages.Type.BATTLE_TRANSITION));
            Global.setSector(sector);h.bridge.handle(last(r.a,r.h,CoopMessages.Type.BATTLE_TRANSITION));
            assertEquals(ACCEPTED,host.phase());
            if(mode.equals("beforeRosterFrame")){
                frame(h.bridge,new BattleCreationContext(owner,FleetGoal.ATTACK,h.enemy,FleetGoal.ATTACK),r.now.get());
                assertEquals(ACCEPTED,host.phase());
                assertFalse(h.bridge.isAnyCoopBattleActive());assertTrue(h.starts.isEmpty());
                assertEquals("TRANSITION",h.bridge.saveHold("",""));
                Global.setCombatEngine(null);
            }
            AtomicInteger applies=new AtomicInteger();
            if(mode.equals("rosterRetry"))a.bridge.setBattleEntryFleetSync(f->null,(set,at)->
                    set.equals(coop.fleet.CoopNpcFleetSetSnapshot.create(List.of(roster("npc"))))
                    && applies.incrementAndGet()>1,()->100);
            aa.use();a.bridge.handle(last(r.h,r.a,CoopMessages.Type.BATTLE_ENTRY));
            var originalContext=(com.fs.starfarer.api.impl.campaign.FleetEncounterContext)a.nativeDialog.getContext();
            if(mode.equals("unbound")){
                originalContext.setBattle(null);
                a.attachedPlayer=a.attachedTarget=null;
                call(a.bridge,"driveBattleEntryReady",new Class<?>[]{SectorAPI.class,long.class},Global.getSector(),r.now.get());
                assertFalse(((CoopBattleEntryPreparation)get(a.bridge,"battleEntryPreparation")).locallyReady());
                a.attachedPlayer=a.attachedTarget=a.battle;
                originalContext.setBattle(a.battle);
            }
            if(mode.equals("rosterRetry")){
                assertEquals(1,applies.get());
                assertFalse(((CoopBattleEntryPreparation)get(a.bridge,"battleEntryPreparation")).receivedRoster());
                r.now.addAndGet(300);
            }
            if(mode.equals("lateAttachment")){
                a.attachedTarget=null;
                call(a.bridge,"driveBattleEntryReady",new Class<?>[]{SectorAPI.class,long.class},Global.getSector(),r.now.get());
                var pending=(CoopBattleEntryPreparation)get(a.bridge,"battleEntryPreparation");
                assertFalse(pending.locallyReady());
                assertTrue(a.wrapper.hasDeferredEngage());
                assertTrue(a.starts.isEmpty());
                a.attachedTarget=a.battle;
            }
            call(a.bridge,"driveBattleEntryReady",new Class<?>[]{SectorAPI.class,long.class},Global.getSector(),r.now.get());
            if(mode.equals("changedBattle")){
                assertTrue(((CoopBattleEntryPreparation)get(a.bridge,"battleEntryPreparation")).locallyReady());
                originalContext.setBattle(h.battle);
                call(a.bridge,"driveBattleEntryReady",new Class<?>[]{SectorAPI.class,long.class},Global.getSector(),r.now.get());
                assertEquals(ABORTED,model(a).phase());
                assertEquals(0,a.leaves);assertEquals(0,a.dismissals);assertTrue(a.starts.isEmpty());
                return;
            }
            Global.setSector(sector);h.bridge.handle(last(r.a,r.h,CoopMessages.Type.BATTLE_ENTRY));
            assertEquals(ACCEPTED,host.phase());
            var menu=CoopStationAcceptedEntry290Test.continuationOffer(r,r.a);
            aa.use();a.bridge.handle(menu);a.wrapper.advance(.01f);
            String button="coop.initialEngage:"+CoopMessages.payload(menu).requiredString("token");
            if(mode.equals("rosterRetry"))assertEquals(2,applies.get());
            if(mode.equals("foreignMenu") || mode.equals("oldRoundMenu")){
                var received=CoopMessages.payload(menu);
                String other=UUID.randomUUID().toString();
                String field=mode.equals("foreignMenu")?"target":"round";
                String original=received.requiredString(field);
                String body=menu.payloadJson().replace(received.requiredString("token"),other)
                        .replace(original,"alien");
                var wrong=new CoopMessages.Message(menu.type(),menu.sessionId(),menu.seq()+1,
                        menu.sentAtMillis(),body,menu.senderId());
                assertEquals("alien",CoopMessages.payload(wrong).requiredString(field));
                a.bridge.handle(wrong);a.wrapper.advance(.01f);
                assertTrue(a.dialog.getOptionPanel().hasOption(button));
                assertFalse(a.dialog.getOptionPanel().hasOption("coop.initialEngage:"+other));
            }
            if(mode.equals("rebuiltInitial")){
                var panel=a.dialog.getOptionPanel();
                assertTrue(panel.hasOption(button));
                panel.clearOptions();panel.addOption("Attack",OptionId.ENGAGE);
                a.bridge.handle(menu);a.wrapper.advance(.01f);
                assertTrue(panel.hasOption(button));
                assertTrue(a.wrapper.hasDeferredEngage());
                assertTrue(a.starts.isEmpty());
            }
            aa.failBudget=mode.equals("failBudget");
            a.wrapper.optionSelected("Continue encounter",button);
            var selection=last(r.a,r.h,CoopMessages.Type.ENCOUNTER_CONTINUATION);
            Global.setSector(sector);h.bridge.handle(selection);
            if(aa.failBudget){
                for(int i=0;i<2;i++){
                    if(i==1)h.bridge.handle(selection);
                    assertEquals(ABORTED,host.phase());
                    assertTrue(h.starts.isEmpty());assertTrue(packets(r.h,r.a,"PREPARE").isEmpty());
                    var ack=CoopMessages.payload(last(r.h,r.a,CoopMessages.Type.ENCOUNTER_CONTINUATION));
                    assertEquals("CANCEL",ack.requiredString("action"));
                    assertEquals(CoopMessages.payload(menu).requiredString("token"),ack.requiredString("token"));
                    assertEquals("",ack.optionalString("choices",""));
                }
                return;
            }
            if(mode.equals("sameRoundRetry")){
                int sent=packets(r.h,r.a,"PREPARE").size();
                h.bridge.handle(selection);
                assertEquals(sent,packets(r.h,r.a,"PREPARE").size());
                assertTrue(h.starts.isEmpty());
                var ack=CoopMessages.payload(last(r.h,r.a,CoopMessages.Type.ENCOUNTER_CONTINUATION));
                assertEquals("DISPATCHED",ack.requiredString("choices"));
            }
            assertEquals(STARTING,host.phase());
            h.wrapper.advance(.01f);assertTrue(h.starts.isEmpty());
            if(mode.equals("beforeDeskFrame")){
                frame(h.bridge,new BattleCreationContext(owner,FleetGoal.ATTACK,h.enemy,FleetGoal.ATTACK),r.now.get());
                assertFalse(h.bridge.isAnyCoopBattleActive());
                assertFalse(control(h.bridge).dispatched);assertTrue(h.starts.isEmpty());
                assertEquals(STARTING,host.phase());
                Global.setCombatEngine(null);
            }
            if(mode.equals("overlayMissing")){
                aa.use();aa.screen.surface.fail=true;
                a.bridge.handle(msg(r.h,r.a,"PREPARE"));ListenerUtil.processCampaignInputPreCore(List.of());
                aa.screen.draw();tick(a.bridge,2);
                assertTrue(packets(r.a,r.h,"DESK_READY").isEmpty());
                Global.setSector(sector);h.wrapper.advance(.01f);assertTrue(h.starts.isEmpty());return;
            }
            aa.render(r);Global.setSector(sector);
            var ready=msg(r.a,r.h,"DESK_READY");
            if(mode.equals("foreignReceipt")){
                var body=CoopRemoteControlRound.body(ready);
                body.put("proof","wrong-lease");
                h.bridge.handle(CoopMessages.remoteControl(ready.sessionId(),ready.seq(),r.now.get(),
                        coop.compat.CoopNexCommandLedger.json(body)).withSenderId(r.a.id()));
                h.wrapper.advance(.01f);assertTrue(h.starts.isEmpty());return;
            }
            h.bridge.handle(ready);h.bridge.handle(ready);
            h.wrapper.advance(.01f);h.wrapper.advance(.01f);
            assertEquals(1,h.starts.size());
            assertTrue(control(h.bridge).dispatched);
            assertTrue(packets(r.h,r.a,"ACTIVE").isEmpty());
            boolean lastLost=Set.of("cutAfterStart","delayedCut").contains(mode);
            if(mode.equals("wrongEngine")){
                var other=api(CampaignFleetAPI.class,(method,args)->method.equals("getId")?"other":null);
                var foreign=new BattleCreationContext(owner,FleetGoal.ATTACK,other,FleetGoal.ATTACK);
                frame(h.bridge,foreign,r.now.get());
                assertEquals(STARTING,host.phase());
                assertTrue(packets(r.h,r.a,"ACTIVE").isEmpty());
            }
            if(mode.equals("lateCommit")){
                r.now.set(61002);aa.use();
                call(a.bridge,"driveSharedTransitionInCombat",new Class<?>[]{long.class},r.now.get());
                assertEquals(STARTING,model(a).phase());Global.setSector(sector);
            }
            if(lastLost){
                aa.cut(r);Global.setSector(sector);
                r.h.net.connected.remove(r.a.id());r.h.net.online=false;
                h.bridge.observeDelegatedDrop(host.sessionId(),r.a.id(),r.a.session.peerSessionId(),60001);
            }
            if(mode.equals("delayedCut"))r.now.set(61002);
            var he=hostDeployed(h.bridge,h.starts.get(0),r.now.get());
            assertEquals(ACTIVE,host.phase());assertTrue(control(h.bridge).entered);
            assertTrue(a.starts.isEmpty());assertFalse(host.acceptedActions().containsKey(SCENE_READY));
            if(lastLost){
                r.now.set(62002);h.bridge.onCombatFrame(he,r.now.get());
                assertFalse(host.isParticipant(r.a.id()));
                assertFalse(host.committedRound().rewardPlayers().contains(r.a.id()));
                assertTrue(packets(r.h,r.a,"ACTIVE").isEmpty());
                assertEquals(ACTIVE,host.phase());
            }else{
                var runtime=(CoopSharedDeploymentRuntime)get(h.bridge,"deploymentRuntime");
                assertNotNull(runtime);
                assertEquals(564f,runtime.pool.remaining());
                assertEquals(Set.of(new CoopBattleEntityId(r.h.id(),"native-member").wireKey()),runtime.pool.snapshot().keySet());
                if(!mode.equals("missedActive")){
                    aa.active(r);Global.setSector(sector);Global.setCombatEngine(he);
                    h.bridge.handle(msg(r.a,r.h,"ACTIVE_ACK"));
                }
                if(mode.equals("expire")||mode.equals("resume"))disconnect(r,aa,h.bridge,he,mode.equals("resume"),sector);
                else{
                    aa.use();
                    a.bridge.handle(last(r.h,r.a,CoopMessages.Type.BATTLE_BEGIN));
                    Global.setSector(sector);
                    // Authority outcome supplied at the endLocalBattle boundary. No fabricated RC8 return.
                    call(h.bridge,"endLocalBattle",new Class<?>[]{String.class},"WIN");
                    assertEquals(CoopBattleTransition.Phase.RETURNING,host.phase());
                    var terminal=events(r.h,r.a,BattleTransitionAction.RETURN_BEGIN).get(0);
                    aa.use();a.faultBeforeLeave=mode.equals("dismissFailure");
                    if(a.faultBeforeLeave){
                        // NativeUI bypasses wrapper.init, including the pre-join ownership sample.
                        CoopAcceptedNativeEntry292Test.nativeField(a.wrapper,"initTarget",a.enemy);
                        CoopAcceptedNativeEntry292Test.nativeField(a.wrapper,"initBattle",a.battle);
                        CoopAcceptedNativeEntry292Test.nativeField(a.wrapper,"joinedExisting",false);
                    }
                    a.bridge.handle(terminal);
                    if(a.faultBeforeLeave){
                        assertTrue(events(r.a,r.h,BattleTransitionAction.RETURN_READY).isEmpty());
                        assertSame(a.dialog,a.activeDialog);
                        a.faultBeforeLeave=false;tick(a.bridge,r.now.incrementAndGet());
                    }
                    assertTrue(aa.screen.entries.stream().noneMatch(CoopRemoteControlView.class::isInstance),()->aa.screen.entries.toString()); System.out.println("after return listeners "+aa.screen.entries);assertNull(a.activeDialog);
                    assertNull(a.own.getBattle());assertEquals(1,a.dismissals);
                    a.bridge.handle(terminal);a.bridge.handle(msg(r.h,r.a,"ACTIVE"));
                    assertEquals(1,a.dismissals);assertTrue(aa.screen.entries.stream().noneMatch(CoopRemoteControlView.class::isInstance));
                    assertEquals(CoopBattleTransition.Phase.RETURN_READY,model(a).phase());
                    assertTrue(a.bridge.needsOriginalSceneForSave());
                    var response=events(r.a,r.h,BattleTransitionAction.RETURN_READY).get(0);
                    Global.setSector(sector);
                    h.bridge.handle(response);h.bridge.handle(response);
                    assertEquals(CoopBattleTransition.Phase.CLOSED,host.phase());
                    aa.use();
                    var finish=events(r.h,r.a,BattleTransitionAction.RETURN_COMMIT).get(0);
                    var end=last(r.h,r.a,CoopMessages.Type.BATTLE_END);
                    a.bridge.handle(end);a.bridge.handle(finish);
                    a.bridge.handle(finish);a.bridge.handle(ready);a.bridge.handle(msg(r.h,r.a,"PREPARE"));
                    assertEquals(CoopBattleTransition.Phase.CLOSED,model(a).phase());
                    assertFalse(a.bridge.isAnyCoopBattleActive());
                    // An unacknowledged selection must still block saving after return.
                    assertEquals("MENU",a.bridge.saveHold("",""));
                    if(mode.equals("normal")){
                        var choice=last(r.a,r.h,CoopMessages.Type.ENCOUNTER_CONTINUATION);
                        Global.setSector(sector);h.bridge.handle(choice);
                        assertEquals(1,h.starts.size());aa.use();
                    }
                    var confirmed=last(r.h,r.a,CoopMessages.Type.ENCOUNTER_CONTINUATION);
                    a.bridge.handle(confirmed);a.bridge.handle(confirmed);
                    assertEquals("",a.bridge.saveHold("",""));
                    assertTrue(aa.screen.entries.stream().noneMatch(CoopRemoteControlView.class::isInstance));
                    Global.setSector(sector);
                    assertEquals("",h.bridge.saveHold("",""));
                }
            }
            assertEquals(1,h.starts.size());assertEquals(0,a.starts.size());
            System.out.println("F31 "+mode+" "+h.nativeDialog.getClass().getName()+" H received original context=1; A native=0 H phase="+host.phase());
        }
    }

    @ParameterizedTest @ValueSource(ints={2,3})
    void neutralNativeHostDefersBeforeFirstFrame(int players)throws Exception {
        try(var r=new Match(players);var h=new NativeUI(r,r.h,false,null,nex);var a=new NativeUI(r,r.a,false,null,nex);
            var b=players==3 ? new NativeUI(r,r.b,false,null,nex) : null){
            var aa=new Panel(a);
            set(h.bridge,"pilots",aa);
            var bb=b==null ? null : new Panel(b);
            h.bridge.setBattleEntryFleetSync(f->roster(f.getId()),(set,time)->false,()->100);
            h.hostile=false;h.trackRelease();h.show();
            h.plugin.set(h.nativeDialog);
            h.bridge.ensureGuestEncounterWrapped(Global.getSector());
            var gate=assertInstanceOf(coop.compat.CoopFleetInteractionDialogWrapper.class,h.plugin.get());
            assertTrue(h.starts.isEmpty());
            gate.optionSelected("Attack",OptionId.ENGAGE);
            assertTrue(gate.hasDeferredEngage());
            assertEquals(CoopBattleTransition.Phase.OFFERED,model(h).phase());
            assertEquals(players-1,model(h).participantPlayerIds().size());
            var sector=Global.getSector();
            var round=model(h);
            for (Panel pilot:players==3 ? List.of(bb,aa) : List.of(aa)) {
                var guest=pilot.guest;
                guest.bridge.setBattleEntryFleetSync(f->null,(set,time)->set.equals(coop.fleet.CoopNpcFleetSetSnapshot.create(List.of(roster("npc")))),()->100);
                pilot.use();
                guest.bridge.handle(last(r.h,guest.local,CoopMessages.Type.BATTLE_TRANSITION));
                assertTrue(guest.bridge.acceptBattleInvitation(round.transitionId()));
                Global.setSector(sector);
                h.bridge.handle(last(guest.local,r.h,CoopMessages.Type.BATTLE_TRANSITION));
                pilot.use();
                guest.bridge.handle(last(r.h,guest.local,CoopMessages.Type.BATTLE_ENTRY));
                guest.wrapper.optionSelected("Attack",OptionId.ENGAGE);
                assertTrue(guest.wrapper.hasDeferredEngage());
                call(guest.bridge,"driveBattleEntryReady",new Class<?>[]{SectorAPI.class,long.class},Global.getSector(),r.now.get());
                Global.setSector(sector);
                var receipt=last(guest.local,r.h,CoopMessages.Type.BATTLE_ENTRY);
                h.bridge.handle(receipt);h.bridge.handle(receipt);
                if (pilot==bb) {
                    assertEquals(CoopBattleTransition.Phase.OFFERED,round.phase());
                    gate.advance(.01f);assertTrue(h.starts.isEmpty());
                    r.now.addAndGet(4000);
                }
            }
            assertEquals(STARTING,round.phase());
            gate.advance(.01f);
            assertTrue(h.starts.isEmpty());
            aa.render(r);Global.setSector(sector);
            var first=msg(r.a,r.h,"DESK_READY");
            h.bridge.handle(first);h.bridge.handle(first);
            if(bb!=null){
                gate.advance(.01f);assertTrue(h.starts.isEmpty());
                bb.render(r);Global.setSector(sector);h.bridge.handle(msg(r.b,r.h,"DESK_READY"));
            }
            gate.advance(.01f);
            gate.advance(.01f);
            assertTrue(h.options.containsKey(OptionId.CONTINUE_INTO_BATTLE),h.options.keySet().toString());
            gate.optionSelected("Continue",OptionId.CONTINUE_INTO_BATTLE);
            assertEquals(1,h.starts.size());
            gate.advance(.01f);assertEquals(1,h.starts.size());
            assertTrue(a.starts.isEmpty());if(b!=null)assertTrue(b.starts.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(strings={"veto","timeout","ongoing","replacement"})
    void cancelledInvitationNeverClicksForHost(String mode)throws Exception {
        try(var r=new Match(2);var h=new NativeUI(r,r.h,false,null,nex);var a=new NativeUI(r,r.a,false,null,nex)){
            var aa=new Panel(a);
            set(h.bridge,"pilots",aa);
            h.bridge.setBattleEntryFleetSync(f->roster(f.getId()),(set,time)->false,()->100);
            h.trackRelease();h.show();var sector=Global.getSector();
            boolean ongoing=mode.equals("ongoing"),replacement=mode.equals("replacement");
            CoopAcceptedNativeEntry292Test.nativeField(h.nativeDialog,"ongoingBattle",ongoing);
            h.wrapper.optionSelected("Attack",OptionId.ENGAGE);
            var round=model(h);
            assertEquals(CoopBattleTransition.Phase.OFFERED,round.phase());
            aa.use();a.bridge.handle(last(r.h,r.a,CoopMessages.Type.BATTLE_TRANSITION));
            boolean veto=mode.equals("veto");
            if(veto) assertTrue(a.bridge.declineBattleInvitation(round.transitionId()));
            else assertTrue(a.bridge.acceptBattleInvitation(round.transitionId()));
            Global.setSector(sector);
            var reply=last(r.a,r.h,CoopMessages.Type.BATTLE_TRANSITION);
            h.bridge.handle(reply);
            if(!veto){
                assertEquals(ACCEPTED,round.phase());
                if(replacement){
                    ((com.fs.starfarer.api.impl.campaign.FleetEncounterContext)h.nativeDialog.getContext()).setBattle(a.battle);
                    h.attachedPlayer=h.attachedTarget=a.battle;
                }
                r.now.addAndGet(CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS);
                assertEquals(true,call(h.bridge,"expireBattleEntryPreparation",new Class<?>[]{long.class},r.now.get()));
            }
            h.bridge.handle(reply);
            assertEquals(ABORTED,round.phase());
            h.wrapper.advance(.02f);h.wrapper.advance(.02f);
            assertTrue(h.starts.isEmpty());
            assertFalse(h.options.containsKey(OptionId.CONTINUE_INTO_BATTLE));
            if(replacement){
                assertSame(h.dialog,h.activeDialog);assertSame(a.battle,h.own.getBattle());
                assertEquals(0,h.dismissals);assertEquals(0,h.leaves);assertEquals(0,a.leaves);
                assertFalse(h.bridge.saveHold("","").isEmpty());
                return;
            }
            assertFalse(h.wrapper.hasDeferredEngage());
            assertFalse(h.bridge.isAnyCoopBattleActive());
            assertEquals("",h.bridge.saveHold("",""));
            if(veto){
                assertSame(h.dialog,h.activeDialog);
                assertTrue(h.options.containsKey(OptionId.ENGAGE));
                h.wrapper.optionSelected("Attack solo",OptionId.ENGAGE);
                assertTrue(h.options.containsKey(OptionId.CONTINUE_INTO_BATTLE));
                assertTrue(h.starts.isEmpty());
                h.wrapper.optionSelected("Continue",OptionId.CONTINUE_INTO_BATTLE);
                h.wrapper.optionSelected("Continue",OptionId.CONTINUE_INTO_BATTLE);
                assertEquals(1,h.starts.size());
            }else{
                assertEquals(ongoing?0:1,h.finishes);assertEquals(1,h.leaves);
                if(ongoing)assertSame(h.battle,h.enemy.getBattle());
                assertNull(h.activeDialog);assertNull(h.own.getBattle());assertEquals(1,h.dismissals);
            }
        }
    }

    @ParameterizedTest @ValueSource(strings={"refit","menu","unknown","fault","stateFault","startRefit","startMenu",
            "hostMenu","hostExpiry","hostRefit","hostFinal","expiry","foreign","changed","abort","resend","deskMenu"})
    void encounterSurface(String fault)throws Exception{
        installIdle();
        try(var r=new Match(2);var a=new NativeUI(r,r.a,false,null,nex);
                var h=new NativeUI(r,r.h,false,null,nex).trackRelease()){
            var panel=new Panel(a);bindIdle(panel);
            hostOffer(r,h,panel);
            var prepare=guestJoin(r,h,panel);
            panel.use();a.bridge.handle(prepare);a.bridge.dispatchAcceptedGuestEntry(a.dialog);
            var entry=(CoopBattleEntryPreparation)get(a.bridge,"battleEntryPreparation");
            var signature=new Class[]{SectorAPI.class,long.class};
            var settings=Global.getSettings();
            if(Set.of("refit","menu","unknown","fault","stateFault","expiry").contains(fault)){
                if(fault.equals("menu"))a.coveredByMenu=true;
                else if(fault.equals("fault"))a.tabFault=true;
                else if(fault.equals("unknown") || fault.equals("stateFault")){
                    Global.setCombatEngine(null);
                    Global.setSettings((SettingsAPI)java.lang.reflect.Proxy.newProxyInstance(
                            SettingsAPI.class.getClassLoader(),new Class[]{SettingsAPI.class},(o,m,x)->{
                        if(m.getName().equals("getCurrentState")){
                            if(fault.equals("stateFault"))throw new IllegalStateException("state");
                            return null;
                        }
                        return m.invoke(settings,x);
                    }));
                }else a.visibleTab=CoreUITabId.REFIT;
                call(a.bridge,"driveBattleEntryReady",signature,panel.sector,r.now.get());
                assertFalse(entry.locallyReady());
                assertTrue(a.starts.isEmpty());assertEquals(ACCEPTED,model(a).phase());
                if(fault.equals("expiry"))r.now.addAndGet(CoopBattleTransition.DEFAULT_JOIN_TIMEOUT_MILLIS);
                a.tabFault=a.coveredByMenu=false;a.visibleTab=null;Global.setSettings(settings);panel.use();
            }
            call(a.bridge,"driveBattleEntryReady",signature,panel.sector,r.now.get());
            if(fault.equals("expiry")){
                assertFalse(entry.locallyReady());assertTrue(a.starts.isEmpty());return;
            }
            assertTrue(entry.locallyReady());
            var ready=last(r.a,r.h,CoopMessages.Type.BATTLE_ENTRY);
            if(fault.equals("resend")){
                var count=r.a.net.wire.size();
                a.visibleTab=CoreUITabId.REFIT;
                assertFalse(entry.sendReady(a.dialog,"npc",r.now.get()));
                assertEquals(count,r.a.net.wire.size());a.visibleTab=null;
                assertTrue(entry.sendReady(a.dialog,"npc",r.now.get()));
            }
            Global.setSector(hostSector);
            if(fault.equals("hostMenu") || fault.equals("hostExpiry"))h.coveredByMenu=true;
            h.bridge.handle(ready);h.bridge.handle(ready);
            if(fault.equals("hostExpiry")){
                h.coveredByMenu=false;
                r.now.addAndGet(CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS);
                call(h.bridge,"resumeCompetingOffer",new Class[]{long.class},r.now.get());
                call(h.bridge,"expirePendingPreEngageIfNeeded",new Class[]{long.class},r.now.get());
                assertEquals(ABORTED,model(h).phase());
                assertTrue(packets(r.h,r.a,"PREPARE").isEmpty());assertTrue(h.starts.isEmpty());return;
            }
            if(fault.equals("hostMenu")){
                assertEquals(ACCEPTED,model(h).phase());assertTrue(packets(r.h,r.a,"PREPARE").isEmpty());
                h.coveredByMenu=false;
                call(h.bridge,"resumeCompetingOffer",new Class[]{long.class},r.now.incrementAndGet());
            }
            var start=msg(r.h,r.a,"PREPARE");
            panel.use();
            if(fault.startsWith("start") || fault.equals("foreign") || fault.equals("changed") || fault.equals("abort")){
                a.visibleTab=fault.equals("startRefit")?CoreUITabId.REFIT:null;
                a.coveredByMenu=a.visibleTab==null;
                call(a.bridge,"driveBattleEntryReady",signature,panel.sector,r.now.get());
                a.bridge.handle(start);a.bridge.handle(start);
                assertEquals(ACCEPTED,model(a).phase());assertTrue(panel.screen.entries.isEmpty());
                assertTrue(packets(r.a,r.h,"DESK_READY").isEmpty());
                if(fault.equals("abort")){
                    call(a.bridge,"abortSharedTransition",new Class[]{String.class},"test cancel");
                    assertEquals(ABORTED,model(a).phase());assertEquals(0,a.leaves);
                }
                a.visibleTab=null;a.coveredByMenu=false;
                if(fault.equals("foreign"))Global.setSector(hostSector);
                if(fault.equals("changed"))a.attachedTarget=h.battle;
                if(Set.of("foreign","changed","abort").contains(fault)){
                    tick(a.bridge,r.now.incrementAndGet());a.bridge.handle(start);
                    assertTrue(panel.screen.entries.isEmpty());assertTrue(a.starts.isEmpty());
                    if(fault.equals("abort")){assertEquals(1,a.leaves);assertEquals("",a.bridge.saveHold("",""));}
                    return;
                }
            }
            if(fault.equals("deskMenu")){
                a.bridge.handle(start);a.coveredByMenu=true;
                ListenerUtil.processCampaignInputPreCore(List.of());panel.screen.draw();
                tick(a.bridge,r.now.incrementAndGet());assertTrue(packets(r.a,r.h,"DESK_READY").isEmpty());
                a.coveredByMenu=false;tick(a.bridge,r.now.addAndGet(800));
            }else panel.render(r);
            a.bridge.handle(start);assertEquals(1,panel.screen.entries.size());
            Global.setSector(hostSector);
            h.visibleTab=fault.equals("hostRefit")?CoreUITabId.REFIT:null;
            h.bridge.handle(msg(r.a,r.h,"DESK_READY"));h.wrapper.advance(.01f);
            if(fault.equals("hostRefit")){
                assertTrue(h.wrapper.hasDeferredEngage());assertTrue(h.starts.isEmpty());
                h.visibleTab=null;h.wrapper.advance(.01f);
            }
            if(fault.equals("hostFinal")){
                h.coveredByMenu=true;
                assertFalse(h.bridge.prepareNativeStation(h.dialog));
                assertFalse(control(h.bridge).dispatched);h.coveredByMenu=false;
            }
            assertTrue(h.starts.isEmpty());h.wrapper.optionSelected("Continue",OptionId.CONTINUE_INTO_BATTLE);
            assertEquals(1,h.starts.size());assertTrue(a.starts.isEmpty());
        }
    }
}
