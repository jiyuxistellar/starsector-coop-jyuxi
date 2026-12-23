package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel.AntiInspectionOrders;
import coop.colony.CoopColonyProvenance;
import coop.colony.CoopExpeditionWarning;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import static com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel.AntiInspectionOrders.COMPLY;
import static com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel.AntiInspectionOrders.RESIST;
import static coop.compat.CoopNexCommandLedger.json;

final class InspectionOrders {
    static final String CARD_PREFIX = "inspection.";
    private final SectorAPI sector;
    private final String host;
    private final Supplier<Map<String, String>> roomPlayers;
    private final Map<String, String> proposals;
    private final Map<String, String> latest;

    enum State {
        PENDING("等待殖民地所有者裁决"), APPLYING("执行中"), APPROVED("已下达命令"),
        REJECTED("检查命令已否决"), STALE("检查状态变化，原提议已失效"), REVIEW("待核对原生命令");

        final String label;
        State(String label) { this.label = label; }
    }

    record NativeOrder(String market, String context, AntiInspectionOrders current) {
        String revision() { return context + "/" + current.name(); }
    }

    record Proposal(String id, String author, String market, String revision, String context, String approver,
                    AntiInspectionOrders order, State state, List<String> voters, Map<String, String> votes) {
        Proposal withState(State next) {
            return new Proposal(id, author, market, revision, context, approver, order, next, voters, votes);
        }

        Proposal vote(String player, String vote) {
            var updated = new LinkedHashMap<>(votes);
            updated.put(player, vote);
            return new Proposal(id, author, market, revision, context, approver, order, state, voters, Map.copyOf(updated));
        }

        String serialize() {
            return json(Map.of("id", id, "author", author, "market", market, "revision", revision,
                    "context", context, "approver", approver,
                    "choice", order.name(), "state", state.name(), "voters", voters, "votes", votes));
        }

        static Proposal parse(String raw) {
            var value = CoopJson.parseObject(raw);
            return new Proposal(CoopNexCommandLedger.str(value, "id"), CoopNexCommandLedger.str(value, "author"),
                    CoopNexCommandLedger.str(value, "market"), CoopNexCommandLedger.str(value, "revision"),
                    CoopNexCommandLedger.str(value, "context"), Objects.toString(value.get("approver"), ""),
                    AntiInspectionOrders.valueOf(CoopNexCommandLedger.str(value, "choice")),
                    State.valueOf(CoopNexCommandLedger.str(value, "state")),
                    ((List<?>) value.get("voters")).stream().map(String.class::cast).toList(),
                    CoopNexCommandLedger.map(value.get("votes")).entrySet().stream().collect(
                            java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> (String) e.getValue())));
        }
    }

    InspectionOrders(SectorAPI sector, String host, Supplier<Map<String, String>> roomPlayers) {
        this.sector = sector;
        this.host = host;
        this.roomPlayers = roomPlayers;
        proposals = CareerBoard.table(sector.getPersistentData(), "inspectionProposals");
        latest = CareerBoard.table(sector.getPersistentData(), "inspectionLatest");
    }

    NativeOrder inspect(HegemonyInspectionIntel intel) {
        if (intel == null || intel.getInvestedCredits() != 0) return null;
        return inspectContext(sector, intel);
    }

    private String decisionOwner(HegemonyInspectionIntel intel) {
        String owner = CoopColonyProvenance.owner(intel.getTarget());
        return owner == null || owner.isBlank() ? host : owner;
    }

    private boolean sameDecisionOwner(Proposal proposal, String owner) {
        // Proposals written before owner-scoped decisions were reserved to the host.
        return owner.equals(proposal.approver().isEmpty() ? host : proposal.approver());
    }

    static NativeOrder inspectContext(SectorAPI sector, HegemonyInspectionIntel intel) {
        if (intel == null || intel.isHidden() || intel.isEnded() || intel.isEnding() || intel.isFailed()
                || intel.isEnteredSystem() || intel.getOutcome() != null
                || intel.getOrders() != COMPLY && intel.getOrders() != RESIST) return null;
        var faction = intel.getFaction();
        if (faction == null || !Factions.HEGEMONY.equals(faction.getId()) || faction.isHostileTo(Factions.PLAYER)) return null;

        var target = intel.getTarget();
        var source = intel.getFrom();
        var economy = sector.getEconomy();
        if (target == null || source == null || economy == null || !target.isInEconomy()
                || !target.isPlayerOwned() || target.isPlanetConditionMarketOnly() || target.getStarSystem() == null
                || target.getPrimaryEntity() == null || target.getId() == null || target.getFactionId() == null
                || source.getId() == null || economy.getMarket(target.getId()) != target) return null;
        var action = intel.getActionStage();
        int stage = intel.getCurrentStage();
        if (action == null || stage < 0 || stage >= intel.getStageIndex(action)) return null;
        String context = CareerBoard.hash(json(List.of(target.getId(), target.getFactionId(),
                Objects.toString(target.getPrimaryEntity().getId(), ""), source.getId(), stage)));
        return new NativeOrder(target.getId(), context, intel.getOrders());
    }

    List<CareerBoard.Card> cards(String viewer, Map<String, ?> nativeIntel) {
        var rows = new ArrayList<CareerBoard.Card>();
        var room = roomPlayers.get();
        nativeIntel.forEach((id, raw) -> {
            if (!(raw instanceof HegemonyInspectionIntel intel)) return;
            var proposal = latest(id);
            var current = inspect(intel);
            String decisionOwner = decisionOwner(intel);
            boolean sameOwner = proposal != null && sameDecisionOwner(proposal, decisionOwner);
            boolean mayDecide = sameOwner && decisionOwner.equals(viewer);
            if (proposal == null && (current == null || !room.containsKey(viewer))) return;
            var choices = new ArrayList<CareerBoard.Choice>();
            boolean mayPropose = proposal == null || proposal.state() == State.REJECTED
                    || proposal.state() == State.STALE || proposal.state() == State.APPROVED;
            if (current != null && room.containsKey(viewer)) {
                if (mayPropose) {
                    var alternative = current.current() == COMPLY ? RESIST : COMPLY;
                    choices.add(new CareerBoard.Choice("PROPOSE_" + alternative.name(), "提议" + orderLabel(alternative)));
                } else if (proposal.state() == State.PENDING && sameOwner && current.revision().equals(proposal.revision())) {
                    if (proposal.voters().contains(viewer) && !proposal.votes().containsKey(viewer)) {
                        choices.add(new CareerBoard.Choice("VOTE_YES", "赞成提议"));
                        choices.add(new CareerBoard.Choice("VOTE_NO", "反对提议"));
                    }
                    if (mayDecide) {
                        choices.add(new CareerBoard.Choice("APPROVE", "批准并下达"));
                        choices.add(new CareerBoard.Choice("DENY", "驳回提议"));
                    }
                }
            }

            if (proposal!=null && proposal.state()==State.REVIEW && room.containsKey(viewer) && mayDecide) {
                choices.add(new CareerBoard.Choice("RECHECK","核对原检查命令"));
                choices.add(new CareerBoard.Choice("DENY","关闭这份争议提议"));
            }
            String market = current == null ? proposal.market() : current.market();
            String state = proposal == null ? "可提议改变命令" : proposal.state().label;
            String owner = proposal == null ? "" : proposal.author();
            String detail = current == null ? "原生检查命令窗口已关闭"
                    : "现有命令：" + orderLabel(current.current()) + " · 预计 " + CoopExpeditionWarning.bucketEta(intel.getETA()) + " 天到达";
            if (proposal != null) {
                long yes = proposal.votes().values().stream().filter("YES"::equals).count();
                detail += " · 提议：" + orderLabel(proposal.order()) + " · 赞成 " + yes
                        + " / 反对 " + (proposal.votes().size() - yes);
            }
            // Votes are independent. The other players' choices and the changing ETA do not invalidate this player.
            String revision = CareerBoard.hash(json(List.of(id, current == null ? "" : current.revision(), decisionOwner,
                    proposal == null ? "" : proposal.id() + "/" + proposal.state().name(),
                    choices.stream().map(CareerBoard.Choice::id).toList())));
            rows.add(new CareerBoard.Card(CARD_PREFIX + id, 8, "霸主 AI 核心检查", detail, owner, market,
                    state, revision, choices));
        });
        return rows;
    }

    String act(String event, String player, String choice, Object nativeIntel) {
        if (!(nativeIntel instanceof HegemonyInspectionIntel intel) || !roomPlayers.get().containsKey(player))
            return "该检查命令已不可用";
        var current = inspect(intel);
        String owner = decisionOwner(intel);
        Proposal proposal = latest(event);
        if (proposal!=null && proposal.state()==State.REVIEW && sameDecisionOwner(proposal, owner) && owner.equals(player)) {
            if ("DENY".equals(choice)) {
                save(proposal.withState(State.REJECTED));
                return "已关闭原提议，保留当前检查命令";
            }
            if ("RECHECK".equals(choice)) {
                if (current==null || !current.context().equals(proposal.context())) {
                    save(proposal.withState(State.STALE));
                    return State.STALE.label;
                }
                if (current.current()!=proposal.order() && current.revision().equals(proposal.revision())) {
                    save(proposal.withState(State.APPLYING));
                    intel.setOrders(proposal.order());
                }
                return settle(proposal,inspect(intel));
            }
        }
        if (current == null) return "该检查命令已不可用";
        if (choice.equals("PROPOSE_COMPLY") || choice.equals("PROPOSE_RESIST")) {
            if (prospectBlocked(proposal)) return "已有待裁决或待核对的提议";
            var next = choice.equals("PROPOSE_COMPLY") ? COMPLY : RESIST;
            if (current.current() == next) return "原生检查已使用该命令";
            var id = UUID.randomUUID().toString();
            var created = new Proposal(id, player, current.market(), current.revision(), current.context(), owner,
                    next, State.PENDING, roomPlayers.get().keySet().stream().sorted().toList(), Map.of());
            save(created);
            latest.put(event, id);
            return "检查命令提议已记录";
        }
        if (proposal == null || proposal.state() != State.PENDING || !sameDecisionOwner(proposal, owner)
                || !current.revision().equals(proposal.revision()))
            return "提议已失效，检查状态发生变化";
        if (choice.equals("VOTE_YES") || choice.equals("VOTE_NO")) {
            if (!proposal.voters().contains(player) || proposal.votes().containsKey(player)) return "无可用投票权";
            save(proposal.vote(player, choice.equals("VOTE_YES") ? "YES" : "NO"));
            return "检查命令投票已记录";
        }
        if (!owner.equals(player)) return "仅被检殖民地所有者可裁决检查命令";
        if (choice.equals("DENY")) {
            save(proposal.withState(State.REJECTED));
            return "检查命令提议已驳回";
        }
        if (!choice.equals("APPROVE")) return "无效的检查命令操作";
        save(proposal.withState(State.APPLYING));
        intel.setOrders(proposal.order());
        return settle(proposal, inspect(intel));
    }

    void advance(Map<String, ?> nativeIntel) {
        latest.forEach((event, id) -> {
            var proposal = latest(event);
            if (!prospectBlocked(proposal)) return;
            var raw = nativeIntel.get(event);
            if (raw == null && sector.getIntelManager() == null) return;
            var intel = raw instanceof HegemonyInspectionIntel inspection ? inspection : null;
            var current = inspect(intel);
            boolean sameOwner = intel != null && sameDecisionOwner(proposal, decisionOwner(intel));
            if (proposal.state() == State.APPLYING) {
                settle(proposal, current);
            } else if (proposal.state()==State.REVIEW) {
                if (current!=null && current.context().equals(proposal.context()) && current.current()==proposal.order())
                    save(proposal.withState(State.APPROVED));
                else if (current!=null && !sameOwner) save(proposal.withState(State.STALE));
            } else if (current == null || !sameOwner || !current.revision().equals(proposal.revision())) {
                save(proposal.withState(State.STALE));
            }
        });
    }

    private String settle(Proposal proposal, NativeOrder actual) {
        boolean applied = actual != null && actual.context().equals(proposal.context()) && actual.current() == proposal.order();
        var state = applied ? State.APPROVED : State.REVIEW;
        save(proposal.withState(state));
        return state.label;
    }

    private Proposal latest(String event) {
        String id = latest.get(event);
        String raw = id == null ? null : proposals.get(id);
        return raw == null ? null : Proposal.parse(raw);
    }

    private void save(Proposal proposal) { proposals.put(proposal.id(), proposal.serialize()); }

    private static boolean prospectBlocked(Proposal proposal) {
        return proposal != null && (proposal.state() == State.PENDING || proposal.state() == State.APPLYING
                || proposal.state() == State.REVIEW);
    }

    private static String orderLabel(AntiInspectionOrders order) { return order == RESIST ? "抵抗检查" : "配合检查"; }
}
