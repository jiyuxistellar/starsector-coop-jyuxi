package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage.Stage;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage.Variation;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.Misc.Token;
import coop.combat.CoopBattleBridge;
import coop.combat.CoopBattleResult;
import coop.combat.CoopDelegatedBattleCoordinator;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Uses stock probe stages for the instrument package and the report on an empty probe. */
public final class CoopAcademyProbe extends BaseCommandPlugin {
    static final String TAKE = "RECOVER_INSTRUMENT_PACKAGE";
    static final String TAKE_DAMAGED = "RECOVER_DAMAGED_INSTRUMENT_PACKAGE";
    static final String DELIVER = "RETURN_INSTRUMENT_PACKAGE";
    static final String DELIVER_HAZARD = "RETURN_DAMAGED_PACKAGE_WITH_HAZARD_BONUS";
    static final String INSPECT = "INSPECT_EMPTY_PROBE";
    static final String REPORT = "REPORT_MISSING_INSTRUMENT_PACKAGE";
    static final String TRACE_SCAVENGER = "TRACE_PROBE_SCAVENGER";
    static final String CONTACT_SCAVENGER = "RECOVER_PACKAGE_FROM_SCAVENGER";
    static final String REPUTATION_EFFECT = "ACADEMY_PROBE_REP";
    private static final String REFERENCE = "$gaProbe_ref";
    private static final String TARGET_ID = "gaProbe_probe";
    private static final String TARGET = "$gaProbe_probe";
    private static final String CARRYING = "$gaProbe_canReturn";
    private static final String RETURN = "$gaProbe_returnHere";
    private static final String FINISHED = "$gaProbe_finished";
    private static final String SCAVENGER = "$gaProbe_scavenger";
    private static final String SCAVENGED = "$gaProbe_scavengerTookIt";
    private static final String GAVE = "$gavePackageToPlayer";
    private static final String DEFEAT = "gaProbeScavengerDefeated";
    private static final String PATHER_FLEET = "$gaProbe_patherMissionInProgress";
    private static final java.lang.invoke.VarHandle ORIGINAL_PROBE=LegacyRuinsRelay.field(GAProbePackage.class,"probe",SectorEntityToken.class);
    private static final int MAX_CREDITS = 100_000_000;

    private record Trace(String owner, String fleet, String system, long at, List<String> members) {
        String saved() {
            return CoopNexCommandLedger.json(Map.of("owner", owner, "fleet", fleet, "system", system, "at", at, "members", members));
        }

        static Trace parse(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            long at = row.get("at") instanceof Number timestamp ? timestamp.longValue() : -1L;
            var members = row.get("members") instanceof List<?> ids ? ids.stream().map(String.class::cast).toList() : List.<String>of();
            return new Trace((String) row.get("owner"), (String) row.get("fleet"), (String) row.get("system"), at, members);
        }
    }

    private record EarlyFight(String round, Trace snapshot) {
        String saved() { return CoopNexCommandLedger.json(Map.of("round", round, "snapshot", snapshot.saved())); }

        static EarlyFight parse(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            return new EarlyFight((String) row.get("round"), Trace.parse((String) row.get("snapshot")));
        }
    }

    private record Delivery(String player, int baseCredits, int credits, String choice) {
        String saved() {
            return CoopNexCommandLedger.json(Map.of("player", player, "base", baseCredits, "credits", credits, "choice", choice));
        }

        static Delivery parse(String raw) {
            var row = CoopJson.parseObject(raw);
            String choice = row.get("choice") instanceof String value ? value : DELIVER;
            int credits = Math.toIntExact(((Number) row.get("credits")).longValue());
            int base = row.get("base") instanceof Number value ? Math.toIntExact(value.longValue()) : credits;
            return new Delivery((String) row.get("player"), base, credits, choice);
        }
    }

    private static MemoryAPI interactionData(GAProbePackage mission) {
        if (!"gaProbe".equals(mission.getMissionId())) return null;
        var factory = Global.getFactory();
        if (factory == null) return null;
        var temporary = factory.createMemory();
        if (temporary == null) return null;
        mission.updateInteractionData(null, Map.of(MemKeys.LOCAL, temporary, MemKeys.ENTITY, temporary));
        return temporary;
    }

    private static Variation variant(GAProbePackage mission) {
        recoverObjective(Global.getSector(),mission);
        var temporary = interactionData(mission);
        if (temporary == null) return null;
        Object nativeValue = temporary.get("$gaProbe_variation");
        if (Variation.BASIC.name().equals(nativeValue)) return Variation.BASIC;
        if (Variation.PACKAGE_MISSING.name().equals(nativeValue)) return Variation.PACKAGE_MISSING;
        if (Variation.SCAVENGER.name().equals(nativeValue)) return Variation.SCAVENGER;
        if (Variation.IT_BLEW_UP.name().equals(nativeValue) && validExplosion(mission)) return Variation.IT_BLEW_UP;
        return null;
    }

    private static boolean noPatherEncounter(GAProbePackage mission) {
        return mission.getTriggers().stream().noneMatch(trigger -> trigger.getStages().contains(Stage.GO_TO_PROBE))
                && mission.getData(Stage.GO_TO_PROBE).important.stream().noneMatch(marker -> PATHER_FLEET.equals(marker.flag));
    }

    private static boolean validExplosion(GAProbePackage mission) {
        return mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY || mission.getCurrentStage() == Stage.COMPLETED
                || noPatherEncounter(mission) || CoopAcademyProbePather.authentic(mission);
    }

    static boolean supported(GAProbePackage mission) { return variant(mission) != null; }

    static boolean assignmentSupported(SectorAPI sector, GAProbePackage mission) {
        if (!supported(mission)) return false;
        if (mission.getCurrentStage() != Stage.GO_TO_PROBE) return true;
        var probe = originalProbe(mission);
        return probe != null && probe.isAlive() && sector.getEntityById(TARGET_ID) == probe;
    }

    static boolean missingUnvisitedProbe(SectorAPI sector, GAProbePackage mission) {
        return active(sector,mission,Stage.GO_TO_PROBE) && sector.getEntityById(TARGET_ID) == null
                && !sector.getMemoryWithoutUpdate().getBoolean(CARRYING) && !sector.getMemoryWithoutUpdate().getBoolean(SCAVENGED);
    }

    static String pickupChoice(GAProbePackage mission) {
        var branch = variant(mission);
        if (branch == Variation.BASIC) return TAKE;
        if (branch == Variation.IT_BLEW_UP) return TAKE_DAMAGED;
        if (branch == Variation.PACKAGE_MISSING) return INSPECT;
        if (branch == Variation.SCAVENGER) return TRACE_SCAVENGER;
        return "";
    }

    static String deliveryChoice(GAProbePackage mission) {
        var branch = variant(mission);
        if (branch == Variation.BASIC || branch == Variation.SCAVENGER || branch == Variation.IT_BLEW_UP) return DELIVER;
        if (branch == Variation.PACKAGE_MISSING) return REPORT;
        return "";
    }

    static boolean deliversPackage(String choice) { return DELIVER.equals(choice) || DELIVER_HAZARD.equals(choice); }

    private static int payout(GAProbePackage mission, int base, String choice) {
        if (base <= 0 || base > MAX_CREDITS || choice.isEmpty()) return 0;
        if (!DELIVER_HAZARD.equals(choice)) return choice.equals(deliveryChoice(mission)) ? base : 0;
        var data = interactionData(mission);
        int bonus = base / 2;
        if (bonus == 0 || base + bonus > MAX_CREDITS || data == null || !validExplosion(mission)
                || !Variation.IT_BLEW_UP.name().equals(data.get("$gaProbe_variation"))
                || !Misc.getWithDGS(bonus).equals(data.get("$gaProbe_hazardPay"))) return 0;
        return base + bonus;
    }

    private static Map<String, String> pickups(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "academyProbePickups");
    }

    private static Map<String, String> deliveries(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "academyProbeDeliveries");
    }

    private static Map<String, String> observations(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "academyProbeObservations");
    }

    private static Map<String, String> traces(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "academyProbeScavengerTraces");
    }

    private static Map<String, String> combatPickups(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "academyProbeScavengerCombat");
    }

    private static Map<String, String> earlyFights(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "academyProbeScavengerEarlyFight");
    }

    static boolean traceLocked(SectorAPI sector, GAProbePackage mission, String id) {
        return traces(sector).containsKey(id) && (mission.getCurrentStage() == Stage.GO_TO_PROBE
                || mission.getCurrentStage() == Stage.FIND_SCAVENGER);
    }

    static boolean pending(SectorAPI sector, String missionId) {
        return pickups(sector).containsKey(missionId) || deliveries(sector).containsKey(missionId)
                || combatPickups(sector).containsKey(missionId) || CoopAcademyProbeEarly.pending(sector, missionId)
                || CoopAcademyProbePather.pending(sector, missionId);
    }

    private static SectorEntityToken originalProbe(GAProbePackage mission) {
        SectorEntityToken probe = null;
        var stage = mission.getData(Stage.GO_TO_PROBE);
        for (var marker : stage.important) {
            if (!TARGET.equals(marker.flag) || marker.entity == null || !TARGET_ID.equals(marker.entity.getId())) continue;
            if (probe != null) return null;
            probe = marker.entity;
        }
        return probe;
    }

    static void recoverObjective(SectorAPI sector,GAProbePackage mission) {
        if (sector==null || ORIGINAL_PROBE==null || !active(sector,mission,Stage.GO_TO_PROBE)
                || sector.getMemoryWithoutUpdate().getBoolean(CARRYING) || sector.getMemoryWithoutUpdate().getBoolean(SCAVENGED)) return;
        var live=sector.getEntityById(TARGET_ID);
        if (live==null || !live.isAlive() || live.getMemoryWithoutUpdate()==null) return;
        var saved=(SectorEntityToken)ORIGINAL_PROBE.get(mission);
        if (saved!=null && saved!=live || saved==null && LegacyAcademyPlanet.originalMarker(mission,TARGET)!=live.getMemoryWithoutUpdate()) return;
        var markers=mission.getData(Stage.GO_TO_PROBE).important.stream().filter(row->TARGET.equals(row.flag)).toList();
        if (markers.size()>1 || markers.size()==1 && (markers.get(0).entity!=live || markers.get(0).memory!=live.getMemoryWithoutUpdate())) return;
        ORIGINAL_PROBE.set(mission,live);
        if (markers.isEmpty()) mission.makeImportant(live,TARGET,Stage.GO_TO_PROBE);
        else if (!live.getMemoryWithoutUpdate().getBoolean(TARGET)) live.getMemoryWithoutUpdate().set(TARGET,true);
    }

    private static boolean active(SectorAPI sector, GAProbePackage mission, Stage stage) {
        var memory = sector.getMemoryWithoutUpdate();
        return memory != null && memory.get(REFERENCE) == mission && mission.getCurrentStage() == stage
                && !mission.isEnding() && !mission.isEnded();
    }

    static void bindScavengerRange(SectorAPI sector, GAProbePackage mission, String id, String host) {
        var actor = CareerBoard.table(sector.getPersistentData(), "owners").get(id);
        if (actor == null || host.equals(actor) || !active(sector, mission, Stage.GO_TO_PROBE)
                || variant(mission) != Variation.SCAVENGER) return;
        var probe = originalProbe(mission);
        if (probe == null || probe.getContainingLocation() == null) return;
        var triggers = mission.getTriggers().stream().filter(trigger -> trigger.getStages().contains(Stage.GO_TO_PROBE)).toList();
        if (triggers.size() != 1) return;
        var trigger = triggers.get(0);
        if (!trigger.getStages().equals(Set.of(Stage.GO_TO_PROBE))
                || !(trigger.getCondition() instanceof BaseHubMission.InHyperRangeOfEntityChecker range)
                || range.getClass() != BaseHubMission.InHyperRangeOfEntityChecker.class || range.rangeLY != 1f
                || range.requirePlayerInHyperspace || !(range.entity instanceof CampaignTerrainAPI)
                || range.entity.getContainingLocation() != probe.getContainingLocation()
                || CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.SpawnFleetAtPickedLocationAction.class) < 0
                || CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.FleetMakeImportantAction.class) < 0
                || CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.AddFleetDefeatTriggerAction.class) < 0) return;
        trigger.setCondition(new ScavengerRange(id, host, range));
    }

    private static final class ScavengerRange implements BaseHubMission.ConditionChecker {
        private final String id;
        private final String host;
        private final BaseHubMission.InHyperRangeOfEntityChecker stock;

        ScavengerRange(String id, String host, BaseHubMission.InHyperRangeOfEntityChecker stock) {
            this.id = id;
            this.host = host;
            this.stock = stock;
        }

        @Override public boolean conditionsMet() {
            var sector = Global.getSector();
            if (sector == null) return false;
            var owner = CareerBoard.table(sector.getPersistentData(), "owners").get(id);
            if (owner == null || owner.equals(host)) return stock.conditionsMet();
            var actor = CoopKallichorePatrol.mirror(owner);
            return actor != null && Misc.getDistanceLY(actor, stock.entity) < stock.rangeLY;
        }
    }

    private static CampaignFleetAPI scavenger(GAProbePackage mission) {
        CampaignFleetAPI candidate = null;
        for (var marker : mission.getData(Stage.FIND_SCAVENGER).important) {
            if (!SCAVENGER.equals(marker.flag)) continue;
            if (candidate != null || !(marker.entity instanceof CampaignFleetAPI fleet)
                    || fleet.getId() == null || fleet.getId().isBlank() || marker.memory != fleet.getMemoryWithoutUpdate()) return null;
            candidate = fleet;
        }
        return candidate;
    }

    private static boolean availableScavenger(GAProbePackage mission, CampaignFleetAPI fleet, String system) {
        if (fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null
                || fleet.getContainingLocation() == null || fleet.getFaction() == null
                || !Factions.INDEPENDENT.equals(fleet.getFaction().getId())) return false;
        var location = fleet.getContainingLocation();
        if (system == null || system.isBlank() || !system.equals(location.getId())) return false;
        var current = location.getFleets().stream().filter(other -> fleet.getId().equals(other.getId())).toList();
        if (current.size() != 1 || current.get(0) != fleet) return false;
        var memory = fleet.getMemoryWithoutUpdate();
        var defeats = memory == null ? null : Misc.getDefeatTriggers(fleet, false);
        if (memory == null || !memory.getBoolean(SCAVENGER)
                || !Misc.flagHasReason(memory, MemFlags.MEMORY_KEY_LOW_REP_IMPACT, mission.getReason())
                || defeats == null || !defeats.contains(DEFEAT)) return false;
        return mission.getChanges().stream().anyMatch(change -> change instanceof BaseHubMission.VariableSet set
                && set.memory == memory && SCAVENGER.equals(set.key) && set.removeOnMissionOver);
    }

    static CampaignFleetAPI earlyScavenger(SectorAPI sector, GAProbePackage mission) {
        if (!active(sector, mission, Stage.GO_TO_PROBE) || variant(mission) != Variation.SCAVENGER
                || sector.getMemoryWithoutUpdate().getBoolean(CARRYING) || sector.getMemoryWithoutUpdate().getBoolean(SCAVENGED)) return null;
        var probe = originalProbe(mission);
        if (probe == null || !probe.isAlive() || probe.getContainingLocation() == null || sector.getEntityById(TARGET_ID) != probe) return null;
        var fleet = scavenger(mission);
        return availableScavenger(mission, fleet, probe.getContainingLocation().getId()) ? fleet : null;
    }

    private static boolean combatInProgress(CampaignFleetAPI fleet) {
        var bridge = CoopBattleBridge.active();
        return bridge != null && bridge.holdsEncounterTarget(fleet);
    }

    static boolean alreadyGavePackage(CampaignFleetAPI fleet) {
        return fleet.getMemoryWithoutUpdate().getBoolean(GAVE);
    }

    static boolean completeEarlyPickup(SectorAPI sector, GAProbePackage mission, String id, String player, String target,
                                       ResearchCustody custody) {
        var memory = sector.getMemoryWithoutUpdate();
        var probe = originalProbe(mission);
        var fleet = scavenger(mission);
        if (memory == null || memory.get(REFERENCE) != mission || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                || probe == null || fleet == null || fleet.getMemoryWithoutUpdate() == null || !target.equals(fleet.getId())) return false;
        if (active(sector, mission, Stage.GO_TO_PROBE)) {
            if (memory.getBoolean(CARRYING)) {
                if (!alreadyGavePackage(fleet)) return false;
            } else {
                if (earlyScavenger(sector, mission) != fleet) return false;
                fleet.getMemoryWithoutUpdate().set(GAVE, true);
                memory.set(CARRYING, true);
            }
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != Stage.RETURN_TO_ACADEMY || !memory.getBoolean(CARRYING)
                || !alreadyGavePackage(fleet) || memory.getBoolean(SCAVENGED)) return false;
        var held = custody.observe(id, Stage.RETURN_TO_ACADEMY.name(), true, true, player);
        if (!player.equals(held.holder())) return false;
        if (probe.isAlive()) Misc.fadeAndExpire(probe);
        return true;
    }

    static boolean canTake(SectorAPI sector, GAProbePackage mission, CampaignFleetAPI actor, String id, String choice) {
        if (!active(sector, mission, Stage.GO_TO_PROBE) || pending(sector, id) || choice.isEmpty()
                || !choice.equals(pickupChoice(mission))
                || actor == null || !actor.isAlive() || actor.isDespawning() || actor.getBattle() != null) return false;
        var probe = originalProbe(mission);
        if (probe == null || !probe.isAlive() || sector.getEntityById(TARGET_ID) != probe
                || probe.getMemoryWithoutUpdate() == null || !probe.getMemoryWithoutUpdate().getBoolean(TARGET)
                || sector.getMemoryWithoutUpdate().getBoolean(CARRYING)) return false;
        if (!NativeCareerMissions.near(actor, probe) || CoopAcademyRuinsMission.adjacentThreat(actor)) return false;
        if (!TRACE_SCAVENGER.equals(choice)) return true;
        var fleet = earlyScavenger(sector, mission);
        return fleet != null && !traceLocked(sector, mission, id) && !combatInProgress(fleet);
    }

    static boolean take(SectorAPI sector, GAProbePackage mission, CampaignFleetAPI actor, String id, String player, String choice,
                        ResearchCustody custody) {
        if (!canTake(sector, mission, actor, id, choice)) return false;
        if (TRACE_SCAVENGER.equals(choice)) {
            var fleet = scavenger(mission);
            var clock = sector.getClock();
            long at = clock == null ? -1L : clock.getTimestamp();
            traces(sector).put(id, new Trace(player, fleet.getId(), originalProbe(mission).getContainingLocation().getId(),
                    at, memberIds(fleet)).saved());
            earlyFights(sector).remove(id);
            advanceTrace(sector, mission, id);
            return mission.getCurrentStage() == Stage.FIND_SCAVENGER;
        }
        pickups(sector).put(id, player);
        receive(sector, mission, id, custody);
        return mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY;
    }

    private static List<String> memberIds(CampaignFleetAPI fleet) {
        var data = fleet.getFleetData();
        var members = data == null ? null : data.getMembersListCopy();
        if (members == null || members.size() > 512) return List.of();
        var ids = new HashSet<String>();
        for (FleetMemberAPI member : members) {
            String id = member == null ? null : member.getId();
            if (id == null || id.isBlank() || id.length() > 256 || !ids.add(id)) return List.of();
        }
        return ids.stream().sorted().toList();
    }

    private static void advanceTrace(SectorAPI sector, GAProbePackage mission, String id) {
        var trace = Trace.parse(traces(sector).get(id));
        if (trace == null || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        var memory = sector.getMemoryWithoutUpdate();
        var probe = originalProbe(mission);
        var fleet = scavenger(mission);
        if (memory == null || memory.get(REFERENCE) != mission || probe == null || fleet == null
                || !trace.fleet().equals(fleet.getId()) || memory.getBoolean(CARRYING)) return;
        if (active(sector, mission, Stage.GO_TO_PROBE)) {
            if (!probe.isAlive() || sector.getEntityById(TARGET_ID) != probe || !availableScavenger(mission, fleet, trace.system())) return;
            memory.set(SCAVENGED, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() == Stage.FIND_SCAVENGER && memory.getBoolean(SCAVENGED) && probe.isAlive()) {
            Misc.fadeAndExpire(probe);
        }
    }

    static boolean canContactScavenger(SectorAPI sector, GAProbePackage mission, CampaignFleetAPI actor, String id, String owner) {
        var trace = Trace.parse(traces(sector).get(id));
        var memory = sector.getMemoryWithoutUpdate();
        if (trace == null || !owner.equals(trace.owner()) || pending(sector, id) || memory == null
                || !memory.getBoolean(SCAVENGED) || memory.getBoolean(CARRYING) || !active(sector, mission, Stage.FIND_SCAVENGER)
                || actor == null || !actor.isAlive() || actor.isDespawning() || actor.getBattle() != null) return false;
        var fleet = scavenger(mission);
        return availableScavenger(mission, fleet, trace.system()) && trace.fleet().equals(fleet.getId())
                && !fleet.isHostileTo(actor) && !fleet.getMemoryWithoutUpdate().getBoolean(GAVE)
                && NativeCareerMissions.near(actor, fleet) && !CoopAcademyRuinsMission.adjacentThreat(actor);
    }

    static boolean contactScavenger(SectorAPI sector, GAProbePackage mission, CampaignFleetAPI actor, String id, String owner,
                                    ResearchCustody custody) {
        if (!canContactScavenger(sector, mission, actor, id, owner)) return false;
        pickups(sector).put(id, owner);
        receive(sector, mission, id, custody);
        return mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY;
    }

    private static boolean tracedCombat(Map<String, Object> save, Trace trace, CoopEncounterRounds.Casualties loss) {
        if (loss == null || loss.campaignTimestamp() < trace.at() || !trace.owner().equals(loss.authority())
                || trace.members().stream().noneMatch(loss.memberIds()::contains)) return false;
        var round = CoopEncounterRounds.get(save, loss.round());
        return round != null && trace.owner().equals(round.initiator()) && trace.owner().equals(round.authority())
                && round.players().contains(trace.owner()) && round.targets().contains(trace.fleet());
    }

    private static boolean provenDefeat(Map<String, Object> save, Trace trace, CoopEncounterRounds.Casualties loss) {
        if (!tracedCombat(save, trace, loss)) return false;
        var defeat = CoopEncounterRounds.defeat(save, loss.round(), trace.fleet());
        return defeat != null && defeat.campaignTimestamp() >= trace.at() && trace.owner().equals(defeat.authority());
    }

    /** The delegated battle has committed and the host can still read the untouched mission fleet. */
    public static void bindEarlyScavengerCombat(SectorAPI sector, String round, String authority, String target) {
        if (sector == null || sector.getClock() == null) return;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || !(memory.get(REFERENCE) instanceof GAProbePackage mission)) return;
        var id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id == null || !ownsMission(sector, id, authority) || pending(sector, id) || traceLocked(sector, mission, id)) return;
        var fleet = earlyScavenger(sector, mission);
        if (fleet == null || !target.equals(fleet.getId()) || alreadyGavePackage(fleet)) return;
        var recorded = CoopEncounterRounds.get(sector.getPersistentData(), round);
        if (recorded == null || !authority.equals(recorded.initiator()) || !authority.equals(recorded.authority())
                || !recorded.targets().contains(target)) return;
        var started = earlyFights(sector);
        var prior = EarlyFight.parse(started.get(id));
        if (prior != null && round.equals(prior.round())) return;
        var members = memberIds(fleet);
        if (members.isEmpty()) return;
        long now = sector.getClock().getTimestamp();
        started.put(id, new EarlyFight(round, new Trace(authority, target, fleet.getContainingLocation().getId(), now, members)).saved());
    }

    private static boolean ownsMission(SectorAPI sector, String id, String player) {
        return player.equals(CareerBoard.table(sector.getPersistentData(), "owners").get(id));
    }

    /** Called on the room's campaign thread after the original NPC fleet's reconciler succeeds. */
    public static void reconciledScavengerCombat(SectorAPI sector, CoopBattleResult result) {
        if (sector == null || !"WIN".equals(result.outcome())) return;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || !(memory.get(REFERENCE) instanceof GAProbePackage mission) || memory.getBoolean(CARRYING)) return;
        var id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id == null || pending(sector, id)) return;
        boolean beforeTrace = active(sector, mission, Stage.GO_TO_PROBE) && !memory.getBoolean(SCAVENGED);
        Trace trace;
        if (beforeTrace) {
            var early = EarlyFight.parse(earlyFights(sector).get(id));
            if (early == null || !result.battleId().equals(early.round())
                    || !ownsMission(sector, id, result.engagingPlayerId())) return;
            trace = early.snapshot();
        } else if (active(sector, mission, Stage.FIND_SCAVENGER) && memory.getBoolean(SCAVENGED)) {
            trace = Trace.parse(traces(sector).get(id));
        } else return;
        if (trace == null || trace.at() < 0 || !trace.owner().equals(result.engagingPlayerId())) return;
        var save = sector.getPersistentData();
        var loss = CoopEncounterRounds.casualties(save, result.battleId(), trace.fleet());
        if (!tracedCombat(save, trace, loss) || !loss.returnSettled()
                || !CoopDelegatedBattleCoordinator.settledTargetWin(save, result.battleId(), trace.owner(), trace.fleet())) return;
        var fleet = scavenger(mission);
        if (fleet == null || !trace.fleet().equals(fleet.getId()) || alreadyGavePackage(fleet)) return;
        if (result.destroyedFleetIds().contains(trace.fleet())) {
            if (beforeTrace && provenDefeat(save, trace, loss)
                    && CoopDelegatedBattleCoordinator.settledVictory(save, result.battleId(), trace.owner(), trace.fleet())
                    && (!fleet.isAlive() || fleet.isDespawning() || fleet.getContainingLocation() == null)) {
                combatPickups(sector).putIfAbsent(id, result.battleId());
            }
            return;
        }
        if (!availableScavenger(mission, fleet, trace.system())) return;
        var matches = result.survivingFleets().stream().filter(row -> trace.fleet().equals(row.coopFleetId())).toList();
        if (matches.size() != 1 || !matches.get(0).hostMemberIds() || matches.get(0).members().isEmpty()) return;
        var survivors = new HashSet<String>();
        for (var member : matches.get(0).members()) {
            String memberId = member.fleetMemberId();
            if (memberId.isBlank() || !survivors.add(memberId)) return;
        }
        // Stock defeat dialogue compares the pre-battle snapshot with the campaign survivor roster.
        if (!survivors.equals(Set.copyOf(memberIds(fleet))) || trace.members().stream()
                .noneMatch(member -> loss.memberIds().contains(member) && !survivors.contains(member))) return;
        combatPickups(sector).putIfAbsent(id, result.battleId());
    }

    private static void advanceScavengerCombat(SectorAPI sector, GAProbePackage mission, String id, ResearchCustody custody) {
        var combat = combatPickups(sector);
        String round = combat.get(id);
        var early = EarlyFight.parse(earlyFights(sector).get(id));
        boolean beforeTrace = early != null && early.round().equals(round);
        var trace = beforeTrace ? early.snapshot() : Trace.parse(traces(sector).get(id));
        if (trace == null || trace.at() < 0 || trace.members().isEmpty() || pickups(sector).containsKey(id)
                || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        var memory = sector.getMemoryWithoutUpdate();
        var fleet = scavenger(mission);
        if (fleet == null || !trace.fleet().equals(fleet.getId()) || memory == null || memory.get(REFERENCE) != mission
                || memory.getBoolean(SCAVENGED) == beforeTrace || fleet.getMemoryWithoutUpdate() == null
                || fleet.getMemoryWithoutUpdate().getBoolean(GAVE)) return;
        var save = sector.getPersistentData();
        if (round == null) {
            if (!active(sector, mission, Stage.FIND_SCAVENGER) || memory.getBoolean(CARRYING)) return;
            var loss = CoopEncounterRounds.casualtiesForTarget(save, trace.fleet()).stream()
                    .filter(candidate -> provenDefeat(save, trace, candidate))
                    .min(Comparator.comparingLong(CoopEncounterRounds.Casualties::campaignTimestamp)
                            .thenComparing(CoopEncounterRounds.Casualties::round)).orElse(null);
            if (loss == null) return;
            round = loss.round();
            combat.put(id, round);
        }
        var loss = CoopEncounterRounds.casualties(save, round, trace.fleet());
        boolean entireDefeat = provenDefeat(save, trace, loss);
        if (!entireDefeat && (!tracedCombat(save, trace, loss) || !loss.returnSettled()
                || !CoopDelegatedBattleCoordinator.settledTargetWin(save, round, trace.owner(), trace.fleet()))) return;
        if (active(sector, mission, beforeTrace ? Stage.GO_TO_PROBE : Stage.FIND_SCAVENGER)) {
            memory.set(CARRYING, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != Stage.RETURN_TO_ACADEMY || !memory.getBoolean(CARRYING)) return;
        var held = custody.observe(id, Stage.RETURN_TO_ACADEMY.name(), true, true, trace.owner());
        if (trace.owner().equals(held.holder())) {
            var probe = originalProbe(mission);
            if (beforeTrace && probe != null && probe.isAlive()) Misc.fadeAndExpire(probe);
            if (!entireDefeat) {
                var triggers = Misc.getDefeatTriggers(fleet, false);
                if (triggers != null) triggers.remove(DEFEAT);
            }
            combat.remove(id, round);
            if (beforeTrace) earlyFights(sector).remove(id);
        }
    }

    private static void receive(SectorAPI sector, GAProbePackage mission, String id, ResearchCustody custody) {
        String owner = pickups(sector).get(id);
        if (owner == null) return;
        var memory = sector.getMemoryWithoutUpdate();
        var probe = originalProbe(mission);
        if (memory == null || memory.get(REFERENCE) != mission || probe == null) return;
        var branch = variant(mission);
        if (branch == null) return;
        if (branch == Variation.SCAVENGER) {
            var trace = Trace.parse(traces(sector).get(id));
            var fleet = scavenger(mission);
            if (trace == null || !owner.equals(trace.owner()) || fleet == null || !trace.fleet().equals(fleet.getId())
                    || fleet.getMemoryWithoutUpdate() == null || !memory.getBoolean(SCAVENGED)) return;
            var fleetMemory = fleet.getMemoryWithoutUpdate();
            if (active(sector, mission, Stage.FIND_SCAVENGER)) {
                if (!availableScavenger(mission, fleet, trace.system())) return;
                fleetMemory.set(GAVE, true);
                memory.set(CARRYING, true);
                mission.checkStageChangesAndTriggers(null, null);
            }
            if (!fleetMemory.getBoolean(GAVE)) return;
        } else if (active(sector, mission, Stage.GO_TO_PROBE)) {
            var probeMemory = probe.getMemoryWithoutUpdate();
            if (!probe.isAlive() || sector.getEntityById(TARGET_ID) != probe
                    || probeMemory == null || !probeMemory.getBoolean(TARGET)) return;
            memory.set(CARRYING, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != Stage.RETURN_TO_ACADEMY || !memory.getBoolean(CARRYING)) return;
        var held = custody.observe(id, Stage.RETURN_TO_ACADEMY.name(), true, true, owner);
        if (!owner.equals(held.holder())) return;
        if (branch == Variation.PACKAGE_MISSING) {
            String observer = observations(sector).putIfAbsent(id, owner);
            if (observer != null && !observer.equals(owner)) return;
        }
        if (probe.isAlive()) Misc.fadeAndExpire(probe);
        pickups(sector).remove(id, owner);
    }

    static boolean carrying(SectorAPI sector, GAProbePackage mission, ResearchCustody.Entry entry) {
        return returnReady(sector, mission, entry) && DELIVER.equals(deliveryChoice(mission));
    }

    private static boolean returnReady(SectorAPI sector, GAProbePackage mission, ResearchCustody.Entry entry) {
        return entry != null && Stage.RETURN_TO_ACADEMY.name().equals(entry.stage())
                && active(sector, mission, Stage.RETURN_TO_ACADEMY)
                && sector.getMemoryWithoutUpdate().getBoolean(CARRYING);
    }

    static boolean canDeliver(SectorAPI sector, GAProbePackage mission, CampaignFleetAPI actor, String id,
                              String player, String choice, Predicate<String> docked, ResearchCustody custody) {
        var possession = custody.get(id);
        if (!returnReady(sector, mission, possession) || !custody.deliverable(possession, player)
                || payout(mission, mission.getCreditsReward(), choice) == 0
                || REPORT.equals(choice) && !validReport(sector, id, possession, player)
                || pending(sector, id) || actor == null || !actor.isAlive() || actor.getBattle() != null) return false;
        var station = sector.getEntityById(CoopKallichoreAction.ACADEMY);
        var market = station == null ? null : station.getMarket();
        var importantPeople = sector.getImportantPeople();
        var officer = importantPeople == null ? null : importantPeople.getPerson(People.SEBESTYEN);
        if (market == null || market.getPrimaryEntity() != station || !CoopKallichoreAction.ACADEMY_MARKET.equals(market.getId())
                || officer == null || officer != mission.getPerson() || !People.SEBESTYEN.equals(officer.getId())
                || officer.getMarket() != market || officer.getFaction() == null
                || !Factions.INDEPENDENT.equals(officer.getFaction().getId())
                || officer.getMemoryWithoutUpdate() == null || !officer.getMemoryWithoutUpdate().getBoolean(RETURN)
                || !NativeCareerMissions.near(actor, station) || !docked.test(market.getId())) return false;
        var directory = market.getCommDirectory();
        var entry = directory == null ? null : directory.getEntryForPerson(officer);
        return entry != null && !entry.isHidden() && mission.getData(Stage.RETURN_TO_ACADEMY).important.stream()
                .anyMatch(marker -> marker.person == officer && RETURN.equals(marker.flag))
                && mission.getXPReward() == 0
                && mission.getRewardLimitPerson() == RepLevel.COOPERATIVE && mission.getRewardLimitFaction() == RepLevel.COOPERATIVE
                && mission.getRepRewardSuccessPerson() == RepRewards.VERY_HIGH && mission.getRepRewardSuccessFaction() == RepRewards.MEDIUM;
    }

    static boolean deliver(SectorAPI sector, GAProbePackage mission, CampaignFleetAPI actor, String id, String player,
                           String choice, Predicate<String> docked, ResearchCustody custody, CareerTransfers transfers) {
        if (!canDeliver(sector, mission, actor, id, player, choice, docked, custody)) return false;
        int base = mission.getCreditsReward();
        var operation = new Delivery(player, base, payout(mission, base, choice), choice).saved();
        deliveries(sector).put(id, operation);
        if (!custody.beginDelivery(id, player)) {
            deliveries(sector).remove(id, operation);
            return false;
        }
        advance(sector, mission, id, custody, transfers);
        return mission.getCurrentStage() == Stage.COMPLETED;
    }

    static void advance(SectorAPI sector, GAProbePackage mission, String id, ResearchCustody custody, CareerTransfers transfers) {
        CoopAcademyProbeEarly.advance(sector, mission, id, custody, transfers);
        CoopAcademyProbePather.advance(sector, mission, id, transfers);
        if (failed(sector, mission, id)) {
            var entry = custody.get(id);
            if (entry != null && entry.deliveryPending()) custody.rejectDelivery(id, entry.executor());
            pickups(sector).remove(id);
            deliveries(sector).remove(id);
            combatPickups(sector).remove(id);
            observations(sector).remove(id);
            traces(sector).remove(id);
            earlyFights(sector).remove(id);
            return;
        }
        advanceTrace(sector, mission, id);
        advanceScavengerCombat(sector, mission, id, custody);
        receive(sector, mission, id, custody);
        String raw = deliveries(sector).get(id);
        if (raw == null) {
            if (mission.isEnding() || mission.isEnded()) {
                observations(sector).remove(id);
                traces(sector).remove(id);
                earlyFights(sector).remove(id);
            }
            return;
        }
        if (!id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        var delivery = Delivery.parse(raw);
        var held = custody.get(id);
        if (held == null || !delivery.player().equals(held.executor())
                || !deliversPackage(delivery.choice()) && !REPORT.equals(delivery.choice())
                || REPORT.equals(delivery.choice()) && !validReport(sector, id, held, delivery.player())) return;
        if (!held.deliveryPending()
                && (!active(sector, mission, Stage.RETURN_TO_ACADEMY) || mission.getCreditsReward() != delivery.baseCredits()
                || !custody.beginDelivery(id, delivery.player()))) return;
        if (active(sector, mission, Stage.RETURN_TO_ACADEMY)) {
            if (payout(mission, delivery.baseCredits(), delivery.choice()) != delivery.credits()) return;
            mission.setCreditReward(0);
            mission.setRepRewardPerson(0f);
            mission.setRepRewardFaction(0f);
            sector.getMemoryWithoutUpdate().set(FINISHED, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        var result = mission.getResult();
        if (mission.getCurrentStage() != Stage.COMPLETED || result == null || !result.success || result.reward != 0
                || !(mission.isEnding() || mission.isEnded())) return;
        transfers.queue(new CareerTransfers.Effect(id + ".probe.credits", delivery.player(), "CREDITS", "", "", delivery.credits()));
        transfers.queue(new CareerTransfers.Effect(id + ".probe.sebestyen", delivery.player(), REPUTATION_EFFECT, People.SEBESTYEN, "", 1));
        transfers.queue(new CareerTransfers.Effect(id + ".probe.faction", delivery.player(), REPUTATION_EFFECT, Factions.INDEPENDENT, "", 1));
        custody.delivered(id);
        deliveries(sector).remove(id, raw);
        observations(sector).remove(id);
        traces(sector).remove(id);
    }

    static boolean failed(SectorAPI sector, GAProbePackage mission, String id) {
        var result = mission.getResult();
        return mission.getCurrentStage() == Stage.FAILED && result != null && !result.success
                && id.equals(NativeCareerMissions.savedIdentity(sector, mission));
    }

    private static boolean validReport(SectorAPI sector, String id, ResearchCustody.Entry held, String player) {
        return "HELD".equals(held.state()) && player.equals(held.holder()) && player.equals(observations(sector).get(id));
    }

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> memoryMap) {
        var sector = Global.getSector();
        var memory = sector == null ? null : sector.getMemoryWithoutUpdate();
        if (memory == null || !(memory.get(REFERENCE) instanceof GAProbePackage mission)) return false;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        return (id != null && pending(sector, id) || CoopAcademyResearchAuthority.blocksLocalOperation(sector, mission))
                && supported(mission);
    }
}
