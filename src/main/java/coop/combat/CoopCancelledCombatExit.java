package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatUIAPI;
import static org.lwjgl.input.Keyboard.KEY_ESCAPE;
import static org.lwjgl.input.Keyboard.KEY_TAB;

/**
 * RC8 keeps the native deployment panel above the endCombat fader. Leave
 * its cancel action accessible without granting deployment or ship input.
 * endCombat is submitted by the bridge exactly once. Only the original
 * BattleAPI campaign callback may confirm that the scene has returned.
 */
final class CoopCancelledCombatExit {
    private CombatEngineAPI requested;
    private boolean lastPanel, lastCommand, messageFailed;
    private boolean lastOver, lastModal;
    private String round;
    private int observedEdges;

    boolean request(CombatEngineAPI engine) {
        if(engine==null || engine!=Global.getCombatEngine())return false;
        var ui=engine.getCombatUI();
        return ui!=null && request(engine,"",ui,ui.isShowingDeploymentDialog(),ui.isShowingCommandUI());
    }
    boolean request(CombatEngineAPI engine,String battle,CombatUIAPI ui,boolean panel,boolean command) {
        if (engine==null || engine!=Global.getCombatEngine() || Global.getCurrentState()!=GameState.COMBAT
                || !engine.isInCampaign() || (requested!=null && requested!=engine) || ui==null) return false;
        boolean first=requested==null;
        boolean over=engine.isCombatOver();
        // An unrelated modal can block Tab even with deployment and command
        // both clear. Re-evaluate on each frame so a brief dialog cannot leave
        // either a stale key prompt or a stale waiting message.
        boolean modal=over && !panel && !command && engine.isUIShowingDialog();
        // The bridge owns the pause. A control lock is per frame even if
        // the native engine already paused itself for deployment.
        if(panel || command)ui.setDisablePlayerShipControlOneFrame(true);
        if (first || messageFailed || lastPanel!=panel || lastCommand!=command || lastOver!=over || lastModal!=modal) {
            requested=engine;
            round=battle;
            lastModal=modal;
            lastPanel=panel;
            lastCommand=command;
            lastOver=over;
            if (!messageFailed) coop.util.CoopLog.info(getClass(),"Coop cancelled scene native panel="+panel
                    +" over="+over+" command="+command+" blockingDialog="+modal+" awaiting original campaign return");
            try {
                if (panel || command || over) ui.addMessage(0,panel
                        ? "本场操作已结束。按 Esc 取消部署，待战场结束后按 Tab 返回。"
                        : command ? "本场操作已结束。按 Esc 退出指挥页，待战场结束后按 Tab 返回。"
                        : modal ? "本场操作已结束。原生对话仍在显示，请等待返回提示，勿重复下达命令。"
                        : "本场操作已结束。按 Tab 返回战役。");
                messageFailed=false;
            } catch (RuntimeException | LinkageError detached) {
                if (!messageFailed) coop.util.CoopLog.warn(getClass(),
                        "Cancelled scene hint unavailable. Retrying on the original engine.",detached);
                messageFailed=true;
            }
        }
        return first;
    }

    boolean permits(CombatEngineAPI engine, int key) {
        if (engine==null || engine!=requested || engine!=Global.getCombatEngine()
                || Global.getCurrentState()!=GameState.COMBAT || !engine.isInCampaign()) return false;
        var ui=engine.getCombatUI();
        if (ui==null) return false;
        boolean panel=ui.isShowingDeploymentDialog(), over=engine.isCombatOver();
        boolean dialog=engine.isUIShowingDialog(), command=ui.isShowingCommandUI();
        boolean allow=returnKey(panel,over,dialog,command,key);
        if ((key==KEY_ESCAPE || key==KEY_TAB) && observedEdges<24 && Boolean.getBoolean("coop.cutAudit")) {
            int edge=++observedEdges;
            coop.util.CoopCutTrace.change("cancelled-key",round,
                    ()->"edge="+edge+" key="+(key==KEY_ESCAPE?"Esc":"Tab")+" allow="+allow
                            +" deployment="+panel+" command="+command+" dialog="+dialog+" over="+over);
        }
        return allow;
    }

    static boolean returnKey(boolean deployment, boolean over, boolean dialog, boolean command, int key) {
        if (deployment || command) return key==KEY_ESCAPE;
        return over && !dialog && key==KEY_TAB;
    }
}
