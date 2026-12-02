package coop.compat;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class CoopFleetInteractionDialogWrapperTest {
    private static final class PatrolContact {
        final List<String> events = new ArrayList<>();
        CoopFleetInteractionDialogWrapper.DeferredEngageState state = CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;
        Object leave;
        final CoopFleetInteractionDialogWrapper wrapper = new CoopFleetInteractionDialogWrapper(new RecordingPlugin(events),
                new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                    @Override public boolean onEngage(InteractionDialogAPI d, String id, Object option, String plugin) { return false; }
                    @Override public CoopFleetInteractionDialogWrapper.DeferredEngageState prepareEncounterInitialization(InteractionDialogAPI d) { return state; }
                    @Override public void abandonEncounterInitialization(InteractionDialogAPI d) { events.add("abandon"); }
                });
        final InteractionDialogAPI dialog;
        PatrolContact() {
            var options = coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.OptionPanelAPI.class, (method, args) -> {
                if (method.equals("addOption")) leave = args[1];
                return null;
            });
            var text = coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.TextPanelAPI.class, (method, args) -> null);
            dialog = coop.testing.ApiProxies.proxy(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getPlugin" -> wrapper;
                case "getTextPanel" -> text;
                case "getOptionPanel" -> options;
                case "dismiss" -> { events.add("dismiss"); yield null; }
                default -> null;
            });
        }
    }

    @Test
    void originalEncounterTakesItsFirstSnapshotOnlyAfterTheOwnerIsReady() {
        var contact = new PatrolContact();
        contact.wrapper.init(contact.dialog);
        contact.wrapper.advance(.1f);
        contact.wrapper.optionSelected("engage", FleetInteractionDialogPluginImpl.OptionId.ENGAGE);
        assertTrue(contact.events.isEmpty());
        assertNotNull(contact.leave);
        contact.state = CoopFleetInteractionDialogWrapper.DeferredEngageState.READY;
        contact.wrapper.advance(.1f);
        contact.wrapper.advance(.1f);
        assertEquals(List.of("init", "advance"), contact.events);
    }

    @Test
    void lateOwnerReplyCannotStartAClosedNativeEncounter() {
        var contact = new PatrolContact();
        contact.wrapper.init(contact.dialog);
        contact.wrapper.optionSelected("leave", contact.leave);
        contact.state = CoopFleetInteractionDialogWrapper.DeferredEngageState.READY;
        contact.wrapper.advance(.1f);
        contact.wrapper.optionSelected("leave", contact.leave);
        contact.wrapper.init(contact.dialog);
        assertEquals(List.of("abandon", "dismiss"), contact.events);
        assertNull(contact.wrapper.getContext());
    }

    @Test
    void expiredOwnerRequestReleasesAndDismissesTheContactOnce() {
        var contact = new PatrolContact();
        contact.wrapper.init(contact.dialog);
        contact.state = CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
        contact.wrapper.advance(.1f);
        contact.wrapper.advance(.1f);
        assertEquals(List.of("abandon", "dismiss"), contact.events);
    }

    @Test void attachingAnExistingNativeDialogDoesNotInitializeItAgain() {
        List<String> events=new ArrayList<>();var delegate=new RecordingPlugin(events);
        var wrapper=new CoopFleetInteractionDialogWrapper(delegate,(d,id,data,name)->true);
        var dialog=(InteractionDialogAPI)java.lang.reflect.Proxy.newProxyInstance(InteractionDialogAPI.class.getClassLoader(),new Class[]{InteractionDialogAPI.class},(p,m,a)->m.getName().equals("getPlugin")?wrapper:null);
        wrapper.attachExisting(dialog);wrapper.optionSelected("engage",FleetInteractionDialogPluginImpl.OptionId.ENGAGE);
        assertEquals(List.of("option:ENGAGE"),events);
    }

    @Test
    void preBattleHookRunsBeforeNativeEngageAndDoesNotChangeOptionForwarding() {
        List<String> events = new ArrayList<>();
        RecordingPlugin delegate = new RecordingPlugin(events);
        CoopFleetInteractionDialogWrapper wrapper = new CoopFleetInteractionDialogWrapper(delegate,
                (dialog, optionId, optionData, pluginClassName) -> {
                    events.add("pre-offer:" + ((Enum<?>) optionData).name());
                    return true;
                });
        wrapper.init(null);

        Object engage = FleetInteractionDialogPluginImpl.OptionId.ENGAGE;
        wrapper.optionSelected("engage", engage);
        wrapper.optionSelected("engage", engage);
        wrapper.optionSelected("leave", FleetInteractionDialogPluginImpl.OptionId.LEAVE);

        assertEquals(List.of("init", "pre-offer:ENGAGE", "option:ENGAGE", "option:ENGAGE", "option:LEAVE"), events);
        assertEquals(delegate.getClass().getName(), wrapper.delegatePluginClassName());
    }

    @Test
    void failedPreBattleHookDoesNotBlockNativeOption() {
        List<String> events = new ArrayList<>();
        RecordingPlugin delegate = new RecordingPlugin(events);
        CoopFleetInteractionDialogWrapper wrapper = new CoopFleetInteractionDialogWrapper(delegate,
                (dialog, optionId, optionData, pluginClassName) -> {
                    events.add("pre-offer-failed");
                    return false;
                });
        wrapper.init(null);
        wrapper.optionSelected("engage", FleetInteractionDialogPluginImpl.OptionId.ENGAGE);
        wrapper.optionSelected("engage", FleetInteractionDialogPluginImpl.OptionId.ENGAGE);

        assertEquals(List.of("init", "pre-offer-failed", "option:ENGAGE", "pre-offer-failed", "option:ENGAGE"), events);
    }


    @Test
    void explicitCancellationIsObservedAfterAnOfferAndStillForwardedUnchanged() {
        List<String> events = new ArrayList<>();
        RecordingPlugin delegate = new RecordingPlugin(events);
        CoopFleetInteractionDialogWrapper.EngageOptionListener listener =
                new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                    @Override
                    public boolean onEngage(InteractionDialogAPI dialog, String optionId, Object optionData,
                                            String pluginClassName) {
                        events.add("pre-offer:" + ((Enum<?>) optionData).name());
                        return true;
                    }

                    @Override
                    public void onPreBattleCancellation(InteractionDialogAPI dialog, String optionId,
                                                        Object optionData, String pluginClassName) {
                        events.add("cancel-hook:" + ((Enum<?>) optionData).name());
                    }
                };
        CoopFleetInteractionDialogWrapper wrapper = new CoopFleetInteractionDialogWrapper(delegate, listener);
        wrapper.init(null);
        wrapper.optionSelected("engage", FleetInteractionDialogPluginImpl.OptionId.ENGAGE);
        wrapper.optionSelected("leave", FleetInteractionDialogPluginImpl.OptionId.LEAVE);

        assertEquals(List.of("init", "pre-offer:ENGAGE", "option:ENGAGE",
                "cancel-hook:LEAVE", "option:LEAVE"), events);
    }

    @Test
    void cancellationObserverFailureDoesNotBlockNativeOption() {
        List<String> events = new ArrayList<>();
        RecordingPlugin delegate = new RecordingPlugin(events);
        CoopFleetInteractionDialogWrapper.EngageOptionListener listener =
                new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                    @Override
                    public boolean onEngage(InteractionDialogAPI dialog, String optionId, Object optionData,
                                            String pluginClassName) {
                        return true;
                    }

                    @Override
                    public void onPreBattleCancellation(InteractionDialogAPI dialog, String optionId,
                                                        Object optionData, String pluginClassName) {
                        throw new IllegalStateException("test cleanup failure");
                    }
                };
        CoopFleetInteractionDialogWrapper wrapper = new CoopFleetInteractionDialogWrapper(delegate, listener);
        wrapper.init(null);
        wrapper.optionSelected("engage", FleetInteractionDialogPluginImpl.OptionId.ENGAGE);
        wrapper.optionSelected("leave", FleetInteractionDialogPluginImpl.OptionId.LEAVE);

        assertEquals(List.of("init", "option:ENGAGE", "option:LEAVE"), events);
    }


    @Test
    void hostEngageIsHeldUntilGuestAcceptsAndNativePluginThenReceivesOriginalOption() {
        List<String> events = new ArrayList<>();
        AtomicReference<CoopFleetInteractionDialogWrapper.DeferredEngageState> state =
                new AtomicReference<>(CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING);
        RecordingPlugin delegate = new RecordingPlugin(events);
        CoopFleetInteractionDialogWrapper wrapper = new CoopFleetInteractionDialogWrapper(delegate,
                new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                    @Override
                    public boolean onEngage(InteractionDialogAPI dialog, String optionId, Object optionData,
                                            String pluginClassName) {
                        events.add("offer");
                        return true;
                    }

                    @Override
                    public boolean shouldDeferNativeEngage(InteractionDialogAPI dialog, String optionId,
                                                           Object optionData, String pluginClassName) {
                        return true;
                    }

                    @Override
                    public CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(
                            InteractionDialogAPI dialog, String optionId, Object optionData,
                            String pluginClassName) {
                        return state.get();
                    }
                });
        wrapper.init(null);
        Object engage = FleetInteractionDialogPluginImpl.OptionId.ENGAGE;
        wrapper.optionSelected("engage", engage);
        wrapper.advance(0.016f);

        assertEquals(List.of("init", "offer"), events,
                "native Engage and native advance must remain held while the peer is deciding");

        state.set(CoopFleetInteractionDialogWrapper.DeferredEngageState.READY);
        wrapper.advance(0.016f);
        assertEquals(List.of("init", "offer", "option:ENGAGE", "advance"), events);
    }

    @Test
    void guestEngageIsHeldAfterAcceptUntilAuthorityStartAndThenForwardsOriginalOption() {
        List<String> events = new ArrayList<>();
        AtomicReference<CoopFleetInteractionDialogWrapper.DeferredEngageState> state =
                new AtomicReference<>(CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING);
        RecordingPlugin delegate = new RecordingPlugin(events);
        CoopFleetInteractionDialogWrapper wrapper = new CoopFleetInteractionDialogWrapper(delegate,
                new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                    @Override
                    public boolean onEngage(InteractionDialogAPI dialog, String optionId, Object optionData,
                                            String pluginClassName) {
                        events.add("accept");
                        return true;
                    }

                    @Override
                    public boolean shouldDeferNativeEngage(InteractionDialogAPI dialog, String optionId,
                                                           Object optionData, String pluginClassName) {
                        return true;
                    }

                    @Override
                    public CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(
                            InteractionDialogAPI dialog, String optionId, Object optionData,
                            String pluginClassName) {
                        return state.get();
                    }
                });
        wrapper.init(null);
        Object engage = FleetInteractionDialogPluginImpl.OptionId.ENGAGE;
        wrapper.optionSelected("engage", engage);
        wrapper.advance(0.016f);
        assertEquals(List.of("init", "accept"), events,
                "guest must not start its local scene simply because ACCEPT was sent");

        state.set(CoopFleetInteractionDialogWrapper.DeferredEngageState.READY);
        wrapper.advance(0.016f);
        assertEquals(List.of("init", "accept", "option:ENGAGE", "advance"), events,
                "authority START releases the unchanged native Engage option");
    }

    @Test
    void explicitLeaveWhileWaitingAbortsHeldEngageAndForwardsOnlyLeave() {
        List<String> events = new ArrayList<>();
        RecordingPlugin delegate = new RecordingPlugin(events);
        CoopFleetInteractionDialogWrapper wrapper = new CoopFleetInteractionDialogWrapper(delegate,
                new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                    @Override
                    public boolean onEngage(InteractionDialogAPI dialog, String optionId, Object optionData,
                                            String pluginClassName) {
                        events.add("offer");
                        return true;
                    }

                    @Override
                    public boolean shouldDeferNativeEngage(InteractionDialogAPI dialog, String optionId,
                                                           Object optionData, String pluginClassName) {
                        return true;
                    }

                    @Override
                    public CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(
                            InteractionDialogAPI dialog, String optionId, Object optionData,
                            String pluginClassName) {
                        return CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;
                    }

                    @Override
                    public void onPreBattleCancellation(InteractionDialogAPI dialog, String optionId,
                                                        Object optionData, String pluginClassName) {
                        events.add("abort-offer");
                    }

                    @Override
                    public void onDeferredEngageCancelled(InteractionDialogAPI dialog, String optionId,
                                                          Object optionData, String pluginClassName) {
                        events.add("discard-engage");
                    }
                });
        wrapper.init(null);
        wrapper.optionSelected("engage", FleetInteractionDialogPluginImpl.OptionId.ENGAGE);
        wrapper.optionSelected("leave", FleetInteractionDialogPluginImpl.OptionId.LEAVE);

        assertEquals(List.of("init", "offer", "abort-offer", "discard-engage", "option:LEAVE"), events);
        assertFalse(events.contains("option:ENGAGE"));
    }

    @Test
    void peerAcceptanceWinsRaceAgainstLateLeaveClick() {
        List<String> events = new ArrayList<>();
        AtomicReference<CoopFleetInteractionDialogWrapper.DeferredEngageState> state =
                new AtomicReference<>(CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING);
        RecordingPlugin delegate = new RecordingPlugin(events);
        CoopFleetInteractionDialogWrapper wrapper = new CoopFleetInteractionDialogWrapper(delegate,
                new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                    @Override
                    public boolean onEngage(InteractionDialogAPI dialog, String optionId, Object optionData,
                                            String pluginClassName) {
                        return true;
                    }

                    @Override
                    public boolean shouldDeferNativeEngage(InteractionDialogAPI dialog, String optionId,
                                                           Object optionData, String pluginClassName) {
                        return true;
                    }

                    @Override
                    public CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(
                            InteractionDialogAPI dialog, String optionId, Object optionData,
                            String pluginClassName) {
                        return state.get();
                    }
                });
        wrapper.init(null);
        wrapper.optionSelected("engage", FleetInteractionDialogPluginImpl.OptionId.ENGAGE);
        state.set(CoopFleetInteractionDialogWrapper.DeferredEngageState.READY);
        wrapper.optionSelected("leave", FleetInteractionDialogPluginImpl.OptionId.LEAVE);

        assertEquals(List.of("init", "option:ENGAGE"), events,
                "after peer acceptance, a late cancellation choice must not start a one-sided encounter");
    }


    @Test
    void abortedOrTimedOutOfferDiscardsHeldEngageWithoutStartingNativeBattle() {
        List<String> events = new ArrayList<>();
        AtomicReference<CoopFleetInteractionDialogWrapper.DeferredEngageState> state =
                new AtomicReference<>(CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING);
        RecordingPlugin delegate = new RecordingPlugin(events);
        CoopFleetInteractionDialogWrapper wrapper = new CoopFleetInteractionDialogWrapper(delegate,
                new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                    @Override
                    public boolean onEngage(InteractionDialogAPI dialog, String optionId, Object optionData,
                                            String pluginClassName) {
                        events.add("offer");
                        return true;
                    }

                    @Override
                    public boolean shouldDeferNativeEngage(InteractionDialogAPI dialog, String optionId,
                                                           Object optionData, String pluginClassName) {
                        return true;
                    }

                    @Override
                    public CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(
                            InteractionDialogAPI dialog, String optionId, Object optionData,
                            String pluginClassName) {
                        return state.get();
                    }

                    @Override
                    public void onDeferredEngageCancelled(InteractionDialogAPI dialog, String optionId,
                                                          Object optionData, String pluginClassName) {
                        events.add("discard-engage");
                    }
                });
        wrapper.init(null);
        wrapper.optionSelected("engage", FleetInteractionDialogPluginImpl.OptionId.ENGAGE);
        state.set(CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED);
        wrapper.advance(0.016f);

        assertEquals(List.of("init", "offer", "discard-engage", "advance"), events);
        assertFalse(events.contains("option:ENGAGE"));
    }

    @Test
    void cancelledTransitionBlocksOnlyTheStaleGuestEngage() {
        List<String> events = new ArrayList<>();
        RecordingPlugin delegate = new RecordingPlugin(events);
        CoopFleetInteractionDialogWrapper wrapper = new CoopFleetInteractionDialogWrapper(delegate,
                new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                    @Override
                    public boolean onEngage(InteractionDialogAPI dialog, String optionId, Object optionData,
                                            String pluginClassName) {
                        return false;
                    }

                    @Override
                    public boolean shouldBlockNativeEngage(InteractionDialogAPI dialog, String optionId,
                                                           Object optionData, String pluginClassName) {
                        return true;
                    }
                });
        wrapper.init(null);
        wrapper.optionSelected("engage", FleetInteractionDialogPluginImpl.OptionId.ENGAGE);
        wrapper.optionSelected("leave", FleetInteractionDialogPluginImpl.OptionId.LEAVE);
        assertEquals(List.of("init", "option:LEAVE"), events);
    }

    private static final class RecordingPlugin implements InteractionDialogPlugin {
        private final List<String> events;
        private RecordingPlugin(List<String> events) { this.events = events; }
        @Override public void init(InteractionDialogAPI dialog) { events.add("init"); }
        @Override public void optionSelected(String optionId, Object optionData) {
            events.add("option:" + (optionData instanceof Enum<?> e ? e.name() : String.valueOf(optionData)));
        }
        @Override public void optionMousedOver(String optionId, Object optionData) { }
        @Override public void advance(float amount) { events.add("advance"); }
        @Override public void backFromEngagement(EngagementResultAPI battleResult) { }
        @Override public Object getContext() { return null; }
        @Override public Map<String, MemoryAPI> getMemoryMap() { return Map.of(); }
    }
}
