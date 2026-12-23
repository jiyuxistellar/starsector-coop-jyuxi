package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import coop.net.CoopJson;
import exerelin.campaign.intel.FactionBountyIntel;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.List;
import java.util.Set;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionalBountyNativeNexTest {
    @Test void theNativeFactionOfferUsesItsWarFleetRuleOutsideTheRc8IssuerZone() throws Exception {
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        try {
            var config = new JSONObject("""
                    {"builtInFactions":["pirates"],"pirateFaction":true,"events":[],"actions":{},"milestones":{}}
                    """);
            Global.setSettings(proxy(SettingsAPI.class,(m,a) -> switch (m) {
                case "getMergedJSONForMod","loadJSON" -> config;
                case "getMergedSpreadsheetDataForMod" -> new JSONArray();
                case "getScriptClassLoader" -> getClass().getClassLoader();
                case "getString" -> "Faction bounty";
                case "getColor" -> Color.WHITE;
                case "getUnitsPerLightYear" -> 2000f;
                default -> null;
            }));
            var world = new RegionalBountyNativeMarketsTest.World();
            Global.setSector(world.sector);
            var bounty = restoredNativeOffer(world);
            world.listeners.add(bounty);
            world.intel.add(bounty);
            var loss = RegionalBountyNativeMarketsTest.victim("nex-frigate",HullSize.FRIGATE);
            var fight = world.fight("nex-original-fleet",false,loss);
            var far = world.playerAt(11000f);
            assertTrue(CoopRegionalBounties.quotes(world.sector,fight.enemy(),far).isEmpty());
            fight.enemy().getMemoryWithoutUpdate().set("$isWarFleet",true);
            var quote = CoopRegionalBounties.quotes(world.sector,fight.enemy(),far).get(0);
            assertEquals(480f,quote.rate());
            assertEquals("NEX",quote.kind());

            var wire = CoopRegionalBountyIntel.snapshot(world.sector);
            var listed = CoopRegionalBountyIntel.Offer.parse(((List<?>)CoopJson.parse(wire)).get(0));
            assertEquals(quote.id(),listed.id());
            assertEquals(CoopRegionalBountyIntel.Kind.FACTION,listed.kind());
            var guest = new RegionalBountyNativeMarketsTest.World();
            Global.setSector(guest.sector);
            CoopRegionalBountyIntel.reconcile(guest.sector,wire);
            assertEquals(1,guest.regional().size());
            assertNull(guest.regional().get(0).getMapLocation(null));
            assertTrue(guest.listeners.isEmpty());

            Global.setSector(world.sector);
            var snapshot = CoopCommissionBattleRewards.snapshot(world.sector,fight.enemy(),far);
            CoopEncounterRounds.seal(world.save,"nex-war-fleet","","B","B",Set.of("B"),Set.of(fight.enemy().getId()));
            world.finish("nex-war-fleet","B",fight,snapshot,loss);
            assertEquals(480,world.cash("B"));
            assertEquals(0,world.cash("H"));
            assertEquals(0,world.cash("A"));
            world.finish("nex-war-fleet","B",fight,snapshot,loss);
            assertEquals(1,world.paymentCount("B"));
        } finally {
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }

    private static FactionBountyIntel restoredNativeOffer(RegionalBountyNativeMarketsTest.World world) throws Exception {
        var unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        var nativeIntel = (FactionBountyIntel)((sun.misc.Unsafe)unsafe.get(null)).allocateInstance(FactionBountyIntel.class);
        var issuer = FactionBountyIntel.class.getDeclaredField("faction");
        issuer.setAccessible(true);
        issuer.set(nativeIntel,world.hegemony);
        var price = FactionBountyIntel.class.getDeclaredField("baseBounty");
        price.setAccessible(true);
        price.setFloat(nativeIntel,480f);
        nativeIntel.setDuration(25f);
        nativeIntel.setPlayerVisibleTimestamp(70L);
        return nativeIntel;
    }
}
