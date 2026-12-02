package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import coop.net.*;
import coop.session.CoopSessionState;
import coop.testing.TestSessions;
import coop.time.CoopSharedPauseCoordinator;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.get;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.set;
import static org.junit.jupiter.api.Assertions.*;

/** Same test classes run in separate JVMs with the actual 108 and candidate production JARs.
 * Only business state, complete ordered wire messages and native/query effects are observations;
 * wall-clock profiler measurements are not business state. No new production helper is referenced.
 */
class CoopCombatFrameEquivalence309Test {
    private SettingsAPI oldSettings;
    private com.fs.starfarer.api.campaign.SectorAPI oldSector;
    private CombatEngineAPI oldEngine;
    private String oldWorkers;

    @BeforeEach void setup() {
        oldSettings=Global.getSettings(); oldSector=Global.getSector(); oldEngine=Global.getCombatEngine();
        oldWorkers=System.getProperty(CoopCombatWorkPool.OPTION);
        System.setProperty(CoopCombatWorkPool.OPTION,"false");
        Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getCurrentState")?GameState.COMBAT:null));
        Global.setSector(null); Global.setCombatEngine(null);
    }
    @AfterEach void restore() {
        Global.setSettings(oldSettings); Global.setSector(oldSector); Global.setCombatEngine(oldEngine);
        if(oldWorkers==null)System.clearProperty(CoopCombatWorkPool.OPTION);
        else System.setProperty(CoopCombatWorkPool.OPTION,oldWorkers);
    }

    private static void emit(String name,String data) {
        System.out.println("COOP_EQUIVALENCE frame/"+name+" "+Base64.getEncoder().encodeToString(data.getBytes(StandardCharsets.UTF_8)));
    }

    private static String json(Object value) throws Exception {
        if(value instanceof JSONObject object) {
            var keys=new ArrayList<String>(); var iterator=object.keys();
            while(iterator.hasNext())keys.add(String.valueOf(iterator.next()));
            Collections.sort(keys); var parts=new ArrayList<String>();
            for(String key:keys)parts.add(JSONObject.quote(key)+":"+json(object.get(key)));
            return "{"+String.join(",",parts)+"}";
        }
        if(value instanceof JSONArray array) {
            var parts=new ArrayList<String>();
            for(int i=0;i<array.length();i++)parts.add(json(array.get(i)));
            return "["+String.join(",",parts)+"]";
        }
        if(value==null||value==JSONObject.NULL)return "null";
        return value instanceof String?JSONObject.quote((String)value):String.valueOf(value);
    }

    private static String message(CoopMessages.Message message) {
        try {
            return message.type()+"|"+message.sessionId()+"|"+message.seq()+"|"+message.sentAtMillis()
                    +"|"+message.senderId()+"|"+json(new JSONObject(message.payloadJson()));
        } catch(Exception failure) { throw new AssertionError(failure); }
    }

    /** Replace only generated test-input randomness, before any observed operation. */
    private static void fixedLeases(CoopSessionState session) throws Exception {
        Field field=session.peerRegistry().getClass().getDeclaredField("peers");field.setAccessible(true);
        var peers=(Map<?,?>)field.get(session.peerRegistry());
        for(var entry:peers.entrySet()) {
            Field lease=entry.getValue().getClass().getDeclaredField("peerSessionId");lease.setAccessible(true);
            lease.set(entry.getValue(),"lease-"+entry.getKey());
        }
    }

    private static final class TraceNet extends coop.testing.RecordingNetService {
        final List<String> trace;
        int polls,disconnectAt;
        TraceNet(CoopConnectionRole role,List<String> trace) { super(role,3);this.trace=trace; }
        @Override public boolean isConnected() {
            polls++; if(disconnectAt>0&&polls==disconnectAt)connected=false;
            trace.add("connected:"+connected);return connected;
        }
        @Override public boolean isPeerConnected(String player) {
            boolean value=super.isPeerConnected(player);trace.add("peer:"+player+":"+value);return value;
        }
        @Override public void send(CoopMessages.Message message) {
            trace.add("send:"+message(message));super.send(message);
        }
        @Override public boolean sendToPeerIfConnected(String player,CoopMessages.Message message) {
            trace.add("route:"+player);return super.sendToPeerIfConnected(player,message);
        }
        @Override public void flushOutbound() { trace.add("flush");super.flushOutbound(); }
        @Override public void sendDatagram(String packet) { trace.add("datagram:"+packet);super.sendDatagram(packet); }
        @Override public boolean sendDatagramToPeerIfConnected(String player,String packet) {
            trace.add("udp-route:"+player);
            if(!isPeerConnected(player))return false;
            sendDatagram(packet);return true;
        }
        @Override public PeerPressure peerPressure(String player) { trace.add("pressure:"+player);return new PeerPressure(0,0,0,0,0,0); }
    }

    private static final class FrameRig implements AutoCloseable {
        final List<String> trace=new ArrayList<>();
        final TraceNet net;
        final CoopSessionState session;
        final CoopBattleBridge bridge;
        final List<ShipAPI> ships=new ArrayList<>();
        final Map<String,Object> custom=new LinkedHashMap<>();
        final MutableStat timeMult=new MutableStat(1f);
        final CombatUIAPI ui;
        final CombatEngineAPI engine;
        final CombatFleetManagerAPI manager;
        CoopBattleTransition transition;
        boolean paused,simulation,over,command,deployment,dialog;
        int ended,pauseWrites;
        long now=1000;
        FrameRig(CoopConnectionRole role) throws Exception {
            Global.setCombatEngine(null);Global.setSector(null);
            net=new TraceNet(role,trace);
            session=role==CoopConnectionRole.HOST?TestSessions.activeHostSession()
                    :role==CoopConnectionRole.GUEST?TestSessions.activeGuestSession():new CoopSessionState(()->"none");
            fixedLeases(session);
            if(role==CoopConnectionRole.HOST)net.connectedPeerIds.add(session.remotePlayerId());
            if(role==CoopConnectionRole.GUEST)net.connectedPeerIds.add(session.remotePlayerId());
            bridge=new CoopBattleBridge(net,session,()->now,new CoopSharedPauseCoordinator());
            ui=api(CombatUIAPI.class,(method,args)->{
                trace.add("ui:"+method);return switch(method){case "isShowingCommandUI"->command;case "isShowingDeploymentDialog"->deployment;default->null;};
            });
            manager=api(CombatFleetManagerAPI.class,(method,args)->{
                trace.add("manager:"+method);return switch(method){case "getDeployedCopy","getReservesCopy"->List.of();default->null;};
            });
            engine=api(CombatEngineAPI.class,(method,args)->{
                trace.add("engine:"+method+arguments(args));
                return switch(method) {
                    case "isInCampaign"->true;case "isInCampaignSim","isSimulation"->simulation;
                    case "isPaused"->paused;case "setPaused"->{paused=(boolean)args[0];pauseWrites++;yield null;}
                    case "getCombatUI"->ui;case "getFleetManager"->manager;case "isUIShowingDialog"->dialog;
                    case "getTimeMult"->timeMult;case "getCustomData"->custom;
                    case "getTotalElapsedTime"->1f;case "getElapsedInLastFrame"->.016f;
                    case "getMapWidth","getMapHeight"->20000f;
                    case "getShips"->ships;case "getMissiles","getProjectiles","getBeams"->List.of();
                    case "isCombatOver"->over;case "getWinningSideId"->0;
                    case "endCombat"->{ended++;yield null;}
                    case "isEntityInPlay"->ships.contains(args[0]);
                    default->null;
                };
            });
            bridge.setCombatInboundDrainer(()->trace.add("inbound"));
            trace.clear();
        }
        private static String arguments(Object[] args) {
            var out=new ArrayList<String>();
            for(Object arg:args)out.add(arg==null?"null":arg instanceof Number||arg instanceof Boolean||arg instanceof String||arg instanceof Enum<?>
                    ?String.valueOf(arg):arg.getClass().getInterfaces().length>0?arg.getClass().getInterfaces()[0].getSimpleName():arg.getClass().getSimpleName());
            return out.isEmpty()?"":"("+String.join(",",out)+")";
        }
        void active() throws Exception {
            String authority=net.role()==CoopConnectionRole.HOST?session.localPlayerId():session.remotePlayerId();
            String replica=net.role()==CoopConnectionRole.HOST?session.remotePlayerId():session.localPlayerId();
            String battle=CoopBattleIdentity.createId(session.sessionId(),authority,1);
            transition=CoopCombatPause280Test.activate(bridge,session,authority,Set.of(replica),battle);
            set(bridge,"localBattleId",battle);set(bridge,"localBattleLocationName","Corvus");
            set(bridge,"sharedTransitionLocationName","Corvus");
            set(bridge,"nextReplicaStatsAt",Long.MAX_VALUE);set(bridge,"nextAuthorityDiagnosticAt",Long.MAX_VALUE);
            trace.clear();
        }
        void fixedAuthorityStream() throws Exception {
            String battle=transition.battleId();
            var sender=new CoopCombatEntityStream.Sender(session.sessionId(),battle,session.localPlayerId());
            Field epoch=sender.getClass().getDeclaredField("epoch");epoch.setAccessible(true);epoch.set(sender,"00000000-0000-0000-0000-000000000309");
            Field wire=sender.getClass().getDeclaredField("wireEpoch");wire.setAccessible(true);wire.set(sender,CoopMessages.wireToken(sender.epoch));
            var server=new CoopCombatSyncServer(session.sessionId(),battle,session.localPlayerId(),sender,new CoopCombatSyncServer.Port(){
                public void control(String target,CoopCombatSyncJson data){invokeUnchecked(bridge,"sendSyncControl",new Class<?>[]{String.class,CoopCombatSyncJson.class},target,data);}
                public boolean datagram(String target,String packet){return net.sendDatagramToPeerIfConnected(target,packet);}
                public CoopNetService.PeerPressure pressure(String target){return net.peerPressure(target);}
                public List<CoopCombatEncodeWorker.Input> recovery(long at){return List.of();}
            });
            set(bridge,"entityStreamSender",sender);set(bridge,"encodeWorker",new CoopCombatEncodeWorker(sender,false));set(bridge,"syncServer",server);
            set(bridge,"combatAuthorityCaptureBattleId",battle);
        }
        void fixedReplicaStream(boolean pilotReady) throws Exception {
            String epoch="00000000-0000-0000-0000-000000000309";
            CoopCombatPause280Test.hello(bridge,epoch,true);
            bridge.handle(CoopCombatPause280Test.state(bridge,epoch,0,false));
            set(bridge,"inputBlockReason",pilotReady?"ready":"native command ui");
            var source=new CoopCombatEntityStream.Sender(session.sessionId(),transition.battleId(),transition.authorityPlayerId());
            Field epochField=source.getClass().getDeclaredField("epoch");epochField.setAccessible(true);epochField.set(source,epoch);
            Field wire=source.getClass().getDeclaredField("wireEpoch");wire.setAccessible(true);wire.set(source,CoopMessages.wireToken(epoch));
            var frame=new CoopCombatAuthorityFrame(session.sessionId(),transition.battleId(),transition.authorityPlayerId(),
                    1,33,List.of(),List.of(),List.of(),List.of(),List.of(),List.of()).withAuthorityMillis(now);
            var packets=source.encode(frame,Map.of(),now);
            bridge.setCombatInboundDrainer(()->{
                trace.add("inbound");
                for(String packet:packets) {
                    var datagram=CoopMessages.parseDatagram(packet);
                    for(var section:datagram.sections())bridge.enqueueAuthorityFrameChunk(transition.authorityPlayerId(),
                            section.body(),section.chunk(),section.epoch(),now);
                }
            });
            trace.clear();
        }
        void frame() { Global.setCombatEngine(engine);bridge.onCombatFrame(engine,now); }
        String snapshot() throws Exception {
            var parts=new ArrayList<String>();parts.add("trace="+String.join("\n",trace));
            for(String name:List.of("localBattleActive","localBattleId","localBattleSharesTransition","sawCombatFrame","pendingOutcome","pendingResult",
                    "manualCombatPause","delegatedSceneHold","inputBlockReason","acceptedPilotPackets","acceptedFirePackets","rejectedFirePackets",
                    "nextStatusAtMillis","combatAuthorityTick","combatAuthorityCaptureBattleId"))parts.add(name+"="+get(bridge,name));
            parts.add("queue="+((Deque<?>)get(bridge,"queuedCombatInputs")).size());
            parts.add("engine="+paused+"|"+ended+"|"+pauseWrites);
            parts.add("timeMult="+timeMult.getModifiedValue());
            parts.add("fleetCommandEngine="+(get(bridge,"fleetCommandEngine")==engine)+"|"+get(bridge,"fleetCommandEngineBattleId"));
            parts.add("transition="+(transition==null?"null":transition.phase()+"|"+transition.outcome()));
            var replica=get(bridge,"authorityEngineReplica");
            parts.add("replica="+(replica==null?"null":get(replica,"nativePilotReady")+"|"+get(replica,"nativeAutopilot")+"|"+get(replica,"nativeFireMask")));
            parts.add("messages="+net.sent.stream().map(CoopCombatFrameEquivalence309Test::message).toList());
            parts.add("flushed="+net.flushed.stream().map(CoopCombatFrameEquivalence309Test::message).toList());
            parts.add("datagrams="+net.datagrams);
            return String.join("\n",parts);
        }
        public void close(){bridge.close();}
    }

    @TestFactory List<DynamicTest> frameConnectionScenePauseAndReturnRemainEquivalent() {
        var tests=new ArrayList<DynamicTest>();
        for(CoopConnectionRole role:List.of(CoopConnectionRole.HOST,CoopConnectionRole.GUEST)) {
            for(String scenario:List.of("null-engine","simulator","active","active-blocked","session-change","inbound-drop","inbound-throw","poll-drop-1","poll-drop-3","returning","return-ready")) {
                if(role==CoopConnectionRole.HOST&&scenario.equals("active-blocked"))continue;
                tests.add(DynamicTest.dynamicTest(role+" "+scenario,()->{
                    String result;
                    try(var rig=new FrameRig(role)) {
                        rig.active();
                        if(role==CoopConnectionRole.HOST&&scenario.startsWith("active"))rig.fixedAuthorityStream();
                        if(role==CoopConnectionRole.GUEST&&scenario.startsWith("active"))rig.fixedReplicaStream(scenario.equals("active"));
                        if(scenario.equals("simulator"))rig.simulation=true;
                        if(scenario.equals("session-change"))set(rig.bridge,"sharedBattleTransition",new CoopBattleTransition("old-session","old-transition","old-battle","old-host",Set.of("old-guest"),1));
                        if(scenario.equals("inbound-drop"))rig.bridge.setCombatInboundDrainer(()->{rig.trace.add("inbound-drop");rig.net.connected=false;});
                        if(scenario.equals("inbound-throw"))rig.bridge.setCombatInboundDrainer(()->{rig.trace.add("inbound-throw");throw new IllegalStateException("inbound fixture");});
                        if(scenario.startsWith("poll-drop"))rig.net.disconnectAt=scenario.endsWith("1")?1:3;
                        if(scenario.startsWith("return")) {
                            rig.transition.apply(CoopBattleTransition.Action.RETURN_BEGIN,rig.transition.authorityPlayerId(),"WIN",2);
                            if(scenario.equals("return-ready"))for(String player:rig.transition.participantPlayerIds())rig.transition.apply(CoopBattleTransition.Action.RETURN_READY,player,"campaign",2);
                        }
                        if(scenario.equals("inbound-throw")) {
                            var error=assertThrows(IllegalStateException.class,rig::frame);rig.trace.add("exception:"+error.getClass().getSimpleName());
                        } else if(scenario.equals("null-engine"))rig.bridge.onCombatFrame(null,rig.now);
                        else rig.frame();
                        if(scenario.startsWith("active")) {
                            rig.now+=200;rig.frame();
                            if(role==CoopConnectionRole.HOST) {
                                assertTrue((long)get(rig.bridge,"combatAuthorityTick")>=2,"the differential must reach actual authority capture");
                                assertTrue(rig.net.sent.stream().anyMatch(message->message.type()==CoopMessages.Type.COMBAT_SYNC));
                                assertTrue(rig.net.sent.stream().anyMatch(message->message.type()==CoopMessages.Type.BATTLE_STATUS));
                            } else {
                                assertNotNull(get(rig.bridge,"latestRemoteAuthorityFrame"),"the differential must decode a real incoming frame");
                                assertEquals(scenario.equals("active"),get(get(rig.bridge,"authorityEngineReplica"),"nativePilotReady"));
                            }
                        }
                        result=rig.snapshot();
                    }
                    emit(role.name().toLowerCase(Locale.ROOT)+"/"+scenario,result);
                }));
            }
        }
        tests.add(DynamicTest.dynamicTest("no active session",()->{
            String result;try(var rig=new FrameRig(CoopConnectionRole.NONE)){rig.frame();result=rig.snapshot();}
            emit("none/session",result);
        }));
        return tests;
    }

    @TestFactory List<DynamicTest> registeredPlayerInputAuthorizationDeploymentAndNativeCommandsRemainEquivalent() {
        var tests=new ArrayList<DynamicTest>();
        for(int players:List.of(2,3,4))for(String scenario:List.of("manual","autopilot","deployment","spawn-retry","no-slot")) {
            tests.add(DynamicTest.dynamicTest(players+" players "+scenario,()->{
                String data;
                try(var rig=new CoopCombatInputFlow306Test.Rig(players-1)) {
                    fixedLeases(rig.session);
                    assertEquals(players,1+rig.session.peerRegistry().size());
                    var inputs=new ArrayList<String>();
                    for(int guest=0;guest<players-1;guest++) {
                        String player="p"+guest;String id=rig.id(player,"same");
                        if(scenario.equals("manual")||scenario.equals("autopilot"))rig.add(id);else rig.member(id);
                        var input=input(rig,player,1,scenario.equals("autopilot"));inputs.add(input.encodeBody());
                        rig.queue(input,100);rig.queue(input,100); // duplicate must not become a second accepted input
                    }
                    if(scenario.equals("spawn-retry"))rig.failSpawn=true;
                    if(scenario.equals("no-slot"))rig.mapWidth=500;
                    rig.frame(100);rig.advance();
                    var first=state(rig);
                    rig.failSpawn=false;rig.mapWidth=20000;
                    for(int guest=0;guest<players-1;guest++) {
                        String player="p"+guest;
                        var bad=new CoopCombatInputCommand("session","battle",player,"retired-lease",2,100,rig.id(player,"same"),1,0,0,1,-1,false,false,"");
                        rig.queue(bad,1100);rig.queue(input(rig,player,2,false),1100);
                    }
                    rig.frame(1100);rig.advance();
                    data="input="+inputs+"\nfirst="+first+"\nfinal="+state(rig);
                }
                emit("input/"+players+"/"+scenario,data);
            }));
        }
        return tests;
    }

    private static CoopCombatInputCommand input(CoopCombatInputFlow306Test.Rig rig,String player,long sequence,boolean autopilot) {
        return new CoopCombatInputCommand("session","battle",player,rig.session.peerRegistry().find(player).orElseThrow().peerSessionId(),
                sequence,100,rig.id(player,"same"),1,0,0,1,-1,false,false,"").withAutopilot(autopilot);
    }
    private static String state(CoopCombatInputFlow306Test.Rig rig) throws Exception {
        var rows=new ArrayList<String>();
        for(var hull:rig.hulls)rows.add(hull.id+"|"+hull.location+"|"+hull.velocity+"|"+hull.ally+"|"+(hull.ai==hull.nativeAI?"native":"pilot")+"|"+hull.commands+"|"+hull.nativeAdvances);
        return "spawn="+rig.spawned+"|reserve="+rig.reservations+"|hulls="+rows+"|accepted="+get(rig.bridge,"acceptedPilotPackets")
                +"|fire="+get(rig.bridge,"acceptedFirePackets")+"|rejected="+get(rig.bridge,"rejectedFirePackets")
                +"|queue="+((Deque<?>)get(rig.bridge,"queuedCombatInputs")).size()
                +"|pilot="+new TreeMap<>((Map<String,String>)get(rig.bridge,"activePilots"));
    }
    private static Object invokeUnchecked(Object target,String name,Class<?>[] types,Object...arguments) {
        try {var method=target.getClass().getDeclaredMethod(name,types);method.setAccessible(true);return method.invoke(target,arguments);}
        catch(ReflectiveOperationException failure){throw new AssertionError(failure);}
    }
}
