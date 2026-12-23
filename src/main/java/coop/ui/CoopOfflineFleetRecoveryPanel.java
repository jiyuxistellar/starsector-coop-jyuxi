package coop.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopConnectionRole;
import coop.save.CoopGuestFleetImage;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotStore;
import coop.save.CoopOfflineFleetArchive;
import coop.seed.CoopSeedSync;

import java.io.IOException;
import java.time.Instant;

/** Intel controls for recovering a lost guest save before connecting to the room. */
final class CoopOfflineFleetRecoveryPanel {
    private record Export(String owner, boolean protectedCopy, CoopGuestSnapshot snapshot) { }
    private record Import(SectorAPI sector, CoopOfflineFleetArchive archive, String recoveryId) { }
    private enum Action { PREVIEW, RESTORE }

    private Import selection;
    private String message = "";

    void render(TooltipMakerAPI info, CoopConnectionRole role, float width) {
        var sector = Global.getSector();
        if (sector == null || role == CoopConnectionRole.GUEST) return;
        var save = sector.getPersistentData();
        if (role == CoopConnectionRole.HOST) {
            var saved = CoopGuestSnapshotStore.savedPlayers(save, false);
            var protectedCopies = CoopGuestSnapshotStore.savedPlayers(save, true);
            if (saved.isEmpty() && protectedCopies.isEmpty()) return;
            info.addSectionHeading("导出客机个人舰队", Alignment.MID, 12f);
            var players=new java.util.LinkedHashSet<>(saved.keySet());
            players.addAll(protectedCopies.keySet());
            for (String id:players) {
                var complete=CoopOfflineFleetArchive.exportable(save,id,false);
                if (complete!=null) exportButton(info,width,new Export(id,false,complete));
                var pinned=protectedCopies.get(id);
                if (pinned!=null && pinned!=complete && !CoopGuestFleetImage.conflictsWithCompleteArchive(complete,pinned))
                    exportButton(info,width,new Export(id,true,pinned));
            }
        } else {
            info.addSectionHeading("找回丢失的客机舰队", Alignment.MID, 12f);
            info.addPara("载入与房主开局一致的战役。把房主交给本人的文件改名为 "
                    + CoopOfflineFleetArchive.IMPORT_FILE + "，放入 saves/common 后预览。", 6f);
            button(info, "读取舰队归档", Action.PREVIEW, width);
            if (selection != null && selection.sector() == sector) button(info, "确认恢复舰队", Action.RESTORE, width);
        }
        if (!message.isBlank()) info.addPara(message, Misc.getHighlightColor(), 6f);
    }

    private static void exportButton(TooltipMakerAPI info, float width, Export row) {
        if (!CoopGuestFleetImage.recoverable(row.snapshot())) return;
        info.addPara((row.protectedCopy() ? "保护副本 " : row.snapshot().getFleetImage().isEmpty()?"本人钱包归档 ":"最近一次完整归档 ")
                + describe(row.snapshot()), 6f);
        button(info, "导出这一份归档", row, width);
    }

    private static void button(TooltipMakerAPI info, String label, Object id, float width) {
        info.addButton(label, id, Misc.getBasePlayerColor(), Misc.getDarkPlayerColor(), width, 24f, 4f);
    }

    private static String describe(CoopGuestSnapshot snapshot) {
        return snapshot.getPlayerName() + " [" + snapshot.getPlayerId() + "] "
                + Instant.ofEpochMilli(snapshot.getCapturedAtMillis()) + "，"
                + snapshot.getShips().size() + " 艘舰船，" + snapshot.getOfficers().size() + " 位军官。";
    }

    boolean accepts(Object id) { return id instanceof Export || id instanceof Action; }

    boolean confirm(Object id) { return id == Action.RESTORE; }

    String prompt() { return "恢复会备份并替换本地舰队、货物、余额，以及归档中包含的个人养成数据。"; }

    void press(Object id, CoopConnectionRole role) {
        try {
            var sector = Global.getSector();
            if (sector == null) return;
            if (id instanceof Export row && role == CoopConnectionRole.HOST) {
                export(sector, row);
            } else if (id instanceof Action action && role == CoopConnectionRole.NONE) {
                importArchive(sector, action);
            }
        } catch (IOException | IllegalArgumentException ex) {
            message = "归档操作未完成。文件无法读取、写入或通过校验。";
        }
    }

    private void export(SectorAPI sector, Export row) throws IOException {
        var save = sector.getPersistentData();
        if (CoopOfflineFleetArchive.exportable(save,row.owner(),row.protectedCopy()) != row.snapshot()) {
            message = "归档已更新，请重新选择。";
            return;
        }
        String text = CoopOfflineFleetArchive.export(save, row.owner(), row.protectedCopy(),
                sector.getSeedString(), CoopSeedSync.currentSectorFingerprint(), System.currentTimeMillis());
        String file = CoopOfflineFleetArchive.exportFile(row.owner(), row.protectedCopy());
        Global.getSettings().writeTextFileToCommon(file, text);
        message = "已导出 saves/common/" + file + "。请只交给所选客机本人。";
    }

    private void importArchive(SectorAPI sector, Action action) throws IOException {
        if (sector.getPlayerFleet() == null || sector.getPlayerFleet().getBattle() != null
                || sector.getCampaignUI() == null || sector.getCampaignUI().getCurrentInteractionDialog() != null) {
            message = "请先结束战斗或对话，再从情报页操作。";
            return;
        }
        var save = sector.getPersistentData();
        String seed = sector.getSeedString();
        String fingerprint = CoopSeedSync.currentSectorFingerprint();
        long now = System.currentTimeMillis();
        if (action == Action.PREVIEW) {
            selection = null;
            var settings = Global.getSettings();
            if (!settings.fileExistsInCommon(CoopOfflineFleetArchive.IMPORT_FILE)) {
                message = "saves/common 中找不到 " + CoopOfflineFleetArchive.IMPORT_FILE + "。";
                return;
            }
            var archive = CoopOfflineFleetArchive.read(settings.readTextFileFromCommon(CoopOfflineFleetArchive.IMPORT_FILE));
            var plan = archive.preview(sector, seed, fingerprint, now);
            if (!plan.executable()) {
                message = feedback(plan);
                return;
            }
            selection = new Import(sector, archive, plan.recoveryId());
            message = describe(plan.snapshot()) + " 房主 [" + archive.host() + "]。请核对归档属于本人。"
                    + CoopGuestFleetImage.recoveryNote(sector,plan.snapshot());
            return;
        }
        if (selection == null || selection.sector() != sector) {
            message = "请重新读取舰队归档。";
            return;
        }
        var result = selection.archive().restoreWithReview(save, seed, fingerprint, now,
                selection.recoveryId(), snapshot -> CoopGuestFleetImage.restore(sector, snapshot));
        message = feedback(result);
        if (result.status() != coop.save.CoopGuestSnapshotRecoveryExecutor.Status.APPLY_FAILED
                && result.status() != coop.save.CoopGuestSnapshotRecoveryExecutor.Status.REVIEW_REQUIRED) selection = null;
    }

    private static String feedback(coop.save.CoopGuestSnapshotRecoveryExecutor.Plan plan) {
        return switch (plan.status()) {
            case APPLIED -> "已恢复本人舰队并保留原玩家编号。请保存战役，再加入原房间。";
            case ALREADY_APPLIED -> "同一份归档已恢复。";
            case APPLY_FAILED, REVIEW_REQUIRED -> "恢复未完成。"+plan.detail();
            case INVALID_TIMESTAMP, UNSUPPORTED_FORMAT -> "归档时间或版本不兼容。";
            default -> plan.detail();
        };
    }
}
