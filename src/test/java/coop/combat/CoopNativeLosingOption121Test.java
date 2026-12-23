package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.*;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.CrewCompositionAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.CoopFleetInteractionCampaignPlugin;
import coop.net.CoopMessages;
import coop.time.CoopSharedPauseCoordinator;
import java.awt.Color;
import java.lang.reflect.InvocationTargetException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Calls concrete RC8 losingPath, optionSelected and cleanUpBattle through headless API boundaries. */
class CoopNativeLosingOption121Test {
    private static final String NEX_DIALOG = "exerelin.campaign.battle.NexFleetInteractionDialogPluginImpl";

    private enum Route {
        DIRECT, REPUTATION_PAGE, STATION_RETURN, HOST_SURVIVED, WIN, UNKNOWN, CONFIRMATION,
        REPLACED, ACTIVE, MULTIPLE_OPTIONS
    }

    @TestFactory Collection<DynamicTest> nativeLossExitInStockTwoThroughFourPlayerRooms() {
        return rounds(List.of("stock"));
    }

    @TestFactory Collection<DynamicTest> nativeLossExitInAuditedNexRooms() {
        try {
            Class.forName(NEX_DIALOG, false, getClass().getClassLoader());
        } catch (ClassNotFoundException vanillaProfile) {
            return List.of();
        }
        return rounds(List.of("0.12.2D", "0.12.2d"));
    }

    private static Collection<DynamicTest> rounds(List<String> versions) {
        var tests = new ArrayList<DynamicTest>();
        for (String version : versions) for (int count : List.of(2, 3, 4)) {
            for (int seat = 1; seat < count; seat++) {
                int origin = seat;
                for (Route route : List.of(Route.DIRECT, Route.REPUTATION_PAGE, Route.STATION_RETURN)) {
                    tests.add(DynamicTest.dynamicTest(version + " " + count + "p initiating seat " + origin + " " + route,
                            () -> runLoss(version, count, origin, route)));
                }
            }
        }
        return tests;
    }

    @TestFactory Collection<DynamicTest> nativeDefeatDoesNotOverrideOtherActiveMenus() {
        return List.of(Route.HOST_SURVIVED, Route.WIN, Route.UNKNOWN, Route.CONFIRMATION, Route.REPLACED,
                        Route.ACTIVE, Route.MULTIPLE_OPTIONS).stream()
                .map(route -> DynamicTest.dynamicTest(route.name(), () -> runLoss("stock", 2, 1, route))).toList();
    }

    private static void runLoss(String version, int count, int origin, Route route) throws Exception {
        SectorAPI previousSector = Global.getSector();
        SettingsAPI previousSettings = Global.getSettings();
        FactoryAPI previousFactory = Global.getFactory();
        boolean stock = version.equals("stock");
        try (var room = new Rig()) {
            installSettings(version);
            Global.setFactory(api(FactoryAPI.class, (name, args) -> switch (name) {
                case "createCrewComposition" -> api(CrewCompositionAPI.class, (method, values) -> null);
                default -> null;
            }));
            var players = List.of(room.h, room.a, room.b, room.c);
            for (var absent : players.subList(count, players.size())) {
                room.h.session.removePeer(absent.id());
                room.h.net.connected.remove(absent.id());
            }
            room.h.session.recordSeedLock(123, "seed", "fp");
            var active = new AtomicReference<InteractionDialogAPI>();
            var page = new CoopRemoteHostMenu288Test.Page(active);
            var ui = api(CampaignUIAPI.class, (name, args) -> switch (name) {
                case "getCurrentInteractionDialog" -> active.get();
                case "isShowingDialog" -> active.get() != null;
                default -> null;
            });
            var fleetData = api(FleetDataAPI.class, (name, args) -> switch (name) {
                case "getMembersListCopy", "getCombatReadyMembersListCopy" -> List.of();
                case "getSnapshot" -> new ArrayList<>();
                case "getNumMembers" -> route == Route.HOST_SURVIVED ? 1 : 0;
                default -> null;
            });
            var faction = api(FactionAPI.class, (name, args) -> Set.of("getEntityNamePrefix", "getDisplayName").contains(name)
                    ? "Test faction" : null);
            var commander = api(PersonAPI.class, (name, args) -> name.equals("getName")
                    ? new FullName("Test", "Captain", FullName.Gender.ANY) : null);
            var cargo = api(CargoAPI.class, (name, args) -> switch (name) {
                case "getCredits" -> new MutableValue(0);
                case "getStacksCopy" -> List.of();
                default -> null;
            });
            var host = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "host";
                case "getFleetData" -> fleetData;
                case "getCargo" -> cargo;
                case "getFaction" -> faction;
                case "getCommander" -> commander;
                case "getName" -> "Host fleet";
                case "isPlayerFleet" -> true;
                case "isValidPlayerFleet" -> route == Route.HOST_SURVIVED;
                default -> null;
            });
            var enemy = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "npc";
                case "getFleetData" -> fleetData;
                case "getCargo" -> cargo;
                case "getFaction" -> faction;
                case "getCommander" -> commander;
                case "getName" -> "Enemy fleet";
                default -> null;
            });
            var finishes = new AtomicInteger();
            var left = new AtomicInteger();
            var notifications = new AtomicInteger();
            var playerSide = List.of(host);
            var enemySide = List.of(enemy);
            var nativeBattle = api(BattleAPI.class, (name, args) -> switch (name) {
                case "getPlayerSide", "getPlayerSideSnapshot", "getSnapshotSideOne", "getSideOne" -> playerSide;
                case "getNonPlayerSide", "getNonPlayerSideSnapshot", "getSnapshotSideTwo", "getSideTwo" -> enemySide;
                case "getPlayerCombined" -> host;
                case "getNonPlayerCombined" -> enemy;
                case "isPlayerInvolved", "isInvolved" -> true;
                case "leave" -> { assertSame(host, args[0]); left.incrementAndGet(); yield null; }
                case "finish" -> { finishes.incrementAndGet(); yield null; }
                default -> null;
            });
            Global.setSector(api(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> host;
                case "getCampaignUI" -> ui;
                case "getPersistentData" -> room.saved;
                default -> null;
            }));
            var config = new FleetInteractionDialogPluginImpl.FIDConfig();
            config.printXPToDialog = false;
            config.dismissOnLeave = route != Route.STATION_RETURN;
            config.lootCredits = false;
            var market = new RuleBasedInteractionDialogPluginImpl();
            config.delegate = new FleetInteractionDialogPluginImpl.BaseFIDDelegate() {
                @Override public void notifyLeave(InteractionDialogAPI dialog) {
                    notifications.incrementAndGet();
                    if (route == Route.STATION_RETURN) {
                        dialog.setPlugin(market);
                        page.show("marketOpenCoreUI");
                    }
                }
            };
            var nativeMenu = stock ? new FleetInteractionDialogPluginImpl(config) : constructNex(config);
            var context = new LosingContext(host, enemy, nativeBattle, route != Route.DIRECT);
            set(nativeMenu, "context", context);
            set(nativeMenu, "dialog", page.dialog);
            set(nativeMenu, "options", page.panel);
            set(nativeMenu, "textPanel", page.text);
            set(nativeMenu, "playerFleet", host);
            set(nativeMenu, "otherFleet", enemy);
            set(nativeMenu, "recoveredCrew", true);
            // Officer insurance is resolved by Nex before the terminal page. No officers in this fixture.
            if (!stock) set(nativeMenu, "recoveredOfficers", true);
            page.target.set(enemy);
            active.set(page.dialog);
            invokeLosingPath(nativeMenu);
            assertEquals(Set.of(OptionId.LEAVE), page.choices.keySet(), "real native defeat produces a sole LEAVE");
            assertEquals(1, context.lootGeneration);
            if (route == Route.CONFIRMATION) page.lookupConfirmation = true;
            if (route == Route.MULTIPLE_OPTIONS) page.show(OptionId.LEAVE, OptionId.CONTINUE_LOOT);

            try (var bridge = new CoopBattleBridge(room.h.net, room.h.session, room.now::get, new CoopSharedPauseCoordinator())) {
                var wrapper = CoopFleetInteractionCampaignPlugin.wrap(bridge, nativeMenu);
                wrapper.attachExisting(page.dialog);
                page.plugin.set(wrapper);
                String id = CoopBattleIdentity.createId(room.h.session.sessionId(), room.h.id(), 12);
                var guests = new LinkedHashSet<>(players.subList(1, count).stream().map(End::id).toList());
                var transition = CoopCombatPause280Test.activate(bridge, room.h.session, room.h.id(), guests, id);
                String outcome = switch (route) { case WIN -> "WIN"; case UNKNOWN -> "UNKNOWN"; default -> "LOSS"; };
                if (route != Route.ACTIVE)
                    transition.apply(CoopBattleTransition.Action.RETURN_BEGIN, room.h.id(), outcome, room.now.get());
                set(bridge, "localBattleId", id);
                set(bridge, "localBattleActive", false);
                set(bridge, "sharedEncounterInitiator", players.get(origin).id());
                @SuppressWarnings("unchecked") var scopes = (Deque<BattleAPI>) get(bridge, "sharedCampaignBattles");
                scopes.add(nativeBattle);
                assertFalse(bridge.onSharedGuestSettlement(page.dialog, api(EngagementResultAPI.class, (name, args) -> null)));
                bridge.refreshEncounterContinuation(page.dialog);
                assertSame(page.dialog, active.get(), "return commit is still required");
                if (route == Route.ACTIVE) {
                    assertEquals(CoopBattleTransition.Phase.ACTIVE, transition.phase());
                    assertEquals(0, finishes.get());
                    return;
                }
                for (String guest : guests)
                    transition.apply(CoopBattleTransition.Action.RETURN_READY, guest, "campaign", room.now.get());
                transition.apply(CoopBattleTransition.Action.RETURN_COMMIT, room.h.id(), "committed", room.now.get());
                if (route == Route.REPLACED) {
                    var replacement = new CoopRemoteHostMenu288Test.Page(active);
                    replacement.show("unrelated-option");
                    active.set(replacement.dialog);
                    bridge.refreshEncounterContinuation(page.dialog);
                    assertSame(replacement.dialog, active.get());
                    assertEquals(Set.of("unrelated-option"), replacement.choices.keySet());
                    assertEquals(0, finishes.get());
                    return;
                }
                bridge.refreshEncounterContinuation(page.dialog);

                if (route == Route.HOST_SURVIVED || route == Route.WIN || route == Route.UNKNOWN
                        || route == Route.CONFIRMATION || route == Route.MULTIPLE_OPTIONS) {
                    bridge.refreshEncounterContinuation(page.dialog);
                    assertSame(page.dialog, active.get());
                    assertEquals(0, context.reputationAdjustments);
                    assertEquals(0, finishes.get());
                    return;
                }
                String firstToken = Boolean.getBoolean("coop.loss121.relaySelection")
                        ? selectLeave(room, bridge, players.get(origin), "") : "";
                if (route == Route.REPUTATION_PAGE || route == Route.STATION_RETURN) {
                    assertEquals(1, context.reputationAdjustments, "first native Leave applied reputation once");
                    assertSame(page.dialog, active.get(), "the reputation page requires a separate native UI pass");
                    assertEquals(0, finishes.get(), "only the next native page performs battle cleanup");
                    bridge.refreshEncounterContinuation(page.dialog);
                    if (!firstToken.isEmpty()) selectLeave(room, bridge, players.get(origin), firstToken);
                }
                if (route == Route.STATION_RETURN) {
                    assertSame(page.dialog, active.get());
                    assertSame(market, page.plugin.get());
                    assertEquals(Set.of("marketOpenCoreUI"), page.choices.keySet());
                } else {
                    assertNull(active.get(), "host terminal defeat must close while the guest can enter its native respawn");
                }
                assertEquals(1, left.get());
                assertEquals(1, finishes.get());
                assertEquals(1, notifications.get());
                assertEquals(1, context.afterBattleEffects);
                bridge.refreshEncounterContinuation(page.dialog);
                assertEquals(1, finishes.get());
                assertEquals(1, notifications.get());
            }
        } finally {
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }

    private static String selectLeave(Rig room, CoopBattleBridge bridge, End origin, String previousToken) {
        var options = room.h.net.wire.stream().filter(w -> w.m().type() == CoopMessages.Type.ENCOUNTER_CONTINUATION
                && w.to().equals(origin.id()))
                .map(w -> CoopMessages.payload(w.m()))
                .filter(p -> p.requiredString("action").equals("OFFER") && !p.requiredString("token").equals(previousToken))
                .toList();
        assertEquals(1, options.size(), "new native terminal page needs a new token even with the same wire label");
        var offer = options.get(0);
        assertEquals(List.of("CONTINUE_LEAVE"), CoopCombatEngineReplica.unpack(offer.requiredString("choices")));
        String token = offer.requiredString("token");
        var selection = CoopD11BFContinuationTest.choice(room, origin.id(), token, "CONTINUE_LEAVE");
        bridge.handle(selection);
        bridge.handle(selection);
        return token;
    }

    private static void installSettings(String version) {
        var modManager = api(ModManagerAPI.class, (name, args) -> switch (name) {
            case "isModEnabled" -> !version.equals("stock") && args[0].equals("nexerelin");
            case "getModSpec" -> api(ModSpecAPI.class, (method, values) -> method.equals("getVersion") ? version : null);
            default -> null;
        });
        Global.setSettings(api(SettingsAPI.class, (name, args) -> switch (name) {
            case "getString" -> "Native loss text";
            case "getColor" -> Color.WHITE;
            case "getModManager" -> modManager;
            default -> null;
        }));
    }

    @Test void cancelledParentExitBelongsToOriginalNativeVictoryOnly() throws Exception {
        SectorAPI before=Global.getSector();
        SettingsAPI old=Global.getSettings();
        FactoryAPI oldFactory=Global.getFactory();
        try {
            for (String version:List.of("stock","0.12.2d")) {
                boolean vanilla=version.equals("stock");
                if (!vanilla) {
                    try { Class.forName(NEX_DIALOG,false,getClass().getClassLoader()); }
                    catch (ClassNotFoundException noMod) { continue; }
                }
                installSettings(version);
                Global.setFactory(api(FactoryAPI.class, (name,args)->"createCrewComposition".equals(name)
                        ? api(CrewCompositionAPI.class,(m,a)->null) : null));
                var page=new CoopD11BFContinuationTest.UI();
                var campaign=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?page.dialog:null);
                var fleetData=api(FleetDataAPI.class,(m,a)->"getMembersListCopy".equals(m)?List.of():null);
                var fleet=api(CampaignFleetAPI.class,(m,a)->"getFleetData".equals(m)?fleetData:null);
                Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?campaign:m.equals("getPlayerFleet")?fleet:null));
                var cfg=new FleetInteractionDialogPluginImpl.FIDConfig();
                var nativeMenu=vanilla ? new FleetInteractionDialogPluginImpl(cfg) : constructNex(cfg);
                boolean[] won={false};
                var context=new FleetEncounterContext() {
                    @Override public boolean didPlayerWinMostRecentBattleOfEncounter(){ return won[0]; }
                };
                set(nativeMenu,"context",context);
                page.wrapper=new coop.compat.CoopFleetInteractionDialogWrapper(nativeMenu,null);
                page.wrapper.attachExisting(page.dialog);
                page.options.clear();
                page.options.addAll(List.of(OptionId.CONTINUE_INTO_BATTLE,OptionId.PURSUE,OptionId.FORCE_ENGAGE));
                assertFalse(page.wrapper.resumeParentSettlement(()->true,()->fail("lost parent")));
                won[0]=true;
                boolean[] live={false};
                assertFalse(page.wrapper.resumeParentSettlement(()->live[0],()->fail("wrong order")));
                live[0]=true;
                assertFalse(page.wrapper.resumeParentSettlement(()->true,()->fail("no native settlement")));
                assertFalse(page.options.contains(OptionId.LET_THEM_GO));
                page.options.add(OptionId.RECOVERY_CONTINUE);
                assertTrue(page.wrapper.resumeParentSettlement(()->live[0],()->fail("premature close")));
                assertEquals(Set.of(OptionId.RECOVERY_CONTINUE),page.options);
                assertFalse(page.wrapper.resumeParentSettlement(()->true,()->fail("duplicate")));
                live[0]=false;
                page.wrapper.optionSelected("stale",OptionId.RECOVERY_CONTINUE);
                page.wrapper.optionSelected("old",OptionId.CONTINUE_INTO_BATTLE);
                assertFalse(page.wrapper.hasRequestedNativeBattleEntry());
                assertEquals(Set.of(OptionId.RECOVERY_CONTINUE),page.options);
                System.out.println("PARENT_RETURN held-before-click profile="+version+" option=RECOVERY_CONTINUE");
            }
        } finally { Global.setSector(before);Global.setSettings(old);Global.setFactory(oldFactory); }
    }

    private static FleetInteractionDialogPluginImpl constructNex(FleetInteractionDialogPluginImpl.FIDConfig config)
            throws ReflectiveOperationException {
        var type = Class.forName(NEX_DIALOG);
        return (FleetInteractionDialogPluginImpl) type.getConstructor(FleetInteractionDialogPluginImpl.FIDConfig.class)
                .newInstance(config);
    }

    private static void invokeLosingPath(FleetInteractionDialogPluginImpl menu) throws Exception {
        var method = menu.getClass().getDeclaredMethod("losingPath");
        method.setAccessible(true);
        try {
            method.invoke(menu);
        } catch (InvocationTargetException error) {
            throw new AssertionError("native losingPath failed", error.getCause());
        }
    }

    private static final class LosingContext extends FleetEncounterContext {
        final CampaignFleetAPI player;
        final DataForEncounterSide friendly;
        final DataForEncounterSide hostile;
        final boolean showReputationPage;
        int lootGeneration;
        int afterBattleEffects;
        int reputationAdjustments;
        LosingContext(CampaignFleetAPI player, CampaignFleetAPI enemy, BattleAPI battle, boolean showReputationPage) {
            this.player = player;
            this.showReputationPage = showReputationPage;
            friendly = new DataForEncounterSide(player);
            hostile = new DataForEncounterSide(enemy);
            setBattle(battle);
        }
        @Override public DataForEncounterSide getDataFor(CampaignFleetAPI fleet) { return fleet == player ? friendly : hostile; }
        @Override public boolean hasWinnerAndLoser() { return true; }
        @Override public boolean isBattleOver() { return true; }
        @Override public boolean isEngagedInHostilities() { return true; }
        @Override public boolean didPlayerWinMostRecentBattleOfEncounter() { return false; }
        @Override public EngagementOutcome getLastEngagementOutcome() { return EngagementOutcome.BATTLE_ENEMY_WIN_TOTAL; }
        @Override public void generateLoot(List<FleetMemberAPI> recovered, boolean credits) { lootGeneration++; }
        @Override public void autoLoot() {}
        @Override public boolean adjustPlayerReputation(InteractionDialogAPI dialog, String text, boolean allies, boolean enemies) {
            reputationAdjustments++;
            return showReputationPage;
        }
        @Override public void applyAfterBattleEffectsIfThereWasABattle() { afterBattleEffects++; }
    }
}
