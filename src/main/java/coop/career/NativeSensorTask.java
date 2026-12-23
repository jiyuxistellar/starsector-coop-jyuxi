package coop.career;

import java.util.Map;
import java.util.List;
import java.util.UUID;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.AnalyzeEntityMissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel.MissionResult;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel.MissionState;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopPersonalReputation;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.presence.CoopMissionResultAccess;

/** The original sector retains the one sensor contract and delegates its cargo-free assignment. */
public final class NativeSensorTask {
    static final String ACCEPT = "ACCEPT_NATIVE_SENSOR_TASK";
    static final String REPUTATION = "NATIVE_SENSOR_REP";
    private static final String OFFER = "SENSOR_OFFER_HANDOFF";
    private static final String WITHDRAW = "SENSOR_WITHDRAW_HANDOFF";
    private static final String TAKE = "SENSOR_TAKE_HANDOFF";
    private static final String RETURN = "SENSOR_RETURN_HANDOFF";
    private static final String RUN = "SENSOR_RUN_PACKAGE";
    private static final String REFERENCE = "$aem_eventRef";
    private static final String TARGET = "$aem_target";
    private static final String RECEIPT = "coop.sensor.delivery/";
    private static final String TIMEOUT = "TIMEOUT";
    private final SectorAPI sector;
    private final String host;
    private final Map<String, String> acceptedBy;
    private final Map<String, String> transfersByTask;
    private final CareerTransfers transfers;

    NativeSensorTask(SectorAPI sector, String host, CareerTransfers transfers) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        acceptedBy = CareerBoard.table(sector.getPersistentData(), "nativeSensorAcceptances");
        transfersByTask = journal(sector);
    }

    static boolean exact(Object intel) {
        return intel != null && intel.getClass() == AnalyzeEntityMissionIntel.class;
    }

    boolean canAccept(String player, CampaignFleetAPI fleet, AnalyzeEntityMissionIntel task, String id) {
        var prior = get(transfersByTask, id);
        if (prior != null && (prior.phase() != Phase.ACCEPTING || !player.equals(prior.player()))) return false;
        if (!exact(task) || !task.isPosted() || task.isEnding() || task.isEnded()
                || task.getPlayerVisibleTimestamp() == null || task.isHidden()) return false;
        var target = task.getEntity();
        if (target == null || !target.isAlive() || target.hasTag(Tags.NON_CLICKABLE)) return false;
        if (!host.equals(player)) {
            var terms = terms(task);
            if (fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null
                    || sector.getEntityById(target.getId()) != target || terms == null
                    || prior != null && !prior.terms().equals(terms)) return false;
        }
        var memory = target.getMemoryWithoutUpdate();
        return memory != null && !memory.contains(REFERENCE) && !memory.getBoolean(TARGET);
    }

    boolean accept(String player, CampaignFleetAPI fleet, AnalyzeEntityMissionIntel task, String identity) {
        var intel = sector.getIntelManager();
        if (intel == null || !intel.getIntel().contains(task) || !canAccept(player, fleet, task, identity)) return false;
        if (!host.equals(player) && !transfersByTask.containsKey(identity))
            save(identity, new Assignment(Phase.ACCEPTING, player, terms(task), UUID.randomUUID().toString()));
        // These are RC8 BaseMissionIntel's three acceptance operations in order.
        task.setImportant(true);
        task.setMissionState(MissionState.ACCEPTED);
        task.missionAccepted();
        return player.equals(observe(task, identity)) && player.equals(acceptedBy.get(identity));
    }

    String observe(AnalyzeEntityMissionIntel task, String identity) {
        var handoff = get(transfersByTask, identity);
        if (handoff != null && handoff.phase() == Phase.ACCEPTING && task.isAccepted()
                && marked(task) && handoff.terms().equals(terms(task))) {
            handoff = holdForGuest(identity, handoff.select(Phase.HELD, handoff.player()), task);
            acceptedBy.put(identity, handoff.player());
        }
        if (handoff == null && task.isAccepted() && marked(task)) acceptedBy.putIfAbsent(identity, host);
        return handoff == null ? acceptedBy.getOrDefault(identity, "") : handoff.player();
    }

    private enum Phase { ACCEPTING, LOCAL, OFFERED, HELD, RUNNING, COMPLETED, TIMING_OUT, EXPIRED, CLOSED }

    private record Terms(String target, String faction, int payment) {}

    private record Assignment(Phase phase, String player, Terms terms, String version, float duration) {
        Assignment(Phase phase, String player, Terms terms, String version) { this(phase, player, terms, version, 0f); }
        Assignment select(Phase next, String owner) { return new Assignment(next, owner, terms, UUID.randomUUID().toString(), duration); }
        Assignment duration(float days) { return new Assignment(phase, player, terms, version, days); }
        String encode() {
            return CoopNexCommandLedger.json(Map.of("phase", phase.name(), "player", player, "target", terms.target(),
                    "faction", terms.faction(), "payment", terms.payment(), "version", version, "duration", Float.toHexString(duration)));
        }
        static Assignment parse(String raw) {
            var row = CoopJson.parseObject(raw);
            return new Assignment(Phase.valueOf((String) row.get("phase")), (String) row.get("player"),
                    new Terms((String) row.get("target"), (String) row.get("faction"), ((Number) row.get("payment")).intValue()),
                    (String) row.get("version"), Float.parseFloat((String) row.getOrDefault("duration", "0")));
        }
    }

    private static Map<String, String> journal(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "nativeSensorHandoffs");
    }

    private static Assignment get(Map<String, String> saved, String id) {
        if (id == null) return null;
        var entry = saved.get(id);
        return entry == null ? null : Assignment.parse(entry);
    }

    private void save(String id, Assignment handoff) { transfersByTask.put(id, handoff.encode()); }

    private Terms terms(AnalyzeEntityMissionIntel task) {
        var target = task.getEntity();
        var faction = task.getFactionForUIColors();
        if (target == null || target.getId() == null || faction == null || faction.getId() == null
                || !validReputation(faction.getId(), "", 1) || sector.getFaction(faction.getId()) != faction) return null;
        int reward = CoopMissionResultAccess.explorationReward(task);
        return reward > 0 && reward <= 100_000_000 ? new Terms(target.getId(), faction.getId(), reward) : null;
    }

    private boolean ready(AnalyzeEntityMissionIntel task, Assignment assignment) {
        Float duration = task.getDuration();
        if (assignment != null && assignment.duration() > 0f) duration = assignment.duration();
        float elapsed = task.getElapsedDays();
        if (!task.isAccepted() || task.isEnding() || task.isEnded() || duration == null || !Float.isFinite(duration)
                || !Float.isFinite(elapsed) || elapsed < 0 || !(elapsed < duration)) return false;
        var target = task.getEntity();
        if (target == null || !target.isAlive() || target.hasTag(Tags.NON_CLICKABLE)
                || target.isDiscoverable() || sector.getEntityById(target.getId()) != target) return false;
        return marked(task);
    }

    private static boolean marked(AnalyzeEntityMissionIntel task) {
        var target = task.getEntity();
        var memory = target == null ? null : target.getMemoryWithoutUpdate();
        return memory != null && memory.get(REFERENCE) == task && memory.getBoolean(TARGET);
    }

    private static boolean safeToRun(AnalyzeEntityMissionIntel task, CampaignFleetAPI actor) {
        if (actor == null || !actor.isAlive() || actor.getBattle() != null
                || !NativeCareerMissions.near(actor, task.getEntity())) return false;
        for (var fleet : actor.getContainingLocation().getFleets()) {
            if (fleet == actor || fleet.getAI() == null || fleet.getFaction().isPlayerFaction() || fleet.isStationMode()
                    || !fleet.isHostileTo(actor) || fleet.getBattle() != null || Misc.isInsignificant(fleet)
                    || actor.getVisibilityLevelTo(fleet) == SectorEntityToken.VisibilityLevel.NONE
                    || fleet.getFleetData().getMembersListCopy().isEmpty()
                    || Misc.getDistance(actor.getLocation(), fleet.getLocation()) > 1500f) continue;
            if (fleet.getAI() instanceof ModularFleetAIAPI ai && ai.getTacticalModule() != null
                    && (ai.getTacticalModule().isFleeing() || ai.getTacticalModule().isMaintainingContact()
                    || ai.getTacticalModule().isStandingDown())) continue;
            return false;
        }
        return true;
    }

    List<CareerBoard.Choice> choices(AnalyzeEntityMissionIntel task, String id, String actor, CampaignFleetAPI fleet) {
        var original = acceptedBy.get(id);
        var handoff = get(transfersByTask, id);
        if (original == null || !ready(task, handoff)) return List.of();
        var terms = terms(task);
        if (terms == null) return List.of();
        if (handoff == null || handoff.phase() == Phase.LOCAL)
            return host.equals(actor) ? List.of(new CareerBoard.Choice(OFFER, "开放转交委托")) : List.of();
        if (!terms.equals(handoff.terms())) return List.of();
        if (handoff.phase() == Phase.OFFERED) {
            if (host.equals(actor)) return List.of(new CareerBoard.Choice(WITHDRAW, "撤回转交"));
            return fleet != null && fleet.isAlive() ? List.of(new CareerBoard.Choice(TAKE, "接手传感器委托")) : List.of();
        }
        if (handoff.phase() != Phase.HELD || !actor.equals(handoff.player())) return List.of();
        var release = new CareerBoard.Choice(RETURN, "交回原接取人");
        var run = new CareerBoard.Choice(RUN, "在任务目标运行传感器包");
        if (!host.equals(original)) return safeToRun(task, fleet) ? List.of(run) : List.of();
        return safeToRun(task, fleet) ? List.of(run, release) : List.of(release);
    }

    String version(String id) {
        var handoff = get(transfersByTask, id);
        return handoff == null ? "" : handoff.version();
    }

    String note(String id) {
        var handoff = get(transfersByTask, id);
        if (handoff == null) return "";
        return switch (handoff.phase()) {
            case LOCAL, CLOSED -> "";
            case ACCEPTING -> "原生接取已登记，等待任务目标确认";
            case OFFERED -> "原接取人已开放转交";
            case HELD -> "执行人负责运行原生传感器包" + daysRemaining(id, handoff);
            case RUNNING -> "原生交付已提交，等待核对";
            case TIMING_OUT, EXPIRED -> "原委托已超时，由实际执行人承担声望变动";
            case COMPLETED -> {
                String payment = transfers.status(id + ".sensor.payment");
                String rep = transfers.status(id + ".sensor.rep");
                if ("APPLIED".equals(payment) && "APPLIED".equals(rep)) yield "接手人的报酬已经到账";
                if ("REVIEW".equals(payment) || "REVIEW".equals(rep)
                        || "REFUSED".equals(payment) || "REFUSED".equals(rep)) yield "接手人的报酬待核对";
                yield "原生任务已完成，等待接手人报酬回执";
            }
        };
    }

    private String daysRemaining(String id, Assignment handoff) {
        var references = sector.getPersistentData().get(NativeCareerMissions.REFERENCES);
        if (handoff.duration() <= 0f || !(references instanceof Map<?, ?> missions)
                || !(missions.get(id) instanceof AnalyzeEntityMissionIntel mission)) return "";
        long days = (long) Math.ceil(Math.max(0f, handoff.duration() - mission.getElapsedDays()));
        return "，剩余 " + days + " 天";
    }

    boolean handles(String choice) {
        return List.of(OFFER, WITHDRAW, TAKE, RETURN, RUN).contains(choice);
    }

    String execute(AnalyzeEntityMissionIntel task, String id, String actor, CampaignFleetAPI fleet, String choice) {
        if (choices(task, id, actor, fleet).stream().noneMatch(option -> option.id().equals(choice)))
            return "委托归属、期限或目标条件已变化";
        var handoff = get(transfersByTask, id);
        switch (choice) {
            case OFFER -> save(id, new Assignment(Phase.OFFERED, host, terms(task), UUID.randomUUID().toString()));
            case TAKE -> holdForGuest(id, handoff.select(Phase.HELD, actor), task);
            case WITHDRAW -> save(id, handoff.select(Phase.LOCAL, host));
            case RETURN -> {
                if (handoff.duration() > 0f) task.setDuration(handoff.duration());
                save(id, handoff.select(Phase.LOCAL, host).duration(0f));
            }
            case RUN -> {
                save(id, handoff.select(Phase.RUNNING, actor));
                advance(task, id);
            }
            default -> throw new IllegalArgumentException("Unknown sensor task choice");
        }
        return "已登记原生委托操作";
    }

    void advance(AnalyzeEntityMissionIntel task, String id) {
        var handoff = get(transfersByTask, id);
        if (handoff != null && handoff.phase() == Phase.ACCEPTING && task.isAccepted() && !marked(task)
                && id.equals(NativeCareerMissions.savedIdentity(sector, task)) && handoff.terms().equals(terms(task))) {
            var target = task.getEntity();
            var memory = target.getMemoryWithoutUpdate();
            Float duration = task.getDuration();
            if (duration != null && task.getElapsedDays() < duration && !task.isEnding() && !task.isEnded()
                    && sector.getEntityById(target.getId()) == target && memory != null
                    && (!memory.contains(REFERENCE) || memory.get(REFERENCE) == task)) task.missionAccepted();
        }
        if (handoff != null && handoff.phase() == Phase.HELD && task.isAccepted()
                && id.equals(NativeCareerMissions.savedIdentity(sector, task)) && handoff.terms().equals(terms(task))) {
            if (task.getDuration() != null) handoff = holdForGuest(id, handoff, task);
            if (handoff.duration() > 0f && task.getElapsedDays() >= handoff.duration()) {
                handoff = handoff.select(Phase.TIMING_OUT, handoff.player());
                save(id, handoff);
            }
        }
        if (handoff != null && handoff.phase() == Phase.TIMING_OUT) {
            expire(task, id, handoff);
            return;
        }
        if (handoff != null && handoff.phase() != Phase.CLOSED && handoff.phase() != Phase.COMPLETED
                && handoff.phase() != Phase.EXPIRED
                && (task.isFailed() || task.isCancelled() || task.isAbandoned()
                || task.isCompleted() && handoff.phase() == Phase.OFFERED)) {
            save(id, handoff.select(Phase.CLOSED, handoff.player()));
            return;
        }
        if (handoff == null || handoff.phase() != Phase.RUNNING || !id.equals(NativeCareerMissions.savedIdentity(sector, task))
                || !handoff.terms().equals(terms(task))) return;
        int payment = handoff.terms().payment();
        if (ready(task, handoff)) {
            var result = new MissionResult(payment, null);
            result.custom = RECEIPT + id;
            task.setMissionResult(result);
            task.setMissionState(MissionState.COMPLETED);
        }
        if (!task.isCompleted() || task.getMissionResult() == null || task.getMissionResult().payment != payment
                || !(RECEIPT + id).equals(task.getMissionResult().custom)) return;
        var memory = task.getEntity().getMemoryWithoutUpdate();
        if (memory == null || (memory.contains(REFERENCE) && memory.get(REFERENCE) != task)) return;
        if (memory.get(REFERENCE) == task || !task.isEnding() && !task.isEnded()) task.endMission();
        if (memory.get(REFERENCE) == task || memory.getBoolean(TARGET) || !(task.isEnding() || task.isEnded())) return;
        transfers.queue(new CareerTransfers.Effect(id + ".sensor.payment", handoff.player(), "CREDITS", "", "", payment));
        transfers.queue(new CareerTransfers.Effect(id + ".sensor.rep", handoff.player(), REPUTATION, handoff.terms().faction(), "", 1));
        save(id, handoff.select(Phase.COMPLETED, handoff.player()));
    }

    private Assignment holdForGuest(String id, Assignment handoff, AnalyzeEntityMissionIntel task) {
        Float stockDuration = task.getDuration();
        if (handoff.duration() <= 0f && stockDuration != null && Float.isFinite(stockDuration)) handoff = handoff.duration(stockDuration);
        save(id, handoff);
        // RC8 advances elapsed days with no duration. Its stock timeout would otherwise penalize the host.
        if (handoff.duration() > 0f && stockDuration != null) task.setDuration(null);
        return handoff;
    }

    private void expire(AnalyzeEntityMissionIntel task, String id, Assignment handoff) {
        if (!id.equals(NativeCareerMissions.savedIdentity(sector, task)) || !handoff.terms().equals(terms(task))) return;
        String proof = RECEIPT + id + "/timeout";
        if (task.isAccepted()) {
            var result = new MissionResult();
            result.custom = proof;
            task.setMissionResult(result);
            task.setMissionState(MissionState.FAILED);
        }
        if (!task.isFailed() || task.getMissionResult() == null || !proof.equals(task.getMissionResult().custom)) return;
        var memory = task.getEntity().getMemoryWithoutUpdate();
        if (memory == null) return;
        if (memory.contains(REFERENCE) && memory.get(REFERENCE) != task) {
            if (!task.isEnding() && !task.isEnded()) task.endAfterDelay();
        } else if (memory.get(REFERENCE) == task || !task.isEnding() && !task.isEnded()) task.endMission();
        transfers.queue(new CareerTransfers.Effect(id + ".sensor.timeout", handoff.player(), REPUTATION, handoff.terms().faction(), TIMEOUT, 1));
        save(id, handoff.select(Phase.EXPIRED, handoff.player()));
    }

    public static boolean blocksStock(SectorAPI sector, SectorEntityToken target) {
        if (sector == null || target == null || sector.getPersistentData() == null || target.getMemoryWithoutUpdate() == null
                || !(target.getMemoryWithoutUpdate().get(REFERENCE) instanceof AnalyzeEntityMissionIntel task)
                || !exact(task) || task.getEntity() != target) return false;
        var handoff = get(journal(sector), NativeCareerMissions.savedIdentity(sector, task));
        return handoff != null && handoff.phase() != Phase.LOCAL && handoff.phase() != Phase.OFFERED;
    }

    public static boolean routedPayout(SectorAPI sector, AnalyzeEntityMissionIntel task) {
        if (!exact(task) || !task.isCompleted() || sector == null || sector.getPersistentData() == null
                || task.getMissionResult() == null || !(task.getMissionResult().custom instanceof String key)
                || !key.startsWith(RECEIPT)) return false;
        var handoff = get(journal(sector), key.substring(RECEIPT.length()));
        return handoff != null && (handoff.phase() == Phase.RUNNING || handoff.phase() == Phase.COMPLETED)
                && task.getEntity() != null && handoff.terms().target().equals(task.getEntity().getId())
                && handoff.terms().payment() == task.getMissionResult().payment;
    }

    static boolean validReputation(String faction, String payload, int quantity) {
        return faction.matches("[\\w.-]{1,150}") && (payload.isEmpty() || TIMEOUT.equals(payload)) && quantity == 1;
    }

    static String applyReputation(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet || sector.getFaction(effect.item()) == null) return "WAIT";
        var raw = receipts.get(effect.id());
        if (raw != null) {
            var receipt = CoopJson.parseObject(raw);
            return hash.equals(receipt.get("hash")) && "APPLIED".equals(receipt.get("state")) ? "APPLIED" : "REVIEW";
        }
        boolean expired = TIMEOUT.equals(effect.payload());
        return CoopPersonalReputation.applyFaction(sector, effect.player(), effect.id(), hash, effect.item(),
                expired ? -RepRewards.TINY : RepRewards.HIGH, expired ? RepLevel.INHOSPITABLE : RepLevel.WELCOMING);
    }
}
