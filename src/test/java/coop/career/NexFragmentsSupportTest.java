package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexFragmentsSupportTest {
    @Test void theNativeCoreIsAnEligibilityCheckAndOnlyTheNearbyPilotGetsTheCombatOrder() {
        var prior = Global.getSector();
        try {
            for (String actor : List.of("H", "A", "B", "C")) {
                var save = new LinkedHashMap<String, Object>();
                var cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
                    case "getCommodityQuantity" -> Commodities.BETA_CORE.equals(args[0]) ? 1f : 0f;
                    case "removeCommodity" -> fail("The original control room does not consume the core");
                    default -> null;
                });
                var location = proxy(LocationAPI.class, (method, args) -> "getId".equals(method) ? "fragments-system" : null);
                var position = new Vector2f(19, 19);
                var fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                    case "getCargo" -> cargo;
                    case "getContainingLocation" -> location;
                    case "getLocation" -> position;
                    default -> null;
                });
                var sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                    case "getPersistentData" -> save;
                    case "getPlayerFleet" -> fleet;
                    default -> null;
                });
                Global.setSector(sector);
                var transfers = new CareerTransfers(save, actor);
                var scene = new NexFragmentsSupport.Scene("fragments-system", 20, 20);
                String id = "fragments-room." + UUID.randomUUID();
                var beta = new CareerTransfers.Effect(id + ".proof", actor, NexFragmentsSupport.CHECK, Commodities.BETA_CORE, scene.wire(), 1);
                var alpha = new CareerTransfers.Effect(id + ".proof", actor, NexFragmentsSupport.CHECK, Commodities.ALPHA_CORE, scene.wire(), 1);
                assertEquals("REFUSED", transfers.apply(actor, alpha, fleet));
                assertEquals("APPLIED", transfers.apply(actor, beta, fleet));
                assertEquals("REVIEW", transfers.apply(actor, alpha, fleet));
                var order = new NexFragmentsSupport.Order("original-attacker", actor, Commodities.BETA_CORE, 3, 9L, scene);
                var grant = new CareerTransfers.Effect(id + ".shards", actor, NexFragmentsSupport.SUPPORT, "", order.wire(), 1);
                assertEquals("REFUSED", transfers.apply(actor + "-other", grant, fleet));
                position.x = 300;
                assertEquals("REFUSED", transfers.apply(actor, grant, fleet));
                position.x = 20;
                assertEquals("APPLIED", transfers.apply(actor, grant, fleet));
                assertEquals("APPLIED", new CareerTransfers(save, actor).apply(actor, grant, fleet));
                assertEquals(1, CareerBoard.table(save, "remnantFragmentsLocalSupport").size());

                String proof = json(List.of(actor, "battle", order.target()));
                assertFalse(NexFragmentsSupport.matchesDeployment(save, actor, order.target(), proof));
                CoopEncounterRounds.seal(save, "battle", "", actor, actor, Set.of("H", "A", "B", "C"), List.of(order.target()));
                assertTrue(NexFragmentsSupport.matchesDeployment(save, actor, order.target(), proof));
                assertFalse(NexFragmentsSupport.matchesDeployment(save, actor, "other-target", proof));
                assertFalse(NexFragmentsSupport.matchesDeployment(save, actor + "-other", order.target(), proof));
            }
        } finally { Global.setSector(prior); }
    }
}
