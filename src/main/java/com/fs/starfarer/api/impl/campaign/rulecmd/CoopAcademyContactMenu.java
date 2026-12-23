package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;
import java.util.List;
import java.util.Map;

/** Binds the guest's Academy reception options to the room's matching career card. */
public final class CoopAcademyContactMenu extends BaseCommandPlugin {
    private static final String PREFIX = "coopAcademy.";
    private static final Map<String, String> STORY_ACTIONS = Map.of(
            "goToGA_barEvent4", "ACCEPT_INVITATION",
            "gaIntro2_leaveWithCore", "RECOVER_SURVEY_CORE",
            "gaMeetingAccept", "INTRO",
            "gaMeetingDecline", "INTRO_DECLINE",
            "gaPZ_introCont9", "ZIGGURAT",
            "gaATG_introWrap1", "GATES");

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> scopes) {
        if (dialog == null || params.size() != 1) return false;
        String action = params.get(0).getString(scopes);
        if ("show".equals(action)) return CoopCareerIntel.academyContactMenu(Global.getSector(), dialog, "");
        if ("research".equals(action)) return CoopCareerIntel.academyContactMenu(Global.getSector(), dialog, "RESEARCH_MENU");
        if ("bairdMessage".equals(action)) return CoopCareerIntel.academyContactMenu(Global.getSector(), dialog, "BAIRD");
        if ("bairdShuttle".equals(action)) return CoopCareerIntel.academyContactMenu(Global.getSector(), dialog, "BAIRD_MEET");
        var local = scopes.get(MemKeys.LOCAL);
        String selection = local == null ? null : local.getString("$option");
        if (selection == null) return false;
        String chapter = selection.startsWith(PREFIX) ? selection.substring(PREFIX.length()) : STORY_ACTIONS.get(selection);
        if (chapter == null || chapter.isBlank()) return false;
        if ("matches".equals(action)) return true;
        if (!"select".equals(action)) return false;
        if (CoopCareerIntel.academyContactMenu(Global.getSector(), dialog, chapter)) return true;
        // The guest may disconnect between PopulateOptions and DialogOptionSelected.
        // Do not fall through to the local BeginMission or keep the two stale choices.
        if (!"gaMeetingAccept".equals(selection) && !"gaMeetingDecline".equals(selection)) return false;
        dialog.getOptionPanel().clearOptions();
        dialog.getOptionPanel().addOption("结束会谈","gaMeetingEnd");
        dialog.getTextPanel().addPara("联机会话或停靠已变化，本次未提交。重新连入后可再联系学院。");
        return true;
    }
}
