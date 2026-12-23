package coop.rewards;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopAICoreTurnIn;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Uses the supplied Nexerelin implementation when the optional game module is on the fixture classpath. */
class CoopNexNativeCoreTradeTest {
    private static final String NATIVE_NEX = "com.fs.starfarer.api.impl.campaign.rulecmd.Nex_AICores";
    private static final String PICKER_TITLE = "Nex native picker fixture";

    @Test void nexNativePickerDebitsOnlyTheActorAndPreservesReceiptsUnderDuplicateRelay() throws Exception {
        var nex = findNex();
        assumeTrue(nex != null, "Nexerelin 0.12.2d is not on the optional fixture classpath");
        assertTrue(nex.getProtectionDomain().getCodeSource().getLocation().getPath().endsWith("/ExerelinCore.jar"));
        for (int count = 2; count <= 4; count++) {
            for (int actor = 0; actor < count; actor++) {
                verifySale(count, actor);
            }
        }
    }

    private static Class<?> findNex() {
        try {
            return Class.forName(NATIVE_NEX, false, CoopAICoreTurnIn.class.getClassLoader());
        } catch (ClassNotFoundException missing) {
            return null;
        }
    }

    private static void verifySale(int playerCount, int actorIndex) {
        try (var rig = new CoopD11DNNativeCoreTradeTest.Rig(playerCount)) {
            enableNex();
            var actor = rig.ends.get(actorIndex);
            var seller = rig.worlds.get(actor);
            seller.use();
            CoopSeedSync.storeLocalPlayerId(actor.id());
            seller.coreValueMultiplier = 3f;
            seller.coreReputationMultiplier = 1f;
            var command = new CoopAICoreTurnIn();
            assertTrue(command.execute("coopNativeAiCoreReceipt", seller.dialog,
                    List.of(new Misc.Token("selectCores", Misc.TokenType.LITERAL)), Map.of()));
            // Only Nex's override reads this localized title; the vanilla picker uses a literal.
            assertEquals(PICKER_TITLE, seller.pickerTitle);
            assertEquals(Set.of("alpha_core", "beta_core", "gamma_core"), seller.offered.goods.keySet());

            var selection = new CoopD11DNNativeCoreTradeTest.Stock();
            selection.goods.put("alpha_core", 2f);
            selection.goods.put("gamma_core", 1f);
            seller.picker.pickedCargo(selection.cargo);
            seller.picker.pickedCargo(selection.cargo);
            var reputationUpdate = actorIndex == 0 ? CoopMessages.Type.REP_DELTA : CoopMessages.Type.GUEST_REP_DELTA;
            assertEquals(actorIndex == 0 ? 2 : 0, actor.net.queue.stream().filter(wire -> wire.message().type() == reputationUpdate).count());
            rig.deliver(true);
            long duplicates = rig.worlds.values().stream().mapToLong(world -> world.reliableRelay.duplicates()).sum();
            assertEquals(actorIndex == 0 ? 2L * (playerCount - 1) : 0, duplicates);

            for (var end : rig.ends) {
                var world = rig.worlds.get(end);
                boolean isSeller = end == actor;
                assertEquals(isSeller ? 63_000f : 0f, world.stock.credits.get());
                assertEquals(isSeller ? 1f : 3f, world.stock.goods.get("alpha_core"));
                assertEquals(isSeller ? 2f : 3f, world.stock.goods.get("gamma_core"));
                assertEquals(3f, world.stock.goods.get("beta_core"));
                assertEquals(20f, world.stock.goods.get("supplies"));
                assertEquals(isSeller ? 2 : 0, world.stock.removals);
                assertEquals(actorIndex == 0 || isSeller ? .11f : 0f, world.relations.getOrDefault("hegemony", 0f), .0001f);
                assertEquals(actorIndex == 0 || isSeller ? .0275f : 0f, world.personRep, .0001f);
                assertFalse(end.world.saved.containsKey("coop.sharedRewardPools.v1"));
                var ledgers = end.world.saved.entrySet().stream()
                        .filter(entry -> entry.getKey().startsWith("coop.career.commerce.")).toList();
                if (isSeller) {
                    assertEquals(2, world.factionMemory.get("$turnedIn_alpha_core"));
                    assertEquals(1, world.factionMemory.get("$turnedIn_gamma_core"));
                    assertEquals(3, world.factionMemory.get("$turnedIn_allCores"));
                    assertEquals(1, ledgers.size());
                    var entries = (Map<?, ?>) ledgers.get(0).getValue();
                    assertEquals(1, entries.size());
                    var row = CoopJson.parseObject((String) entries.values().iterator().next());
                    assertEquals(actor.id(), row.get("player"));
                    assertEquals("AI_CORE_TURN_IN", row.get("source"));
                    assertEquals("hegemony", row.get("target"));
                    assertEquals("63000.0", row.get("creditDelta"));
                    assertEquals(List.of(
                            Map.of("action", "REDEEM", "kind", "COMMODITY", "id", "alpha_core", "quantity", "2.0"),
                            Map.of("action", "REDEEM", "kind", "COMMODITY", "id", "gamma_core", "quantity", "1.0")), row.get("items"));
                } else {
                    assertTrue(world.factionMemory.keySet().stream().noneMatch(key -> key.startsWith("$turnedIn_")));
                    assertTrue(ledgers.isEmpty());
                }
            }
            System.out.printf("NEX_NATIVE_CORE_MATRIX players=%d actor=%s credits=63000 duplicateRelaysDropped=%d PASS%n",
                    playerCount, actorIndex == 0 ? "host" : "guest-" + actorIndex, duplicates);
        }
    }

    @Test void twoNexGuestsKeepTheirOwnSalesAcrossInterleavedConfirmations() {
        assertNotNull(findNex());
        CoopD11DNNativeCoreTradeTest.verifyInterleavedTurnIns(CoopNexNativeCoreTradeTest::enableNex);
    }

    private static void enableNex() {
        var manager = api(ModManagerAPI.class, (method, args) ->
                method.equals("isModEnabled") ? "nexerelin".equals(args[0]) : null);
        Global.setSettings(api(SettingsAPI.class, (method, args) -> switch (method) {
            case "getModManager" -> manager;
            case "getColor" -> Color.WHITE;
            case "getCurrentState" -> GameState.CAMPAIGN;
            case "getCommoditySpec" -> CoopD11DNNativeCoreTradeTest.stack((String) args[0], 1).getResourceIfResource();
            case "getString" -> "aiCoresSelect".equals(args[args.length - 1]) ? PICKER_TITLE : args[args.length - 1];
            default -> null;
        }));
    }
}
