package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import coop.combat.CoopBattleBridge;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;

import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Authorizes the stock one-point confrontation before the player looks inside the probe. */
final class CoopAcademyProbeEarly {
    static final String KIND = "ACADEMY_PROBE_EARLY_STORY";
    private static final String OPTION = "gaProbe_confront";
    private static final String CHOICE = "CONFRONT_PROBE_SCAVENGER:";

    private enum Phase { FEE, HANDOVER, REVIEW }

    private record Attempt(String token, String owner, String fleet, Phase phase) {
        CareerTransfers.Effect fee() { return new CareerTransfers.Effect(token + ".fee", owner, KIND, OPTION, fleet, -1); }
        Attempt with(Phase next) { return new Attempt(token, owner, fleet, next); }
        String saved() { return json(Map.of("token", token, "owner", owner, "fleet", fleet, "phase", phase.name())); }
    }

    private static Map<String, String> attempts(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "academyProbeEarlyScavenger");
    }

    private static Attempt attempt(SectorAPI sector, String id) {
        String raw = attempts(sector).get(id);
        if (raw == null) return null;
        var row = CoopJson.parseObject(raw);
        return new Attempt((String) row.get("token"), (String) row.get("owner"), (String) row.get("fleet"),
                Phase.valueOf((String) row.get("phase")));
    }

    static boolean isChoice(String choice) { return choice.startsWith(CHOICE); }

    static boolean pending(SectorAPI sector, String id) {
        var attempt = attempt(sector, id);
        return attempt != null && attempt.phase() != Phase.REVIEW;
    }

    static String note(SectorAPI sector, String id, String player) {
        var attempt = attempt(sector, id);
        if (attempt == null || !player.equals(attempt.owner())) return "";
        return attempt.phase() == Phase.REVIEW ? "拾荒者交涉与本人剧情点回执待核对" : "等待本人剧情点及原生拾荒者交接";
    }

    static String choice(SectorAPI sector, GAProbePackage mission, String id, String player, CampaignFleetAPI actor,
                         ResearchCustody.Entry entry) {
        if (actor == null || !actor.isAlive() || actor.isDespawning() || actor.getBattle() != null
                || entry == null || !"BEFORE".equals(entry.state())
                || !player.equals(CareerBoard.table(sector.getPersistentData(), "owners").get(id))
                || attempts(sector).containsKey(id) || attempts(sector).size() >= 4096
                || CoopAcademyProbe.pending(sector, id) || CoopAcademyProbe.traceLocked(sector, mission, id)
                || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return "";
        var target = CoopAcademyProbe.earlyScavenger(sector, mission);
        if (target == null || CoopAcademyProbe.alreadyGavePackage(target) || target.isHostileTo(actor) || !valid(OPTION, target.getId(), -1)
                || !NativeCareerMissions.near(actor, target)) return "";
        var bridge = CoopBattleBridge.active();
        if (bridge != null && bridge.holdsEncounterTarget(target)) return "";
        return CHOICE + target.getId();
    }

    static boolean begin(SectorAPI sector, GAProbePackage mission, String id, String player, CampaignFleetAPI actor,
                         String option, ResearchCustody custody, CareerTransfers transfers) {
        if (!isChoice(option) || !option.equals(choice(sector, mission, id, player, actor, custody.get(id)))) return false;
        var target = option.substring(CHOICE.length());
        var attempt = new Attempt("academy-probe-story." + UUID.randomUUID(), player, target, Phase.FEE);
        attempts(sector).put(id, attempt.saved());
        transfers.queue(attempt.fee());
        return true;
    }

    static void advance(SectorAPI sector, GAProbePackage mission, String id, ResearchCustody custody, CareerTransfers transfers) {
        var attempt = attempt(sector, id);
        if (attempt == null || attempt.phase() == Phase.REVIEW) return;
        var journal = attempts(sector);
        if (attempt.phase() == Phase.FEE) {
            switch (transfers.status(attempt.fee().id())) {
                case "PENDING" -> { transfers.queue(attempt.fee()); return; }
                case "REFUSED" -> { journal.remove(id); return; }
                case "APPLIED" -> {
                    var target = CoopAcademyProbe.earlyScavenger(sector, mission);
                    Phase next = attempt.owner().equals(CareerBoard.table(sector.getPersistentData(), "owners").get(id))
                            && target != null && !CoopAcademyProbe.alreadyGavePackage(target)
                            && attempt.fleet().equals(target.getId()) ? Phase.HANDOVER : Phase.REVIEW;
                    attempt = attempt.with(next);
                    journal.put(id, attempt.saved());
                    if (next == Phase.REVIEW) return;
                }
                default -> { journal.put(id, attempt.with(Phase.REVIEW).saved()); return; }
            }
        }
        if (CoopAcademyProbe.completeEarlyPickup(sector, mission, id, attempt.owner(), attempt.fleet(), custody)) journal.remove(id);
    }

    static boolean valid(String item, String payload, int quantity) {
        return OPTION.equals(item) && payload != null && !payload.isBlank() && payload.length() <= 120 && quantity == -1;
    }

    static String applyFee(CareerTransfers.Effect effect, String hash, CampaignFleetAPI actor, Map<String, String> receipts) {
        return CoopZigguratBlackmail.spendStockStoryPoint(effect, hash, actor, receipts,
                fleet -> localContact(fleet, effect.payload()), "向拾荒者追索学院探测器的仪器包");
    }

    static boolean localContact(CampaignFleetAPI actor, String id) {
        if (!actor.isAlive() || actor.isDespawning() || actor.getBattle() != null || actor.getContainingLocation() == null) return false;
        var ui = Global.getSector().getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        if (dialog != null) return dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet && target(actor, fleet, id);
        return actor.getContainingLocation().getFleets().stream().filter(fleet -> target(actor, fleet, id)).limit(2).count() == 1;
    }

    private static boolean target(CampaignFleetAPI actor, CampaignFleetAPI fleet, String id) {
        var memory = fleet.getMemoryWithoutUpdate();
        return fleet != actor && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null
                && fleet.isVisibleToPlayerFleet() && memory != null && id.equals(memory.get(CoopMirrorTags.NPC_MIRROR_TAG))
                && NativeCareerMissions.near(actor, fleet);
    }
}
