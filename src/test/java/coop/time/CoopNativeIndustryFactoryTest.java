package coop.time;

import java.awt.Color;
import java.nio.file.Path;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.TechMining;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import coop.career.CoopTechMining;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopNativeIndustryFactoryTest {
    @TempDir static Path nativeFiles;

    @BeforeAll static void openNativeFactory() throws Exception {
        CoopCpcNative313Test.nativeFiles = nativeFiles;
        CoopCpcNative313Test.loadMemory();
    }

    @AfterAll static void closeNativeFactory() throws Exception {
        CoopCpcNative313Test.unloadMemory();
    }

    @Test void nativeIndustrySpecCreatesTheInstalledAdapterThroughTheRealScriptStore() throws Exception {
        var stockSpec = Class.forName("com.fs.starfarer.loading.specs.H");
        var serializer = new XStream(new DomDriver());
        // The CSV parser needs the full engine settings; use the native instance factory with the relevant CSV fields.
        var spec = (IndustrySpecAPI) serializer.getReflectionProvider().newInstance(stockSpec);
        spec.setId(Industries.TECHMINING);
        spec.setPluginClass(TechMining.class.getName());
        Global.setSettings(api(SettingsAPI.class, (method, args) -> switch (method) {
            case "getColor" -> Color.WHITE;
            case "getIndustrySpec" -> spec;
            default -> null;
        }));
        var market = api(MarketAPI.class, (method, args) -> null);
        var legacy = spec.getNewPluginInstance(market);
        assertEquals(TechMining.class, legacy.getClass());
        CoopTechMining.install();
        var installed = assertInstanceOf(CoopTechMining.class, spec.getNewPluginInstance(market));
        assertSame(market, installed.getMarket());
        assertEquals(Industries.TECHMINING, installed.getId());
        assertSame(spec, legacy.getSpec());
        assertEquals(((TechMining) legacy).getDisruptedKey(), installed.getDisruptedKey());
    }
}
