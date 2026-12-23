package coop.career;

import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Host save journal for personal rewards and resumable, auditable native choices. */
final class CareerEntitlements {
    static final String CARD_PREFIX = "personal.";
    private static final String ASSETS = "personalAssets";
    private static final String CHOICES = "personalChoices";
    private static final CareerBoard.Choice CLAIM = new CareerBoard.Choice("CLAIM", "领取");
    private static final CareerBoard.Choice VERIFY_SHIP = new CareerBoard.Choice("VERIFY_SHIP", "重新核对唯一舰");

    enum State { AVAILABLE, APPLYING, COMPLETE, REVIEW, EXPIRED }

    record Asset(String id, String mission, String source, String title,
                 CareerTransfers.Effect effect, State state) {
        Asset withState(State next) {
            return new Asset(id, mission, source, title, effect, next);
        }

        String encode() {
            return json(Map.of("id", id, "mission", mission, "source", source,
                    "title", title, "effect", effect.wire(), "state", state.name()));
        }

        static Asset parse(String raw) {
            var data = CoopJson.parseObject(raw);
            return new Asset((String) data.get("id"), (String) data.get("mission"),
                    (String) data.get("source"), (String) data.get("title"),
                    CareerTransfers.Effect.parse(CoopNexCommandLedger.map(data.get("effect"))),
                    State.valueOf((String) data.get("state")));
        }
    }

    record Decision(String id, String mission, String node, String title, String source,
                    String target, String player, String proof, List<CareerBoard.Choice> options,
                    State state, String selected) {
        Decision {
            options = List.copyOf(options);
        }

        Decision withState(State next, String option) {
            return new Decision(id, mission, node, title, source, target, player, proof, options, next, option);
        }

        String encode() {
            return json(Map.ofEntries(Map.entry("id", id), Map.entry("mission", mission),
                    Map.entry("node", node), Map.entry("title", title), Map.entry("source", source),
                    Map.entry("target", target), Map.entry("player", player), Map.entry("proof", proof),
                    Map.entry("options", options.stream().map(CareerBoard.Choice::wire).toList()),
                    Map.entry("state", state.name()), Map.entry("selected", selected)));
        }

        static Decision parse(String raw) {
            var data = CoopJson.parseObject(raw);
            var options = ((List<?>) data.get("options")).stream().map(value -> {
                var choice = CoopNexCommandLedger.map(value);
                return new CareerBoard.Choice((String) choice.get("id"), (String) choice.get("label"));
            }).toList();
            return new Decision((String) data.get("id"), (String) data.get("mission"),
                    (String) data.get("node"), (String) data.get("title"), (String) data.get("source"),
                    (String) data.get("target"), (String) data.get("player"), (String) data.get("proof"),
                    options, State.valueOf((String) data.get("state")), (String) data.get("selected"));
        }
    }

    enum NativeState { AVAILABLE, INCOMPLETE, CONFIRMED, INVALID, UNKNOWN }

    record Award(String node, String title, String kind, String item, String payload, int quantity) {}

    interface NativeChoice {
        NativeState verify(Decision decision);
        void apply(Decision decision);
        List<Award> awards(Decision decision);
    }

    private final Map<String, Object> save;
    private final Map<String, String> assets;
    private final Map<String, String> choices;
    private final CareerTransfers transfers;
    private final NativeChoice nativeChoice;

    CareerEntitlements(Map<String, Object> data, CareerTransfers transfers, NativeChoice nativeChoice) {
        this.save = data;
        this.assets = CareerBoard.table(data, ASSETS);
        this.choices = CareerBoard.table(data, CHOICES);
        this.transfers = transfers;
        this.nativeChoice = nativeChoice;
    }

    private static String id(String mission, String node) {
        return CARD_PREFIX + CareerBoard.hash(json(List.of(mission, node)));
    }

    void reserveAsset(String mission, String award, String source, String title, String player,
                      String kind, String item, String payload, int amount, boolean nativeApplied) {
        String id = id(mission, award);
        var effect = new CareerTransfers.Effect(id, player, kind, item, payload, amount);
        var expected = new Asset(id, mission, source, title, effect,
                nativeApplied ? State.COMPLETE : State.AVAILABLE);
        String current = assets.get(id);
        if (current == null) {
            assets.put(id, expected.encode());
        } else {
            var currentAsset = Asset.parse(current);
            if (!currentAsset.withState(expected.state()).equals(expected))
                throw new IllegalStateException("personal award identity changed");
            if (nativeApplied && currentAsset.state() != State.COMPLETE) {
                assets.put(id, expected.encode());
                transfers.retryZiggurat(effect);
                transfers.acknowledge(player, id, "APPLIED");
            }
        }
    }

    boolean assetComplete(String mission, String award) {
        String raw = assets.get(id(mission, award));
        return raw != null && Asset.parse(raw).state() == State.COMPLETE;
    }

    CareerTransfers.Effect completedAward(String player, String award) {
        for (String raw : assets.values()) {
            var asset = Asset.parse(raw);
            if (player.equals(asset.effect().player()) && asset.id().equals(id(asset.mission(), award))
                    && (asset.state() == State.COMPLETE || "APPLIED".equals(transfers.status(asset.id()))))
                return asset.effect();
        }
        return null;
    }

    void reserveChoice(String mission, String node, String source, String title, String target,
                       String player, String proof, List<CareerBoard.Choice> options) {
        String id = id(mission, node);
        if (choices.containsKey(id)) return;
        var decision = new Decision(id, mission, node, title, source, target, player, proof,
                options, State.AVAILABLE, "");
        choices.put(id, decision.encode());
    }

    boolean hasChoice(String mission, String node) {
        return choices.containsKey(id(mission, node));
    }

    static boolean protectsChoice(Map<String, Object> data, String mission, String node) {
        if (data == null || !(data.get("coop.career." + CHOICES + ".v1") instanceof Map<?, ?> entries)) return false;
        Object raw = entries.get(id(mission, node));
        return raw instanceof String saved && Decision.parse(saved).state() != State.EXPIRED;
    }

    boolean awaitingChoiceResult(String mission, String node) {
        String saved = choices.get(id(mission, node));
        if (saved == null) return false;
        var decision = Decision.parse(saved);
        return decision.state() == State.APPLYING || decision.state() == State.REVIEW && !decision.selected().isEmpty();
    }

    List<CareerBoard.Card> cards(String player) {
        List<CareerBoard.Card> result = new ArrayList<>();
        for (String raw : assets.values()) {
            var asset = Asset.parse(raw);
            if (!asset.effect().player().equals(player)) continue;
            result.add(CareerBoard.Card.of(asset.id(), 3, asset.title(), "来源 " + asset.source(),
                    player, "", label(asset.state()), asset.mission(), assetOptions(asset)));
        }
        for (String raw : choices.values()) {
            var decision = Decision.parse(raw);
            if (!decision.player().equals(player)) continue;
            var options = decision.state() == State.AVAILABLE
                    && nativeChoice.verify(decision) == NativeState.AVAILABLE ? decision.options()
                    : decision.state()==State.REVIEW ? List.of(RECHECK) : List.<CareerBoard.Choice>of();
            result.add(CareerBoard.Card.of(decision.id(), 3, decision.title(), "来源 " + decision.source(),
                    player, decision.target(), label(decision.state()), decision.proof(), options));
        }
        return result;
    }

    private static final CareerBoard.Choice RECHECK = new CareerBoard.Choice("RECHECK_ORIGINAL", "复核原归属和入舱记录");

    private static List<CareerBoard.Choice> assetOptions(Asset asset) {
        if (asset.state() == State.AVAILABLE) return List.of(CLAIM);
        if (asset.state() == State.REVIEW)
            return List.of(CoopZigguratRecovery.KIND.equals(asset.effect().kind()) ? VERIFY_SHIP : RECHECK);
        return List.of();
    }

    String execute(String player, CareerBoard.Card card, String option) {
        String raw = assets.get(card.id());
        if (raw != null) {
            var asset = Asset.parse(raw);
            if (!asset.effect().player().equals(player)
                    || assetOptions(asset).stream().noneMatch(choice -> choice.id().equals(option))) return "该物品无法领取";
            if (VERIFY_SHIP.id().equals(option)) transfers.retryZiggurat(asset.effect());
            else if (RECHECK.id().equals(option)) transfers.recheck(asset.effect());
            assets.put(asset.id(), asset.withState(State.APPLYING).encode());
            reconcileAsset(asset.withState(State.APPLYING));
            return "已确认领取，正在核对到账";
        }

        raw = choices.get(card.id());
        if (raw == null) return "事项已关闭";
        var decision = Decision.parse(raw);
        if (decision.player().equals(player) && decision.state()==State.REVIEW && RECHECK.id().equals(option)) {
            if (decision.selected().isEmpty()) return "原档尚未记录本人确认的剧情选择";
            var state=nativeChoice.verify(decision);
            if (state==NativeState.INVALID || state==NativeState.UNKNOWN) return "原目标或剧情结果待核对";
            reconcileChoice(decision.withState(State.APPLYING,decision.selected()));
            return "已复核本人的原剧情选择";
        }
        if (decision.state() != State.AVAILABLE || !decision.player().equals(player)
                || decision.options().stream().noneMatch(value -> value.id().equals(option))
                || nativeChoice.verify(decision) != NativeState.AVAILABLE) return "该剧情选项已失效";
        var applying = decision.withState(State.APPLYING, option);
        choices.put(applying.id(), applying.encode());
        reconcileChoice(applying);
        return Decision.parse(choices.get(applying.id())).state() == State.COMPLETE
                ? "剧情已推进" : "剧情状态待核对";
    }

    void advance() {
        for (String raw : List.copyOf(assets.values())) {
            var asset = Asset.parse(raw);
            // Older saves contain an actor-only reward for these two Academy grants.
            // Preserve its receipt identity while the earned knowledge becomes available to the room.
            if (!RoomStoryUnlocks.campaign(save).isBlank() && isSharedAcademyGrant(asset)) {
                RoomStoryUnlocks.record(save, asset.effect().item());
                if (asset.state() == State.AVAILABLE) {
                    asset = asset.withState(State.APPLYING);
                    assets.put(asset.id(), asset.encode());
                }
            }
            if (asset.state() == State.APPLYING) reconcileAsset(asset);
        }
        for (String raw : List.copyOf(choices.values())) {
            var decision = Decision.parse(raw);
            if (decision.state() == State.APPLYING) reconcileChoice(decision);
            else if (decision.state() == State.AVAILABLE) {
                var state = nativeChoice.verify(decision);
                if (state == NativeState.INVALID || state == NativeState.CONFIRMED)
                    choices.put(decision.id(), decision.withState(State.EXPIRED, "").encode());
            }
        }
    }

    private static boolean isSharedAcademyGrant(Asset asset) {
        String kind = asset.effect().kind();
        return NativeTransverseJump.KIND.equals(kind) && asset.id().equals(id(asset.mission(), NativeTransverseJump.AWARD))
                || NativeAcademyDetector.KIND.equals(kind) && asset.id().equals(id(asset.mission(), NativeAcademyDetector.AWARD));
    }

    private void reconcileAsset(Asset asset) {
        transfers.queue(asset.effect());
        switch (transfers.status(asset.id())) {
            case "APPLIED" -> assets.put(asset.id(), asset.withState(State.COMPLETE).encode());
            case "REFUSED", "REVIEW" -> assets.put(asset.id(), asset.withState(State.REVIEW).encode());
            default -> { }
        }
    }

    private void reconcileChoice(Decision decision) {
        NativeState state = nativeChoice.verify(decision);
        if (state == NativeState.AVAILABLE || state == NativeState.INCOMPLETE) {
            nativeChoice.apply(decision);
            state = nativeChoice.verify(decision);
        }
        if (state == NativeState.CONFIRMED) {
            for (var award : nativeChoice.awards(decision)) {
                reserveAsset(decision.mission(), award.node(), decision.source(), award.title(),
                        decision.player(), award.kind(), award.item(), award.payload(), award.quantity(), false);
            }
            choices.put(decision.id(), decision.withState(State.COMPLETE, decision.selected()).encode());
        } else if (state == NativeState.INVALID) {
            choices.put(decision.id(), decision.withState(State.REVIEW, decision.selected()).encode());
        }
    }

    private static String label(State state) {
        return switch (state) {
            case AVAILABLE -> "待处理";
            case APPLYING -> "等待确认";
            case COMPLETE -> "已处理";
            case REVIEW -> "待核对";
            case EXPIRED -> "已失效";
        };
    }
}
