package coop.newgame;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import coop.compat.CoopNexSetupImport;
import coop.config.CoopNexWorldgenData;
import coop.config.CoopOptionsRegistry;
import coop.config.CoopOptionsStore;
import coop.net.CoopConnectionRole;
import coop.net.CoopNetStartupConfig;
import coop.testing.ApiProxies;
import coop.testing.NexWorldgen300;
import coop.testing.ProxyDefaults;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The real menu callback refuses bad invitations before native rules can advance to generation. */
class CoopNexMenuEntry300Test {
    private static final String SEED = "MN-300";
    private static final List<String> PROPERTIES = List.of(
            CoopOptionsRegistry.HOST_PORT,
            CoopOptionsRegistry.CONNECT_HOST,
            CoopOptionsRegistry.CONNECT_PORT,
            CoopOptionsRegistry.PORT_MAPPING,
            CoopOptionsRegistry.RECONNECT_GRACE_SECONDS,
            CoopOptionsRegistry.PASSWORD,
            CoopOptionsRegistry.MAX_GUESTS,
            CoopOptionsRegistry.NEW_GAME_SEED,
            CoopOptionsRegistry.SECTOR_SIZE,
            CoopOptionsRegistry.SECTOR_AGE,
            CoopOptionsRegistry.EXPECTED_CAMPAIGN_ID,
            CoopNexWorldgenData.OPTION,
            CoopNexWorldgenData.IDENTITY_OPTION);

    private final Map<String,String> previousProperties = new LinkedHashMap<>();
    private SettingsAPI previousSettings;

    @BeforeEach
    void rememberAndSetGuestLaunch() {
        previousSettings = Global.getSettings();
        for (String key : PROPERTIES) previousProperties.put(key, System.getProperty(key));
        Global.setSettings(ApiProxies.whiteSettings());
        System.setProperty(CoopOptionsRegistry.HOST_PORT, "");
        System.setProperty(CoopOptionsRegistry.CONNECT_HOST, "127.0.0.1");
        System.setProperty(CoopOptionsRegistry.CONNECT_PORT, "7777");
        System.setProperty(CoopOptionsRegistry.PORT_MAPPING, "off");
        System.setProperty(CoopOptionsRegistry.RECONNECT_GRACE_SECONDS, "60");
        System.setProperty(CoopOptionsRegistry.PASSWORD, "");
        System.setProperty(CoopOptionsRegistry.MAX_GUESTS, "3");
        System.setProperty(CoopOptionsRegistry.NEW_GAME_SEED, SEED);
        System.setProperty(CoopOptionsRegistry.SECTOR_SIZE, "normal");
        System.setProperty(CoopOptionsRegistry.SECTOR_AGE, "mixed");
        System.setProperty(CoopOptionsRegistry.EXPECTED_CAMPAIGN_ID, "");
        System.setProperty(CoopNexWorldgenData.OPTION, NexWorldgen300.profile().encode());
        System.setProperty(CoopNexWorldgenData.IDENTITY_OPTION,
                CoopNexWorldgenData.identity(SEED, "normal", "mixed", ""));
        CoopOptionsStore.system().reload();
    }

    @AfterEach
    void restoreLaunchAndEngineSettings() {
        for (var entry : previousProperties.entrySet()) {
            if (entry.getValue() == null) System.clearProperty(entry.getKey());
            else System.setProperty(entry.getKey(), entry.getValue());
        }
        Global.setSettings(previousSettings);
        CoopOptionsStore.system().reload();
    }

    @Test
    void malformedEncodedProfileCannotAdvanceTheRealContinueCallback() throws Exception {
        System.setProperty(CoopNexWorldgenData.OPTION, "%%%not-base64url%%%");
        Menu menu = new Menu();
        menu.armGuestBoundary();

        assertDoesNotThrow(() -> menu.plugin.optionSelected("继续", "exerelinNGCOptionsDone"));

        menu.assertRefusedBeforeNativeRules();
        assertTrue(menu.messages.get(0).contains("无法应用房主的势力争霸开局设置"));
        assertTrue(menu.messages.get(0).contains("请核对邀请与模组配置后重试"));
    }

    @Test
    void invitationForAnotherWorldStopsBeforeNativeMenuProgression() throws Exception {
        System.setProperty(CoopNexWorldgenData.IDENTITY_OPTION,
                CoopNexWorldgenData.identity("MN-301", "normal", "mixed", ""));
        Menu menu = new Menu();
        menu.armGuestBoundary();

        assertDoesNotThrow(() -> menu.plugin.optionSelected("继续", "exerelinNGCOptionsDone"));

        menu.assertRefusedBeforeNativeRules();
        assertTrue(menu.messages.get(0).contains("邀请的世界设置已经改变"));
    }

    @Test
    void missingNexInstallationProducesAnActionableErrorAndKeepsTheMenu() throws Exception {
        // whiteSettings has no enabled ModManager, while the encoded profile and binding are valid.
        Menu menu = new Menu();
        menu.armGuestBoundary();

        assertDoesNotThrow(() -> menu.plugin.optionSelected("继续", "exerelinNGCOptionsDone"));

        menu.assertRefusedBeforeNativeRules();
        assertTrue(menu.messages.get(0).contains("邀请需要势力争霸 0.12.2c"));
        assertDoesNotThrow(() -> menu.plugin.optionSelected("继续", "exerelinNGCOptionsDone"));
        assertEquals(1, menu.messages.size(), "repeated Continue retains the error without repeating text every click");
        assertTrue(menu.values.isEmpty(), "repeated rejected input still cannot write the native selected-option memory");
    }

    @Test
    void hostImportHelperReturnsBeforeReadingOrWritingAnyMenuOrOptionalDependency() throws Exception {
        System.setProperty(CoopOptionsRegistry.HOST_PORT, "7777");
        System.setProperty(CoopOptionsRegistry.CONNECT_HOST, "");
        System.setProperty(CoopOptionsRegistry.CONNECT_PORT, "");
        System.setProperty(CoopNexWorldgenData.OPTION, "%%%malformed%%%");
        System.setProperty(CoopNexWorldgenData.IDENTITY_OPTION, "wrong-world");
        Menu menu = new Menu();
        // An accidental optional-mod lookup would dereference unavailable settings on this path.
        Global.setSettings(null);

        assertEquals(CoopConnectionRole.HOST, CoopNetStartupConfig.fromSystemProperties().role());
        assertFalse(assertDoesNotThrow(() -> CoopNexSetupImport.applyInvitation(menu.dialog, menu.memory)));

        assertEquals(0, menu.dialogCalls.get(), "host invitation import never touches native dialog state");
        assertTrue(menu.values.isEmpty());
        assertTrue(menu.messages.isEmpty());
    }

    /**
     * Leaves the native superclass uninitialized on purpose. Its normal optionSelected callback
     * writes its private memory, so reaching super instead of refusing the invitation would throw.
     * Only Coop's launch fields are supplied, matching the state established by successful init.
     */
    private static final class Probe extends CoopNewGameDialogPlugin {
        private final MemoryAPI local;

        private Probe(MemoryAPI local) {
            this.local = local;
        }

        @Override
        public Map<String,MemoryAPI> getMemoryMap() {
            return Map.of(MemKeys.LOCAL, local);
        }
    }

    private static final class Menu {
        final Map<String,Object> values = new LinkedHashMap<>();
        final MemoryAPI memory = ApiProxies.memory(values);
        final List<String> messages = new ArrayList<>();
        final AtomicInteger dialogCalls = new AtomicInteger();
        final TextPanelAPI text = proxy(TextPanelAPI.class, (method, arguments) -> {
            if (method.getName().equals("addPara")) messages.add((String) arguments[0]);
            return ProxyDefaults.defaultValue(method.getReturnType());
        });
        final InteractionDialogAPI dialog = proxy(InteractionDialogAPI.class, (method, arguments) -> {
            dialogCalls.incrementAndGet();
            if (method.getName().equals("getTextPanel")) return text;
            throw new AssertionError("a refused invitation must keep the native menu unchanged: " + method.getName());
        });
        final Probe plugin = new Probe(memory);

        void armGuestBoundary() throws Exception {
            CoopNetStartupConfig launch = CoopNetStartupConfig.fromSystemProperties();
            assertEquals(CoopConnectionRole.GUEST, launch.role());
            set(plugin, "config", launch);
            set(plugin, "coopLaunch", true);
            set(plugin, "activeDialog", dialog);
        }

        void assertRefusedBeforeNativeRules() {
            assertEquals(1, messages.size(), "the real Continue callback shows one concrete import error");
            assertTrue(values.isEmpty(), "native new-game selection memory has not advanced");
            assertFalse(messages.get(0).isBlank());
        }
    }

    @FunctionalInterface
    private interface MethodCall {
        Object invoke(java.lang.reflect.Method method, Object[] arguments) throws Throwable;
    }

    private static <T> T proxy(Class<T> type, MethodCall call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (instance, method, arguments) -> call.invoke(method, arguments)));
    }

    private static void set(Probe plugin, String name, Object value) throws Exception {
        Field field = CoopNewGameDialogPlugin.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(plugin, value);
    }
}
