package coop.combat;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.CrewCompositionAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.MutableValue;
import coop.combat.CoopDelegatedBattleCoordinatorTest.End;
import coop.combat.CoopRemoteHostMenu288Test.Page;
import coop.compat.CoopFleetInteractionCampaignPlugin;
import coop.net.CoopMessages;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.set;
import static org.junit.jupiter.api.Assertions.*;

/** Real paired continuation controllers and native terminal callback with headless campaign UI. */
class CoopDefeatPromptLifecycle121Test {
    private static final OptionId FINISH = OptionId.CONTINUE_LEAVE;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"LOSS","DISENGAGED"})
    void committedDefeatStillBelongsToTheLiveInitiator(String outcome) throws Exception {
        try(var host=new HostTerminal(3,"",false,outcome)){
            host.scene.page.plugin.get().optionSelected("old host input",OptionId.LEAVE);
            assertEquals(0,host.effects);
            host.scene.page.waiting();
        }
    }
    @org.junit.jupiter.api.Test void endingSessionMustNotStrandTheCoveredNativeReturn() throws Exception {
        try(var host=new HostTerminal(2,"")){
            var h=host.scene.room.h;
            var bridge=host.scene.bridge;
            var at=host.scene.page;
            bridge.observeDelegatedDrop(h.session.sessionId(),host.initiator.id(),
                    h.session.peerRegistry().find(host.initiator.id()).orElseThrow().peerSessionId(),100);
            // The production drop edge runs before the peer registry is removed.
            bridge.beforeHostGraceExpires("other",host.initiator.id(),100);
            at.waiting();
            bridge.beforeHostGraceExpires(h.session.sessionId(),host.initiator.id(),100);
            h.session.onChannelDisconnected();
            host.scene.continuation().clear();
            assertFalse(at.panel.hasOption("coop.awaitInitiator"));
            assertTrue(at.panel.hasOption(OptionId.LEAVE));
            assertTrue(((coop.compat.CoopFleetInteractionDialogWrapper)at.plugin.get()).settlementOnly());
            assertEquals(0,host.effects);
        }
    }

    @TestFactory Collection<DynamicTest> stockDefeatPromptSurvivesNativeRespawn() {
        return displacedPrompts("");
    }

    @TestFactory Collection<DynamicTest> nexDefeatPromptSurvivesNativeRespawn() {
        var cases = new ArrayList<DynamicTest>();
        for (String version : List.of("0.12.2D", "0.12.2d")) cases.addAll(displacedPrompts(version));
        return cases;
    }

    @TestFactory Collection<DynamicTest> stockDefeatReputationPageNeedsItsOwnToken() {
        return reputationPages(List.of(""));
    }

    @TestFactory Collection<DynamicTest> nexDefeatReputationPageNeedsItsOwnToken() {
        return reputationPages(List.of("0.12.2D", "0.12.2d"));
    }

    private Collection<DynamicTest> reputationPages(List<String> versions) {
        var cases = new ArrayList<DynamicTest>();
        for (String version : versions) {
            String label = version.isEmpty() ? "stock" : "Nex " + version;
            for (int count : List.of(2, 3, 4)) {
                cases.add(DynamicTest.dynamicTest(label + " " + count + "p loss with a reputation page",
                        () -> followsNativeReputationPage(count, version)));
            }
        }
        return cases;
    }

    private void followsNativeReputationPage(int count, String version) throws Exception {
        try (var host = new HostTerminal(count, version, true)) {
            var guest = new GuestWorld(host.initiator);
            guest.receive(host.offer);
            guest.tick();
            guest.onlyPrompt().plugin.get().optionSelected("离开", FINISH);
            var first = guest.onlySelection();
            host.accept(first);
            assertEquals(1, host.reputation, "real native LEAVE creates the reputation page");
            assertEquals(0, host.effects, "the intermediate page cannot run final native cleanup");
            assertSame(host.scene.page.dialog, host.scene.current.get());
            host.scene.page.waiting();
            host.nativeAdvance();

            assertEquals(2, host.scene.offers(), "native CONTINUE_LEAVE is a new page with the same wire label");
            var next = host.scene.offer();
            assertEquals(List.of(FINISH.name()), CoopCombatEngineReplica.unpack(CoopMessages.payload(next).requiredString("choices")));
            assertNotEquals(host.token(), CoopMessages.payload(next).requiredString("token"));
            host.accept(first);
            assertEquals(1, host.reputation);
            assertEquals(0, host.effects, "old LEAVE token cannot dismiss new native CONTINUE_LEAVE");

            guest.receive(host.cancel());
            guest.receive(next);
            guest.tick();
            assertEquals(2, guest.prompts.size());
            guest.prompts.get(1).plugin.get().optionSelected("继续", FINISH);
            assertEquals(2, guest.selections().size());
            var finish = guest.selections().get(1);
            host.accept(finish);
            host.accept(first);
            host.accept(finish);
            assertEquals(1, host.reputation, "the second native callback never reapplies reputation");
            assertEquals(1, host.effects);
            assertEquals(1, host.scene.page.dismissed);
            assertNull(host.scene.current.get());
        }
    }

    private Collection<DynamicTest> displacedPrompts(String version) {
        var cases = new ArrayList<DynamicTest>();
        for (int count : List.of(2, 3, 4)) {
            String label = version.isEmpty() ? "stock" : "Nex " + version;
            cases.add(DynamicTest.dynamicTest(label + " " + count + "p restore after respawn",
                    () -> recoverAfterReplacement(count, version)));
            cases.add(DynamicTest.dynamicTest(label + " " + count + "p obsolete callback owns no UI",
                    () -> rejectObsoleteCallback(count, version)));
        }
        return cases;
    }

    private void recoverAfterReplacement(int count, String version) throws Exception {
        try (var host = new HostTerminal(count, version)) {
            var guest = new GuestWorld(host.initiator);
            guest.receive(host.offer);
            guest.tick();
            var first = guest.onlyPrompt();
            assertEquals(Map.of(FINISH, true), first.choices);

            var respawn = guest.openNativeRespawn();
            guest.receive(host.offer); // Same unacknowledged token can arrive while native UI is active.
            guest.tick();
            assertSame(respawn.dialog, guest.current.get());
            assertEquals(1, guest.prompts.size());
            assertEquals(0, host.effects);

            respawn.dialog.dismiss();
            guest.receive(host.offer);
            guest.tick();
            assertEquals(2, guest.prompts.size(), "pending offer must become visible after the native respawn page closes");
            var next = guest.prompts.get(1);
            assertSame(next.dialog, guest.current.get());
            assertEquals(Map.of(FINISH, true), next.choices);
            guest.tick();
            assertEquals(2, guest.prompts.size(), "a visible prompt is presented only once");

            first.plugin.get().optionSelected("旧窗口", FINISH);
            assertEquals(0, guest.selections().size());
            assertSame(next.dialog, guest.current.get(), "the dismissed page cannot dismiss its replacement");
            next.plugin.get().optionSelected("离开", FINISH);
            var selection = guest.onlySelection();
            assertEquals(host.token(), CoopMessages.payload(selection).requiredString("token"));
            assertNull(guest.current.get());
            host.accept(selection);
            host.accept(selection);
            assertEquals(1, host.effects, "original native after-battle effects execute exactly once");
            assertEquals(1, host.reputation);
            assertEquals(1, host.scene.page.dismissed);
            assertNull(host.scene.current.get());
            guest.receive(host.cancel());
            guest.receive(host.offer);
            guest.tick();
            assertNull(guest.current.get(), "host ACK followed by stale OFFER cannot revive the completed choice");
            assertEquals(2, guest.prompts.size());
        }
    }

    private void rejectObsoleteCallback(int count, String version) throws Exception {
        try (var host = new HostTerminal(count, version)) {
            var guest = new GuestWorld(host.initiator);
            guest.receive(host.offer);
            guest.tick();
            var prompt = guest.onlyPrompt();
            var respawn = guest.openNativeRespawn();
            prompt.plugin.get().optionSelected("已失效的窗口", FINISH);
            assertEquals(0, guest.selections().size(), "a displaced prompt no longer controls the encounter");
            assertSame(respawn.dialog, guest.current.get(), "old callback cannot dismiss native respawn");
            assertEquals(Map.of("native-respawn-continue", true), respawn.choices);
            assertEquals(0, host.effects);
            host.scene.page.waiting();
        }
    }

    private static final class GuestWorld {
        final End end;
        final CoopEncounterContinuation continuation;
        final AtomicReference<InteractionDialogAPI> current = new AtomicReference<>();
        final List<Page> prompts = new ArrayList<>();
        final CampaignUIAPI campaign = api(CampaignUIAPI.class, (method, args) -> switch (method) {
            case "getCurrentInteractionDialog" -> current.get();
            case "isShowingDialog" -> current.get() != null;
            case "showInteractionDialog" -> {
                assertNull(current.get(), "a continuation may not interrupt native respawn");
                var page = new Page(current);
                prompts.add(page);
                page.plugin.set((InteractionDialogPlugin) args[0]);
                current.set(page.dialog);
                page.plugin.get().init(page.dialog);
                yield true;
            }
            default -> null;
        });
        final SectorAPI sector = api(SectorAPI.class, (method, args) -> method.equals("getCampaignUI") ? campaign : null);

        GuestWorld(End end) {
            this.end = end;
            continuation = new CoopEncounterContinuation(end.net, end.session);
        }

        Page openNativeRespawn() {
            var page = new Page(current);
            page.plugin.set(new CoopD11BFContinuationTest.Menu(null));
            page.show("native-respawn-continue");
            current.set(page.dialog);
            return page;
        }

        void receive(CoopMessages.Message message) { Global.setSector(sector); continuation.handle(message); }
        void tick() { Global.setSector(sector); continuation.tick(sector); }

        Page onlyPrompt() {
            assertEquals(1, prompts.size());
            return prompts.get(0);
        }

        List<CoopMessages.Message> selections() {
            return end.net.wire.stream().map(CoopDelegatedBattleCoordinatorTest.Wire::m)
                    .filter(m -> continuationAction(m, "SELECT")).toList();
        }

        CoopMessages.Message onlySelection() {
            var sent = selections();
            assertEquals(1, sent.size());
            return sent.get(0);
        }
    }

    /** The native displayed page is injected; the stock/Nex dialog actually executes LEAVE. */
    private static final class HostTerminal implements AutoCloseable {
        final CoopRemoteHostMenu288Test.Scene scene;
        final End initiator;
        final CoopMessages.Message offer;
        final SectorAPI sector;
        int effects;
        int reputation;

        HostTerminal(int count, String version) throws Exception {
            this(count, version, false);
        }

        HostTerminal(int count, String version, boolean reputationPage) throws Exception {
            this(count,version,reputationPage,"UNKNOWN");
        }
        HostTerminal(int count, String version, boolean reputationPage,String outcome) throws Exception {
            scene = new CoopRemoteHostMenu288Test.Scene(count, true);
            try {
                for (End candidate : List.of(scene.room.a, scene.room.b, scene.room.c)) {
                    if (!scene.players.contains(candidate)) scene.room.h.session.removePeer(candidate.id());
                }
                initiator = scene.players.get(count - 1); // each available guest seat starts one of the rooms
                scene.remember(initiator.id());
                installSettings(version);
                var player = fleet("Host", true);
                var enemy = fleet("Enemy", true);
                sector = api(SectorAPI.class, (method, args) -> switch (method) {
                    case "getPlayerFleet" -> player;
                    case "getCampaignUI" -> scene.ui;
                    case "getPersistentData" -> scene.room.saved;
                    default -> null;
                });
                Global.setSector(sector);
                var context = new FleetEncounterContext() {
                    @Override public boolean adjustPlayerReputation(InteractionDialogAPI dialog, String text, boolean allies, boolean enemies) { reputation++; return reputationPage; }
                    @Override public boolean isBattleOver() { return true; }
                    @Override public boolean hasWinnerAndLoser() { return true; }
                    @Override public EngagementOutcome getLastEngagementOutcome() { return EngagementOutcome.BATTLE_ENEMY_WIN; }
                    @Override public void setTextPanelForXPGain(TextPanelAPI text) {}
                    @Override public void applyAfterBattleEffectsIfThereWasABattle() { effects++; }
                };
                context.setBattle(scene.battle);
                var config = new FleetInteractionDialogPluginImpl.FIDConfig();
                config.printXPToDialog = false;
                config.dismissOnLeave = true;
                var nativeMenu = nativeMenu(version, config);
                set(nativeMenu, "context", context);
                set(nativeMenu, "dialog", scene.page.dialog);
                set(nativeMenu, "options", scene.page.panel);
                set(nativeMenu, "textPanel", scene.page.text);
                set(nativeMenu, "playerFleet", player);
                set(nativeMenu, "otherFleet", enemy);
                set(nativeMenu, "creditsLooted", "0");
                set(nativeMenu, "cleanedUp", true);
                var wrapper = CoopFleetInteractionCampaignPlugin.wrap(scene.bridge, nativeMenu);
                scene.page.plugin.set(wrapper);
                scene.page.lookupConfirmation = true;
                scene.page.show(OptionId.LEAVE);
                wrapper.attachExisting(scene.page.dialog);
                scene.bridge.refreshEncounterContinuation(scene.page.dialog);
                assertEquals(0, scene.offers(), "a pre-battle Leave is not the terminal handoff");

                scene.returned(outcome);
                set(scene.bridge,"localBattleActive",false);
                set(scene.bridge, "sharedEncounterInitiator", initiator.id());
                scene.bridge.refreshEncounterContinuation(scene.page.dialog);
                scene.page.waiting();
                offer = scene.offer();
                assertEquals(List.of(FINISH.name()), CoopCombatEngineReplica.unpack(CoopMessages.payload(offer).requiredString("choices")));
                assertTrue(scene.room.h.net.wire.stream().filter(wire -> continuationAction(wire.m(), "OFFER"))
                        .allMatch(wire -> initiator.id().equals(wire.to())));
                assertEquals(0, effects);
            } catch (Throwable failure) {
                scene.close();
                throw failure;
            }
        }

        @Override public void close() { scene.close(); }
        void accept(CoopMessages.Message message) { Global.setSector(sector); scene.bridge.handle(message); }
        void nativeAdvance() { Global.setSector(sector); scene.bridge.refreshEncounterContinuation(scene.page.dialog); }
        String token() { return CoopMessages.payload(offer).requiredString("token"); }
        CoopMessages.Message cancel() {
            return scene.room.h.net.wire.stream().map(CoopDelegatedBattleCoordinatorTest.Wire::m)
                    .filter(m -> continuationAction(m, "CANCEL")).findFirst().orElseThrow();
        }
    }

    static FleetInteractionDialogPluginImpl nativeMenu(String version, FleetInteractionDialogPluginImpl.FIDConfig config)
            throws ReflectiveOperationException {
        if (version.isEmpty()) return new FleetInteractionDialogPluginImpl(config);
        var type = Class.forName("exerelin.campaign.battle.NexFleetInteractionDialogPluginImpl")
                .asSubclass(FleetInteractionDialogPluginImpl.class);
        assertEquals(FleetInteractionDialogPluginImpl.class, type.getMethod("optionSelected", String.class, Object.class).getDeclaringClass());
        return type.getConstructor(FleetInteractionDialogPluginImpl.FIDConfig.class).newInstance(config);
    }

    static void installSettings(String version) {
        var spec = api(ModSpecAPI.class, (method, args) -> method.equals("getVersion") ? version : null);
        var mods = api(ModManagerAPI.class, (method, args) -> switch (method) {
            case "isModEnabled" -> !version.isEmpty() && "nexerelin".equals(args[0]);
            case "getModSpec" -> "nexerelin".equals(args[0]) ? spec : null;
            default -> null;
        });
        Global.setSettings(api(SettingsAPI.class, (method, args) -> switch (method) {
            case "getString" -> "native leave";
            case "getColor" -> Color.WHITE;
            case "getModManager" -> mods;
            default -> null;
        }));
        var cargo = cargo();
        Global.setFactory(api(FactoryAPI.class, (method, args) -> switch (method) {
            case "createCargo" -> cargo;
            case "createCrewComposition" -> api(CrewCompositionAPI.class, (name, values) -> null);
            default -> null;
        }));
    }

    private static CargoAPI cargo() {
        var credits = new MutableValue(0);
        return api(CargoAPI.class, (method, args) -> switch (method) {
            case "getCredits" -> credits;
            case "getStacksCopy" -> List.of();
            default -> null;
        });
    }

    static CampaignFleetAPI fleet(String label, boolean hasSurvivor) {
        List<FleetMemberAPI> survivors = hasSurvivor ? List.of(api(FleetMemberAPI.class,
                (method, args) -> method.equals("getId") ? label + "-survivor" : null)) : List.of();
        var data = api(FleetDataAPI.class, (method, args) -> switch (method) {
            case "getMembersListCopy","getCombatReadyMembersListCopy" -> survivors;
            case "getNumMembers" -> survivors.size();
            default -> null;
        });
        var faction = api(FactionAPI.class, (method, args) -> Set.of("getEntityNamePrefix", "getDisplayName").contains(method) ? "Test faction" : null);
        var name = new FullName("Test", "Captain", FullName.Gender.ANY);
        var commander = api(PersonAPI.class, (method, args) -> method.equals("getName") ? name : null);
        var cargo = cargo();
        return api(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getFleetData" -> data;
            case "getCargo" -> cargo;
            case "getFaction" -> faction;
            case "getCommander" -> commander;
            case "getName" -> label;
            default -> null;
        });
    }

    private static boolean continuationAction(CoopMessages.Message message, String action) {
        return message.type() == CoopMessages.Type.ENCOUNTER_CONTINUATION
                && action.equals(CoopMessages.payload(message).requiredString("action"));
    }
}
