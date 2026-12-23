package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Stats;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import coop.fleet.CoopGuestMirrorHandle;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.career.DebrisHostJournalTest.with;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class DebrisFleetBindingTest {
    final DebrisNativeTcpTest t=new DebrisNativeTcpTest();
    final DebrisHostJournalTest f=t.f;
    static final class Endpoint {
        final SharedDebrisSalvageTest.World map=new SharedDebrisSalvageTest.World(2);
        final SharedDebrisSalvageTest.Hold simulation=new SharedDebrisSalvageTest.Hold();
        final CampaignFleetAPI mirror,guest;
        final SectorAPI sector;
        final Map<String,String> ids=new HashMap<>();
        final Map<String,Float> overrides=new HashMap<>();
        final String owner;
        Endpoint(DebrisHostJournalTest f,DebrisHostJournalTest.Guest who) {
            owner=who.id;
            map.field.getEntity().getMemoryWithoutUpdate().set(com.fs.starfarer.api.impl.campaign.ids.MemFlags.SALVAGE_SEED,
                    SharedDebrisSalvage.cursor(f.world.field,false).seed());
            var live=who.sector.getPlayerFleet();
            guest=with(CampaignFleetAPI.class,live,Map.of("getStats",who.actor.getStats(),"getContainingLocation",map.location));
            sector=with(SectorAPI.class,who.sector,Map.of("getPlayerFleet",guest,"getAllLocations",List.of(map.location)));
            simulation.goods.put("crew",12f); // battle mirror intentionally has different staff and no machinery
            var local=CareerAssetCheckpointTest.flagship("local-"+owner);
            ids.put(local.getId(),live.getFlagship().getId());
            var dyn=proxy(DynamicStatsAPI.class,(name,args)->switch(name) {
                case "getValue" -> overrides.getOrDefault(args[0],1f);
                case "getStat" -> new com.fs.starfarer.api.combat.MutableStat(0f);
                default -> null;
            });
            var data=with(FleetDataAPI.class,who.actor.getFleetData(),Map.of("getMembersListCopy",List.of(local)));
            mirror=with(CampaignFleetAPI.class,who.actor,Map.of("getCargo",simulation.cargo,"getFleetData",data,
                    "getStats",with(MutableFleetStatsAPI.class,who.actor.getStats(),Map.of("getDynamic",dyn))));
            CoopGuestMirrorHandle.publish(owner,mirror,ids);
        }
        CoopGuestSnapshot capture(long now) {
            Global.setSector(sector);
            var shot=CoopGuestSnapshotFactory.capture(sector,"session",owner,owner,"campaign","seed",now);
            assertNotNull(shot);
            assertFalse(shot.getFleetImage().isBlank(), "ships="+shot.getShips().size()+" cargo="+shot.getCargo().size());
            return CoopGuestSnapshot.decodeBody(shot.encodeBody());
        }
    }
    Endpoint a,b;
    @BeforeEach void open() throws Exception {
        t.open();
        var hull=f.a.sector.getPlayerFleet().getFlagship().getVariant().getHullSpec();
        Global.setSettings(with(SettingsAPI.class,Global.getSettings(),Map.of("getHullSpec",hull,"doesVariantExist",true)));
        a=new Endpoint(f,f.a);
        b=new Endpoint(f,f.b);
    }
    @AfterEach void close() throws Exception { t.close(); }
    @Test void latestOwnerSnapshotSuppliesOnlyDetachedAccidentStacks() {
        var host=Global.getSector();
        var snap=a.capture(501);
        String sig=DebrisFleetBinding.guest(a.guest);
        String saved=snap.encodeBody();
        Global.setSector(host);
        var projection=DebrisFleetBinding.forRoll("A",a.mirror,snap,sig);
        assertEquals(500,projection.getCargo().getCrew());
        assertEquals(500f,projection.getCargo().getCommodityQuantity("heavy_machinery"));
        assertEquals(0f,projection.getCargo().getCommodityQuantity("ore"));
        projection.getCargo().removeCommodity("crew",4f);
        assertEquals(500,f.a.hold.cargo.getCrew());
        assertEquals(12,a.mirror.getCargo().getCrew());
        assertEquals(870,host.getPlayerFleet().getCargo().getCrew());
        assertEquals(saved,snap.encodeBody());
        assertThrows(IllegalStateException.class,projection::getContainingLocation);
        System.out.println("B16 FLEET guest=500 mirror=12 host=870 detached=496 unchanged=true");
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,5,6,7,8})
    void inconsistentBindingsAreNotUsable(int fault) {
        var host=Global.getSector();
        var shot=a.capture(502);
        String sig=DebrisFleetBinding.guest(a.guest);
        Global.setSector(host);
        switch (fault) {
            case 0 -> a.ids.clear();
            case 1 -> a.ids.replaceAll((k,v)->"other");
            case 2 -> shot.setPlayerId("B");
            case 3 -> shot.setCargo(List.of());
            case 4 -> a.overrides.put(Stats.NON_COMBAT_CREW_LOSS_MULT,.5f);
            case 5 -> a.overrides.put(Stats.SALVAGE_VALUE_MULT_FLEET_INCLUDES_RARE,1.5f);
            case 6 -> a.overrides.put(Stats.FUEL_SALVAGE_VALUE_MULT_FLEET,Float.NaN);
            case 7 -> CoopGuestMirrorHandle.clearIfSame("A",a.mirror);
            case 8 -> shot.setFleetImage("");
        }
        assertThrows(RuntimeException.class,()->DebrisFleetBinding.forRoll("A",a.mirror,shot,sig));
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(f.proofs().isEmpty());
    }
}
