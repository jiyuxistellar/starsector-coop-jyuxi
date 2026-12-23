package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import coop.career.NexPersonalFleetCustody.Selection;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.save.CoopGuestFleetImage;
import coop.save.CoopGuestSnapshotStore;
import coop.save.CoopGuestSnapshot;
import coop.util.CoopLog;
import exerelin.campaign.intel.specialforces.PlayerSpecialForcesIntel;
import exerelin.campaign.intel.specialforces.SpecialForcesRouteAI.TaskType;
import exerelin.utilities.NexUtilsMarket;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiPredicate;

import static coop.compat.CoopNexCommandLedger.json;

/** Guest orders authorize asset custody and native D routes for the exact assigned fleet. */
final class NexPersonalSpecialForces implements NexPersonalSpecialForcesOrders {
    private static final String SOURCE = PREFIX + "source.";
    private static final String OFFICER = PREFIX + "staff.";
    private static final String TEAM = PREFIX + "group.";
    private static final String SHIP = PREFIX + "ship.";
    private static final String CREW = PREFIX + "crew.";
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String, String> docked;
    private final Map<String, NexOwnedSpecialForces> fleets;
    private final Map<String, String> orders;
    private final Map<String, MarketAPI> pinnedMarkets;
    private final Map<String, String> selected = new HashMap<>();
    private final Map<String, String> captainAssignment = new HashMap<>();
    private final Map<String, String> navigationGroup = new HashMap<>();
    private final NexPersonalSpecialForcesNavigation navigation;
    private final Map<String, OfficerRoster> roster = new HashMap<>();

    private record OfficerRoster(CoopGuestSnapshot snapshot, Map<String, String> names) {}

    @SuppressWarnings("unchecked")
    NexPersonalSpecialForces(SectorAPI sector, String host, CareerTransfers transfers, BiPredicate<String, String> docked) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.docked = docked;
        navigation = new NexPersonalSpecialForcesNavigation(sector);
        var state = sector.getPersistentData();
        fleets = (Map<String, NexOwnedSpecialForces>)state.computeIfAbsent("coop.nex.personalSpecialForces.v1", key -> new LinkedHashMap<>());
        pinnedMarkets = (Map<String, MarketAPI>)state.computeIfAbsent("coop.nex.personalSFPinnedMarkets.v1", key -> new LinkedHashMap<>());
        orders = CareerBoard.table(state, "personalSpecialForcesOrders");
    }

    @Override public List<Card> cards(String actor) {
        if (host.equals(actor)) return List.of();
        var rows = new ArrayList<Card>();
        var fleet = CoopGuestMirrorHandle.current(actor);
        for (var group : fleets.values()) if (actor.equals(group.owner()) && !group.isEnding() && !group.isEnded()) {
            rows.add(teamCard(group, fleet));
            if (group.group().equals(selected.get(actor))) addConfiguredCards(rows, group, fleet);
            if (group.group().equals(navigationGroup.get(actor)) && available(fleet) && !busy(group.group()) && group.bills().isEmpty())
                navigation.cards(rows, group, available(group.liveFleet()));
        }
        orders.forEach((id, raw) -> {
            var row = CoopJson.parseObject(raw);
            if (actor.equals(row.get("actor"))) rows.add(Card.of(PREFIX + "order." + id, 10, "私人特遣队资产回执",
                    (String)row.get("phase"), actor, (String)row.get("group"), "处理中", raw,
                    orderChoices(row)));
        });
        var target = fleets.get(selected.get(actor));
        MarketAPI port = target == null ? port(actor, fleet) : target.support();
        if (port == null || hasIntake(actor) || target != null && !canConfigure(target, fleet)) return rows;
        var snapshot = CoopGuestSnapshotStore.latest(actor);
        if (snapshot == null) return rows;
        boolean adding = target != null;
        if (adding) rows.add(Card.of(PREFIX + "new", 10, "另组一支私人特遣队", port.getName(), actor, port.getId(), "可选择",
                target.group(), List.of(new Choice("NEW", "改为组建新舰队"))));
        for (var ship : snapshot.getShips()) {
            String id = ship.getFleetMemberId();
            if (id.isBlank() || id.length() > 160 || sourceMember(fleet, id) == null || sourceMember(fleet, id) == fleet.getFlagship()
                    || snapshot.getShips().size() <= 1) continue;
            rows.add(Card.of(SOURCE + CareerBoard.hash(id), 10, (adding ? "划拨舰船 · " : "组建私人特遣队 · ") + label(ship.getShipName()),
                    port.getName() + " · " + label(ship.getHullId()), actor, id, "可划拨", adding ? target.group() : port.getId(),
                    List.of(new Choice("HOLD", adding ? "划入所选特遣队" : "以此舰组建新特遣队"))));
        }
        if (adding) for (var officer : officerRoster(actor, snapshot).entrySet()) {
            String id = officer.getKey();
            if (id == null || id.isBlank() || id.length() > 160) continue;
            rows.add(Card.of(OFFICER + CareerBoard.hash(id), 10, "划拨军官 · " + label(officer.getValue()), port.getName(),
                    actor, id, "可划拨", target.group(), List.of(new Choice("HOLD", "将这名军官划入所选特遣队"))));
        }
        return rows;
    }

    private List<Choice> orderChoices(Map<String,Object> row) {
        if ("HOLD".equals(row.get("phase"))) return List.of(new Choice("CANCEL", "撤销本人划拨"));
        if (!"REVIEW".equals(row.get("phase"))) return List.of();
        var choices = new ArrayList<Choice>();
        choices.add(new Choice("RETRY_READBACK", "核对舰船和军官并继续原单"));
        if (row.get("selection") instanceof String wire) {
            var group = fleets.get(row.get("group"));
            if (!anyInstalled(group, Selection.read(wire)))
                choices.add(new Choice("UNDO_READBACK", "将尚未划入特遣队的资产退回本人"));
        }
        return choices;
    }

    private Map<String, String> officerRoster(String player, CoopGuestSnapshot snapshot) {
        var prior = roster.get(player);
        if (prior == null || prior.snapshot() != snapshot) {
            prior = new OfficerRoster(snapshot, CoopGuestFleetImage.portableOfficerNames(snapshot));
            roster.put(player, prior);
        }
        return prior.names();
    }

    private Card teamCard(NexOwnedSpecialForces group, CampaignFleetAPI owner) {
        var choices = new ArrayList<Choice>();
        var fleet = group.liveFleet();
        boolean traveling = fleet != null && available(fleet);
        boolean owes = !group.bills().isEmpty();
        if (available(owner) && !busy(group.group())) {
            choices.add(new Choice("INDEPENDENT", group.independent() ? "关闭独立行动和自动补舰" : "开启独立行动和自动补舰"));
            if (!owes) {
                choices.add(new Choice("NAVIGATION", "选择巡逻、驻守、袭击或整编地点"));
                if (traveling) {
                    choices.add(new Choice("RECALL", "召回母港"));
                    choices.add(new Choice("FOLLOW", "跟随本人舰队"));
                    choices.add(new Choice("WAIT", "在本人当前位置等待"));
                    choices.add(new Choice("AUTOTASK", "请特遣队自行选择任务"));
                    choices.add(new Choice("UNSTICK", "在目标处恢复受阻航线"));
                    if (owner.getStarSystem() != null) choices.add(new Choice("PATROL", "在本人所在星系巡逻"));
                }
            }
        }
        if (canConfigure(group, owner)) {
            choices.add(new Choice("CONFIGURE", "整编本队"));
            if (!busy(group.group())) {
                choices.add(new Choice("DISBAND", "在整编港解散并返还舰船与军官"));
                var lost = group.heldShips().stream().filter(group::lost).toList();
                if (!lost.isEmpty()) choices.add(new Choice("REVIVE_ALL", "支付 " + rebuildCost(lost) + " 信用点重建全部损舰"));
            }
        }
        String phase = owes ? "有本人维护费待结算" : fleet == null ? "待出港或待重建" : "在役";
        String location = fleet == null || fleet.getContainingLocation() == null ? group.home().getName() : fleet.getContainingLocation().getName();
        var task = group.getRouteAI() == null ? null : group.getRouteAI().getCurrentTaskType();
        return Card.of(TEAM + group.group(), 10, "私人特遣队 · " + label(group.getName()),
                label(location) + " · 原舰 " + group.heldShips().size() + " 艘 · 损舰 " + group.getDeadMembers().size() + " 艘",
                group.owner(), group.group(), phase, group.commandRevision() + "|" + task + '|' + group.support().getId(), choices);
    }

    private void addConfiguredCards(List<Card> rows, NexOwnedSpecialForces group, CampaignFleetAPI owner) {
        if (!canConfigure(group, owner) || group.inventory() == null || busy(group.group())) return;
        for (var ship : group.heldShips()) {
            String id = group.originalId(ship);
            boolean dead = group.lost(ship);
            int revive = dead ? PlayerSpecialForcesIntel.getReviveCost(ship) : 0;
            var options = new ArrayList<Choice>();
            if (dead) options.add(new Choice("REVIVE", "本人支付 " + revive + " 信用点重建此舰"));
            else {
                if (group.getFlagship() != ship) options.add(new Choice("FLAGSHIP", "将此舰设为特遣队旗舰"));
                options.add(new Choice("SELECT_CAPTAIN", "选择此舰以分配军官"));
            }
            if (!dead && group.heldShips().size() > 1) options.add(new Choice("RETURN", "调回本人主舰队，可进行原生改装"));
            rows.add(Card.of(SHIP + group.group() + '.' + CareerBoard.hash(id), 10, "群组舰船 · " + label(ship.getShipName()),
                    dead ? "存在原生损失记录" : group.getFlagship() == ship ? "当前旗舰" : "现役舰船", group.owner(), id,
                    dead ? "待重建" : "可整编", group.group() + '|' + id + '|' + revive, options));
        }
        for (var officer : group.inventory().getFleetData().getOfficersCopy()) {
            String id = officer.getPerson().getId();
            var options = new ArrayList<Choice>();
            if (group.getCommander() != officer.getPerson()) options.add(new Choice("COMMANDER", "任命为本人特遣队指挥官"));
            var captainShip = group.owned(captainAssignment.getOrDefault(group.owner(), ""));
            if (captainShip != null && !group.lost(captainShip))
                options.add(new Choice("CAPTAIN", "分配到 " + label(captainShip.getShipName())));
            options.add(new Choice("RETURN", "调回本人军官队伍"));
            rows.add(Card.of(CREW + group.group() + '.' + CareerBoard.hash(id), 10, "群组军官 · " + label(officer.getPerson().getNameString()),
                    "等级 " + officer.getPerson().getStats().getLevel(), group.owner(), id, "可整编", group.group(), options));
        }
    }

    @Override public String execute(String actor, Card card, String choice) {
        if (host.equals(actor) || !actor.equals(card.owner())) return "仅本人可以操作";
        if (cards(actor).stream().noneMatch(c -> c.id().equals(card.id()) && c.revision().equals(card.revision())
                && c.choices().stream().anyMatch(option -> option.id().equals(choice)))) return "舰队、停靠或资产情况已变化";
        var owner = CoopGuestMirrorHandle.current(actor);
        if ("NEW".equals(choice)) { selected.remove(actor); captainAssignment.remove(actor); return "已切换至新舰队"; }
        if ("HOLD".equals(choice)) {
            var group = fleets.get(selected.get(actor));
            var port = group == null ? port(actor, owner) : canConfigure(group, owner) ? group.support() : null;
            if (port == null) return "本人已离开原港口";
            Selection asset = card.id().startsWith(SOURCE) ? new Selection(card.target(), "") : new Selection("", card.target());
            beginHold(actor, group, port, asset);
            return "已登记本人资产划拨，等待本机移交回执";
        }
        if (List.of("RETRY_READBACK", "UNDO_READBACK").contains(choice)) {
            String id = card.id().substring((PREFIX + "order.").length());
            return resumeReview(id, actor, "UNDO_READBACK".equals(choice));
        }
        if ("CANCEL".equals(choice)) {
            String id = card.id().substring((PREFIX + "order.").length());
            var row = load(id);
            if (!actor.equals(row.get("actor"))) return "此回执归属已变化";
            phase(id, row, "ROLLBACK");
            return "已登记本人撤销划拨";
        }
        if (card.id().startsWith(NexPersonalSpecialForcesNavigation.PREFIX)) {
            var group = fleets.get(navigationGroup.get(actor));
            return group != null && actor.equals(group.owner()) && navigation.execute(group,card,choice)
                    ? "已更新本人的特遣队航线或整编地点" : "原生航线或目标已变化";
        }
        boolean team = card.id().startsWith(TEAM);
        String id = team ? card.target() : card.id().substring((card.id().startsWith(SHIP) ? SHIP : CREW).length()).split("\\.", 2)[0];
        var group = fleets.get(id);
        if (group == null || !actor.equals(group.owner())) return "特遣队归属已变化";
        switch (choice) {
            case "NAVIGATION" -> { navigationGroup.put(actor, group.group()); return "已打开本队目的地"; }
            case "INDEPENDENT" -> { group.toggleIndependent(); return "已更新本队独立行动"; }
            case "RECALL" -> { return group.go(TaskType.WAIT_ORBIT, group.home().getPrimaryEntity()) ? "已召回本人特遣队" : "航线已变化"; }
            case "PATROL" -> { return group.go(TaskType.PATROL, owner.getStarSystem().getCenter()) ? "已命令本人特遣队开始巡逻" : "航线已变化"; }
            case "FOLLOW" -> { return group.go(TaskType.FOLLOW_PLAYER, owner) ? "本队正在跟随本人舰队" : "航线已变化"; }
            case "WAIT" -> {
                var point = owner.getContainingLocation().createToken(new org.lwjgl.util.vector.Vector2f(owner.getLocation()));
                point.addTag("nex_player_location_token");
                return group.go(TaskType.WAIT_ORBIT, point) ? "本队将在指定位置等待" : "航线已变化";
            }
            case "AUTOTASK" -> { return group.assign(group.getRouteAI().pickTask(false,true)) ? "本队已接自主任务" : "当前没有可选任务"; }
            case "UNSTICK" -> { return group.recoverRoute(owner) ? "已按本队原目标恢复航线" : "当前航线无法恢复"; }
            default -> { }
        }
        if (!canConfigure(group, owner) || busy(id)) return "舰队需在母港停靠并完成待处理回执";
        var ship = card.id().startsWith(SHIP) ? group.owned(card.target()) : null;
        var officer = card.id().startsWith(CREW) ? NexPersonalFleetCustody.memberOfficer(group.inventory(), card.target()) : null;
        switch (choice) {
            case "CONFIGURE" -> { selected.put(actor, group.group()); captainAssignment.remove(actor); }
            case "FLAGSHIP" -> { if (!group.selectFlagship(ship)) return "该舰无法担任旗舰"; }
            case "COMMANDER" -> { if (!group.selectCommander(officer)) return "该军官已不在本队"; }
            case "SELECT_CAPTAIN" -> { if (ship != null) captainAssignment.put(actor, card.target()); }
            case "CAPTAIN" -> {
                var chosen = group.owned(captainAssignment.getOrDefault(actor, ""));
                if (officer == null || chosen == null || group.lost(chosen)) return "军官或受命舰船已变化";
                for (var member : group.inventory().getFleetData().getMembersListCopy())
                    if (member.getCaptain() == officer.getPerson()) member.setCaptain(null);
                chosen.setCaptain(officer.getPerson());
                group.inventory().forceSync();
            }
            case "REVIVE" -> beginRevive(actor, group, ship, false);
            case "REVIVE_ALL" -> {
                var lost = group.heldShips().stream().filter(group::lost).toList();
                var profile = CoopGuestSnapshotStore.latest(actor);
                if (profile == null || profile.getCredits() < rebuildCost(lost)) return "本人余额不足以重建全部损舰";
                for (var member : lost) beginRevive(actor, group, member, false);
            }
            case "RETURN" -> prepareReturn(actor, group, ship, officer);
            case "DISBAND" -> disband(actor, group);
            default -> { return "此特遣队选项已变化"; }
        }
        return "已登记本人特遣队操作";
    }

    private void beginHold(String actor, NexOwnedSpecialForces group, MarketAPI port, Selection asset) {
        String order = UUID.randomUUID().toString();
        String id = group == null ? UUID.randomUUID().toString() : group.group();
        pinnedMarkets.put(order, port);
        save(order, Map.of("actor", actor, "group", id, "port", port.getId(), "phase", "HOLD", "selection", asset.wire(),
                "creating", group == null ? 1 : 0));
    }

    private static long rebuildCost(List<FleetMemberAPI> ships) {
        return ships.stream().mapToLong(PlayerSpecialForcesIntel::getReviveCost).sum();
    }

    private void beginRevive(String actor, NexOwnedSpecialForces group, FleetMemberAPI ship, boolean automatic) {
        if (ship == null || !group.lost(ship)) return;
        String id = UUID.randomUUID().toString();
        save(id, Map.of("actor", actor, "group", group.group(), "phase", "REBUILD", "ship", group.originalId(ship),
                "port", group.support().getId(), "automatic", automatic ? 1 : 0,
                "fee", PlayerSpecialForcesIntel.getReviveCost(ship)));
    }

    private void disband(String actor, NexOwnedSpecialForces group) {
        var used = new HashSet<OfficerDataAPI>();
        var prepared = new LinkedHashMap<String, Map<String, Object>>();
        for (var ship : group.heldShips()) {
            var captain = ship.getCaptain();
            var officer = captain == null ? null : NexPersonalFleetCustody.memberOfficer(group.inventory(), captain.getId());
            if (officer != null && !used.add(officer)) officer = null;
            prepared.put(UUID.randomUUID().toString(), returnRow(actor, group, ship, officer));
        }
        for (var officer : group.inventory().getFleetData().getOfficersCopy()) if (!used.contains(officer))
            prepared.put(UUID.randomUUID().toString(), returnRow(actor, group, null, officer));
        prepared.forEach(this::save);
    }

    private void prepareReturn(String actor, NexOwnedSpecialForces group, FleetMemberAPI ship, OfficerDataAPI officer) {
        save(UUID.randomUUID().toString(), returnRow(actor, group, ship, officer));
    }

    private Map<String, Object> returnRow(String actor, NexOwnedSpecialForces group, FleetMemberAPI ship, OfficerDataAPI officer) {
        String manifest = group.manifest(ship, officer);
        CareerBoard.bounded(manifest, CoopGuestFleetImage.MAX_PORTABLE_ASSET_CHARS);
        return Map.of("actor", actor, "group", group.group(), "phase", "DETACH", "manifest", manifest);
    }

    @Override public void proof(String actor, Map<String, Object> packet) {
        if (!(packet.get("order") instanceof String id) || !(packet.get("asset") instanceof String manifest) || manifest.length() > CoopGuestFleetImage.MAX_PORTABLE_ASSET_CHARS) return;
        var row = load(id);
        if (row == null || !actor.equals(row.get("actor")) || !"HOLD".equals(row.get("phase"))) return;
        if (!Selection.read((String)row.get("selection")).equals(NexPersonalFleetCustody.identities(manifest))) return;
        Object old = row.putIfAbsent("manifest", manifest);
        if (old == null) save(id, row);
        else if (!old.equals(manifest)) phase(id, row, "ROLLBACK");
    }

    @Override public void advance() {
        for (String id : List.copyOf(orders.keySet())) {
            var row = load(id);
            try { advanceOrder(id, row); }
            catch (RuntimeException | LinkageError error) {
                review(id, row);
                CoopLog.warn(getClass(), "Personal special-forces transaction needs readback " + id, error);
            }
        }
        for (var group : List.copyOf(fleets.values())) {
            payBills(group);
            var owner = CoopGuestMirrorHandle.current(group.owner());
            group.refreshOwnerFollow(owner);
            autoRebuild(group, owner);
            if ((group.isEnding() || group.isEnded()) && group.bills().isEmpty()) fleets.remove(group.group(), group);
        }
    }

    private void advanceOrder(String id, Map<String, Object> row) {
        String actor = (String)row.get("actor"), groupId = (String)row.get("group");
        var owner = CoopGuestMirrorHandle.current(actor);
        var group = fleets.get(groupId);
        switch ((String)row.get("phase")) {
            case "HOLD" -> hold(id, row, actor, owner, group);
            case "INSTALLING" -> {
                if (installed(group, actor, Selection.read((String) row.get("selection")))) phase(id, row, "COMMIT");
                else review(id, row);
            }
            case "COMMIT" -> settleIntake(id, row, actor, "commit");
            case "ROLLBACK" -> settleIntake(id, row, actor, "rollback");
            case "DETACH" -> {
                if (group == null || !actor.equals(group.owner())) { review(id, row); return; }
                if (!canConfigure(group, owner)) return;
                var assets = NexPersonalFleetCustody.identities((String)row.get("manifest"));
                group.removeAsset(group.owned(assets.ship()), NexPersonalFleetCustody.memberOfficer(group.inventory(), assets.officer()));
                phase(id, row, "RETURN");
                if (group.heldShips().isEmpty() && group.inventory().getFleetData().getOfficersCopy().isEmpty()) {
                    group.closeEmpty();
                    selected.remove(actor, groupId);
                }
            }
            case "RETURN" -> {
                var effect = NexPersonalFleetCustody.request(actor, id, "return", (String)row.get("manifest"));
                transfers.queue(effect);
                if ("APPLIED".equals(transfers.status(effect.id()))) finish(id);
                else if (SetForFailure.includes(transfers.status(effect.id()))) review(id, row);
            }
            case "REBUILD" -> rebuild(id, row, actor, owner, group);
            case "REBUILD_REFUND" -> {
                int fee = ((Number)row.get("fee")).intValue();
                if (fee <= 0 || "APPLIED".equals(credits(id + ".refund", actor, fee))) finish(id);
            }
            default -> { }
        }
    }

    private void review(String id, Map<String, Object> row) {
        if (!"REVIEW".equals(row.get("phase"))) row.put("reviewPhase", row.get("phase"));
        phase(id, row, "REVIEW");
    }

    private static boolean anyInstalled(NexOwnedSpecialForces group, Selection selection) {
        return group != null && (group.owned(selection.ship()) != null
                || NexPersonalFleetCustody.memberOfficer(group.inventory(), selection.officer()) != null);
    }

    private String resumeReview(String id, String actor, boolean undo) {
        var row = load(id);
        if (row == null || !actor.equals(row.get("actor")) || !"REVIEW".equals(row.get("phase"))) return "此回执已变化";
        var group = fleets.get(row.get("group"));
        String stage = (String) row.get("reviewPhase");
        if (row.get("selection") instanceof String wire) {
            var selection = Selection.read(wire);
            if ((undo || "ROLLBACK".equals(stage)) && anyInstalled(group, selection))
                return "原队仍持有资产，请先核对原单";
            if (undo || "ROLLBACK".equals(stage)) {
                transfers.retryCustody(NexPersonalFleetCustody.request(actor,id,"rollback",""));
                phase(id,row,"ROLLBACK");
            } else if (installed(group, actor, selection)) {
                transfers.retryCustody(NexPersonalFleetCustody.request(actor,id,"commit",""));
                phase(id,row,"COMMIT");
            } else {
                if (anyInstalled(group,selection)) {
                    group.removeAsset(group.owned(selection.ship()), NexPersonalFleetCustody.memberOfficer(group.inventory(), selection.officer()));
                    if (((Number)row.get("creating")).intValue() == 1 && group.heldShips().isEmpty()) {
                        group.closeEmpty();
                        fleets.remove(group.group(),group);
                    }
                }
                transfers.retryCustody(NexPersonalFleetCustody.request(actor,id,"hold",wire));
                phase(id,row,"HOLD");
            }
        } else if (row.get("manifest") instanceof String manifest) {
            var delivery = NexPersonalFleetCustody.request(actor,id,"return",manifest);
            if (transfers.isQueued(delivery.id()) || "RETURN".equals(stage)) {
                transfers.retryCustody(delivery);
                phase(id,row,"RETURN");
            } else if (group != null && actor.equals(group.owner())) {
                phase(id,row,"DETACH");
            } else {
                return "找不到此队的原始归属，已保留资产凭据";
            }
        } else {
            phase(id,row,"REBUILD_REFUND".equals(stage) ? stage : "REBUILD");
        }
        return "已按本人原回执继续核对";
    }

    private static boolean installed(NexOwnedSpecialForces group, String actor, Selection selection) {
        return group != null && actor.equals(group.owner()) && group.getRoute() != null && group.inventory() != null
                && (selection.ship().isEmpty() || group.owned(selection.ship()) != null)
                && (selection.officer().isEmpty() || NexPersonalFleetCustody.memberOfficer(group.inventory(), selection.officer()) != null);
    }

    private void hold(String id, Map<String, Object> row, String actor, CampaignFleetAPI owner, NexOwnedSpecialForces group) {
        var hold = NexPersonalFleetCustody.request(actor, id, "hold", (String)row.get("selection"));
        var market = pinnedMarkets.get(id);
        boolean creating = ((Number)row.get("creating")).intValue() == 1;
        boolean live = market != null && (creating ? group == null && market == port(actor, owner)
                : group != null && group.support() == market && canConfigure(group, owner));
        if (!transfers.isQueued(hold.id()) && !live) { finish(id); return; }
        transfers.queue(hold);
        String status = transfers.status(hold.id());
        if ("REFUSED".equals(status)) { finish(id); return; }
        if ("REVIEW".equals(status)) { review(id, row); return; }
        if (!"APPLIED".equals(status) || !(row.get("manifest") instanceof String manifest)) return;
        if (owner == null) return;
        if (!live) { phase(id, row, "ROLLBACK"); return; }
        if (anyInstalled(group, Selection.read((String) row.get("selection")))) {
            phase(id,row,"REVIEW");
            return;
        }
        CoopGuestFleetImage.FleetAsset member;
        try { member = CoopGuestFleetImage.prepareFleetAsset(manifest); }
        catch (RuntimeException | LinkageError failure) { phase(id, row, "ROLLBACK"); return; }
        if (creating) {
            group = new NexOwnedSpecialForces(market, actor, (String)row.get("group"));
            fleets.put(group.group(), group);
        }
        phase(id, row, "INSTALLING");
        if (!(creating ? group.launch(member) : group.addAsset(member))) {
            if (creating) fleets.remove(group.group(), group);
            phase(id, row, "ROLLBACK");
            return;
        }
        selected.put(actor, group.group());
        phase(id, row, "COMMIT");
    }

    private void settleIntake(String id, Map<String, Object> row, String actor, String operation) {
        var hold = NexPersonalFleetCustody.request(actor, id, "hold", (String)row.get("selection"));
        String held = transfers.status(hold.id());
        if ("rollback".equals(operation) && (!transfers.isQueued(hold.id()) || "REFUSED".equals(held))) { finish(id); return; }
        if (!"APPLIED".equals(held) && !("rollback".equals(operation) && "REVIEW".equals(held))) return;
        var receipt = NexPersonalFleetCustody.request(actor, id, operation, "");
        transfers.queue(receipt);
        String result = transfers.status(receipt.id());
        if ("APPLIED".equals(result)) finish(id);
        else if (SetForFailure.includes(result)) review(id, row);
    }

    private void rebuild(String id, Map<String, Object> row, String actor, CampaignFleetAPI owner, NexOwnedSpecialForces group) {
        var ship = group == null ? null : group.owned((String)row.get("ship"));
        int fee = ((Number)row.get("fee")).intValue();
        if (group != null && group.payRecorded(id)) { finish(id); return; }
        String debit = "psf.rebuild." + id;
        boolean automatic = ((Number)row.getOrDefault("automatic",0)).intValue() == 1;
        boolean valid = group != null && actor.equals(group.owner())
                && Objects.equals(row.getOrDefault("port",group.home().getId()),group.support().getId())
                && (automatic ? group.independent() && readyAtSupport(group,owner) : canConfigure(group,owner))
                && ship != null && group.lost(ship) && PlayerSpecialForcesIntel.getReviveCost(ship) == fee;
        if (!valid && !transfers.isQueued(debit)) { finish(id); return; }
        String state = fee <= 0 ? "APPLIED" : credits(debit, actor, -fee);
        if ("APPLIED".equals(state)) {
            if (valid && group.revive(id, ship)) finish(id);
            else phase(id, row, "REBUILD_REFUND");
        } else if ("REFUSED".equals(state)) {
            if (automatic && group != null) group.pauseAutomaticRepair();
            finish(id);
        } else if ("REVIEW".equals(state)) review(id, row);
    }

    private void autoRebuild(NexOwnedSpecialForces group, CampaignFleetAPI owner) {
        if (!available(owner) || !group.wantsAutomaticRepair() || group.isEnded() || group.isEnding()
                || busy(group.group()) || !group.bills().isEmpty()
                || !NexPersonalSpecialForcesNavigation.supportPort(sector, group, group.support())) return;
        var profile = CoopGuestSnapshotStore.latest(group.owner());
        var lost = group.heldShips().stream().filter(group::lost).toList();
        if (lost.isEmpty() || profile == null || rebuildCost(lost) > profile.getCredits()
                * PlayerSpecialForcesIntel.MAX_COST_FRACTION_FOR_AUTO_REBUILD) return;
        if (readyAtSupport(group, owner)) {
            for (var member : lost) beginRevive(group.owner(), group, member, true);
        } else {
            var active = group.liveFleet();
            var current = group.getRouteAI().getCurrentTask();
            if (available(active) && (current == null || current.type != TaskType.WAIT_ORBIT
                    || current.getEntity() != group.support().getPrimaryEntity()))
                group.go(TaskType.WAIT_ORBIT, group.support().getPrimaryEntity());
        }
    }

    private void payBills(NexOwnedSpecialForces group) {
        var profile = CoopGuestSnapshotStore.latest(group.owner());
        if (profile == null || CoopGuestMirrorHandle.current(group.owner()) == null || group.bills().isEmpty()) return;
        var bill = group.bills().entrySet().iterator().next();
        if (bill.getValue() <= 0) { group.bills().remove(bill.getKey()); return; }
        if (!transfers.isQueued(bill.getKey()) && profile.getCredits() < bill.getValue()) return;
        String status = credits(bill.getKey(), group.owner(), -bill.getValue());
        if ("APPLIED".equals(status)) group.bills().remove(bill.getKey());
        else if ("REFUSED".equals(status)) group.retryBill(bill.getKey(), bill.getValue());
    }

    private String credits(String id, String actor, int quantity) {
        transfers.queue(new CareerTransfers.Effect(id, actor, "CREDITS", "", "", quantity));
        return transfers.status(id);
    }

    private MarketAPI port(String actor, CampaignFleetAPI fleet) {
        if (!available(fleet) || sector.getEconomy() == null) return null;
        for (var market : sector.getEconomy().getMarketsCopy()) if (validPort(market) && docked.test(actor, market.getId())
                && NativeCareerMissions.near(fleet, market.getPrimaryEntity())) return market;
        return null;
    }

    private boolean validPort(MarketAPI market) {
        return market != null && market.isPlayerOwned() && market.isInEconomy() && !market.isHidden() && market.getPrimaryEntity() != null
                && sector.getEconomy().getMarket(market.getId()) == market && NexUtilsMarket.hasWorkingSpaceport(market);
    }

    private boolean canConfigure(NexOwnedSpecialForces group, CampaignFleetAPI owner) {
        return readyAtSupport(group,owner) && docked.test(group.owner(),group.support().getId())
                && NativeCareerMissions.near(owner,group.support().getPrimaryEntity());
    }

    private boolean readyAtSupport(NexOwnedSpecialForces group, CampaignFleetAPI owner) {
        if (!available(owner) || group == null || group.isEnded() || group.isEnding() || group.inventory() == null
                || !NexPersonalSpecialForcesNavigation.supportPort(sector,group,group.support())) return false;
        var fleet = group.liveFleet();
        return fleet == null || available(fleet) && atHome(fleet,group.support().getPrimaryEntity());
    }

    static boolean atHome(CampaignFleetAPI fleet, SectorEntityToken home) {
        if (home == null || fleet.getContainingLocation() == null || fleet.getContainingLocation() != home.getContainingLocation()) return false;
        var assignment = fleet.getCurrentAssignment();
        if (assignment != null && assignment.getAssignment() == FleetAssignment.ORBIT_PASSIVE
                && assignment.getTarget() == home) return true;
        return NativeCareerMissions.near(fleet, home);
    }

    private static boolean available(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null && fleet.getContainingLocation() != null;
    }

    private static FleetMemberAPI sourceMember(CampaignFleetAPI fleet, String id) {
        return fleet.getFleetData().getMembersListCopy().stream()
                .filter(ship -> id.equals(CoopGuestMirrorHandle.sourceMemberId(fleet, ship.getId()))).findFirst().orElse(null);
    }

    private boolean busy(String group) { return orders.values().stream().map(CoopJson::parseObject).anyMatch(row -> group.equals(row.get("group"))); }
    private boolean hasIntake(String actor) { return orders.values().stream().map(CoopJson::parseObject)
            .anyMatch(row -> actor.equals(row.get("actor")) && row.containsKey("selection")); }
    private Map<String, Object> load(String id) { return orders.containsKey(id) ? new LinkedHashMap<>(CoopJson.parseObject(orders.get(id))) : null; }
    private void save(String id, Map<String, Object> row) { orders.put(id, json(row)); }
    private void phase(String id, Map<String, Object> row, String state) { row.put("phase", state); save(id, row); }
    private void finish(String id) { orders.remove(id); pinnedMarkets.remove(id); }
    private static String label(String value) { return NexGroundDeployment.label(value); }

    private static final class SetForFailure {
        static boolean includes(String status) { return "REFUSED".equals(status) || "REVIEW".equals(status); }
    }
}
