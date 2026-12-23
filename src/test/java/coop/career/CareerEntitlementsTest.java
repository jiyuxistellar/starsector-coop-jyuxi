package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemSpecAPI;
import com.fs.starfarer.api.campaign.impl.items.JanusDevicePlugin;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import coop.seed.CoopSeedSync;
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
    private SettingsAPI previousSettings;

    @BeforeEach
    void setUpFactory() {
        previousFactory = Global.getFactory();
        previousSettings = Global.getSettings();
        Global.setFactory(proxy(FactoryAPI.class, (method, args) -> null));
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }

    @AfterEach
    void restoreFactory() {
        Global.setFactory(previousFactory);
        Global.setSettings(previousSettings);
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
    void aGuestAtTheAcademyCanGetTheSameOriginalConclusionWithoutAHostDialog() {
        var fixture = new Fixture(false);
        assertTrue(fixture.journal.cards(OWNER).isEmpty());
        NativeJanusConclusion.offerAtAcademy(fixture.journal, MISSION, OWNER, fixture.mission);
        NativeJanusConclusion.offerAtAcademy(fixture.journal, MISSION, OTHER, fixture.mission);
        assertTrue(fixture.journal.cards(OTHER).isEmpty());
        var offer = fixture.journal.cards(OWNER).get(0);
        assertEquals("剧情已推进", fixture.journal.execute(OWNER, offer, "CONCLUDE"));
        assertEquals(1, fixture.mission.calls);
        assertEquals(1, fixture.journal.cards(OWNER).stream().filter(card -> card.title().contains("雅努斯")).count());
    }

    @Test
    void nativeInstallationOfTheOneDeviceSharesPassageAndKnownGatesWithEverySeat() {
        var previousSector = Global.getSector();
        var previousSound = Global.getSoundPlayer();
        try {
            var host = new Fixture(false);
            var a = new Fixture(false);
            var b = new Fixture(false);
            var c = new Fixture(false);
            for (var world : List.of(host, a, b, c)) {
                world.data.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "shared-galatia");
                world.addGate("galatia-gate", world == host);
                world.addGate("magec-gate", world == host);
            }
            Global.setSector(host.sector);
            host.memory.put(GateEntityPlugin.GATES_ACTIVE, true);
            host.memory.put(GateEntityPlugin.PLAYER_CAN_USE_GATES, true);
            host.memory.put("$gaATG_foundZal", true);
            var authority = new JanusGateAccess(host.sector);
            assertFalse(JanusGateAccess.canPublishNativeAccess(host.sector));
            assertFalse(sync(authority, host, OWNER, Map.of(), true).containsKey("janusIntegrated"));

            NativeJanusConclusion.offerAtAcademy(host.journal, MISSION, OWNER, host.mission);
            var card = host.journal.cards(OWNER).get(0);
            assertEquals("该剧情选项已失效", host.journal.execute(OTHER, card, "CONCLUDE"));
            assertEquals("剧情已推进", host.journal.execute(OWNER, card, "CONCLUDE"));
            for (var personal : host.journal.cards(OWNER)) if (personal.choices().stream().anyMatch(choice -> "CLAIM".equals(choice.id())))
                assertEquals("已确认领取，正在核对到账", host.journal.execute(OWNER, personal, "CLAIM"));
            assertEquals(2, host.transfers.pending(OWNER).size());
            Global.setSector(a.sector);
            for (var effect : host.transfers.pending(OWNER)) {
                assertEquals("APPLIED", a.transfers.apply(OWNER, effect, a.fleet));
                assertEquals("APPLIED", a.transfers.apply(OWNER, effect, a.fleet));
                host.transfers.acknowledge(OWNER, effect.id(), "APPLIED");
            }
            host.journal.advance();
            assertEquals(1, a.storyPoints);
            assertEquals(1, a.janusCount);

            var guest = new JanusGateAccess(a.sector);
            guest.receive(OWNER, sync(authority, host, OWNER, Map.of(), true));
            a.memory.put(GateEntityPlugin.PLAYER_CAN_USE_GATES, true);
            a.memory.put(GateEntityPlugin.GATES_ACTIVE, true);
            var pending = new LinkedHashMap<String, Object>();
            guest.writeGuest(OWNER, a.transfers, pending);
            assertFalse(pending.containsKey("janusInstallation"), "holding a device cannot publish room access");
            var plugin = new JanusDevicePlugin() {
                @Override public SpecialItemSpecAPI getSpec() {
                    return proxy(SpecialItemSpecAPI.class, (method, args) -> method.equals("getSoundId") ? "integration" : null);
                }
                @Override public String getName() { return "Janus"; }
            };
            Global.setSoundPlayer(proxy(SoundPlayerAPI.class, (method, args) -> null));
            plugin.performRightClickAction();
            if (plugin.shouldRemoveOnRightClickAction()) a.cargo.removeItems(CargoAPI.CargoItemType.SPECIAL,
                    new com.fs.starfarer.api.campaign.SpecialItemData(Items.JANUS, null), 1);
            assertEquals(0, a.janusCount);

            guest = new JanusGateAccess(a.sector);
            authority = new JanusGateAccess(host.sector);
            guest.receive(OWNER, sync(authority, host, OWNER, Map.of(), true));
            guest.writeGuest(OWNER, new CareerTransfers(a.data, "host"), pending);
            assertNotNull(pending.get("janusInstallation"));
            assertFalse(sync(authority, host, OWNER, pending, false).containsKey("janusIntegrated"));
            assertFalse(sync(authority, host, OTHER, pending, true).containsKey("janusIntegrated"));
            var wrongWorld = new LinkedHashMap<>(pending);
            wrongWorld.put("janusCampaign", "another-sector");
            assertFalse(sync(authority, host, OWNER, wrongWorld, true).containsKey("janusIntegrated"));
            assertEquals("true", sync(authority, host, OWNER, pending, true).get("janusIntegrated"));
            assertTrue(host.memoryApi.getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES));

            Global.setSector(b.sector);
            new JanusGateAccess(b.sector).receive("B", sync(authority, host, "B", Map.of(), true));
            host.memory.remove(GateEntityPlugin.PLAYER_CAN_USE_GATES);
            Global.setSector(c.sector);
            var restored = coop.net.CoopJson.parseObject(coop.compat.CoopNexCommandLedger.json(
                    sync(new JanusGateAccess(host.sector), host, "C", Map.of(), true)));
            assertEquals("true", restored.get("janusIntegrated"));
            new JanusGateAccess(c.sector).receive("C", restored);
            new JanusGateAccess(c.sector).receive("C", restored);
            for (var world : List.of(b, c)) {
                assertTrue(world.memoryApi.getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES));
                assertEquals(-1f, world.memoryApi.getExpire(GateEntityPlugin.PLAYER_CAN_USE_GATES));
                assertEquals(2, world.memoryApi.getInt(GateEntityPlugin.NUM_GATES_SCANNED));
                assertEquals(2, ((GateEntityPlugin.GateData) world.data.get(GateEntityPlugin.GATE_DATA)).scanned.size());
                assertEquals(0, world.janusCount);
                assertEquals(0, world.storyPoints);
            }
            assertEquals(0, host.janusCount);
            assertEquals(1, a.specialAdds);
        } finally {
            Global.setSector(previousSector);
            Global.setSoundPlayer(previousSound);
        }
    }

    private static Map<String, Object> sync(JanusGateAccess authority, Fixture host, String player,
                                             Map<String, Object> request, boolean currentConnection) {
        var reply = new LinkedHashMap<String, Object>();
        authority.snapshot(player, request, reply, host.journal, currentConnection);
        return reply;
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

    static final class Fixture {
        final Map<String, Object> data = new LinkedHashMap<>();
        final Map<String, Object> memory = new LinkedHashMap<>();
        final Map<String, SectorEntityToken> gates = new LinkedHashMap<>();
        final CareerTransfers transfers = new CareerTransfers(data, "host");
        final FakeMission mission = new FakeMission(memory);
        final MemoryAPI memoryApi = proxy(MemoryAPI.class, (method, args) -> switch (method) {
            case "get" -> memory.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(memory.get(args[0]));
            case "getInt" -> memory.get(args[0]) instanceof Number number ? number.intValue() : 0;
            case "getExpire" -> memory.containsKey(args[0]) ? -1f : 0f;
            case "set" -> memory.put((String) args[0], args[1]);
            default -> null;
        });
        int janusCount;
        int specialAdds;
        int storyPoints;
        final CargoAPI cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
            case "getQuantity" -> (float) janusCount;
            case "addSpecial" -> {
                janusCount += (Float) args[1];
                specialAdds++;
                yield null;
            }
            case "removeItems" -> { janusCount -= ((Number) args[2]).intValue(); yield null; }
            default -> null;
        });
        final FleetDataAPI fleetData = proxy(FleetDataAPI.class, (method, args) -> null);
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getCargo" -> cargo;
            case "getFleetData" -> fleetData;
            default -> null;
        });
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class, (method, args) -> method.equals("getMessageDisplay")
                ? proxy(com.fs.starfarer.api.campaign.MessageDisplayAPI.class, (messageMethod, messageArgs) -> null) : null);
        final MutableCharacterStatsAPI stats = proxy(MutableCharacterStatsAPI.class, (method, args) -> switch (method) {
            case "getStoryPoints" -> storyPoints;
            case "addStoryPoints" -> { storyPoints += (Integer) args[0]; yield null; }
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getMemoryWithoutUpdate" -> memoryApi;
            case "getPersistentData" -> data;
            case "getPlayerFleet" -> fleet;
            case "getPlayerStats" -> stats;
            case "getEntityById" -> gates.get(args[0]);
            case "getCampaignUI" -> ui;
            default -> null;
        });
        final NativeJanusConclusion nativeChoice = new NativeJanusConclusion(sector);
        final CareerEntitlements journal = new CareerEntitlements(data, transfers, nativeChoice);

        Fixture() { this(true); }

        Fixture(boolean hostDialog) {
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
            if (hostDialog) NativeJanusConclusion.offer(journal, MISSION, OWNER, mission, dialog);
        }

        void addGate(String id, boolean scanned) {
            var gateMemory = coop.testing.ApiProxies.memory(new LinkedHashMap<>(Map.of(GateEntityPlugin.GATE_SCANNED, scanned)));
            var gatePlugin = new GateEntityPlugin() { @Override public void advance(float amount) {} };
            var gate = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getCustomPlugin" -> gatePlugin;
                case "getMemoryWithoutUpdate" -> gateMemory;
                default -> null;
            });
            gates.put(id, gate);
            if (scanned) ((GateEntityPlugin.GateData) data.computeIfAbsent(GateEntityPlugin.GATE_DATA,
                    ignored -> new GateEntityPlugin.GateData())).scanned.add(gate);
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
            if (m.getName().equals("equals")) return p == args[0];
            if (m.getName().equals("hashCode")) return System.identityHashCode(p);
            Object value = method.apply(m.getName(), args);
            if (value != null) return value;
            if (m.getReturnType() == boolean.class) return false;
            if (m.getReturnType() == float.class) return 0f;
            return null;
        }));
    }
}
