package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact.Stage;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact.Variation;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.PickLocationAtClosestToPlayerJumpPointAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.util.Misc.Token;
import coop.campaign.CoopStoryChainGate;
import coop.combat.CoopDelegatedBattleCoordinator;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;
import org.lwjgl.util.vector.Vector2f;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Guest custody and investigation at the Academy mission's original derelict. */
public final class CoopAcademyArtifactPickup extends BaseCommandPlugin {
    static final String CHOICE = "RECOVER_ARTIFACT";
    static final String FOLLOW_LEAD = "TRACE_ARTIFACT_WRECK";
    static final String TAKE_CREW = "TRACE_ARTIFACT_WRECK_WITH_CREW";
    static final String RECHECK = "RECHECK_ARTIFACT_PICKUP";
    private static final String REF = "$gaDA_ref";
    private static final String TARGET = "$gaDA_entity";
    private static final String GOT = "$gaDA_gotWidget";

    private record Lead(String actor, String tx, Variation variation, String jump, boolean takeCrew) {
        Stage stage() { return variation == Variation.PIRATES ? Stage.GET_IT_FROM_PIRATES : Stage.GET_IT_FROM_SCAVENGER; }
        String flag() { return variation == Variation.PIRATES ? "$gaDA_piratesTookIt" : "$gaDA_scavengerTookIt"; }
        String fleetFlag() { return variation == Variation.PIRATES ? "$gaDA_pirate" : "$gaDA_scavenger"; }
        String encode() { return json(List.of(actor, tx, variation.name(), jump, takeCrew ? 1 : 0)); }
        static Lead read(String encoded) {
            var fields = (List<?>) CoopJson.parse(encoded);
            return new Lead((String) fields.get(0), (String) fields.get(1), Variation.valueOf((String) fields.get(2)),
                    (String) fields.get(3), ((Number) fields.get(4)).intValue() == 1);
        }
    }

    /** Replaces only the stock jump-point selection. The following native actions still place and spawn the fleet. */
    private record GuestJumpPoint(SectorEntityToken jump) implements MissionTrigger.TriggerAction {
        @Override public void doAction(MissionTrigger.TriggerActionContext context) {
            context.jumpPoint = jump;
            context.coordinates = new Vector2f(jump.getLocation());
            context.containingLocation = jump.getContainingLocation();
        }
    }

    static Variation nativeVariant(GADerelictArtifact mission) {
        // Use the same native field getter the wreck's rule reads, with private temporary memory.
        var factory = Global.getFactory();
        if (factory == null) return null;
        var temporary = factory.createMemory();
        if (temporary == null) return null;
        mission.updateInteractionData(null, Map.of(MemKeys.LOCAL, temporary, MemKeys.ENTITY, temporary));
        Object value = temporary.get("$gaDA_variation");
        if (value instanceof Variation variant) return variant;
        if (!(value instanceof String name)) return null;
        try {
            return Variation.valueOf(name);
        } catch (IllegalArgumentException unrecognized) {
            return null;
        }
    }

    static boolean direct(Variation variant) {
        return variant == Variation.BASIC || variant == Variation.REMNANTS;
    }

    static SectorEntityToken available(SectorAPI sector, GADerelictArtifact mission, CampaignFleetAPI actor) {
        var target = nearbyWreck(sector, mission, actor);
        return target == null || !direct(nativeVariant(mission)) ? null : target;
    }

    private static SectorEntityToken nearbyWreck(SectorAPI sector, GADerelictArtifact mission, CampaignFleetAPI actor) {
        var global = sector.getMemoryWithoutUpdate();
        if (global == null || global.get(REF) != mission || global.getBoolean(GOT) || mission.isEnding()
                || mission.isEnded() || mission.getCurrentStage() != Stage.GO_TO_DERELCIT
                || actor == null || !actor.isAlive() || actor.isDespawning() || actor.getBattle() != null) return null;
        var wreck = originalWreck(mission);
        return wreck != null && NativeCareerMissions.near(actor, wreck) ? wreck : null;
    }

    private static SectorEntityToken originalWreck(GADerelictArtifact mission) {
        var data = mission.getData(Stage.GO_TO_DERELCIT);
        if (data == null) return null;
        for (var marker : data.important) {
            var entity = marker.entity;
            if (TARGET.equals(marker.flag) && entity != null && entity.isAlive()
                    && entity.getMemoryWithoutUpdate() != null && entity.getMemoryWithoutUpdate().getBoolean(TARGET)) return entity;
        }
        return null;
    }

    static List<CareerBoard.Choice> leadChoices(SectorAPI sector, GADerelictArtifact mission, String id, CampaignFleetAPI actor) {
        if (leads(sector).containsKey(id) || nearbyWreck(sector, mission, actor) == null || CoopAcademyRuinsMission.adjacentThreat(actor)) return List.of();
        var variant = nativeVariant(mission);
        if (variant == Variation.PIRATES) return List.of(
                new CareerBoard.Choice(FOLLOW_LEAD, "询问废船里的幸存者，追查海盗"),
                new CareerBoard.Choice(TAKE_CREW, "追查海盗，并让幸存者加入本人舰队"));
        return variant == Variation.SCAVENGER
                ? List.of(new CareerBoard.Choice(FOLLOW_LEAD, "按废船切口的线索追踪拾荒者")) : List.of();
    }

    private static Map<String, String> leads(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "academyArtifactLeads");
    }

    static boolean following(SectorAPI sector, String id) { return leads(sector).containsKey(id); }

    static boolean followLead(SectorAPI sector, GADerelictArtifact mission, String id, String actor,
                              CampaignFleetAPI fleet, String action, CareerTransfers transfers) {
        if (!id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                || leadChoices(sector, mission, id, fleet).stream().noneMatch(choice -> action.equals(choice.id()))) return false;
        var variant = nativeVariant(mission);
        var wreck = nearbyWreck(sector, mission, fleet);
        var jump = variant == Variation.SCAVENGER ? nearestJump(wreck == null ? null : wreck.getStarSystem(), fleet) : null;
        if (variant == Variation.SCAVENGER && (jump == null || jump.getId() == null)) return false;
        var lead = new Lead(actor, UUID.randomUUID().toString(), variant, jump == null ? "" : jump.getId(), TAKE_CREW.equals(action));
        if (jump != null && !bindScavengerJump(mission, jump)) return false;
        leads(sector).put(id, lead.encode());
        resumeLead(sector, mission, id, transfers);
        return true;
    }

    static void resumeLead(SectorAPI sector, GADerelictArtifact mission, String id, CareerTransfers transfers) {
        String saved = leads(sector).get(id);
        var global = sector.getMemoryWithoutUpdate();
        if (saved == null || global == null || global.get(REF) != mission || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        var lead = Lead.read(saved);
        if (mission.getCurrentStage() == Stage.GO_TO_DERELCIT) {
            if (lead.variation() == Variation.SCAVENGER) {
                var wreck = originalWreck(mission);
                var system = wreck == null ? null : wreck.getStarSystem();
                var jump = system == null || system.getJumpPoints() == null ? null : system.getJumpPoints().stream().filter(point -> point != null
                        && point.getContainingLocation() == system && lead.jump().equals(point.getId())).findFirst().orElse(null);
                if (jump == null || !bindScavengerJump(mission, jump)) return;
            }
            global.set(lead.flag(), true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != lead.stage() && !global.getBoolean(GOT)) return;
        if (mission.getCurrentStage() == lead.stage() && mission.getData(lead.stage()).important.stream().noneMatch(marker ->
                lead.fleetFlag().equals(marker.flag) && marker.entity instanceof CampaignFleetAPI && marker.memory != null
                        && marker.memory.getBoolean(lead.fleetFlag()))) return;
        if (lead.takeCrew()) transfers.queue(new CareerTransfers.Effect(lead.tx() + ".artifactCrew", lead.actor(),
                "COMMODITY", Commodities.CREW, "", 1));
        leads(sector).remove(id);
    }

    private static SectorEntityToken nearestJump(StarSystemAPI system, CampaignFleetAPI fleet) {
        if (system == null || fleet.getContainingLocation() != system || fleet.getLocation() == null || system.getJumpPoints() == null) return null;
        return system.getJumpPoints().stream().filter(jump -> jump != null && jump.getContainingLocation() == system && jump.getLocation() != null)
                .min(Comparator.comparingDouble(jump -> Vector2f.sub(jump.getLocation(), fleet.getLocation(), null).lengthSquared()))
                .orElse(null);
    }

    private static boolean bindScavengerJump(GADerelictArtifact mission, SectorEntityToken jump) {
        for (var trigger : mission.getTriggers()) {
            if (!trigger.getStages().contains(Stage.GET_IT_FROM_SCAVENGER)) continue;
            var actions = trigger.getActions();
            for (int i = 0; i < actions.size(); i++) {
                var action = actions.get(i);
                if (action instanceof GuestJumpPoint bound && bound.jump() == jump) return true;
                if (action instanceof PickLocationAtClosestToPlayerJumpPointAction || action instanceof GuestJumpPoint) {
                    actions.set(i, new GuestJumpPoint(jump));
                    return true;
                }
            }
        }
        return false;
    }

    static boolean take(SectorAPI sector, GADerelictArtifact mission, String id, String player,
                        CampaignFleetAPI actor, ResearchCustody custody) {
        if (!id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                || available(sector, mission, actor) == null || CoopAcademyRuinsMission.adjacentThreat(actor)) return false;
        var pickups = CareerBoard.table(sector.getPersistentData(), "academyArtifactPickups");
        if (pickups.putIfAbsent(id, player) != null) return false;
        resumePickup(sector, mission, id, custody);
        return true;
    }

    static void resumePickup(SectorAPI sector, GADerelictArtifact mission, String id, ResearchCustody custody) {
        var pickups = CareerBoard.table(sector.getPersistentData(), "academyArtifactPickups");
        var player = pickups.get(id);
        if (player == null || player.isBlank()) return;
        if (!id.equals(NativeCareerMissions.savedIdentity(sector, mission)) || mission.isEnding() || mission.isEnded()) return;
        var global = sector.getMemoryWithoutUpdate();
        if (global.get(REF) != mission || global.getBoolean("$gaDA_returnedWidget")) return;
        if (mission.getCurrentStage() == Stage.GO_TO_DERELCIT) {
            global.set(GOT, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY && global.getBoolean(GOT)) {
            var confirmed = custody.confirmAcquisition(id, Stage.RETURN_TO_ACADEMY.name(), player);
            if (confirmed != null && player.equals(confirmed.holder())) pickups.remove(id, player);
        }
    }

    static void recoverAfterBattle(SectorAPI sector, GADerelictArtifact mission, String id, String owner,
                                   ResearchCustody custody) {
        if (mission.isEnding() || mission.isEnded() || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        var stage = mission.getCurrentStage();
        var global = sector.getMemoryWithoutUpdate();
        if (global.get(REF) != mission) return;
        var claims = CareerBoard.table(sector.getPersistentData(), "academyArtifactCombatClaims");
        String claimed = claims.get(id);
        if (claimed != null) {
            finishCombatClaim(sector, mission, id, claimed, custody, claims);
            return;
        }
        if (owner == null || owner.isBlank()) return;
        String tag;
        if (stage == Stage.GET_IT_FROM_PIRATES) tag = "$gaDA_pirate";
        else if (stage == Stage.GET_IT_FROM_SCAVENGER) tag = "$gaDA_scavenger";
        else return;
        var entered = custody.get(id);
        if (global.getBoolean(GOT) || entered != null && !"BEFORE".equals(entered.state())) return;
        var data = mission.getData(stage);
        if (data == null || data.important == null) return;
        var original = data.important.stream().filter(mark -> mark != null && tag.equals(mark.flag)
                && mark.entity instanceof CampaignFleetAPI fleet && mark.memory != null
                && mark.memory == fleet.getMemoryWithoutUpdate() && mark.memory.getBoolean(tag))
                .map(mark -> mark.entity).distinct().limit(2).toList();
        if (original.size() != 1 || original.get(0).getId() == null) return;
        String target = original.get(0).getId();
        var live = sector.getEntityById(target);
        if (live != null && live != original.get(0)) return;
        var save = sector.getPersistentData();
        for (var casualties : CoopEncounterRounds.casualtiesForTarget(save, target)) {
            if (!casualties.returnSettled()) continue;
            var round = CoopEncounterRounds.get(save, casualties.round());
            if (round == null || !round.targets().contains(target) || !round.players().contains(owner)
                    || !casualties.authority().equals(round.authority())) continue;
            var defeat = CoopEncounterRounds.defeat(save, round.id(), target);
            if ((defeat == null || !defeat.returnSettled() || !defeat.authority().equals(round.authority()))
                    && !CoopDelegatedBattleCoordinator.settledTargetWin(save, round.id(), round.authority(), target)) continue;
            // The stock defeat rule retrieves the widget once at least one ship was lost.
            claims.put(id, owner);
            finishCombatClaim(sector, mission, id, owner, custody, claims);
            return;
        }
    }

    private static void finishCombatClaim(SectorAPI sector, GADerelictArtifact mission, String id, String owner,
                                          ResearchCustody custody, Map<String, String> claims) {
        var stage = mission.getCurrentStage();
        if (stage == Stage.GET_IT_FROM_PIRATES || stage == Stage.GET_IT_FROM_SCAVENGER) {
            sector.getMemoryWithoutUpdate().set(GOT, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY && sector.getMemoryWithoutUpdate().getBoolean(GOT)) {
            var held = custody.confirmAcquisition(id, Stage.RETURN_TO_ACADEMY.name(), owner);
            if (owner.equals(held.holder())) claims.remove(id);
        }
    }

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params,
                           Map<String, MemoryAPI> memoryMap) {
        var sector = Global.getSector();
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        var global = sector.getMemoryWithoutUpdate();
        if (global.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
        if (!(global.get(REF) instanceof GADerelictArtifact mission) || nativeVariant(mission) == null) return false;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        var data = sector.getPersistentData();
        return id != null && data.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String local
                && data.get(NativeCareerMissions.OWNERS) instanceof Map<?, ?> owners
                && owners.get(id) instanceof String owner && !owner.equals(local);
    }
}
