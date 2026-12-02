package coop.time;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import coop.campaign.CoopCommissionSync;
import coop.career.PersonalCommissions;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopCommissionContactClockTest {
    private final SettingsAPI original = Global.getSettings();
    private final Set<Object> options = new LinkedHashSet<>();
    private boolean menu, confirm;
    private CoreUITabId tab;
    private String post = Ranks.POST_STATION_COMMANDER, marketFaction = "hegemony";
    private Object escape;
    private CampaignUIAPI ui;
    private InteractionDialogAPI dialog;

    @BeforeEach void setUp() {
        Global.setSettings(ApiProxies.whiteSettings());
        var rules = new RuleBasedInteractionDialogPluginImpl();
        var faction = proxy(FactionAPI.class, (m, args) -> m.equals("getId") ? "hegemony" : null);
        var person = proxy(PersonAPI.class, (m, args) -> switch (m) {
            case "getPostId" -> post;
            case "getFaction" -> faction;
            default -> null;
        });
        var market = proxy(MarketAPI.class, (m, args) -> m.equals("getFactionId") ? marketFaction : null);
        var target = proxy(SectorEntityToken.class, (m, args) -> switch (m) {
            case "getActivePerson" -> person;
            case "getMarket" -> market;
            default -> null;
        });
        var panel = proxy(OptionPanelAPI.class, (m, args) -> switch (m) {
            case "hasOption" -> options.contains(args[0]);
            case "addOption" -> { options.add(args[1]); yield null; }
            case "removeOption" -> { options.remove(args[0]); yield null; }
            case "setShortcut" -> { if (Integer.valueOf(1).equals(args[1])) escape = args[0]; yield null; }
            case "getOptionDataBeingConfirmed" -> confirm ? "storyPoint" : null;
            default -> null;
        });
        dialog = proxy(InteractionDialogAPI.class, (m,args) -> switch(m) {
            case "getInteractionTarget" -> target;
            case "getOptionPanel" -> panel;
            case "getPlugin" -> rules;
            default -> null;
        });
        ui = proxy(CampaignUIAPI.class, (m,args) -> switch(m) {
            case "getCurrentInteractionDialog" -> dialog;
            case "getCurrentCoreTab" -> tab;
            case "isShowingMenu" -> menu;
            default -> null;
        });
    }

    @AfterEach void restore() { Global.setSettings(original); }

    @Test void allowsReadingSigningCancellingAndResigningAtTheIssuer() {
        for (var id : List.of("cmsn_askCommission", "cmsn_continueMeetsReq", "cmsn_accept",
                "cmsn_cancel", "cmsn_resignCommission", "cmsn_resignCancel", "cmsn_resignConfirm",
                PersonalCommissions.BACK)) {
            options.clear();
            options.add(id);
            assertTrue(CoopMarketTradePolicy.continuesWorldForCommission(ui), id);
            CoopCommissionSync.gateGuestOptions(ui);
            assertTrue(options.contains(id));
            assertTrue(options.contains("cutCommLink"));
        }
    }

    @Test void unrelatedStoryCoreTabsAndConfirmDelegatesKeepTheirExistingPause() {
        options.add("cutCommLink");
        options.add("storyDecision");
        assertFalse(CoopMarketTradePolicy.continuesWorldForCommission(ui));
        options.add("cmsn_accept");
        menu = true;
        assertFalse(CoopMarketTradePolicy.continuesWorldForCommission(ui));
        menu = false;
        tab = CoreUITabId.INTEL;
        assertFalse(CoopMarketTradePolicy.continuesWorldForCommission(ui));
        tab = null;
        confirm = true;
        assertFalse(CoopMarketTradePolicy.continuesWorldForCommission(ui));
    }

    @Test void restoredWrongFactionOrMissingPostKeepsAnExitAndCannotSign() {
        options.add("cmsn_accept");
        marketFaction = "tritachyon";
        assertFalse(PersonalCommissions.isIssuerContact(dialog));
        assertFalse(CoopMarketTradePolicy.continuesWorldForCommission(ui));
        CoopCommissionSync.gateGuestOptions(ui);
        assertEquals(Set.of("cutCommLink"), options);
        marketFaction = "hegemony";
        post = null;
        assertFalse(PersonalCommissions.isIssuerContact(dialog));
        options.add("cmsn_resignConfirm");
        CoopCommissionSync.gateGuestOptions(ui);
        assertEquals(Set.of("cutCommLink"), options);
    }

    @Test void hostAndGuestBindEscapeToTheDisplayedPoliteOption() {
        options.add("cmsn_resignCommission");
        options.add("cutCommLinkPolite");
        CoopCommissionSync.ensureIssuerExit(ui);
        assertEquals("cutCommLinkPolite", escape);
        escape = null;
        CoopCommissionSync.gateGuestOptions(ui);
        assertEquals("cutCommLinkPolite", escape);
        assertEquals(Set.of("cmsn_resignCommission", "cutCommLinkPolite"), options);
    }
}
