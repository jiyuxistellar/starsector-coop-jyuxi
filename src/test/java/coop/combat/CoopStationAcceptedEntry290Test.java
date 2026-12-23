package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.compat.CoopStationMarketDialog;
import coop.net.CoopMessages;
import java.awt.Color;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real native saved-option records and Bridge/wrapper handlers, with simulated campaign UI. */
class CoopStationAcceptedEntry290Test {
    private final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();
    @BeforeEach void setup() { settings.setup(); }
    @AfterEach void restore() { settings.reset(); }

    static Object nativeOption(Object value) {
        try {
            return Class.forName("com.fs.starfarer.ui.newui.OoOO$o")
                    .getConstructor(String.class, Object.class, Color.class, String.class)
                    .newInstance("Native option", value, Color.WHITE, null);
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    static Object optionData(Object option) {
        try { return option.getClass().getMethod(coop.Rc8Fixture.name("new","Ò00000")).invoke(option); }
        catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    static void metadata(Object option, String field, Object value) {
        try { option.getClass().getField(coop.Rc8Fixture.field(field)).set(option, value); }
        catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    static class UI implements AutoCloseable {
        final Rig room;
        final End local;
        final CoopBattleBridge bridge;
        final Map<Object, Object> options = new LinkedHashMap<>();
        final List<Object> nativeCalls = new ArrayList<>();
        final AtomicReference<InteractionDialogPlugin> plugin = new AtomicReference<>();
        final CoopD11CEStationConsentTest.Station station;
        Object confirmation;
        final OptionPanelAPI panel = api(OptionPanelAPI.class, (method, args) -> switch (method) {
            case "hasOption", "optionHasConfirmDelegate" -> options.containsKey(args[0]);
            case "hasOptions" -> !options.isEmpty();
            case "getOptionDataBeingConfirmed" -> confirmation;
            case "getSavedOptionList" -> new ArrayList<>(options.values());
            case "clearOptions" -> { options.clear(); yield null; }
            case "addOption" -> { add(args[1]); yield null; }
            case "removeOption" -> { options.remove(args[0]); yield null; }
            case "addOptionConfirmation" -> {
                Object saved = options.get(args[0]);
                if (args.length == 2) metadata(saved, "Ò00000", args[1]);
                else {
                    metadata(saved, "ø00000", args[1]);
                    metadata(saved, "Õ00000", args[2]);
                    metadata(saved, "õ00000", args[3]);
                }
                yield null;
            }
            case "restoreSavedOptions" -> {
                options.clear();
                for (Object saved : (List<?>) args[0]) add(optionData(saved));
                yield null;
            }
            default -> null;
        });
        final InteractionDialogAPI dialog;
        final CoopStationMarketDialog wrapper;
        UI(Rig room, End local) {
            this.room = room;
            this.local = local;
            if (local == room.h) local.session.recordSeedLock(123, "seed", "fp");
            station = new CoopD11CEStationConsentTest.Station("station-" + local.id());
            CampaignFleetAPI original = station.body.get();
            FleetDataAPI data = api(FleetDataAPI.class, (method, args) -> switch (method) {
                case "getMembersListCopy" -> List.of(api(com.fs.starfarer.api.fleet.FleetMemberAPI.class, (m, a) -> null));
                case "getNumMembers" -> 1;
                default -> null;
            });
            station.body.set((CampaignFleetAPI) java.lang.reflect.Proxy.newProxyInstance(
                    CampaignFleetAPI.class.getClassLoader(), new Class<?>[]{CampaignFleetAPI.class},
                    (object, method, args) -> method.getName().equals("getFleetData") ? data : method.invoke(original, args)));
            bridge = CoopD11BQPursuitTest.fresh(local, room);
            dialog = api(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getPlugin" -> plugin.get();
                case "setPlugin" -> { plugin.set((InteractionDialogPlugin) args[0]); yield null; }
                case "getInteractionTarget" -> station.token;
                case "getOptionPanel" -> panel;
                default -> null;
            });
            RuleBasedInteractionDialogPluginImpl nativeMarket = new RuleBasedInteractionDialogPluginImpl() {
                @Override public void optionSelected(String text, Object value) { nativeCalls.add(value); }
                @Override public void advance(float amount) { }
            };
            add("mktEngage");
            add("mktGoBack");
            wrapper = new CoopStationMarketDialog(nativeMarket, bridge, dialog);
            plugin.set(wrapper);
        }
        void add(Object value) { options.put(value, nativeOption(value)); }
        void show() {
            CampaignUIAPI ui = api(CampaignUIAPI.class, (method, args) -> method.equals("getCurrentInteractionDialog") ? dialog : null);
            Global.setSector(api(SectorAPI.class, (method, args) -> switch (method) {
                case "getCampaignUI" -> ui;
                case "getPersistentData" -> room.saved;
                default -> null;
            }));
        }
        void acceptHostSupport(End initiator) throws Exception {
            set(bridge, "initialInitiatorTarget", "station-market:jangala");
            set(bridge, "pendingEncounterInitiator", initiator.id());
            set(bridge, "acceptedHostEntryDialog", dialog);
            set(bridge, "acceptedHostEntryOwner", initiator.id());
            set(bridge, "acceptedHostEntryTarget", "station-market:jangala");
            set(bridge, "acceptedHostEntryDeadline", Long.MAX_VALUE);
        }
        @Override public void close() { bridge.close(); }
    }
    static CoopMessages.Message continuationOffer(Rig room, End initiator) {
        return room.h.net.wire.stream().filter(packet -> packet.to().equals(initiator.id()))
                .map(Wire::m).filter(message -> message.type() == CoopMessages.Type.ENCOUNTER_CONTINUATION
                        && CoopMessages.payload(message).requiredString("action").equals("OFFER"))
                .reduce((before, after) -> after).orElseThrow();
    }
    @TestFactory Collection<DynamicTest> everyGuestCanReleaseAcceptedStationEntryWithNativeLookupBehavior() {
        List<DynamicTest> cases = new ArrayList<>();
        for (int count : List.of(2, 3, 4)) for (int seat = 1; seat < count; seat++) {
            int participants = count, initiatingSeat = seat;
            cases.add(DynamicTest.dynamicTest(participants + " players, initiator seat " + initiatingSeat, () -> {
                try (Rig room = new Rig()) {
                    List<End> players = List.of(room.h, room.a, room.b, room.c);
                    for (End absent : players.subList(participants, players.size())) room.h.session.removePeer(absent.id());
                    End initiator = players.get(initiatingSeat);
                    try (UI host = new UI(room, room.h); UI guest = new UI(room, initiator)) {
                        guest.show();
                        guest.wrapper.optionSelected("攻击空间站", "mktEngage");
                        assertEquals("station-market:jangala", get(guest.bridge, "requestedGuestFleetId"));
                        assertTrue(guest.nativeCalls.isEmpty());
                        host.acceptHostSupport(initiator);
                        host.show();
                        host.bridge.refreshEncounterContinuation(host.dialog);
                        CoopBattleTransition transition = (CoopBattleTransition) get(host.bridge, "sharedBattleTransition");
                        assertNotNull(transition, "existing mktEngage is a lookup hit, not proof of a native confirmation");
                        assertEquals(participants - 1, transition.participantPlayerIds().size());
                        assertEquals(Set.of("coop.awaitInitiator"), host.options.keySet());
                        assertTrue(host.nativeCalls.isEmpty());
                        for (End participant : players.subList(1, participants)) {
                            host.bridge.handle(CoopMessages.battleTransition(room.h.session.sessionId(), 100, 1,
                                    transition.transitionId(), transition.battleId(), CoopMessages.BattleTransitionAction.ACCEPT,
                                    "explicit participant consent", "station", "Corvus", "station-market:jangala")
                                    .withSenderId(participant.id()));
                        }
                        assertEquals(CoopBattleTransition.Phase.ACCEPTED, transition.phase());
                        assertTrue(host.nativeCalls.isEmpty(), "host waits for the encounter initiator's real choice");
                        CoopMessages.Message offer = continuationOffer(room, initiator);
                        guest.show();
                        guest.bridge.handle(offer);
                        guest.wrapper.advance(.01f);
                        String token = CoopMessages.payload(offer).requiredString("token");
                        assertTrue(guest.options.containsKey("coop.initialEngage:" + token));
                        guest.wrapper.optionSelected("继续交战", "coop.initialEngage:" + token);
                        CoopMessages.Message select = initiator.net.wire.stream().map(Wire::m)
                                .filter(message -> message.type() == CoopMessages.Type.ENCOUNTER_CONTINUATION
                                        && CoopMessages.payload(message).requiredString("action").equals("SELECT"))
                                .reduce((before, after) -> after).orElseThrow();
                        host.show();
                        host.bridge.handle(select);
                        assertEquals(CoopBattleTransition.Phase.STARTING, transition.phase());
                        host.wrapper.advance(.01f);
                        host.wrapper.advance(.01f);
                        assertEquals(List.of("mktEngage"), host.nativeCalls);
                        host.bridge.handle(select);
                        host.bridge.refreshEncounterContinuation(host.dialog);
                        assertEquals(1, host.nativeCalls.size(), "duplicate decision cannot execute native attack again");
                        assertEquals(initiator.id(), get(host.bridge, "sharedEncounterInitiator"));
                    }
                }
            }));
        }
        return cases;
    }
    @TestFactory Collection<DynamicTest> hiddenHostMenuRetainsNativeConfirmationsAcrossCallbacks() {
        List<DynamicTest> cases = new ArrayList<>();
        for (boolean story : List.of(false, true)) {
            cases.add(DynamicTest.dynamicTest("covered native confirmation story=" + story, () -> {
                try (Rig room = new Rig(); UI host = new UI(room, room.h)) {
                    Object attack = host.options.get("mktEngage");
                    if (story) metadata(attack, "Ò00000", api(StoryPointActionDelegate.class, (method, args) -> null));
                    else {
                        metadata(attack, "ø00000", "Confirm this attack");
                        metadata(attack, "Õ00000", "Proceed");
                        metadata(attack, "õ00000", "Cancel");
                    }
                    set(host.bridge, "initialInitiatorTarget", "station-market:jangala");
                    set(host.bridge, "pendingEncounterInitiator", room.a.id());
                    host.show();
                    host.bridge.refreshEncounterContinuation(host.dialog);
                    assertEquals(Set.of("coop.awaitInitiator"), host.options.keySet());
                    for (int callback = 0; callback < 2; callback++) {
                        host.bridge.runNativeEncounterCall(host.dialog, false, () -> {
                            assertTrue(host.options.containsKey("mktEngage"));
                            assertFalse(host.wrapper.continuationGate().canStageAcceptedEngage("mktEngage"),
                                    "restoring a covered native menu must retain its confirmation");
                        });
                        assertEquals(Set.of("coop.awaitInitiator"), host.options.keySet());
                    }
                    assertTrue(host.nativeCalls.isEmpty());
                }
            }));
        }
        return cases;
    }
    @TestFactory Collection<DynamicTest> actualConfirmationMetadataStillBlocksAcceptedStationEntry() {
        List<DynamicTest> cases = new ArrayList<>();
        for (String field : List.of("ø00000", "Õ00000", "õ00000", "Ò00000", "pending")) {
            cases.add(DynamicTest.dynamicTest("native confirmation " + field, () -> {
                try (Rig room = new Rig(); UI host = new UI(room, room.h)) {
                    Object attack = host.options.get("mktEngage");
                    if (field.equals("pending")) host.confirmation = "mktEngage";
                    else metadata(attack, field, field.equals("Ò00000")
                            ? api(StoryPointActionDelegate.class, (method, args) -> null) : "Confirm attack");
                    host.show();
                    assertFalse(host.wrapper.continuationGate().canStageAcceptedEngage("mktEngage"));
                    assertTrue(host.nativeCalls.isEmpty());
                }
            }));
        }
        return cases;
    }
}
