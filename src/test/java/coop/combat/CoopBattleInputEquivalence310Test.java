package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import coop.net.*;
import coop.session.CoopSessionState;
import coop.testing.TestSessions;
import coop.time.CoopSharedPauseCoordinator;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.json.*;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.get;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.set;
import static org.junit.jupiter.api.Assertions.*;

/** Finite API observations replay unchanged against both actual production JARs. */
class CoopBattleInputEquivalence310Test {
    private SettingsAPI oldSettings;private SectorAPI oldSector;private CombatEngineAPI oldEngine;
    @BeforeEach void setup(){oldSettings=Global.getSettings();oldSector=Global.getSector();oldEngine=Global.getCombatEngine();Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getCurrentState")?GameState.CAMPAIGN:null));Global.setCombatEngine(null);Global.setSector(null);}
    @AfterEach void restore(){Global.setSettings(oldSettings);Global.setSector(oldSector);Global.setCombatEngine(oldEngine);}
    private static void emit(String id,Object value){System.out.println("COOP_EQUIVALENCE battle-input/"+id+" "+Base64.getEncoder().encodeToString(String.valueOf(value).getBytes(StandardCharsets.UTF_8)));}
    private static Object call(Object target,String name,Class<?>[] types,Object...args)throws Exception{
        var method=target.getClass().getDeclaredMethod(name,types);method.setAccessible(true);
        try{return method.invoke(target,args);}catch(InvocationTargetException failure){throw new AssertionError(failure.getCause());}
    }
    private static String canonical(Object value)throws Exception{
        if(value instanceof JSONObject object){var keys=new ArrayList<String>();object.keys().forEachRemaining(k->keys.add(String.valueOf(k)));Collections.sort(keys);var values=new ArrayList<String>();for(String key:keys)values.add(JSONObject.quote(key)+":"+canonical(object.get(key)));return "{"+String.join(",",values)+"}";}
        if(value instanceof JSONArray array){var values=new ArrayList<String>();for(int i=0;i<array.length();i++)values.add(canonical(array.get(i)));return "["+String.join(",",values)+"]";}
        if(value==null||value==JSONObject.NULL)return "null";return value instanceof String?JSONObject.quote((String)value):String.valueOf(value);
    }
    private static String wire(CoopMessages.Message m){try{return m.type()+"|"+m.sessionId()+"|"+m.senderId()+"|"+m.seq()+"|"+m.sentAtMillis()+"|"+canonical(new JSONObject(m.payloadJson()));}catch(Exception e){throw new AssertionError(e);}}
    private static final class Net extends coop.testing.RecordingNetService{
        final List<String> trace;Net(CoopConnectionRole role,List<String> trace){super(role,3);this.trace=trace;}
        @Override public boolean isConnected(){trace.add("connected:"+connected);return connected;}
        @Override public void send(CoopMessages.Message m){trace.add("send:"+wire(m));super.send(m);}
        @Override public void sendDatagram(String p){trace.add("udp:"+p);super.sendDatagram(p);}
        @Override public void flushOutbound(){trace.add("flush");super.flushOutbound();}
    }
    private static final class InputRig implements AutoCloseable {
        final List<String> trace=new ArrayList<>();final Net net=new Net(CoopConnectionRole.GUEST,trace);
        final CoopSessionState session=TestSessions.activeGuestSession();final CoopBattleBridge bridge;
        final CoopBattleTransition transition;final List<FleetMemberAPI> members=new ArrayList<>();final List<ShipAPI> ships=new ArrayList<>();
        final ShipAPI ship;final CombatEngineAPI engine;final SectorAPI sector;
        boolean paused,dialog,command,deployment,alive=true,shuttle,phased,shieldOn=true,holdFire,throwPlayer,throwMember;
        ShipAPI initialOnly; boolean blankMember,secondNull;int playerReads;String memberId="m1";long now=1000;
        InputRig(boolean known)throws Exception{
            session.guestAcceptHandshake(session.sessionId(),"lease-input310");
            bridge=new CoopBattleBridge(net,session,()->now,new CoopSharedPauseCoordinator());
            transition=CoopCombatPause280Test.activate(bridge,session,session.remotePlayerId(),Set.of(session.localPlayerId()),"battle-input310");
            set(bridge,"nextInputDiagnosticAt",Long.MAX_VALUE);set(bridge,"inputBlockReason","command-ui");
            var shield=api(ShieldAPI.class,(m,a)->{trace.add("shield:"+m);return m.equals("isOn")?shieldOn:null;});
            var system=api(ShipSystemAPI.class,(m,a)->{trace.add("system:"+m);return m.equals("getId")?"mote_control":null;});
            ship=api(ShipAPI.class,(m,a)->{trace.add("ship:"+m);return switch(m){case "getFleetMemberId"->{if(throwMember)throw new IllegalStateException("member");yield blankMember?"":memberId;}case "isAlive"->alive;case "isShuttlePod"->shuttle;case "isPhased"->phased;case "getShield"->shield;case "isHoldFire"->holdFire;case "getSystem"->system;case "getWeaponGroupsCopy"->List.of();case "getMouseTarget"->new Vector2f(11,12);default->null;};});
            var member=api(FleetMemberAPI.class,(m,a)->{trace.add("member:"+m);return m.equals("getId")?"m1":null;});members.add(member);
            var data=api(FleetDataAPI.class,(m,a)->{trace.add("data:"+m);return switch(m){case "getMembersListCopy"->members;case "getSnapshot"->new ArrayList<FleetMemberAPI>();default->null;};});
            var own=api(CampaignFleetAPI.class,(m,a)->{trace.add("fleet:"+m);return m.equals("getFleetData")?data:null;});
            sector=api(SectorAPI.class,(m,a)->{trace.add("sector:"+m);return m.equals("getPlayerFleet")?own:null;});Global.setSector(sector);
            var manager=api(CombatFleetManagerAPI.class,(m,a)->{trace.add("manager:"+m);return m.equals("getDeployedCopy")?members:null;});
            var ui=api(CombatUIAPI.class,(m,a)->{trace.add("ui:"+m);return switch(m){case "isShowingCommandUI"->command;case "isShowingDeploymentDialog"->deployment;default->null;};});
            engine=api(CombatEngineAPI.class,(m,a)->{trace.add("engine:"+m);return switch(m){case "getPlayerShip"->{if(throwPlayer)throw new IllegalStateException("player");if(initialOnly!=null && ++playerReads==1)yield initialOnly;yield secondNull&&++playerReads>1?null:ship;}case "getFleetManager"->manager;case "isPaused"->paused;case "setPaused"->{paused=(boolean)a[0];yield null;}case "getCombatUI"->ui;case "isUIShowingDialog"->dialog;case "isInCampaign"->true;case "getShips"->ships;default->null;};});
            if(known)CoopCombatPause280Test.resumed(bridge);trace.clear();
        }
        void send()throws Exception{call(bridge,"sendLocalCombatInput",new Class<?>[]{CombatEngineAPI.class,long.class,String.class},engine,now,transition.battleId());}
        CoopCombatPilotInputCollector collector()throws Exception{return (CoopCombatPilotInputCollector)get(bridge,"combatInputCollector");}
        String snapshot()throws Exception{return "trace="+trace+"\nstate="+get(bridge,"guestPilotMemberId")+"|"+get(bridge,"guestShieldIntent")+"|"+get(bridge,"combatInputSequence")+"|"+get(bridge,"guestDeploymentCursor")+"|"+collector().state()+"|"+collector().autopilot()+"|"+collector().autofireMask()+"\npackets="+net.datagrams;}
        public void close(){bridge.close();}
    }
    private static InputEventAPI event(String id,List<String> trace,Set<String> down,Set<String> up,boolean repeated,boolean consumed){
        var used=new AtomicBoolean(consumed);
        return api(InputEventAPI.class,(m,a)->{trace.add(id+":"+m+(a.length==0?"":"("+a[0]+")"));return switch(m){case "isConsumed"->used.get();case "isRepeat"->repeated;case "consume"->{used.set(true);yield null;}case "isControlDownEvent"->down.contains(a[0]);case "isControlUpEvent"->up.contains(a[0]);default->null;};});
    }
    @org.junit.jupiter.api.Test void pilotReplacementDuringCaptureCannotSendRetiredBodyControls() throws Exception {
        try(var rig=new InputRig(true)){
            rig.initialOnly=api(ShipAPI.class,(m,a)->m.equals("getFleetMemberId")?"old":null);
            rig.collector().capture(List.of(event("left",rig.trace,Set.of("SHIP_TURN_LEFT"),Set.of(),false,false)));
            rig.send();assertTrue(rig.net.datagrams.isEmpty(),"lost body cannot drive the new hull");
            rig.initialOnly=null;rig.now+=150;
            rig.collector().capture(List.of(event("right",rig.trace,Set.of("SHIP_TURN_RIGHT"),Set.of(),false,false)));
            rig.send();var wire=CoopMessages.parseDatagram(rig.net.datagrams.get(0));
            var cmd=CoopCombatInputCommand.decodeBody(wire.sections().get(0).body());
            assertEquals(1f,cmd.turn());assertEquals("m1",CoopBattleEntityId.fromWireKey(cmd.controlledEntityId()).localEntityId());
        }
    }
    @TestFactory List<DynamicTest> actualPilotAndDeploymentPacketsKeepEveryNativeReadAndSend(){
        var cases=new ArrayList<DynamicTest>();
        for(String scenario:List.of("manual","shield-toggle","transients","autopilot","hold-fire","spectator","no-members","prior-pilot-spectator","unknown-pause","holding","cadence","blank-id","player-read-failure","selection-player-null","negative-time","reliable-overflow"))cases.add(DynamicTest.dynamicTest(scenario,()->{
            String result;try(var rig=new InputRig(!scenario.equals("unknown-pause"))){
                var collector=rig.collector();
                var controls=new LinkedHashSet<>(List.of("SHIP_ACCELERATE","SHIP_FIRE","SHIP_SELECT_GROUP_3","SHIP_STRAFE_KEY","SHIP_TURN_LEFT"));
                if(scenario.equals("shield-toggle"))controls.add("SHIP_SHIELDS");
                if(scenario.equals("transients")||scenario.equals("reliable-overflow"))controls.addAll(List.of("SHIP_USE_SYSTEM","SHIP_VENT_FLUX"));
                if(scenario.equals("autopilot"))controls.add("C2_TOGGLE_AUTOPILOT");
                collector.capture(List.of(event("input",rig.trace,controls,Set.of(),false,false)));
                rig.holdFire=scenario.equals("hold-fire");rig.shuttle=scenario.contains("spectator");
                if(scenario.equals("no-members"))rig.members.clear();
                if(scenario.equals("prior-pilot-spectator")){set(rig.bridge,"guestPilotMemberId","old");set(rig.bridge,"guestShieldIntent",1);}
                if(scenario.equals("holding"))((CoopCombatSyncClient)get(rig.bridge,"syncClient")).overloaded("fixture");
                if(scenario.equals("blank-id"))rig.blankMember=true;
                if(scenario.equals("player-read-failure"))rig.throwPlayer=true;
                if(scenario.equals("selection-player-null"))rig.secondNull=true;
                if(scenario.equals("negative-time"))rig.now=-10;
                if(scenario.equals("reliable-overflow")){
                    var client=(CoopCombatSyncClient)get(rig.bridge,"syncClient");
                    for(int i=0;i<64;i++)client.important(new CoopCombatInputCommand(rig.session.sessionId(),rig.transition.battleId(),rig.session.localPlayerId(),rig.session.peerSessionId(),100+i,1000,new CoopBattleEntityId(rig.session.localPlayerId(),"m1").wireKey(),0,0,0,0,-1,true,false,""));
                }
                rig.trace.clear();rig.send();
                if(scenario.equals("cadence")){rig.now+=1;rig.send();rig.now+=200;rig.send();}
                if(scenario.equals("manual")){assertEquals(1,rig.net.datagrams.size());var d=CoopMessages.parseDatagram(rig.net.datagrams.get(0));var input=CoopCombatInputCommand.decodeBody(d.sections().get(0).body());assertEquals(1,input.throttle());assertEquals(4,input.weaponGroupMask());assertEquals(-1,input.strafe());assertTrue(input.turnToCursor());}
                if(scenario.contains("spectator")||scenario.equals("no-members")||scenario.equals("selection-player-null")){assertEquals(1,rig.net.datagrams.size());var d=CoopMessages.parseDatagram(rig.net.datagrams.get(0));assertTrue(CoopCombatInputCommand.decodeBody(d.sections().get(0).body()).deploymentOnly());}
                if(scenario.equals("unknown-pause")||scenario.equals("holding")||scenario.equals("player-read-failure"))assertTrue(rig.net.datagrams.isEmpty());
                result=rig.snapshot();
            }emit("send/"+scenario,result);
        }));return cases;
    }
    @TestFactory List<DynamicTest> normalPauseConsumesEdgesBeforeOneToggle(){
        var cases=new ArrayList<DynamicTest>();
        for(CoopConnectionRole role:List.of(CoopConnectionRole.HOST,CoopConnectionRole.GUEST))for(String scenario:List.of("single","two-edges","repeat","consumed","command","nulls"))cases.add(DynamicTest.dynamicTest(role+" "+scenario,()->{
            var trace=new ArrayList<String>();var net=new Net(role,trace);var session=role==CoopConnectionRole.HOST?TestSessions.activeHostSession():TestSessions.activeGuestSession();
            if(role==CoopConnectionRole.GUEST)session.guestAcceptHandshake(session.sessionId(),"lease-pause310");
            try(var bridge=new CoopBattleBridge(net,session,()->1000L,new CoopSharedPauseCoordinator())){
                String authority=role==CoopConnectionRole.HOST?session.localPlayerId():session.remotePlayerId();
                CoopCombatPause280Test.activate(bridge,session,authority,Set.of(role==CoopConnectionRole.HOST?session.remotePlayerId():session.localPlayerId()),"battle-pause310");
                var engine=new CoopCombatPause280Test.Engine();engine.command=scenario.equals("command");
                if(role==CoopConnectionRole.GUEST)CoopCombatPause280Test.resumed(bridge);
                var events=new ArrayList<InputEventAPI>();if(scenario.equals("nulls"))events.add(null);
                events.add(event("pause1",trace,Set.of("GENERAL_PAUSE"),Set.of(),scenario.equals("repeat"),scenario.equals("consumed")));
                if(scenario.equals("two-edges"))events.add(event("pause2",trace,Set.of("GENERAL_PAUSE"),Set.of(),false,false));
                trace.clear();call(bridge,"captureCombatPause",new Class<?>[]{CombatEngineAPI.class,List.class},engine.api,events);
                assertEquals(role==CoopConnectionRole.HOST&&!List.of("repeat","consumed","command").contains(scenario),get(bridge,"manualCombatPause"));
                emit("pause/"+role+"/"+scenario,trace+"\npaused="+engine.paused+"|writes="+engine.pauseWrites+"|manual="+get(bridge,"manualCombatPause"));
            }
        }));return cases;
    }
    @TestFactory List<DynamicTest> cancelledSceneStillOnlyConsumesPauseKeys(){
        var cases=new ArrayList<DynamicTest>();for(String scenario:List.of("single","two-edges","repeat","consumed","nulls"))cases.add(DynamicTest.dynamicTest(scenario,()->{
            String data;try(var rig=new InputRig(false)){
                var type=Class.forName("coop.combat.CoopBattleBridge$CancelledDelegatedScene");var ctor=type.getDeclaredConstructors()[0];ctor.setAccessible(true);
                set(rig.bridge,"cancelledDelegatedScene",ctor.newInstance(rig.session.sessionId(),rig.transition.battleId(),rig.session.localPlayerId(),rig.engine,null,null,null));
                var events=new ArrayList<InputEventAPI>();if(scenario.equals("nulls"))events.add(null);
                events.add(event("pause1",rig.trace,Set.of("GENERAL_PAUSE"),Set.of(),scenario.equals("repeat"),scenario.equals("consumed")));
                if(scenario.equals("two-edges"))events.add(event("pause2",rig.trace,Set.of("GENERAL_PAUSE"),Set.of(),false,false));
                rig.trace.clear();rig.bridge.captureCombatInputEvents(rig.engine,events);assertFalse((boolean)get(rig.bridge,"manualCombatPause"));assertTrue(rig.paused);
                data=rig.snapshot();
            }emit("cancelled/"+scenario,data);
        }));return cases;
    }
    private static final class DelegatedHooks implements CoopDelegatedBattleCoordinator.Hooks {
        public boolean busy(){return false;}public String authorize(String t,String p,Set<String> players,String b){return "permit";}
        public void solo(String t,String p,long r){}public void activate(CoopDelegatedBattleCoordinator.Binding b){}
        public void control(CoopMessages.Message m){}public void settled(String p){}public void fault(String r){}
    }
    @TestFactory List<DynamicTest> reconnectPauseRetainsPerEdgeAuthorityRulesForThreeAndFourSeats(){
        var cases=new ArrayList<DynamicTest>();
        for(int seats:List.of(3,4))for(boolean authority:List.of(false,true))for(String scenario:List.of("single","two-edges","repeat","consumed","command"))cases.add(DynamicTest.dynamicTest(seats+"/"+authority+"/"+scenario,()->{
            String data;try(var rig=new InputRig(false)){
                var players=new LinkedHashSet<String>();players.add(rig.session.localPlayerId());players.add("other-guest");if(seats==4)players.add("third-guest");
                var leases=new LinkedHashMap<String,String>();for(String player:players)leases.put(player,player.equals(rig.session.localPlayerId())?rig.session.peerSessionId():"lease-"+player);
                String source=authority?rig.session.localPlayerId():"other-guest";
                var binding=new CoopDelegatedBattleCoordinator.Binding(rig.transition.battleId(),source,players,leases,"npc","Enemy","origin","permit");
                var delegated=new CoopDelegatedBattleCoordinator(rig.net,rig.session,()->rig.now,new DelegatedHooks());set(delegated,"local",binding);set(delegated,"localAvailable",Set.copyOf(players));set(rig.bridge,"delegated",delegated);
                CoopCombatPause280Test.activate(rig.bridge,rig.session,source,binding.replicas(),binding.battleId());
                set(rig.bridge,"deploymentEntryEngine",rig.engine);set(rig.bridge,"deploymentEntryBattle",binding.battleId());set(rig.bridge,"deploymentEntrySession",rig.session.sessionId());
                rig.net.connected=false;rig.command=scenario.equals("command");
                var events=new ArrayList<InputEventAPI>();events.add(event("pause1",rig.trace,Set.of("GENERAL_PAUSE"),Set.of(),scenario.equals("repeat"),scenario.equals("consumed")));
                if(scenario.equals("two-edges"))events.add(event("pause2",rig.trace,Set.of("GENERAL_PAUSE"),Set.of(),false,false));
                rig.trace.clear();rig.bridge.captureCombatInputEvents(rig.engine,events);
                assertTrue(rig.paused);assertEquals(authority&&scenario.equals("single"),get(rig.bridge,"manualCombatPause"));
                data=rig.snapshot()+"\nmanual="+get(rig.bridge,"manualCombatPause")+"|hold="+(get(rig.bridge,"delegatedReconnectEngine")==rig.engine);
            }emit("reconnect/"+seats+"/"+authority+"/"+scenario,data);
        }));return cases;
    }
    private static final class PendingRig implements AutoCloseable {
        final List<String> trace=new ArrayList<>();final Net net=new Net(CoopConnectionRole.GUEST,trace);final CoopSessionState session=TestSessions.activeGuestSession();
        final CoopBattleBridge bridge=new CoopBattleBridge(net,session,()->1000L,new CoopSharedPauseCoordinator());
        final CampaignFleetAPI player,enemy;final SectorAPI sector;final LocationAPI location;final Map<String,Object> memory=new LinkedHashMap<>(Map.of("$coopNpcFleetId","npc"));
        boolean paused,dialog,missingPlayer,missingEnemy,noUi,invalid,show=true,showThrows,stageThrows;int opened;
        PendingRig()throws Exception{
            session.guestAcceptHandshake(session.sessionId(),"lease-pending310");
            var memoryApi=coop.testing.ApiProxies.memory(memory);
            var enemies=new ArrayList<CampaignFleetAPI>();
            location=api(LocationAPI.class,(m,a)->{trace.add("location:"+m);return switch(m){case "getId"->"origin";case "getFleets"->missingEnemy?List.of():enemies;default->null;};});
            player=api(CampaignFleetAPI.class,(m,a)->{trace.add("player:"+m);return switch(m){case "getLocation"->{if(stageThrows)throw new IllegalStateException("stage");yield new Vector2f(10,20);}case "getContainingLocation"->location;case "getBattle"->invalid?api(BattleAPI.class,(x,y)->null):null;default->null;};});
            enemy=api(CampaignFleetAPI.class,(m,a)->{trace.add("enemy:"+m);return switch(m){case "getId"->"npc";case "getName"->"Enemy";case "getLocation"->new Vector2f(11,21);case "getMemoryWithoutUpdate"->memoryApi;case "getContainingLocation"->location;default->null;};});enemies.add(enemy);
            var ui=api(CampaignUIAPI.class,(m,a)->{trace.add("campaign-ui:"+m);return switch(m){case "isShowingDialog"->dialog;case "showInteractionDialog"->{opened++;if(showThrows)throw new IllegalStateException("show");yield show;}default->null;};});
            sector=api(SectorAPI.class,(m,a)->{trace.add("sector:"+m);return switch(m){case "getPlayerFleet"->missingPlayer?null:player;case "getAllLocations"->List.of(location);case "getCampaignUI"->noUi?null:ui;case "isPaused"->paused;default->null;};});Global.setSector(sector);
        }
        void pending(boolean hold,boolean accepted,long queuedAt)throws Exception{var type=Class.forName("coop.combat.CoopBattleBridge$PendingEngage");var ctor=type.getDeclaredConstructor(String.class,String.class,long.class,boolean.class,boolean.class);ctor.setAccessible(true);set(bridge,"pendingEngage",ctor.newInstance("npc","Enemy",queuedAt,hold,accepted));}
        String snapshot()throws Exception{return "trace="+trace+"\npending="+get(bridge,"pendingEngage")+"|dialog="+get(bridge,"engageDialogFleetId")+"|opened="+opened+"|memory="+new TreeMap<>(memory)+"|anchor="+(get(bridge,"sharedJoinAnchor")!=null)+"|transition="+get(bridge,"sharedBattleTransition")+"|sent="+net.sent.stream().map(CoopBattleInputEquivalence310Test::wire).toList();}
        public void close(){bridge.close();}
    }
    @TestFactory List<DynamicTest> pendingEngageWaitFailureAndNativeOpenPreserveOrder(){
        var cases=new ArrayList<DynamicTest>();for(String scenario:List.of("no-pending","paused","paused-hold","expired","local-battle","dialog","autosave","missing-player","missing-enemy","missing-ui","invalid-context","shown","show-false","show-throws","remote-join","remote-stage-fails"))cases.add(DynamicTest.dynamicTest(scenario,()->{
            String result;try(var rig=new PendingRig()){
                if(!scenario.equals("no-pending"))rig.pending(scenario.equals("paused-hold"),scenario.startsWith("remote"),scenario.equals("expired")?-200000:1000);
                rig.paused=scenario.startsWith("paused");rig.dialog=scenario.equals("dialog");rig.missingPlayer=scenario.equals("missing-player");rig.missingEnemy=scenario.equals("missing-enemy");rig.noUi=scenario.equals("missing-ui");rig.invalid=scenario.equals("invalid-context");rig.show=!scenario.equals("show-false");rig.showThrows=scenario.equals("show-throws");rig.stageThrows=scenario.equals("remote-stage-fails");
                if(scenario.equals("local-battle"))set(rig.bridge,"localBattleActive",true);
                if(scenario.equals("autosave"))((CoopPreBattleAutosave)get(rig.bridge,"autosave")).request("fixture");
                rig.trace.clear();call(rig.bridge,"drivePendingEngage",new Class<?>[]{SectorAPI.class,long.class},rig.sector,1000L);
                if(scenario.equals("shown")||scenario.equals("remote-join"))assertEquals(1,rig.opened);
                if(List.of("expired","invalid-context").contains(scenario))assertNull(get(rig.bridge,"pendingEngage"));
                result=rig.snapshot();
            }emit("pending/"+scenario,result);
        }));return cases;
    }
    @org.junit.jupiter.api.Test void manualPauseTracksNativeAutopilotButNeverForwardsMovement() throws Exception {
        try(var rig=new InputRig(true)){
            rig.bridge.handle(CoopCombatPause280Test.state(rig.bridge,"test-pause-epoch",1,true));rig.paused=true;
            var keys=Set.of("C2_TOGGLE_AUTOPILOT","SHIP_ACCELERATE","SHIP_FIRE");
            rig.bridge.captureCombatInputEvents(rig.engine,List.of(event("press",rig.trace,keys,Set.of(),false,false)));
            assertTrue(rig.collector().autopilot());
            assertEquals(0f,rig.collector().state().throttle());
            assertEquals(0,rig.collector().state().weaponGroupMask());
            rig.bridge.captureCombatInputEvents(rig.engine,List.of(event("repeat",rig.trace,keys,Set.of(),true,false)));
            assertTrue(rig.collector().autopilot());
            rig.bridge.handle(CoopCombatPause280Test.state(rig.bridge,"test-pause-epoch",2,false));rig.paused=false;
            rig.bridge.captureCombatInputEvents(rig.engine,List.of());
            assertTrue(rig.collector().autopilot());
            rig.bridge.captureCombatInputEvents(rig.engine,List.of(event("off",rig.trace,Set.of("C2_TOGGLE_AUTOPILOT"),Set.of(),false,false)));
            assertFalse(rig.collector().autopilot());
        }
    }

    @org.junit.jupiter.api.Test void pausedSpectatorAndBlockingDialogsCannotTakePilotControl() throws Exception {
        for(var blocked:List.of("dialog","shuttle","deployment","dead","consumed")){
            try(var rig=new InputRig(true)){
                rig.bridge.handle(CoopCombatPause280Test.state(rig.bridge,"test-pause-epoch",1,true));rig.paused=true;rig.dialog=blocked.equals("dialog");rig.deployment=blocked.equals("deployment");
                rig.shuttle=blocked.equals("shuttle");rig.alive=!blocked.equals("dead");
                rig.bridge.captureCombatInputEvents(rig.engine,List.of(event("u",rig.trace,Set.of("C2_TOGGLE_AUTOPILOT"),Set.of(),false,blocked.equals("consumed"))));
                assertFalse(rig.collector().autopilot(),blocked);
            }
        }
    }
}
