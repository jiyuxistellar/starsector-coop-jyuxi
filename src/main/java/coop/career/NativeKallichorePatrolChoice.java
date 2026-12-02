package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore.Stage;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleBridge;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;

import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Actor-owned stock Kallichore patrol bluff, with separate private and sector effects. */
public final class NativeKallichorePatrolChoice {
    static final String KIND = "KALLICHORE_PATROL_LIE";
    private static final String PREFIX = KIND + ":";
    private static final String FEE = "gaKA_patrolLie";
    private static final String FLAG = "$gaKAbluffedViaOrcusRao";
    private static final String PATROL = "$gaKA_patrol";
    private static final String DEPARTED = "$coopKallichoreStockBluffDeparted";
    private static final String TABLE = "kallichorePatrolChoices";
    private static final int MAX_ATTEMPTS = 64;

    private enum Phase { FEE, RETREAT, FLAG, REFUND, REVIEW }

    private record Attempt(String token, String mission, String actor, String target, Phase phase) {
        Attempt with(Phase state) { return new Attempt(token, mission, actor, target, state); }
        CareerTransfers.Effect fee() { return new CareerTransfers.Effect(token + ".fee", actor, KIND, FEE, target, -1); }
        CareerTransfers.Effect flag() { return new CareerTransfers.Effect(token + ".flag", actor, KIND, FLAG, "", 1); }
        CareerTransfers.Effect refund() { return new CareerTransfers.Effect(token + ".refund", actor, "STORY", "", "", 1); }
        String encode() { return json(Map.of("token", token, "mission", mission, "actor", actor, "target", target, "phase", phase.name())); }
    }

    private NativeKallichorePatrolChoice() {}

    private static Map<String, String> journal(SectorAPI sector) { return CareerBoard.table(sector.getPersistentData(), TABLE); }

    private static Attempt decode(String raw) {
        var row = CoopJson.parseObject(raw);
        return new Attempt((String) row.get("token"), (String) row.get("mission"), (String) row.get("actor"),
                (String) row.get("target"), Phase.valueOf((String) row.get("phase")));
    }

    public static boolean holds(SectorAPI sector, String fleetId) {
        if (sector == null || fleetId == null || fleetId.isBlank() || sector.getPersistentData() == null) return false;
        if (!(sector.getPersistentData().get("coop.career." + TABLE + ".v1") instanceof Map<?, ?> rows)
                || !(rows.get(fleetId) instanceof String raw)) return false;
        Phase phase = decode(raw).phase();
        return phase == Phase.FEE || phase == Phase.RETREAT;
    }

    static boolean pending(SectorAPI sector, String mission) {
        return journal(sector).values().stream().map(NativeKallichorePatrolChoice::decode)
                .anyMatch(attempt -> attempt.mission().equals(mission) && attempt.phase() != Phase.REVIEW);
    }

    static String note(SectorAPI sector, String mission, String actor) {
        return journal(sector).values().stream().map(NativeKallichorePatrolChoice::decode)
                .filter(attempt -> attempt.mission().equals(mission) && attempt.actor().equals(actor)).map(attempt -> switch (attempt.phase()) {
                    case FEE, RETREAT, FLAG -> "等待巡逻队和本人剧情点回执";
                    case REFUND -> "等待本人剧情点退回";
                    case REVIEW -> "巡逻队交涉待核对";
                }).findFirst().orElse("");
    }

    private static boolean active(SectorAPI sector, GAKallichore mission) {
        var global = sector.getMemoryWithoutUpdate();
        return global != null && global.get("$gaKA_ref") == mission && !mission.isEnding() && !mission.isEnded()
                && mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY;
    }

    private static boolean usable(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isInHyperspaceTransition()
                && fleet.getBattle() == null && fleet.getMemoryWithoutUpdate() != null;
    }

    private static boolean bound(CampaignFleetAPI fleet, String actor) {
        var memory = fleet.getMemoryWithoutUpdate();
        return memory != null && memory.getBoolean(PATROL) && actor.equals(memory.get(CoopKallichorePatrol.OWNER));
    }

    static String choice(SectorAPI sector, GAKallichore mission, CampaignFleetAPI actorFleet, String actor) {
        if (!active(sector, mission) || !usable(actorFleet) || journal(sector).size() >= MAX_ATTEMPTS) return null;
        for (var important : mission.getData(Stage.RETURN_TO_ACADEMY).important) {
            if (!(important.entity instanceof CampaignFleetAPI patrol) || !usable(patrol) || !bound(patrol, actor)
                    || patrol.getId() == null || patrol.getId().isBlank() || patrol.getId().length() > 130
                    || journal(sector).containsKey(patrol.getId()) || !NativeCareerMissions.near(actorFleet, patrol)) continue;
            var assignment = patrol.getCurrentAssignment();
            if (assignment == null || assignment.getAssignment() != FleetAssignment.INTERCEPT
                    || assignment.getTarget() != actorFleet || Misc.isFleetReturningToDespawn(patrol)) continue;
            var bridge = CoopBattleBridge.active();
            if (bridge != null && bridge.holdsEncounterTarget(patrol)) continue;
            return PREFIX + patrol.getId();
        }
        return null;
    }

    static boolean isChoice(String choice) { return choice.startsWith(PREFIX); }

    static boolean begin(SectorAPI sector, GAKallichore mission, String missionId, CampaignFleetAPI actorFleet, String actor,
                         String option, CareerTransfers transfers) {
        if (!option.equals(choice(sector, mission, actorFleet, actor))) return false;
        String target = option.substring(PREFIX.length());
        var attempt = new Attempt("kallichore-patrol." + UUID.randomUUID(), missionId, actor, target, Phase.FEE);
        journal(sector).put(target, attempt.encode());
        transfers.queue(attempt.fee());
        return true;
    }

    static void advance(SectorAPI sector, GAKallichore mission, String missionId, CareerTransfers transfers) {
        for (var raw : java.util.List.copyOf(journal(sector).values())) {
            var attempt = decode(raw);
            if (attempt.mission().equals(missionId)) advance(sector, mission, attempt, transfers);
        }
    }

    private static void advance(SectorAPI sector, GAKallichore mission, Attempt attempt, CareerTransfers transfers) {
        var rows = journal(sector);
        String targetId = attempt.target();
        var fleet = exactPatrol(mission, attempt);
        if (attempt.phase() == Phase.FEE) {
            switch (transfers.status(attempt.fee().id())) {
                case "PENDING" -> { transfers.queue(attempt.fee()); return; }
                case "REFUSED" -> { rows.remove(targetId); return; }
                case "APPLIED" -> {
                    Phase next = active(sector, mission) && usable(fleet) && !Misc.isFleetReturningToDespawn(fleet)
                            ? Phase.RETREAT : Phase.REFUND;
                    attempt = attempt.with(next);
                    rows.put(targetId, attempt.encode());
                }
                default -> { rows.put(targetId, attempt.with(Phase.REVIEW).encode()); return; }
            }
        }
        if (attempt.phase() == Phase.RETREAT) {
            if (!usable(fleet) || !active(sector, mission)) {
                rows.put(targetId, attempt.with(Phase.REVIEW).encode());
                return;
            }
            var memory = fleet.getMemoryWithoutUpdate();
            if (!attempt.token().equals(memory.get(DEPARTED))) {
                retire(fleet);
                if (!Misc.isFleetReturningToDespawn(fleet)
                        || Misc.flagHasReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "gaKA")
                        || Misc.flagHasReason(memory, MemFlags.ENTITY_MISSION_IMPORTANT, "gaKA")) return;
                memory.set(DEPARTED, attempt.token());
                if (!attempt.token().equals(memory.get(DEPARTED))) return;
            }
            attempt = attempt.with(Phase.FLAG);
            rows.put(targetId, attempt.encode());
        }
        if (attempt.phase() == Phase.FLAG) finish(rows, attempt, attempt.flag(), transfers);
        if (attempt.phase() == Phase.REFUND) finish(rows, attempt, attempt.refund(), transfers);
    }

    private static CampaignFleetAPI exactPatrol(GAKallichore mission, Attempt attempt) {
        CampaignFleetAPI exact = null;
        for (var important : mission.getData(Stage.RETURN_TO_ACADEMY).important) {
            if (!(important.entity instanceof CampaignFleetAPI fleet) || !attempt.target().equals(fleet.getId())
                    || !bound(fleet, attempt.actor())) continue;
            if (exact != null && exact != fleet) return null;
            exact = fleet;
        }
        return exact;
    }

    private static void finish(Map<String, String> rows, Attempt attempt, CareerTransfers.Effect effect, CareerTransfers transfers) {
        switch (transfers.status(effect.id())) {
            case "PENDING" -> transfers.queue(effect);
            case "APPLIED" -> rows.remove(attempt.target());
            default -> rows.put(attempt.target(), attempt.with(Phase.REVIEW).encode());
        }
    }

    private static void retire(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "gaKA", false, 0f);
        if (fleet.getAI() != null) fleet.getAI().setActionTextOverride(null);
        if (fleet.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().forceTargetReEval();
        Misc.giveStandardReturnToSourceAssignments(fleet, true);
        Misc.makeUnimportant(fleet, "gaKA");
    }

    static boolean valid(String item, String payload, int quantity) {
        return FEE.equals(item) && !payload.isBlank() && payload.length() <= 130 && quantity == -1
                || FLAG.equals(item) && payload.isEmpty() && quantity == 1;
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI localFleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || localFleet == null || sector.getPlayerFleet() != localFleet) return "WAIT";
        String existing = receipts.get(effect.id());
        var saved = existing == null ? null : CoopJson.parseObject(existing);
        if (saved != null) {
            if (!hash.equals(saved.get("hash"))) return "REVIEW";
            if (!"APPLYING".equals(saved.get("state"))) return (String) saved.get("state");
        }
        if (FLAG.equals(effect.item())) {
            var memory = sector.getPlayerMemoryWithoutUpdate();
            if (memory == null) return "WAIT";
            memory.set(FLAG, true);
            return memory.getBoolean(FLAG) ? save(receipts, effect.id(), hash, "APPLIED") : "REVIEW";
        }
        var stats = sector.getPlayerStats();
        if (stats == null || !stats.isPlayerStats()) return "WAIT";
        if (saved != null) {
            if (stats.getStoryPoints() != ((Number) saved.get("after")).intValue()) return "REVIEW";
            return save(receipts, effect.id(), hash, "APPLIED");
        }
        if (!localContact(localFleet, effect.payload()) || stats.getStoryPoints() < 1) {
            return save(receipts, effect.id(), hash, "REFUSED");
        }
        var settings = Global.getSettings();
        if (settings == null) return "WAIT";
        if (Float.compare(settings.getBonusXP(FEE), 0f) != 0) return save(receipts, effect.id(), hash, "REFUSED");
        int after = stats.getStoryPoints() - 1;
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLYING", "after", after)));
        stats.spendStoryPoints(1, false, null, false, 0f, "说服霸主巡逻队相信自己未参与技术部入侵");
        return stats.getStoryPoints() == after ? save(receipts, effect.id(), hash, "APPLIED") : "REVIEW";
    }

    private static boolean localContact(CampaignFleetAPI actor, String target) {
        if (!usable(actor) || actor.getContainingLocation() == null) return false;
        var ui = Global.getSector().getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        if (dialog != null) return dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet && localTarget(actor, fleet, target);
        return actor.getContainingLocation().getFleets().stream().filter(fleet -> localTarget(actor, fleet, target)).limit(2).count() == 1;
    }

    private static boolean localTarget(CampaignFleetAPI actor, CampaignFleetAPI fleet, String id) {
        return fleet != actor && usable(fleet) && fleet.isVisibleToPlayerFleet()
                && id.equals(fleet.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG)) && NativeCareerMissions.near(actor, fleet);
    }

    private static String save(Map<String, String> receipts, String id, String hash, String state) {
        receipts.put(id, json(Map.of("hash", hash, "state", state)));
        return state;
    }
}
