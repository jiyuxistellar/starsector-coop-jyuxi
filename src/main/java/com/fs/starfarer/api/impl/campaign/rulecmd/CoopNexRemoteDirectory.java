package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;
import coop.career.NexRemoteContacts;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class CoopNexRemoteDirectory extends PaginatedOptions {
    private static final String EXIT = "exerelinMarketSpecial";
    private final Map<String, MarketAPI> listed = new LinkedHashMap<>();
    private SectorAPI sector;
    private String actor;

    @Override public boolean execute(String rule, InteractionDialogAPI interaction, List<Token> params, Map<String, MemoryAPI> scopes) {
        if (interaction == null || interaction.getInteractionTarget() == null || params.size() != 1) return false;
        var current = Global.getSector();
        String player = CoopCareerIntel.activeLocalPlayer(current);
        var markets = NexRemoteContacts.available(current, player);
        if ("available".equals(params.get(0).getString(scopes))) return !markets.isEmpty();
        if (!"open".equals(params.get(0).getString(scopes)) || markets.isEmpty()) return false;
        sector = current;
        actor = player;
        dialog = interaction;
        memoryMap = scopes;
        originalPlugin = interaction.getPlugin();
        listed.clear();
        options.clear();
        optionsAllPages.clear();
        currPage = 0;
        for (var market : markets) {
            String key = "coopNexRemotePort." + listed.size();
            listed.put(key, market);
            addOption(market.getName(), key);
        }
        addOptionAllPages("返回", EXIT);
        interaction.setPlugin(this);
        init(interaction);
        showOptions();
        return true;
    }

    @Override public void optionSelected(String text, Object data) {
        var market = listed.get(data);
        if (market == null) {
            super.optionSelected(text, data);
            return;
        }
        if (Global.getSector() != sector || NexRemoteContacts.available(sector, actor).stream().noneMatch(port -> port == market)) {
            dialog.getTextPanel().addPara("该殖民地的远程通讯权限已变化。");
            super.optionSelected(null, EXIT);
            return;
        }
        dialog.setPlugin(originalPlugin);
        dialog.showCommDirectoryDialog(market.getCommDirectory());
    }
}
