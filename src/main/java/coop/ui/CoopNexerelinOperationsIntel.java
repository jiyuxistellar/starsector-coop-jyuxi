package coop.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.CustomPanelAPI;
import com.fs.starfarer.api.ui.IntelUIAPI;
import com.fs.starfarer.api.ui.SectorMapAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import com.fs.starfarer.api.util.Misc;
import coop.compat.CoopNexerelinOperationSnapshot;
import coop.compat.CoopNexerelinGroundBattleSnapshot;
import coop.compat.CoopNexerelinCovertActionSnapshot;
import coop.util.CoopLog;

import java.awt.Color;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Transient, read-only campaign Intel page for the selected Nexerelin invasion/raid status mirror.
 * It holds no campaign state and is removed around saves so XStream never persists a live supplier.
 */
public final class CoopNexerelinOperationsIntel extends BaseIntelPlugin {
    public static final String NAME = "联机军事行动";
    private static final String UNAVAILABLE = "尚未收到新鲜的房主 Nexerelin 行动状态快照。请确认双方连接正常且都启用了 受支持的 Nexerelin 版本。";
    private static volatile Supplier<CoopNexerelinOperationSnapshot> source;
    private static volatile Supplier<CoopNexerelinGroundBattleSnapshot> groundBattleSource;
    private static volatile Supplier<CoopNexerelinCovertActionSnapshot> covertActionSource;
    private static volatile boolean renderFailureLogged;

    public static void setSource(Supplier<CoopNexerelinOperationSnapshot> snapshotSource) {
        source = snapshotSource;
    }

    public static void setGroundBattleSource(Supplier<CoopNexerelinGroundBattleSnapshot> snapshotSource) {
        groundBattleSource = snapshotSource;
    }

    public static void setCovertActionSource(Supplier<CoopNexerelinCovertActionSnapshot> snapshotSource) {
        covertActionSource = snapshotSource;
    }

    public static void clearSource() {
        source = null;
        groundBattleSource = null;
        covertActionSource = null;
    }

    private static CoopNexerelinOperationSnapshot current() {
        Supplier<CoopNexerelinOperationSnapshot> supplier = source;
        if (supplier == null) return null;
        try {
            return supplier.get();
        } catch (RuntimeException | LinkageError ex) {
            logRenderFailureOnce(ex);
            return null;
        }
    }

    private static CoopNexerelinGroundBattleSnapshot currentGroundBattles() {
        Supplier<CoopNexerelinGroundBattleSnapshot> supplier = groundBattleSource;
        if (supplier == null) return null;
        try {
            return supplier.get();
        } catch (RuntimeException | LinkageError ex) {
            logRenderFailureOnce(ex);
            return null;
        }
    }


    private static CoopNexerelinCovertActionSnapshot currentCovertActions() {
        Supplier<CoopNexerelinCovertActionSnapshot> supplier = covertActionSource;
        if (supplier == null) return null;
        try { return supplier.get(); }
        catch (RuntimeException | LinkageError ex) { logRenderFailureOnce(ex); return null; }
    }

    public static CoopNexerelinOperationsIntel ensureRegistered(SectorAPI sector) {
        try {
            if (sector == null) return null;
            IntelManagerAPI manager = sector.getIntelManager();
            if (manager == null) return null;
            List<IntelInfoPlugin> existing = manager.getIntel(CoopNexerelinOperationsIntel.class);
            if (existing != null) {
                for (IntelInfoPlugin plugin : existing) {
                    if (plugin instanceof CoopNexerelinOperationsIntel intel) return intel;
                }
            }
            CoopNexerelinOperationsIntel intel = new CoopNexerelinOperationsIntel();
            manager.addIntel(intel, true);
            CoopLog.info(CoopNexerelinOperationsIntel.class, "Nexerelin operations mirror intel registered");
            return intel;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNexerelinOperationsIntel.class, "Could not register Nexerelin operations mirror intel", ex);
            return null;
        }
    }

    public static boolean remove(SectorAPI sector) {
        try {
            if (sector == null) return false;
            IntelManagerAPI manager = sector.getIntelManager();
            if (manager == null) return false;
            List<IntelInfoPlugin> existing = manager.getIntel(CoopNexerelinOperationsIntel.class);
            if (existing == null) return false;
            boolean removed = false;
            for (IntelInfoPlugin plugin : List.copyOf(existing)) {
                if (plugin instanceof CoopNexerelinOperationsIntel intel) {
                    manager.removeIntel(intel);
                    removed = true;
                }
            }
            return removed;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNexerelinOperationsIntel.class, "Could not remove Nexerelin operations mirror intel", ex);
            return false;
        }
    }

    @Override public boolean isEnded() { return false; }
    @Override public boolean isEnding() { return false; }
    @Override public boolean shouldRemoveIntel() { return false; }
    @Override public boolean isHidden() {
        if (source == null && groundBattleSource == null && covertActionSource == null) return true;
        return current() == null && currentGroundBattles() == null && currentCovertActions() == null;
    }
    @Override public boolean autoAddCampaignMessage() { return false; }
    @Override public String getCommMessageSound() { return null; }
    @Override public boolean hasImportantButton() { return false; }
    @Override public boolean isImportant() { return false; }
    @Override public void setImportant(Boolean important) { }
    @Override public boolean isNew() { return false; }
    @Override public IntelSortTier getSortTier() { return IntelSortTier.TIER_1; }
    @Override public String getSortString() { return NAME; }
    @Override public String getName() { return NAME; }
    @Override public String getIcon() { return null; }

    @Override
    public Set<String> getIntelTags(SectorMapAPI map) {
        Set<String> tags = super.getIntelTags(map);
        tags.add(CoopSessionIntel.TAG_COOP);
        return tags;
    }

    @Override
    public void createIntelInfo(TooltipMakerAPI info, ListInfoMode mode) {
        try {
            info.addPara(NAME, getTitleColor(mode), 0f);
            CoopNexerelinOperationSnapshot snapshot = current();
            CoopNexerelinGroundBattleSnapshot groundBattles = currentGroundBattles();
            CoopNexerelinCovertActionSnapshot covertActions = currentCovertActions();
            info.addPara(snapshot == null && groundBattles == null && covertActions == null ? "等待房主状态" : listLine(snapshot, groundBattles, covertActions),
                    getBulletColorForMode(mode), 0f);
        } catch (RuntimeException | LinkageError ex) {
            logRenderFailureOnce(ex);
        }
    }

    private static String listLine(CoopNexerelinOperationSnapshot snapshot,
                                   CoopNexerelinGroundBattleSnapshot groundBattles,
                                   CoopNexerelinCovertActionSnapshot covertActions) {
        String operations = snapshot == null ? "行动状态不可用" : "军事行动 " + snapshot.operations().stream()
                .filter(op -> op.status() != CoopNexerelinOperationSnapshot.Status.ENDED).count()
                + " 项进行中 / " + snapshot.operations().size() + " 项可见";
        String battles = groundBattles == null ? "地面战状态不可用" : "地面战 "
                + groundBattles.battles().stream()
                .filter(battle -> battle.status() != CoopNexerelinGroundBattleSnapshot.Status.ENDED).count()
                + " 场进行中 / " + groundBattles.battles().size() + " 场可见";
        String covert = covertActions == null ? "秘密行动状态不可用" : "秘密行动 "
                + covertActions.actions().stream().filter(action -> action.lifecycle() != CoopNexerelinCovertActionSnapshot.Lifecycle.ENDED).count()
                + " 项进行中 / " + covertActions.actions().size() + " 项可见";
        return operations + "；" + battles + "；" + covert + "（只读）";
    }

    @Override public boolean hasSmallDescription() { return false; }
    @Override public boolean hasLargeDescription() { return true; }

    @Override
    public void createLargeDescription(CustomPanelAPI panel, float width, float height) {
        TooltipMakerAPI info;
        try {
            info = panel.createUIElement(width, height, true);
        } catch (RuntimeException | LinkageError ex) {
            logRenderFailureOnce(ex);
            return;
        }
        try {
            render(info, current(), currentGroundBattles(), currentCovertActions());
        } catch (RuntimeException | LinkageError ex) {
            logRenderFailureOnce(ex);
            info.addPara(UNAVAILABLE, Misc.getGrayColor(), 8f);
        }
        try {
            panel.addUIElement(info).inTL(0f, 0f);
        } catch (RuntimeException | LinkageError ex) {
            logRenderFailureOnce(ex);
        }
    }

    void render(TooltipMakerAPI info, CoopNexerelinOperationSnapshot snapshot) {
        render(info, snapshot, currentGroundBattles(), currentCovertActions());
    }

    void render(TooltipMakerAPI info, CoopNexerelinOperationSnapshot snapshot,
                CoopNexerelinGroundBattleSnapshot groundBattles) {
        render(info, snapshot, groundBattles, currentCovertActions());
    }

    void render(TooltipMakerAPI info, CoopNexerelinOperationSnapshot snapshot,
                CoopNexerelinGroundBattleSnapshot groundBattles,
                CoopNexerelinCovertActionSnapshot covertActions) {
        Color gray = Misc.getGrayColor();
        Color highlight = Misc.getHighlightColor();
        info.addPara("此页面只显示房主捕获的 Nexerelin 军事行动、地面战与秘密行动只读摘要，不创建本地 Nex Intel、不生成/修改作战单位，不执行/中止秘密行动，也不应用伤亡、资源、奖励或战役结算。", gray, 5f);
        if (snapshot == null && groundBattles == null && covertActions == null) {
            info.addSectionHeading("状态", Alignment.MID, 10f);
            info.addPara(UNAVAILABLE, gray, 6f);
            return;
        }
        info.addSectionHeading("入侵、袭击与进攻舰队行动", Alignment.MID, 10f);
        if (snapshot == null) {
            info.addPara("行动快照暂不可用。", gray, 6f);
        } else {
            info.addPara("权威快照 tick：" + snapshot.authorityTick() + "；记录数量：" + snapshot.operations().size(), highlight, 6f);
            if (snapshot.operations().isEmpty()) {
                info.addPara("当前没有被捕获的入侵、袭击或进攻舰队行动。", gray, 5f);
            }
            int index = 0;
            for (CoopNexerelinOperationSnapshot.Operation op : snapshot.operations()) {
                index++;
                info.addSectionHeading(index + ". " + safe(op.name()), Alignment.MID, index == 1 ? 8f : 6f);
                info.addPara(kindLabel(op.kind()) + " · " + statusLabel(op.status()) + " · 类型：" + safe(op.operationType()), highlight, 2f);
                info.addPara("发起派系：" + displayOrUnknown(op.factionId())
                        + (op.targetFactionId().isBlank() ? "" : "；目标派系：" + op.targetFactionId()), gray, 2f);
                info.addPara("来源市场：" + displayMarket(op.sourceMarketName(), op.sourceMarketId())
                        + " → 目标市场：" + displayMarket(op.targetMarketName(), op.targetMarketId()), gray, 2f);
                if (!op.outcome().isBlank()) info.addPara("结果：" + op.outcome(), gray, 2f);
                if (op.currentStage() >= 0) info.addPara("阶段编号：" + op.currentStage(), gray, 2f);
                if (op.etaDays() != null) info.addPara(String.format(java.util.Locale.ROOT, "估计剩余：%.1f 天", op.etaDays()), gray, 2f);
                if (op.raidStrength() != null) info.addPara(String.format(java.util.Locale.ROOT, "行动规模：%.1f FP", op.raidStrength()), gray, 2f);
            }
        }

        info.addSectionHeading("地面战摘要", Alignment.MID, 12f);
        if (groundBattles == null) {
            info.addPara("地面战快照暂不可用。", gray, 6f);
        } else {
            info.addPara("权威快照 tick：" + groundBattles.authorityTick() + "；地面战记录：" + groundBattles.battles().size(), highlight, 5f);
            if (groundBattles.battles().isEmpty()) info.addPara("当前没有被捕获的 Nexerelin 地面战。", gray, 5f);
            int battleIndex = 0;
            for (CoopNexerelinGroundBattleSnapshot.Battle battle : groundBattles.battles()) {
                battleIndex++;
                String market = displayMarket(battle.marketName(), battle.marketId());
                info.addSectionHeading(battleIndex + ". " + market, Alignment.MID, battleIndex == 1 ? 8f : 6f);
                info.addPara("状态：" + groundStatusLabel(battle.status()) + " · 回合：" + battle.turnNumber()
                        + (battle.resolving() ? " · 正在结算回合" : ""), highlight, 2f);
                info.addPara("进攻方：" + displayFaction(battle.attackerFactionName(), battle.attackerFactionId())
                        + "（单位 " + battle.attackerUnitCount() + "，部署 " + battle.attackerDeployedUnitCount() + "）", gray, 2f);
                info.addPara("防守方：" + displayFaction(battle.defenderFactionName(), battle.defenderFactionId())
                        + "（单位 " + battle.defenderUnitCount() + "，部署 " + battle.defenderDeployedUnitCount() + "）", gray, 2f);
                if (battle.attackerStrength() != null || battle.defenderStrength() != null) {
                    info.addPara("聚合战力：进攻方 " + formatNumber(battle.attackerStrength())
                            + " / 防守方 " + formatNumber(battle.defenderStrength()), gray, 2f);
                }
                if (!battle.outcome().isBlank()) info.addPara("结果：" + battle.outcome(), gray, 2f);
            }
        }

        info.addSectionHeading("Nexerelin 秘密行动摘要", Alignment.MID, 12f);
        if (covertActions == null) {
            info.addPara("秘密行动快照暂不可用。", gray, 6f);
        } else {
            info.addPara("权威快照 tick：" + covertActions.authorityTick() + "；秘密行动记录：" + covertActions.actions().size(), highlight, 5f);
            if (covertActions.actions().isEmpty()) info.addPara("当前没有可见的 CovertActionIntel。", gray, 5f);
            int covertIndex = 0;
            for (CoopNexerelinCovertActionSnapshot.Action action : covertActions.actions()) {
                covertIndex++;
                info.addSectionHeading(covertIndex + ". " + safe(action.displayName()), Alignment.MID, covertIndex == 1 ? 8f : 6f);
                info.addPara("类型：" + safe(action.actionName()) + " · 生命周期：" + action.lifecycle()
                        + " · Nex 状态：" + displayOrUnknown(action.actionStatus()), highlight, 2f);
                info.addPara("行动市场：" + displayMarket(action.marketName(), action.marketId()), gray, 2f);
                info.addPara("执行方：" + displayFaction(action.agentFactionName(), action.agentFactionId())
                        + " · 目标方：" + displayFaction(action.targetFactionName(), action.targetFactionId())
                        + (action.thirdFactionId().isBlank() ? "" : " · 第三方：" + displayFaction(action.thirdFactionName(), action.thirdFactionId())), gray, 2f);
                info.addPara(String.format(java.util.Locale.ROOT, "等级 %d · 成本 %d · 所需 %.1f 天 · 剩余 %.1f 天%s",
                        action.level(), action.cost(), action.timeNeededDays(), action.remainingDays(),
                        action.playerInvolved() ? " · 涉及玩家" : ""), gray, 2f);
                if (!action.result().isBlank()) info.addPara("结果：" + action.result(), gray, 2f);
            }
        }
    }

    /** Structured inspection surface; all returned fields are the same read-only data shown above. */
    public Map<String, Object> intelFacts() {
        Map<String, Object> facts = new LinkedHashMap<>();
        CoopNexerelinOperationSnapshot snapshot = current();
        CoopNexerelinGroundBattleSnapshot groundBattles = currentGroundBattles();
        CoopNexerelinCovertActionSnapshot covertActions = currentCovertActions();
        facts.put("installed", source != null || groundBattleSource != null || covertActionSource != null);
        facts.put("freshSnapshot", snapshot != null || groundBattles != null || covertActions != null);
        if (snapshot != null) {
            facts.put("authorityTick", snapshot.authorityTick());
            facts.put("operationCount", snapshot.operations().size());
            facts.put("invasions", snapshot.operations().stream().filter(op -> op.kind() == CoopNexerelinOperationSnapshot.Kind.INVASION).count());
            facts.put("raids", snapshot.operations().stream().filter(op -> op.kind() == CoopNexerelinOperationSnapshot.Kind.RAID).count());
            facts.put("offensiveFleets", snapshot.operations().stream().filter(op -> op.kind() == CoopNexerelinOperationSnapshot.Kind.OFFENSIVE_FLEET).count());
            facts.put("operations", snapshot.operations().stream().map(op -> Map.<String, Object>of(
                    "eventId", op.eventId(), "kind", op.kind().name(), "status", op.status().name(),
                    "name", op.name(), "operationType", op.operationType(), "targetMarketId", op.targetMarketId(),
                    "outcome", op.outcome())).toList());
        }
        if (groundBattles != null) {
            facts.put("groundBattleAuthorityTick", groundBattles.authorityTick());
            facts.put("groundBattleCount", groundBattles.battles().size());
            facts.put("groundBattles", groundBattles.battles().stream().map(battle -> Map.<String, Object>ofEntries(
                    Map.entry("eventId", battle.eventId()), Map.entry("marketId", battle.marketId()),
                    Map.entry("marketName", battle.marketName()), Map.entry("status", battle.status().name()),
                    Map.entry("turnNumber", battle.turnNumber()), Map.entry("attackerFactionId", battle.attackerFactionId()),
                    Map.entry("defenderFactionId", battle.defenderFactionId()),
                    Map.entry("attackerUnitCount", battle.attackerUnitCount()),
                    Map.entry("attackerDeployedUnitCount", battle.attackerDeployedUnitCount()),
                    Map.entry("defenderUnitCount", battle.defenderUnitCount()),
                    Map.entry("defenderDeployedUnitCount", battle.defenderDeployedUnitCount()),
                    Map.entry("resolving", battle.resolving()), Map.entry("outcome", battle.outcome()))).toList());
        }
        if (covertActions != null) {
            facts.put("covertActionAuthorityTick", covertActions.authorityTick());
            facts.put("covertActionCount", covertActions.actions().size());
            facts.put("covertActions", covertActions.actions().stream().map(action -> Map.<String, Object>ofEntries(
                    Map.entry("eventId", action.eventId()), Map.entry("definitionId", action.definitionId()),
                    Map.entry("displayName", action.displayName()), Map.entry("lifecycle", action.lifecycle().name()),
                    Map.entry("actionStatus", action.actionStatus()), Map.entry("result", action.result()),
                    Map.entry("marketId", action.marketId()), Map.entry("targetFactionId", action.targetFactionId()),
                    Map.entry("level", action.level()), Map.entry("cost", action.cost()),
                    Map.entry("timeNeededDays", action.timeNeededDays()), Map.entry("remainingDays", action.remainingDays()),
                    Map.entry("playerInvolved", action.playerInvolved()))).toList());
        }
        return facts;
    }

    private static String kindLabel(CoopNexerelinOperationSnapshot.Kind kind) {
        return switch (kind) {
            case INVASION -> "入侵";
            case RAID -> "袭击";
            case OFFENSIVE_FLEET -> "进攻舰队行动";
        };
    }
    private static String statusLabel(CoopNexerelinOperationSnapshot.Status status) {
        return switch (status) { case ACTIVE -> "进行中"; case ENDING -> "即将结束"; case ENDED -> "已结束"; };
    }
    private static String displayMarket(String name, String id) {
        if (name != null && !name.isBlank()) return name;
        return displayOrUnknown(id);
    }
    private static String displayOrUnknown(String value) { return value == null || value.isBlank() ? "未知" : value; }
    private static String safe(String value) { return value == null ? "" : value; }
    private static String displayFaction(String name, String id) {
        if (name != null && !name.isBlank()) return name;
        return displayOrUnknown(id);
    }
    private static String groundStatusLabel(CoopNexerelinGroundBattleSnapshot.Status status) {
        return switch (status) { case ACTIVE -> "进行中"; case ENDING -> "即将结束"; case ENDED -> "已结束"; };
    }
    private static String formatNumber(Float value) {
        return value == null ? "未知" : String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    private static void logRenderFailureOnce(Throwable ex) {
        if (renderFailureLogged) return;
        synchronized (CoopNexerelinOperationsIntel.class) {
            if (renderFailureLogged) return;
            renderFailureLogged = true;
        }
        CoopLog.warn(CoopNexerelinOperationsIntel.class, "Could not render the Nexerelin operations mirror intel", ex);
    }
}
