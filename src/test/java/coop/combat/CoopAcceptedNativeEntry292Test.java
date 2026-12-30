package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopFleetInteractionCampaignPlugin;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.fleet.CoopNpcFleetSetSnapshot;
import coop.net.CoopMessages;
import exerelin.campaign.battle.NexFleetInteractionDialogPluginImpl;
import java.awt.Color;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real stock ENGAGE/updatePreCombat/CONTINUE_INTO_BATTLE code, with headless native API boundaries. */
class CoopAcceptedNativeEntry292Test {
    SettingsAPI priorSettings;
    FactoryAPI priorFactory;
    @BeforeEach void setup() {
        priorSettings = Global.getSettings();
        priorFactory = Global.getFactory();
        Global.setSettings(api(SettingsAPI.class, (method, args) -> switch (method) {
            case "getColor" -> Color.WHITE;
            case "getString" -> "Native encounter option";
            case "getCurrentState" -> GameState.CAMPAIGN;
            default -> null;
        }));
        Global.setFactory(api(FactoryAPI.class, (method, args) -> switch (method) {
            case "createCargo" -> api(CargoAPI.class, (m, a) -> null);
            case "createCrewComposition" -> api(com.fs.starfarer.api.fleet.CrewCompositionAPI.class, (m, a) -> null);
            default -> null;
        }));
    }
    @AfterEach void restore() {
        Global.setSettings(priorSettings);
        Global.setFactory(priorFactory);
    }
    static void nativeField(Object object, String name, Object value) {
        try {
            for (Class<?> type = object.getClass(); type != null; type = type.getSuperclass()) {
                Field field;
                try { field = type.getDeclaredField(name); }
                catch (NoSuchFieldException missingHere) { continue; }
                field.setAccessible(true);
                field.set(object, value);
                return;
            }
            throw new NoSuchFieldException(name);
        } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }
    static Object savedOption(Object value) { return CoopStationAcceptedEntry290Test.nativeOption(value); }

    // Stock station tests share NativeUI. Its verified constructor must not link a Nex type.
    private static final class NexFixture {
        static FleetInteractionDialogPluginImpl create(FleetInteractionDialogPluginImpl.FIDConfig config) {
            return new NexFleetInteractionDialogPluginImpl(config);
        }
    }

    static final class NativeUI implements AutoCloseable {
        final Rig room;
        final End local;
        final CoopBattleBridge bridge;
        final Map<Object, Object> options = new LinkedHashMap<>();
        final Map<Object, Boolean> enabled = new LinkedHashMap<>();
        // Opt in only for tests that require native dismissal readback.
        boolean hostile = true;
        private boolean trackRelease;
        CampaignFleetAPI additionalEnemy;
        BattleAPI attachedPlayer, attachedTarget;
        int leaves, finishes, dismissals;
        boolean faultBeforeLeave, faultAfterLeave, faultAfterDismiss;
        NativeUI trackRelease() {
            if (!trackRelease) {
                trackRelease = true;
                attachedPlayer = attachedTarget = battle;
            }
            return this;
        }
        final AtomicReference<InteractionDialogPlugin> plugin = new AtomicReference<>();
        final List<BattleCreationContext> starts = new ArrayList<>();
        final AtomicReference<SectorEntityToken> target = new AtomicReference<>();
        InteractionDialogAPI activeDialog;
        boolean coveredByMenu,tabFault;
        CoreUITabId visibleTab;
        Object confirming;
        boolean confirmContinue;
        boolean sawAutoresolvePage;
        final InteractionDialogAPI dialog;
        final CampaignFleetAPI own, enemy;
        final BattleAPI battle;
        final FleetInteractionDialogPluginImpl nativeDialog;
        final CoopFleetInteractionDialogWrapper wrapper;
        final OptionPanelAPI panel = api(OptionPanelAPI.class, (method, args) -> switch (method) {
            case "hasOption", "optionHasConfirmDelegate" -> options.containsKey(args[0]);
            case "getSavedOptionList" -> new ArrayList<>(options.values());
            case "getOptionDataBeingConfirmed" -> confirming;
            case "clearOptions" -> { options.clear(); enabled.clear(); yield null; }
            case "addOption" -> {
                if (args[1] == OptionId.AUTORESOLVE_PURSUE) sawAutoresolvePage = true;
                Object saved = savedOption(args[1]);
                if (confirmContinue && args[1] == OptionId.CONTINUE_INTO_BATTLE)
                    CoopStationAcceptedEntry290Test.metadata(saved, "ø00000", "Confirm native entry");
                options.put(args[1], saved); enabled.put(args[1], true); yield null;
            }
            case "setEnabled" -> { enabled.put(args[0], (boolean) args[1]); yield null; }
            case "restoreSavedOptions" -> {
                options.clear(); enabled.clear();
                for (Object record : (List<?>) args[0]) {
                    Object value = CoopStationAcceptedEntry290Test.optionData(record);
                    options.put(value, record); enabled.put(value, true);
                }
                yield null;
            }
            default -> null;
        });
        NativeUI(Rig room, End local) { this(room, local, false); }
        NativeUI(Rig room, End local, boolean retreating) { this(room, local, retreating, null); }
        NativeUI(Rig room, End local, boolean retreating, CoopD11CEStationConsentTest.Station station) {
            this(room, local, retreating, station, false);
        }
        NativeUI(Rig room, End local, boolean retreating, CoopD11CEStationConsentTest.Station station, boolean nex) {
            this.room = room; this.local = local;
            if (local == room.h) local.session.recordSeedLock(123, "seed", "fp");
            var member = api(FleetMemberAPI.class, (method, args) -> switch (method) {
                case "isFlagship" -> true;
                case "getId", "getShipName" -> "native-member";
                default -> null;
            });
            var data = api(FleetDataAPI.class, (method, args) -> switch (method) {
                case "getMembersListCopy", "getCombatReadyMembersListCopy" -> List.of(member);
                case "getNumMembers" -> 1;
                default -> null;
            });
            var memory = coop.testing.ApiProxies.memory(new HashMap<>(Map.of("$coopNpcFleetId", "npc")));
            var faction = api(FactionAPI.class, (method, args) -> switch (method) {
                case "getEntityNamePrefix", "getDisplayName", "getId" -> "enemy";
                default -> null;
            });
            var person = api(PersonAPI.class, (method, args) -> method.equals("getName")
                    ? new FullName("Native", "Commander", FullName.Gender.ANY) : null);
            var stats = api(MutableCharacterStatsAPI.class, (method, args) -> method.equals("getCommandPoints") ? new MutableStat(5) : null);
            var cargo = api(CargoAPI.class, (method, args) -> null);
            var location = api(LocationAPI.class, (method, args) ->
                    method.equals("getId") ? "corvus" : method.equals("getName") ? "Corvus" : null);
            own = api(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getBattle" -> attachedPlayer;
                case "getId" -> "own-" + local.id();
                case "getName" -> "Own fleet";
                case "getFleetData" -> data;
                case "getContainingLocation" -> location;
                case "getCommanderStats" -> stats;
                case "getCargo" -> cargo;
                case "isHostileTo" -> hostile;
                default -> null;
            });
            CampaignFleetAPI baseEnemy = api(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getBattle" -> attachedTarget;
                case "getId" -> "npc";
                case "getName" -> "Enemy fleet";
                case "getFleetData" -> data;
                case "getContainingLocation" -> location;
                case "getFaction" -> faction;
                case "getCommander" -> person;
                case "getMemoryWithoutUpdate" -> memory;
                case "getAI" -> retreating ? api(com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.class,
                        (m, a) -> m.equals("pickEncounterOption")
                                ? com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.EncounterOption.DISENGAGE : null) : null;
                case "isHostileTo" -> hostile;
                default -> null;
            });
            if (station == null) enemy = baseEnemy;
            else {
                var stationMemory = station.body.get().getMemoryWithoutUpdate();
                enemy = (CampaignFleetAPI) java.lang.reflect.Proxy.newProxyInstance(
                        CampaignFleetAPI.class.getClassLoader(), new Class<?>[]{CampaignFleetAPI.class},
                        (self, method, args) -> {
                            if (method.getDeclaringClass() == Object.class) return switch (method.getName()) {
                                case "hashCode" -> System.identityHashCode(self);
                                case "equals" -> self == args[0];
                                default -> "Native station fleet";
                            };
                            if (method.getName().equals("isStationMode")) return true;
                            if (method.getName().equals("getMemoryWithoutUpdate")) return stationMemory;
                            return method.invoke(baseEnemy, args);
                        });
                station.body.set(enemy);
            }
            battle = api(BattleAPI.class, (method, args) -> switch (method) {
                case "isPlayerInvolved" -> !trackRelease || attachedPlayer != null;
                case "isInvolved" -> !trackRelease || (args[0] == own ? attachedPlayer : attachedTarget) != null;
                case "isDone" -> finishes > 0;
                case "leave" -> {
                    if (trackRelease) {
                        if (faultBeforeLeave) throw new IllegalStateException("interrupted leave");
                        assertSame(own, args[0]); assertEquals(false, args[1]);
                        leaves++; attachedPlayer = null;
                        if (faultAfterLeave) throw new IllegalStateException("interrupted after leave");
                    }
                    yield null;
                }
                case "finish" -> {
                    if (trackRelease) {
                        assertEquals(BattleAPI.BattleSide.NO_JOIN, args[0]); assertEquals(false, args[1]);
                        finishes++; attachedTarget = null;
                    }
                    yield null;
                }
                case "isStationInvolved" -> station != null;
                case "getPlayerCombined" -> own;
                case "getNonPlayerCombined" -> enemy;
                case "getPlayerSide", "getPlayerSideSnapshot", "getSideOne", "getSnapshotSideOne" -> List.of(own);
                case "getNonPlayerSide", "getNonPlayerSideSnapshot", "getSideTwo", "getSnapshotSideTwo" -> additionalEnemy==null?List.of(enemy):List.of(enemy,additionalEnemy);
                default -> null;
            });
            dialog = api(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "dismiss" -> {
                    if (trackRelease) {
                        dismissals++; activeDialog = null;
                        if (faultAfterDismiss) throw new IllegalStateException("interrupted after dismissal");
                    }
                    yield null;
                }
                case "getPlugin" -> plugin.get();
                case "setPlugin" -> { plugin.set((InteractionDialogPlugin) args[0]); yield null; }
                case "getInteractionTarget" -> target.get();
                case "getOptionPanel" -> panel;
                case "startBattle" -> { starts.add((BattleCreationContext) args[0]); yield null; }
                default -> null;
            });
            target.set(enemy); activeDialog = dialog;
            bridge = CoopD11BQPursuitTest.fresh(local, room);
            var config = new FleetInteractionDialogPluginImpl.FIDConfig();
            config.alwaysAttackVsAttack = !retreating; config.showEngageText = false;
            show();
            nativeDialog = nex ? NexFixture.create(config)
                    : new FleetInteractionDialogPluginImpl(config);
            nativeField(nativeDialog, "dialog", dialog);
            nativeField(nativeDialog, "options", panel);
            nativeField(nativeDialog, "textPanel", api(TextPanelAPI.class, (method, args) -> null));
            nativeField(nativeDialog, "visual", api(VisualPanelAPI.class, (method, args) -> null));
            nativeField(nativeDialog, "playerFleet", own);
            nativeField(nativeDialog, "otherFleet", enemy);
            FleetEncounterContext context = (FleetEncounterContext) nativeDialog.getContext();
            context.setBattle(battle);
            nativeField(context, "computedDifficulty", true);
            nativeField(context, "difficulty", 0f);
            wrapper = CoopFleetInteractionCampaignPlugin.wrap(bridge, nativeDialog);
            wrapper.attachExisting(dialog); plugin.set(wrapper);
            options.put(OptionId.ENGAGE, savedOption(OptionId.ENGAGE));
            if (nex) {
                // RC8 left-click on a non-hostile patrol installs this native (non-story) warning.
                CoopStationAcceptedEntry290Test.metadata(options.get(OptionId.ENGAGE), "ø00000", "Attacking this fleet will affect relations.");
                CoopStationAcceptedEntry290Test.metadata(options.get(OptionId.ENGAGE), "Õ00000", "Attack");
                CoopStationAcceptedEntry290Test.metadata(options.get(OptionId.ENGAGE), "õ00000", "Cancel");
            }
        }
        void show() {
            var ui = api(CampaignUIAPI.class, (method, args) -> switch(method){
                case "getCurrentInteractionDialog" -> activeDialog;
                case "isShowingMenu" -> coveredByMenu;
                case "getCurrentCoreTab" -> {
                    if(tabFault)throw new IllegalStateException("unreadable tab");
                    yield visibleTab;
                }
                default -> null;
            });
            Global.setSector(api(SectorAPI.class, (method, args) -> switch (method) {
                case "getCampaignUI" -> ui;
                case "getPlayerFleet" -> own;
                case "getPersistentData" -> room.saved;
                default -> null;
            }));
        }
        void acceptSupport(End initiator) throws Exception {
            set(bridge, "initialInitiatorTarget", "npc");
            set(bridge, "pendingEncounterInitiator", initiator.id());
            set(bridge, "acceptedHostEntryDialog", dialog);
            set(bridge, "acceptedHostEntryTarget", "npc");
            set(bridge, "acceptedHostEntryOwner", initiator.id());
            set(bridge, "acceptedHostEntryDeadline", Long.MAX_VALUE);
        }
        void showRetreatOptions(boolean allowPursue) {
            options.clear();
            if (allowPursue) options.put(OptionId.PURSUE, savedOption(OptionId.PURSUE));
            options.put(OptionId.FORCE_ENGAGE, savedOption(OptionId.FORCE_ENGAGE));
        }
        @Override public void close() { bridge.close(); }
    }

    @Test void realNativeEngageRequiresTheSecondNativeOptionToCreateTheScene() {
        try (var room = new Rig(); var host = new NativeUI(room, room.h)) {
            host.show();
            host.nativeDialog.optionSelected("Attack", OptionId.ENGAGE);
            assertTrue(host.starts.isEmpty());
            assertTrue(host.options.containsKey(OptionId.CONTINUE_INTO_BATTLE));
            host.nativeDialog.optionSelected("Continue", OptionId.CONTINUE_INTO_BATTLE);
            assertEquals(1, host.starts.size());
            assertSame(host.own, host.starts.get(0).getPlayerFleet());
            assertSame(host.enemy, host.starts.get(0).getOtherFleet());
        }
    }

    @TestFactory Collection<DynamicTest> everyGuestInitiatorReleasesTheActualHostNativeScene() {
        var cases = new ArrayList<DynamicTest>();
        for (int count : List.of(2, 3, 4)) for (int seat = 1; seat < count; seat++) {
            int players = count, origin = seat;
            cases.add(DynamicTest.dynamicTest(players + " players with guest " + origin + " initiating",
                    () -> acceptedEntry(players, origin, "ready")));
        }
        return cases;
    }

    @Test void nativePursuitPreparationCannotBeOfferedAsPostBattleLootOrStartAnotherScene() throws Exception {
        acceptedEntry(4, 1, "pursuit-page");
    }

    @TestFactory Collection<DynamicTest> nativeEntryRetainsItsConsentAndExactDialogBoundaries() {
        var cases = new ArrayList<DynamicTest>();
        for (String barrier : List.of("pending", "confirmation", "other-target", "other-dialog", "disconnected"))
            cases.add(DynamicTest.dynamicTest(barrier, () -> acceptedEntry(2, 1, barrier)));
        return cases;
    }

    @TestFactory Collection<DynamicTest> auditedNexVersionsReleaseEveryGuestInitiatorAfterNativeHostilityWarning() {
        var cases = new ArrayList<DynamicTest>();
        for (String version : List.of("0.12.2D", "0.12.2d"))
            for (int count : List.of(2, 3, 4)) for (int seat = 1; seat < count; seat++) {
                int players = count, origin = seat;
                cases.add(DynamicTest.dynamicTest(version + " / " + players + " players / guest " + origin,
                        () -> acceptedEntry(players, origin, "ready", version)));
            }
        return cases;
    }

    @Test void unsupportedNexVersionStillRequiresLocalConfirmation() throws Exception {
        acceptedEntry(2, 1, "unsupported-nex", "0.12.3");
    }

    @TestFactory Collection<DynamicTest> freshRetreatingTargetUsesTheNormalInitialConsent() {
        var scenarios = new ArrayList<DynamicTest>();
        for (var version : List.of("0.12.2D", "0.12.2d")) {
            for (int size : List.of(2, 3, 4)) {
                scenarios.add(DynamicTest.dynamicTest("Nex " + version + " fresh retreat " + size + "p",
                        () -> acceptedEntry(size, size - 1, "fresh-pursuit", version)));
            }
        }
        return scenarios;
    }

    @TestFactory Collection<DynamicTest> acceptedNexSupportDoesNotForceAFleeingFleetToFight() {
        var scenarios = new ArrayList<DynamicTest>();
        for (var mode : List.of("pursue", "force-only", "confirmation", "unknown-version")) {
            scenarios.add(DynamicTest.dynamicTest("support retreat entry " + mode, () -> acceptedRetreatSupport(mode)));
        }
        return scenarios;
    }

    private void acceptedRetreatSupport(String mode) throws Exception {
        installNexVersion(mode.equals("unknown-version") ? "0.12.3" : "0.12.2d");
        try (var room = new Rig(); var support = new NativeUI(room, room.b, true, null, true)) {
            support.showRetreatOptions(!mode.equals("force-only"));
            if (mode.equals("confirmation"))
                CoopStationAcceptedEntry290Test.metadata(support.options.get(OptionId.PURSUE), "ø00000", "Keep native confirmation");
            String sessionId = room.h.session.sessionId();
            String battleId = CoopBattleIdentity.createId(sessionId, room.h.id(), 1);
            var transition = new CoopBattleTransition(sessionId, "st1." + battleId, battleId, room.h.id(), Set.of(room.b.id()), 1);
            transition.apply(CoopBattleTransition.Action.OFFER, room.h.id(), "test offer", 1);
            transition.apply(CoopBattleTransition.Action.ACCEPT, room.b.id(), "support joined", 1);
            set(support.bridge, "sharedBattleTransition", transition);
            ((List<?>) get(support.bridge, "sharedTransitionNpcFleetIds")).clear();
            @SuppressWarnings("unchecked") var targets = (List<String>) get(support.bridge, "sharedTransitionNpcFleetIds");
            targets.add("npc");
            set(support.bridge, "consentGrantedTransitionId", transition.transitionId());
            support.show();
            boolean shouldStage = mode.equals("pursue");
            assertEquals(shouldStage, support.bridge.dispatchAcceptedGuestEntry(support.dialog));
            support.wrapper.advance(.01f);
            assertTrue(support.starts.isEmpty());
            transition.apply(CoopBattleTransition.Action.START, room.h.id(), "start released", 2);
            assertFalse(support.bridge.dispatchAcceptedGuestEntry(support.dialog));
            support.wrapper.advance(.01f);
            support.wrapper.advance(.01f);
            assertEquals(shouldStage ? 1 : 0, support.starts.size());
            assertEquals(shouldStage, support.sawAutoresolvePage);
        }
    }

    @TestFactory Collection<DynamicTest> realNexPursuitUsesTheReleasedNativeSecondPage() {
        var scenarios = new ArrayList<DynamicTest>();
        for (var version : List.of("0.12.2D", "0.12.2d", "0.12.3")) {
            for (boolean requiresConfirmation : List.of(false, true)) {
                scenarios.add(DynamicTest.dynamicTest("pursuit " + version + " confirm=" + requiresConfirmation,
                        () -> releasedNexPursuit(version, requiresConfirmation)));
            }
        }
        return scenarios;
    }

    private void releasedNexPursuit(String version, boolean requiresConfirmation) {
        installNexVersion(version);
        try (var room = new Rig(); var host = new NativeUI(room, room.h, true, null, true)) {
            host.options.clear();
            host.options.put(OptionId.PURSUE, savedOption(OptionId.PURSUE));
            host.confirmContinue = requiresConfirmation;
            var release = new AtomicReference<>(CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING);
            var wrapper = new CoopFleetInteractionDialogWrapper(host.nativeDialog,
                    new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                        @Override public boolean onEngage(InteractionDialogAPI dialog, String id, Object option, String plugin) {
                            return option == OptionId.PURSUE;
                        }
                        @Override public boolean shouldDeferNativeEngage(InteractionDialogAPI dialog, String id, Object option,
                                                                        String plugin) { return true; }
                        @Override public CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(
                                InteractionDialogAPI dialog, String id, Object option, String plugin) { return release.get(); }
                    });
            wrapper.attachExisting(host.dialog);
            host.plugin.set(wrapper);
            wrapper.optionSelected("Pursue", OptionId.PURSUE);
            assertTrue(wrapper.hasDeferredEngage());
            wrapper.advance(.01f);
            assertTrue(host.starts.isEmpty(), "native pursuit cannot proceed before release");
            assertTrue(host.options.containsKey(OptionId.PURSUE));

            release.set(CoopFleetInteractionDialogWrapper.DeferredEngageState.READY);
            wrapper.advance(.01f);
            assertTrue(host.sawAutoresolvePage, "actual native PURSUE produced its own pre-combat page");
            assertTrue(host.options.containsKey(OptionId.CONTINUE_INTO_BATTLE));
            if (requiresConfirmation || version.equals("0.12.3")) {
                assertTrue(host.starts.isEmpty(), "only the audited unconfirmed second page may auto-continue");
                assertFalse(wrapper.hasRequestedNativeBattleEntry());
                return;
            }
            assertEquals(1, host.starts.size(), "released pursuit should start the native scene once");
            assertSame(host.own, host.starts.get(0).getPlayerFleet());
            assertSame(host.enemy, host.starts.get(0).getOtherFleet());
            assertTrue(wrapper.hasRequestedNativeBattleEntry());
            wrapper.advance(.01f);
            assertEquals(1, host.starts.size());
        }
    }

    @Test void vanillaGuestCanFinishTheNativeEntryAfterThePreparationBarrier() throws Exception {
        preparedNativeEntry(null);
    }

    @Test void nexDGuestCanFinishTheNativeEntryAfterThePreparationBarrier() throws Exception {
        preparedNativeEntry("0.12.2d");
    }

    private void preparedNativeEntry(String version) throws Exception {
        boolean nex = version != null;
        if (nex) installNexVersion(version);
        try (var room = new Rig(); var guest = new NativeUI(room, room.a, false, null, nex);
             var host = new NativeUI(room, room.h, false, null, nex)) {
            CoopInvitationLifecycle293Test.trim(room, 2);
            host.bridge.setBattleEntryFleetSync(fleet -> null, (set, time) -> false, () -> 100);
            guest.bridge.setBattleEntryFleetSync(fleet -> null,
                    (set, time) -> set.equals(CoopNpcFleetSetSnapshot.create(List.of())), () -> 100);
            guest.show();
            guest.wrapper.optionSelected("Attack", OptionId.ENGAGE);
            assertTrue(guest.wrapper.hasDeferredEngage());
            host.acceptSupport(room.a);
            host.show();
            host.bridge.refreshEncounterContinuation(host.dialog);
            var model = (CoopBattleTransition) get(host.bridge, "sharedBattleTransition");
            assertNotNull(model);
            guest.show();
            guest.bridge.handle(lastOfType(room.h, CoopMessages.Type.BATTLE_TRANSITION));
            host.show();
            host.bridge.handle(lastOfType(room.a, CoopMessages.Type.BATTLE_TRANSITION));
            assertEquals(CoopBattleTransition.Phase.ACCEPTED, model.phase());
            assertTrue(host.starts.isEmpty());
            assertTrue(room.h.net.wire.stream().noneMatch(w -> w.m().type() == CoopMessages.Type.ENCOUNTER_CONTINUATION));

            guest.show();
            guest.bridge.handle(lastOfType(room.h, CoopMessages.Type.BATTLE_ENTRY));
            CoopInvitationLifecycle293Test.call(guest.bridge, "driveBattleEntryReady",
                    new Class<?>[]{SectorAPI.class, long.class}, Global.getSector(), room.now.get());
            host.show();
            host.bridge.handle(lastOfType(room.a, CoopMessages.Type.BATTLE_ENTRY));
            assertEquals(CoopBattleTransition.Phase.ACCEPTED, model.phase(), "the initiator still owns Continue");
            var control = CoopStationAcceptedEntry290Test.continuationOffer(room, room.a);
            guest.show();
            guest.bridge.handle(control);
            guest.wrapper.advance(.01f);
            guest.wrapper.optionSelected("Continue encounter",
                    "coop.initialEngage:" + CoopMessages.payload(control).requiredString("token"));
            host.show();
            host.bridge.handle(lastOfType(room.a, CoopMessages.Type.ENCOUNTER_CONTINUATION));
            assertEquals(CoopBattleTransition.Phase.STARTING, model.phase());
            host.wrapper.advance(.01f);
            host.wrapper.advance(.01f);
            assertEquals(1, host.starts.size());

            guest.show();
            guest.bridge.handle(lastOfType(room.h, CoopMessages.Type.BATTLE_TRANSITION));
            guest.wrapper.advance(.01f);
            assertFalse(guest.wrapper.hasDeferredEngage());
            if (guest.options.containsKey(OptionId.CONTINUE_INTO_BATTLE))
                guest.wrapper.optionSelected("Continue", OptionId.CONTINUE_INTO_BATTLE);
            assertEquals(1, guest.starts.size());
        }
    }

    private static CoopMessages.Message lastOfType(End end, CoopMessages.Type type) {
        return end.net.wire.stream().map(Wire::m).filter(m -> m.type() == type).reduce((a, b) -> b).orElseThrow();
    }

    private void installNexVersion(String nexVersion) {
        var manager = api(ModManagerAPI.class, (method, args) -> switch (method) {
            case "isModEnabled" -> "nexerelin".equals(args[0]);
            case "getModSpec" -> "nexerelin".equals(args[0]) ? api(ModSpecAPI.class,
                    (member, values) -> member.equals("getVersion") ? nexVersion : null) : null;
            default -> null;
        });
        Global.setSettings(api(SettingsAPI.class, (method, args) -> switch (method) {
            case "getColor" -> Color.WHITE;
            case "getString" -> "Native encounter option";
            case "getCurrentState" -> GameState.CAMPAIGN;
            case "getModManager" -> manager;
            default -> null;
        }));
    }

    private void acceptedEntry(int players, int origin, String barrier) throws Exception {
        acceptedEntry(players, origin, barrier, null);
    }

    private void acceptedEntry(int players, int origin, String barrier, String nexVersion) throws Exception {
        boolean nex = nexVersion != null;
        if (nex) installNexVersion(nexVersion);
        try (var room = new Rig()) {
            var all = List.of(room.h, room.a, room.b, room.c);
            for (End absent : all.subList(players, all.size())) room.h.session.removePeer(absent.id());
            End initiator = all.get(origin);
            boolean freshPursuit = barrier.equals("fresh-pursuit");
            boolean guarded = !Set.of("ready", "pursuit-page", "fresh-pursuit").contains(barrier);
            try (var host = new NativeUI(room, room.h, freshPursuit || barrier.equals("pursuit-page"), null, nex);
                 var guest = new NativeUI(room, initiator, freshPursuit, null, nex)) {
                if (nex) {
                    assertEquals(NexFleetInteractionDialogPluginImpl.class, host.nativeDialog.getClass());
                    assertEquals(FleetInteractionDialogPluginImpl.class,
                            host.nativeDialog.getClass().getMethod("optionSelected", String.class, Object.class).getDeclaringClass());
                    assertEquals("exerelin.campaign.battle.NexFleetEncounterContext", host.wrapper.getContext().getClass().getName());
                    assertFalse(coop.compat.CoopNativeOptionConfirmation.canRelay(host.panel, OptionId.ENGAGE),
                            "the same native warning is not generally relayable");
                    if (barrier.equals("unsupported-nex")) assertFalse(host.wrapper.canStageAcceptedEngage(OptionId.ENGAGE));
                }
                if (freshPursuit) {
                    host.showRetreatOptions(true);
                    guest.showRetreatOptions(true);
                }
                guest.show(); guest.wrapper.optionSelected("Attack", freshPursuit ? OptionId.PURSUE : OptionId.ENGAGE);
                assertEquals("npc", get(guest.bridge, "requestedGuestFleetId"));
                host.acceptSupport(initiator); host.show(); host.bridge.refreshEncounterContinuation(host.dialog);
                var transition = (CoopBattleTransition) get(host.bridge, "sharedBattleTransition");
                if (barrier.equals("unsupported-nex")) {
                    assertNull(transition);
                    assertTrue(host.starts.isEmpty());
                    assertFalse(host.wrapper.hasRequestedNativeBattleEntry());
                    return;
                }
                assertNotNull(transition, "Host Join must stage the eligible native entry option");
                assertEquals(players - 1, transition.participantPlayerIds().size());
                assertTrue(host.starts.isEmpty(), "explicit peer consent and initiator release are required");
                for (End participant : all.subList(1, players)) host.bridge.handle(CoopMessages.battleTransition(
                        room.h.session.sessionId(), 100, 1, transition.transitionId(), transition.battleId(),
                        CoopMessages.BattleTransitionAction.ACCEPT, "explicit join", "enemy", "Corvus", "npc")
                        .withSenderId(participant.id()));
                assertEquals(CoopBattleTransition.Phase.ACCEPTED, transition.phase());
                host.wrapper.advance(.01f);
                assertTrue(host.starts.isEmpty(), "native scene cannot start before the initiator releases START");
                var offer = CoopStationAcceptedEntry290Test.continuationOffer(room, initiator);
                guest.show(); guest.bridge.handle(offer); guest.wrapper.advance(.01f);
                String token = CoopMessages.payload(offer).requiredString("token");
                guest.wrapper.optionSelected("Continue encounter", "coop.initialEngage:" + token);
                var select = initiator.net.wire.stream().map(Wire::m)
                        .filter(message -> message.type() == CoopMessages.Type.ENCOUNTER_CONTINUATION
                                && CoopMessages.payload(message).requiredString("action").equals("SELECT"))
                        .reduce((a, b) -> b).orElseThrow();
                if (guarded) host.confirming = OptionId.CONTINUE_INTO_BATTLE;
                if (barrier.equals("confirmation")) host.confirmContinue = true;
                long initialOffers = room.h.net.wire.stream().map(Wire::m)
                        .filter(message -> message.type() == CoopMessages.Type.ENCOUNTER_CONTINUATION
                                && CoopMessages.payload(message).requiredString("action").equals("OFFER")).count();
                host.show(); host.bridge.handle(select);
                assertEquals(CoopBattleTransition.Phase.STARTING, transition.phase());
                host.wrapper.advance(.01f); host.wrapper.advance(.01f);
                if (guarded) {
                    assertTrue(host.starts.isEmpty(), "active native confirmation must stop automatic scene creation");
                    if (barrier.equals("pending")) {
                        host.bridge.handle(CoopMessages.battleTransition(room.h.session.sessionId(), 101, 1,
                                transition.transitionId(), transition.battleId(), CoopMessages.BattleTransitionAction.SCENE_READY,
                                "initiating guest reached its scene first", "enemy", "Corvus", "npc")
                                .withSenderId(initiator.id()));
                        assertEquals(CoopBattleTransition.Phase.SCENE_READY, transition.phase());
                        assertEquals(false, get(host.bridge, "localBattleActive"));
                    }
                    host.confirming = null;
                    if (barrier.equals("other-target"))
                        host.target.set(api(CampaignFleetAPI.class, (method, args) -> method.equals("getId") ? "unrelated" : null));
                    if (barrier.equals("other-dialog")) host.activeDialog = api(InteractionDialogAPI.class, (method, args) -> null);
                    if (barrier.equals("disconnected")) room.h.net.online = false;
                    host.show(); host.bridge.refreshEncounterContinuation(host.dialog); host.wrapper.advance(.01f);
                    if (!barrier.equals("pending")) assertTrue(host.starts.isEmpty(), "native confirmation/foreign context cannot consume the accepted entry");
                    if (barrier.equals("other-target")) {
                        assertEquals(room.h.id(), transition.authorityPlayerId());
                        return;
                    }
                    if (barrier.equals("confirmation")) {
                        host.confirmContinue = false;
                        host.bridge.runNativeEncounterCall(host.dialog, false, () ->
                                CoopStationAcceptedEntry290Test.metadata(host.options.get(OptionId.CONTINUE_INTO_BATTLE), "ø00000", null));
                    }
                    host.target.set(host.enemy); host.activeDialog = host.dialog;
                    if (barrier.equals("disconnected")) room.h.net.online = true;
                    host.show(); host.bridge.refreshEncounterContinuation(host.dialog); host.wrapper.advance(.01f);
                }
                assertEquals(1, host.starts.size(), "accepted host must reach native startBattle, beyond the pre-combat Continue page");
                assertSame(host.own, host.starts.get(0).getPlayerFleet());
                assertSame(host.enemy, host.starts.get(0).getOtherFleet());
                host.bridge.handle(select); host.wrapper.advance(.01f);
                assertEquals(1, host.starts.size(), "repeated choice/frame cannot create another battle");
                host.bridge.refreshEncounterContinuation(host.dialog);
                assertEquals(initialOffers, room.h.net.wire.stream().map(Wire::m)
                        .filter(message -> message.type() == CoopMessages.Type.ENCOUNTER_CONTINUATION
                                && CoopMessages.payload(message).requiredString("action").equals("OFFER")).count(),
                        "native preparation cannot become a second pursuit/reward decision before the first scene");
                if (freshPursuit || barrier.equals("pursuit-page")) assertTrue(host.sawAutoresolvePage);
                assertEquals(initiator.id(), get(host.bridge, "sharedEncounterInitiator"));
                assertEquals(room.h.id(), transition.authorityPlayerId());
            }
        }
    }
}
