package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CoreInteractionListener;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.VisualPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.impl.campaign.CargoPodsEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopCargoPodClaim;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopWorldEntitySpawn;
import coop.interaction.CoopInteractionGate;
import coop.testing.ApiProxies;
import coop.testing.OwnedState;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopCargoPodClaimTest {
    @Test void aDialogOpenedBeforeTheClaimCannotOpenStockCargo() throws Throwable {
        var previous = Global.getSector();
        var settings = Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
        try (var room = new CoopRecoveryEquivalence311Test.Rig(CoopConnectionRole.HOST, 3)) {
            var sector = proxy(SectorAPI.class, (method, args) ->
                    "getTransientScripts".equals(method) ? List.of(room.pump) : null);
            Global.setSector(sector);
            var memory = ApiProxies.memory(new HashMap<>());
            String key = room.guests.get(0) + ":dropped-pod";
            var target = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getId" -> "different-local-id";
                case "getCustomEntityType" -> Entities.CARGO_PODS;
                case "getMemoryWithoutUpdate" -> memory;
                default -> null;
            });
            var dialog = proxy(InteractionDialogAPI.class, (method, args) ->
                    "getInteractionTarget".equals(method) ? target : null);
            var command = new CoopCargoPodClaim();
            assertFalse(command.execute("pods", dialog, List.of(), Map.of()), "stock pods keep their original entry");
            memory.set(CoopWorldEntitySpawn.COOP_ENTITY_TAG, key);
            assertTrue(command.execute("pods", dialog, List.of(), Map.of()));
            OwnedState.set(room.pump, "localInteractionEntityId", key);
            var gate = (CoopInteractionGate) OwnedState.get(room.pump, "interactionGate");
            assertTrue(gate.arbitrate(key, room.guests.get(1), "pods").accepted());
            assertTrue(command.execute("pods", dialog, List.of(), Map.of()));
            assertTrue(gate.release(key, room.guests.get(1)));
            assertTrue(gate.arbitrate(key, room.session.localPlayerId(), "pods").accepted());
            assertFalse(command.execute("pods", dialog, List.of(), Map.of()));
            OwnedState.set(room.pump, "localInteractionEntityId", "another-pod");
            assertTrue(command.execute("pods", dialog, List.of(), Map.of()));
        } finally {
            Global.setSector(previous);
            Global.setSettings(settings);
        }
    }

    @Test void aGrantedSeatUsesTheOriginalPodPanelAndNativeCloseCallback() throws Throwable {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        var oldFactory = Global.getFactory();
        Global.setSettings(ApiProxies.whiteSettings());
        try (var room = new CoopRecoveryEquivalence311Test.Rig(CoopConnectionRole.HOST, 3)) {
            var cargo = proxy(CargoAPI.class, (method, args) ->
                    "getStacksCopy".equals(method) ? List.of() : null);
            var fleet = proxy(CampaignFleetAPI.class, (method, args) -> "getCargo".equals(method) ? cargo : null);
            var rules = proxy(RulesAPI.class, (method, args) -> "getAllMatching".equals(method) ? List.of() : null);
            Global.setFactory(proxy(FactoryAPI.class, (method, args) -> "createCargo".equals(method) ? cargo : null));
            Global.setSector(proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getTransientScripts" -> List.of(room.pump);
                case "getPlayerFleet" -> fleet;
                case "getRules" -> rules;
                default -> null;
            }));
            var memory = ApiProxies.memory(new HashMap<>());
            String key = room.session.localPlayerId() + ":dropped-pod";
            memory.set(CoopWorldEntitySpawn.COOP_ENTITY_TAG, key);
            memory.set("$locked", true);
            memory.set("$trapped", true);
            var nativeCloses = new AtomicInteger();
            var podPlugin = new CargoPodsEntityPlugin() {
                @Override public void updateBaseMaxDays() { nativeCloses.incrementAndGet(); }
            };
            var target = proxy(CustomCampaignEntityAPI.class, (method, args) -> switch (method) {
                case "getCustomEntityType" -> Entities.CARGO_PODS;
                case "getMemoryWithoutUpdate" -> memory;
                case "getCargo" -> cargo;
                case "getCustomPlugin" -> podPlugin;
                default -> null;
            });
            var closed = new AtomicReference<CoreInteractionListener>();
            var visual = proxy(VisualPanelAPI.class, (method, args) -> {
                assertEquals("showLoot", method);
                assertEquals("Cargo Pods", args[0]);
                assertSame(cargo, args[1]);
                closed.set((CoreInteractionListener) args[5]);
                return null;
            });
            var menu = proxy(OptionPanelAPI.class, (method, args) -> null);
            var dialog = proxy(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getInteractionTarget" -> target;
                case "getOptionPanel" -> menu;
                case "getVisualPanel" -> visual;
                default -> null;
            });
            var command = new CoopCargoPodClaim();
            var action = Misc.tokenize("open");
            var scopes = Map.of(MemKeys.ENTITY, memory);
            assertFalse(command.execute("podsOpen", dialog, action, scopes));
            assertNull(closed.get());
            assertTrue(memory.getBoolean("$locked"));
            var gate = (CoopInteractionGate) OwnedState.get(room.pump, "interactionGate");
            assertTrue(gate.arbitrate(key, room.session.localPlayerId(), "pods").accepted());
            OwnedState.set(room.pump, "localInteractionEntityId", key);
            assertTrue(command.execute("podsOpen", dialog, action, scopes));
            closed.get().coreUIDismissed();
            assertEquals(1, nativeCloses.get());
            assertFalse(memory.contains("$locked"));
            assertFalse(memory.contains("$trapped"));
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }
}
