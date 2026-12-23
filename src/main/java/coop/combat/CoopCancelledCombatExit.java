package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.combat.CombatEngineAPI;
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
    private boolean lastPanel;
    private boolean lastOver;

    boolean request(CombatEngineAPI engine) {
        if (engine==null || engine!=Global.getCombatEngine() || Global.getCurrentState()!=GameState.COMBAT
                || !engine.isInCampaign() || (requested!=null && requested!=engine)) return false;
        var ui=engine.getCombatUI();
        if (ui==null) return false;
        boolean first=requested==null;
        boolean panel=ui.isShowingDeploymentDialog();
        boolean over=engine.isCombatOver();
        if (first || lastPanel!=panel || lastOver!=over) {
            requested=engine;
            lastPanel=panel;
            lastOver=over;
            coop.util.CoopLog.info(getClass(),"Coop cancelled scene native panel="+panel+" over="+over);
            if (panel || over) ui.addMessage(0,panel
                    ? "本场操作已结束。按 Esc 取消部署，待战场结束后按 Tab 返回。"
                    : "本场操作已结束。按 Tab 返回战役。");
        }
        return first;
    }

    boolean permits(CombatEngineAPI engine, int key) {
        if (engine==null || engine!=requested || engine!=Global.getCombatEngine()
                || Global.getCurrentState()!=GameState.COMBAT || !engine.isInCampaign()) return false;
        var ui=engine.getCombatUI();
        if (ui==null) return false;
        return returnKey(ui.isShowingDeploymentDialog(), engine.isCombatOver(),engine.isUIShowingDialog(),
                ui.isShowingCommandUI(),key);
    }

    static boolean returnKey(boolean deployment, boolean over, boolean dialog, boolean command, int key) {
        if (deployment || command) return key==KEY_ESCAPE;
        return over && !dialog && key==KEY_TAB;
    }
}
