package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.SwordOfEventide;
import coop.time.CoopMarketTradePolicy;

import java.util.Map;
import java.util.Random;
import java.util.UUID;

/** The last line of Caspian's original bar conversation creates the room's single invitation. */
record NativeEventideBarInvitation(String id, String market) {
    static final String REQUEST = "EVENTIDE_BAR_INVITATION";
    static final String REPLY = "EVENTIDE_BAR_REPLY";
    static final String OPTION = "soe_meetCaspian6";
    static final String ALREADY_INVITED = "$didEventideRaoBall";

    NativeEventideBarInvitation {
        if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException("Eventide invitation request");
        CareerBoard.word(market, 200);
    }

    Map<String, Object> wire() { return Map.of("request", id, "market", market); }

    static NativeEventideBarInvitation read(Map<String, Object> row) {
        return new NativeEventideBarInvitation((String) row.get("request"), (String) row.get("market"));
    }

    static NativeEventideBarInvitation fromDialog(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var ui = sector.getCampaignUI();
        if (ui == null || dialog == null || ui.getCurrentInteractionDialog() != dialog || scopes == null
                || !(dialog.getPlugin() instanceof RuleBasedDialog rules) || !CoopMarketTradePolicy.nativeMarketPlugin(dialog.getPlugin())
                || rules.getMemoryMap() != scopes || scopes.get(MemKeys.GLOBAL) != sector.getMemoryWithoutUpdate()
                || sector.getCharacterData() == null || scopes.get(MemKeys.PLAYER) != sector.getCharacterData().getMemory()
                || dialog.getOptionPanel() == null || !dialog.getOptionPanel().hasOption(OPTION)) return null;
        var target = dialog.getInteractionTarget();
        var speaker = target == null ? null : target.getActivePerson();
        var market = target == null ? null : target.getMarket();
        var local = scopes.get(MemKeys.LOCAL);
        var player = scopes.get(MemKeys.PLAYER);
        if (!originalMarket(market) || market.getPrimaryEntity() != target || scopes.get(MemKeys.MARKET) != market.getMemoryWithoutUpdate()
                || speaker == null || !People.CASPIAN.equals(speaker.getId()) || local == null || !OPTION.equals(local.getString("$option"))
                || player == null || !player.getBoolean("$metDaud") || !player.getBoolean("$metCaspianSang")
                || !Factions.HEGEMONY.equals(player.getString("$fcm_faction"))) return null;
        return new NativeEventideBarInvitation(UUID.randomUUID().toString(), market.getId());
    }

    static boolean originalMarket(MarketAPI market) {
        return market != null && market.isInEconomy() && Factions.HEGEMONY.equals(market.getFactionId());
    }

    static SwordOfEventide begin(MarketAPI market) {
        var spec = Global.getSettings().getMissionSpec("soe");
        if (spec == null || !(spec.createMission() instanceof SwordOfEventide mission) || mission.getClass() != SwordOfEventide.class)
            return null;
        // In RC8 Caspian's closing rule ends his conversation before BeginMission, so he is no longer active.
        mission.setGenRandom(new Random(BarEventManager.getInstance().getSeed(null, null, "")));
        mission.createAndAbortIfFailed(market, false);
        if (mission.isMissionCreationAborted()) return null;
        mission.accept(null, Map.of());
        return mission;
    }
}
