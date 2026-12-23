package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.compat.CoopNativeAllianceVoteHook;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;
import static coop.compat.CoopNexCommandLedger.str;

/** Persists ballots for native NPC motions until Nex can tally its original vote once. */
final class NexAutomaticAllianceBallots implements CoopNativeAllianceVoteHook.Gate {
    static final String PREFIX = "nex-automatic-alliance-ballot.";
    private static final long WINDOW = 45_000L;
    private static final int OPEN_LIMIT = 8;
    private static final int HISTORY_LIMIT = 128;
    private static final Set<String> CHOICES = Set.of("YES", "NO", "ABSTAIN");
    private static final List<CareerBoard.Choice> OPTIONS = List.of(new CareerBoard.Choice("YES", "赞成"),
            new CareerBoard.Choice("NO", "反对"), new CareerBoard.Choice("ABSTAIN", "弃权"));

    private enum State {
        OPEN("等待联盟成员表决"), APPLYING("原版正在表决"), DONE("原版表决已提交"),
        STALE("原版议案已失效"), ARCHIVED("保留原选票，已释放议题"), REVIEW("原版结算待核对");
        final String label;
        State(String label) { this.label = label; }
    }

    record Snapshot(String key, String label, Map<String, String> seats) {
        Snapshot { seats = Map.copyOf(seats); }
    }

    interface Native {
        Snapshot snapshot(String source, String target, boolean war, Set<String> room) throws ReflectiveOperationException;
        void commit(String source, String target, boolean war, Map<String, String> ballots);
        default void commit(String id,String source,String target,boolean war,Map<String,String> ballots) {commit(source,target,war,ballots);}
        default boolean confirmed(String id) {return false;}
    }

    private record Pending(String id, String source, String target, boolean war, Snapshot snapshot,
                           long received, State state, Map<String, String> choices) {
        Pending next(State updated, Map<String, String> votes) {
            return new Pending(id, source, target, war, snapshot, received, updated, Map.copyOf(votes));
        }

        String faction(String player) {
            return snapshot.seats.entrySet().stream().filter(entry -> player.equals(entry.getValue()))
                    .map(Map.Entry::getKey).findFirst().orElse("");
        }

        boolean samePair(String first, String second) {
            return (source.equals(first) && target.equals(second)) || (target.equals(first) && source.equals(second));
        }

        String wire() {
            return json(Map.of("id", id, "source", source, "target", target, "war", war ? 1 : 0,
                    "key", snapshot.key, "label", snapshot.label, "seats", snapshot.seats, "received", received,
                    "state", state.name(), "choices", choices));
        }

        static Pending decode(String raw) {
            var row = CoopJson.parseObject(raw);
            return new Pending(str(row, "id"), str(row, "source"), str(row, "target"),
                    ((Number) row.get("war")).intValue() == 1,
                    new Snapshot(str(row, "key"), str(row, "label"), stringMap(row.get("seats"))),
                    ((Number) row.get("received")).longValue(), State.valueOf(str(row, "state")), stringMap(row.get("choices")));
        }
    }

    private final SectorAPI sector;
    private final String host;
    private final Supplier<Set<String>> room;
    private final BooleanSupplier active;
    private final LongSupplier clock;
    private final Native nativeVote;
    private final Map<String, String> ledger;

    NexAutomaticAllianceBallots(SectorAPI sector, String host, Supplier<Set<String>> room,
                                BooleanSupplier active, LongSupplier clock, Native nativeVote) {
        this.sector = sector;
        this.host = host;
        this.room = room;
        this.active = active;
        this.clock = clock;
        this.nativeVote = nativeVote;
        ledger = CareerBoard.table(sector.getPersistentData(), "nexAutomaticAllianceBallots." + CareerBoard.hash(host));
    }

    void attach() { CoopNativeAllianceVoteHook.attach(this); }

    void release() {
        CoopNativeAllianceVoteHook.detach(this);
        if (Global.getSector() == sector) advance(true);
    }

    @Override public boolean offer(String source, String target, boolean war) {
        if (Global.getSector() != sector || !active.getAsBoolean()) return false;
        try {
            var snapshot = nativeVote.snapshot(source, target, war, room.get());
            if (snapshot == null || snapshot.seats.isEmpty()) return false;
            var pending = entries();
            long open = 0;
            for (var motion : pending) {
                if (motion.state != State.OPEN) continue;
                if (!motion.samePair(source, target)) {
                    open++;
                    continue;
                }
                if (motion.war == war && motion.snapshot.equals(snapshot)) return true;
                save(motion.next(State.STALE, motion.choices));
            }
            if (open >= OPEN_LIMIT) return false;
            if (ledger.size() >= HISTORY_LIMIT) {
                var oldest = pending.stream().filter(row -> row.state == State.DONE || row.state == State.STALE)
                        .findFirst().orElse(null);
                if (oldest == null) return false;
                ledger.remove(oldest.id);
            }
            save(new Pending(UUID.randomUUID().toString(), source, target, war, snapshot, clock.getAsLong(), State.OPEN, Map.of()));
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Cannot present the native automatic alliance vote", ex);
            return false;
        }
    }

    List<CareerBoard.Card> cards(String actor) {
        if (!room.get().contains(actor)) return List.of();
        return entries().stream().filter(row -> host.equals(actor) || !row.faction(actor).isEmpty())
                .map(row -> card(actor, row)).toList();
    }

    String act(String actor, CareerBoard.Card offered, String choice) {
        if (!active.getAsBoolean() || !room.get().contains(actor)) return "当前无法表决";
        String raw = ledger.get(offered.id().substring(PREFIX.length()));
        if (raw == null) return "表决已结束";
        var row = Pending.decode(raw);
        var live=card(actor,row);
        if (row.state==State.REVIEW && host.equals(actor) && live.revision().equals(offered.revision())
                && live.choices().stream().anyMatch(option->choice.equals(option.id()))) {
            if ("ARCHIVE".equals(choice)) {save(row.next(State.ARCHIVED,row.choices));return State.ARCHIVED.label;}
            if (nativeVote.confirmed(row.id)) {save(row.next(State.DONE,row.choices));return State.DONE.label;}
            return "原议案暂缺结算凭据";
        }
        if (!CHOICES.contains(choice) || !current(row, actor) || !live.revision().equals(offered.revision())) return "表决权限或版本已变化";
        var ballots = new TreeMap<>(row.choices);
        ballots.put(row.faction(actor), choice);
        save(row.next(State.OPEN, ballots));
        return "本人原版势力的选票已保存";
    }

    void advance() {
        if (Global.getSector() == sector) advance(!active.getAsBoolean());
    }

    private void advance(boolean finish) {
        for (var motion : entries()) {
            if (motion.state==State.APPLYING || motion.state==State.REVIEW) {
                if (nativeVote.confirmed(motion.id)) save(motion.next(State.DONE,motion.choices));
                else if (motion.state==State.APPLYING) save(motion.next(State.REVIEW,motion.choices));
            }
            if (motion.state != State.OPEN) continue;
            try {
                var current = nativeVote.snapshot(motion.source, motion.target, motion.war, eligibleRoom(motion));
                if (current == null) {
                    save(motion.next(State.STALE, motion.choices));
                    continue;
                }
                boolean matches = motion.snapshot.equals(current);
                if (!finish && matches && clock.getAsLong() < motion.received + WINDOW
                        && !motion.choices.keySet().equals(motion.snapshot.seats.keySet())) continue;
                var votes = new TreeMap<String, String>();
                if (motion.snapshot.key.equals(current.key)) for (var entry : motion.choices.entrySet()) {
                    if (Objects.equals(motion.snapshot.seats.get(entry.getKey()), current.seats.get(entry.getKey()))) {
                        votes.put(entry.getKey(), entry.getValue());
                    }
                }
                save(motion.next(State.APPLYING, votes));
                nativeVote.commit(motion.id,motion.source, motion.target, motion.war, votes);
                save(motion.next(State.DONE, votes));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                save(motion.next(State.REVIEW, motion.choices));
                CoopLog.warn(getClass(), "Native automatic alliance vote needs reconciliation", ex);
            }
        }
    }

    private boolean current(Pending row, String actor) {
        String faction = row.faction(actor);
        if (row.state != State.OPEN || clock.getAsLong() >= row.received + WINDOW
                || faction.isEmpty() || row.choices.containsKey(faction)) return false;
        try {
            return row.snapshot.equals(nativeVote.snapshot(row.source, row.target, row.war, eligibleRoom(row)));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            return false;
        }
    }

    private Set<String> eligibleRoom(Pending row) {
        var eligible = new HashSet<>(room.get());
        for (String voted : row.choices.keySet()) {
            String owner = row.snapshot.seats.get(voted);
            if (owner != null) eligible.add(owner);
        }
        return eligible;
    }

    private CareerBoard.Card card(String actor, Pending row) {
        List<CareerBoard.Choice> choices = current(row, actor) ? OPTIONS : List.of();
        if (row.state==State.REVIEW && host.equals(actor)) choices=List.of(
                new CareerBoard.Choice("RECHECK","核对原生结算和原选票"),
                new CareerBoard.Choice("ARCHIVE","保留原选票并释放议题"));
        String detail = "已记录玩家势力选票 " + row.choices.size() + " / " + row.snapshot.seats.size();
        if (row.state == State.DONE) detail += " · " + new TreeMap<>(row.choices);
        String revision = CareerBoard.hash(json(List.of(row.id, row.snapshot.key, actor, row.faction(actor),
                row.state.name(), choices.stream().map(CareerBoard.Choice::id).toList())));
        return new CareerBoard.Card(PREFIX + row.id, 9, row.snapshot.label, detail, row.source, row.target,
                row.state.label, revision, choices);
    }

    private List<Pending> entries() {
        var result = new ArrayList<Pending>();
        for (String encoded : ledger.values()) result.add(Pending.decode(encoded));
        return result;
    }

    private void save(Pending motion) { ledger.put(motion.id, motion.wire()); }

    private static Map<String, String> stringMap(Object value) {
        var result = new TreeMap<String, String>();
        for (var entry : map(value).entrySet()) result.put(entry.getKey(), (String) entry.getValue());
        return Map.copyOf(result);
    }
}
