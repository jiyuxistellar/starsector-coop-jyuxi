package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.missions.SwordOfEventide;

import java.util.Set;

/** Applies the stock invitation refusal at Eventide. */
final class NativeEventideInvitation {
    static final String REF = "$soe_ref";
    static final String CHOICE = "DECLINE_EVENTIDE_INVITATION";
    static final String MARKET = "eventide";
    static final String INVITATION = "$soe_invitedToBall";
    static final String COMPLETE = "$soe_completed";
    private static final Set<String> NATIVE_INPUT = Set.of("soe_arriveAttendNow", "soe_arriveAttendNever", "soe_deleteInvite",
            "soe_duelAccept", "soe_duelNo", "soe_duelNoLeave1", "soe_duelNoLeave2", "soe_duelWhoBarbarian",
            "soe_duelPrepSword", "soe_duelPrepStudied", "soe_duelTutorialStart", "soe_duelPrepReady", "soe_duelPrepDone",
            "soe_duelPrepLeave", "soe_duelLeaveGo", "soe_duelPrepLeaveDatingSim", "soe_duelPrepLeaveRude",
            NativeEventideDuelExit.OPTION, "soe_duelStart", "soe_fightWin2", "soe_fightWinMaybe", "soe_fightWinDatingSim",
            "soe_fightWinRude", "soe_fightWinPrevail", "soe_fightLoseParty", "soe_fightLoseDatingSim", "soe_fightLoseRude", "soe_fightLoseLeave");

    private NativeEventideInvitation() { }

    static boolean isNativeInput(String option) {
        return option != null && NATIVE_INPUT.contains(option);
    }

    static MarketAPI available(SectorAPI sector, SwordOfEventide mission) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || memory.get(REF) != mission || memory.getBoolean(COMPLETE)
                || memory.contains(SwordOfEventide.SOE_MUSIC_STATE)
                || mission.getCurrentStage() != SwordOfEventide.Stage.GO_TO_EVENTIDE
                || mission.isEnding() || mission.isEnded()) return null;
        var market = destination(sector, mission);
        if (market == null) return null;
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        if (dialog != null && dialog.getInteractionTarget() != null && dialog.getInteractionTarget().getMarket() == market
                && (dialog.getOptionPanel() == null || !(dialog.getOptionPanel().hasOption("soe_deleteInvite")
                || dialog.getOptionPanel().hasOption("soe_arriveAttendNever")))) return null;
        return market;
    }

    static MarketAPI destination(SectorAPI sector, SwordOfEventide mission) {
        var economy = sector.getEconomy();
        var market = economy == null ? null : economy.getMarket(MARKET);
        if (market == null || !market.isInEconomy() || !market.getMemoryWithoutUpdate().getBoolean(INVITATION)) return null;
        return mission.getData(SwordOfEventide.Stage.GO_TO_EVENTIDE).important.stream()
                .anyMatch(role -> role.market == market && INVITATION.equals(role.flag)) ? market : null;
    }

    static boolean decline(SectorAPI sector, SwordOfEventide mission) {
        if (available(sector, mission) == null) return false;
        sector.getMemoryWithoutUpdate().set(COMPLETE, true);
        mission.checkStageChangesAndTriggers(null, null);
        return completed(mission);
    }

    static boolean completed(SwordOfEventide mission) {
        var result = mission.getResult();
        // The original stage connection removes the completion flag during successful cleanup.
        return mission.getCurrentStage() == SwordOfEventide.Stage.COMPLETED && result != null && result.success
                && (mission.isEnding() || mission.isEnded());
    }
}
