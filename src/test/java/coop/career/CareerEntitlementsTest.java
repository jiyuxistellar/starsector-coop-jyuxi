package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class CareerEntitlementsTest {
    private static final String OWNER = "A";
    private static final String OTHER = "B";
    private static final String MISSION = "mission-id";

    private FactoryAPI previousFactory;

    @BeforeEach
    void setUpFactory() {
        previousFactory = Global.getFactory();
        Global.setFactory(proxy(FactoryAPI.class, (method, args) -> null));
    }

    @AfterEach
    void restoreFactory() {
        Global.setFactory(previousFactory);
    }

    @Test
    void lostReplyRetainsOneOwnerAndDeliversJanusOnce() {
        var fixture = new Fixture();
        var first = new CareerEntitlements(fixture.data, fixture.transfers, fixture.nativeChoice);
        var option = first.cards(OWNER).get(0);
        assertTrue(first.cards(OTHER).isEmpty());
        assertTrue(NativeJanusConclusion.blocksNativeSelection(fixture.sector));
        assertEquals("该剧情选项已失效", first.execute(OTHER, option, "CONCLUDE"));

        assertEquals("剧情已推进", first.execute(OWNER, option, "CONCLUDE"));
        assertEquals(GAAtTheGates.Stage.COMPLETED, fixture.mission.getCurrentStage());
        assertEquals(1, fixture.mission.calls);
        assertEquals(Boolean.TRUE, fixture.memory.get(GateEntityPlugin.GATES_ACTIVE));
        assertEquals(Boolean.FALSE, fixture.memory.get(GateEntityPlugin.PLAYER_CAN_USE_GATES));

        var afterReload = new CareerEntitlements(fixture.data,
                new CareerTransfers(fixture.data, "host"), fixture.nativeChoice);
        assertEquals("该剧情选项已失效", afterReload.execute(OWNER, option, "CONCLUDE"));
        assertEquals(1, fixture.mission.calls);

        var janus = afterReload.cards(OWNER).stream().filter(card -> card.title().contains("雅努斯")).findFirst().orElseThrow();
        assertEquals("已确认领取，正在核对到账", afterReload.execute(OWNER, janus, "CLAIM"));
        var effect = fixture.transfers.pending(OWNER).get(0);
        assertEquals("SPECIAL", effect.kind());
        assertEquals(Items.JANUS, effect.item());
        Map<String, Object> recipientSave = new LinkedHashMap<>();
        var guestTransfers = new CareerTransfers(recipientSave, "guest");
        assertEquals("APPLIED", guestTransfers.apply(OWNER, effect, fixture.fleet));
        assertEquals(1, fixture.specialAdds);

        // The effect's first reply is lost before the host can save it.
        fixture.transfers.acknowledge(OTHER, effect.id(), "APPLIED");
        afterReload.advance();
        assertEquals("等待确认", find(afterReload, janus).state());
        guestTransfers = new CareerTransfers(recipientSave, "guest");
        assertEquals("APPLIED", guestTransfers.apply(OWNER, effect, fixture.fleet));
        fixture.transfers.acknowledge(OWNER, effect.id(), "APPLIED");
        afterReload.advance();
        assertEquals(1, fixture.specialAdds);
        assertEquals("已处理", find(afterReload, janus).state());
        assertTrue(afterReload.cards(OTHER).isEmpty());
    }

    @Test
    void recordedChoiceOutlivesItsNativeDialogAndDoesNotTrustDifferentMission() {
        var fixture = new Fixture();
        var decision = fixture.journal.cards(OWNER).get(0);
        fixture.data.put("coop.career.nativeIdentity.v1", Map.of("other-instance", fixture.mission));
        fixture.journal.advance();
        assertEquals("已失效", find(fixture.journal, decision).state());
        assertTrue(find(fixture.journal, decision).choices().isEmpty());
        assertEquals(0, fixture.mission.calls);
        assertFalse(NativeJanusConclusion.blocksNativeSelection(fixture.sector));
    }

    @Test
    void finishesInterruptedNativeStageOnceWhenCompletionIsReadBack() {
        var fixture = new Fixture();
        var decision = fixture.journal.cards(OWNER).get(0);
        fixture.mission.fail = true;
        assertThrows(IllegalStateException.class, () -> fixture.journal.execute(OWNER, decision, "CONCLUDE"));
        assertEquals("等待确认", find(fixture.journal, decision).state());
        assertEquals(1, fixture.mission.calls);
        assertEquals(1, fixture.journal.cards(OWNER).size());

        fixture.memory.remove("$gaATG_ref");
        var reloaded = new CareerEntitlements(fixture.data, fixture.transfers, new NativeJanusConclusion(fixture.sector));
        reloaded.advance();
        assertEquals(1, fixture.mission.calls);
        assertEquals("已处理", find(reloaded, decision).state());
        assertEquals(3, reloaded.cards(OWNER).size());
        reloaded.advance();
        assertEquals(3, reloaded.cards(OWNER).size());
    }

    @Test
    void completedChapterFlagsAloneCannotSettleAnUnprovenSavedChoice() {
        var fixture = new Fixture();
        var card = fixture.journal.cards(OWNER).get(0);
        var savedChoices = CareerBoard.table(fixture.data, "personalChoices");
        var pending = CareerEntitlements.Decision.parse(savedChoices.get(card.id()));
        savedChoices.put(card.id(), pending.withState(CareerEntitlements.State.APPLYING, "CONCLUDE").encode());
        fixture.memory.remove("$gaATG_ref");
        fixture.memory.put("$gaATG_completed", true);
        fixture.memory.put("$gaATG_missionCompleted", true);

        var reloaded = new CareerEntitlements(fixture.data, fixture.transfers, new NativeJanusConclusion(fixture.sector));
        reloaded.advance();
        assertEquals("待核对", find(reloaded, card).state());
        assertEquals(1, reloaded.cards(OWNER).size());
        assertTrue(fixture.transfers.pending(OWNER).isEmpty());
        assertEquals(0, fixture.mission.calls);
    }

    @Test
    void previouslyNativeAwardCannotBeRequested() {
        var fixture = new Fixture();
        fixture.journal.reserveAsset(MISSION, "native-asset", "known original award", "原生船", OWNER,
                "SHIP", "native-ship", "serialized payload", 1, true);
        var asset = fixture.journal.cards(OWNER).stream().filter(card -> card.title().equals("原生船")).findFirst().orElseThrow();
        assertEquals("已处理", asset.state());
        assertTrue(asset.choices().isEmpty());
        assertEquals("该物品无法领取", fixture.journal.execute(OWNER, asset, "CLAIM"));
        assertTrue(fixture.transfers.pending(OWNER).isEmpty());
    }

    @Test
    void recoveringExistingJanusWithMissingReceiptDoesNotAddASecondCopy() {
        var fixture = new Fixture();
        fixture.janusCount = 1;
        var transfer = new CareerTransfers.Effect("janus-id", OWNER, "SPECIAL", Items.JANUS, "", 1);
        var receipt = new CareerTransfers(new LinkedHashMap<>(), "owner");
        assertEquals("APPLIED", receipt.apply(OWNER, transfer, fixture.fleet));
        assertEquals(0, fixture.specialAdds);
    }

    private static CareerBoard.Card find(CareerEntitlements journal, CareerBoard.Card card) {
        return journal.cards(OWNER).stream().filter(current -> current.id().equals(card.id())).findFirst().orElseThrow();
    }

    private static final class Fixture {
        final Map<String, Object> data = new LinkedHashMap<>();
        final Map<String, Object> memory = new LinkedHashMap<>();
        final CareerTransfers transfers = new CareerTransfers(data, "host");
        final FakeMission mission = new FakeMission(memory);
        final MemoryAPI memoryApi = proxy(MemoryAPI.class, (method, args) -> switch (method) {
            case "get" -> memory.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(memory.get(args[0]));
            case "set" -> memory.put((String) args[0], args[1]);
            default -> null;
        });
        int janusCount;
        int specialAdds;
        final CargoAPI cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
            case "getQuantity" -> (float) janusCount;
            case "addSpecial" -> {
                janusCount += (Float) args[1];
                specialAdds++;
                yield null;
            }
            default -> null;
        });
        final FleetDataAPI fleetData = proxy(FleetDataAPI.class, (method, args) -> null);
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getCargo" -> cargo;
            case "getFleetData" -> fleetData;
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getMemoryWithoutUpdate" -> memoryApi;
            case "getPersistentData" -> data;
            default -> null;
        });
        final NativeJanusConclusion nativeChoice = new NativeJanusConclusion(sector);
        final CareerEntitlements journal = new CareerEntitlements(data, transfers, nativeChoice);

        Fixture() {
            memory.put("$gaATG_ref", mission);
            data.put("coop.career.nativeIdentity.v1", Map.of(MISSION, mission));
            var station = proxy(SectorEntityToken.class, (method, args) -> method.equals("getId")
                    ? "station_galatia_academy" : null);
            var options = proxy(OptionPanelAPI.class, (method, args) -> method.equals("hasOption")
                    ? "gaATG_conclusion".equals(args[0]) : null);
            var dialog = proxy(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getOptionPanel" -> options;
                case "getInteractionTarget" -> station;
                default -> null;
            });
            NativeJanusConclusion.offer(journal, MISSION, OWNER, mission, dialog);
        }
    }

    private static class FakeMission extends GAAtTheGates {
        final Map<String, Object> memory;
        Stage stage = Stage.ZAL_TO_GALATIA;
        int calls;
        boolean fail;

        FakeMission(Map<String, Object> memory) {
            this.memory = memory;
        }

        @Override
        public Object getCurrentStage() { return stage; }

        @Override
        public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap) {
            stage = Stage.COMPLETED;
            memory.put("$gaATG_missionCompleted", true);
            calls++;
            if (fail) throw new IllegalStateException("simulated abort after native completion");
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> method) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, args) -> {
            Object value = method.apply(m.getName(), args);
            if (value != null) return value;
            if (m.getReturnType() == boolean.class) return false;
            if (m.getReturnType() == float.class) return 0f;
            return null;
        }));
    }
}
