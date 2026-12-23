package coop.career;

import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;
import static coop.compat.CoopNexCommandLedger.str;

/** Saved votes for explicit collective diplomacy. The host seals one ballot per native faction. */
final class NexAllianceBallots {
    static final String CARD_PREFIX = "nex-alliance-ballot.";
    private static final String OFFER = CARD_PREFIX + "offer.";

    interface Native {
        Set<String> targets(String actor) throws ReflectiveOperationException;
        Topic topic(String actor, String faction, Set<String> room) throws ReflectiveOperationException;
        boolean submit(Topic topic, Map<String, String> ballots) throws ReflectiveOperationException;
        default boolean submit(String id,Topic topic,Map<String,String> ballots) throws ReflectiveOperationException {
            return submit(topic,ballots);
        }
        default boolean confirmed(String id,Topic topic,Map<String,String> ballots) {return false;}
    }

    enum Motion {
        PEACE("和平", "议和"), WAR("宣战", "宣战");

        final String proposal;
        final String verb;
        Motion(String proposal, String verb) {
            this.proposal = proposal;
            this.verb = verb;
        }
    }

    record Topic(String alliance, String source, String target, String title, Map<String, String> seats,
                 String standing, Motion motion, String oppositeAlliance, Map<String, String> oppositeSeats) {
        Topic {
            if (oppositeAlliance.isEmpty() != oppositeSeats.isEmpty()
                    || !Collections.disjoint(seats.keySet(), oppositeSeats.keySet())
                    || !Collections.disjoint(seats.values(), oppositeSeats.values())) {
                throw new IllegalArgumentException("Invalid alliance electorate");
            }
        }

        Topic(String alliance, String source, String target, String title, Map<String, String> seats,
              String standing, Motion motion) {
            this(alliance, source, target, title, seats, standing, motion, "", Map.of());
        }

        boolean bilateral() { return !oppositeAlliance.isEmpty(); }

        String key() {
            if (!bilateral()) return alliance + "/" + target;
            return "alliance/" + (alliance.compareTo(oppositeAlliance) < 0
                    ? alliance + "/" + oppositeAlliance : oppositeAlliance + "/" + alliance);
        }

        Map<String, Object> wire() {
            return Map.of("alliance", alliance, "source", source, "target", target, "title", title,
                    "seats", seats, "standing", standing, "motion", motion.name(),
                    "oppositeAlliance", oppositeAlliance, "oppositeSeats", oppositeSeats);
        }

        static Topic parse(Object raw) {
            var row = map(raw);
            Motion motion = row.containsKey("motion") ? Motion.valueOf(str(row, "motion")) : Motion.PEACE;
            return new Topic(str(row, "alliance"), str(row, "source"), str(row, "target"), str(row, "title"),
                    entries(row.get("seats")), str(row, "standing"), motion,
                    row.containsKey("oppositeAlliance") ? str(row, "oppositeAlliance") : "",
                    row.containsKey("oppositeSeats") ? entries(row.get("oppositeSeats")) : Map.of());
        }

        String revision() {
            if (bilateral()) return CareerBoard.hash(json(List.of(alliance, source, target, seats, standing, motion.name(),
                    oppositeAlliance, oppositeSeats)));
            return CareerBoard.hash(json(motion == Motion.PEACE ? List.of(alliance, source, target, seats, standing)
                    : List.of(alliance, source, target, seats, standing, motion.name())));
        }

        Map<String, String> electorate() {
            if (!bilateral()) return seats;
            var combined = new TreeMap<>(seats);
            combined.putAll(oppositeSeats);
            return Map.copyOf(combined);
        }

        String seat(String player) {
            return electorate().entrySet().stream().filter(entry -> player.equals(entry.getValue()))
                    .map(Map.Entry::getKey).findFirst().orElse("");
        }
    }

    static boolean passed(Map<String, String> ballots, Set<String> seats) {
        long yes = seats.stream().map(ballots::get).filter("YES"::equals).count();
        long no = seats.stream().map(ballots::get).filter("NO"::equals).count();
        return yes > no;
    }

    private enum State {
        OPEN("等待各势力表决"), APPLYING("原生结果核对中"), PASSED("提议通过"),
        DEFEATED("提议未获多数"), PARTIAL("提议部分通过"), CANCELLED("提议已撤销"), STALE("势力身份或关系已变化"), ARCHIVED("原生结果暂缺，已保留原票"),
        REVIEW("原生结果待核对");

        final String text;
        State(String text) { this.text = text; }

        String label(Motion motion) {
            return this == PASSED || this == DEFEATED || this == PARTIAL ? motion.proposal + text : text;
        }
    }

    private record Proposal(String id, String author, Topic topic, State state, Map<String, String> ballots) {
        boolean reserved() { return state == State.OPEN || state == State.APPLYING || state == State.REVIEW; }

        boolean complete() { return ballots.keySet().equals(topic.electorate().keySet()); }

        Proposal withState(State next) { return new Proposal(id, author, topic, next, ballots); }

        Proposal vote(String faction, String vote) {
            var updated = new TreeMap<>(ballots);
            updated.put(faction, vote);
            return new Proposal(id, author, topic, state, Map.copyOf(updated));
        }

        String wire() {
            return json(Map.of("id", id, "author", author, "topic", topic.wire(), "state", state.name(), "ballots", ballots));
        }

        static Proposal parse(String raw) {
            var row = CoopJson.parseObject(raw);
            return new Proposal(str(row, "id"), str(row, "author"), Topic.parse(row.get("topic")),
                    State.valueOf(str(row, "state")), entries(row.get("ballots")));
        }
    }

    private final String host;
    private final Supplier<Set<String>> participants;
    private final Native diplomacy;
    private final Map<String, String> records;

    NexAllianceBallots(Map<String, Object> save, String host, Supplier<Set<String>> participants, Native diplomacy) {
        this.host = host;
        this.participants = participants;
        this.diplomacy = diplomacy;
        this.records = CareerBoard.table(save, "nexAllianceBallots");
    }

    List<Card> cards(String actor) {
        var room = participants.get();
        if (!room.contains(actor)) return List.of();
        var rows = new ArrayList<Card>();
        var saved = proposals();
        var visible = saved.stream().filter(proposal -> host.equals(actor) || !proposal.topic.seat(actor).isEmpty()).toList();
        int history = 0;
        for (int index = visible.size() - 1; index >= 0; index--) {
            var proposal = visible.get(index);
            if (proposal.reserved() || history++ < 32) rows.add(card(actor, proposal, room));
        }
        try {
            for (String target : diplomacy.targets(actor).stream().sorted().toList()) {
                Topic topic = diplomacy.topic(actor, target, room);
                if (topic == null || blocked(saved, topic)) continue;
                rows.add(offerCard(actor, topic));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            CoopLog.debug(getClass(), "Nex alliance proposal catalogue unavailable: " + ex.getClass().getSimpleName());
        }
        return rows;
    }

    String act(String actor, Card offered, String choice) {
        var room = participants.get();
        if (!room.contains(actor)) return "当前玩家无联盟提议权限";
        try {
            if (offered.id().startsWith(OFFER) && choice.equals("PROPOSE")) {
                String target = offered.id().substring(OFFER.length());
                Topic topic = diplomacy.topic(actor, target, room);
                var existing = proposals();
                if (topic == null || !offered.revision().equals(offerCard(actor, topic).revision())
                        || blocked(existing, topic)) {
                    return "联盟提议条件已变化";
                }
                var proposal = new Proposal(UUID.randomUUID().toString(), actor, topic, State.OPEN, Map.of(topic.source, "YES"));
                save(proposal);
                return topic.motion.proposal + "提议已保存，发起势力投赞成";
            }
            var proposal = load(offered.id().substring(CARD_PREFIX.length()));
            if (proposal == null || proposal.state != State.OPEN && proposal.state != State.REVIEW) return "表决已结束";
            var current = card(actor, proposal, room);
            if (!current.revision().equals(offered.revision())
                    || current.choices().stream().noneMatch(option -> choice.equals(option.id()))) return "表决权限或版本已变化";
            if (proposal.state==State.REVIEW) {
                if ("ARCHIVE".equals(choice)) {save(proposal.withState(State.ARCHIVED));return State.ARCHIVED.text;}
                if ("RECHECK".equals(choice) && diplomacy.confirmed(proposal.id,proposal.topic,proposal.ballots)) {
                    var result=result(proposal);
                    save(proposal.withState(result));
                    return result.label(proposal.topic.motion);
                }
                return "保留原选票，等待同一议案的原生结局";
            }
            if ("CANCEL".equals(choice)) {
                save(proposal.withState(State.CANCELLED));
                return State.CANCELLED.text;
            }
            if ("APPROVE".equals(choice)) return approve(proposal);
            save(proposal.vote(proposal.topic.seat(actor), choice));
            return "本人势力的表决已保存";
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Nex alliance ballot needs validation", ex);
            return "原生联盟状态待核对";
        }
    }

    void advance() {
        for (Proposal proposal : proposals()) {
            if (proposal.state==State.APPLYING || proposal.state==State.REVIEW) {
                if (diplomacy.confirmed(proposal.id,proposal.topic,proposal.ballots)) save(proposal.withState(result(proposal)));
                else if (proposal.state==State.APPLYING) save(proposal.withState(State.REVIEW));
            }
        }
    }

    private String approve(Proposal proposal) throws ReflectiveOperationException {
        save(proposal.withState(State.APPLYING));
        boolean applied = diplomacy.submit(proposal.id,proposal.topic,proposal.ballots);
        State state = applied || diplomacy.confirmed(proposal.id,proposal.topic,proposal.ballots) ? result(proposal) : State.REVIEW;
        save(proposal.withState(state));
        return state.label(proposal.topic.motion);
    }

    private static State result(Proposal proposal) {
        var topic=proposal.topic;
        boolean left=passed(proposal.ballots,topic.seats.keySet());
        boolean right=topic.bilateral()?passed(proposal.ballots,topic.oppositeSeats.keySet()):left;
        return left!=right?State.PARTIAL:left?State.PASSED:State.DEFEATED;
    }

    private Card card(String actor, Proposal proposal, Set<String> room) {
        Topic topic = proposal.topic;
        List<Choice> choices = new ArrayList<>();
        State display = proposal.state;
        if (proposal.state == State.OPEN) {
            if (host.equals(actor)) choices.add(new Choice("CANCEL", "房主撤销提议"));
            if (stillCurrent(proposal, room)) {
                String seat = topic.seat(actor);
                if (!seat.isEmpty() && !proposal.ballots.containsKey(seat)) {
                    choices.add(new Choice("YES", "赞成" + topic.motion.proposal));
                    choices.add(new Choice("NO", "反对" + topic.motion.proposal));
                    choices.add(new Choice("ABSTAIN", "弃权"));
                }
                if (host.equals(actor) && proposal.complete()) choices.add(new Choice("APPROVE", "房主提交原生表决"));
            } else {
                display = State.STALE;
            }
        }
        if (proposal.state==State.REVIEW && host.equals(actor)) {
            choices.add(new Choice("RECHECK","核对原生结算和原选票"));
            choices.add(new Choice("ARCHIVE","保留原选票并释放议题"));
        }
        String detail = "原生势力票已记录 " + proposal.ballots.size() + " / " + topic.electorate().size();
        if (proposal.state == State.PASSED || proposal.state == State.DEFEATED || proposal.state == State.PARTIAL) {
            if (topic.bilateral()) detail += " · 发起方" + (passed(proposal.ballots, topic.seats.keySet()) ? "通过" : "未通过")
                    + " · 对方" + (passed(proposal.ballots, topic.oppositeSeats.keySet()) ? "通过" : "未通过");
            detail += " · " + proposal.ballots;
        }
        String revision = CareerBoard.hash(json(List.of(proposal.id, topic.revision(), actor, display.name(),
                choices.stream().map(Choice::id).toList())));
        return new Card(CARD_PREFIX + proposal.id, 9, topic.title, detail, proposal.author, topic.target,
                display.label(topic.motion), revision, choices);
    }

    private boolean stillCurrent(Proposal proposal, Set<String> room) {
        try {
            Topic current = diplomacy.topic(proposal.author, proposal.topic.target, room);
            return current != null && proposal.topic.revision().equals(current.revision());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static Card offerCard(String actor, Topic topic) {
        String detail = topic.bilateral() ? "各自代表本方原生势力，两支联盟分别表决"
                : "由联盟内各玩家代表自己的原生势力作出决定";
        return Card.of(OFFER + topic.target, 9, topic.title, detail,
                actor, topic.target, "可提出" + topic.motion.proposal + "议案", topic.revision(),
                List.of(new Choice("PROPOSE", "提交" + topic.motion.proposal + "提议")));
    }

    private static boolean blocked(List<Proposal> proposals, Topic topic) {
        return proposals.stream().anyMatch(proposal -> proposal.reserved() && proposal.topic.key().equals(topic.key()));
    }

    private List<Proposal> proposals() { return records.values().stream().map(Proposal::parse).toList(); }

    private Proposal load(String id) {
        String raw = records.get(id);
        return raw == null ? null : Proposal.parse(raw);
    }

    private void save(Proposal value) { records.put(value.id, value.wire()); }

    private static Map<String, String> entries(Object raw) {
        return map(raw).entrySet().stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> (String) entry.getValue()));
    }
}
