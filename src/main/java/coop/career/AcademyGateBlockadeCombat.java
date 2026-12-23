package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.EncounterOption;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopMirrorTags;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/** Applies a guest's challenge and recognizes the room's completed battle against that exact patrol. */
final class AcademyGateBlockadeCombat {
    static final String CARD = AcademyGateSurvey.CARD + "challenge.";
    private static final String CHALLENGED = "$coopAcademyGateChallenge";
    private static final String PROJECTED = "$coopAcademyProjectedChallenge";
    private static final String REASON = "coopAcademyGateChallenge";
    private static final String HEG_CHALLENGE = "gaATG_hegFleetMove2";
    private static final String PIRATE_CHALLENGE = "gaATG_pirateScanThreaten1";
    private static final String TT_CHALLENGE = "gaATG_ttScanFleet3attack";
    private static final String TT_WITHDRAW = "gaATG_ttScanFleet3";

    private record Encounter(AcademyGateParleys.Patrol kind, CampaignFleetAPI fleet,
                             CareerBoard.Choice choice) { }

    private final SectorAPI sector;
    private final CareerTransfers transfers;

    AcademyGateBlockadeCombat(SectorAPI sector, CareerTransfers transfers) {
        this.sector = sector;
        this.transfers = transfers;
    }

    static boolean handles(String action) {
        return HEG_CHALLENGE.equals(action) || PIRATE_CHALLENGE.equals(action)
                || TT_CHALLENGE.equals(action) || TT_WITHDRAW.equals(action);
    }

    CareerBoard.Card append(CareerBoard.Card card, GAAtTheGates mission, SectorEntityToken gate, CampaignFleetAPI actor) {
        if (card == null || card.choices().isEmpty() || card.choices().stream().anyMatch(choice -> "RECHECK".equals(choice.id()))) return card;
        var encounter = encounter(mission, gate, actor);
        if (encounter == null) return card;
        var choices = new ArrayList<>(card.choices());
        choices.add(encounter.choice());
        return CareerBoard.Card.of(card.id(), card.group(), card.title(), card.detail(), card.owner(), card.target(), card.state(),
                card.revision(), choices);
    }

    String choose(String actor, GAAtTheGates mission, SectorEntityToken gate, CampaignFleetAPI pilot, String action) {
        var encounter = encounter(mission, gate, pilot);
        if (encounter == null || !action.equals(encounter.choice().id())) return "原舰队、位置或回应已变化";
        var fleet = encounter.fleet();
        var memory = fleet.getMemoryWithoutUpdate();
        var kind = encounter.kind();
        String operation = UUID.randomUUID().toString();
        switch (action) {
            case TT_WITHDRAW -> {
                if (!clear(mission, kind, fleet)) return "等待原调查舰队确认撤离";
                memory.set(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS, true);
                Misc.giveStandardReturnToSourceAssignments(fleet, true);
                PersonalStoryStanding.queue(transfers, operation, actor, null, kind.faction, -.02f, RepLevel.INHOSPITABLE, 1);
            }
            case HEG_CHALLENGE -> memory.set(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS, true);
            case PIRATE_CHALLENGE, TT_CHALLENGE -> {
                if (PIRATE_CHALLENGE.equals(action)) {
                    if (!clear(mission, kind, fleet)) return "等待原海盗舰队确认回应";
                    memory.set(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS, true, 1f);
                }
                Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "generic", true, -1f);
                Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE, "generic", true, -1f);
                if (fleet.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().forceTargetReEval();
            }
            default -> throw new IllegalArgumentException("unknown blockade choice");
        }
        memory.set(CHALLENGED, actor);
        if (kind != AcademyGateParleys.Patrol.PIRATE)
            PersonalStoryStanding.queue(transfers, operation, actor, fleet.getCommander(), kind.faction,
                    kind == AcademyGateParleys.Patrol.HEG ? -.20f : -.10f, RepLevel.INHOSPITABLE, 0);
        return TT_WITHDRAW.equals(action) ? "原调查舰队已让开，可以扫描星门" : "原舰队已收到挑战，接战可从当前舰队界面继续";
    }

    private Encounter encounter(GAAtTheGates mission, SectorEntityToken gate, CampaignFleetAPI pilot) {
        for (var kind : AcademyGateParleys.Patrol.values()) {
            if (!gate.getMemoryWithoutUpdate().getBoolean(kind.gateFlag)) continue;
            var fleet = kind.fleetAt(mission, gate);
            if (!AcademyGateSurvey.safeFleet(fleet) || !fleet.getMemoryWithoutUpdate().getBoolean(kind.fleetFlag)
                    || fleet.getMemoryWithoutUpdate().contains(CHALLENGED) || !NativeCareerMissions.near(pilot, fleet)) continue;
            var choice = switch (kind) {
                case HEG -> new CareerBoard.Choice(HEG_CHALLENGE, "要求霸主撤离，准备接战");
                case PIRATE -> new CareerBoard.Choice(PIRATE_CHALLENGE, "挑战原海盗舰队");
                case TT -> triTachyonChoice(fleet, pilot);
            };
            if (choice != null) return new Encounter(kind, fleet, choice);
        }
        return null;
    }

    private static CareerBoard.Choice triTachyonChoice(CampaignFleetAPI fleet, CampaignFleetAPI pilot) {
        var ai = fleet.getAI();
        if (ai == null) return null;
        var reaction = ai.pickEncounterOption(null, pilot, true);
        if (reaction == null) return null;
        return reaction == EncounterOption.ENGAGE
                ? new CareerBoard.Choice(TT_CHALLENGE, "挑战原速子科技调查舰队")
                : new CareerBoard.Choice(TT_WITHDRAW, "命令原速子科技调查队让出星门");
    }

    void advance(GAAtTheGates mission) {
        if (mission == null) return;
        var data = sector.getPersistentData();
        for (var kind : AcademyGateParleys.Patrol.values()) {
            if (kind.gate == null || !(kind.gate.get(mission) instanceof SectorEntityToken gate)
                    || !AcademyGateSurvey.goodGate(sector, gate) || !gate.getMemoryWithoutUpdate().getBoolean(kind.gateFlag)) continue;
            var fleet = kind.fleetAt(mission, gate);
            if (fleet == null || !fleet.getMemoryWithoutUpdate().getBoolean(kind.fleetFlag)) continue;
            if (!CoopEncounterRounds.settledDefeats(data, fleet.getId()).isEmpty()) clear(mission, kind, fleet);
        }
    }

    static boolean challenged(CampaignFleetAPI fleet) { return fleet.getMemoryWithoutUpdate().contains(CHALLENGED); }

    CareerBoard.Card ready(String actor, CampaignFleetAPI pilot, GAAtTheGates mission, SectorEntityToken gate) {
        for (var kind : AcademyGateParleys.Patrol.values()) {
            var fleet = kind.fleetAt(mission, gate);
            if (!AcademyGateSurvey.safeFleet(fleet) || !actor.equals(fleet.getMemoryWithoutUpdate().getString(CHALLENGED))
                    || !NativeCareerMissions.near(pilot, fleet) || (kind != AcademyGateParleys.Patrol.PIRATE
                    && !gate.getMemoryWithoutUpdate().getBoolean(kind.gateFlag))) continue;
            String name = fleet.getName() == null ? "原舰队" : fleet.getName();
            return CareerBoard.Card.of(CARD + gate.getId(), 1, "星门舰队接战", name, actor, fleet.getId(),
                    "可从原舰队接战", fleet.getId(), List.of());
        }
        return null;
    }

    /** Mirror the room's challenge authorization for this player and this native fleet. */
    static void project(SectorAPI sector, String actor, List<CareerBoard.Card> cards) {
        var pilot = sector.getPlayerFleet();
        if (pilot == null || pilot.getContainingLocation() == null || pilot.getContainingLocation().getFleets() == null) return;
        var targets = cards.stream().filter(card -> card.id().startsWith(CARD) && java.util.Objects.equals(actor, card.owner()))
                .map(CareerBoard.Card::target).collect(Collectors.toSet());
        for (var fleet : pilot.getContainingLocation().getFleets()) {
            if (fleet == null || fleet == pilot || !fleet.isAlive() || fleet.getBattle() != null) continue;
            var memory = fleet.getMemoryWithoutUpdate();
            if (memory == null || !memory.contains(CoopMirrorTags.NPC_MIRROR_TAG)) continue;
            boolean approved = targets.contains(memory.getString(CoopMirrorTags.NPC_MIRROR_TAG));
            if (approved == memory.getBoolean(PROJECTED)) continue;
            Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, REASON, approved, -1f);
            if (approved) memory.set(PROJECTED, true);
            else memory.unset(PROJECTED);
        }
    }

    private static boolean clear(GAAtTheGates mission, AcademyGateParleys.Patrol kind, CampaignFleetAPI fleet) {
        if (!NativeIndependentStory.call(mission, kind.clear)) return false;
        fleet.getMemoryWithoutUpdate().unset(kind.fleetFlag);
        return true;
    }
}
