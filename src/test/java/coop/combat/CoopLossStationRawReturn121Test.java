package coop.combat;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.fleet.CrewCompositionAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.CoopFleetInteractionCampaignPlugin;
import java.awt.Color;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.set;
import static org.junit.jupiter.api.Assertions.*;

/** Native fleet Continue invokes a MarketCMD-style raw market landing in the existing dialog. */
class CoopLossStationRawReturn121Test {
    @TestFactory Collection<DynamicTest> vanillaDefeatReturnsMarketLeaveToHost() {
        return roomSizes(false);
    }

    @TestFactory Collection<DynamicTest> nexDefeatReturnsMarketLeaveToHost() {
        return roomSizes(true);
    }

    private Collection<DynamicTest> roomSizes(boolean nex) {
        var tests = new ArrayList<DynamicTest>();
        for (int size : List.of(2, 3, 4)) {
            tests.add(DynamicTest.dynamicTest(size + " seats, station defeat", () -> stationReturn(size, nex)));
        }
        return tests;
    }

    private void stationReturn(int seats, boolean nex) throws Exception {
        try (var scene = new CoopRemoteHostMenu288Test.Scene(seats, true)) {
            if (seats == 2) {
                scene.room.h.session.removePeer(scene.room.b.id());
                scene.room.h.session.removePeer(scene.room.c.id());
            }
            prepareNativeSettings(nex);
            var credits = new MutableValue(0);
            var cargo = api(CargoAPI.class, (name, args) -> switch (name) {
                case "getCredits" -> credits;
                case "getStacksCopy" -> List.of();
                default -> null;
            });
            Global.setFactory(api(FactoryAPI.class, (name, args) -> switch (name) {
                case "createCargo" -> cargo;
                case "createCrewComposition" -> api(CrewCompositionAPI.class, (method, values) -> null);
                default -> null;
            }));
            var data = api(FleetDataAPI.class, (name, args) -> name.equals("getMembersListCopy") ? List.of() : null);
            var player = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getFleetData" -> data;
                case "getCargo" -> cargo;
                case "isValidPlayerFleet" -> false;
                default -> null;
            });
            var enemy = api(CampaignFleetAPI.class, (name, args) -> name.equals("getFleetData") ? data : null);
            var market = api(MarketAPI.class, (name, args) -> name.equals("getId") ? "station-market" : null);
            var marketEntity = api(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getMarket" -> market;
                case "getId" -> "station-entity";
                default -> null;
            });
            var sector = api(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> player;
                case "getCampaignUI" -> scene.ui;
                case "getPersistentData" -> scene.room.saved;
                default -> null;
            });
            Global.setSector(sector);

            var selections = new ArrayList<Object>();
            var rawMarket = new RuleBasedInteractionDialogPluginImpl() {
                @Override public void optionSelected(String text, Object option) {
                    selections.add(option);
                    // The stock marketOptionLeave rule uses DismissDialog here.
                    if ("marketLeave".equals(option)) scene.page.dialog.dismiss();
                }
                @Override public void advance(float amount) {}
            };
            int[] nativeEffects = {0};
            var context = new FleetEncounterContext() {
                @Override public boolean isBattleOver() { return true; }
                @Override public boolean hasWinnerAndLoser() { return true; }
                @Override public void setTextPanelForXPGain(TextPanelAPI text) {}
                @Override public void applyAfterBattleEffectsIfThereWasABattle() { nativeEffects[0]++; }
            };
            context.setBattle(scene.battle);
            var config = new FleetInteractionDialogPluginImpl.FIDConfig();
            config.printXPToDialog = false;
            config.dismissOnLeave = false;
            config.delegate = new FleetInteractionDialogPluginImpl.BaseFIDDelegate() {
                @Override public void notifyLeave(InteractionDialogAPI dialog) {
                    // MarketCMD restores the original rule plugin and entity. Wipe leaves only marketLeave.
                    dialog.setInteractionTarget(marketEntity);
                    dialog.setPlugin(rawMarket);
                    scene.page.show("marketLeave");
                }
            };
            var nativeFleet = fleetDialog(config, nex);
            set(nativeFleet, "context", context);
            set(nativeFleet, "dialog", scene.page.dialog);
            set(nativeFleet, "options", scene.page.panel);
            set(nativeFleet, "textPanel", scene.page.text);
            set(nativeFleet, "playerFleet", player);
            set(nativeFleet, "otherFleet", enemy);
            set(nativeFleet, "creditsLooted", "0");
            set(nativeFleet, "cleanedUp", true);
            var wrapper = CoopFleetInteractionCampaignPlugin.wrap(scene.bridge, nativeFleet);
            scene.page.target.set(enemy);
            scene.page.plugin.set(wrapper);
            scene.page.show(OptionId.CONTINUE_LEAVE);
            wrapper.attachExisting(scene.page.dialog);
            scene.returned();
            set(scene.bridge, "localBattleActive", false);
            scene.bridge.refreshEncounterContinuation(scene.page.dialog);
            scene.page.waiting();

            var select = scene.select(OptionId.CONTINUE_LEAVE);
            scene.bridge.handle(select);
            assertEquals(1, nativeEffects[0], "real fleet callback ran the terminal native effects");
            assertSame(marketEntity, scene.page.target.get());
            assertEquals(Map.of("marketLeave", true), scene.page.choices);
            assertTrue(selections.isEmpty(), "the host's market leave requires its own choice");

            // The normal next campaign tick wraps the restored raw market plugin.
            scene.bridge.ensureGuestEncounterWrapped(sector);
            scene.bridge.refreshEncounterContinuation(scene.page.dialog);
            assertEquals(Map.of("marketLeave", true), scene.page.choices,
                    "a completed native terminal selection must not hide the host's stock exit again");
            scene.bridge.handle(select);
            assertEquals(1, nativeEffects[0], "duplicate authenticated choice must not rerun terminal effects");
            assertTrue(selections.isEmpty());
            scene.page.plugin.get().optionSelected("leave", "marketLeave");
            assertEquals(List.of("marketLeave"), selections);
            assertEquals(1, scene.page.dismissed);
        }
    }

    private static void prepareNativeSettings(boolean nex) {
        var spec = api(ModSpecAPI.class, (name, args) -> name.equals("getVersion") ? "0.12.2d" : null);
        var mods = api(ModManagerAPI.class, (name, args) -> switch (name) {
            case "isModEnabled" -> nex && "nexerelin".equals(args[0]);
            case "getModSpec" -> nex && "nexerelin".equals(args[0]) ? spec : null;
            default -> null;
        });
        Global.setSettings(api(SettingsAPI.class, (name, args) -> switch (name) {
            case "getString" -> "Native leave";
            case "getColor" -> Color.WHITE;
            case "getModManager" -> mods;
            default -> null;
        }));
    }

    private static FleetInteractionDialogPluginImpl fleetDialog(FleetInteractionDialogPluginImpl.FIDConfig config,
                                                                 boolean nex) throws ReflectiveOperationException {
        if (!nex) return new FleetInteractionDialogPluginImpl(config);
        var type = Class.forName("exerelin.campaign.battle.NexFleetInteractionDialogPluginImpl");
        return FleetInteractionDialogPluginImpl.class.cast(type.getConstructor(FleetInteractionDialogPluginImpl.FIDConfig.class)
                .newInstance(config));
    }
}
