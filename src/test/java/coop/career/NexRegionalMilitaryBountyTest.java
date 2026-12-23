package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.impl.campaign.missions.PirateSystemBounty;
import com.fs.starfarer.api.loading.BarEventSpec;
import coop.career.fixtures.CareerEngineFixture;
import exerelin.campaign.intel.missions.MilitarySystemBounty;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static coop.career.RegionalBountyCrossTest.killer;
import static coop.career.RegionalBountyCrossTest.victim;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexRegionalMilitaryBountyTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void originalMilitaryMissionPaysOnlyEligibleKillsAndKeepsTheSameReceiptAfterPursuitAndExpiry(boolean bar) throws Exception {
        var oldSettings = Global.getSettings();
        var oldFactory = Global.getFactory();
        var oldSector = Global.getSector();
        try {
            Global.setFactory(CareerEngineFixture.factory());
            var barSpec = new BarEventSpec(new JSONObject().put("bar event id", "nex_msb").put("plugin", "test"));
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getFloat" -> switch ((String) args[0]) {
                    case "commRelayRangeAroundSystem" -> 1f;
                    case "unitsPerLightYear" -> 2000f;
                    default -> 5f;
                };
                case "getUnitsPerLightYear" -> 2000f;
                case "getAllBarEventSpecs" -> List.of();
                case "getBarEventSpec" -> barSpec;
                default -> null;
            }));
            var mission = new MilitarySystemBounty();
            var world = new RegionalBountyCrossTest.PirateBountyFixture(bar, mission, "nex_msb", "tritachyon", "区域军事赏金");
            var patrol = victim("enemy-patrol", HullSize.FRIGATE, 8);
            var trader = victim("enemy-trader", HullSize.DESTROYER, 22);
            var reinforcement = victim("enemy-reinforcement", HullSize.CRUISER, 50);
            var inside = world.fight("hostile-regional-fleet", patrol, trader, reinforcement);
            assertTrue(CoopRegionalBounties.quotes(world.sector, inside.enemy(), world.inside).isEmpty());
            world.acceptByGuest();
            var quotes = CoopRegionalBounties.quotes(world.sector, inside.enemy(), world.edge);
            assertEquals(1, quotes.size());
            assertEquals("CONTACT", quotes.get(0).kind());
            String offer = quotes.get(0).id();
            assertTrue(CoopRegionalBounties.quotes(world.sector, inside.enemy(), world.outside).isEmpty());
            var outside = world.fight("hostile-outside", victim("outside", HullSize.CAPITAL_SHIP, 60));
            CoopEncounterRounds.seal(world.save, "outside", "", "B", "B", Set.of("B"), Set.of(outside.target()));
            world.recordDelegated("outside", "B", outside, world.snapshot(outside, world.outside), Map.of("outside", killer("B")));
            assertEquals(0, world.cash("B"));

            CoopEncounterRounds.seal(world.save, "regional", "", "B", "B", Set.of("B"), Set.of(inside.target()));
            var firstQuote = world.snapshot(inside, world.edge);
            var kills = Map.of(patrol.getId(), killer("B"), trader.getId(), killer("B"));
            world.recordDelegated("regional", "B", inside, firstQuote, kills);
            assertEquals(world.pay(patrol, 1f) + world.pay(trader, 1f), world.cash("B"));
            assertEquals(0, world.cash("A"));
            world.recordDelegated("regional", "B", inside, firstQuote, kills);

            var pursuit = world.fight(inside.target(), reinforcement);
            CoopEncounterRounds.seal(world.save, "pursuit", "regional", "B", "B", Set.of("B"), Set.of(pursuit.target()));
            var pursuingQuote = world.snapshot(pursuit, world.inside);
            world.recordDelegated("pursuit", "B", pursuit, pursuingQuote, Map.of(reinforcement.getId(), killer("B")));
            int expected = world.pay(patrol, 1f) + world.pay(trader, 1f) + world.pay(reinforcement, 1f);
            assertEquals(expected, world.cash("B"));
            assertEquals(offer, CoopRegionalBounties.quotes(world.sector, inside.enemy(), world.inside).get(0).id());
            assertEquals(4, world.standing("B"));
            assertEquals(0, world.cash("H"));
            assertEquals(0, world.cash("C"));

            var later = world.fight("later-target", victim("later-ship", HullSize.CAPITAL_SHIP, 90));
            var laterQuote = world.snapshot(later, world.inside);
            world.hostile = false;
            assertTrue(CoopRegionalBounties.quotes(world.sector, later.enemy(), world.inside).isEmpty());
            assertTrue(CoopRegionalBounties.stillActive(world.sector, quotes).isEmpty());
            CoopEncounterRounds.seal(world.save, "peace", "", "B", "B", Set.of("B"), Set.of(later.target()));
            world.recordDelegated("peace", "B", later, laterQuote, Map.of("later-ship", killer("B")));
            assertEquals(expected, world.cash("B"));

            world.hostile = true;
            var beforeExpiry = world.snapshot(later, world.inside);
            mission.getData(PirateSystemBounty.Stage.BOUNTY).elapsed = PirateSystemBounty.BOUNTY_DAYS;
            assertTrue(CoopRegionalBounties.stillActive(world.sector, quotes).isEmpty());
            CoopEncounterRounds.seal(world.save, "expired", "", "B", "B", Set.of("B"), Set.of(later.target()));
            world.recordDelegated("expired", "B", later, beforeExpiry, Map.of("later-ship", killer("B")));
            var reloaded = new CareerTransfers(new java.util.LinkedHashMap<>(world.save), "H");
            assertEquals(expected, reloaded.pending("B").stream().filter(entry -> entry.kind().equals("CREDITS"))
                    .mapToInt(CareerTransfers.Effect::quantity).sum());
        } finally {
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
            Global.setSector(oldSector);
        }
    }
}
