package coop.career;

import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.CommMessageAPI.MessageClickAction;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.ui.*;
import coop.ui.CoopSessionIntel;
import coop.rewards.CoopSharedRewardService.PendingPool;
import java.awt.Color;
import java.util.*;

public final class CoopCareerIntel extends BaseIntelPlugin {
    private record DwellerAnalysis(String id) {}
    private transient CareerChannel channel;
    private int filter;
    static CoopCareerIntel attach(SectorAPI sector,CareerChannel channel){
        if(sector.getIntelManager()==null)return null;
        var manager=sector.getIntelManager();var existing=manager.getIntel(CoopCareerIntel.class);
        if(existing.isEmpty()){var intel=new CoopCareerIntel();intel.channel=channel;manager.addIntel(intel,true);return intel;}
        for(var item:existing)if(item instanceof CoopCareerIntel intel){intel.channel=channel;return intel;}
        return null;
    }
    public static void remove(SectorAPI sector){
        if(sector!=null&&sector.getIntelManager()!=null){
            var m=sector.getIntelManager();for(var i:List.copyOf(m.getIntel(CoopCareerIntel.class)))m.removeIntel(i);
        }
    }
    /** Called after the original Dissonant contact completes the local native accept. */
    public static void recordNativeRemnantAcceptance(SectorAPI sector,
            com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty bounty) {
        var channel = currentChannel(sector);
        if (channel != null) channel.recordNativeRemnantAcceptance(sector, bounty);
    }

    public static boolean turnInRecoveredPlanetkiller(SectorAPI sector, java.util.function.BooleanSupplier nativeTurnIn,
                                                       java.util.function.BooleanSupplier nativeCompletion) {
        return turnInRecoveredPlanetkiller(sector, 500_000, nativeTurnIn, nativeCompletion);
    }

    public static boolean turnInRecoveredPlanetkiller(SectorAPI sector, int payment,
                                                       java.util.function.BooleanSupplier nativeTurnIn,
                                                       java.util.function.BooleanSupplier nativeCompletion) {
        var channel = currentChannel(sector);
        return channel != null && channel.turnInRecoveredPlanetkiller(sector, payment, nativeTurnIn, nativeCompletion);
    }

    public static boolean turnInRecoveredPlanetkillerPather(SectorAPI sector, SectorEntityToken target, PersonAPI contact,
            java.util.function.BooleanSupplier nativeTurnIn, java.util.function.BooleanSupplier nativeCompletion) {
        var channel = currentChannel(sector);
        return channel != null && channel.turnInRecoveredPlanetkillerPather(sector, target, contact, nativeTurnIn, nativeCompletion);
    }

    public static boolean negotiateRecoveredPlanetkillerExecutor(SectorAPI sector, SectorEntityToken target, PersonAPI contact,
            boolean stripped, java.util.function.BooleanSupplier negotiate, java.util.function.BooleanSupplier proof) {
        var channel = currentChannel(sector);
        return channel != null && channel.negotiateRecoveredPlanetkillerExecutor(sector, target, contact, stripped, negotiate, proof);
    }

    public static boolean blocksNativeStoryChoice(SectorAPI sector, String option) {
        if (sector == null) return false;
        String reference = nativeStoryReference(option);
        if (reference == null) return false;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory != null && memory.getBoolean(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
        if (NativePilgrimFinale.OPTION.equals(option) && NativePilgrimFinale.blocksStock(sector)) return true;
        var manager = sector.getIntelManager();
        if (manager == null) return false;
        for (var item : manager.getIntel(CoopCareerIntel.class)) {
            if (item instanceof CoopCareerIntel intel && intel.channel != null
                    && intel.channel.blocksNativeStoryChoice(sector, reference)) return true;
        }
        return false;
    }

    private static String nativeStoryReference(String option) {
        if (NativeKnightOptions.isBranchInput(option)) return NativeKnightOptions.REF;
        if (NativeEventideInvitation.isNativeInput(option)) return NativeEventideInvitation.REF;
        if (NativePlanetkillerRelay.isNativeInput(option) || NativePlanetkillerCache.isNativeInput(option)) return NativePlanetkillerRelay.REF;
        if (NativePilgrimVisits.isNativeInput(option) || NativePilgrimFinale.OPTION.equals(option)) return NativePilgrimVisits.REF;
        return null;
    }

    public static boolean blocksNativeStoryChoice(SectorAPI sector, InteractionDialogAPI dialog,
                                                   Map<String, MemoryAPI> scopes, String option) {
        var memory = sector == null ? null : sector.getMemoryWithoutUpdate();
        var target = dialog == null ? null : dialog.getInteractionTarget();
        var market = target == null ? null : target.getMarket();
        if (memory != null && memory.getBoolean(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG)
                && option != null && option.startsWith("soe_") && market != null && NativeEventideInvitation.MARKET.equals(market.getId())) {
            var channel = currentChannel(sector);
            return channel == null || !channel.permitsGuestEventide(sector, dialog, scopes);
        }
        return blocksNativeStoryChoice(sector, option);
    }

    public static String guestEventideDuelResult(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var channel = currentChannel(sector);
        return channel == null ? "" : channel.guestEventideDuelResult(sector, dialog, scopes);
    }

    public static boolean runGuestEventideSelection(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes,
                                                     String option, java.util.function.BooleanSupplier stock) {
        var channel = currentChannel(sector);
        return channel != null && channel.runGuestEventideSelection(sector, dialog, scopes, option, stock);
    }

    public static boolean runGuestEventideResult(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes,
                                                  java.util.function.BooleanSupplier stock) {
        var channel = currentChannel(sector);
        return channel != null && channel.runGuestEventideResult(sector, dialog, scopes, stock);
    }

    public static boolean runGuestKantaParley(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes,
                                               String option, java.util.function.BooleanSupplier stock) {
        var channel = currentChannel(sector);
        return channel != null && channel.runGuestKantaParley(sector, dialog, scopes, option, stock);
    }

    public static String requestContactCommission(SectorAPI sector, InteractionDialogAPI dialog, boolean resign) {
        var channel = currentChannel(sector);
        return channel == null ? "个人委任尚未同步，请稍后重试。" : channel.requestContactCommission(sector, dialog, resign);
    }

    private static CareerChannel currentChannel(SectorAPI sector) {
        var manager = sector == null ? null : sector.getIntelManager();
        if (manager == null) return null;
        for (var item : manager.getIntel(CoopCareerIntel.class)) {
            if (item instanceof CoopCareerIntel intel && intel.channel != null) return intel.channel;
        }
        return null;
    }

    public static boolean isGuestMilitaryBountySelection(InteractionDialogAPI dialog,
                                                         Map<String, MemoryAPI> memory, boolean bar) {
        return CoopMilitaryBountyOffers.nativeSelection(dialog, memory, bar) != null;
    }

    public static boolean requestGuestMilitaryBounty(SectorAPI sector, InteractionDialogAPI dialog,
                                                     Map<String, MemoryAPI> memory, boolean bar) {
        var channel = currentChannel(sector);
        return channel != null && channel.requestMilitaryBounty(sector, dialog, memory, bar);
    }

    public static void observeEventideOutcome(SectorAPI sector,InteractionDialogAPI dialog,String option,boolean after){
        if(sector==null||dialog==null||!after&&!NativeEventideOutcome.isTerminalInput(option)||sector.getIntelManager()==null)return;
        try{
            for(var item:sector.getIntelManager().getIntel(CoopCareerIntel.class)){
                if(item instanceof CoopCareerIntel intel&&intel.channel!=null)intel.channel.observeEventideOutcome(sector,dialog,option,after);
            }
        }catch(RuntimeException|LinkageError ex){
            coop.util.CoopLog.warn(CoopCareerIntel.class,"Unable to record the native Eventide result",ex);
        }
    }

    @Override public String getName(){return "待处理战后／剧情事项";}
    @Override public boolean hasSmallDescription(){return false;}
    @Override public boolean hasLargeDescription(){return true;}
    @Override public boolean isHidden(){return channel==null;}
    @Override public Set<String> getIntelTags(SectorMapAPI map){var tags=super.getIntelTags(map);tags.add(CoopSessionIntel.TAG_COOP);return tags;}

    private record PendingUpdate(int count, boolean story) {}
    private enum ClosedNativeStage { UPDATE }

    boolean announcePendingRewards(CampaignUIAPI ui, int count) {
        return announcePendingRewards(ui, count, 0);
    }

    boolean announcePendingRewards(CampaignUIAPI ui, int rewards, int story) {
        int count = rewards + story;
        return count > 0 && announce(ui, new PendingUpdate(count, story > 0));
    }

    boolean announceClosedNativeStage(CampaignUIAPI ui) {
        return announce(ui, ClosedNativeStage.UPDATE);
    }

    private boolean announce(CampaignUIAPI ui, Object update) {
        if (ui == null) return false;
        Object previous = getListInfoParam();
        setListInfoParam(update);
        try {
            ui.addMessage(this, MessageClickAction.INTEL_TAB, this);
            return true;
        } finally {
            setListInfoParam(previous);
        }
    }

    @Override protected void addBulletPoints(TooltipMakerAPI info, ListInfoMode mode, boolean isUpdate,
                                             Color color, float pad) {
        if (getListInfoParam() instanceof PendingUpdate update) {
            String type = update.story() ? "战后／剧情" : "战后";
            info.addPara("有 " + update.count() + " 项" + type + "事项待处理", color, pad);
        } else if (getListInfoParam() == ClosedNativeStage.UPDATE) {
            info.addPara("上一会话有原生战后事项待核对。可在此查看已核定的结算。", color, pad);
        }
    }

    private record Pool(String id){}
    private record Action(CareerBoard.Card card,CareerBoard.Choice choice){}
    private static String followupLabel(String option){
        return switch(option){
            case "PURSUE" -> "亲自追击";
            case "AUTORESOLVE_PURSUE" -> "命令舰队追击";
            case "HARRY_PURSUE" -> "骚扰撤退舰队";
            case "LET_THEM_GO" -> "放行";
            case "RECOVERY_CONTINUE" -> "继续回收";
            case "CONTINUE_LOOT", "LOOT_THEN_LEAVE" -> "挑选战利品";
            case "CONTINUE_LEAVE" -> "结束战后结算";
            case "CONTINUE_FROM_VICTORY_TRIGGERS" -> "继续战后流程";
            default -> "继续核对";
        };
    }
    @Override public void createLargeDescription(CustomPanelAPI panel, float width, float height) {
        var info = panel.createUIElement(width, height, true);
        if (channel == null) {
            info.addPara("等待生涯联机就绪。", 8);
        } else {
            var view = channel.pendingView(com.fs.starfarer.api.Global.getSector(), filter != 0);
            renderBoard(info, width, filter != 0, view);
        }
        panel.addUIElement(info).inTL(0, 0);
    }

    static void renderBoard(TooltipMakerAPI info, float width, boolean filtered, CareerPendingView view) {
        float buttonWidth = Math.min(425, width - 12);
        info.addButton(filtered ? "显示全部生涯事项" : "仅看我可处理的事项", "filter", Math.min(320, width - 12), 22, 4);
        if (!view.notice().isBlank()) info.addPara(view.notice(), 8);
        for (var analysis : view.specimenAnalyses()) {
            info.addPara(analysis.name().replace("%", "%%") + " · 原版标本分析待继续", 10);
            info.addButton("打开货舱并右键分析标本", new DwellerAnalysis(analysis.id()), buttonWidth, 24, 4);
        }
        renderRecovery(info, view, buttonWidth);
        if (view.rows().isEmpty() && view.rewards().isEmpty() && view.recovery().isEmpty() && view.specimenAnalyses().isEmpty())
            info.addPara("当前没有符合条件的事项。", 8);
        for (var row : view.rows()) renderMission(info, view.player(), row, buttonWidth);
    }

    private static void renderRecovery(TooltipMakerAPI info, CareerPendingView view, float width) {
        var byRound = new LinkedHashMap<String, List<PendingPool>>();
        for (var reward : view.rewards()) {
            if (reward.round() != null && !reward.round().isEmpty()) byRound.computeIfAbsent(reward.round(), round -> new ArrayList<>()).add(reward);
        }
        var shown = new HashSet<String>();
        for (var followup : view.recovery()) {
            renderFollowup(info, followup);
            var matched = byRound.remove(followup.round());
            if (matched == null) continue;
            for (var reward : matched) {
                if (shown.add(reward.id())) renderReward(info, reward, width, true);
            }
        }
        for (var reward : view.rewards()) {
            if (!shown.contains(reward.id())) renderReward(info, reward, width, false);
        }
    }

    private static void renderFollowup(TooltipMakerAPI info, CoopRecoveryOnly.Followup followup) {
        info.addPara("旧战后阶段 · 待核对", 12);
        if (!followup.selected().isEmpty()) {
            info.addPara("已选，原生执行未确认 · " + followupLabel(followup.selected()), 4);
        } else if (!followup.offered().isEmpty()) {
            info.addPara("原来可选 · " + String.join("／", followup.offered().stream().map(CoopCareerIntel::followupLabel).toList()), 4);
        }
        if (!followup.pursuitTarget().isEmpty()) info.addPara("原追击目标编号 " + followup.pursuitTarget().replace("%", "%%"), 4);
    }

    private static void renderReward(TooltipMakerAPI info, PendingPool reward, float width, boolean sameRound) {
        String prefix = sameRound ? "同一轮已核定结算 · " : "战后结算 · ";
        info.addPara(prefix + reward.label().replace("%", "%%"), sameRound ? 6 : 10);
        info.addButton(reward.status(), new Pool(reward.id()), width, 24, 4);
    }

    private static void renderMission(TooltipMakerAPI info, String player, CareerPendingView.Row row, float width) {
        var card = row.card();
        info.addPara(card.title() + " · " + card.state(), 12);
        if (!card.detail().isBlank()) info.addPara(card.detail().replace("%", "%%"), 4);
        if (!card.owner().isBlank()) info.addPara("归属玩家 " + (card.owner().equals(player) ? "你" : card.owner()), 4);
        for (var choice : row.choices()) info.addButton(choice.label(), new Action(card, choice), width, 24, 4);
    }

    @Override public void buttonPressConfirmed(Object id, IntelUIAPI ui) {
        if ("filter".equals(id)) {
            filter = 1 - filter;
        } else if (channel != null && handleBoardButton(id)) {
            return;
        }
        ui.updateUIForItem(this);
    }

    private boolean handleBoardButton(Object id) {
        if (id instanceof Pool pool) {
            channel.openReward(pool.id());
            return false;
        }
        if (id instanceof DwellerAnalysis analysis)
            return CoopDwellerHullmods.openCargo(com.fs.starfarer.api.Global.getSector(), analysis.id());
        if (!(id instanceof Action action)) return false;
        if (NativeDiktatSurrender.CREW_ASSIGNMENTS.equals(action.choice.id()))
            return channel.openDiktatCrew(action.card, action.choice);
        channel.request(action.card, action.choice);
        return false;
    }
}
