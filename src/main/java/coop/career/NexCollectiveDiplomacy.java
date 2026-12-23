package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.career.NexAllianceBallots.Motion;
import coop.compat.CoopNexPublicAccess;
import coop.compat.CoopNativeAllianceVoteHook;
import coop.compat.CoopNexerelinCompat;
import coop.config.CoopNexVersions;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexPublicAccess.invoke;

final class NexCollectiveDiplomacy implements NexAllianceBallots.Native, NexAutomaticAllianceBallots.Native {
    private static final String MANAGER = "exerelin.campaign.AllianceManager";
    private static final String FACTIONS = "exerelin.campaign.SectorManager";
    private static final String DIPLOMACY = "exerelin.campaign.DiplomacyManager";
    private static final String FACTION_RULES = "exerelin.utilities.NexFactionConfig";
    private static final String VASSALS = "exerelin.campaign.diplomacy.VassalManager";
    private static final String VOTER = "exerelin.campaign.alliances.AllianceVoter";
    private static final String RULES = "exerelin.utilities.NexConfig";
    private final SectorAPI sector;
    private final String host;

    NexCollectiveDiplomacy(SectorAPI sector, String host) {
        this.sector = sector;
        this.host = host;
    }

    @Override
    public NexAutomaticAllianceBallots.Snapshot snapshot(String source, String target, boolean war, Set<String> room)
            throws ReflectiveOperationException {
        if (!CoopNativeAllianceVoteHook.available() || !ready() || !validId(source) || !validId(target)
                || source.equals(target)) return null;
        var first = sector.getFaction(source);
        var second = sector.getFaction(target);
        if (first == null || second == null || first.isHostileTo(target) != war) return null;
        Object a = alliance(source), b = alliance(target);
        if (a == b) return null;
        Object vassals = invoke(type(VASSALS), "getInstance");
        if (vassals == null) return null;
        var left = automaticRoster(a, vassals);
        var right = automaticRoster(b, vassals);
        if (left == null || right == null || !Collections.disjoint(left.members.keySet(), right.members.keySet())) return null;
        var seats = new TreeMap<String, String>();
        var duplicate = new TreeSet<String>();
        for (String actor : room) {
            String id = faction(actor);
            if (id == null || id.equals(source) || id.equals(target)) continue;
            if (!"".equals(left.members.get(id)) && !"".equals(right.members.get(id))) continue;
            if (seats.putIfAbsent(id, actor) != null) duplicate.add(id);
        }
        duplicate.forEach(seats::remove);
        String key = CareerBoard.hash(json(List.of(left.id, left.members, right.id, right.members)));
        String title = "原版" + (war ? "宣战" : "议和") + "表决 · " + label(first.getDisplayName()) + " / " + label(second.getDisplayName());
        return new NexAutomaticAllianceBallots.Snapshot(key, title, seats);
    }

    private record AutomaticRoster(String id, Map<String, String> members) {}

    private static AutomaticRoster automaticRoster(Object alliance, Object vassals) throws ReflectiveOperationException {
        if (alliance == null) return new AutomaticRoster("", Map.of());
        String id = (String) CoopNexPublicAccess.field(alliance, "uuId");
        if (!validId(id) || !(invoke(alliance, "getMembersSorted") instanceof Collection<?> members)
                || members.isEmpty()) return null;
        var map = new TreeMap<String, String>();
        for (Object entry : members) {
            if (!(entry instanceof String member) || !validId(member) || alliance(member) != alliance) return null;
            boolean vassal = Boolean.TRUE.equals(invoke(vassals, "isVassal", member));
            if (map.putIfAbsent(member, vassal ? "vassal" : "") != null) return null;
        }
        return new AutomaticRoster(id, map);
    }

    @Override public void commit(String source, String target, boolean war, Map<String, String> ballots) {
        CoopNativeAllianceVoteHook.commit(source, target, war, ballots);
    }

    @Override public void commit(String id,String source,String target,boolean war,Map<String,String> ballots) {
        var prior=NexBallotEvidence.before(sector);
        try {
            commit(source,target,war,ballots);
        } finally {
            try {
                String a=allianceId(alliance(source)),b=allianceId(alliance(target));
                var seen=NexBallotEvidence.emitted(sector,prior,war);
                if ((!a.isEmpty() || !b.isEmpty()) && (a.isEmpty() || seen.containsKey(NexBallotEvidence.key(a,b.isEmpty()?target:b)))
                        && (b.isEmpty() || seen.containsKey(NexBallotEvidence.key(b,a.isEmpty()?source:a))))
                    proofs().put(id,"automatic");
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                coop.util.CoopLog.debug(getClass(),"Native automatic vote receipt unavailable");
            }
        }
    }

    private static String allianceId(Object alliance) throws ReflectiveOperationException {
        return alliance==null?"":(String)CoopNexPublicAccess.field(alliance,"uuId");
    }

    private Map<String,String> proofs() {return CareerBoard.table(sector.getPersistentData(),"nexBallotNativeProofs");}

    @Override public boolean confirmed(String id) {return "automatic".equals(proofs().get(id));}

    @Override public boolean submit(String id,NexAllianceBallots.Topic topic,Map<String,String> votes) throws ReflectiveOperationException {
        var prior=NexBallotEvidence.before(sector);
        try {
            return submit(topic,votes);
        } finally {
            var value=NexBallotEvidence.emitted(sector,prior,topic.motion()==Motion.WAR);
            boolean left=NexAllianceBallots.passed(votes,topic.seats().keySet());
            String first=NexBallotEvidence.key(topic.alliance(),topic.bilateral()?topic.oppositeAlliance():topic.target());
            if (Boolean.valueOf(left).equals(value.get(first)) && (!topic.bilateral() || Boolean.valueOf(
                    NexAllianceBallots.passed(votes,topic.oppositeSeats().keySet())).equals(value.get(
                            NexBallotEvidence.key(topic.oppositeAlliance(),topic.alliance())))))
                proofs().put(id,topic.revision());
        }
    }

    @Override public boolean confirmed(String id,NexAllianceBallots.Topic topic,Map<String,String> votes) {
        return topic.revision().equals(proofs().get(id));
    }

    @Override
    public Set<String> targets(String actor) throws ReflectiveOperationException {
        if (!ready()) return Set.of();
        String faction = faction(actor);
        Object own = faction == null ? null : alliance(faction);
        if (own == null) return Set.of();
        var manager = type(FACTIONS);
        var ids = new TreeSet<String>();
        for (FactionAPI target : sector.getAllFactions()) {
            String id = target.getId();
            if (!validId(id) || id.equals(faction) || Factions.PLAYER.equals(id) || Factions.NEUTRAL.equals(id)
                    || !Boolean.TRUE.equals(invoke(manager, "isFactionAlive", id))) continue;
            Object other = alliance(id);
            if (own != other) ids.add(id);
        }
        return Set.copyOf(ids);
    }

    @Override
    public NexAllianceBallots.Topic topic(String actor, String target, Set<String> room) throws ReflectiveOperationException {
        if (!room.contains(actor) || !ready() || !validId(target) || Factions.PLAYER.equals(target)
                || Factions.NEUTRAL.equals(target)) return null;
        String source = faction(actor);
        if (source == null || source.equals(target)) return null;
        var targetFaction = sector.getFaction(target);
        var factionManager = type(FACTIONS);
        if (targetFaction == null || !Boolean.TRUE.equals(invoke(factionManager, "isFactionAlive", target))) return null;
        Motion motion = sector.getFaction(source).isHostileTo(target) ? Motion.PEACE : Motion.WAR;

        Object own = alliance(source), other = alliance(target);
        if (own == null || own == other) return null;
        Object vassals = invoke(type(VASSALS), "getInstance");
        if (vassals == null || Boolean.TRUE.equals(invoke(vassals, "isVassal", target))) return null;
        var left = side(own, vassals);
        var right = other == null ? AllianceSide.UNALIGNED : side(other, vassals);
        if (left == null || right == null || left.id.equals(right.id) || !left.members.contains(source)
                || (other != null && !right.members.contains(target))
                || left.members.size() + right.members.size() > room.size()
                || !Collections.disjoint(left.members, right.members)) return null;

        var leftSeats = new TreeMap<String, String>();
        var rightSeats = new TreeMap<String, String>();
        for (String player : room) {
            String alignment = alignment(player);
            String member = mayRepresent(alignment) ? alignment : null;
            if (other == null && target.equals(motion == Motion.WAR ? alignment : member)) return null;
            if (member == null) continue;
            if (left.members.contains(member) && leftSeats.putIfAbsent(member, player) != null) return null;
            if (right.members.contains(member) && rightSeats.putIfAbsent(member, player) != null) return null;
        }
        if (!leftSeats.keySet().equals(left.members) || !rightSeats.keySet().equals(right.members)
                || !actor.equals(leftSeats.get(source))) return null;
        var opponents = other == null ? Set.of(target) : right.members;
        if (motion == Motion.WAR && !canDeclareWar(left.members, opponents)) return null;
        if (motion == Motion.PEACE && other != null && !canNegotiatePeace(left.members, right.members, factionManager)) return null;
        var relations = standing(left.members, target, right.members);
        if (relations == null) return null;
        String title = left.name + "：与 " + (other == null ? label(targetFaction.getDisplayName()) : right.name)
                + " " + motion.verb;
        return new NexAllianceBallots.Topic(left.id, source, target, title, Map.copyOf(leftSeats), CareerBoard.hash(json(relations)),
                motion, right.id, Map.copyOf(rightSeats));
    }

    private record AllianceSide(String id, String name, Set<String> members) {
        static final AllianceSide UNALIGNED = new AllianceSide("", "", Set.of());
    }

    private static AllianceSide side(Object alliance, Object vassals) throws ReflectiveOperationException {
        Object raw = invoke(alliance, "getMembersSorted");
        if (!(raw instanceof Collection<?> members) || members.size() < 2) return null;
        String id = (String) CoopNexPublicAccess.field(alliance, "uuId");
        if (!validId(id)) return null;
        var ids = new TreeSet<String>();
        for (Object entry : members) {
            if (!(entry instanceof String member) || !validId(member) || alliance(member) != alliance
                    || Boolean.TRUE.equals(invoke(vassals, "isVassal", member)) || !ids.add(member)) return null;
        }
        return new AllianceSide(id, label(invoke(alliance, "getName")), Set.copyOf(ids));
    }

    @Override
    public boolean submit(NexAllianceBallots.Topic topic, Map<String, String> ballots) throws ReflectiveOperationException {
        if (!ready() || !topic.electorate().keySet().equals(ballots.keySet()) || !"YES".equals(ballots.get(topic.source()))
                || ballots.values().stream().anyMatch(vote -> !Set.of("YES", "NO", "ABSTAIN").contains(vote))) return false;
        Object current = alliance(topic.source()), other = alliance(topic.target());
        if (current == null || current == other || topic.bilateral() != (other != null)) return false;
        var vassals = invoke(type(VASSALS), "getInstance");
        if (vassals == null || Boolean.TRUE.equals(invoke(vassals, "isVassal", topic.target()))) return false;
        var left = side(current, vassals);
        var right = other == null ? AllianceSide.UNALIGNED : side(other, vassals);
        if (left == null || right == null || !topic.alliance().equals(left.id) || !topic.oppositeAlliance().equals(right.id)
                || !topic.seats().keySet().equals(left.members) || !topic.oppositeSeats().keySet().equals(right.members)) return false;
        var relations = standing(left.members, topic.target(), right.members);
        if (relations == null || !Objects.equals(topic.standing(), CareerBoard.hash(json(relations)))) return false;
        boolean war = topic.motion() == Motion.WAR;
        var source = sector.getFaction(topic.source());
        var target = sector.getFaction(topic.target());
        var opponents = topic.bilateral() ? right.members : Set.of(topic.target());
        if (source == null || target == null || war == source.isHostileTo(topic.target())
                || (war && !canDeclareWar(left.members, opponents))
                || (!war && topic.bilateral() && !canNegotiatePeace(left.members, right.members, type(FACTIONS)))) return false;
        boolean passLeft = NexAllianceBallots.passed(ballots, left.members);
        boolean passRight = topic.bilateral() && NexAllianceBallots.passed(ballots, right.members);
        var constructor = MethodHandles.publicLookup().findConstructor(type(VOTER + "$VoteResult"),
                MethodType.methodType(void.class, boolean.class, Set.class, Set.class, Set.class, Set.class));
        Object result = voteResult(constructor, ballots, left.members, passLeft);
        Object response = topic.bilateral() ? voteResult(constructor, ballots, right.members, passRight) : null;
        invoke(type(VOTER), "allianceVote", topic.source(), topic.target(), war, result, response);
        if (topic.bilateral()) return verifyBilateral(topic, relations, passLeft, passRight, war);
        if (!passLeft) return Objects.equals(relations, standing(left.members, topic.target(), right.members));
        return left.members.stream().allMatch(member -> sector.getFaction(member).isHostileTo(topic.target()) == war);
    }

    private static Object voteResult(MethodHandle constructor, Map<String, String> ballots, Set<String> seats,
                                     boolean passed) throws ReflectiveOperationException {
        Set<String> yes = new TreeSet<>(), no = new TreeSet<>(), abstain = new TreeSet<>();
        for (String member : seats) {
            switch (ballots.get(member)) {
                case "YES" -> yes.add(member);
                case "NO" -> no.add(member);
                case "ABSTAIN" -> abstain.add(member);
                default -> throw new IllegalArgumentException("Unknown faction vote");
            }
        }
        try {
            return constructor.invoke(passed, yes, no, abstain, Set.of());
        } catch (RuntimeException | Error ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new ReflectiveOperationException("Could not construct native alliance vote", ex);
        }
    }

    private boolean verifyBilateral(NexAllianceBallots.Topic topic, Map<String, List<Object>> before,
                                    boolean left, boolean right, boolean war) {
        for (String member : topic.seats().keySet()) {
            for (String rival : topic.oppositeSeats().keySet()) {
                boolean selected = (left && right) || (left && rival.equals(topic.target()))
                        || (right && member.equals(topic.source()));
                var memberFaction = sector.getFaction(member);
                var rivalFaction = sector.getFaction(rival);
                if (memberFaction == null || rivalFaction == null) return false;
                if (selected) {
                    if (memberFaction.isHostileTo(rival) != war || rivalFaction.isHostileTo(member) != war) return false;
                } else if (!Objects.equals(before.get(member + "/" + rival), relationship(memberFaction, rivalFaction, true))) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean canNegotiatePeace(Set<String> left, Set<String> right, Class<?> factions) throws ReflectiveOperationException {
        var rules = type(FACTION_RULES);
        for (String member : left) {
            var memberFaction = sector.getFaction(member);
            if (memberFaction == null || !Boolean.TRUE.equals(invoke(factions, "isFactionAlive", member))) return false;
            for (String rival : right) {
                var rivalFaction = sector.getFaction(rival);
                if (rivalFaction == null || !Boolean.TRUE.equals(invoke(factions, "isFactionAlive", rival))) return false;
                if ((memberFaction.isHostileTo(rival) || rivalFaction.isHostileTo(member))
                        && !Boolean.TRUE.equals(invoke(rules, "canCeasefire", member, rival))) return false;
            }
        }
        return true;
    }

    private boolean canDeclareWar(Set<String> left, Set<String> right) throws ReflectiveOperationException {
        var diplomacy = type(DIPLOMACY);
        var factionManager = type(FACTIONS);
        if (sector.getClock() == null
                || !(CoopNexPublicAccess.staticField(diplomacy, "disallowedFactions") instanceof Collection<?> forbidden)) return false;
        Object manager = invoke(diplomacy, "getManager");
        if (manager == null || !(invoke(manager, "getDiplomacyBrains") instanceof Map<?, ?> brains)) return false;
        boolean random = Boolean.TRUE.equals(invoke(invoke(manager, "getStartRelationsMode"), "isRandom"));
        Class<?> rules = type(FACTION_RULES);
        for (var side : List.of(left, right)) {
            for (String faction : side) {
                if (sector.getFaction(faction) == null || forbidden.contains(faction)
                        || !Boolean.TRUE.equals(invoke(factionManager, "isFactionAlive", faction))) return false;
            }
        }
        for (String memberId : left) {
            var member = sector.getFaction(memberId);
            for (String rivalId : right) {
                boolean hostile = member.isHostileTo(rivalId);
                if (right.size() > 1 && hostile != sector.getFaction(rivalId).isHostileTo(memberId)) return false;
                if (hostile) continue;
                if (hasCeasefire(brains.get(memberId), rivalId) || hasCeasefire(brains.get(rivalId), memberId)) return false;
                if (!random) {
                    float floor = (float) invoke(rules, "getMinRelationship", memberId, rivalId);
                    if (!Float.isFinite(floor) || !RepLevel.getLevelFor(floor).isAtBest(RepLevel.HOSTILE)) return false;
                }
            }
        }
        return true;
    }

    private static boolean hasCeasefire(Object brain, String opponent) throws ReflectiveOperationException {
        return brain != null && Boolean.TRUE.equals(invoke(brain, "hasCeasefireWith", opponent));
    }

    private Map<String, List<Object>> standing(Set<String> members, String rival, Set<String> opposite) {
        var state = new TreeMap<String, List<Object>>();
        boolean bilateral = !opposite.isEmpty();
        var opponents = bilateral ? opposite : Set.of(rival);
        for (String member : members) {
            var faction = sector.getFaction(member);
            if (faction == null) return null;
            for (String id : opponents) {
                var other = sector.getFaction(id);
                if (other == null) return null;
                var row = relationship(faction, other, bilateral);
                if (row == null) return null;
                state.put(bilateral ? member + "/" + id : member, row);
            }
        }
        return state;
    }

    private static List<Object> relationship(FactionAPI first, FactionAPI second, boolean bilateral) {
        float relation = first.getRelationship(second.getId());
        if (!Float.isFinite(relation)) return null;
        int hostile = first.isHostileTo(second.getId()) ? 1 : 0;
        if (!bilateral) return List.of(Float.floatToIntBits(relation), hostile);
        float reverse = second.getRelationship(first.getId());
        return Float.isFinite(reverse) ? List.of(Float.floatToIntBits(relation), hostile,
                Float.floatToIntBits(reverse), second.isHostileTo(first.getId()) ? 1 : 0) : null;
    }

    private String faction(String actor) throws ReflectiveOperationException {
        String id = alignment(actor);
        return mayRepresent(id) ? id : null;
    }

    private String alignment(String actor) throws ReflectiveOperationException {
        var id = host.equals(actor)
                ? (String) invoke(type("exerelin.campaign.PlayerFactionStore"), "getPlayerFactionId")
                : PersonalCommissions.forPlayer(sector, actor);
        if (id != null && id.isEmpty()) id = Factions.PLAYER;
        return validId(id) && sector.getFaction(id) != null ? id : null;
    }

    private boolean mayRepresent(String id) throws ReflectiveOperationException {
        if (id == null) return false;
        if (Factions.PLAYER.equals(id) || Boolean.TRUE.equals(CoopNexPublicAccess.staticField(type(RULES), "factionRuler"))) return true;
        Object config = invoke(type(RULES), "getFactionConfig", id);
        return config != null && Boolean.TRUE.equals(CoopNexPublicAccess.field(config, "isPlayerRuled"));
    }

    private static Object alliance(String faction) throws ReflectiveOperationException {
        return invoke(type(MANAGER), "getFactionAlliance", faction);
    }

    private boolean ready() throws ReflectiveOperationException {
        if (Global.getSector() != sector || Global.getSettings() == null) return false;
        var runtime = CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        return runtime.enabled() && runtime.dependenciesPresent()
                && "0.12.2d".equals(CoopNexVersions.identity(runtime.nexerelin().version()))
                && Boolean.TRUE.equals(CoopNexPublicAccess.staticField(type(RULES), "enableAlliances"))
                && invoke(type(MANAGER), "getManager") != null;
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, CoopNexerelinCompat.scriptClassLoader());
    }

    private static boolean validId(String id) { return id != null && id.matches("[\\w.-]{1,150}"); }

    private static String label(Object value) {
        String cleaned = Objects.toString(value, "").replace('\0', ' ').replace('\n', ' ').replace('\r', ' ');
        return cleaned.substring(0, Math.min(cleaned.length(), 150));
    }
}
