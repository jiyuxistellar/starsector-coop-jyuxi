package coop.career;

import java.util.Set;
import java.util.List;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.EncounterOption;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.TriggerFleetAssignmentAI;
import com.fs.starfarer.api.util.Misc;
import coop.seed.CoopSeedSync;
import org.lwjgl.util.vector.Vector2f;

/** Vanilla ruins commission with the automatic transmit condition scoped to the actual data holder. */
public final class CoopAcademyRuinsMission extends GADataFromRuins {
    static final String REFERENCE = "$gaData_ref";
    private static final String RELAY_TAG = "comm_relay";
    private static final String PIRATE_FLEET = "$gaData_pirate";
    private static final java.lang.invoke.VarHandle TRIGGER_PATROL=LegacyRuinsRelay.field(OrderFleetPatrolPointsAction.class,"patrolPoints",List.class);
    private static final java.lang.invoke.VarHandle ASSIGNMENT_MISSION=LegacyRuinsRelay.field(TriggerFleetAssignmentAI.class,"mission",HubMission.class);
    private static final java.lang.invoke.VarHandle ASSIGNMENT_PATROL=LegacyRuinsRelay.field(TriggerFleetAssignmentAI.class,"patrolPoints",List.class);

    @Override
    public void connectWithInRangeOfCommRelay(Object from, Object to) {
        if (from == Stage.GET_IN_COMMS_RANGE && to == Stage.COMPLETED) {
            connectWithCustomCondition(from, to, new LocalRelayCondition(this));
        } else {
            super.connectWithInRangeOfCommRelay(from, to);
        }
    }

    /** An explicit object keeps the native stage condition valid after serialization. */
    private static final class LocalRelayCondition implements ConditionChecker {
        private final CoopAcademyRuinsMission mission;
        private LocalRelayCondition(CoopAcademyRuinsMission mission) {
            this.mission = mission;
        }

        @Override public boolean conditionsMet() {
            SectorAPI sector = Global.getSector();
            return sector != null && !CoopAcademyResearchAuthority.blocksLocalOperation(sector, mission)
                    && sector.getIntelManager().isPlayerInRangeOfCommRelay();
        }
    }

    static CampaignFleetAPI originalPirate(GADataFromRuins mission) {
        var stage = mission.getData(Stage.GO_TO_RUINS);
        if (stage == null || stage.important == null) return null;
        var original = stage.important.stream().filter(row ->
                row.entity instanceof CampaignFleetAPI fleet && fleet.getFaction() != null
                        && Factions.PIRATES.equals(fleet.getFaction().getId()) && row.flag == null
                        && row.memory != null && row.memory == fleet.getMemoryWithoutUpdate()
                        && row.memory.getBoolean(PIRATE_FLEET)).toList();
        if (original.size() != 1) return null;
        var memory = original.get(0).memory;
        return mission.getChanges().stream().anyMatch(change -> change instanceof VariableSet set && set.memory == memory
                && PIRATE_FLEET.equals(set.key) && set.removeOnMissionOver)
                ? (CampaignFleetAPI) original.get(0).entity : null;
    }

    /** The native trigger still creates and patrols with the original pirates. */
    void bindPirateRange(String guest) {
        bindPirateRange(this, guest);
    }

    static void bindPirateRange(GADataFromRuins mission, String guest) {
        var trigger = pirateTrigger(mission);
        if (trigger == null) return;
        var condition = trigger.getCondition();
        if (condition instanceof GuestPirateRange bound) {
            if (mission.getCurrentStage() == null)
                trigger.setCondition(guest == null ? bound.stock : new GuestPirateRange(mission, guest, bound.stock));
            return;
        }
        if (guest != null) trigger.setCondition(new GuestPirateRange(mission, guest, (InHyperRangeOfEntityChecker) condition));
    }

    static MissionTrigger pirateTrigger(GADataFromRuins mission) {
        var planet = LegacyRuinsRelay.originalPlanet(mission);
        if (LegacyRuinsRelay.piratePayment(mission) <= 0 || planet == null
                || mission.getCurrentStage() != null && mission.getCurrentStage() != Stage.GO_TO_RUINS) return null;
        var triggers = mission.getTriggers().stream().filter(trigger -> {
            if (!trigger.getStages().equals(Set.of(Stage.GO_TO_RUINS)) || !stockPirateActions(trigger)) return false;
            var condition = trigger.getCondition();
            if (condition instanceof GuestPirateRange bound) {
                if (bound.mission != mission) return false;
                condition = bound.stock;
            }
            return condition instanceof InHyperRangeOfEntityChecker range && range.getClass() == InHyperRangeOfEntityChecker.class
                    && range.entity == planet && range.rangeLY == 1f && !range.requirePlayerInHyperspace;
        }).toList();
        return triggers.size() == 1 ? triggers.get(0) : null;
    }

    static boolean rebindOriginalPatrol(GADataFromRuins mission,SectorEntityToken previous,SectorEntityToken replacement) {
        var trigger=pirateTrigger(mission);
        var pirate=originalPirate(mission);
        if (trigger!=null) {
            if (pirate!=null || TRIGGER_PATROL==null) return false;
            int index=CoopKallichorePatrol.uniqueAction(trigger,OrderFleetPatrolPointsAction.class);
            var order=trigger.getActions().get(index);
            if (!singleTarget(TRIGGER_PATROL.get(order),previous)) return false;
            var condition=trigger.getCondition();
            if (condition instanceof GuestPirateRange bound) condition=bound.stock;
            if (!(condition instanceof InHyperRangeOfEntityChecker range) || range.entity!=previous) return false;
            TRIGGER_PATROL.set(order,new java.util.ArrayList<>(List.of(replacement)));
            range.entity=replacement;
            return true;
        }
        if (pirate==null) return false;
        if (!pirate.isAlive() || pirate.isDespawning()) return true;
        var bridge=coop.combat.CoopBattleBridge.active();
        if (pirate.getBattle()!=null || bridge!=null && bridge.holdsEncounterTarget(pirate) || pirate.getScripts()==null
                || ASSIGNMENT_MISSION==null || ASSIGNMENT_PATROL==null) return false;
        var assignments=pirate.getScripts().stream().filter(script->script.getClass()==TriggerFleetAssignmentAI.class
                && ASSIGNMENT_MISSION.get(script)==mission && singleTarget(ASSIGNMENT_PATROL.get(script),previous)).toList();
        if (assignments.size()!=1) return false;
        ASSIGNMENT_PATROL.set(assignments.get(0),new java.util.ArrayList<>(List.of(replacement)));
        var current=pirate.getCurrentAssignment();
        if (current!=null && current.getAssignment()==FleetAssignment.PATROL_SYSTEM && current.getTarget()==previous
                && current.getOnCompletion()==null) current.expire();
        return true;
    }

    private static boolean singleTarget(Object raw,SectorEntityToken expected) {
        return raw instanceof List<?> targets && targets.size()==1 && targets.get(0)==expected;
    }

    private static boolean stockPirateActions(MissionTrigger trigger) {
        int index = CoopKallichorePatrol.uniqueAction(trigger, CreateFleetAction.class);
        if (index < 0) return false;
        var create = (CreateFleetAction) trigger.getActions().get(index);
        return create.params != null && Factions.PIRATES.equals(create.params.factionId) && create.params.fleetType != null
                && Set.of(FleetTypes.PATROL_SMALL, FleetTypes.PATROL_MEDIUM, FleetTypes.PATROL_LARGE).contains(create.params.fleetType)
                && CoopKallichorePatrol.uniqueAction(trigger, PickLocationAtInSystemJumpPointAction.class) >= 0
                && CoopKallichorePatrol.uniqueAction(trigger, SpawnFleetAtPickedLocationAction.class) >= 0
                && CoopKallichorePatrol.uniqueAction(trigger, OrderFleetPatrolPointsAction.class) >= 0
                && CoopKallichorePatrol.uniqueAction(trigger, FleetMakeImportantAction.class) >= 0;
    }

    private static final class GuestPirateRange implements ConditionChecker {
        private final GADataFromRuins mission;
        private final String initialGuest;
        private final InHyperRangeOfEntityChecker stock;

        GuestPirateRange(GADataFromRuins mission, String initialGuest, InHyperRangeOfEntityChecker stock) {
            this.mission = mission;
            this.initialGuest = initialGuest;
            this.stock = stock;
        }

        @Override public boolean conditionsMet() {
            var sector = Global.getSector();
            if (sector == null) return false;
            var data = sector.getPersistentData();
            var id = NativeCareerMissions.savedIdentity(sector, mission);
            var owner = id == null ? initialGuest : CareerBoard.table(data, "owners").get(id);
            if (owner == null) return false;
            if (owner.equals(data.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID))) return stock.conditionsMet();
            var actor = CoopKallichorePatrol.mirror(owner);
            return actor != null && Misc.getDistanceLY(actor, stock.entity) < stock.rangeLY;
        }
    }

    static boolean adjacentThreat(CampaignFleetAPI actor) {
        for (CampaignFleetAPI fleet : actor.getContainingLocation().getFleets()) {
            if (fleet == actor || fleet.getAI() == null || fleet.getFaction().isPlayerFaction()
                    || fleet.isStationMode() || !fleet.isHostileTo(actor) || fleet.getBattle() != null
                    || actor.getVisibilityLevelTo(fleet) == SectorEntityToken.VisibilityLevel.NONE
                    || fleet.getFleetData().getMembersListCopy().isEmpty()
                    || Misc.getDistance(actor.getLocation(), fleet.getLocation()) > 1500f) continue;
            if (fleet.getMemoryWithoutUpdate().getBoolean(MemFlags.MEMORY_KEY_RECENTLY_DEFEATED_BY_PLAYER)) continue;
            if (fleet.getAI() instanceof ModularFleetAIAPI ai && ai.getTacticalModule() != null
                    && (ai.getTacticalModule().isFleeing() || ai.getTacticalModule().isMaintainingContact()
                    || ai.getTacticalModule().isStandingDown())) continue;
            EncounterOption option = fleet.getAI().pickEncounterOption((FleetEncounterContextPlugin) null, actor);
            if (option == EncounterOption.DISENGAGE || option == EncounterOption.HOLD_VS_STRONGER) continue;
            if (option == EncounterOption.ENGAGE || fleet.getFleetSizeCount() > actor.getFleetSizeCount() / 4) return true;
        }
        return false;
    }

    static boolean inCommRange(SectorAPI sector, CampaignFleetAPI actor) {
        if (actor == null || actor.getContainingLocation() == null) return false;
        if (!actor.isInHyperspace()) {
            return relays(actor.getContainingLocation()).stream().anyMatch(CoopAcademyRuinsMission::workingRelay);
        }
        var position = actor.getLocationInHyperspace();
        var settings = Global.getSettings();
        if (position == null || settings == null) return false;
        float units = settings.getUnitsPerLightYear();
        if (!(units > 0) || !Float.isFinite(units)) return false;
        float deepRange = settings.getFloat("maxRelayRangeInHyperspace") * units;
        float aroundSystem = settings.getFloat("commRelayRangeAroundSystem") * units;
        for (var relay : relays(sector.getHyperspace())) {
            if (workingRelay(relay) && inRange(position, relay.getLocationInHyperspace(), deepRange)) return true;
        }
        for (var system : sector.getStarSystems()) {
            if (inRange(position, system.getLocation(), aroundSystem)
                    && relays(system).stream().anyMatch(CoopAcademyRuinsMission::workingRelay)) return true;
        }
        return false;
    }

    private static List<SectorEntityToken> relays(LocationAPI location) {
        return location == null ? List.of() : location.getEntitiesWithTag(RELAY_TAG);
    }

    private static boolean workingRelay(SectorEntityToken relay) {
        return relay != null && relay.isAlive() && !relay.isExpired() && !relay.hasTag(Tags.FADING_OUT_AND_EXPIRING)
                && relay.getMemoryWithoutUpdate() != null
                && !relay.getMemoryWithoutUpdate().getBoolean("$objectiveNonFunctional");
    }

    private static boolean inRange(Vector2f a, Vector2f b, float range) {
        return b != null && range >= 0f && Float.isFinite(range) && Misc.getDistance(a, b) <= range;
    }
}
