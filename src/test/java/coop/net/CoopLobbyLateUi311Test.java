package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.handshake.CoopHandshakeManifest;
import coop.session.*;
import coop.testing.*;
import coop.time.CoopTimeLock;
import coop.ui.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Stream;
import org.apache.log4j.*;
import org.apache.log4j.spi.LoggingEvent;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real production dialogs and rendered option ids; no private callback invocation.
 * This lifecycle fix intentionally differs from 110 for callbacks after a pump has closed.
 * Those paths are a separate regression/probe, never strict old/new equivalence observations.
 */
class CoopLobbyLateUi311Test {
    enum Action { START, CANCEL_COUNTDOWN, GUEST_CANCEL_COUNTDOWN, OVERRIDE, READY_ON, READY_OFF, JOIN_CANCEL }
    enum When { OPEN, CLOSED, CLOSED_TWICE, NEW_SESSION, DURING_CLOSE }

    @AfterEach void globals(){Global.setSector(null);CoopSessionIntelFeed.uninstall();coop.fleet.CoopGuestMirrorHandle.clear();}
    @TestFactory Stream<DynamicTest> actualDialogCallbacks(){
        List<DynamicTest> cases=new ArrayList<>();
        for(Action action:Action.values())for(When when:When.values()){
            String id=action+"-"+when;
            cases.add(DynamicTest.dynamicTest(id,()->{
                Outcome out=exercise(action,when);
                if(when==When.OPEN){assertTrue(out.changed,"the live UI action must still execute");assertTrue(out.expectedLiveState,"live callback retains its specific result");}
                else{
                    assertFalse(out.changed,"a closed pump's callback must have no business/UI/transport effects: "+out.data);
                    assertTrue(out.transportAlive,"a late callback must not stop the borrowed transport");
                    if(when==When.NEW_SESSION)assertTrue(out.newSessionUnchanged,"the retired callback must leave the replacement session intact");
                }
                System.out.println("COOP_LIFECYCLE_REGRESSION "+id+" "+encode(out.data));
            }));
        }
        return cases.stream();
    }

    /** Standalone evidence producer: run the same compiled fixture against 110 and the candidate. */
    public static void main(String[] args)throws Throwable{
        for(Action action:Action.values())for(When when:When.values()){
            Outcome out=exercise(action,when);
            System.out.println("COOP_LIFECYCLE_PROBE "+action+"-"+when+" "+encode(out.data));
        }
    }
    private record Outcome(boolean changed,boolean expectedLiveState,boolean transportAlive,
                           boolean newSessionUnchanged,JSONArray data){}
    private static String encode(Object o){return Base64.getEncoder().encodeToString(o.toString().getBytes(StandardCharsets.UTF_8));}
    private static Outcome exercise(Action action,When when)throws Throwable{
        try(Rig r=new Rig(action)){
            InteractionDialogPlugin old=r.plugin;Object option=r.option;
            if(when==When.DURING_CLOSE){
                final boolean[] changed={false};final JSONArray[] data={null};
                r.ui.duringDismiss=()->{
                    try{
                        String before=r.state();int effects=r.effects.size();old.optionSelected("delayed",option);
                        String after=r.state();List<String> delta=List.copyOf(r.effects.subList(effects,r.effects.size()));
                        changed[0]=!before.equals(after)||!delta.isEmpty();data[0]=new JSONArray().put(before).put(after).put(new JSONArray(delta));
                    }catch(Throwable e){throw new AssertionError(e);}
                };
                r.pump.close();assertTrue(r.pump.isDone());assertNotNull(data[0],"close must dismiss the actual initialized native dialog");
                return new Outcome(changed[0],false,r.net.connected,true,new JSONArray().put(action.name()).put(when.name()).put(data[0]).put(r.ui.dismissed));
            }
            CoopNetPump newer=null;CoopSessionState next=null;String newerBefore=null;
            try{
                if(when!=When.OPEN){r.pump.close();assertTrue(r.pump.isDone());if(when==When.CLOSED_TWICE){
                    String afterFirstClose=r.state();int effectsAfterFirst=r.effects.size();int dismissedAfterFirst=r.ui.dismissed;
                    r.pump.close();
                    assertEquals(afterFirstClose,r.state(),"repeated close must preserve business state");
                    assertEquals(effectsAfterFirst,r.effects.size(),"repeated close must have no transport/UI/log effects");
                    assertEquals(dismissedAfterFirst,r.ui.dismissed,"repeated close must not dismiss again");
                }}
                if(when==When.NEW_SESSION){
                    next=r.host?TestSessions.activeHostSession():TestSessions.activeGuestSession();
                    newer=r.newPump(next);newerBefore=businessState(newer,next,r.net)+":"+newer.isDone();
                }
                String before=r.state();int effects=r.effects.size();old.optionSelected("delayed",option);
                String after=r.state();List<String> delta=List.copyOf(r.effects.subList(effects,r.effects.size()));
                boolean changed=!before.equals(after)||!delta.isEmpty();
                boolean live=when==When.OPEN&&switch(action){
                    case START,OVERRIDE->r.pump.lobbyRosterForTest().countdownActive();
                    case CANCEL_COUNTDOWN,GUEST_CANCEL_COUNTDOWN->!r.pump.lobbyRosterForTest().countdownActive();
                    case READY_ON->(boolean)OwnedState.get(r.pump,"guestReadyRequested");
                    case READY_OFF->!(boolean)OwnedState.get(r.pump,"guestReadyRequested");
                    case JOIN_CANCEL->!r.net.connected&&(boolean)OwnedState.get(r.pump,"guestJoinCancelled");
                };
                boolean intact=newer==null||Objects.equals(newerBefore,businessState(newer,next,r.net)+":"+newer.isDone());
                return new Outcome(changed,live,r.net.connected,intact,new JSONArray().put(action.name()).put(when.name()).put(before).put(after).put(new JSONArray(delta)).put(r.net.connected).put(intact));
            }finally{if(newer!=null)newer.close();}
        }
    }

    private static final class Rig implements AutoCloseable {
        final List<String> effects=new ArrayList<>();final Net net;final CoopSessionState session;final CoopNetPump pump;
        final boolean host;final NativeDialog ui=new NativeDialog(effects);final InteractionDialogPlugin plugin;final Object option;
        final AppenderSkeleton logger;
        Rig(Action action)throws Throwable{
            Global.setSettings(ApiProxies.whiteSettings());Global.setSector(null);CoopSessionIntelFeed.uninstall();
            host=action==Action.START||action==Action.CANCEL_COUNTDOWN||action==Action.OVERRIDE;
            net=new Net(host?CoopConnectionRole.HOST:CoopConnectionRole.GUEST,effects);
            if(action==Action.JOIN_CANCEL){session=new CoopSessionState(TestSessions.sequencedIds("guest-player"));session.startGuest("Guest");}
            else session=host?TestSessions.activeHostSession():TestSessions.activeGuestSession();
            pump=newPump(session);
            var roster=pump.lobbyRosterForTest();roster.open(1000);roster.setHost("host-player","Host",1000);
            assertTrue(roster.admit("guest-player","Guest",1000));roster.setPhase("guest-player",CoopJoinPhase.SNAPSHOT_APPLIED,1000);
            if(host){
                roster.setReady("guest-player",action!=Action.OVERRIDE,1000);
                if(action==Action.CANCEL_COUNTDOWN)assertTrue(roster.startCountdown(1000));
            }else{
                if(action!=Action.JOIN_CANCEL)OwnedState.set(pump,"latestTimeSnapshot",new CoopTimeLock.TimeSnapshot(true,false,100,1,1000,""));
                if(action==Action.READY_OFF||action==Action.GUEST_CANCEL_COUNTDOWN)pump.lobbyReadyToggleForTest(true);
                if(action==Action.GUEST_CANCEL_COUNTDOWN){roster.setReady("guest-player",true,1000);assertTrue(roster.startCountdown(1000));OwnedState.set(pump,"lastSentJoinPhase",CoopJoinPhase.READY);OwnedState.set(pump,"lastSentReady",Boolean.TRUE);}
            }
            if(action==Action.JOIN_CANCEL){
                OwnedState.invoke(pump,"requestConnectingDialog",new Class<?>[]{CoopConnectingDialog.Failure.class},(Object)null);
                plugin=(InteractionDialogPlugin)OwnedState.get(pump,"connectingDialog");
            }else{
                OwnedState.invoke(pump,"requestLobbyDialog",new Class<?>[]{});
                plugin=(InteractionDialogPlugin)OwnedState.get(pump,"lobbyDialog");
            }
            assertNotNull(plugin);plugin.init(ui.dialog);
            if(action==Action.OVERRIDE)plugin.optionSelected("override",ui.option("无视加入者未准备，仍然开始"));
            option=ui.option(switch(action){case START->"开始联机";case CANCEL_COUNTDOWN,GUEST_CANCEL_COUNTDOWN->"取消倒计时";case OVERRIDE->"确认强制开始";case READY_ON->"准备就绪";case READY_OFF->"尚未准备";case JOIN_CANCEL->"取消";});
            logger=new AppenderSkeleton(){protected void append(LoggingEvent e){effects.add("log:"+e.getLevel()+":"+e.getRenderedMessage());}public void close(){}public boolean requiresLayout(){return false;}};
            Logger.getLogger(CoopNetPump.class).addAppender(logger);effects.clear();
        }
        CoopNetPump newPump(CoopSessionState state){return new CoopNetPump(net,state,()->1000L,()->new CoopHandshakeManifest("game","coop","commit",List.of()),()->false);}
        String state(){return businessState(pump,session,net);}
        public void close(){Logger.getLogger(CoopNetPump.class).removeAppender(logger);pump.close();net.shutdown();Global.setSector(null);CoopSessionIntelFeed.uninstall();}
    }
    private static String businessState(CoopNetPump pump,CoopSessionState state,Net net){
        JSONArray rows=new JSONArray();for(var row:pump.lobbyRosterForTest().rows())rows.put(new JSONArray().put(row.playerId()).put(row.phase().name()).put(row.ready()).put(row.reason()));
        return new JSONArray().put(session(state)).put(rows).put(pump.lobbyRosterForTest().countdownActive())
                .put(OwnedState.get(pump,"lobbyStartAnyway")).put(OwnedState.get(pump,"guestReadyRequested"))
                .put(OwnedState.get(pump,"guestJoinCancelled")).put(nullable(OwnedState.get(pump,"lastSentJoinPhase")))
                .put(nullable(OwnedState.get(pump,"lastSentReady"))).put(net.connected).put(net.stopReconnectingReasons.size())
                .put(OwnedState.get(pump,"lobbyDialog")!=null).put(OwnedState.get(pump,"connectingDialog")!=null)
                .put(((CoopDialogController)OwnedState.get(pump,"lobbyDialogs")).isRequested())
                .put(((CoopDialogController)OwnedState.get(pump,"connectingDialogs")).isRequested()).toString();
    }
    private static Object nullable(Object value){return value==null?JSONObject.NULL:value instanceof Enum<?> e?e.name():value;}
    private static String session(CoopSessionState s){return new JSONArray().put(s.connectionState().name()).put(s.sessionId()==null?JSONObject.NULL:s.sessionId()).put(s.lobbyReleased()).put(s.peerRegistry().size()).toString();}
    private static final class Net extends RecordingNetService {
        final List<String> effects;
        Net(CoopConnectionRole role,List<String> effects){super(role);this.effects=effects;}
        @Override public void send(CoopMessages.Message message){effects.add("send:"+CoopMessages.encode(message));super.send(message);}
        @Override public void flushOutbound(){effects.add("flush");super.flushOutbound();}
        @Override public void stopReconnecting(String reason){effects.add("stop:"+reason);super.stopReconnecting(reason);}
    }
    private static final class NativeDialog {
        final List<String> effects;final Map<String,Object> options=new LinkedHashMap<>();final Map<Object,Boolean> enabled=new HashMap<>();
        final InteractionDialogAPI dialog;int dismissed;Runnable duringDismiss;
        NativeDialog(List<String> effects){
            this.effects=effects;
            OptionPanelAPI panel=api(OptionPanelAPI.class,(method,args)->{
                if(method.equals("clearOptions")){options.clear();enabled.clear();effects.add("options.clear");}
                else if(method.equals("addOption")){options.put((String)args[0],args[1]);effects.add("options.add:"+args[0]);}
                else if(method.equals("setEnabled"))enabled.put(args[0],(Boolean)args[1]);return null;
            });
            TextPanelAPI text=api(TextPanelAPI.class,(method,args)->{if(method.equals("clear")||method.equals("addPara"))effects.add("text:"+method);return null;});
            dialog=api(InteractionDialogAPI.class,(method,args)->{
                if(method.equals("getOptionPanel"))return panel;if(method.equals("getTextPanel"))return text;
                if(method.equals("dismiss")){dismissed++;effects.add("ui.dismiss");if(duringDismiss!=null){var action=duringDismiss;duringDismiss=null;action.run();}}return null;
            });
        }
        Object option(String text){Object data=options.get(text);assertNotNull(data,"real dialog must render option "+text+"; got "+options.keySet());assertNotEquals(Boolean.FALSE,enabled.get(data),"real option must be enabled");return data;}
    }
    @FunctionalInterface private interface NativeCall{Object call(String method,Object[] args);}
    @SuppressWarnings("unchecked") private static <T>T api(Class<T> type,NativeCall call){
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,args)->{
            if(m.getDeclaringClass()==Object.class)return switch(m.getName()){case "equals"->p==args[0];case "hashCode"->System.identityHashCode(p);default->type.getSimpleName();};
            Object value=call.call(m.getName(),args==null?new Object[]{}:args);if(value!=null)return value;
            if(!m.getReturnType().isPrimitive()||m.getReturnType()==void.class)return null;
            if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==int.class)return 0;if(m.getReturnType()==float.class)return 0f;if(m.getReturnType()==long.class)return 0L;if(m.getReturnType()==double.class)return 0d;return null;
        });
    }
}
