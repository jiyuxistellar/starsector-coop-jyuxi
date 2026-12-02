package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import coop.ui.CoopReconnectDialogPlugin;
import java.lang.reflect.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Invalid post-close UI callbacks are tested separately from unchanged valid 110 protocol traces. */
class CoopRecoveryClosedUi311Test {
    @BeforeEach void setup(){Global.setSettings(ApiProxies.whiteSettings());Global.setSector(null);}
    @AfterEach void cleanup(){Global.setSector(null);coop.ui.CoopSessionIntelFeed.uninstall();coop.fleet.CoopGuestMirrorHandle.clear();}
    @TestFactory Stream<DynamicTest> retainedDialogsCannotActAfterClose(){
        var tests=new ArrayList<DynamicTest>();
        for(var role:List.of(CoopConnectionRole.HOST,CoopConnectionRole.GUEST))for(String action:List.of("wait","end","advance","init")){
            tests.add(DynamicTest.dynamicTest(role+"-"+action,()->{
                try(var r=new CoopRecoveryEquivalence311Test.Rig(role,2)){
                    r.begin();CoopRecoveryEquivalence311Test.invoke(r.pump,"bufferDuringGrace",CoopRecoveryEquivalence311Test.delta(40),1L);
                    var controller=r.pump.coopDialogsForBridge().get(0);var plugin=(CoopReconnectDialogPlugin)controller.pending();assertNotNull(plugin);
                    var oldUi=new Ui();plugin.init(oldUi.api);assertEquals(2,oldUi.optionIds.size());
                    r.pump.close();assertTrue(r.reconnect().active());assertTrue(r.pump.pauseCoordinatorForBridge().reconnectHold());assertEquals(1,r.pump.graceBufferedPendingForTest());
                    String before=r.output().toString();var oldCalls=List.copyOf(oldUi.calls);var nextUi=new Ui();
                    switch(action){
                        case "wait"->plugin.optionSelected("wait",oldUi.optionIds.get(0));
                        case "end"->plugin.optionSelected("end",oldUi.optionIds.get(1));
                        case "advance"->plugin.advance(.1f);
                        case "init"->plugin.init(nextUi.api);
                        default->throw new AssertionError(action);
                    }
                    assertAll(()->assertEquals(before,assertOutput(r),"no clock, transport, session, held queue or pause work after close"),
                        ()->assertEquals(oldCalls,oldUi.calls,"the retained dialog must not redraw or dismiss its old native window"),
                        ()->assertTrue(nextUi.calls.isEmpty(),"late init must not attach/render a new native window"));
                }catch(Throwable t){if(t instanceof Exception e)throw e;if(t instanceof Error e)throw e;throw new AssertionError(t);}
            }));
        }
        return tests.stream();
    }
    static String assertOutput(CoopRecoveryEquivalence311Test.Rig r){try{return r.output().toString();}catch(Throwable t){throw new AssertionError(t);}}
    static final class Ui {
        final List<String> calls=new ArrayList<>();final List<Object> optionIds=new ArrayList<>();
        final OptionPanelAPI options=make(OptionPanelAPI.class,"options");
        final TextPanelAPI text=make(TextPanelAPI.class,"text");
        final InteractionDialogAPI api=make(InteractionDialogAPI.class,"dialog");
        @SuppressWarnings("unchecked") <T>T make(Class<T> type,String label){
            return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(proxy,method,args)->{
                switch(method.getName()){
                    case "equals":return proxy==args[0];case "hashCode":return System.identityHashCode(proxy);case "toString":return label;
                    case "getOptionPanel":calls.add(label+".getOptionPanel");return options;
                    case "getTextPanel":calls.add(label+".getTextPanel");return text;
                    case "addOption":calls.add(label+".addOption:"+args[0]);optionIds.add(args[1]);return null;
                    default:calls.add(label+"."+method.getName());return ProxyDefaults.defaultValue(method.getReturnType());
                }
            });
        }
    }
}
