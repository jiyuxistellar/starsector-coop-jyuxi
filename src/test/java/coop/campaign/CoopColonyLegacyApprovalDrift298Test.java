package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.*;
import static coop.campaign.CoopColonyRecovery298Test.*;
import static org.junit.jupiter.api.Assertions.*;

/** ANALYSIS-ONLY single asset-boundary regression; no frozen fixture/main modification and no run.
 * The storage-empty capability is explicitly declared by the protocol fixture, not a native scan.
 * A native local core install is represented at that existing engine API boundary; its original
 * inventory cost is outside this test, which checks that recovery cannot erase the installed core. */
class CoopColonyLegacyApprovalDrift298Test {
    SettingsAPI oldSettings;SectorAPI oldSector;
    @BeforeEach void before(){oldSettings=Global.getSettings();oldSector=Global.getSector();Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void after(){Global.setSector(oldSector);Global.setSettings(oldSettings);}

    @Test void confirmingAnOldLegacyProposalCannotReplayItsOlderManagementOverANewGuestCoreInstall(){
        try(var r=new Rig(4)){
            var guest=r.room.ends.get(3);r.market(guest).nativeFounded("确认期间又安装核心的旧殖民");var mining=r.market(guest).addIndustry("mining");
            assertNull(mining.core);r.world(guest).declaredStorageEmpty=true;r.pump();var offered=r.approval();
            assertFalse(r.market(r.h()).owned);assertEquals(0,r.revision(guest));
            // The actual H dialog already owns the old proposal/nonce. G changes native management
            // after that capture while storage remains provably empty at the fixture boundary.
            mining.core="alpha_core";int noticeCursor=r.world(guest).world.text.size();var credits=r.credits();var cargo=r.cargo();
            r.approve(offered);r.pump();
            assertTrue(r.market(r.h()).owned,"H may accept the original proposal it actually reviewed");assertTrue(r.revision(r.h())>0);assertEquals(1,r.world(r.h()).applyCalls);
            assertNull(r.market(r.h()).industryData.get("mining").core,"H committed the reviewed proposal, which did not contain G's later core");
            assertSame(mining,r.market(guest).industryData.get("mining"));assertEquals("alpha_core",mining.core,"a matching approval nonce is not permission to erase a newer native install");
            assertEquals(0,r.world(guest).applyCalls);assertEquals(0,r.revision(guest),"a changed local legacy body cannot falsely acknowledge authority metadata");assertTrue(r.storageBlocked(guest));
            assertTrue(r.world(guest).world.text.subList(noticeCursor,r.world(guest).world.text.size()).stream().anyMatch(s->!s.isBlank()),"G must receive an explicit retained-conflict notice");
            assertEquals(0,r.world(r.h()).liveStatistics);r.assertNoCosts(credits,cargo);
        }
    }
}
