package coop.combat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** A separate mandatory consent choice. Escape always declines; failures never start combat. */
final class CoopBattleJoinDialog implements InteractionDialogPlugin {
    static final String JOIN = "加入战斗", DECLINE = "不加入，留在大地图";
    private final String player, enemy;
    private final Runnable accept, decline;
    private final BooleanSupplier current;
    private InteractionDialogAPI dialog;
    private boolean handled;
    CoopBattleJoinDialog(String player, String enemy, Runnable accept, Runnable decline, BooleanSupplier current) {
        this.player=player; this.enemy=enemy; this.accept=accept; this.decline=decline; this.current=current;
    }
    @Override public void init(InteractionDialogAPI dialog) {
        this.dialog=dialog;
        dialog.getTextPanel().addPara(player + " 邀请你加入战斗。敌方：" + enemy);
        dialog.getTextPanel().addPara("选择加入立即向对方确认，再打开遭遇界面准备出战；拒绝或按 Escape 不会将你拉入战斗。");
        dialog.getOptionPanel().clearOptions();
        dialog.getOptionPanel().addOption(JOIN,JOIN); dialog.getOptionPanel().addOption(DECLINE,DECLINE);
        dialog.setOptionOnEscape(DECLINE,DECLINE);
    }
    @Override public void optionSelected(String text,Object data) {
        if (handled) return;
        if (!JOIN.equals(data) && !DECLINE.equals(data)) return;
        boolean valid=current.getAsBoolean();
        handled=true; dialog.dismiss();
        if(!valid)return;
        if (JOIN.equals(data)) accept.run(); else decline.run();
    }
    @Override public void advance(float amount) {
        if (!handled && !current.getAsBoolean()) { handled=true; dialog.dismiss(); }
    }
    @Override public void optionMousedOver(String text,Object data) { }
    @Override public void backFromEngagement(EngagementResultAPI result) { }
    @Override public Object getContext() { return null; }
    @Override public Map<String,MemoryAPI> getMemoryMap() { return Map.of(); }
}
