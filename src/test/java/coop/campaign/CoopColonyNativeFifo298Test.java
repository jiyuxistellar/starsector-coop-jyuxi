package coop.campaign;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.colony.CoopColonySync;
import coop.net.CoopMessages;
import coop.testing.ApiProxies;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.campaign.ColonyRecoveryFixtures298.*;
import static coop.campaign.CoopColonyNativeLossStats298Test.*;
import static org.junit.jupiter.api.Assertions.*;
/** Actual registered listener and production Replicator: an old founding ACK must not roll the
 * local native lifecycle diagnostic behind a newer native abandonment/refounding. API input
 * boundaries supply native actions; no renderer/native founding-cost simulation is claimed. */
class CoopColonyNativeFifo298Test {
    SettingsAPI oldSettings;SectorAPI oldSector;
    @BeforeEach void before(){oldSettings=Global.getSettings();oldSector=Global.getSector();Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void after(){Global.setSector(oldSector);Global.setSettings(oldSettings);}
    @Test void anEarlierFoundingReceiptCannotSwallowTheNextRealNativeRefounding(){
        try(var r=room()){
            var h=r.host;var g=r.ends.get(3);var stats=new Stats();g.replicator.setStatsSink(stats);
            h.register();g.register();h.tick();g.tick();captureFounded(g,"第一次原生殖民");
            var first=g.net.wire.stream().map(Wire::message).filter(m->action(m).equals("LIVE")).reduce((a,b)->b).orElseThrow();
            nativeVacant(g);listener(g).reportPlayerAbandonedColony(market(g).api);
            assertEquals(CoopColonySync.Kind.ABANDONED,g.replicator.colonyLedger().latestKind(PLANET));
            deliver(h,first);deliver(g,latestState(h,g,CoopMessages.Type.COLONY_FOUNDED));
            assertFalse(market(g).owned,"receipt must not replay an older native founding");
            var beforeThird=g.replicator.colonyLedger().latestKind(PLANET);
            captureFounded(g,"第三步真实重新殖民");
            var root=(Map<?,?>)g.world.saved.get("coop.colonyRecovery.v1");
            var scope=(Map<?,?>)root.get("campaign298\nMN-298-colony-world\nterrain298");
            var outbox=(Map<?,?>)scope.get("outbox");
            boolean captured=outbox.values().stream().filter(Map.class::isInstance).map(Map.class::cast)
                    .map(row->CoopColonySync.decode(Objects.toString(row.get("colony"))))
                    .anyMatch(e->e.name().equals("第三步真实重新殖民"));
            assertAll(()->assertEquals(CoopColonySync.Kind.ABANDONED,beforeThird,"older metadata cannot overwrite the newer native transition"),
                    ()->assertEquals(List.of(g.id(),g.id()),stats.founded,"the third real native action must be captured and counted"),
                    ()->assertTrue(captured,"the real newer founding must enter the durable FIFO rather than be swallowed"));
        }
    }
}
