package coop.campaign;
import com.fs.starfarer.api.campaign.*;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11BZCommissionGateTest {
    @Test void guestProtectionOnlyRemovesCommissionOptionsAndKeepsOtherNexActions() {
        var options=new LinkedHashSet<>(List.of("cmsn_askCommission","cmsn_accept","cmsn_resignCommission","cmsn_resignConfirm","nex_fleet_request","marketOpenCoreUI","cutCommLink"));
        var panel=(OptionPanelAPI)Proxy.newProxyInstance(OptionPanelAPI.class.getClassLoader(),new Class[]{OptionPanelAPI.class},(p,m,a)->switch(m.getName()){
            case "hasOption"->options.contains(a[0]);case "removeOption"->{options.remove(a[0]);yield null;}default->null;});
        var dialog=(InteractionDialogAPI)Proxy.newProxyInstance(InteractionDialogAPI.class.getClassLoader(),new Class[]{InteractionDialogAPI.class},(p,m,a)->m.getName().equals("getOptionPanel")?panel:null);
        var ui=(CampaignUIAPI)Proxy.newProxyInstance(CampaignUIAPI.class.getClassLoader(),new Class[]{CampaignUIAPI.class},(p,m,a)->m.getName().equals("getCurrentInteractionDialog")?dialog:null);
        CoopCommissionSync.gateGuestOptions(ui);assertEquals(Set.of("nex_fleet_request","marketOpenCoreUI","cutCommLink"),options);
        CoopCommissionSync.gateGuestOptions(ui);assertEquals(3,options.size());
    }
    @Test void unavailableUiDoesNotInterruptTheInteractionPump() {
        var ui=(CampaignUIAPI)Proxy.newProxyInstance(CampaignUIAPI.class.getClassLoader(),new Class[]{CampaignUIAPI.class},(p,m,a)->{throw new UnsupportedOperationException("transition");});
        assertDoesNotThrow(()->CoopCommissionSync.gateGuestOptions(ui));assertDoesNotThrow(()->CoopCommissionSync.gateGuestOptions(null));
    }
    @Test void guestCanLeaveNormalAndPoliteCommissionConversationsWithEscape() {
        for (String leave : List.of("cutCommLink", "cutCommLinkPolite")) {
            ExitOptions options = new ExitOptions("cmsn_askCommission", leave);
            CoopCommissionSync.gateGuestOptions(options.ui());
            assertEquals(Set.of(leave), options.ids);
            assertEquals(leave, options.enabled);
            assertEquals(leave, options.shortcut);
            assertEquals(1, options.shortcutKey, "ESC must target the real option id");
        }
    }
    @Test void restoredCommissionConfirmationKeepsCancelAndGetsAnExit() {
        ExitOptions options = new ExitOptions("cmsn_accept", "cmsn_cancel");
        CoopCommissionSync.gateGuestOptions(options.ui());
        assertEquals(Set.of("cmsn_cancel", "cutCommLink"), options.ids);
        assertEquals("cutCommLink", options.enabled);
        assertEquals("cutCommLink", options.shortcut);
        assertEquals(1, options.shortcutKey);
        CoopCommissionSync.gateGuestOptions(options.ui());
        assertEquals(2, options.ids.size(), "repeated frames must not duplicate Leave");
    }
    @Test void restoredContinueAndResignationPagesAlsoHaveAnExit() {
        for (String stage : List.of("cmsn_continueMeetsReq", "cmsn_resignConfirm",
                "cmsn_resignCancel")) {
            ExitOptions options = new ExitOptions(stage);
            CoopCommissionSync.gateGuestOptions(options.ui());
            assertTrue(options.ids.contains("cutCommLink"), stage);
            assertEquals("cutCommLink", options.shortcut);
            assertEquals(1, options.shortcutKey);
            assertFalse(options.ids.contains("cmsn_resignConfirm"),
                    "guest must not be able to mutate the host's commission");
        }
    }
    @Test void unrelatedPersonConversationRemainsUntouched() {
        ExitOptions options = new ExitOptions("cutCommLink", "nex_fleet_request");
        CoopCommissionSync.gateGuestOptions(options.ui());
        assertEquals(Set.of("cutCommLink", "nex_fleet_request"), options.ids);
        assertNull(options.shortcut);
        assertNull(options.enabled);
    }
    private static final class ExitOptions {
        private final Set<String> ids = new LinkedHashSet<>();
        private String enabled;
        private String shortcut;
        private int shortcutKey;
        ExitOptions(String... initial) { ids.addAll(List.of(initial)); }
        CampaignUIAPI ui() {
            var panel=(OptionPanelAPI)Proxy.newProxyInstance(OptionPanelAPI.class.getClassLoader(),
                    new Class[]{OptionPanelAPI.class},(p,m,a)->switch(m.getName()) {
                        case "hasOption" -> ids.contains(a[0]);
                        case "removeOption" -> { ids.remove(a[0]); yield null; }
                        case "addOption" -> { ids.add((String)a[1]); yield null; }
                        case "setEnabled" -> { enabled=(String)a[0]; yield null; }
                        case "setShortcut" -> {
                            shortcut=(String)a[0]; shortcutKey=(Integer)a[1]; yield null;
                        }
                        default -> null;
                    });
            var dialog=(InteractionDialogAPI)Proxy.newProxyInstance(
                    InteractionDialogAPI.class.getClassLoader(),new Class[]{InteractionDialogAPI.class},
                    (p,m,a)->m.getName().equals("getOptionPanel")?panel:null);
            return (CampaignUIAPI)Proxy.newProxyInstance(CampaignUIAPI.class.getClassLoader(),
                    new Class[]{CampaignUIAPI.class},
                    (p,m,a)->m.getName().equals("getCurrentInteractionDialog")?dialog:null);
        }
    }
}
