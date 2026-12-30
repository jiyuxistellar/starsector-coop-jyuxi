package coop.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.ui.ButtonAPI;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.*;

class CoopSessionIntelRenderTest {
    private SettingsAPI previousSettings;
    private SectorAPI previousSector;

    @BeforeEach
    void installEngineColorsForRendering() {
        previousSettings = Global.getSettings();
        previousSector = Global.getSector();
        Global.setSettings(ApiProxies.whiteSettings());
        FactionAPI faction = (FactionAPI) Proxy.newProxyInstance(
                FactionAPI.class.getClassLoader(), new Class<?>[]{FactionAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getBaseUIColor" -> Color.BLUE;
                    case "getDarkUIColor" -> Color.BLACK;
                    case "toString" -> "TestFaction";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> ProxyDefaults.defaultValue(method.getReturnType());
                });
        Global.setSector((SectorAPI) Proxy.newProxyInstance(
                SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPlayerFaction" -> faction;
                    case "toString" -> "TestSector";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> ProxyDefaults.defaultValue(method.getReturnType());
                }));
    }

    @AfterEach
    void restoreEngineColors() {
        Global.setSettings(previousSettings);
        Global.setSector(previousSector);
    }

    @Test
    void exportButtonIsRenderedInTheDiagnosticSectionBeforeDetailedLinkRows() {
        List<String> calls = new ArrayList<>();
        AtomicReference<Object> buttonId = new AtomicReference<>();
        AtomicReference<Float> buttonWidth = new AtomicReference<>();
        TooltipMakerAPI info = (TooltipMakerAPI) Proxy.newProxyInstance(
                TooltipMakerAPI.class.getClassLoader(), new Class<?>[]{TooltipMakerAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "addPara", "addSectionHeading" -> {
                        calls.add(String.valueOf(args[0]));
                        yield null;
                    }
                    case "addButton" -> {
                        calls.add(String.valueOf(args[0]));
                        buttonId.set(args[1]);
                        buttonWidth.set(((Number) args[4]).floatValue());
                        yield buttonProxy();
                    }
                    case "toString" -> "RecordingTooltipMaker";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> ProxyDefaults.defaultValue(method.getReturnType());
                });

        new CoopSessionIntel().render(info, CoopSessionIntelModel.empty(), 500f);

        int roleIndex = calls.indexOf("玩家身份：%s");
        int diagnosticIndex = calls.indexOf("诊断报告");
        int buttonIndex = calls.indexOf("一键导出诊断报告");
        int linkIndex = calls.indexOf("连接状态");
        assertTrue(roleIndex >= 0, calls.toString());
        assertTrue(diagnosticIndex > roleIndex, calls.toString());
        assertTrue(buttonIndex > diagnosticIndex, calls.toString());
        assertTrue(calls.indexOf("开始本机记录")>diagnosticIndex && calls.indexOf("开始本机记录")<buttonIndex, calls.toString());
        assertTrue(linkIndex > buttonIndex, calls.toString());
        assertSame(CoopSessionIntel.BUTTON_EXPORT_REPORT, buttonId.get(),
                "the rendered button must carry the same action ID checked by its handler");
        assertEquals(260f, buttonWidth.get(), "the button should fit a normal 500px intel page");
        assertFalse(new CoopSessionIntel().doesButtonHaveConfirmDialog(buttonId.get()));
    }

    private static ButtonAPI buttonProxy() {
        return (ButtonAPI) Proxy.newProxyInstance(
                ButtonAPI.class.getClassLoader(), new Class<?>[]{ButtonAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "toString" -> "RecordingButton";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> ProxyDefaults.defaultValue(method.getReturnType());
                });
    }
}
