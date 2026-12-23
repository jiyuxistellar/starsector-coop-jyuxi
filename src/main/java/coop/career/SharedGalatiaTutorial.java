package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.JumpPointInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.tutorial.GalatianAcademyStipend;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel.TutorialMissionStage;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopPersonalReputation;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.newgame.CoopOpeningTutorial;
import coop.rewards.CoopSharedRewardService;
import coop.save.CoopGuestFleetImage;
import coop.save.CoopGuestSnapshotStore;
import coop.seed.CoopWorldIdentityRegistry;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Coordinates the original Galatia mission while each player keeps their own fleet and cargo. */
final class SharedGalatiaTutorial {
    static final String CARD = "galatia.shared";
    static final String STATE = "GALATIA_SHARED_STATE";
    static final String FITTING = "GALATIA_FITTING";
    static final String CORE_STANDING = "GALATIA_CORE_STANDING";
    static final String DEBRIEF_STANDING = "GALATIA_DEBRIEF_STANDING";
    private static final String ALPHA = "galatia_jump_point_alpha", FRINGE = "galatia_jump_point_fringe";
    private static final String PROBE_ID = "galatia_probe";
    private static final String CORE_COMMANDER = "coop.galatia.coreCommander.v1";
    private static final String REPORT = "DELIVER_REPORT";
    private static final String STIPEND_FLAG = "$playerReceivingGAStipend";
    private static final VarHandle STAGE = field("stage", TutorialMissionStage.class);
    private static final VarHandle RECOVERY_BASELINE = field("preRecoverFleetSize", int.class);
    private static final VarHandle DATA_CONTACT = field("dataContact", PersonAPI.class);
    private static final VarHandle PROBE = field("probe", SectorEntityToken.class);
    private static final MethodHandle UPDATE = stageUpdater();

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final String host;
    private final Map<String, String> saved;
    private TutorialMissionIntel detached;

    SharedGalatiaTutorial(SectorAPI sector, String host, CareerTransfers transfers) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        saved = CareerBoard.table(sector.getPersistentData(), "sharedGalatia");
    }

    private SectorEntityToken site(String id) {
        var system = sector.getStarSystem("galatia");
        return system == null ? null : system.getEntityById(id);
    }

    private TutorialMissionIntel original() { return CoopOpeningTutorial.originalMission(sector); }

    private static TutorialMissionStage stage(TutorialMissionIntel mission) {
        return mission == null ? null : (TutorialMissionStage) STAGE.get(mission);
    }

    private static boolean early(TutorialMissionStage stage) {
        return stage != null && stage.ordinal() < TutorialMissionStage.DELIVER_REPORT.ordinal();
    }

    private boolean near(CampaignFleetAPI fleet, String id) {
        return NativeCareerMissions.near(fleet, site(id));
    }

    CareerBoard.Card card(String actor) {
        if (host.equals(actor)) return null;
        var mission = original();
        var phase = stage(mission);
        var fleet = CoopGuestMirrorHandle.current(actor);
        if (!early(phase) || fleet == null || fleet.getBattle() != null || !fleet.isAlive()) return null;
        var choices = new ArrayList<CareerBoard.Choice>();
        boolean ancyra = near(fleet, "ancyra");
        switch (phase) {
            case INIT -> { if (ancyra) choices.add(new CareerBoard.Choice("BRIEFING", "与安塞拉指挥官接头")); }
            case GO_GET_DATA -> {
                if (near(fleet, "derinkuyu_station") && !fleet.isTransponderOn())
                    choices.add(new CareerBoard.Choice("DATA", "向采矿站联络人取得资料"));
            }
            case GOT_DATA -> { if (ancyra) choices.add(new CareerBoard.Choice("PROBE_ORDER", "带资料返回安塞拉，接下探测器调查")); }
            case GO_GET_AI_CORE -> {
                if (canRegisterCore(actor, fleet, mission)) choices.add(new CareerBoard.Choice("CORE", "登记从探测器取得的伽马核心"));
            }
            case GOT_AI_CORE -> {
                if (ancyra && canTurnInCore(actor, mission)) {
                    var order = coreDebit(actor);
                    if (order == null) choices.add(new CareerBoard.Choice("RECOVERY_ORDER", "交回伽马核心，领取报酬与拖船"));
                    else if ("REVIEW".equals(transfers.status(order.id()))) choices.add(new CareerBoard.Choice("RECHECK_CORE", "复核本人交回伽马核心的回执"));
                }
            }
            case GO_RECOVER_SHIPS -> {
                if (recovered(actor, fleet)) choices.add(new CareerBoard.Choice("RECOVERED", "登记本人已回收的两艘舰船"));
            }
            case RECOVERED_SHIPS -> { if (ancyra) choices.add(new CareerBoard.Choice("STABILIZE_ORDER", "回安塞拉取得跳跃点稳定程序")); }
            case GO_STABILIZE, STABILIZED -> {
                if (stabilizable(fleet, ALPHA)) choices.add(new CareerBoard.Choice("ALPHA", "启动阿尔法跳跃点的稳定程序"));
                if (stabilizable(fleet, FRINGE)) choices.add(new CareerBoard.Choice("FRINGE", "启动外围跳跃点的稳定程序"));
                String opener = saved.get("openingOrder");
                if (phase == TutorialMissionStage.STABILIZED && ancyra && (opener == null || actor.equals(opener)))
                    choices.add(new CareerBoard.Choice("OPEN_ROUTE", "回安塞拉复命并开放加拉提亚航道"));
            }
            default -> { }
        }
        String description = switch (phase) {
            case INIT, GOT_DATA, GOT_AI_CORE, RECOVERED_SHIPS, STABILIZED -> "安塞拉指挥官";
            case GO_GET_DATA -> "关闭应答器，前往德林库尤采矿站";
            case GO_GET_AI_CORE -> "搜寻庞图斯附近的原探测器";
            case GO_RECOVER_SHIPS -> "在特特拉附近回收两艘舰船";
            case GO_STABILIZE -> "在原跳跃点启动稳定程序";
            default -> phase.name();
        };
        return CareerBoard.Card.of(CARD, 1, "加拉提亚 · 联合教程", description, actor, "galatia", phase.name(), phase.name(), choices);
    }

    String execute(String actor, CareerBoard.Card card, String action) {
        var current = card(actor);
        if (current == null || !current.revision().equals(card.revision())
                || current.choices().stream().noneMatch(choice -> choice.id().equals(action))) return "原教程阶段或本人位置已变化";
        var mission = original();
        switch (action) {
            case "BRIEFING" -> nativeAction(mission, "startGetData");
            case "DATA" -> nativeAction(mission, "endGetData");
            case "PROBE_ORDER" -> {
                nativeAction(mission, "goSalvage");
                sector.getCharacterData().addAbility(Abilities.SENSOR_BURST);
            }
            case "CORE" -> {
                var probe = probe(mission);
                saved.put("coreOwner", actor);
                Misc.makeImportant(mission.getMainContact(), TutorialMissionIntel.REASON);
                Misc.makeUnimportant(probe, TutorialMissionIntel.REASON);
                if (probe.isAlive()) Misc.fadeAndExpire(probe);
                update(mission, TutorialMissionStage.GOT_AI_CORE);
            }
            case "RECOVERY_ORDER" -> {
                saved.put("coreOwner", actor);
                saved.put("coreOrder", UUID.randomUUID().toString());
                transfers.queue(coreDebit(actor));
            }
            case "RECHECK_CORE" -> {
                if (!transfers.recheck(coreDebit(actor))) return "原核心交付回执已变化";
            }
            case "RECOVERED" -> {
                Misc.makeImportant(mission.getMainContact(), TutorialMissionIntel.REASON);
                Misc.makeUnimportant(site("tetra"), TutorialMissionIntel.REASON);
                update(mission, TutorialMissionStage.RECOVERED_SHIPS);
            }
            case "STABILIZE_ORDER" -> orderStabilization(actor, mission);
            case "ALPHA", "FRINGE" -> {
                var memory = site("ALPHA".equals(action) ? ALPHA : FRINGE).getMemoryWithoutUpdate();
                memory.unset(JumpPointInteractionDialogPluginImpl.CAN_STABILIZE);
                memory.expire(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY, 1f);
            }
            case "OPEN_ROUTE" -> openRoute(actor, mission);
            default -> { return "此教程选项已变化"; }
        }
        return "已提交本人完成的教程步骤";
    }

    private boolean hasCore(String actor) {
        var snapshot = CoopGuestSnapshotStore.latest(actor);
        return snapshot != null && snapshot.getCargo().stream().anyMatch(row -> "RESOURCES".equals(row.getType())
                && Commodities.GAMMA_CORE.equals(row.getId()) && row.getQuantity() >= 1);
    }

    private SectorEntityToken probe(TutorialMissionIntel mission) {
        if (mission == null) return null;
        var pinned = (SectorEntityToken) PROBE.get(mission);
        return pinned == null ? site(PROBE_ID) : pinned;
    }

    static boolean isOriginalProbe(SectorAPI sector, SectorEntityToken target) {
        if (target == null || !PROBE_ID.equals(target.getId())) return false;
        var mission = CoopOpeningTutorial.originalMission(sector);
        var system = mission == null ? null : sector.getStarSystem("galatia");
        if (system == null || system.getEntityById(PROBE_ID) != target) return false;
        var pinned = (SectorEntityToken) PROBE.get(mission);
        return (pinned == null || pinned == target) && target.getContainingLocation() == system;
    }

    private Map<String, Object> probeOperation(TutorialMissionIntel mission) {
        return SharedWreckSalvage.operation(sector, CoopWorldIdentityRegistry.entityKey(probe(mission)));
    }

    private boolean canRegisterCore(String actor, CampaignFleetAPI fleet, TutorialMissionIntel mission) {
        if (!hasCore(actor)) return false;
        var operation = probeOperation(mission);
        if (!operation.isEmpty()) return claimedProbeCore(actor, operation);
        // A save predating probe reservations can already have the native object fading out.
        var original = probe(mission);
        return original != null && (original.isExpired() || original.hasTag(Tags.FADING_OUT_AND_EXPIRING))
                && NativeCareerMissions.near(fleet, original);
    }

    private boolean canTurnInCore(String actor, TutorialMissionIntel mission) {
        String owner = saved.get("coreOwner");
        if (owner != null) return owner.equals(actor);
        var operation = probeOperation(mission);
        return hasCore(actor) && (operation.isEmpty() || claimedProbeCore(actor, operation));
    }

    private boolean claimedProbeCore(String actor, Map<String, Object> operation) {
        if (!actor.equals(operation.get("actor")) || !"DONE".equals(operation.get("state"))
                || !(operation.get("request") instanceof String raw)) return false;
        var snapshot = CoopGuestSnapshotStore.latest(actor);
        if (snapshot == null) return false;
        var attempt = SharedWreckSalvage.Attempt.read(CoopJson.parseObject(raw));
        return "salPerform".equals(attempt.operation()) && WreckLootReceipts.claimedCommodity(
                CoopGuestFleetImage.portableSalvage(snapshot), attempt, actor, Commodities.GAMMA_CORE);
    }

    private CareerTransfers.Effect coreDebit(String actor) {
        String id = saved.get("coreOrder");
        return id == null ? null : new CareerTransfers.Effect("galatia.core." + id, actor,
                "COMMODITY", Commodities.GAMMA_CORE, "", -1);
    }

    private void finishCoreOrder(TutorialMissionIntel mission) {
        String actor = saved.get("coreOwner");
        if (actor == null) return;
        var debit = coreDebit(actor);
        if (debit == null) return;
        String status = transfers.status(debit.id());
        if ("REFUSED".equals(status)) {
            saved.remove("coreOrder");
            return;
        }
        if (!"APPLIED".equals(status)) return;
        String order = saved.get("coreOrder");
        transfers.queue(new CareerTransfers.Effect(debit.id() + ".credits", actor, "CREDITS", "", "", 8_000));
        transfers.queue(new CareerTransfers.Effect(debit.id() + ".standing", actor, CORE_STANDING, "", "", 1));
        beginRecovery(actor, mission, order);
        saved.remove("coreOrder");
    }

    private boolean recovered(String actor, CampaignFleetAPI fleet) {
        if (!near(fleet, "tetra")) return false;
        if (saved.containsKey("tetraProof") || !GalatiaTetraRecovery.retired(sector).isEmpty())
            return GalatiaTetraRecovery.recovered(sector) >= 2;
        var snapshot = CoopGuestSnapshotStore.latest(actor);
        if (snapshot == null) return false;
        String baseline = saved.get("ships." + actor);
        return baseline != null && snapshot.getShips().size() >= Integer.parseInt(baseline) + 2;
    }

    private boolean stabilizable(CampaignFleetAPI fleet, String id) {
        if (!near(fleet, id)) return false;
        var memory = site(id).getMemoryWithoutUpdate();
        return memory.getBoolean(JumpPointInteractionDialogPluginImpl.CAN_STABILIZE)
                && memory.getBoolean(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY);
    }

    private void beginRecovery(String actor, TutorialMissionIntel mission, String order) {
        String id = "galatia.tug." + order;
        if (!transfers.isQueued(id)) {
            var ship = Global.getFactory().createFleetMember(FleetMemberType.SHIP, "mudskipper_Standard");
            transfers.queue(new CareerTransfers.Effect(id, actor, "SHIP", ship.getId(),
                    CoopSharedRewardService.encodeCareerShip(ship), 1));
        }
        var snapshot = CoopGuestSnapshotStore.latest(actor);
        if (snapshot != null) saved.putIfAbsent("ships." + actor, Integer.toString(snapshot.getShips().size() + 1));
        saved.put("tetraProof", "1");
        RECOVERY_BASELINE.set(mission, sector.getPlayerFleet().getFleetData().getNumMembers());
        Misc.makeUnimportant(mission.getMainContact(), TutorialMissionIntel.REASON);
        Misc.makeImportant(site("tetra"), TutorialMissionIntel.REASON);
        update(mission, TutorialMissionStage.GO_RECOVER_SHIPS);
    }

    private void orderStabilization(String actor, TutorialMissionIntel mission) {
        String room = RoomStoryUnlocks.campaign(sector.getPersistentData());
        var fitting = new CareerTransfers.Effect("galatia.fitting." + CareerBoard.hash(room), actor, FITTING, "", "", 1);
        if (!transfers.canQueue(fitting)) throw new IllegalStateException("tutorial fitting recipient changed");
        Misc.makeUnimportant(mission.getMainContact(), TutorialMissionIntel.REASON);
        Misc.makeImportant(site(ALPHA), TutorialMissionIntel.REASON);
        for (String id : List.of(ALPHA, FRINGE))
            site(id).getMemoryWithoutUpdate().set(JumpPointInteractionDialogPluginImpl.CAN_STABILIZE, true);
        update(mission, TutorialMissionStage.GO_STABILIZE);
        transfers.queue(fitting);
    }

    static boolean validFitting(String id, String item, String payload, int quantity) {
        return id.matches("galatia\\.fitting\\.[a-f0-9-]{36}") && item.isEmpty() && payload.isEmpty() && quantity == 1;
    }

    static boolean validCommanderStanding(String kind, String id, String item, String payload, int quantity) {
        String phase = CORE_STANDING.equals(kind) ? "core" : "debrief";
        return id.matches("galatia\\." + phase + "\\.[a-f0-9-]{36}\\.standing")
                && item.isEmpty() && payload.isEmpty() && quantity == 1;
    }

    static boolean isCoreDebit(CareerTransfers.Effect effect) {
        return "COMMODITY".equals(effect.kind()) && Commodities.GAMMA_CORE.equals(effect.item())
                && effect.id().matches("galatia\\.core\\.[a-f0-9-]{36}") && effect.quantity() == -1
                && effect.payload().isEmpty();
    }

    static String applyCommanderStanding(CareerTransfers.Effect effect, String hash) {
        var sector = Global.getSector();
        if (sector == null || sector.getPersistentData() == null) return "WAIT";
        var mission = CoopOpeningTutorial.originalMission(sector);
        var commander = mission == null ? sector.getPersistentData().get(CORE_COMMANDER) : mission.getMainContact();
        if (!(commander instanceof PersonAPI contact)) return "WAIT";
        var faction = contact.getFaction();
        if (faction == null) return "WAIT";
        float gain = CORE_STANDING.equals(effect.kind()) ? .03f : .05f;
        var status = CoopPersonalReputation.applyFaction(sector, effect.player(), effect.id() + ".faction",
                hash, faction.getId(), gain, RepLevel.COOPERATIVE);
        if (!"APPLIED".equals(status)) return status;
        return CoopPersonalReputation.applyPerson(sector, effect.player(), effect.id() + ".commander",
                hash, contact, gain * 2f, RepLevel.COOPERATIVE);
    }

    static String applyFitting(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var prior = CoopJson.parseObject(receipts.getOrDefault(effect.id(), "{}"));
        if (!prior.isEmpty()) return hash.equals(prior.get("hash")) ? (String) prior.get("state") : "REVIEW";
        var sector = Global.getSector();
        var mission = CoopOpeningTutorial.originalMission(sector);
        if (mission == null || fleet == null || fleet != sector.getPlayerFleet() || fleet.getBattle() != null) return "WAIT";
        var galatia = sector.getStarSystem("galatia");
        var station = galatia == null ? null : galatia.getEntityById("ancyra");
        if (!NativeCareerMissions.near(fleet, station) || station.getMarket() == null
                || station.getMarket().getSubmarket(Submarkets.SUBMARKET_STORAGE) == null) return "WAIT";
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "REVIEW")));
        nativeAction(mission, "doRepairs");
        mission.addWeaponsToStorage();
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }

    private void openRoute(String actor, TutorialMissionIntel mission) {
        saved.putIfAbsent("openingOrder", actor);
        releaseGalatia(mission, false);
        finishOpeningOrder();
    }

    private void finishOpeningOrder() {
        String actor = saved.get("openingOrder");
        if (actor == null || CoopOpeningTutorial.openingInProgress(sector, sector.getMemoryWithoutUpdate())) return;
        String key = CareerBoard.hash(RoomStoryUnlocks.campaign(sector.getPersistentData()) + "|galatia.debrief");
        transfers.queue(new CareerTransfers.Effect("galatia.debrief." + key, actor, "CREDITS", "", "", 10_000));
        transfers.queue(new CareerTransfers.Effect("galatia.debrief." + key + ".standing", actor, DEBRIEF_STANDING, "", "", 1));
        saved.put("opened", actor);
        saved.remove("openingOrder");
    }

    private void releaseGalatia(TutorialMissionIntel mission, boolean personalStipend) {
        var listeners = sector.getListenerManager();
        var previous = List.copyOf(listeners.getListeners(GalatianAcademyStipend.class));
        var memory = sector.getMemoryWithoutUpdate();
        boolean hadStipend = memory.getBoolean(STIPEND_FLAG);
        try {
            nativeAction(mission, "pickJangalaContact");
            nativeAction(mission, "deliverReport");
        } finally {
            if (!personalStipend || !previous.isEmpty()) {
                for (var listener : List.copyOf(listeners.getListeners(GalatianAcademyStipend.class))) {
                    if (!previous.contains(listener)) listeners.removeListener(listener);
                }
                if (!hadStipend) memory.unset(STIPEND_FLAG);
            }
        }
    }

    void advance() {
        var mission = original();
        var phase = stage(mission);
        if (phase == TutorialMissionStage.GOT_AI_CORE) {
            finishCoreOrder(mission);
        } else if (phase == TutorialMissionStage.GO_RECOVER_SHIPS) {
            for (var entry : CoopGuestMirrorHandle.allCurrent().entrySet()) {
                var snapshot = CoopGuestSnapshotStore.latest(entry.getKey());
                if (snapshot != null) saved.putIfAbsent("ships." + entry.getKey(), Integer.toString(snapshot.getShips().size()));
            }
        } else if (phase == TutorialMissionStage.DELIVER_REPORT || phase == TutorialMissionStage.DONE
                || "DELIVER_REPORT".equals(sector.getMemoryWithoutUpdate().get(TutorialMissionIntel.TUT_STAGE))) {
            finishOpeningOrder();
            if (!saved.containsKey("openingOrder")) saved.putIfAbsent("opened", host);
        }
    }

    Map<String, Object> snapshot() {
        var phase = stage(original());
        if (early(phase) && site(ALPHA) != null && site(FRINGE) != null)
            return Map.of("stage", phase.name(), "alpha", gateState(ALPHA), "fringe", gateState(FRINGE),
                    "tetra", GalatiaTetraRecovery.retired(sector));
        return saved.containsKey("opened") || phase == TutorialMissionStage.DELIVER_REPORT && !saved.containsKey("openingOrder")
                ? Map.of("stage", REPORT, "opener", saved.getOrDefault("opened", host),
                        "tetra", GalatiaTetraRecovery.retired(sector)) : Map.of();
    }

    private String gateState(String id) {
        var memory = site(id).getMemoryWithoutUpdate();
        if (memory.getExpire(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY) > 0f) return "STABILIZING";
        if (memory.getBoolean(JumpPointInteractionDialogPluginImpl.CAN_STABILIZE)) return "READY";
        return memory.getBoolean(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY) ? "LOCKED" : "STABLE";
    }

    void apply(String player, Map<String, Object> row) {
        if (Global.getSector() != sector) return;
        var mission = original();
        var local = stage(mission);
        var remote = TutorialMissionStage.valueOf((String) row.get("stage"));
        if (row.get("tetra") instanceof List<?> retired)
            for (var value : retired) if (value instanceof String address && GalatiaTetraRecovery.isKey(address))
                GalatiaTetraRecovery.retire(sector, address);
        if (!early(local) || remote.ordinal() < local.ordinal() && detached != mission) return;
        if (mission.getMainContact() != null) sector.getPersistentData().put(CORE_COMMANDER, mission.getMainContact());
        if (remote == TutorialMissionStage.DELIVER_REPORT) {
            releaseGalatia(mission, player.equals(row.get("opener")));
            restoreScript();
            return;
        }
        if (!early(remote) || !CoopOpeningTutorial.canShareMission(sector)) return;
        if (detached == mission && remote.ordinal() < local.ordinal()) return;
        if (detached == null) {
            if (sector.getScripts().contains(mission)) sector.removeScript(mission);
            detached = mission;
        }
        if (remote != local) {
            STAGE.set(mission, remote);
            sector.getMemoryWithoutUpdate().set(TutorialMissionIntel.TUT_STAGE, remote.name());
            if (remote.ordinal() >= TutorialMissionStage.GO_GET_AI_CORE.ordinal()) sector.getCharacterData().addAbility(Abilities.SENSOR_BURST);
        }
        applyGate(ALPHA, (String) row.get("alpha"));
        applyGate(FRINGE, (String) row.get("fringe"));
    }

    private void applyGate(String id, String state) {
        var memory = site(id).getMemoryWithoutUpdate();
        if ("STABLE".equals(state)) memory.unset(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY);
        else memory.set(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY, true);
        // Map replicas request stabilization through the authority card.
        memory.unset(JumpPointInteractionDialogPluginImpl.CAN_STABILIZE);
    }

    boolean blocksGreeting(SectorEntityToken target) {
        PersonAPI person = target == null ? null : target.getActivePerson();
        var mission = original();
        var memory = person == null ? null : person.getMemoryWithoutUpdate();
        return mission != null && mission == detached && early(stage(mission)) && memory != null
                && (person == mission.getMainContact() || person == DATA_CONTACT.get(mission));
    }

    boolean blocksAuthorityGreeting(SectorEntityToken target) {
        var mission = original();
        if (mission == null || target == null || target.getActivePerson() != mission.getMainContact()) return false;
        if (stage(mission) == TutorialMissionStage.STABILIZED) return saved.containsKey("openingOrder");
        if (stage(mission) != TutorialMissionStage.GOT_AI_CORE) return false;
        var owner = saved.get("coreOwner");
        var operation = probeOperation(mission);
        if (owner == null && "DONE".equals(operation.get("state"))
                && operation.get("actor") instanceof String salvager) owner = salvager;
        return owner != null && !host.equals(owner);
    }

    void restoreScript() {
        if (detached == null) return;
        if (!detached.isEnding() && !detached.isEnded() && !sector.getScripts().contains(detached)) {
            if (stage(detached) == TutorialMissionStage.GO_STABILIZE) {
                for (String id : List.of(ALPHA, FRINGE)) if (site(id) != null) {
                    var memory = site(id).getMemoryWithoutUpdate();
                    if (memory.getBoolean(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY))
                        memory.set(JumpPointInteractionDialogPluginImpl.CAN_STABILIZE, true);
                }
            }
            sector.addScript(detached);
        }
        detached = null;
    }

    private static void nativeAction(TutorialMissionIntel mission, String action) {
        if (!mission.callEvent("coopGalatia", null, Misc.tokenize(action), Map.of())) throw new IllegalStateException("tutorial action declined");
    }

    private static void update(TutorialMissionIntel mission, TutorialMissionStage next) {
        try { UPDATE.invokeExact(mission, next, (TextPanelAPI) null); }
        catch (Throwable failure) {
            if (failure instanceof Error error) throw error;
            throw new IllegalStateException("tutorial stage transition", failure);
        }
    }

    private static VarHandle field(String name, Class<?> type) {
        try { return MethodHandles.privateLookupIn(TutorialMissionIntel.class, MethodHandles.lookup()).findVarHandle(TutorialMissionIntel.class, name, type); }
        catch (ReflectiveOperationException failure) { throw new ExceptionInInitializerError(failure); }
    }

    private static MethodHandle stageUpdater() {
        try {
            return MethodHandles.privateLookupIn(TutorialMissionIntel.class, MethodHandles.lookup()).findVirtual(TutorialMissionIntel.class,
                    "updateStage", MethodType.methodType(void.class, TutorialMissionStage.class, TextPanelAPI.class));
        } catch (ReflectiveOperationException failure) { throw new ExceptionInInitializerError(failure); }
    }
}
