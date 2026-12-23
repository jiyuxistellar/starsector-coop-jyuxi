package coop.compat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.impl.campaign.rulecmd.SetStoryOption;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.compat.CoopNativeOptionConfirmation290Test.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

public class CoopForceSourceTest {
    @Test void rc8StoryDelegationWithEngineDebitAndHeadlessUiTeardown() throws Exception {
        debit(new AtomicInteger(4),null);
    }
    public static void debit(AtomicInteger count,CoopStoryConfirmation.Observer proof) throws Exception {
        exercise(count,proof,true);
    }
    @Test void missingOrInterruptedWitnessDoesNotSpendOrInvokeDelegate() throws Exception {
        for(boolean fail:new boolean[]{true,false})exercise(new AtomicInteger(20),new CoopStoryConfirmation.Observer(){
            public boolean allowed(){return true;}
            public String before(){if(fail)throw new IllegalStateException("interrupted");return "";}
            public void after(String op){fail("must not dispatch");}
        },false);
    }
    static void exercise(AtomicInteger count,CoopStoryConfirmation.Observer proof,boolean ok) throws Exception {
        int initial=count.get();
        var settings=Global.getSettings();var old=Global.getSector();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());

            var events=new ArrayList<String>();
            var stats=api(MutableCharacterStatsAPI.class,(m,a)->{
                if (m.equals("spendStoryPoints")) {events.add("native-"+a[0]); count.addAndGet(-(Integer)a[0]);}
                return null;
            });
            Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerStats")?stats:null));
            Object force=option(OptionId.FORCE_ENGAGE);
            var panel=(OptionPanelAPI)allocate(Class.forName("com.fs.starfarer.ui.newui.OoOO"));
            // The supplied Linux RC8 runtime uses a different field name than the PC fixture.
            var rows=new LinkedHashMap<Object,Object>();
            var nativeButton=allocate(Class.forName("com.fs.starfarer.ui.n"));
            rows.put(nativeButton,force);
            field(panel,"ØÒØO00",rows);
            var actual=CoopNativeOptionConfirmation.nativeButton(panel,OptionId.FORCE_ENGAGE);
            assertSame(nativeButton,actual);
            var held=new CoopStoryConfirmation.HeldChoice();
            // Actual RC8 row, no active display. Set only the headless UI fixture's state field.
            java.util.function.Consumer<Boolean> enabled=v->field(nativeButton,"Object.String$null",v);
            enabled.accept(true);
            held.update(actual,false,false,enabled);
            assertFalse(actual.isEnabled());
            held.update(CoopNativeOptionConfirmation.nativeButton(panel,OptionId.FORCE_ENGAGE),true,false,enabled);
            assertTrue(actual.isEnabled());
            var params=new SetStoryOption.StoryOptionParams(OptionId.FORCE_ENGAGE,1,"forceBattle","combat","force");
            var nativeDelegate=new SetStoryOption.BaseOptionStoryPointActionDelegate(null,params);
            panel.addOptionConfirmation(OptionId.FORCE_ENGAGE,nativeDelegate);
            panel.setStoryOptionParams(OptionId.FORCE_ENGAGE,params,nativeDelegate);
            assertSame(nativeDelegate,CoopNativeOptionConfirmation.currentStory(panel,OptionId.FORCE_ENGAGE));
            var observer=new CoopStoryConfirmation.Observer() {
                public boolean allowed(){return proof==null || proof.allowed();}
                public String before(){events.add("pre-"+count.get());return proof==null?"request":proof.before();}
                public void after(String op){if(proof==null)assertEquals("request",op);else proof.after(op);events.add("confirmed-"+count.get());}
            };
            CoopStoryConfirmation.install(panel,observer);
            var bound=CoopNativeOptionConfirmation.currentStory(panel,OptionId.FORCE_ENGAGE);
            assertInstanceOf(CoopStoryConfirmation.class,bound);
            assertEquals(1,bound.getRequiredStoryPoints());assertEquals("force",bound.getLogText());
            assertFalse(CoopNativeOptionConfirmation.canRelay(panel,OptionId.FORCE_ENGAGE));
            var ui=allocate(Class.forName("com.fs.starfarer.coreui.oOOO"));
            field(ui,"ÔÔo000",bound);
            try {
                ui.getClass().getMethod("dismiss",int.class).invoke(ui,0);
            } catch(java.lang.reflect.InvocationTargetException headless) {
                // Only the unrelated, unconstructed native fader is absent, after both hooks.
                assertInstanceOf(NullPointerException.class,headless.getCause());
                var top=headless.getCause().getStackTrace()[0];
                assertEquals("com.fs.starfarer.ui.impl.E",top.getClassName());
                assertEquals("dismiss",top.getMethodName());
            }
            bound.confirm();
            if(!ok) {
                assertEquals(0,bound.getRequiredStoryPoints());
                assertEquals(0f,bound.getBonusXPFraction());
                assertEquals(List.of("pre-"+initial,"native-0"),events);
                assertEquals(initial,count.get());
                System.out.println("D11 RC8 refused "+events);
                return;
            }
            bound.preConfirm();assertEquals(0,bound.getRequiredStoryPoints());
            bound.confirm();
            assertEquals(List.of("pre-"+initial,"native-1","confirmed-"+(initial-1)),events);
            assertEquals(initial-1,count.get());
            System.out.println("R02 SOURCE RC8 dismiss, controlled stats, native UI frame absent "+events);
        } finally {Global.setSector(old);Global.setSettings(settings);}
    }
}
