package coop.time;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CoreUITabId;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Stock BarCMD writes the only option that may lift the shared screen pause. */
class CoopBarContinuationPolicy114Test {
    private static final class View {
        final Set<Object> options = new LinkedHashSet<>();
        final BarCMD nativeBar = new BarCMD();
        InteractionDialogPlugin plugin = nativeBar;
        final MarketAPI market = api(MarketAPI.class, (method, args) -> null);
        final SectorEntityToken station = api(SectorEntityToken.class, (method, args) ->
                method.equals("getMarket") ? market : null);
        SectorEntityToken target = station;
        CoreUITabId tab;
        boolean menu, confirmationDelegate;
        Object confirming;
        final OptionPanelAPI panel = api(OptionPanelAPI.class, (method, args) -> switch (method) {
            case "clearOptions" -> { options.clear(); yield null; }
            case "addOption" -> { options.add(args[1]); yield null; }
            case "hasOption" -> options.contains(args[0]);
            case "getOptionDataBeingConfirmed" -> confirming;
            case "optionHasConfirmDelegate" -> confirmationDelegate;
            default -> null;
        });
        final InteractionDialogAPI dialog = api(InteractionDialogAPI.class, (method, args) -> switch (method) {
            case "getPlugin" -> plugin;
            case "getInteractionTarget" -> target;
            case "getOptionPanel" -> panel;
            default -> null;
        });
        final CampaignUIAPI ui = api(CampaignUIAPI.class, (method, args) -> switch (method) {
            case "getCurrentInteractionDialog" -> dialog;
            case "isShowingDialog" -> true;
            case "getCurrentCoreTab" -> tab;
            case "isShowingMenu" -> menu;
            default -> null;
        });

        View() throws ReflectiveOperationException {
            var field = BarCMD.class.getDeclaredField("dialog");
            field.setAccessible(true);
            field.set(nativeBar, dialog);
            options.add("barLeave");
        }

        boolean continuesWorld() {
            return CoopMarketTradePolicy.continuesWorldAfterBarTask(ui);
        }
    }

    @Test void stockAcknowledgementReleasesOnlySharedScreenPause() throws Exception {
        var view = new View();
        assertFalse(view.continuesWorld());
        assertFalse(CoopMarketTradePolicy.declinesBattleInvitation(view.ui));
        view.nativeBar.returningFromEvent(true);
        assertEquals(Set.of("barContinue"), view.options);
        assertTrue(view.continuesWorld());
        assertTrue(CoopMarketTradePolicy.declinesBattleInvitation(view.ui));
        assertFalse(CoopMarketTradePolicy.isTrading(view.ui));
    }

    @Test void lookalikesOrModalStateCannotReleaseSharedScreenPause() throws Exception {
        var view = new View();
        view.nativeBar.returningFromEvent(true);
        view.options.add("barLeave");
        assertFalse(view.continuesWorld());
        view.options.remove("barLeave");
        view.confirming = "barContinue";
        assertFalse(view.continuesWorld());
        view.confirming = null;
        view.confirmationDelegate = true;
        assertFalse(view.continuesWorld());
        view.confirmationDelegate = false;
        view.menu = true;
        assertFalse(view.continuesWorld());
        view.menu = false;
        view.tab = CoreUITabId.INTEL;
        assertFalse(view.continuesWorld());
        view.tab = null;
        view.plugin = api(InteractionDialogPlugin.class, (method, args) -> null);
        assertFalse(view.continuesWorld());
        view.plugin = new BarCMD() {};
        assertFalse(view.continuesWorld());
        view.plugin = view.nativeBar;
        view.target = api(CampaignFleetAPI.class, (method, args) ->
                method.equals("getMarket") ? view.market : null);
        assertFalse(view.continuesWorld());
        view.target = view.station;
        assertTrue(view.continuesWorld());
    }
}
