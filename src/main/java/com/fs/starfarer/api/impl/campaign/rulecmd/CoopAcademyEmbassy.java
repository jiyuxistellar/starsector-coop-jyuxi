package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

public final class CoopAcademyEmbassy extends BaseCommandPlugin {
    private static final String PREFIX = "coopEmbassy.";
    private static final Map<String, String> NATIVE = Map.of("gaATG_getScanner5", "SCANNER", "gaATG_contactYaribay4", "YARIBAY",
            "gaATG_daudMeetingSetupEnd", "REQUEST_DAUD", "gaATG_daudMeeting14", "MEET_DAUD",
            "gaATG_zalMissionHubD2", "KANTA_TOKEN");

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> scopes) {
        if (dialog == null || params.size() != 1) return false;
        String command = params.get(0).getString(scopes);
        if ("show".equals(command)) return CoopCareerIntel.academyEmbassyMenu(Global.getSector(), dialog, "");
        var memory = scopes.get(MemKeys.LOCAL);
        var option = memory == null ? null : memory.getString("$option");
        if (option == null) return false;
        if ("reserved".equals(command)) return NATIVE.containsKey(option) && CoopCareerIntel.holdsGuestKantaNegotiation(Global.getSector());
        String action = option.startsWith(PREFIX) ? option.substring(PREFIX.length())
                : NATIVE.containsKey(option) ? "ACADEMY_GATE." + NATIVE.get(option) : null;
        if (action == null) return false;
        return "matches".equals(command) || "select".equals(command)
                && CoopCareerIntel.academyEmbassyMenu(Global.getSector(), dialog, action);
    }
}
