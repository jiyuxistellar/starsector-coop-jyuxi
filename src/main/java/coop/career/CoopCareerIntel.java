package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CoreUITabId;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.CommMessageAPI.MessageClickAction;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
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
    /** Keep the live page outside XStream. Do not create one for an inactive session. */
    public static Runnable afterSave(SectorAPI sector) {
        if (sector != null && sector.getIntelManager() != null) {
            var manager = sector.getIntelManager();
            for (var page : manager.getIntel(CoopCareerIntel.class)) {
                if (page instanceof CoopCareerIntel live) return () -> {
                    if (manager.getIntel(CoopCareerIntel.class).isEmpty()) manager.addIntel(live,true);
                };
            }
        }
        return () -> {};
    }

    public static void remove(SectorAPI sector){
        if(sector!=null&&sector.getIntelManager()!=null){
            var m=sector.getIntelManager();for(var i:List.copyOf(m.getIntel(CoopCareerIntel.class)))m.removeIntel(i);
        }
    }

    public static void prepareMilestonesForSave(SectorAPI sector) {
        if (sector!=null && NexInvasionReceipts.enabled(sector)) NexMilestoneEconomy.prepareSave(sector);
    }

    public static boolean academyContactMenu(SectorAPI sector, InteractionDialogAPI dialog, String option) {
        var channel = currentChannel(sector);
        return channel != null && channel.academyContactMenu(sector, dialog, option);
    }

    public static boolean academyKantaMenu(SectorAPI sector, InteractionDialogAPI dialog, String choice, boolean bar) {
        var channel = currentChannel(sector);
        return channel != null && channel.academyKantaMenu(sector, dialog, choice, bar);
    }

    public static boolean hamatsuKantaMenu(SectorAPI sector, InteractionDialogAPI dialog, String choice, boolean stationKing) {
        var channel = currentChannel(sector);
        return channel != null && channel.hamatsuKantaMenu(sector, dialog, choice, stationKing);
    }

    public static boolean academyEmbassyMenu(SectorAPI sector, InteractionDialogAPI dialog, String choice) {
        var channel = currentChannel(sector);
        return channel != null && channel.academyEmbassyMenu(sector, dialog, choice);
    }

    public static boolean academyGateSurveyMenu(SectorAPI sector, InteractionDialogAPI dialog, String command) {
        var channel = currentChannel(sector);
        return channel != null && channel.academyGateSurveyMenu(sector, dialog, command);
    }

    public static boolean holdsGuestKantaNegotiation(SectorAPI sector) {
        var channel = currentChannel(sector);
        return channel != null && channel.holdsGuestKantaNegotiation(sector);
    }

    public static SectorEntityToken magecDestination(SectorAPI sector, SectorEntityToken source) {
        var channel = currentChannel(sector);
        return channel == null ? null : channel.guestMagecDestination(sector, source);
    }

    public static boolean magecScan(SectorAPI sector, SectorEntityToken source, boolean request) {
        var channel = currentChannel(sector);
        return channel != null && channel.guestMagecScan(sector, source, request);
    }

    public static void recordMagecDeparture(SectorAPI sector, SectorEntityToken source, SectorEntityToken destination) {
        var channel = currentChannel(sector);
        if (channel != null) channel.recordMagecDeparture(sector, source, destination);
    }

    public static boolean confirmNexMarketInvasion(SectorAPI sector, InteractionDialogAPI dialog) {
        var channel = currentChannel(sector);
        return channel != null && channel.confirmNexMarketInvasion(sector, dialog);
    }

    public static boolean acceptNexGroundTutorial(SectorAPI sector, InteractionDialogAPI dialog) {
        var channel = currentChannel(sector);
        return channel != null && channel.acceptNexGroundTutorial(sector, dialog);
    }

    public static boolean blocksStockGroundTutorial(SectorAPI sector) {
        var channel = currentChannel(sector);
        return channel != null && channel.blocksStockGroundTutorial(sector);
    }

    public static boolean nexGroundTutorialContact(SectorAPI sector, InteractionDialogAPI dialog, String action) {
        var channel = currentChannel(sector);
        return channel != null && channel.nexGroundTutorialContact(sector, dialog, action);
    }
    /** Called after the original Dissonant contact completes the local native accept. */
    public static void recordNativeRemnantAcceptance(SectorAPI sector,
            com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty bounty) {
        var channel = currentChannel(sector);
        if (channel != null) channel.recordNativeRemnantAcceptance(sector, bounty);
    }

    public static boolean turnInRecoveredPlanetkiller(SectorAPI sector,SectorEntityToken target,PersonAPI person,
                                                      String branch,int payment,java.util.function.BooleanSupplier invoke,
                                                      java.util.function.BooleanSupplier verify) {
        var channel=currentChannel(sector);
        return channel!=null && channel.turnInRecoveredPlanetkiller(sector,target,person,branch,payment,invoke,verify);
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
        var entries = manager.getIntel(CoopCareerIntel.class);
        if (entries == null) return false;
        for (var item : entries) {
            if (item instanceof CoopCareerIntel intel && intel.channel != null
                    && intel.channel.blocksNativeStoryChoice(sector, reference)) return true;
        }
        return false;
    }

    public static boolean blocksZigguratInvestigation(SectorAPI sector, String option) {
        return ZigguratInvestigation.handlesNative(option) && blocksNativeStoryChoice(sector, option);
    }

    private static String nativeStoryReference(String option) {
        if (ZigguratInvestigation.handlesNative(option)) return ZigguratInvestigation.REF;
        if (AcademyFieldActions.NATIVE_SCAN.equals(option)) return AcademyFieldActions.CELESTIAL_REFERENCE;
        if (AcademyOutpostParley.nativeOption(option)) return AcademyOutpostParley.REF;
        if (NativeOutpostBluff.stockOption(option)) return NativeOutpostBluff.REF;
        if (option != null && Set.of("rdsm_get", "rdsm_getAvoidCombat", "rdsm_getAvoidCombat2", "rdsm_returnToContact2",
                "COOP_RDSM_RAID").contains(option)) return "$rdsm_ref";
        if (AcademyArtifactNegotiation.NATIVE_CONTACT.equals(option)) return "$gaDA_ref";
        if (NativeKnightOptions.isBranchInput(option)) return NativeKnightOptions.REF;
        if (UsurpersIntervention.stock(option) || UsurpersFieldReport.stockReportOption(option) || UsurpersHyderMeeting.guards(option))
            return UsurpersIntervention.REF;
        if (FalseIdolsChoices.stock(option) || FalseIdolsStation.stock(option) || FalseIdolsLead.stock(option) || FalseIdolsEngineer.stock(option)) return FalseIdolsChoices.REF;
        if (VolturnInterception.stockOption(option)) return VolturnInterception.REF;
        if (NativeEventideInvitation.isNativeInput(option)) return NativeEventideInvitation.REF;
        if (NativePlanetkillerRelay.isNativeInput(option) || NativePlanetkillerCache.isNativeInput(option)) return NativePlanetkillerRelay.REF;
        if (NativePilgrimVisits.isNativeInput(option) || NativePilgrimFinale.OPTION.equals(option)) return NativePilgrimVisits.REF;
        return null;
    }

    public static boolean blocksNativeStoryChoice(SectorAPI sector, InteractionDialogAPI dialog,
                                                   Map<String, MemoryAPI> scopes, String option) {
        var memory = sector == null ? null : sector.getMemoryWithoutUpdate();
        var target = dialog == null ? null : dialog.getInteractionTarget();
        if (NativeDeadDrops.blocksStock(sector, target, option)) return true;
        if (target instanceof CampaignFleetAPI patrol && AcademyCelestialPatrol.stockContact(patrol, option)) {
            if (memory != null && memory.getBoolean(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
            var channel = currentChannel(sector);
            return channel != null && channel.blocksNativeCelestialPatrol(sector, patrol);
        }
        if (StrayFlockTransport.guard(sector,target,option)) return true;
        if ("fwt_accept".equals(option) && JailbreakMercenaryDeal.blocksStock(sector,target)) return true;
        if ("cheapCom_pickup".equals(option) && CheapCommodityTrade.blocksRemotePickup(sector, dialog, scopes)) return true;
        var market = target == null ? null : target.getMarket();
        if ("smug_deliverContinue".equals(option) && NativeSmugglingShipment.blocksStock(sector,market)) return true;
        if (target instanceof com.fs.starfarer.api.campaign.CampaignFleetAPI && target.getMemoryWithoutUpdate() != null
                && ("kolt_handoverConfirm".equals(option) && target.getMemoryWithoutUpdate().getBoolean(
                        com.fs.starfarer.api.impl.campaign.intel.group.KnightsOfLuddTakeoverExpedition.ARMADA)
                || "ttma_bribeConfirm".equals(option) && target.getMemoryWithoutUpdate().getBoolean(
                        com.fs.starfarer.api.impl.campaign.intel.group.TTMercenaryAttack.TTMA_COMMAND))) {
            var channel = currentChannel(sector);
            return channel != null && (channel.activeLocalPlayer(sector) != null || channel.connectedCareerGuest(sector));
        }
        if (memory != null && memory.getBoolean(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG)
                && option != null && option.startsWith("soe_") && !option.startsWith("soe_meetCaspian")
                && market != null && NativeEventideInvitation.MARKET.equals(market.getId())) {
            var channel = currentChannel(sector);
            return channel == null || !channel.permitsGuestEventide(sector, dialog, scopes);
        }
        if (memory != null && memory.getBoolean(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG)
                && (NativePilgrimVisits.isNativeInput(option) || NativePilgrimFinale.OPTION.equals(option))) {
            var channel = currentChannel(sector);
            if (channel != null) channel.sendGuestPilgrimageScene(sector, dialog);
        }
        return blocksNativeStoryChoice(sector, option);
    }

    public static String guestEventideDuelResult(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var channel = currentChannel(sector);
        return channel == null ? "" : channel.guestEventideDuelResult(sector, dialog, scopes);
    }

    public static boolean acceptGuestEventideBar(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var channel = currentChannel(sector);
        return channel != null && channel.acceptEventideBar(sector, dialog, scopes);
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

    public static boolean guestKantaFavor(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes,
                                         String option) {
        var channel = currentChannel(sector);
        return channel != null && channel.guestKantaFavor(sector, dialog, scopes, option);
    }

    public static void recordKantaFavorRaid(SectorAPI sector, coop.colony.CoopRaidOutcomeSync.Outcome outcome) {
        var channel = currentChannel(sector);
        if (channel != null) channel.recordKantaFavorRaid(sector, outcome);
    }

    public static coop.colony.CoopRaidOutcomeSync.Outcome pendingKantaFavorRaid(SectorAPI sector) {
        var channel = currentChannel(sector);
        return channel == null ? null : channel.pendingKantaFavorRaid(sector);
    }

    public static boolean guestPlanetkillerLead(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes,
                                               String option) {
        var channel = currentChannel(sector);
        return channel != null && channel.guestPlanetkillerLead(sector, dialog, scopes, option);
    }

    public static boolean acceptGuestPilgrimage(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var channel = currentChannel(sector);
        return channel != null && channel.acceptGuestPilgrimage(sector, dialog, scopes);
    }

    public static boolean guestJaspisSelection(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var channel = currentChannel(sector);
        return channel != null && channel.guestJaspisSelection(sector, dialog, scopes);
    }

    public static boolean reservedJaspisSelection(SectorAPI sector, String option) {
        var channel = currentChannel(sector);
        return channel != null && channel.reservedJaspisSelection(sector, option);
    }

    public static boolean acceptGuestVolturnPassage(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var channel = currentChannel(sector);
        return channel != null && channel.acceptGuestVolturnPassage(sector, dialog, scopes);
    }

    public static boolean acceptGuestUsurpers(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var channel = currentChannel(sector);
        return channel != null && channel.acceptGuestUsurpers(sector, dialog, scopes);
    }

    public static boolean rememberFalseIdolsCall(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var channel = currentChannel(sector);
        return channel != null && channel.rememberFalseIdolsCall(sector, dialog, scopes);
    }

    public static boolean guestFalseIdolsDecision(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var channel = currentChannel(sector);
        return channel != null && channel.guestFalseIdolsDecision(sector, dialog, scopes);
    }

    public static boolean guestCaptiveOpening(SectorAPI sector, InteractionDialogAPI dialog, Map<String,MemoryAPI> scopes,
                                             boolean rememberSeed) {
        if (!NexInvasionReceipts.enabled(sector)) return false;
        if (rememberSeed) return NexCaptiveOpening.rememberSeed(dialog,scopes);
        var channel = currentChannel(sector);
        return channel != null && channel.guestCaptiveOpening(sector,dialog,scopes);
    }

    public static boolean reservedFalseIdolsOffer(SectorAPI sector, String option) {
        var channel = currentChannel(sector);
        return channel != null && channel.reservedFalseIdolsOffer(sector, option);
    }

    public static String requestContactCommission(SectorAPI sector, InteractionDialogAPI dialog, boolean resign) {
        var channel = currentChannel(sector);
        return channel == null ? "个人委任尚未同步，请稍后重试。" : channel.requestContactCommission(sector, dialog, resign);
    }

    public static boolean requestMercPatrol(SectorAPI sector,InteractionDialogAPI dialog,boolean execute) {
        if (sector == null || !NexInvasionReceipts.enabled(sector)) return false;
        String currentDesk = NexMercPatrolPackage.localDesk(sector,dialog);
        if (currentDesk.isEmpty()) return false;
        var channel = currentChannel(sector);
        boolean guest = sector.getMemoryWithoutUpdate().getBoolean(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG);
        if (!guest && (channel == null || !channel.blocksNativeMercPatrol(sector))) return false;
        if (execute) {
            String actor = channel == null ? null : channel.activeLocalPlayer(sector);
            var card = actor == null ? null : channel.cards().stream().filter(row -> NexMercPatrolPackage.CARD.equals(row.id())
                    && currentDesk.equals(row.target()) && actor.equals(row.owner())).findFirst().orElse(null);
            var offer = card == null ? null : card.choices().stream().filter(choice -> "hire".equals(choice.id())).findFirst().orElse(null);
            if (offer == null) dialog.getTextPanel().addPara("正在核对原协会代表、房间合同和冷却时间。如刚进入确认页，请稍后再试。");
            else {
                channel.request(card,offer);
                dialog.getTextPanel().addPara("已提交本人签约请求，请在当前港口等待订金回执。");
            }
        }
        return true;
    }

    public static void privateRaid(SectorAPI sector,String actor,coop.colony.CoopRaidOutcomeSync.Outcome result) {
        var channel=currentChannel(sector);
        if (channel!=null) channel.privateRaid(sector,actor,result);
    }

    public static String pirateProtectionOrder(com.fs.starfarer.api.campaign.econ.MarketAPI market) {
        return CrisisPirateProtection.protectionOrder(Global.getSector(),market);
    }

    public static void pirateProtectionBattle(SectorAPI sector,String round,String actor,Map<String,CampaignFleetAPI> targets) {
        var channel=currentChannel(sector);
        if (channel!=null) channel.pirateProtectionBattle(sector,round,actor,targets);
    }

    public static void settlePirateProtectionBattle(SectorAPI sector,String round,String actor) {
        var channel=currentChannel(sector);
        if (channel!=null) channel.settlePirateProtectionBattle(sector,round,actor);
    }

    public static void releasePirateProtectionEncounter(SectorAPI sector,String encounter) {
        var channel=currentChannel(sector);
        if (channel!=null) channel.releasePirateProtectionEncounter(sector,encounter);
    }

    public static boolean personalNexDialog(SectorAPI sector,InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,String option,boolean open) {
        var channel=currentChannel(sector);
        if ("nex_outpostDismantleConfirm".equals(option) && NexInvasionReceipts.enabled(sector)
                && NexPersonalOutposts.managedDialog(dialog)) {
            if (open && channel != null && NexPersonalOutposts.ownsDialog(dialog,channel.activeLocalPlayer(sector))) {
                var page = attach(sector,channel);
                if (page != null && dialog.getVisualPanel() != null)
                    dialog.getVisualPanel().showCore(CoreUITabId.INTEL,dialog.getInteractionTarget(),page,()->{});
            } else if (open && dialog.getTextPanel() != null) dialog.getTextPanel().addPara("请由前哨站归属人在生涯情报中确认处置。");
            return true;
        }
        if (channel==null)return false;
        boolean debt = ("kpLeaveProt".equals(option) || NexPersonalDebt.DISCUSS.equals(option)) && channel.connectedCareerGuest(sector)
                && NexInvasionReceipts.enabled(sector) && NexPersonalDebt.stock(sector,dialog,option);
        if (debt && "kpLeaveProt".equals(option)) {
            if (open) NexPersonalDebt.menu(sector,dialog);
            return true;
        }
        if (NativeOddityDiscovery.OPTION.equals(option) && channel.activeLocalPlayer(sector)!=null
                && NativeOddityDiscovery.alreadyStarted(sector,dialog)) {
            if (open && dialog.getTextPanel() != null) dialog.getTextPanel().addPara("原阵列的发现已登记，请在生涯情报中查看委托。");
            return true;
        }
        boolean accord=CareerColonyAccords.stock(option,dialog) && channel.connectedCareerGuest(sector);
        boolean tithe=CrisisPatherTithe.nativeOption(option,dialog) && channel.connectedCareerGuest(sector);
        boolean pirate = (CrisisPirateProtection.ACCEPT.equals(option) && channel.connectedCareerGuest(sector)
                        || CrisisPirateProtection.CANCEL.equals(option) && channel.activeLocalPlayer(sector)!=null && CrisisPirateProtection.managed(sector,dialog))
                && option.equals(CrisisPirateProtection.nativeOption(sector,dialog));
        boolean anchor = CareerWormholeAnchors.DEPLOY_OPTION.equals(option) && channel.activeLocalPlayer(sector) != null
                && CareerWormholeAnchors.nativeDeployment(dialog);
        boolean oddity = channel.connectedCareerGuest(sector)
                && (NativeOddityDiscovery.OPTION.equals(option) && NativeOddityDiscovery.nativeInput(sector,dialog)
                || NativeOddityDiscovery.INVITATION_OPTION.equals(option) && NativeOddityDiscovery.nativeInvitation(dialog));
        boolean outpost = NexPersonalOutposts.BUILD_OPTION.equals(option) && channel.connectedCareerGuest(sector)
                && NexInvasionReceipts.enabled(sector) && NexPersonalOutposts.nativeBuild(dialog);
        boolean donation = option != null && option.startsWith("nex_donateAdmin")
                && NexInvasionReceipts.enabled(sector) && channel.activeLocalPlayer(sector) != null
                && NexAdminDonation.nativeDialog(dialog,option);
        if(!accord && !tithe && !pirate && !anchor && !oddity && !outpost && !donation && !debt && !channel.privateMissionDialog(sector,NexMissionWork.dialogMission(dialog,scopes,option),option))return false;
        if (open) {
            var page=attach(sector,channel);
            if (page==null || dialog.getVisualPanel()==null) return false;
            dialog.getVisualPanel().showCore(com.fs.starfarer.api.campaign.CoreUITabId.INTEL,dialog.getInteractionTarget(),page,()->{});
        }
        return true;
    }

    public static boolean personalNexRemnantEnding(SectorAPI sector, InteractionDialogAPI dialog,
                                                 Map<String, MemoryAPI> scopes, String option, boolean run) {
        var channel = currentChannel(sector);
        if (channel == null || channel.connectedCareerGuest(sector) || !NexInvasionReceipts.enabled(sector)) return false;
        String borrowed = NexActorMerits.borrowedRemnantChapter(sector, channel.activeLocalPlayer(sector), option);
        if (borrowed == null || channel.privateMissionDialog(sector, NexMissionWork.dialogMission(dialog, scopes, option), option))
            return false;
        return !run || NexActorMerits.withPersonalRemnantHistory(sector.getMemoryWithoutUpdate(), borrowed,
                () -> com.fs.starfarer.api.impl.campaign.rulecmd.FireBest.fire(null, dialog, scopes, "DialogOptionSelected"));
    }

    public static boolean managedWormhole(SectorEntityToken entity) {
        return entity instanceof com.fs.starfarer.api.campaign.JumpPointAPI && entity.getMemoryWithoutUpdate() != null
                && entity.getMemoryWithoutUpdate().contains(CareerWormholeAnchors.MANAGED);
    }

    public static boolean wormholeRestoredStableLocation(SectorEntityToken entity) {
        return entity != null && entity.getMemoryWithoutUpdate() != null
                && entity.getMemoryWithoutUpdate().getBoolean(CareerWormholeAnchors.RESTORED_ORIGIN);
    }

    public static boolean wormholeDetachedStableLocation(SectorAPI sector,String id) {
        return CareerWormholeAnchors.detachedStableLocation(sector,id);
    }

    public static boolean recoverManagedWormhole(SectorAPI sector,InteractionDialogAPI dialog) {
        var channel = currentChannel(sector);
        if (!managedWormhole(dialog.getInteractionTarget()) || channel == null || channel.activeLocalPlayer(sector) == null) return false;
        var page = attach(sector,channel);
        if (page != null && dialog.getVisualPanel() != null) {
            dialog.getVisualPanel().showCore(CoreUITabId.INTEL,dialog.getInteractionTarget(),page,()->{});
            return true;
        }
        return false;
    }

    public static boolean baseRumors(SectorAPI sector,InteractionDialogAPI dialog,String mode,String option) {
        var channel=currentChannel(sector);
        if(channel==null || !channel.connectedCareerGuest(sector) || dialog==null || dialog.getInteractionTarget()==null
                || dialog.getInteractionTarget().getMarket()==null)return false;
        var market=dialog.getInteractionTarget().getMarket();
        var offers=channel.cards().stream().filter(c->c.id().startsWith(CareerBaseRumors.PREFIX)
                && market.getId().equals(c.target()) && !c.choices().isEmpty()).toList();
        if("available".equals(mode))return !offers.isEmpty();
        if("menu".equals(mode)) {
            dialog.getOptionPanel().clearOptions();
            for(var c:offers) {
                String key = "coopRumor_"+c.id().substring(CareerBaseRumors.PREFIX.length());
                dialog.getOptionPanel().addOption(c.title()+" · "+c.detail(),key);
                for (var choice : c.choices()) if (CareerBaseRumors.RECRUIT.equals(choice.id()))
                    dialog.getOptionPanel().addOption(choice.label(),key+"_recruit");
            }
            dialog.getOptionPanel().addOption("返回酒馆","coopRumorLeave");return true;
        }
        if(!option.startsWith("coopRumor_"))return false;
        if("matches".equals(mode))return option.matches("coopRumor_[a-f0-9-]{36}(_recruit)?");
        if("buy".equals(mode)) {
            String choiceId = option.endsWith("_recruit") ? CareerBaseRumors.RECRUIT : "ask";
            for(var c:offers)if(option.startsWith("coopRumor_"+c.id().substring(CareerBaseRumors.PREFIX.length()))) {
                var choice = c.choices().stream().filter(action -> choiceId.equals(action.id())).findFirst().orElse(null);
                if (choice == null) return false;
                channel.request(c,choice);
                dialog.getTextPanel().addPara("已向消息人询问。进度会出现在生涯情报中。");return true;
            }
            dialog.getTextPanel().addPara("这项报价已经失效。");return true;
        }
        return false;
    }

    public static boolean repairHypershunt(SectorAPI sector, InteractionDialogAPI dialog, boolean run) {
        var channel = currentChannel(sector);
        if (channel == null || channel.activeLocalPlayer(sector) == null || dialog == null) return false;
        var site = dialog.getInteractionTarget();
        if (site == null || !com.fs.starfarer.api.impl.campaign.ids.Entities.CORONAL_TAP.equals(site.getCustomEntityType())) return false;
        if (!run) return true;
        String key = HypershuntRepairs.key(sector, site);
        var card = channel.cards().stream().filter(c -> c.id().startsWith(HypershuntRepairs.PREFIX) && c.target().equals(key)).findFirst();
        if (card.isPresent()) {
            channel.request(card.get(), card.get().choices().get(0));
            dialog.getTextPanel().addPara("已向房主提交材料交付请求。");
        } else dialog.getTextPanel().addPara("正在核对设施和守军状态。可在附近的生涯事项查看修复进度。");
        dialog.getOptionPanel().clearOptions();
        dialog.getOptionPanel().addOption("离开", "defaultLeave");
        return true;
    }

    public static boolean deliverSmuggledCargo(SectorAPI sector,InteractionDialogAPI dialog,boolean run) {
        var channel=currentChannel(sector);
        if (channel==null || dialog==null || sector.getCampaignUI()==null
                || sector.getCampaignUI().getCurrentInteractionDialog()!=dialog || sector.getPlayerFleet()==null
                || sector.getPlayerFleet().isTransponderOn()) return false;
        String owner=channel.activeLocalPlayer(sector);
        if (owner==null) return false;
        var dock=CoopAcademyVipDelivery.localDock(sector);
        if (dock==null || !"SNEAK".equals(dock.mode())) return false;
        var matches=channel.cards().stream().filter(card -> owner.equals(card.owner())
                && dock.market().equals(card.target()) && card.choices().stream()
                .anyMatch(choice -> NativeSmugglingShipment.DEPOSIT.equals(choice.id()))).limit(2).toList();
        if (matches.size()!=1) return false;
        if (!run) return true;
        var card=matches.get(0);
        var choice=card.choices().stream().filter(item -> NativeSmugglingShipment.DELIVER.equals(item.id())).findFirst().orElse(null);
        if (choice==null) {
            dialog.getTextPanel().addPara("正在核对停靠状态与护送人。请稍后再确认。");
        } else {
            channel.request(card,choice);
            dialog.getTextPanel().addPara("已提交交货请求。请停留在当前港口，等待货物回执。");
        }
        return true;
    }

    public static boolean disembarkFlock(SectorAPI sector,InteractionDialogAPI dialog,boolean run) {
        var channel=currentChannel(sector);
        if (channel==null || dialog==null || sector.getCampaignUI()==null
                || sector.getCampaignUI().getCurrentInteractionDialog()!=dialog) return false;
        String actor=channel.activeLocalPlayer(sector);
        var dock=CoopAcademyVipDelivery.localDock(sector);
        if (actor==null || dock==null) return false;
        var eligible=channel.cards().stream().filter(card -> card.id().startsWith(StrayFlockTransport.PREFIX)
                && actor.equals(card.owner()) && dock.market().equals(card.target()) && card.choices().stream()
                .anyMatch(choice -> StrayFlockTransport.OFFLOAD.equals(choice.id()))).limit(2).toList();
        if (eligible.size()!=1) return false;
        if (run) {
            var card=eligible.get(0);
            channel.request(card,card.choices().stream().filter(choice -> StrayFlockTransport.OFFLOAD.equals(choice.id())).findFirst().orElseThrow());
            dialog.getTextPanel().addPara("已申请幸存者下船。请停留在当前港口，等待本人舰队回执。");
        }
        return true;
    }

    public static boolean shelterFlock(SectorAPI sector, InteractionDialogAPI dialog, boolean run) {
        var channel = currentChannel(sector);
        if (channel == null || dialog == null || sector.getCampaignUI() == null
                || sector.getCampaignUI().getCurrentInteractionDialog() != dialog) return false;
        var planet = StrayFlockTransport.worldSettlement(sector);
        if (planet == null || dialog.getInteractionTarget() != planet || planet.getMarket() == null) return false;
        String actor = channel.activeLocalPlayer(sector);
        if (actor == null) return sector.getMemoryWithoutUpdate().getBoolean(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG);
        if (run) {
            var card = channel.flockRefugeCards(actor).stream().filter(r -> actor.equals(r.owner())
                    && planet.getMarket().getId().equals(r.target())).findFirst().orElse(null);
            if (card == null) {
                dialog.getTextPanel().addPara("只有实际停靠在此的殖民地所有者可以确认救援报告。如刚刚停靠，请稍候再试。");
            } else {
                channel.request(card, card.choices().get(0));
                dialog.getTextPanel().addPara("已提交幸存者安置报告。结算结果可在联机生涯情报中查看。");
            }
        }
        return true;
    }

    public static boolean careerFleetHail(SectorAPI sector,InteractionDialogAPI dialog,boolean pirateMercenary,String action,String option) {
        var channel = currentChannel(sector);
        if (channel == null || dialog == null || sector.getCampaignUI() == null
                || sector.getCampaignUI().getCurrentInteractionDialog() != dialog
                || !(dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet) || fleet.getMemoryWithoutUpdate() == null) return false;
        String actor = channel.activeLocalPlayer(sector);
        if (actor == null) return false;
        var mirror = fleet.getMemoryWithoutUpdate().get(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG);
        String source = mirror instanceof String id ? id : fleet.getId();
        String prefix = pirateMercenary ? PirateProtectionMercenaries.PREFIX : KnightPatherPatrol.PREFIX;
        var card = channel.cards().stream().filter(row -> row.id().startsWith(prefix)
                && actor.equals(row.owner()) && row.target().equals(source)).findFirst().orElse(null);
        boolean mine = card != null && (pirateMercenary ? PirateProtectionMercenaries.localStory(sector.getPlayerFleet(),source)
                : KnightPatherPatrol.localPatrol(sector.getPlayerFleet(),source));
        boolean reserved = pirateMercenary ? PirateProtectionMercenaries.reserved(fleet) : KnightPatherPatrol.reserved(sector,fleet);
        return switch (action) {
            case "matches" -> mine || reserved;
            case "show" -> {
                if (!mine && !reserved) yield false;
                dialog.getOptionPanel().clearOptions();
                String opening = pirateMercenary ? "原佣兵舰长要求你远离即将遭袭的海盗基地。" : "原左径舰长要求你停止搜寻博恩纽。";
                dialog.getTextPanel().addPara(mine ? opening : "这支舰队正在等原事件的执行人。");
                if (mine) for (var reply : card.choices()) dialog.getOptionPanel().addOption(reply.label(),reply.id());
                dialog.getOptionPanel().addOption("返回舰队", "cutCommLink");
                yield true;
            }
            case "accepts", "select" -> {
                if (!mine || option == null) yield false;
                var reply = card.choices().stream().filter(choice -> option.equals(choice.id())).findFirst().orElse(null);
                if (reply == null) yield false;
                if ("select".equals(action)) {
                    channel.request(card,reply);
                    dialog.getTextPanel().addPara("已提交答复。联机生涯情报会显示本人的回执。");
                }
                yield true;
            }
            default -> false;
        };
    }


    public static boolean wreck(SectorAPI sector,InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,String option,boolean run){
        boolean decoy = dialog != null && CoopDistressDecoys.replica(dialog.getInteractionTarget());
        boolean decoyExplore = decoy && "salExplore".equals(option);
        if (!decoyExplore && !SharedWreckSalvage.matches(sector,dialog,option)) return false;
        var c=currentChannel(sector);
        if (decoyExplore) {
            if (c != null && c.connectedCareerGuest(sector)) return false;
            if (run) dialog.getTextPanel().addPara("请重连房主后检查残骸发信器。");
            return true;
        }
        boolean ruins = SharedPlanetRuins.key(sector, dialog.getInteractionTarget()) != null;
        boolean stockDeepSite = SharedWreckSalvage.stockDeepSite(dialog.getInteractionTarget());
        if(c==null && !ruins && !decoy && !stockDeepSite)return false;
        if(c==null || c.activeLocalPlayer(sector)==null) {
            var memory=sector.getMemoryWithoutUpdate();
            boolean tetra = GalatiaTetraRecovery.RECOVER.equals(option);
            boolean gate = AcademyGateDerelict.RECOVER.equals(option);
            boolean facility = SharedFacilitySalvage.OPTION.equals(option);
            if((!SharedWreckSalvage.redOption(option) && !tetra && !gate && !facility && !ruins && !decoy && !stockDeepSite)
                    || memory==null || !memory.getBoolean(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG))return false;
            if(run)dialog.getTextPanel().addPara(gate ? "请重连房主后继续回收星门旁的阿波吉残骸。"
                    : tetra ? "请重连房主后继续回收特特拉残骸。" : facility ? "请重连房主后再确认设施拆除。"
                    : ruins ? "请重连房主后继续探索这处遗迹。" : decoy || stockDeepSite ? "请重连房主后打捞这处残骸。"
                    : "请重连房主后再确认红色行星的打捞权。");
            return true;
        }
        if(run)SharedWreckSalvage.execute(sector,c.player(),dialog,scopes,option,c::wreckOperation);
        return true;
    }
    public static boolean productionPicker(SectorAPI sector,InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,String mode) {
        var channel=currentChannel(sector);
        if(channel==null || channel.activeLocalPlayer(sector)==null || dialog==null || dialog.getInteractionTarget()==null
                || dialog.getVisualPanel()==null || scopes==null)return false;
        var local=scopes.get(com.fs.starfarer.api.campaign.rules.MemKeys.LOCAL);
        String id=local==null?null:local.getString("$missionId");
        if(!("cpc".equals(id) || "nex_cpcRem".equals(id)))return false;
        var temporary=CareerBarMarketOffers.selected(dialog,id);
        var offer=temporary!=null ? temporary : CareerContactHulls.dialogOffer(dialog,id);
        if(!(offer instanceof com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission mission)
                || !(offer instanceof ContactProduction.Stock stock) || stock.selected()==null
                || temporary==null && (!(mission.getHub() instanceof com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub hub)
                || hub.getOfferedMissions()==null || !hub.getOfferedMissions().contains(mission)))return false;
        if("matches".equals(mode))return true;
        if(!"open".equals(mode))return false;
        return openOrderPage(sector,dialog,channel);
    }

    public static boolean transmitter(SectorAPI sector,InteractionDialogAPI dialog,boolean operate) {
        var field=DebrisTransmitter.target(dialog);
        if(field==null)return false;
        var live=currentChannel(sector);
        if(live==null && !hasDebrisSession(sector))return false;
        if(operate) {
            if(live==null || live.activeLocalPlayer(sector)==null)
                DebrisReconciliation.explain(dialog,"coopDebrisTransmitter","请先恢复联机身份再核实发射器。");
            else live.transmitter(dialog,field);
        }
        return true;
    }

    public static boolean debris(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes,
                                 String option, boolean operate) {
        if (!SharedDebrisSalvage.matches(dialog, option)) return false;
        var channel = currentChannel(sector);
        if (channel != null && channel.activeLocalPlayer(sector) != null) {
            if (operate) channel.debris(dialog, scopes, option);
            return true;
        }
        if (channel == null && !hasDebrisSession(sector)) return false;
        if (operate) DebrisReconciliation.explain(dialog,option,"");
        return true;
    }

    private static boolean hasDebrisSession(SectorAPI sector) {
        if (sector == null || sector.getPersistentData() == null) return false;
        var data = sector.getPersistentData();
        return data.get(coop.seed.CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String id && !id.isBlank()
                || data.get(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID) instanceof String session && !session.isBlank()
                || data.get("coop.career.sharedDebris.v1") instanceof Map<?, ?> rows && !rows.isEmpty();
    }

    public static boolean facilityBuild(SectorAPI sector, InteractionDialogAPI dialog, String type, boolean confirm) {
        if (sector == null || dialog == null || dialog.getInteractionTarget() == null || sector.getCampaignUI() == null
                || sector.getCampaignUI().getCurrentInteractionDialog() != dialog
                || !dialog.getInteractionTarget().hasTag(com.fs.starfarer.api.impl.campaign.ids.Tags.STABLE_LOCATION)) return false;
        var channel = currentChannel(sector);
        String actor = channel == null ? null : channel.activeLocalPlayer(sector);
        if (actor == null && !replicaSector(sector)) return false;
        if (!confirm) return true;
        if (actor == null) {
            dialog.getTextPanel().addPara("请先重连房主，再确认设施建造。");
            return true;
        }
        String site = CareerFacilityConstruction.key(dialog.getInteractionTarget());
        var card = channel.cards().stream().filter(row -> row.id().startsWith(CareerFacilityConstruction.PREFIX)
                && actor.equals(row.owner()) && row.target().equals(site)).findFirst().orElse(null);
        var choice = card == null ? null : card.choices().stream().filter(pick -> pick.id().equals(type)).findFirst().orElse(null);
        if (choice == null) {
            dialog.getTextPanel().addPara("原稳定点正在同步，或已由另一位玩家接手。请核对联机生涯情报后再试。");
        } else {
            channel.request(card,choice);
            dialog.getTextPanel().addPara("已提交设施建造，由房主确认稳定点和本人的材料回执。");
        }
        return true;
    }

    public static boolean facilityDismantled(SectorAPI sector,String id) {
        return sector != null && SharedFacilitySalvage.retired(sector,id);
    }

    public static boolean sharedGalatiaGreeting(SectorAPI sector, SectorEntityToken target) {
        var channel = currentChannel(sector);
        return channel != null && channel.sharedGalatiaGreeting(target);
    }

    public static boolean barHullCheckout(SectorAPI sector,InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,
                                          String option,boolean open) {
        if (scopes==null || dialog==null) return false;
        var local=scopes.get(com.fs.starfarer.api.campaign.rules.MemKeys.LOCAL);
        if (local==null) return false;
        String id=local.getString("$missionId");
        var contactKind=CareerContactMissions.bySpec(id);
        boolean contactMission=contactKind!=null && !contactKind.barOnly() && "contact_accept".equals(option) && dialog.getInteractionTarget()!=null;
        if (!contactMission && !CareerBarMarketOffers.checkout(option)) return false;
        var offer=contactMission ? CareerContactHulls.dialogOffer(dialog,id) : CareerBarMarketOffers.selected(dialog,id);
        if (!(offer instanceof BaseHubMission mission) || mission instanceof ContactProduction.Stock) return false;
        var channel=currentChannel(sector);
        var type=CareerContactMissions.of(mission);
        if (type!=null) {
            if (!contactMission && !"contact_acceptBar".equals(option)) return false;
            if(channel!=null && channel.connectedCareerGuest(sector) && dialog.getVisualPanel()!=null)
                return !open || openOrderPage(sector,dialog,channel);
            if(!CheapCommodityTrade.roomGuest(sector))return false;
            if(open && dialog.getTextPanel()!=null)dialog.getTextPanel().addPara("重连房主后可接取这份委托。");
            return true;
        }
        if (channel!=null && channel.activeLocalPlayer(sector)!=null && dialog.getVisualPanel()!=null)
            return !open || openOrderPage(sector,dialog,channel);
        if (!CheapCommodityTrade.roomGuest(sector) || CheapCommodityTrade.localQuote(mission) == null
                && CheapCommodityTrade.remoteQuote(mission) == null) return false;
        if (open && dialog.getTextPanel()!=null) dialog.getTextPanel().addPara("重新连接房间后，即可确认这份酒馆报价。");
        return true;
    }

    public static boolean roomContactMissionAccepted(SectorAPI sector,Object mission) {
        return NativeCareerMissions.registeredContactMission(sector,mission);
    }

    public static boolean spySatelliteDialog(SectorAPI sector,InteractionDialogAPI dialog,String action) {
        if (sector==null || dialog==null || dialog.getInteractionTarget()==null) return false;
        var site=dialog.getInteractionTarget();
        if ("locked".equals(action)) {
            var flags=site.getMemoryWithoutUpdate();
            if (flags==null || !(flags.get(NativeSpySatDeployment.REFERENCE) instanceof
                    com.fs.starfarer.api.impl.campaign.missions.SpySatDeployment mission)
                    || NativeSpySatDeployment.target(sector,mission)!=site) return false;
            String id=NativeCareerMissions.savedIdentity(sector,mission);
            String owner=id==null?null:CareerBoard.table(sector.getPersistentData(),"owners").get(id);
            return owner!=null && remoteAssignment(sector,owner);
        }
        if (SpySatMissionSites.quest(sector,site)==null) return false;
        switch (action) {
            case "matches" -> {return true;}
            case "show" -> {
                dialog.getTextPanel().addPara("舰队已抵达委托指定的间谍卫星部署点。");
                dialog.getOptionPanel().addOption("部署间谍卫星",SpySatMissionSites.DEPLOY);
                return true;
            }
            case "deploy" -> {
                var channel=currentChannel(sector);
                String text=channel==null?"请重连房主后再部署":channel.deploySpySatellite(sector,dialog);
                dialog.getTextPanel().addPara(text+"。");
                return true;
            }
            default -> {return false;}
        }
    }

    private static boolean openOrderPage(SectorAPI sector,InteractionDialogAPI dialog,CareerChannel channel) {
        var page=attach(sector,channel);
        if(page==null)return false;
        dialog.getVisualPanel().showCore(com.fs.starfarer.api.campaign.CoreUITabId.INTEL,dialog.getInteractionTarget(),page,()->{});
        return true;
    }

    static boolean replicaSector(SectorAPI sector){
        var channel=currentChannel(sector);
        return channel!=null && channel.connectedCareerGuest(sector);
    }
    static boolean remoteAssignment(SectorAPI sector,String owner){
        String local=activeLocalPlayer(sector);
        if(local==null && sector.getPersistentData().get(coop.seed.CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String id)local=id;
        return local!=null && !local.isBlank() && !local.equals(owner) && !replicaSector(sector);
    }

    public static String activeLocalPlayer(SectorAPI sector) {
        var channel = currentChannel(sector);
        return channel == null ? null : channel.activeLocalPlayer(sector);
    }

    public static boolean nearbyDistressOption(InteractionDialogAPI dialog, Object option) {
        if (dialog == null || !CoopNearbyDistress.terminal(option)) return false;
        var channel = currentChannel(com.fs.starfarer.api.Global.getSector());
        return channel != null && channel.nearbyDistressOption(dialog, (String) option);
    }

    static void triggerDistressDecoy(com.fs.starfarer.api.campaign.SectorEntityToken site) {
        var channel = currentChannel(com.fs.starfarer.api.Global.getSector());
        if (channel != null) channel.triggerDistressDecoy(site);
    }

    public static CareerBoard.Card scavengerChart(InteractionDialogAPI dialog) {
        var channel = currentChannel(com.fs.starfarer.api.Global.getSector());
        return channel == null ? null : channel.scavengerChart(dialog);
    }

    public static String buyScavengerChart(InteractionDialogAPI dialog, String revision) {
        var channel = currentChannel(com.fs.starfarer.api.Global.getSector());
        return channel == null ? "请在联机恢复后重新核对航图。" : channel.buyScavengerChart(dialog, revision);
    }

    private static CareerChannel currentChannel(SectorAPI sector) {
        var manager = sector == null ? null : sector.getIntelManager();
        if (manager == null) return null;
        var entries = manager.getIntel(CoopCareerIntel.class);
        if (entries == null) return null;
        for (var item : entries) {
            if (item instanceof CoopCareerIntel intel && intel.channel != null) return intel.channel;
        }
        return null;
    }

    static CareerChannel blueprintChannel(SectorAPI sector) {
        var channel = currentChannel(sector);
        return channel != null && channel.blueprintReady(sector) ? channel : null;
    }

    public static void blueprintSearch(SectorAPI sector, InteractionDialogAPI dialog, boolean finished) {
        var channel = currentChannel(sector);
        if (channel != null) channel.blueprintSearch(sector, dialog, finished);
    }

    public static boolean roomMining(SectorAPI sector,InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,boolean perform) {
        var channel=currentChannel(sector);
        return channel!=null && channel.roomMining(sector,dialog,scopes,perform);
    }

    public static boolean roomOfficerPod(SectorAPI sector,InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,boolean open) {
        var channel=currentChannel(sector);
        if(channel==null)return false;
        String player=channel.activeLocalPlayer(sector);
        if(player==null) {
            var world=sector.getMemoryWithoutUpdate();
            if(world==null || !world.getBoolean(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG)
                    || !(sector.getPersistentData().get(coop.seed.CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String local))return false;
            player=local;
        }
        final String owner=player;
        return CoopOfficerPod.available(sector,dialog,scopes,owner,channel::wreckOperation,()->owner.equals(channel.activeLocalPlayer(sector)),open);
    }

    public static void reportGuestMercenaryPatrol(SectorAPI sector, GuestMercenaryPatrolReport.Purchase purchase) {
        var channel = currentChannel(sector);
        if (channel != null) channel.reportGuestMercenaryPatrol(sector,purchase);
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

    @Override public boolean doesButtonHaveConfirmDialog(Object id) {
        return id instanceof Action action && (
                (CareerAssetCheckpoint.CREDIT_CARD.equals(action.card.id()) || action.card.id().startsWith(CareerAssetCheckpoint.CREDIT_REVIEW_CARD))
                && "CONFIRM_CREDITED".equals(action.choice.id())
                || action.card.id().startsWith(NexPersonalOutposts.PREFIX+"active.")
                && Set.of("scuttle","dismantle").contains(action.choice.id())
                || action.card.id().startsWith(NexSalvationJourney.PREFIX) && NexSalvationJourney.ABANDON.equals(action.choice.id())
                || action.card.id().startsWith(NexMissionWork.PREFIX) && NexMissionWork.STATION_ABANDON.equals(action.choice.id()));
    }

    @Override public void createConfirmationPrompt(Object id,TooltipMakerAPI prompt) {
        if (id instanceof Action action && doesButtonHaveConfirmDialog(id))
            prompt.addPara("确认"+action.choice.label()+"？",0f);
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
