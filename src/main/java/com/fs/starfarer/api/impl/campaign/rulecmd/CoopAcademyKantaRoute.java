package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;

import java.util.List;
import java.util.Map;

/** Relays the native Kanta and Cotton endpoints through the acting fleet's career card. */
public final class CoopAcademyKantaRoute extends BaseCommandPlugin {
    private static final String PREFIX = "coopKanta.";
    private static final Map<String, String> NATIVE = Map.of(
            "gaATG_kantaWrapUp1", "ACADEMY_KANTA.PACT",
            "gaATG_kantaWrapUp2", "ACADEMY_KANTA.PACT",
            "gaATG_epiphanyAskCottonAccept", "ACADEMY_KANTA.ARRANGE",
            "gaATG_meetCottonEnd4", "ACADEMY_KANTA.MEET",
            "gaATG_kantasDenRaidStart", "ACADEMY_GATE_RAID.KANTA",
            "gaATG_cottonRaidStart", "ACADEMY_GATE_RAID.EPIPHANY",
            "gaATG_returnLokeEnd", "ACADEMY_KANTA.DEPART");

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> scopes) {
        if (dialog == null || params.size() != 1) return false;
        var sector = Global.getSector();
        String command = params.get(0).getString(scopes);
        if ("show".equals(command) || "bar".equals(command))
            return CoopCareerIntel.academyKantaMenu(sector, dialog, "", "bar".equals(command));
        if ("tea".equals(command)) return CoopCareerIntel.academyKantaMenu(sector, dialog, "tea", false);
        if ("arrival".equals(command)) return CoopCareerIntel.academyKantaMenu(sector, dialog, "check:ACADEMY_KANTA.DEPART", false);
        var local = scopes.get(MemKeys.LOCAL);
        var option = local == null ? null : local.getString("$option");
        if (option == null) return false;
        if ("reserved".equals(command)) return NATIVE.containsKey(option) && CoopCareerIntel.holdsGuestKantaNegotiation(sector);
        String choice = option.startsWith(PREFIX) ? option.substring(PREFIX.length()) : NATIVE.get(option);
        if (choice == null) return false;
        if ("matches".equals(command)) return true;
        return "select".equals(command) && CoopCareerIntel.academyKantaMenu(sector, dialog, choice, false);
    }
}
