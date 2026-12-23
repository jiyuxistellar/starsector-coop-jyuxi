package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.DifficultyChoice;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Native BarCMD/rules writes -> PreFleetControl -> real Memory.advance -> pump protection.
 * Native bounty accept remains inherited all the way through real Intel/script registration.
 * Campaign rendering, generated bounty fleets and transport are explicit fixture boundaries.
 */
class CoopNexBarInputMemory312Test {
    @TempDir static Path runtime;
    SectorAPI oldSector;SettingsAPI oldSettings;FactoryAPI oldFactory;
    @BeforeEach void before(){oldSector=Global.getSector();oldSettings=Global.getSettings();oldFactory=Global.getFactory();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @AfterEach void after(){Global.setSector(oldSector);Global.setSettings(oldSettings);Global.setFactory(oldFactory);coop.ui.CoopSessionIntelFeed.uninstall();}

    @Test void actualNexGroupsWrittenDuringNativeInputSurviveTheFirstWorldStep() throws Exception {
        CoopNexDirectoryMemory303Test.nativeRoot=runtime.resolve("nex");CoopNexDirectoryMemory303Test.nativeRuntime();
        var f=new CoopNexDirectoryMemory303Test();
        try{f.setup();var clock=new CoopHostMarketUiClock(()->true,()->{throw new AssertionError("directory is not trading");},()->f.protection.tick(f.sector));
            clock.processCampaignInputPreCore(List.of());f.openGroups();Object groups=f.local.get(CoopNexDirectoryMemory303Test.KEY);
            clock.processCampaignInputPreFleetControl(List.of());f.local.advance(.016f);f.protection.tick(f.sector);
            assertSame(groups,f.local.get(CoopNexDirectoryMemory303Test.KEY));f.chooseGroup();f.assertNativeFactionPage();
        }finally{f.cleanup();CoopNexDirectoryMemory303Test.closeNativeRuntime();}
    }
}
