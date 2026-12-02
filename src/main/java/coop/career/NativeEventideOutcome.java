package coop.career;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.SwordOfEventide;
import coop.net.CoopJson;

import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Records original local duel results and reads back, but never applies, their stock award. */
final class NativeEventideOutcome {
    private enum Outcome {
        WIN("soe_fightWinPrevail", "$soe_wonDuel", "原生决斗胜利"),
        LOSS("soe_fightLoseLeave", "$soe_lostDuel", "原生决斗落败");

        final String option;
        final String flag;
        final String label;
        Outcome(String option, String flag, String label) { this.option = option; this.flag = flag; this.label = label; }

        static Outcome fromOption(String option) {
            for (var outcome : values()) if (outcome.option.equals(option)) return outcome;
            return null;
        }
    }

    private enum Status { PENDING, RESULT, AWARD }

    private record Receipt(String actor, Outcome outcome, int pointsBefore, Status status) {
        String wire() {
            return json(Map.of("actor", actor, "outcome", outcome.name(), "pointsBefore", pointsBefore, "status", status.name()));
        }
        Receipt withStatus(Status status) { return new Receipt(actor, outcome, pointsBefore, status); }
    }

    private record Window(String id, SwordOfEventide mission, InteractionDialogAPI dialog,
                          RuleBasedDialog plugin, MemoryAPI selectedOptionMemory) { }

    private final SectorAPI sector;
    private final String host;
    private final Map<String, String> receipts;
    private Window callback;

    NativeEventideOutcome(SectorAPI sector, String host) {
        this.sector = sector;
        this.host = host;
        receipts = CareerBoard.table(sector.getPersistentData(), "eventideNativeOutcome");
    }

    static boolean isTerminalInput(String option) { return Outcome.fromOption(option) != null; }

    boolean prepare(String id, SwordOfEventide mission, String owner, InteractionDialogAPI dialog, String option) {
        var outcome = Outcome.fromOption(option);
        if (outcome == null || !host.equals(owner) || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                || !postDuel() || mission.getCurrentStage() != SwordOfEventide.Stage.GO_TO_EVENTIDE
                || mission.isEnding() || mission.isEnded() || !current(dialog)
                || !(dialog.getPlugin() instanceof RuleBasedDialog plugin) || !hasPlayerResult(outcome)) return false;
        var global = sector.getMemoryWithoutUpdate();
        var market = NativeEventideInvitation.destination(sector, mission);
        var target = dialog.getInteractionTarget();
        var options = dialog.getOptionPanel();
        var local = plugin.getMemoryMap() == null ? null : plugin.getMemoryMap().get(MemKeys.LOCAL);
        if (global.get(NativeEventideInvitation.REF) != mission || market == null || target == null || target.getMarket() != market
                || options == null || !options.hasOption(option) || local == null || !option.equals(local.get("$option"))) return false;
        var stats = sector.getPlayerStats();
        if (stats == null || receipts.size() >= 4096 || receipts.containsKey(id)) return false;
        int pointsBefore = stats.getStoryPoints();
        if (pointsBefore < 0) return false;
        receipts.put(id, new Receipt(host, outcome, pointsBefore, Status.PENDING).wire());
        callback = new Window(id, mission, dialog, plugin, local);
        return true;
    }

    void onStockMarketReturn(InteractionDialogAPI dialog) {
        var current = callback;
        if (current == null || current.dialog() != dialog || !current(dialog) || dialog.getPlugin() != current.plugin()) return;
        var receipt = read(current.id());
        if (!verified(current.id(), current.mission(), receipt)) return;
        var stats = sector.getPlayerStats();
        // Stock EndConversation switches LOCAL from Neriene to the market before MarketPostOpen.
        if (receipt.outcome().option.equals(current.selectedOptionMemory().get("$option")) && stats != null
                && (long) stats.getStoryPoints() == (long) receipt.pointsBefore() + 1) {
            receipts.put(current.id(), receipt.withStatus(Status.AWARD).wire());
        } else {
            receipts.put(current.id(), receipt.withStatus(Status.RESULT).wire());
        }
        callback = null;
    }

    void reconcile(String id, SwordOfEventide mission) {
        var receipt = read(id);
        if (receipt != null && receipt.status() == Status.PENDING && verified(id, mission, receipt)) {
            receipts.put(id, receipt.withStatus(Status.RESULT).wire());
        }
        if (callback != null && !current(callback.dialog())) callback = null;
    }

    private boolean verified(String id, SwordOfEventide mission, Receipt receipt) {
        return receipt != null && host.equals(receipt.actor()) && id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                && postDuel() && hasPlayerResult(receipt.outcome()) && NativeEventideInvitation.completed(mission);
    }

    private boolean current(InteractionDialogAPI dialog) {
        var ui = sector.getCampaignUI();
        return dialog != null && ui != null && ui.getCurrentInteractionDialog() == dialog;
    }

    private boolean postDuel() {
        var memory = sector.getMemoryWithoutUpdate();
        return memory != null && SwordOfEventide.SOE_STATE_POST_DUEL.equals(memory.get(SwordOfEventide.SOE_MUSIC_STATE));
    }

    private boolean hasPlayerResult(Outcome outcome) {
        var character = sector.getCharacterData();
        var memory = character == null ? null : character.getMemory();
        var other = outcome == Outcome.WIN ? Outcome.LOSS : Outcome.WIN;
        return memory != null && memory.getBoolean(outcome.flag) && !memory.getBoolean(other.flag);
    }

    boolean pending(String id) {
        var receipt = read(id);
        return receipt != null && receipt.status() == Status.PENDING;
    }

    String note(String id) {
        var receipt = read(id);
        if (receipt == null) return "";
        return switch (receipt.status()) {
            case PENDING -> "原生决斗结尾等待核对";
            case RESULT -> receipt.outcome().label + "，剧情点待核对";
            case AWARD -> receipt.outcome().label + "，原生剧情点已到账 +1";
        };
    }

    private Receipt read(String id) {
        String raw = receipts.get(id);
        if (raw == null) return null;
        var row = CoopJson.parseObject(raw);
        return new Receipt((String) row.get("actor"), Outcome.valueOf((String) row.get("outcome")),
                ((Number) row.get("pointsBefore")).intValue(), Status.valueOf((String) row.get("status")));
    }
}
