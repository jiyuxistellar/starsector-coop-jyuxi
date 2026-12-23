package coop.career;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import coop.compat.CoopNativeOptionConfirmation;
import coop.compat.CoopNexCommandLedger;

import java.util.List;
import java.util.Map;

/** The audited RC8 Baird conclusion. Shared mission effects and personal grants are separate. */
public final class NativeJanusConclusion implements CareerEntitlements.NativeChoice {
    private static final String REFERENCE = "$gaATG_ref";
    private static final String COMPLETE = "$gaATG_completed";
    private static final String TRIGGERS_DONE = "$gaATG_missionCompleted";
    private static final String NATIVE_OPTION = "gaATG_conclusion";
    private static final String NODE = "at-the-gates.baird-conclusion";
    private static final String STATION = AcademyMainStory.STATION;
    private static final String SOURCE = "银河学院 · 星门之际";
    private static final String PROOF = "0.98a-rc8.ZAL_TO_GALATIA.gaATG_conclusion";
    static final String JANUS_AWARD = "at-the-gates.janus";
    static final String CONCLUDE = "CONCLUDE";
    private static final CareerBoard.Choice CHOICE = new CareerBoard.Choice(CONCLUDE, "找拜尔德结束星门会谈");
    private final SectorAPI sector;
    private final Map<String, String> appliedChoices;

    NativeJanusConclusion(SectorAPI sector) {
        this.sector = sector;
        appliedChoices = CareerBoard.table(sector.getPersistentData(), "janusConclusionProofs");
    }

    static void offer(CareerEntitlements entitlements, String mission, String player,
                      GAAtTheGates intel, InteractionDialogAPI dialog) {
        if (entitlements.hasChoice(mission, NODE) || intel.getCurrentStage() != GAAtTheGates.Stage.ZAL_TO_GALATIA
                || dialog.getOptionPanel() == null || !dialog.getOptionPanel().hasOption(NATIVE_OPTION)
                || !CoopNativeOptionConfirmation.canRelay(dialog.getOptionPanel(), NATIVE_OPTION)) return;
        var target = dialog.getInteractionTarget();
        if (target == null || !STATION.equals(target.getId())) return;
        offerAtAcademy(entitlements, mission, player, intel);
    }

    static void offerAtAcademy(CareerEntitlements entitlements, String mission, String player, GAAtTheGates intel) {
        if (entitlements.hasChoice(mission, NODE) || intel.getCurrentStage() != GAAtTheGates.Stage.ZAL_TO_GALATIA
                || intel.isEnding() || intel.isEnded()) return;
        entitlements.reserveChoice(mission, NODE, SOURCE, "拜尔德的未决剧情", STATION,
                player, PROOF, List.of(CHOICE));
    }

    static boolean isConclusion(CareerBoard.Card card, String choice) {
        return CONCLUDE.equals(choice) && card.id().startsWith(CareerEntitlements.CARD_PREFIX) && STATION.equals(card.target());
    }

    static boolean awaitingOutcome(CareerEntitlements entitlements, String mission) {
        return entitlements.awaitingChoiceResult(mission, NODE);
    }

    /** Used by the additive native option guard. An ordinary host or solo conclusion stays vanilla. */
    public static boolean blocksNativeSelection(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.getBoolean(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
        var intel = memory.get(REFERENCE);
        if (!(intel instanceof GAAtTheGates)) return false;
        String mission = NativeCareerMissions.savedIdentity(sector, intel);
        return mission != null && CareerEntitlements.protectsChoice(sector.getPersistentData(), mission, NODE);
    }

    @Override
    public CareerEntitlements.NativeState verify(CareerEntitlements.Decision decision) {
        if (!NODE.equals(decision.node()) || !PROOF.equals(decision.proof()) || !STATION.equals(decision.target()))
            return CareerEntitlements.NativeState.INVALID;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null) return CareerEntitlements.NativeState.UNKNOWN;
        boolean authorized = CONCLUDE.equals(decision.selected())
                && actionProof(decision).equals(appliedChoices.get(decision.id()));
        boolean finished = memory.getBoolean(TRIGGERS_DONE);
        boolean legacyCompletion = memory.getBoolean(COMPLETE);
        Object intel = memory.get(REFERENCE);
        if (intel == null) {
            // RC8 clears the live reference and stage flag during successful mission cleanup.
            var saved = savedMission(decision.mission());
            if (nativeSuccess(saved)) return completedState(authorized, finished);
            if (!finished) return CareerEntitlements.NativeState.UNKNOWN;
            return authorized && !legacyCompletion ? CareerEntitlements.NativeState.UNKNOWN : completedState(authorized, true);
        }
        if (!(intel instanceof GAAtTheGates mission)
                || !decision.mission().equals(NativeCareerMissions.savedIdentity(sector, intel)))
            return CareerEntitlements.NativeState.INVALID;
        if (mission.getCurrentStage() == GAAtTheGates.Stage.COMPLETED) {
            if (nativeSuccess(mission)) return completedState(authorized, finished);
            return legacyCompletion && finished ? completedState(authorized, true) : CareerEntitlements.NativeState.INVALID;
        }
        if (mission.getCurrentStage() != GAAtTheGates.Stage.ZAL_TO_GALATIA || mission.isEnding() || mission.isEnded())
            return CareerEntitlements.NativeState.INVALID;
        if (finished) return CareerEntitlements.NativeState.INVALID;
        if (!legacyCompletion) return CareerEntitlements.NativeState.AVAILABLE;
        return authorized ? CareerEntitlements.NativeState.INCOMPLETE : CareerEntitlements.NativeState.INVALID;
    }

    private GAAtTheGates savedMission(String id) {
        Object saved = sector.getPersistentData().get(NativeCareerMissions.REFERENCES);
        return saved instanceof Map<?, ?> identities && identities.get(id) instanceof GAAtTheGates mission ? mission : null;
    }

    private static boolean nativeSuccess(GAAtTheGates mission) {
        return mission != null && mission.getCurrentStage() == GAAtTheGates.Stage.COMPLETED
                && mission.getResult() != null && mission.getResult().success;
    }

    private static CareerEntitlements.NativeState completedState(boolean authorized, boolean finished) {
        if (!authorized) return CareerEntitlements.NativeState.INVALID;
        return finished ? CareerEntitlements.NativeState.CONFIRMED : CareerEntitlements.NativeState.INCOMPLETE;
    }

    @Override
    public void apply(CareerEntitlements.Decision decision) {
        if (!CONCLUDE.equals(decision.selected())) throw new IllegalArgumentException("unexpected Janus choice");
        var memory = sector.getMemoryWithoutUpdate();
        String proof = actionProof(decision);
        String previous = appliedChoices.putIfAbsent(decision.id(), proof);
        if (previous != null && !previous.equals(proof)) throw new IllegalStateException("Janus action changed");
        var mission = memory.get(REFERENCE) instanceof GAAtTheGates live ? live : savedMission(decision.mission());
        if (nativeSuccess(mission)) {
            mission.runStageTriggersReturnFleets(GAAtTheGates.Stage.COMPLETED);
            return;
        }
        // RC8 gaATGconclusion: the original grant commands target the local fleet/stats.
        // Those commands are handled by the recipient's personal claim instead.
        memory.set(GateEntityPlugin.GATES_ACTIVE, true);
        memory.set("$bairdWillTalk", false);
        hidePerson("coureuse", true);
        hidePerson("adonya_coureuse", false);
        memory.set(GateEntityPlugin.PLAYER_CAN_USE_GATES, false);
        memory.set(COMPLETE, true);
        mission.checkStageChangesAndTriggers(null, null);
    }

    private static String actionProof(CareerEntitlements.Decision decision) {
        return CareerBoard.hash(CoopNexCommandLedger.json(List.of(decision.mission(), decision.player(),
                decision.node(), decision.target(), decision.proof(), decision.selected())));
    }

    private void hidePerson(String id, boolean hide) {
        var people = sector.getImportantPeople();
        var person = people == null ? null : people.getPerson(id);
        var market = person == null ? null : person.getMarket();
        var directory = market == null ? null : market.getCommDirectory();
        var entry = directory == null ? null : directory.getEntryForPerson(id);
        if (entry != null) entry.setHidden(hide);
    }

    @Override
    public List<CareerEntitlements.Award> awards(CareerEntitlements.Decision decision) {
        return List.of(
                new CareerEntitlements.Award(JANUS_AWARD, "领取雅努斯装置", "SPECIAL", Items.JANUS, "", 1),
                new CareerEntitlements.Award("at-the-gates.story-point", "领取星门剧情故事点", "STORY", "", "", 1));
    }
}
