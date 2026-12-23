package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;

/** Keeps the effect of an authenticated personal action on its actor's native standing. */
public final class CoopPersonalReputation {
    private static final String SAVE_PREFIX = "coop.personalReputation.v1.";
    private static final int CAPACITY = 2048;
    private static final ThreadLocal<Target> MUTATING = new ThreadLocal<>();
    private static final ThreadLocal<java.util.Set<Target>> NATIVE_PERSONAL = new ThreadLocal<>();

    private record Target(SectorAPI sector, CoopRepDelta.TargetType type, String id) { }
    private enum State { APPLYING, APPLIED, REVIEW, UNCERTAIN, RETRY }

    private record Receipt(String fingerprint, String target, float before, float after, State state) {
        String encode() {
            return CoopNexCommandLedger.json(Map.of("proof", fingerprint, "target", target, "before",
                    Float.toString(before), "after", Float.toString(after), "state", state.name()));
        }

        Receipt at(State next) { return new Receipt(fingerprint, target, before, after, next); }

        static Receipt read(String raw) {
            var data = CoopJson.parseObject(raw);
            return new Receipt((String) data.get("proof"), (String) data.get("target"),
                    Float.parseFloat((String) data.get("before")), Float.parseFloat((String) data.get("after")),
                    State.valueOf((String) data.get("state")));
        }
    }

    private CoopPersonalReputation() { }

    public static String applyFaction(SectorAPI sector, String actor, String receiptId, String fingerprint,
                                      String factionId, float delta, RepLevel limit) {
        if (sector == null || sector != Global.getSector()) return "WAIT";
        var player = sector.getPlayerFaction();
        var faction = sector.getFaction(factionId);
        if (player == null || faction == null || player == faction) return "WAIT";
        return apply(new Target(sector, CoopRepDelta.TargetType.FACTION, factionId), actor, receiptId, fingerprint,
                delta, limit, () -> player.getRelationship(factionId),
                () -> sector.adjustPlayerReputation(envelope(delta, limit), factionId) != null);
    }

    public static String spendFactionFavor(SectorAPI sector, String actor, String receiptId, String fingerprint,
                                           String factionId, float cost, RepLevel minimum) {
        if (sector == null || sector != Global.getSector() || sector.getFaction(factionId) == null) return "WAIT";
        if (!rows(sector, actor, false).containsKey(receiptId)
                && !sector.getFaction(factionId).isAtWorst(com.fs.starfarer.api.impl.campaign.ids.Factions.PLAYER, minimum))
            return "REFUSED";
        return applyFaction(sector, actor, receiptId, fingerprint, factionId, -cost, null);
    }

    public static String applyPerson(SectorAPI sector, String actor, String receiptId, String fingerprint,
                                     PersonAPI person, float delta, RepLevel limit) {
        return capturePerson(sector, actor, receiptId, fingerprint, person, delta, limit,
                () -> sector.adjustPlayerReputation(envelope(delta, limit), person) != null);
    }

    public static String capturePerson(SectorAPI sector, String actor, String receiptId, String fingerprint,
                                       PersonAPI person, float delta, RepLevel limit, BooleanSupplier stock) {
        if (sector == null || sector != Global.getSector() || person == null || person == sector.getPlayerPerson()
                || person.getId() == null || person.getId().isBlank() || person.getRelToPlayer() == null) return "WAIT";
        return apply(new Target(sector, CoopRepDelta.TargetType.PERSON, person.getId()), actor, receiptId, fingerprint,
                delta, limit, () -> person.getRelToPlayer().getRel(), stock);
    }

    private static String apply(Target target, String actor, String id, String fingerprint, float delta, RepLevel limit,
                                DoubleSupplier read, BooleanSupplier stock) {
        if (!Float.isFinite(delta) || actor == null || actor.isBlank() || target.sector().getPersistentData() == null)
            return "REVIEW";
        if (MUTATING.get() != null) return "WAIT";
        var rows = rows(target.sector(), actor, true);
        String key = CoopRepDelta.relationshipKey(target.type(), target.id());
        float standing = (float) read.getAsDouble();
        if (!Float.isFinite(standing)) return "WAIT";
        Receipt row;
        if (!rows.containsKey(id)) {
            if (rows.size() >= CAPACITY) return "REVIEW";
            row = new Receipt(fingerprint, key, standing, expected(standing, delta, limit), State.APPLYING);
            rows.put(id, row.encode());
        } else {
            row = Receipt.read(rows.get(id));
            if (!fingerprint.equals(row.fingerprint()) || !key.equals(row.target())) return "REVIEW";
            // A later total, including a host refresh, cannot prove who made an
            // interrupted adjustment. Only an immediate, unchanged readback permits retry.
            if (row.state() == State.APPLIED) return "APPLIED";
            if (row.state() != State.RETRY) return "REVIEW";
            row=new Receipt(fingerprint,key,standing,expected(standing,delta,limit),State.APPLYING);
            rows.put(id,row.encode());
        }

        boolean complete;
        MUTATING.set(target);
        try {
            complete = stock.getAsBoolean();
        } catch (RuntimeException | LinkageError failure) {
            // Seal the original move before any later diplomacy event changes the same relationship.
            State outcome=State.UNCERTAIN;
            try {
                float observed=(float)read.getAsDouble();
                if (!same(row.before(),row.after()) && same(observed,row.after())) outcome=State.APPLIED;
                else if (!same(row.before(),row.after()) && same(observed,row.before())) outcome=State.RETRY;
            } catch (RuntimeException | LinkageError unreadable) { /* Keep isolated. */ }
            save(rows,id,row,outcome);
            throw failure;
        } finally {
            MUTATING.remove();
        }
        if (!complete || !same((float) read.getAsDouble(), row.after())) return save(rows, id, row, State.REVIEW);
        return save(rows, id, row, State.APPLIED);
    }

    static boolean isMutating(SectorAPI sector, CoopRepDelta.TargetType type, String id) {
        var target = MUTATING.get();
        var nativeTargets = NATIVE_PERSONAL.get();
        return target != null && target.sector() == sector && target.type() == type && target.id().equals(id)
                || nativeTargets != null && nativeTargets.contains(new Target(sector, type, id));
    }

    static boolean captureNativePair(SectorAPI sector, String actor, String action, PersonAPI person,
                                     String faction, Runnable original) {
        return captureNativePair(sector, actor, action, person, faction, false, original);
    }

    public static boolean captureNativeCoreTurnIn(SectorAPI sector, String actor, PersonAPI officer, Runnable original) {
        if (officer == null || officer.getFaction() == null) return false;
        return captureNativePair(sector, actor, "aiCoreTurnIn", officer, officer.getFaction().getId(), true, original);
    }

    private static boolean captureNativePair(SectorAPI sector, String actor, String action, PersonAPI person,
                                             String faction, boolean repeatable, Runnable original) {
        if (sector == null || sector != Global.getSector() || actor == null || actor.isBlank()
                || sector.getPersistentData() == null || sector.getPlayerFaction() == null || faction == null
                || sector.getFaction(faction) == null || NATIVE_PERSONAL.get() != null || MUTATING.get() != null)
            return false;
        var receipts = rows(sector, actor, true);
        String factionReceipt = action + ".faction" + (repeatable ? "." + faction : "");
        String personReceipt = action + ".person" + (repeatable && person != null ? "." + person.getId() : "");
        if (!repeatable && (receipts.containsKey(factionReceipt) || receipts.containsKey(personReceipt) || receipts.size() > CAPACITY - 2))
            return false;
        var targets = new java.util.LinkedHashSet<Target>();
        targets.add(new Target(sector, CoopRepDelta.TargetType.FACTION, faction));
        float priorFaction = sector.getPlayerFaction().getRelationship(faction);
        float priorPerson = 0;
        if (person != null) {
            if (person.getId() == null || person.getId().isBlank() || person.getRelToPlayer() == null) return false;
            targets.add(new Target(sector, CoopRepDelta.TargetType.PERSON, person.getId()));
            priorPerson = person.getRelToPlayer().getRel();
        }
        if (!Float.isFinite(priorFaction) || !Float.isFinite(priorPerson)) return false;
        NATIVE_PERSONAL.set(java.util.Set.copyOf(targets));
        try { original.run(); }
        finally {
            NATIVE_PERSONAL.remove();
            recordNative(receipts, factionReceipt, CoopRepDelta.TargetType.FACTION, faction,
                    priorFaction, sector.getPlayerFaction().getRelationship(faction), repeatable);
            if (person != null)
                recordNative(receipts, personReceipt, CoopRepDelta.TargetType.PERSON, person.getId(),
                        priorPerson, person.getRelToPlayer().getRel(), repeatable);
        }
        return true;
    }

    private static void recordNative(Map<String, String> receipts, String action, CoopRepDelta.TargetType kind, String id,
                                     float before, float after, boolean repeatable) {
        if (!Float.isFinite(after)) return;
        if (repeatable) {
            if (same(before, after)) return;
            String previous = receipts.get(action);
            float delta = after - before;
            if (previous != null) {
                var recorded = Receipt.read(previous);
                delta += recorded.after() - recorded.before();
            }
            before = 0f;
            after = delta;
        }
        var fact = new Receipt(action, CoopRepDelta.relationshipKey(kind, id), before, after, State.APPLIED);
        receipts.put(action, fact.encode());
    }

    static boolean hasPersonalStanding(SectorAPI sector, String actor, CoopRepDelta.TargetType type, String id) {
        String key = CoopRepDelta.relationshipKey(type, id);
        for (String raw : rows(sector, actor, false).values()) {
            if (key.equals(Receipt.read(raw).target())) return true;
        }
        return false;
    }

    static float project(SectorAPI sector, String actor, CoopRepDelta.TargetType type, String id,
                         float canonical, float live) {
        String key = CoopRepDelta.relationshipKey(type, id);
        var rows = rows(sector, actor, false);
        float offset = 0f;
        var iterator = rows.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var row = Receipt.read(entry.getValue());
            if (!key.equals(row.target())) continue;
            // Quarantine only this actor/target. Do not erase a half-written change
            // or manufacture a receipt while projecting the shared reputation.
            if (row.state()!=State.APPLIED && row.state()!=State.RETRY) return live;
            if (row.state() == State.APPLIED) offset += row.after() - row.before();
        }
        return Math.max(-1f, Math.min(1f, canonical + offset));
    }

    private static RepActionEnvelope envelope(float delta, RepLevel limit) {
        var impact = new CustomRepImpact();
        impact.delta = delta;
        impact.limit = limit;
        return new RepActionEnvelope(RepActions.CUSTOM, impact, null, null, false, true);
    }

    /** RC8 CoreReputationPlugin rounding and Relationship/Faction directional bounds. */
    private static float expected(float before, float raw, RepLevel limit) {
        float delta = Math.round(raw * 100f) / 100f;
        if (raw != 0f && delta == 0f) delta = Math.copySign(.01f, raw);
        if (delta > 0f) {
            if (limit == null) limit = RepLevel.COOPERATIVE;
            float ceiling = limit.isNegative() ? -limit.getMin() - .01f : limit.getMax();
            return Math.max(before, Math.min(ceiling, before + delta));
        }
        if (delta < 0f) {
            if (limit == null) limit = RepLevel.VENGEFUL;
            float floor = limit.isPositive() ? limit.getMin() + .01f : -limit.getMax();
            return Math.min(before, Math.max(floor, before + delta));
        }
        return before;
    }

    private static boolean same(float a, float b) { return Math.abs(a - b) < .00001f; }

    private static String save(Map<String, String> rows, String id, Receipt receipt, State state) {
        rows.put(id, receipt.at(state).encode());
        return state.name();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> rows(SectorAPI sector, String actor, boolean create) {
        if (sector == null || actor == null || actor.isBlank() || sector.getPersistentData() == null) return Map.of();
        var save = sector.getPersistentData();
        String key = SAVE_PREFIX + actor;
        Object raw = create ? save.computeIfAbsent(key, ignored -> new LinkedHashMap<String, String>()) : save.get(key);
        return raw instanceof Map<?, ?> ? (Map<String, String>) raw : Map.of();
    }
}
