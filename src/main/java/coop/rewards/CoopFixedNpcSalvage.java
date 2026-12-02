package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerUtil;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Stats;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantSeededFleetManager.RemnantFleetInteractionConfigGen;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial.ExtraSalvage;
import coop.career.CoopEncounterRounds;
import coop.combat.CoopBattleIdentity;
import coop.combat.CoopBattleResult;
import coop.combat.CoopDelegatedBattleCoordinator;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessageTransport;
import coop.session.CoopSessionState;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import static coop.rewards.CoopRewardJson.ArrayValue;
import static coop.rewards.CoopRewardJson.ObjectValue;

/** Cashes in a fleet's original fixed extra cargo once, when the guest runs the stock winning salvage callback. */
final class CoopFixedNpcSalvage {
    private static final String RECORDS = "coop.fixedNpcSalvage.v1";
    private static final String ORIGINALS = "coop.fixedNpcSalvageOriginals.v1";
    private static final String OUTBOX = "coop.fixedNpcSalvageOutbox.v1";
    private static final String LOCAL_READS = "coop.stockNpcDropReads.v1";
    private static final String REPORT = "NPC_EXTRA_SALVAGE_REPORT";
    private static final String ACK = "NPC_EXTRA_SALVAGE_ACK";
    private static final String KEEP_SOLO = "NPC_EXTRA_SOLO_KEEP";
    private static final int MAX_SOURCE_ROWS = 64;
    private static final long SOLO_GRACE = 120_000;

    interface Escrow {
        ObjectValue hold(String id, Set<String> players, ArrayValue items);
        void publish(ObjectValue pool);
    }

    private final CoopMessageTransport service;
    private final CoopSessionState session;
    private final CoopRewardCampaignLedger permits;
    private final BiConsumer<String, ObjectValue> send;
    private final Escrow escrow;
    private BiConsumer<String,String> releaseSolo = (permit, target) -> {};
    private LongSupplier clock = System::currentTimeMillis;
    private long nextRetry;
    private List<Installed> installed = List.of();

    private record Installed(String permit, String key, String target, String round, CampaignFleetAPI fleet,
                             FleetEncounterContext context, List<DropData> random, List<DropData> value,
                             ExtraSalvage emptyExtra) {}

    CoopFixedNpcSalvage(CoopMessageTransport service, CoopSessionState session, CoopRewardCampaignLedger permits,
                        BiConsumer<String, ObjectValue> send, Escrow escrow) {
        this.service = service;
        this.session = session;
        this.permits = permits;
        this.send = send;
        this.escrow = escrow;
    }

    /** Authorize only the live original fleet in this round. A mirror never receives the actual cargo. */
    static String arm(SectorAPI sector, String permit, String round, String actor, String target, String host) {
        return arm(sector, permit, permit, round, actor, target, host, "", 0, () -> true);
    }

    static String armWing(SectorAPI sector, String permit, String round, String actor, String target, String host) {
        return arm(sector, permit + ":" + target, permit, round, actor, target, host, "", 0, () -> true);
    }

    static boolean armSolo(SectorAPI sector, String permit, String actor, String target, String host, String session,
                           long now, BooleanSupplier reserve) {
        return !session.isBlank() && arm(sector, permit, permit, "", actor, target, host, session, now, reserve) != null;
    }

    static boolean armSoloWing(SectorAPI sector, String permit, String round, String actor, String target, String host,
                              String session, long now, BooleanSupplier reserve) {
        return !session.isBlank() && arm(sector, permit + ":" + target, permit, round, actor, target, host, session, now, reserve) != null;
    }

    private static String arm(SectorAPI sector, String key, String permit, String round, String actor, String target,
                              String host, String soloSession, long now, BooleanSupplier reserve) {
        if (sector == null || round.isEmpty() && soloSession.isEmpty() || !(sector.getEntityById(target) instanceof CampaignFleetAPI fleet)
                || fleet.isPlayerFleet() || fleet.getId() == null || !fleet.getId().equals(target)
                || fleet.isStationMode() || fleet.getContainingLocation() == null) return null;
        var memory = fleet.getMemoryWithoutUpdate();
        if (memory == null || memory.contains(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG)) return null;
        var config = memory.get(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN);
        if (config != null && config.getClass() != RemnantFleetInteractionConfigGen.class) return null;
        var extra = memory.get(BaseSalvageSpecial.EXTRA_SALVAGE);
        var temp = memory.get(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE);
        if (!nativeExtra(extra) || !nativeExtra(temp)) return null;
        ArrayValue items;
        CoopStockFleetDropTables dropTables;
        String plan;
        try {
            dropTables = CoopStockFleetDropTables.capture(fleet);
            if (extra == null && temp == null && dropTables.empty()) return null;
            items = extra == null && temp == null ? new ArrayValue() : read(fleet);
            plan = dropTables.empty() ? "" : dropTables.encode();
        } catch (RuntimeException | LinkageError unreadable) {
            CoopLog.warn(CoopFixedNpcSalvage.class, "Original extra salvage was not representable " + target, unreadable);
            return null;
        }
        if (items.length() > MAX_SOURCE_ROWS || items.length() == 0 && dropTables.empty()) return null;
        var rows = table(sector, RECORDS, true);
        if (rows.size() >= 2048 || rows.containsKey(key) || !reserve.getAsBoolean()) return null;
        var source = new ArrayList<Object>();
        source.add(fleet);
        source.add(extra);
        source.add(temp);
        source.add(new ArrayList<>(fleet.getDropRandom()));
        source.add(new ArrayList<>(fleet.getDropValue()));
        var original = originals(sector, true);
        original.put(key, source);
        var row = new ObjectValue().put("host", host).put("permit", permit).put("target", target).put("round", round)
                .put("actor", actor).put("items", items).put("pool", UUID.randomUUID().toString()).put("phase", "ARMED")
                .put("sourceKey", key);
        row.put("dropPlan", plan);
        if (!soloSession.isEmpty()) row.put("soloSession", soloSession).put("expires", Long.toString(now + SOLO_GRACE));
        rows.put(key, row.toString());
        return plan;
    }

    void setSoloRelease(BiConsumer<String,String> release, LongSupplier clock) {
        releaseSolo = release;
        this.clock = clock;
    }

    void startedSoloRound(String actor, String round, Set<String> targets, long now) {
        startedSoloRound("", actor, round, targets, now);
    }

    void startedSoloRound(String permit, String actor, String round, Set<String> targets, long now) {
        if (!host() || targets.isEmpty() || !CoopBattleIdentity.belongsTo(round, session.sessionId(), actor)) return;
        var rows = table(Global.getSector(), RECORDS, false);
        for (var entry : rows.entrySet()) {
            var row = new ObjectValue(entry.getValue());
            if (!pendingSolo(row) || !actor.equals(row.getString("actor")) || !targets.contains(row.getString("target"))
                    || !permit.isEmpty() && !permit.equals(row.getString("permit"))
                    || permit.isEmpty() && !row.getString("permit").equals(sourceKey(row))
                    || !session.sessionId().equals(row.getString("soloSession")) || expired(row, now)) continue;
            // Several tactical rounds can belong to the original native pursuit dialog.
            if (row.has("soloReturned") || !"ARMED".equals(row.getString("phase"))
                    || !row.getString("round").isEmpty() && !row.has("combatEnded")) continue;
            row.put("round", round).put("expires", Long.toString(now + SOLO_GRACE));
            row.remove("combatEnded");
            row.remove("modifiers");
            row.put("phase", "ARMED");
            entry.setValue(row.toString());
        }
    }

    void signalSoloRound(String actor, String round, String outcome, long now) {
        signalSoloRound("", actor, round, outcome, now);
    }

    private void signalSoloRound(String permit, String actor, String round, String outcome, long now) {
        if (!host()) return;
        var rows = table(Global.getSector(), RECORDS, false);
        for (var entry : rows.entrySet()) {
            var row = new ObjectValue(entry.getValue());
            if (!pendingSolo(row) || !actor.equals(row.getString("actor")) || !round.equals(row.getString("round"))
                    || !permit.isEmpty() && !permit.equals(row.getString("permit"))
                    || !session.sessionId().equals(row.getString("soloSession")) || expired(row, now)) continue;
            boolean ended = !outcome.isEmpty();
            if (!ended && Long.parseLong(row.getString("expires")) - now > SOLO_GRACE / 2) continue;
            if (ended) row.put("combatEnded", outcome);
            row.put("expires", Long.toString(now + SOLO_GRACE));
            entry.setValue(row.toString());
        }
    }

    String soloSourcePermit(String actor, String round, String target) {
        if (!host() || !CoopBattleIdentity.belongsTo(round, session.sessionId(), actor)) return "";
        for (String raw : table(Global.getSector(), RECORDS, false).values()) {
            var row = new ObjectValue(raw);
            if (pendingSolo(row) && actor.equals(row.getString("actor")) && target.equals(row.getString("target"))
                    && round.equals(row.getString("round")) && session.sessionId().equals(row.getString("soloSession")))
                return row.getString("permit");
        }
        return "";
    }

    void reconciledSolo(CoopBattleResult result) {
        if (!host()) return;
        var sector = Global.getSector();
        var rows = table(sector, RECORDS, false);
        for (String target : result.involvedFleetIds()) {
            String permit = soloSourcePermit(result.engagingPlayerId(), result.battleId(), target);
            if (permit.isEmpty()) continue;
            var row = new ObjectValue(rows.get(key(permits.permit(permit), target)));
            if (!"WIN".equals(result.outcome())) {
                release(sector, rows, row);
            } else {
                row.put("soloReturned", true);
                save(rows, row, row.getString("phase"));
                advance(sector, rows, row);
            }
        }
    }

    void keepSolo(String permit, String round, Set<String> targets) {
        var approved = permits.permit(permit);
        if (host() || approved == null || !approved.has("soloStockSession")) return;
        for (String target : targets) {
            if (!authorized(approved, target, round, session.localPlayerId(), session.remotePlayerId())) continue;
            send.accept("", new ObjectValue().put("action", KEEP_SOLO).put("permit", permit)
                    .put("round", round).put("target", target));
            break;
        }
    }

    void sealSoloReturn(String round, Set<String> targets) {
        if (host()) return;
        var pending = table(Global.getSector(), OUTBOX, false);
        for (var entry : pending.entrySet()) {
            var proof = new ObjectValue(entry.getValue());
            if (!round.equals(proof.getString("round")) || !targets.contains(proof.getString("target"))
                    || !proof.has("modifiers")) continue;
            proof.put("returned", true);
            entry.setValue(proof.toString());
            send.accept("", proof);
        }
    }

    private static boolean pendingSolo(ObjectValue row) {
        return row.has("soloSession") && !Set.of("DONE", "REVIEW", "RELEASED").contains(row.getString("phase"));
    }

    private static boolean expired(ObjectValue row, long now) {
        return now >= Long.parseLong(row.getString("expires"));
    }

    private void release(SectorAPI sector, Map<String, String> rows, ObjectValue row) {
        save(rows, row, "RELEASED");
        originals(sector, false).remove(sourceKey(row));
        releaseSolo.accept(row.getString("permit"),row.getString("target"));
    }

    private static boolean nativeExtra(Object extra) {
        return extra == null || extra.getClass() == ExtraSalvage.class && ((ExtraSalvage) extra).cargo != null;
    }

    private static boolean withoutDropTables(CampaignFleetAPI fleet) {
        return fleet.getDropRandom() != null && fleet.getDropRandom().isEmpty()
                && fleet.getDropValue() != null && fleet.getDropValue().isEmpty();
    }

    private static ArrayValue read(CampaignFleetAPI fleet) {
        var cargo = BaseSalvageSpecial.getCombinedExtraSalvage(fleet);
        var items = CoopSharedRewardService.cargoItems(cargo);
        CoopRewardCampaignLedger.validateItems(items);
        return items;
    }

    private void observed(Installed source) {
        recordStockRead(source);
        if (!source.round().equals(table(Global.getSector(), LOCAL_READS, false).get(source.key()))) return;
        var outbox = table(Global.getSector(), OUTBOX, true);
        if (outbox.containsKey(source.key()) || outbox.size() >= 2048) return;
        var body = new ObjectValue().put("action", REPORT).put("permit", source.permit()).put("round", source.round())
                .put("target", source.target());
        var permit = permits.permit(source.permit());
        if (singleNativeRecipient(permit)) {
            var player = Global.getSector().getPlayerFleet();
            if (player == null || player.getStats() == null || player.getStats().getDynamic() == null) return;
            var stats = player.getStats().getDynamic();
            float value = stats.getValue(Stats.BATTLE_SALVAGE_MULT_FLEET) + source.context().getSalvageValueModPlayerShips();
            float fuel = stats.getValue(Stats.FUEL_SALVAGE_VALUE_MULT_FLEET);
            if (!validModifier(value) || !validModifier(fuel)) return;
            body.put("modifiers", new ArrayValue(List.of(value, fuel))).put("returned", false);
        }
        outbox.put(source.key(), body.toString());
        send.accept("", body);
    }

    void observe(FleetEncounterContext context) {
        for (var source : installed) if (source.context() == context) observed(source);
    }

    Consumer<Boolean> withStockDrops(String permit, String round, Map<String, CampaignFleetAPI> opponents,
                                     FleetEncounterContext context, Runnable retainGeneratedCargo) {
        var approved = permits.permit(permit);
        if (host() || !installed.isEmpty() || approved == null) return success -> {};
        var brackets = new ArrayList<Installed>();
        try {
            for (var opponent : opponents.entrySet()) {
                String target = opponent.getKey();
                if (!authorized(approved, target, round, session.localPlayerId(), session.remotePlayerId())) continue;
                String key = key(approved, target);
                var reads = table(Global.getSector(), LOCAL_READS, false);
                if (reads.containsKey(key) || reads.size() + brackets.size() >= 2048) continue;
                String inputs = singleNativeRecipient(approved) ? "" : plan(approved, target);
                var source = prepare(permit, key, target, round, opponent.getValue(), context, inputs);
                if (source != null) brackets.add(source);
            }
        } catch (RuntimeException | LinkageError cannotInstall) {
            brackets.forEach(CoopFixedNpcSalvage::removePrepared);
            throw cannotInstall;
        }
        if (brackets.isEmpty()) return success -> {};
        installed = brackets;
        return success -> {
            if (installed != brackets) return;
            try {
                if (success) {
                    observe(context);
                    if (!localStockReads(permit).isEmpty()) retainGeneratedCargo.run();
                }
            } finally {
                installed = List.of();
                brackets.forEach(CoopFixedNpcSalvage::removePrepared);
            }
        };
    }

    private static Installed prepare(String permit, String key, String target, String round, CampaignFleetAPI fleet,
                                     FleetEncounterContext context, String plan) {
        if (!withoutDropTables(fleet)) return null;
        var memory = fleet.getMemoryWithoutUpdate();
        if (memory == null) return null;
        // A fixed-only source still needs positive evidence that vanilla visited this fleet.
        if (plan.isEmpty()) {
            if (memory.contains(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE) || Global.getFactory() == null) return null;
            var marker = new ExtraSalvage(Global.getFactory().createCargo(false));
            memory.set(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE, marker);
            return new Installed(permit, key, target, round, fleet, context, List.of(), List.of(), marker);
        }
        var stock = CoopStockFleetDropTables.decode(plan);
        var random = stock.random().stream().map(CoopStockFleetDropTables.Drop::nativeInput).toList();
        var value = stock.value().stream().map(CoopStockFleetDropTables.Drop::nativeInput).toList();
        if (random.isEmpty() && value.isEmpty()) return null;
        var bracket = new Installed(permit, key, target, round, fleet, context, random, value, null);
        try {
            fleet.getDropRandom().addAll(random);
            fleet.getDropValue().addAll(value);
        } catch (RuntimeException | LinkageError cannotInstall) {
            removePrepared(bracket);
            throw cannotInstall;
        }
        return bracket;
    }

    private static void removePrepared(Installed bracket) {
        if (!bracket.fleet().getDropRandom().isEmpty()) bracket.fleet().getDropRandom().removeAll(bracket.random());
        if (!bracket.fleet().getDropValue().isEmpty()) bracket.fleet().getDropValue().removeAll(bracket.value());
        var memory = bracket.fleet().getMemoryWithoutUpdate();
        if (bracket.emptyExtra() != null && memory.get(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE) == bracket.emptyExtra())
            memory.unset(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE);
    }

    private static void recordStockRead(Installed bracket) {
        if (withoutDropTables(bracket.fleet()) && (bracket.emptyExtra() == null
                || !bracket.fleet().getMemoryWithoutUpdate().contains(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE))
                && bracket.context().getLastEngagementOutcome() != null
                && bracket.context().didPlayerWinLastEngagement())
            table(Global.getSector(), LOCAL_READS, true).putIfAbsent(bracket.key(), bracket.round());
    }

    Set<String> localStockReads(String permit) {
        var approved = permits.permit(permit);
        if (approved == null || singleNativeRecipient(approved)) return Set.of();
        var candidates = new TreeSet<String>();
        candidates.add(approved.getString("target"));
        if (approved.has("stockWingInputs")) {
            var keys = approved.getJSONObject("stockWingInputs").keys();
            while (keys.hasNext()) candidates.add((String) keys.next());
        }
        var reads = table(Global.getSector(), LOCAL_READS, false);
        candidates.removeIf(target -> {
            String plan = plan(approved, target);
            return plan == null || plan.isEmpty() || !reads.containsKey(key(approved, target));
        });
        return candidates;
    }

    boolean originalSettled(ObjectValue permit, String target) {
        String raw = table(Global.getSector(), RECORDS, false).get(key(permit, target));
        return raw != null && "DONE".equals(new ObjectValue(raw).getString("phase"));
    }

    static boolean sourceFinished(SectorAPI sector, ObjectValue permit, String target) {
        String raw = table(sector, RECORDS, false).get(key(permit, target));
        return raw != null && Set.of("DONE", "REVIEW", "RELEASED").contains(new ObjectValue(raw).getString("phase"));
    }

    static String soloSourceRound(SectorAPI sector, ObjectValue permit, String target) {
        String raw = table(sector, RECORDS, false).get(key(permit, target));
        if (raw == null) return "";
        var row = new ObjectValue(raw);
        return pendingSolo(row) ? row.getString("round") : "";
    }

    boolean canReconcileSolo(CoopBattleResult result) {
        if (!host()) return true;
        for (String raw : table(Global.getSector(), RECORDS, false).values()) {
            var row = new ObjectValue(raw);
            if (pendingSolo(row) && result.battleId().equals(row.getString("round"))
                    && result.engagingPlayerId().equals(row.getString("actor"))
                    && !result.involvedFleetIds().contains(row.getString("target"))) return false;
        }
        return true;
    }

    boolean handle(String action, ObjectValue body, String sender) {
        if (!REPORT.equals(action) && !ACK.equals(action) && !KEEP_SOLO.equals(action)) return false;
        var sector = Global.getSector();
        if (sector == null) return true;
        String permit = body.getString("permit");
        String round = body.getString("round");
        String target = body.getString("target");
        if (!ACK.equals(action) && host()) {
            var peer = session.peerRegistry().find(sender).orElse(null);
            if (peer == null || !peer.handshakeValidated() || !peer.seedLocked() || !service.isPeerConnected(sender)
                    || !session.sessionId().equals(peer.sessionId())
                    || !authorized(permits.permit(permit), target, round, sender, session.localPlayerId())) return true;
            var rows = table(sector, RECORDS, false);
            var raw = rows.get(key(permits.permit(permit), target));
            if (raw == null) return true;
            var row = new ObjectValue(raw);
            if (!sender.equals(row.getString("actor")) || !target.equals(row.getString("target"))
                    || !round.equals(row.getString("round")) || !session.localPlayerId().equals(row.getString("host"))) return true;
            if (KEEP_SOLO.equals(action)) {
                if (pendingSolo(row)) signalSoloRound(permit, sender, round, "", clock.getAsLong());
                return true;
            }
            var approved = permits.permit(permit);
            if (singleNativeRecipient(approved)) {
                if ("RELEASED".equals(row.getString("phase"))) {
                    acknowledge(sender, permit, round, target);
                    return true;
                }
                var modifiers = body.getJSONArray("modifiers");
                if (row.has("soloSession") && (!row.has("combatEnded") || !"WIN".equals(row.getString("combatEnded")))
                        || modifiers.length() != 2
                        || !validModifier((float) modifiers.getDouble(0)) || !validModifier((float) modifiers.getDouble(1))) return true;
                if (row.has("modifiers") && !row.getJSONArray("modifiers").toString().equals(modifiers.toString())) return true;
                row.put("modifiers", modifiers);
                if (body.has("returned") && body.getBoolean("returned")) row.put("nativeReturned", true);
                if (pendingSolo(row)) save(rows, row, row.getString("phase"));
            }
            if ("ARMED".equals(row.getString("phase"))) save(rows, row, "OBSERVED");
            advance(sector, rows, row);
            if (Set.of("DONE", "REVIEW").contains(row.getString("phase"))) acknowledge(sender, permit, round, target);
        } else if (ACK.equals(action) && !host() && session.remotePlayerId().equals(sender)) {
            var approved = permits.permit(permit);
            if (!authorized(approved, target, round, session.localPlayerId(), sender)) return true;
            String key = key(approved, target);
            var outbox = table(sector, OUTBOX, false);
            var pending = outbox.get(key);
            if (pending != null) {
                var row = new ObjectValue(pending);
                if (round.equals(row.getString("round")) && target.equals(row.getString("target"))) outbox.remove(key);
            }
        }
        return true;
    }

    private void acknowledge(String sender, String permit, String round, String target) {
        send.accept(sender, new ObjectValue().put("action", ACK).put("permit", permit).put("round", round).put("target", target));
    }

    private static boolean validModifier(float value) {
        return Float.isFinite(value) && value >= 0 && value <= 100;
    }

    void tick(long now) {
        if (now < nextRetry) return;
        nextRetry = now + 3000;
        var sector = Global.getSector();
        if (sector == null) return;
        if (host()) {
            var rows = table(sector, RECORDS, false);
            for (String raw : List.copyOf(rows.values())) {
                var row = new ObjectValue(raw);
                if (!session.localPlayerId().equals(row.getString("host"))) continue;
                advance(sector, rows, row);
                if (pendingSolo(row) && Set.of("ARMED", "OBSERVED").contains(row.getString("phase"))
                        && expired(row, now)) release(sector, rows, row);
            }
        } else {
            for (String raw : table(sector, OUTBOX, false).values()) {
                var row = new ObjectValue(raw);
                if (authorized(permits.permit(row.getString("permit")), row.getString("target"), row.getString("round"),
                        session.localPlayerId(), session.remotePlayerId())) send.accept("", row);
            }
        }
    }

    private void advance(SectorAPI sector, Map<String, String> rows, ObjectValue row) {
        String phase = row.getString("phase");
        if (Set.of("ARMED", "DONE", "REVIEW", "RELEASED").contains(phase)) return;
        String target = row.getString("target");
        String round = row.getString("round");
        String actor = row.getString("actor");
        String key = sourceKey(row);
        var save = sector.getPersistentData();
        boolean solo = row.has("soloSession");
        Set<String> players;
        if (solo) {
            if (!row.has("soloReturned") || !row.getBoolean("soloReturned")
                    || !row.has("nativeReturned") || !row.getBoolean("nativeReturned")) return;
            players = Set.of(actor);
        } else {
            var committed = CoopEncounterRounds.get(save, round);
            var fact = CoopEncounterRounds.casualties(save, round, target);
            if (committed == null || fact != null && !fact.returnSettled()
                    || !CoopDelegatedBattleCoordinator.settledTargetWin(save, round, actor, target)) return;
            players = committed.players();
        }
        var source = originals(sector, false).get(key);
        if (source == null || !(source.get(0) instanceof CampaignFleetAPI fleet) || !target.equals(fleet.getId())) return;
        var current = sector.getEntityById(target);
        if (current != null && current != fleet) return;
        var memory = fleet.getMemoryWithoutUpdate();
        if (memory == null) return;
        var extra = memory.get(BaseSalvageSpecial.EXTRA_SALVAGE);
        var temp = memory.get(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE);
        var items = row.getJSONArray("items");
        String plan = row.getString("dropPlan");
        var originalRandom = (List<?>) source.get(3);
        var originalValue = (List<?>) source.get(4);
        if ("OBSERVED".equals(phase)) {
            if (extra != source.get(1) || temp != source.get(2) || !samePlan(fleet, plan)
                    || !originalRandom.equals(fleet.getDropRandom()) || !originalValue.equals(fleet.getDropValue())
                    || !items.toString().equals(read(fleet).toString())) {
                save(rows, row, "REVIEW");
                if (solo) releaseSolo.accept(row.getString("permit"),target);
                return;
            }
            if (players.size() == 1 && !plan.isEmpty()) {
                if (!row.has("modifiers")) return;
                row.put("payout", soloPayout(row, fleet, plan));
            }
            var payout = row.has("payout") ? row.getJSONArray("payout") : items;
            if (payout.length() > 0) escrow.hold(row.getString("pool"), players, payout);
            save(rows, row, "CLEARING");
        }
        if ("CLEARING".equals(row.getString("phase"))) {
            if (extra != null && extra != source.get(1) || temp != null && temp != source.get(2)
                    || !originalRandom.containsAll(fleet.getDropRandom()) || !originalValue.containsAll(fleet.getDropValue())) {
                save(rows, row, "REVIEW");
                if (solo) releaseSolo.accept(row.getString("permit"),target);
                return;
            }
            BaseSalvageSpecial.clearExtraSalvage(memory);
            if (!fleet.getDropRandom().isEmpty()) fleet.getDropRandom().clear();
            if (!fleet.getDropValue().isEmpty()) fleet.getDropValue().clear();
            if (memory.contains(BaseSalvageSpecial.EXTRA_SALVAGE) || memory.contains(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE)
                    || !withoutDropTables(fleet)) return;
            save(rows, row, "CLEARED");
            if (items.length() > 0) ListenerUtil.reportExtraSalvageShown(fleet);
        }
        if ("CLEARED".equals(row.getString("phase"))) {
            var payout = row.has("payout") ? row.getJSONArray("payout") : items;
            if (payout.length() > 0) escrow.publish(escrow.hold(row.getString("pool"), players, payout));
            save(rows, row, "DONE");
            originals(sector, true).remove(key);
            if (solo) releaseSolo.accept(row.getString("permit"),target);
        }
    }

    private static ArrayValue soloPayout(ObjectValue row, CampaignFleetAPI fleet, String plan) {
        var memory = fleet.getMemoryWithoutUpdate();
        long seed = memory.contains(MemFlags.SALVAGE_SEED) ? memory.getLong(MemFlags.SALVAGE_SEED)
                : UUID.fromString(row.getString("pool")).getMostSignificantBits();
        var modifiers = row.getJSONArray("modifiers");
        float value = (float) modifiers.getDouble(0), fuel = (float) modifiers.getDouble(1);
        var stock = CoopStockFleetDropTables.decode(plan);
        var generated = com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageEntity.generateSalvage(
                new Random(seed), value, 1f, fuel, stock.value().stream().map(CoopStockFleetDropTables.Drop::nativeInput).toList(),
                stock.random().stream().map(CoopStockFleetDropTables.Drop::nativeInput).toList());
        var payout = BaseSalvageSpecial.getCombinedExtraSalvage(fleet);
        payout.addAll(generated);
        var items = CoopSharedRewardService.cargoItems(payout);
        CoopRewardCampaignLedger.validateItems(items);
        return items;
    }

    private static boolean samePlan(CampaignFleetAPI fleet, String plan) {
        try {
            var observed = CoopStockFleetDropTables.capture(fleet);
            return plan.isEmpty() ? observed.empty() : CoopStockFleetDropTables.decode(plan).equals(observed);
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    private static boolean authorized(ObjectValue permit, String target, String round, String actor, String host) {
        if (permit == null || plan(permit, target) == null || !permit.getBoolean("participantsSealed")
                || !permit.getString("producer").equals(actor) || !permit.getString("authority").equals(host)) return false;
        return permit.has("soloStockSession") ? permit.getString("battle").isEmpty()
                && CoopRewardCampaignLedger.strings(permit.getJSONArray("players")).equals(Set.of(actor))
                && CoopBattleIdentity.belongsTo(round, permit.getString("soloStockSession"), actor)
                : permit.getString("battle").equals(round);
    }

    private static boolean singleNativeRecipient(ObjectValue permit) {
        return permit != null && permit.getJSONArray("players").length() == 1;
    }

    static String plan(ObjectValue permit, String target) {
        if (permit.getString("target").equals(target))
            return !permit.has("stockExtraCargo") || !permit.getBoolean("stockExtraCargo") ? null
                    : permit.has("stockDropInput") ? permit.getString("stockDropInput") : "";
        var wings = permit.has("stockWingInputs") ? permit.getJSONObject("stockWingInputs") : null;
        return wings != null && wings.has(target) ? wings.getString(target) : null;
    }

    private static String key(ObjectValue permit, String target) {
        String id = permit.getString("id");
        return permit.getString("target").equals(target) ? id : id + ":" + target;
    }

    private static String sourceKey(ObjectValue row) {
        return row.has("sourceKey") ? row.getString("sourceKey") : row.getString("permit");
    }

    private static void save(Map<String, String> rows, ObjectValue row, String phase) {
        row.put("phase", phase);
        rows.put(sourceKey(row), row.toString());
    }

    private boolean host() { return service.role() == CoopConnectionRole.HOST; }

    @SuppressWarnings("unchecked")
    private static Map<String, String> table(SectorAPI sector, String key, boolean create) {
        if (sector == null) return Map.of();
        var save = sector.getPersistentData();
        var raw = create ? save.computeIfAbsent(key, ignored -> new LinkedHashMap<>()) : save.get(key);
        return raw instanceof Map<?, ?> map ? (Map<String, String>) map : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<Object>> originals(SectorAPI sector, boolean create) {
        var save = sector.getPersistentData();
        var raw = create ? save.computeIfAbsent(ORIGINALS, ignored -> new LinkedHashMap<>()) : save.get(ORIGINALS);
        return raw instanceof Map<?, ?> map ? (Map<String, List<Object>>) map : Map.of();
    }
}
