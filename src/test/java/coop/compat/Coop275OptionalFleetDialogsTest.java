package coop.compat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import exerelin.campaign.battle.NexFleetInteractionDialogPluginImpl;
import org.magiclib.bounty.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.Stream;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Original optional JAR classes with API worlds; no rendered game or multiplayer acceptance. */
class Coop275OptionalFleetDialogsTest {
    SettingsAPI oldSettings;
    SectorAPI oldSector;
    FactoryAPI oldFactory;
    Object oldCoordinator;
    boolean oldChecked, oldBountiesEnabled;
    final Map<String, String> versions = new HashMap<>(Map.of("nexerelin", "0.12.2d", "MagicLib", "1.5.6", "lw_lazylib", "3.0.0"));
    boolean failPicker;
    ModManagerAPI manager;

    @BeforeEach void setup() throws Exception {
        oldSettings = Global.getSettings(); oldSector = Global.getSector(); oldFactory = Global.getFactory();
        Global.setFactory(api(FactoryAPI.class, (m, a) -> m.equals("createCargo") ? api(CargoAPI.class, (n, b) -> null) : null));
        manager = api(ModManagerAPI.class, (m, a) -> switch (m) {
            case "isModEnabled" -> versions.containsKey(a[0]);
            case "getModSpec" -> api(ModSpecAPI.class, (n, b) -> n.equals("getVersion") ? versions.get(a[0]) : n.equals("getId") ? a[0] : null);
            default -> null;
        });
        Global.setSettings(api(SettingsAPI.class, (m, a) -> switch (m) {
            case "getModManager" -> manager;
            case "getScriptClassLoader" -> getClass().getClassLoader();
            case "getColor" -> java.awt.Color.WHITE;
            case "getInstanceOfScript" -> {
                if (a[0].equals("org.magiclib.bounty.MagicBountyCampaignPlugin")) {
                    if (failPicker) throw new IllegalStateException("fixture picker failure");
                    yield new MagicBountyCampaignPlugin();
                }
                if (a[0].equals(CoopNexerelinCompat.NEX_FLEET_DIALOG_CLASS)) yield new NexFleetInteractionDialogPluginImpl();
                yield null;
            }
            default -> null;
        }));
        var player = api(CampaignFleetAPI.class, (m, a) -> m.equals("getFleetData")
                ? api(FleetDataAPI.class, (n, b) -> n.equals("getMembersListCopy") ? List.of() : null) : null);
        Global.setSector(api(SectorAPI.class, (m, a) -> switch (m) {
            case "getPlayerFleet" -> player;
            case "getClock" -> api(CampaignClockAPI.class, (n, b) -> null);
            default -> null;
        }));
        var singleton = MagicBountyCoordinator.class.getDeclaredField("instance"); singleton.setAccessible(true);
        oldCoordinator = singleton.get(null); singleton.set(null, null);
        var checked = org.magiclib.util.MagicVariables.class.getDeclaredField("checkedBounties"); checked.setAccessible(true);
        oldChecked = checked.getBoolean(null); checked.setBoolean(null, true);
        oldBountiesEnabled = org.magiclib.util.MagicVariables.MagicBountiesEnabled;
        org.magiclib.util.MagicVariables.MagicBountiesEnabled = false;
    }

    @AfterEach void reset() throws Exception {
        var singleton = MagicBountyCoordinator.class.getDeclaredField("instance"); singleton.setAccessible(true); singleton.set(null, oldCoordinator);
        var checked = org.magiclib.util.MagicVariables.class.getDeclaredField("checkedBounties"); checked.setAccessible(true); checked.setBoolean(null, oldChecked);
        org.magiclib.util.MagicVariables.MagicBountiesEnabled = oldBountiesEnabled;
        Global.setSettings(oldSettings); Global.setSector(oldSector); Global.setFactory(oldFactory);
    }

    static <T> T raw(Class<T> type) throws Exception {
        var f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); f.setAccessible(true);
        return (T) ((sun.misc.Unsafe) f.get(null)).allocateInstance(type);
    }
    static void set(Object receiver, String name, Object value) throws Exception {
        var f = receiver.getClass().getDeclaredField(name); f.setAccessible(true); f.set(receiver, value);
    }
    static InteractionDialogAPI dialog(OptionPanelAPI panel) {
        return api(InteractionDialogAPI.class, (m, a) -> m.equals("getOptionPanel") ? panel : null);
    }

    @TestFactory Stream<DynamicTest> nativeInheritedChoicesUseAlreadyAcceptedConsent() {
        return Stream.of(NexFleetInteractionDialogPluginImpl.class, MagicBountyFleetInteractionDialogPlugin.class)
                .map(type -> DynamicTest.dynamicTest(type.getSimpleName(), () -> {
                    assertEquals(FleetInteractionDialogPluginImpl.class, type.getMethod("optionSelected", String.class, Object.class).getDeclaringClass());
                    var plugin = raw(type); var wrapper = new CoopFleetInteractionDialogWrapper(plugin, null);
                    wrapper.attachExisting(dialog(api(OptionPanelAPI.class, (m, a) -> m.equals("optionHasConfirmDelegate") ? true : null)));
                    assertTrue(wrapper.canStageAcceptedEngage(OptionId.ENGAGE));
                    assertTrue(wrapper.canRelayContinuationOption(OptionId.LET_THEM_GO));
                    assertTrue(wrapper.canRelayContinuationOption(OptionId.CONTINUE_LOOT));
                    assertFalse(wrapper.canStageAcceptedEngage(OptionId.FORCE_ENGAGE));
                    assertFalse(wrapper.canRelayContinuationOption(OptionId.RECOVERY_SELECT));
                }));
    }

    @Test void actualNativePanelLookupIsNotAConfirmationForNexOrMagic() throws Exception {
        Class<?> panelClass = Class.forName("com.fs.starfarer.ui.newui.OoOO");
        OptionPanelAPI panel = (OptionPanelAPI) raw(panelClass);
        var nativeRow = Class.forName("com.fs.starfarer.ui.newui.OoOO$o").getConstructor(String.class, Object.class, java.awt.Color.class, String.class)
                .newInstance("加入战斗", OptionId.ENGAGE, java.awt.Color.WHITE, null);
        var rows = new IdentityHashMap<Object, Object>(); rows.put(raw(Class.forName("com.fs.starfarer.ui.n")), nativeRow);
        var maps = java.util.Arrays.stream(panelClass.getDeclaredFields())
                .filter(f -> f.getGenericType().getTypeName().equals(
                    "java.util.Map<com.fs.starfarer.ui.n, com.fs.starfarer.ui.newui.OoOO$o>")).toList();
        assertEquals(1,maps.size());
        var field=maps.get(0); field.setAccessible(true); field.set(panel, rows);
        assertTrue(panel.hasOption(OptionId.ENGAGE)); assertTrue(panel.optionHasConfirmDelegate(OptionId.ENGAGE));
        for (var plugin : List.of(raw(NexFleetInteractionDialogPluginImpl.class), raw(MagicBountyFleetInteractionDialogPlugin.class))) {
            var wrapped = new CoopFleetInteractionDialogWrapper(plugin, null); wrapped.attachExisting(dialog(panel));
            assertTrue(wrapped.canStageAcceptedEngage(OptionId.ENGAGE));
        }
        versions.put("nexerelin", "0.12.2d");
        var nex = new CoopFleetInteractionDialogWrapper(raw(NexFleetInteractionDialogPluginImpl.class), null);
        nex.attachExisting(dialog(panel));
        assertTrue(nex.canStageAcceptedEngage(OptionId.ENGAGE));
        assertTrue(nex.canRelayContinuationOption(OptionId.RECOVERY_CONTINUE));
        assertTrue(nex.canRelayContinuationOption(OptionId.CONTINUE_LOOT));
        nex.attachExisting(dialog(api(OptionPanelAPI.class, (m, a) -> m.equals("optionHasConfirmDelegate") ? true : null)));
        assertFalse(nex.canStageAcceptedEngage(OptionId.FORCE_ENGAGE));
    }

    @Test void unknownVersionsAndCustomSubclassesKeepLocalConfirmation() throws Exception {
        versions.put("nexerelin", "0.12.3"); versions.put("MagicLib", "1.5.7");
        for (var plugin : List.of(raw(NexFleetInteractionDialogPluginImpl.class), raw(MagicBountyFleetInteractionDialogPlugin.class))) {
            var wrapped = new CoopFleetInteractionDialogWrapper(plugin, null);
            wrapped.attachExisting(dialog(api(OptionPanelAPI.class, (m, a) -> m.equals("optionHasConfirmDelegate") ? true : null)));
            assertFalse(wrapped.canStageAcceptedEngage(OptionId.ENGAGE));
            assertFalse(wrapped.canRelayContinuationOption(OptionId.LET_THEM_GO));
        }
    }

    void activeBounty(String flagship) throws Exception {
        org.magiclib.util.MagicVariables.MagicBountiesEnabled = true;
        var bounty = raw(ActiveBounty.class); set(bounty, "flagshipId", flagship); set(bounty, "bountyKey", "native-bounty");
        set(bounty, "bountyCreatedTimestamp", Long.valueOf(0));
        set(bounty, "stage", ActiveBounty.Stage.Accepted);
        var coordinator = raw(MagicBountyCoordinator.class);
        set(coordinator, "activeBountiesByKey", new LinkedHashMap<>(Map.of("native-bounty", bounty)));
        var singleton = MagicBountyCoordinator.class.getDeclaredField("instance"); singleton.setAccessible(true); singleton.set(null, coordinator);
    }
    CampaignFleetAPI target(String id) {
        return api(CampaignFleetAPI.class, (m, a) -> m.equals("getFlagship")
                ? api(com.fs.starfarer.api.fleet.FleetMemberAPI.class, (n, b) -> n.equals("getId") ? id : null) : null);
    }

    @Test void magicBountyKeepsItsActualNativeContextWhenNexIsAlsoEnabled() throws Exception {
        activeBounty("bounty-flagship");
        assertDoesNotThrow(() -> CoopOptionalFleetDialogs.magic(manager, target("bounty-flagship")));
        var chosen = CoopNexerelinCompat.createNativeFleetInteractionPlugin(manager, target("bounty-flagship"));
        assertInstanceOf(MagicBountyFleetInteractionDialogPlugin.class, chosen);
        assertInstanceOf(MagicBountyFleetEncounterContext.class, chosen.getContext());
    }
    @Test void nonBountyTargetAndDisabledBountySubsystemKeepNexContext() throws Exception {
        activeBounty("different-flagship");
        assertDoesNotThrow(() -> { new NexFleetInteractionDialogPluginImpl(); });
        assertNull(assertDoesNotThrow(() -> CoopOptionalFleetDialogs.magic(manager, target("not-a-bounty"))));
        assertTrue(CoopNexerelinCompat.inspect(manager).enabled());
        assertInstanceOf(NexFleetInteractionDialogPluginImpl.class, Global.getSettings().getInstanceOfScript(CoopNexerelinCompat.NEX_FLEET_DIALOG_CLASS));
        var chosen = CoopNexerelinCompat.createNativeFleetInteractionPlugin(manager, target("not-a-bounty"));
        assertInstanceOf(NexFleetInteractionDialogPluginImpl.class, chosen);
        assertEquals("exerelin.campaign.battle.NexFleetEncounterContext", chosen.getContext().getClass().getName());
        var singleton = MagicBountyCoordinator.class.getDeclaredField("instance"); singleton.setAccessible(true); singleton.set(null, null);
        org.magiclib.util.MagicVariables.MagicBountiesEnabled = false;
        assertInstanceOf(NexFleetInteractionDialogPluginImpl.class, CoopNexerelinCompat.createNativeFleetInteractionPlugin(manager, target("npc")));
    }
    @Test void failedSpecializedPickerLeavesSelectionToEngineInsteadOfReplacingIt() throws Exception {
        activeBounty("bounty-flagship"); failPicker = true;
        assertNull(CoopNexerelinCompat.createNativeFleetInteractionPlugin(manager, target("bounty-flagship")));
    }
}
