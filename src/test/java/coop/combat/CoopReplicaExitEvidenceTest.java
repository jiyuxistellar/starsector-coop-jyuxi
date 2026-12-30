package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.input.Keyboard.*;

/** Original committed replica after grace. F31's deployment and F32's non-deployment
 * do not establish whether command/dialog layers remain. Exercise each separately. */
class CoopReplicaExitEvidenceTest {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    CombatEngineAPI prior;
    @BeforeEach void setup(){prior=Global.getCombatEngine();settings.setup();}
    @AfterEach void restore(){Global.setCombatEngine(prior);settings.reset();}

    private static InputEventAPI edge(int key){
        var blocked=new AtomicBoolean();
        return api(InputEventAPI.class,(m,a)->switch(m){
            case "isConsumed"->blocked.get();
            case "consume"->{blocked.set(true);yield null;}
            case "isUnmodified"->true;
            case "isMouseDownEvent"->key==0;
            case "isKeyDownEvent"->key!=0;
            case "getEventValue"->key;
            default->null;
        });
    }

    @ParameterizedTest @ValueSource(strings={"F31","F32-open","F32-dialog","F32-command","F32-switch"})
    void expiredReplicaNeverTellsAPlayerToPressABlockedReturnKey(String cut)throws Exception{
        try(var r=new Rig(2);var view=new CoopInvitationLifecycle293Test.View(r.a,r)){
            view.show();
            var sid=r.a.session.sessionId();var me=r.a.id();
            var battle=CoopBattleIdentity.createId(sid,r.h.id(),cut.equals("F31")?1152:2277);
            var round=CoopCombatPause280Test.activate(view.bridge,r.a.session,r.h.id(),Set.of(me),battle);
            var original=((FleetEncounterContextPlugin)view.menu.getContext()).getBattle();
            var state=new AtomicReference<>(GameState.COMBAT);
            var settings=Global.getSettings();var type=SettingsAPI.class;
            Global.setSettings(type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),
                    new Class<?>[]{type},(p,m,a)->m.getName().equals("getCurrentState")?state.get():m.invoke(settings,a))));
            var ended=new AtomicInteger();var paused=new AtomicBoolean();
            var hints=new ArrayList<String>();var data=new HashMap<String,Object>();
            var mode=new AtomicReference<>(cut);
            var ui=api(CombatUIAPI.class,(m,a)->switch(m){
                case "isShowingDeploymentDialog"->mode.get().equals("F31");
                case "isShowingCommandUI"->mode.get().equals("F32-command");
                case "addMessage"->{hints.add(Arrays.deepToString(a));yield null;}
                default->null;
            });
            var engine=api(CombatEngineAPI.class,(m,a)->switch(m){
                case "isInCampaign"->true;
                case "isCombatOver"->ended.get()>0;
                case "isUIShowingDialog"->mode.get().equals("F32-dialog");
                case "getCombatUI"->ui;
                case "getCustomData"->data;
                case "getShips"->List.of();
                case "setPaused"->{paused.set((boolean)a[0]);yield null;}
                case "isPaused"->paused.get();
                case "endCombat"->{assertNull(a[1]);ended.incrementAndGet();yield null;}
                default->null;
            });
            Global.setCombatEngine(engine);
            set(view.bridge,"localBattleId",battle);
            set(view.bridge,"deploymentEntryEngine",engine);
            set(view.bridge,"deploymentEntrySession",sid);
            set(view.bridge,"deploymentEntryOwner",me);
            set(view.bridge,"deploymentEntryBattle",battle);
            set(view.bridge,"deploymentEntryNativeBattle",original);
            call(view.bridge,"rememberCommittedScene",new Class<?>[]{CombatEngineAPI.class,String.class},engine,me);
            assertEquals(CoopBattleTransition.Phase.ACTIVE,round.phase());
            r.a.net.online=false;r.a.session.reset();
            for(int i=0;i<120;i++){
                r.now.addAndGet(1100);
                if(i==30 && cut.equals("F32-switch"))mode.set("F32-dialog");
                view.bridge.captureCombatInputEvents(engine,List.of());
            }
            var cancelled=get(view.bridge,"cancelledDelegatedScene");
            assertNotNull(cancelled);
            assertEquals(false,get(cancelled,"returned"));
            assertEquals(true,get(cancelled,"authorityExpired"));
            assertEquals(1,ended.get());
            var click=edge(0);var tab=edge(KEY_TAB);var esc=edge(KEY_ESCAPE);
            var deploy=edge(KEY_G);var click2=edge(0);
            view.bridge.captureCombatInputEvents(engine,List.of(click,click2,tab,esc,deploy));
            boolean overlay=cut.equals("F31")||cut.endsWith("command");
            boolean modal=mode.get().equals("F32-dialog");
            assertTrue(click.isConsumed()&&click2.isConsumed()&&deploy.isConsumed());
            assertEquals(overlay,paused.get());
            assertEquals(!overlay,esc.isConsumed());
            assertEquals(overlay||modal,tab.isConsumed());
            assertFalse(hints.isEmpty());
            System.out.println("EXPIRED REPLICA path="+cut+" overlay="+overlay+" dialog="+modal+" requested="+ended.get()
                    +" TabPass="+!tab.isConsumed()+" EscPass="+!esc.isConsumed()+" hints="+hints);
            var hint=hints.get(hints.size()-1);
            if(modal)assertFalse(hint.contains("Tab"),"do not offer a blocked tab key");
            if(overlay)assertTrue(hint.contains("Esc"));
            assertEquals(false,get(cancelled,"returned"));
            int visible=hints.size();
            mode.set("F32-open");
            var legal=edge(KEY_TAB);
            view.bridge.captureCombatInputEvents(engine,List.of(legal));
            assertFalse(legal.isConsumed());
            if(modal||overlay)assertEquals(visible+1,hints.size());
            assertTrue(hints.get(hints.size()-1).contains("Tab"));
            assertEquals(false,get(cancelled,"returned"));
            assertEquals(1,ended.get());
            state.set(GameState.CAMPAIGN);Global.setCombatEngine(null);
            assertTrue(view.bridge.onSharedGuestSettlement(view.dialog,api(EngagementResultAPI.class,(m,a)->null)));
            assertEquals(true,get(cancelled,"returned"));
            assertFalse(view.showing.get());
            assertNull(get(view.bridge,"pendingResult"));
            assertEquals(1,ended.get());
        }
    }
}
