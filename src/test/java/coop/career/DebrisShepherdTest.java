package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.RepairGantry;
import com.fs.starfarer.api.impl.campaign.ids.Stats;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import java.nio.file.*;
import java.util.*;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import static coop.career.DebrisHostJournalTest.with;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

/** RC8 Shepherd definition and hullmod, with simulated fleet members and a detached stock comparator. */
class DebrisShepherdTest {
    private static CampaignFleetAPI equipped(CampaignFleetAPI fleet) {
        var salvage=new StatBonus();
        var dyn=proxy(DynamicStatsAPI.class,(m,args)->"getMod".equals(m)&&Stats.SALVAGE_VALUE_MULT_MOD.equals(args[0])?salvage:null);
        var stats=proxy(MutableShipStatsAPI.class,(m,args)->"getDynamic".equals(m)?dyn:null);
        new RepairGantry().applyEffectsBeforeShipCreation(ShipAPI.HullSize.FRIGATE,stats,"repair_gantry");
        var base=CareerAssetCheckpointTest.flagship("support");
        var ship=with(FleetMemberAPI.class,base,Map.of("getHullId","shepherd","getStats",stats,
                "getRepairTracker",with(RepairTrackerAPI.class,base.getRepairTracker(),Map.of("getCR",.7f))));
        var data=with(FleetDataAPI.class,fleet.getFleetData(),Map.of("getMembersListCopy",List.of(ship)));
        var equipped=with(CampaignFleetAPI.class,fleet,Map.of("getFleetData",data));
        assertEquals(.10f,RepairGantry.getAdjustedGantryModifier(equipped,null,0),.0001f);
        return equipped;
    }

    @Test void f22OnlyTheApplicantsShepherdChangesTheSealedLoot()throws Exception {
        var root=Path.of(System.getProperty("coop.test.gameCore","offline-deps/starsector-core"));
        var spec=new org.json.JSONObject(Files.readString(root.resolve("data/hulls/shepherd.ship")));
        assertEquals("shepherd",spec.getString("hullId"));
        assertEquals("FRIGATE",spec.getString("hullSize"));
        assertTrue(spec.getJSONArray("builtInMods").toString().contains("\"repair_gantry\""));
        UnaryOperator<CampaignFleetAPI> none=UnaryOperator.identity(), shepherd=DebrisShepherdTest::equipped;
        var row=new String[]{"F22","ORDINARY","-5792447049969895686","0x1.08fc6ep-1","1","0","0","0","0","7547"};
        var hostOnly=DebrisHistoricTerrainTest.run(row,shepherd,none);
        var guestOnly=DebrisHistoricTerrainTest.run(row,none,shepherd);
        var both=DebrisHistoricTerrainTest.run(row,shepherd,shepherd);
        var neither=DebrisHistoricTerrainTest.run(row,none,none);
        assertNotEquals(hostOnly,guestOnly);
        assertEquals(neither,hostOnly);
        assertEquals(guestOnly,both);
        assertTrue(guestOnly.get("heavy_machinery")<500f || guestOnly.get("crew")<500f);
        System.out.println("F22 Shepherd stock comparison host only="+hostOnly+" applicant only="+guestOnly);
    }
}
