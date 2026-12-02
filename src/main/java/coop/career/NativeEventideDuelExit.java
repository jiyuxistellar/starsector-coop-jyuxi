package coop.career;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.SwordOfEventide;
import coop.compat.CoopNativeOptionConfirmation;
import coop.net.CoopJson;

import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Relays only the original final shuttle departure after the duel was declined. */
final class NativeEventideDuelExit {
    static final String CHOICE = "LEAVE_EVENTIDE_DUEL";
    static final String OPTION = "soe_duelPrepLeaveEnd";
    static final String LABEL = "拒绝决斗并离场";
    private final SectorAPI sector;
    private final Map<String, String> choices;

    NativeEventideDuelExit(SectorAPI sector) {
        this.sector = sector;
        choices = CareerBoard.table(sector.getPersistentData(), "eventideDuelExit");
    }

    private boolean registered(String id, SwordOfEventide mission) {
        return sector.getPersistentData().get(NativeCareerMissions.REFERENCES) instanceof Map<?, ?> references
                && references.get(id) == mission;
    }

    boolean permits(String id, SwordOfEventide mission, String player, InteractionDialogAPI dialog) {
        var global = sector.getMemoryWithoutUpdate();
        if (global == null || global.get(NativeEventideInvitation.REF) != mission
                || !global.getBoolean("$soe_inProgress") || global.getBoolean(NativeEventideInvitation.COMPLETE)
                || !SwordOfEventide.SOE_STATE_PRE_DUEL.equals(global.get(SwordOfEventide.SOE_MUSIC_STATE))
                || mission.getCurrentStage() != SwordOfEventide.Stage.GO_TO_EVENTIDE || mission.isEnding() || mission.isEnded()
                || choices.containsKey(id) || !registered(id, mission)
                || !(sector.getPersistentData().get(NativeCareerMissions.OWNERS) instanceof Map<?, ?> owners)
                || !player.equals(owners.get(id)) || dialog == null || !(dialog.getPlugin() instanceof RuleBasedDialog)) return false;
        var ui = sector.getCampaignUI();
        if (ui == null || ui.getCurrentInteractionDialog() != dialog) return false;
        var market = NativeEventideInvitation.destination(sector, mission);
        var target = dialog.getInteractionTarget();
        var options = dialog.getOptionPanel();
        return market != null && target != null && target.getMarket() == market && options != null
                && options.hasOption(OPTION) && CoopNativeOptionConfirmation.canRelay(options, OPTION);
    }

    boolean begin(String id, SwordOfEventide mission, String player, InteractionDialogAPI dialog) {
        if (!permits(id, mission, player, dialog) || choices.size() >= 4096) return false;
        choices.put(id, json(Map.of("actor", player, "state", "PENDING")));
        dialog.getPlugin().optionSelected(LABEL, OPTION);
        reconcile(id, mission);
        return true;
    }

    void reconcile(String id, SwordOfEventide mission) {
        var saved = saved(id);
        if (saved == null || !"PENDING".equals(saved.get("state")) || !registered(id, mission)) return;
        var global = sector.getMemoryWithoutUpdate();
        // Winning and losing use the same terminal stage, but both fire postDuel before it.
        if (global != null && SwordOfEventide.SOE_STATE_PRE_DUEL.equals(global.get(SwordOfEventide.SOE_MUSIC_STATE))
                && NativeEventideInvitation.completed(mission)) {
            choices.put(id, json(Map.of("actor", saved.get("actor"), "state", "COMPLETE")));
        }
    }

    private Map<String, Object> saved(String id) {
        String raw = choices.get(id);
        return raw == null ? null : CoopJson.parseObject(raw);
    }

    boolean pending(String id) {
        var saved = saved(id);
        return saved != null && "PENDING".equals(saved.get("state"));
    }

    boolean locksOwner(String id, SwordOfEventide mission) {
        if (pending(id)) return true;
        var global = sector.getMemoryWithoutUpdate();
        if (global == null || global.get(NativeEventideInvitation.REF) != mission
                || !sector.hasTransientScript(SwordOfEventide.SOEMusicPlayer.class)) return false;
        Object phase = global.get(SwordOfEventide.SOE_MUSIC_STATE);
        return SwordOfEventide.SOE_STATE_DUEL.equals(phase) || SwordOfEventide.SOE_STATE_POST_DUEL.equals(phase);
    }

    String note(String id) {
        var saved = saved(id);
        if (saved == null) return "";
        return "COMPLETE".equals(saved.get("state")) ? "已确认从原生决斗离场" : "已提交离场，等待原生结果核对";
    }
}
