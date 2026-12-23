package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.entities.GateHaulerEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.GateHaulerCMD;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerGateHaulerTest {
    @Test void competingGuestsCannotActivateTheSameShipOrPayAnotherSeatsCharge() {
        var previous = Global.getSector();
        var settings = Global.getSettings();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            for (String owner : List.of("A", "B", "C")) {
                var save = new HashMap<String, Object>();
                var sector = CareerEngineFixture.sector(save, new ArrayList<>());
                Global.setSector(sector);
                var flag = ApiProxies.memory(new HashMap<>(Map.of("$gateHauler", true)));
                var plugin = new GateHaulerEntityPlugin() {
                    @Override public boolean isInTransit() { return false; }
                    @Override public boolean isActivating() { return flag.getBoolean("$activating"); }
                };
                var ships = new ArrayList<CustomCampaignEntityAPI>();
                var location = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
                    case "getId" -> "deep-space";
                    case "getCustomEntities" -> List.copyOf(ships);
                    default -> null;
                });
                var ship = proxy(CustomCampaignEntityAPI.class, (name, args) -> switch (name) {
                    case "getId" -> "native-hauler";
                    case "getCustomEntityType" -> Entities.DERELICT_GATEHAULER;
                    case "getCustomPlugin" -> plugin;
                    case "getLocation" -> new Vector2f(10, 0);
                    case "getContainingLocation", "getStarSystem" -> location;
                    case "getMemoryWithoutUpdate" -> flag;
                    case "isAlive" -> true;
                    default -> null;
                });
                ships.add(ship);
                for (String guest : List.of("A", "B", "C")) CoopGuestMirrorHandle.publish(guest,
                        proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                            case "getContainingLocation" -> location;
                            case "getLocation" -> new Vector2f(0, 0);
                            case "isAlive" -> true;
                            default -> null;
                        }));
                var transfers = new CareerTransfers(save, "H");
                var adapter = new CareerGateHauler(sector, "H", transfers);
                var survey = adapter.cards(owner).get(0);
                adapter.execute(owner, survey, "SURVEY");
                var quoted = adapter.cards(owner).get(0);
                String other = owner.equals("A") ? "B" : "A";
                var competing = adapter.cards(other).get(0);
                adapter.execute(other, quoted, "ACTIVATE");
                assertTrue(transfers.pending(owner).isEmpty());
                adapter.execute(owner, quoted, "ACTIVATE");
                adapter.execute(other, competing, "ACTIVATE");
                adapter = new CareerGateHauler(sector, "H", transfers);
                adapter.advance();
                var cost = transfers.pending(owner).get(0);
                assertEquals(Commodities.RARE_METALS, cost.item());
                assertEquals(-GateHaulerCMD.ACTIVATION_COST, cost.quantity());
                transfers.acknowledge(other, cost.id(), "APPLIED");
                adapter.advance();
                assertFalse(flag.getBoolean("$activated"));
                transfers.acknowledge(owner, cost.id(), "APPLIED");
                adapter.advance();
                adapter.advance();
                assertTrue(flag.getBoolean("$activated"));
                assertTrue(flag.getBoolean("$activating"));
                assertTrue(transfers.pending(owner).isEmpty());
                assertTrue(transfers.pending(other).isEmpty());
                assertTrue(transfers.pending("H").isEmpty());
                assertFalse(adapter.cards(other).get(0).choices().stream().anyMatch(choice -> choice.id().equals("ACTIVATE")));
            }
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setSettings(settings);
        }
    }
}
