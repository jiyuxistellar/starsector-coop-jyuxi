package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage.Stage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerActionContext;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleBridge;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Retains the explosion roll's native Pather fleet and its five terminal conversation effects. */
final class CoopAcademyProbePather {
    static final String KIND = "ACADEMY_PROBE_PATHER";
    static final String OWNER = "$coopAcademyProbePatherOwner";
    static final String IMPORTANT = "$gaProbe_patherMissionInProgress";
    private static final String FLEET = "$gaProbe_patherPermanentFlag";
    private static final String REFERENCE = "$gaProbe_ref";
    private static final String FINISHED = "$gaProbe_finishedEncounter";
    private static final String PREFIX = "PROBE_PATHER:";
    private static final VarHandle PROBE_TERRAIN = field(GAProbePackage.class, "object", CampaignTerrainAPI.class);
    private static final VarHandle FLEET_REF_KEY = field(HubMissionWithTriggers.SetFleetMissionRefAction.class, "key", String.class);
    private static final VarHandle IMPORTANCE_FLAG = field(HubMissionWithTriggers.FleetMakeImportantAction.class, "flag", String.class);

    private static VarHandle field(Class<?> owner, String name, Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findVarHandle(owner, name, type);
        } catch (ReflectiveOperationException ex) {
            return null;
        }
    }

    private static CampaignTerrainAPI originalTerrain(GAProbePackage mission) {
        return PROBE_TERRAIN == null ? null : (CampaignTerrainAPI) PROBE_TERRAIN.get(mission);
    }

    private enum Response {
        POLITE("gaProbe_endPolite", "礼貌道谢并结束通讯"),
        RUDE("gaProbe_endRude", "切断通讯"),
        DENY("gaProbe_denyAid", "拒绝提供物资"),
        AID("gaProbe_giveAid", "给受损舰队 50 燃料与 20 补给"),
        ATTACK("gaProbe_attackNow", "攻击虚弱的舰队");

        final String stock, label;
        Response(String stock, String label) { this.stock = stock; this.label = label; }
        boolean requiresReceipt() { return this == AID || this == ATTACK; }
    }

    private record Deal(String owner, String fleet, String token, String response, int phase, Float before, int reviewFrom) {
        Deal next(int state) {
            return state == REVIEW ? new Deal(owner, fleet, token, response, REVIEW, before, phase)
                    : new Deal(owner, fleet, token, response, state, null, -1);
        }
        Deal resume(int state) { return new Deal(owner, fleet, token, response, state, before, -1); }
        Deal before(float value) { return new Deal(owner, fleet, token, response, phase, value, reviewFrom); }
        CareerTransfers.Effect fee() { return new CareerTransfers.Effect(token, owner, KIND, response, fleet, 1); }
        CareerTransfers.Effect refund() { return new CareerTransfers.Effect(token + ".refund", owner, KIND, response, fleet, -1); }

        String wire() { return json(Map.of("owner", owner, "fleet", fleet, "token", token, "response", response,
                "phase", phase, "before", before == null ? "" : Float.toString(before), "reviewFrom", reviewFrom)); }

        static Deal read(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            String before = (String) row.get("before");
            return new Deal((String) row.get("owner"), (String) row.get("fleet"), (String) row.get("token"),
                    (String) row.get("response"), ((Number) row.get("phase")).intValue(), before.isEmpty() ? null : Float.parseFloat(before), ((Number) row.getOrDefault("reviewFrom", -1)).intValue());
        }
    }

    private static final int FEE = 0, PERSON = 1, FACTION = 2, NATIVE = 3, REVIEW = 4, REFUND = 5;

    private static Map<String, String> deals(SectorAPI sector) { return CareerBoard.table(sector.getPersistentData(), "academyProbePather"); }

    static boolean pending(SectorAPI sector, String id) { return deals(sector).containsKey(id); }

    static boolean authentic(GAProbePackage mission) { return trigger(mission) != null || original(mission) != null; }

    private static MissionTrigger trigger(GAProbePackage mission) {
        MissionTrigger selected = null;
        for (var trigger : mission.getTriggers()) {
            if (!trigger.getStages().equals(Set.of(Stage.GO_TO_PROBE))) continue;
            var condition = trigger.getCondition();
            if (condition instanceof PatherRange) return trigger;
            if (range(mission, condition) == null) continue;
            int index = CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.CreateFleetAction.class);
            if (index < 0) continue;
            var create = (HubMissionWithTriggers.CreateFleetAction) trigger.getActions().get(index);
            int ref = CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.SetFleetMissionRefAction.class);
            int importance = CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.FleetMakeImportantAction.class);
            if (create.params == null || !Factions.LUDDIC_PATH.equals(create.params.factionId)
                    || create.fSize != HubMissionWithTriggers.FleetSize.TINY
                    || CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.OrderFleetInterceptPlayerAction.class) < 0
                    || CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.SpawnFleetAtPickedLocationAction.class) < 0
                    || FLEET_REF_KEY == null || ref < 0 || !REFERENCE.equals(FLEET_REF_KEY.get(trigger.getActions().get(ref)))
                    || IMPORTANCE_FLAG == null || importance < 0 || !IMPORTANT.equals(IMPORTANCE_FLAG.get(trigger.getActions().get(importance)))) continue;
            if (selected != null) return null;
            selected = trigger;
        }
        return selected;
    }

    private static BaseHubMission.InHyperRangeOfEntityChecker range(GAProbePackage mission, BaseHubMission.ConditionChecker condition) {
        var terrain = originalTerrain(mission);
        if (condition instanceof BaseHubMission.InHyperRangeOfEntityChecker stock
                && stock.rangeLY == 1f && !stock.requirePlayerInHyperspace
                && stock.entity instanceof CampaignTerrainAPI found && (terrain == null || terrain == found)) return stock;
        // The native mission retains its actual terrain even when an older save no longer has
        // the stock condition. Only its uniquely identified spawn and intercept actions may use this.
        return terrain != null && terrain.getContainingLocation() != null && terrain.getLocationInHyperspace() != null
                ? new BaseHubMission.InHyperRangeOfEntityChecker(terrain, 1f, false) : null;
    }

    static void bind(GAProbePackage mission, String initial) {
        var trigger = trigger(mission);
        if (trigger == null) {
            rebindSpawned(mission, initial);
            return;
        }
        if (trigger.getCondition() instanceof PatherRange) return;
        var stock = range(mission, trigger.getCondition());
        if (stock == null) return;
        int index = CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.OrderFleetInterceptPlayerAction.class);
        var actions = trigger.getActions();
        actions.set(index, new PatherIntercept(initial, actions.get(index)));
        trigger.setCondition(new PatherRange(mission, initial, stock));
    }

    private static void rebindSpawned(GAProbePackage mission, String owner) {
        var sector = Global.getSector();
        var fleet = original(mission);
        if (sector == null || mission.getCurrentStage() != Stage.GO_TO_PROBE || fleet == null || !fleet.isAlive()
                || fleet.isDespawning() || fleet.getBattle() != null || fleet.getMemoryWithoutUpdate().getBoolean(FINISHED)
                || fleet.getMemoryWithoutUpdate().get(OWNER) != null) return;
        var actor = CoopKallichorePatrol.mirror(owner);
        var assignment = fleet.getCurrentAssignment();
        if (actor == null) return;
        if (assignment != null && assignment.getAssignment() == FleetAssignment.INTERCEPT) {
            if (assignment.getTarget() != sector.getPlayerFleet()) return;
            float remaining = assignment.getMaxDurationInDays() - assignment.getElapsedDays();
            if (remaining > 0f) {
                fleet.removeFirstAssignment();
                fleet.addAssignmentAtStart(FleetAssignment.INTERCEPT, actor, remaining, assignment.getOnCompletion());
            }
        }
        fleet.getMemoryWithoutUpdate().set(OWNER, owner);
        protectObservers(sector, fleet, actor);
    }

    static boolean ownerLocked(GAProbePackage mission) {
        var fleet = original(mission);
        return mission.getCurrentStage() == Stage.GO_TO_PROBE && fleet != null && fleet.isAlive() && !fleet.isDespawning()
                && fleet.getMemoryWithoutUpdate().get(OWNER) instanceof String && !fleet.getMemoryWithoutUpdate().getBoolean(FINISHED);
    }

    private static String owner(SectorAPI sector, GAProbePackage mission, String initial) {
        var id = NativeCareerMissions.savedIdentity(sector, mission);
        return id == null ? initial : CareerBoard.table(sector.getPersistentData(), "owners").getOrDefault(id, "");
    }

    private static boolean local(SectorAPI sector, String owner) {
        return owner.isEmpty() || owner.equals(sector.getPersistentData().get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID));
    }

    private static final class PatherRange implements BaseHubMission.ConditionChecker {
        private final GAProbePackage mission;
        private final String initial;
        private final BaseHubMission.InHyperRangeOfEntityChecker stock;

        PatherRange(GAProbePackage mission, String initial, BaseHubMission.InHyperRangeOfEntityChecker stock) {
            this.mission = mission;
            this.initial = initial;
            this.stock = stock;
        }

        @Override public boolean conditionsMet() {
            var sector = Global.getSector();
            if (sector == null) return false;
            String actor = owner(sector, mission, initial);
            if (local(sector, actor)) return stock.conditionsMet();
            var mirror = CoopKallichorePatrol.mirror(actor);
            return mirror != null && Misc.getDistanceLY(mirror, stock.entity) < stock.rangeLY;
        }
    }

    private static final class PatherIntercept implements TriggerAction {
        private final String initial;
        private final TriggerAction stock;

        PatherIntercept(String initial, TriggerAction stock) {
            this.initial = initial;
            this.stock = stock;
        }

        @Override public void doAction(TriggerActionContext context) {
            var sector = Global.getSector();
            String actor = owner(sector, (GAProbePackage) context.mission, initial);
            if (local(sector, actor)) stock.doAction(context);
            else {
                new CoopKallichorePatrol.GuestIntercept(actor, stock, OWNER).doAction(context);
                protectObservers(sector, context.fleet, CoopKallichorePatrol.mirror(actor));
            }
        }
    }

    private static void protectObservers(SectorAPI sector, CampaignFleetAPI fleet, CampaignFleetAPI actor) {
        var ai = fleet.getAI();
        if (ai == null) return;
        var host = sector.getPlayerFleet();
        if (host != null && host != actor) ai.doNotAttack(host, 1000f);
        for (var observer : CoopGuestMirrorHandle.allCurrent().values()) {
            if (observer != actor) ai.doNotAttack(observer, 1000f);
        }
    }

    static CampaignFleetAPI original(GAProbePackage mission) {
        CampaignFleetAPI exact = null;
        for (var marker : mission.getData(Stage.GO_TO_PROBE).important) {
            if (!IMPORTANT.equals(marker.flag) || !(marker.entity instanceof CampaignFleetAPI fleet) || fleet.getFaction() == null
                    || !Factions.LUDDIC_PATH.equals(fleet.getFaction().getId())) continue;
            var memory = fleet.getMemoryWithoutUpdate();
            if (memory == null || memory != marker.memory || !memory.getBoolean(FLEET) || memory.get(REFERENCE) != mission) continue;
            if (exact != null && exact != fleet) return null;
            exact = fleet;
        }
        if (exact != null) return exact;
        var terrain = originalTerrain(mission);
        var location = terrain == null ? null : terrain.getContainingLocation();
        if (location == null || location.getFleets() == null) return null;
        for (var fleet : location.getFleets()) {
            if (fleet.getFaction() == null || !Factions.LUDDIC_PATH.equals(fleet.getFaction().getId())) continue;
            var memory = fleet.getMemoryWithoutUpdate();
            if (memory == null || !memory.getBoolean(FLEET) || memory.get(REFERENCE) != mission) continue;
            if (exact != null && exact != fleet) return null;
            exact = fleet;
        }
        return exact;
    }

    static List<CareerBoard.Choice> choices(SectorAPI sector, GAProbePackage mission, String id, String owner, CampaignFleetAPI actor) {
        var fleet = available(sector, mission, id, owner, actor);
        if (fleet == null) return List.of();
        var options = new ArrayList<CareerBoard.Choice>();
        for (var response : Response.values()) {
            options.add(new CareerBoard.Choice(token(id, owner, fleet.getId(), response), response.label));
        }
        return List.copyOf(options);
    }

    static boolean isChoice(String choice) { return choice.startsWith(PREFIX); }

    private static String token(String id, String owner, String fleet, Response response) {
        return PREFIX + CareerBoard.hash(json(List.of(id, owner, fleet, response.stock)));
    }

    private static CampaignFleetAPI available(SectorAPI sector, GAProbePackage mission, String id, String owner, CampaignFleetAPI actor) {
        var global = sector.getMemoryWithoutUpdate();
        var fleet = original(mission);
        if (actor == null || !actor.isAlive() || actor.getBattle() != null || global == null || global.get(REFERENCE) != mission
                || mission.getCurrentStage() != Stage.GO_TO_PROBE || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                || !owner.equals(owner(sector, mission, "")) || CoopAcademyProbe.pending(sector, id)
                || fleet == null || fleet.getId() == null || fleet.getId().isBlank() || !fleet.isAlive() || fleet.getBattle() != null
                || !owner.equals(fleet.getMemoryWithoutUpdate().get(OWNER))
                || fleet.getMemoryWithoutUpdate().getBoolean(FINISHED) || !NativeCareerMissions.near(actor, fleet)) return null;
        var bridge = CoopBattleBridge.active();
        return bridge == null || !bridge.holdsEncounterTarget(fleet) ? fleet : null;
    }

    static boolean begin(SectorAPI sector, GAProbePackage mission, String id, String owner, CampaignFleetAPI actor,
                         String choice, CareerTransfers transfers) {
        var fleet = available(sector, mission, id, owner, actor);
        if (fleet == null || fleet.getId() == null) return false;
        for (var response : Response.values()) {
            if (!choice.equals(token(id, owner, fleet.getId(), response))) continue;
            var deal = new Deal(owner, fleet.getId(), "probe-pather." + UUID.randomUUID(), response.stock,
                    response.requiresReceipt() ? FEE : NATIVE, null, -1);
            deals(sector).put(id, deal.wire());
            if (response.requiresReceipt()) transfers.queue(deal.fee());
            else advance(sector, mission, id, transfers);
            return true;
        }
        return false;
    }

    static void advance(SectorAPI sector, GAProbePackage mission, String id, CareerTransfers transfers) {
        var journal = deals(sector);
        var deal = Deal.read(journal.get(id));
        if (deal == null || deal.phase() == REVIEW || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        if (CoopAcademyProbe.failed(sector, mission, id)) {
            refundFailed(mission, id, deal, journal, transfers);
            return;
        }
        if (deal.phase() == REFUND) return;
        boolean aid = Response.AID.stock.equals(deal.response());
        if (deal.phase() == FEE) {
            switch (transfers.status(deal.fee().id())) {
                case "PENDING" -> { transfers.queue(deal.fee()); return; }
                case "REFUSED" -> { journal.remove(id); return; }
                case "APPLIED" -> deal = store(journal, id, deal.next(aid ? PERSON : NATIVE));
                default -> { store(journal, id, deal.next(REVIEW)); return; }
            }
        }
        var fleet = original(mission);
        if (fleet == null || !deal.fleet().equals(fleet.getId()) || !deal.owner().equals(fleet.getMemoryWithoutUpdate().get(OWNER))
                || !fleet.isAlive() || fleet.getBattle() != null || mission.getCurrentStage() != Stage.GO_TO_PROBE) return;
        var memory = fleet.getMemoryWithoutUpdate();
        if (deal.phase() == PERSON) {
            var commander = fleet.getCommander();
            if (commander == null || commander.getRelToPlayer() == null) return;
            deal = rep(sector, journal, id, deal, FACTION, commander, 0.30f,
                    () -> commander.getRelToPlayer().getRel());
        }
        if (deal.phase() == FACTION) {
            var faction = sector.getFaction(Factions.PLAYER);
            if (faction == null) return;
            deal = rep(sector, journal, id, deal, NATIVE, Factions.LUDDIC_PATH, 0.05f,
                    () -> faction.getRelationship(Factions.LUDDIC_PATH));
        }
        if (deal.phase() != NATIVE) return;
        if (aid) {
            memory.unset(MemFlags.MEMORY_KEY_NO_JUMP);
            if (!memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN)) {
                if (fleet.getAI() != null) fleet.getAI().setActionTextOverride(null);
                reevaluate(fleet);
                Misc.giveStandardReturnToSourceAssignments(fleet, true);
            }
        } else if (Response.ATTACK.stock.equals(deal.response())) {
            var actor = CoopKallichorePatrol.mirror(deal.owner());
            if (actor == null) return;
            protectObservers(sector, fleet, actor);
            Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "generic", true, 0f);
            Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE, "generic", true, 0f);
            reevaluate(fleet);
        }
        memory.set(FINISHED, true);
        if (aid || Response.DENY.stock.equals(deal.response()) || Response.ATTACK.stock.equals(deal.response())) mission.makeUnimportant(fleet);
        journal.remove(id);
    }

    private static void refundFailed(GAProbePackage mission, String id, Deal deal, Map<String,String> journal,
                                     CareerTransfers transfers) {
        var fee = deal.fee();
        String paid = transfers.status(fee.id());
        var fleet = original(mission);
        var memory = fleet == null || !deal.fleet().equals(fleet.getId()) ? null : fleet.getMemoryWithoutUpdate();
        boolean sameFleet = memory != null && deal.owner().equals(memory.get(OWNER));
        if (!transfers.belongsTo(fee) || "REFUSED".equals(paid) || sameFleet && memory.getBoolean(FINISHED)) {
            journal.remove(id);
            return;
        }
        if ("PENDING".equals(paid)) return;
        boolean aid = Response.AID.stock.equals(deal.response());
        boolean unapplied = deal.phase() == FEE || deal.phase() == REFUND
                || aid && deal.phase() == PERSON && deal.before() == null
                || !aid && deal.phase() == NATIVE && sameFleet
                && !Misc.flagHasReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "generic")
                && !Misc.flagHasReason(memory, MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE, "generic");
        if (!unapplied || !"APPLIED".equals(paid)) {
            store(journal, id, deal.next(REVIEW));
            return;
        }
        deal = store(journal, id, deal.next(REFUND));
        var refund = deal.refund();
        transfers.queue(refund);
        switch (transfers.status(refund.id())) {
            case "APPLIED" -> journal.remove(id);
            case "PENDING" -> { }
            default -> store(journal, id, deal.next(REVIEW));
        }
    }

    static boolean reviewable(SectorAPI sector, String id, String player) {
        var row = Deal.read(deals(sector).get(id));
        return row != null && row.phase() == REVIEW && row.owner().equals(player);
    }

    static void recheck(SectorAPI sector, GAProbePackage mission, String id, CareerTransfers transfers) {
        var journal = deals(sector);
        var row = Deal.read(journal.get(id));
        var fleet = original(mission);
        if (fleet != null && row.fleet().equals(fleet.getId()) && row.owner().equals(fleet.getMemoryWithoutUpdate().get(OWNER))
                && fleet.getMemoryWithoutUpdate().getBoolean(FINISHED)) {
            journal.remove(id);
            return;
        }
        int resume = row.reviewFrom();
        if (resume == -1 && transfers.isQueued(row.fee().id()) && !"APPLIED".equals(transfers.status(row.fee().id()))) resume = FEE;
        if (resume == REFUND && CoopAcademyProbe.failed(sector, mission, id)) {
            transfers.recheck(row.refund());
            store(journal, id, row.resume(REFUND));
            advance(sector, mission, id, transfers);
            return;
        }
        if (resume < FEE || resume > NATIVE) return;
        if (resume == FEE) transfers.recheck(row.fee());
        store(journal, id, row.resume(resume));
        advance(sector, mission, id, transfers);
    }

    private static void reevaluate(CampaignFleetAPI fleet) {
        if (fleet.getAI() instanceof ModularFleetAIAPI ai && ai.getTacticalModule() != null) ai.getTacticalModule().forceTargetReEval();
    }

    private static Deal store(Map<String, String> journal, String id, Deal row) {
        journal.put(id, row.wire());
        return row;
    }

    private static Deal rep(SectorAPI sector, Map<String, String> journal, String id, Deal row, int next,
                            Object recipient, float delta, java.util.function.DoubleSupplier relationship) {
        float current = (float) relationship.getAsDouble();
        if (!Float.isFinite(current)) return store(journal, id, row.next(REVIEW));
        if (row.before() == null) row = store(journal, id, row.before(current));
        float after = Math.min(RepLevel.COOPERATIVE.getMax(), row.before() + delta);
        if (Math.abs(current - after) >= 0.0001f) {
            if (Math.abs(current - row.before()) >= 0.0001f) return store(journal, id, row.next(REVIEW));
            var effect = new CustomRepImpact();
            effect.limit = RepLevel.COOPERATIVE;
            effect.delta = delta;
            var action = new RepActionEnvelope(RepActions.CUSTOM, effect, null, null, true);
            if (recipient instanceof com.fs.starfarer.api.characters.PersonAPI person) sector.adjustPlayerReputation(action, person);
            else sector.adjustPlayerReputation(action, (String) recipient);
        }
        return store(journal, id, row.next(Math.abs(relationship.getAsDouble() - after) < 0.0001f ? next : REVIEW));
    }

    static boolean valid(String item, String target, int quantity) {
        return (Response.AID.stock.equals(item) || Response.ATTACK.stock.equals(item))
                && target != null && !target.isBlank() && target.length() <= 160 && quantity == 1;
    }

    static boolean validEffect(String id, String item, String target, int quantity) {
        return valid(item, target, 1) && (quantity == 1 && id.matches("probe-pather\\.[a-f0-9-]{36}")
                || quantity == -1 && id.matches("probe-pather\\.[a-f0-9-]{36}\\.refund"));
    }

    private record Change(String name, float amount, boolean cargo) {}
    private static final List<Change> AID_CHANGES = List.of(new Change(Commodities.FUEL, -50f, true),
            new Change(Commodities.SUPPLIES, -20f, true), new Change("$ethosHumanitarian", 1f, false), new Change("$ethosMercy", 1f, false));
    private static final List<Change> ATTACK_CHANGES = List.of(new Change("$ethosRuthless", 1f, false));

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI actor, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || actor == null || actor != sector.getPlayerFleet() || actor.getCargo() == null || sector.getCharacterData() == null) return "WAIT";
        var player = sector.getCharacterData().getMemoryWithoutUpdate();
        if (player == null) return "WAIT";
        var changes = Response.AID.stock.equals(effect.item()) ? AID_CHANGES : ATTACK_CHANGES;
        boolean returning = effect.quantity() < 0;
        String raw = receipts.get(effect.id());
        var record = raw == null ? new HashMap<String, Object>() : new HashMap<>(CoopJson.parseObject(raw));
        if (raw == null) {
            if (returning) {
                String original = effect.id().substring(0, effect.id().length() - ".refund".length());
                String charged = receipts.get(original);
                var debit = new CareerTransfers.Effect(original, effect.player(), KIND, effect.item(), effect.payload(), 1);
                if (charged == null) return "REVIEW";
                var proof = CoopJson.parseObject(charged);
                if (!"APPLIED".equals(proof.get("state")) || !CareerBoard.hash(json(debit.wire())).equals(proof.get("hash")))
                    return "REVIEW";
            } else if (!localContact(actor, effect.payload())) {
                return finish(receipts, effect, hash, "REFUSED");
            }
            for (var change : changes) {
                float before = read(actor, player, change);
                float amount = change.amount() * effect.quantity();
                if (!Float.isFinite(before) || before + amount < 0f || before + amount - before != amount)
                    return returning ? "REVIEW" : finish(receipts, effect, hash, "REFUSED");
                record.put(change.name(), Float.toString(before));
            }
            record.put("hash", hash);
            record.put("state", "PREPARED");
            record.put("next", 0);
            receipts.put(effect.id(), json(record));
        }
        if (!hash.equals(record.get("hash"))) return "REVIEW";
        if (!"PREPARED".equals(record.get("state"))) return (String) record.get("state");
        for (int i = ((Number) record.get("next")).intValue(); i < changes.size(); i++) {
            var change = changes.get(i);
            float before = Float.parseFloat((String) record.get(change.name()));
            float amount = change.amount() * effect.quantity();
            float after = before + amount;
            if (Float.compare(read(actor, player, change), before) == 0) {
                if (change.cargo() && returning) actor.getCargo().addCommodity(change.name(), amount);
                else if (change.cargo()) actor.getCargo().removeCommodity(change.name(), -amount);
                else player.set(change.name(), after);
            }
            if (Float.compare(read(actor, player, change), after) != 0) return "REVIEW";
            record.put("next", i + 1);
            receipts.put(effect.id(), json(record));
        }
        return finish(receipts, effect, hash, "APPLIED");
    }

    private static float read(CampaignFleetAPI actor, MemoryAPI player, Change change) {
        return change.cargo() ? actor.getCargo().getCommodityQuantity(change.name()) : player.getFloat(change.name());
    }

    private static boolean localContact(CampaignFleetAPI actor, String target) {
        if (!actor.isAlive() || actor.isDespawning() || actor.getBattle() != null || actor.getContainingLocation() == null) return false;
        var exact = actor.getContainingLocation().getFleets().stream().filter(fleet -> fleet != actor && fleet.getMemoryWithoutUpdate() != null
                && target.equals(fleet.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG))).toList();
        return exact.size() == 1 && exact.get(0).isAlive() && exact.get(0).getFaction() != null
                && Factions.LUDDIC_PATH.equals(exact.get(0).getFaction().getId()) && NativeCareerMissions.near(actor, exact.get(0));
    }

    private static String finish(Map<String, String> receipts, CareerTransfers.Effect effect, String hash, String state) {
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", state)));
        return state;
    }

    private CoopAcademyProbePather() {}
}
