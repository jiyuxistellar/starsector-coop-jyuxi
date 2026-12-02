package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexPublicAccess.invoke;

/** Runs Nexerelin's Fire Support ability from the actual paying fleet commander. */
final class NexGroundFireSupport {
    private static final String ABILITY = "exerelin.campaign.intel.groundbattle.plugins.FireSupportAbilityPlugin";
    private static final String CHOICE = "ORBITAL.";
    private static final int MAX_REQUESTS = 4096;
    private final CareerTransfers transfers;
    private final Access access;
    private final Map<String, String> journal;

    record Position(IntelInfoPlugin battle, Object unit, CampaignFleetAPI fleet) {}

    @FunctionalInterface
    interface Access {
        Position position(String actor, String deployment) throws ReflectiveOperationException;
    }

    private record Target(String industry, String name, int turn, int fuel, String fleet,
                          Object ability, Object side, Object site, PersonAPI commander) {
        String revision() {
            return CareerBoard.hash(CoopNexCommandLedger.json(List.of(industry, turn, fuel, fleet)));
        }
    }

    private record Request(String id, String actor, String deployment, String industry, String revision, int fuel, String state) {
        static Request read(String raw) {
            var m = CoopJson.parseObject(raw);
            return new Request((String) m.get("id"), (String) m.get("actor"), (String) m.get("deployment"),
                    (String) m.get("industry"), (String) m.get("revision"),
                    Math.toIntExact(((Number) m.get("fuel")).longValue()), (String) m.get("state"));
        }

        Request as(String next) { return new Request(id, actor, deployment, industry, revision, fuel, next); }

        String write() {
            return CoopNexCommandLedger.json(Map.of("id", id, "actor", actor, "deployment", deployment,
                    "industry", industry, "revision", revision, "fuel", fuel, "state", state));
        }
    }

    NexGroundFireSupport(SectorAPI sector, CareerTransfers transfers, Access access) {
        this.transfers = transfers;
        this.access = access;
        journal = CareerBoard.table(sector.getPersistentData(), "nexGroundFireSupport");
    }

    List<CareerBoard.Card> cards(String actor) {
        var cards = new ArrayList<CareerBoard.Card>();
        for (var row : rows()) {
            if (!actor.equals(row.actor())) continue;
            String state = switch (row.state()) {
                case "PAYING" -> "等待扣除燃料";
                case "ACTIVE" -> "原生轨道支援已执行";
                case "REVERSING" -> "等待退还燃料";
                case "CANCELLED" -> "轨道支援已取消";
                default -> "轨道支援待核对";
            };
            cards.add(CareerBoard.Card.of(NexGroundDeployment.CARD_PREFIX + "support." + row.id(), 10,
                    "轨道火力支援 · " + row.industry(), "燃料 " + row.fuel(), actor, row.industry(),
                    state, row.revision(), List.of()));
        }
        return cards;
    }

    List<CareerBoard.Choice> choices(String actor, String deployment) throws ReflectiveOperationException {
        if (journal.size() >= MAX_REQUESTS || pending(actor, deployment)) return List.of();
        List<CareerBoard.Choice> choices = new ArrayList<>();
        for (var target : targets(actor, deployment)) {
            if (choices.size() >= 25) break;
            choices.add(new CareerBoard.Choice(CHOICE + target.revision(),
                    "轨道火力支援 · " + target.name() + " · 燃料 " + target.fuel()));
        }
        return choices;
    }

    static boolean owns(String action) { return action.startsWith(CHOICE); }

    String request(String actor, String deployment, String action) throws ReflectiveOperationException {
        if (journal.size() >= MAX_REQUESTS || pending(actor, deployment)) return "已有本人支援等待结算";
        var target = targets(actor, deployment).stream().filter(t -> action.equals(CHOICE + t.revision())).findFirst().orElse(null);
        if (target == null) return "支援目标、舰队或费用已变化";
        var request = new Request(UUID.randomUUID().toString(), actor, deployment, target.industry(),
                target.revision(), target.fuel(), "PAYING");
        save(request);
        return "等待本人燃料扣除回执";
    }

    void advance() {
        for (var request : rows()) {
            try {
                if ("PAYING".equals(request.state())) payAndFire(request);
                else if ("REVERSING".equals(request.state())) reverse(request);
                else if ("APPLYING".equals(request.state())) save(request.as("REVIEW"));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                CoopLog.warn(getClass(), "Nex ground fire support requires review: " + request.id(), ex);
                var latest = Request.read(journal.get(request.id()));
                save(latest.as("PAYING".equals(latest.state()) ? "REVERSING" : "REVIEW"));
            }
        }
    }

    private void payAndFire(Request request) throws ReflectiveOperationException {
        var target = targets(request.actor(), request.deployment()).stream()
                .filter(t -> request.revision().equals(t.revision())).findFirst().orElse(null);
        if (target == null) {
            save(request.as("REVERSING"));
            return;
        }
        if (request.fuel() > 0) {
            var debit = effect(request, false);
            transfers.queue(debit);
            String status = transfers.status(debit.id());
            if ("PENDING".equals(status)) return;
            if (!"APPLIED".equals(status)) {
                save(request.as("REFUSED".equals(status) ? "CANCELLED" : "REVIEW"));
                return;
            }
        }
        save(request.as("APPLYING"));
        int priorCooldown = ((Number) invoke(target.side(), "getGlobalAbilityCooldown")).intValue();
        invoke(target.ability(), "setTarget", target.site());
        invoke(target.ability(), "activate", null, target.commander());
        int cooldown = ((Number) invoke(target.side(), "getGlobalAbilityCooldown")).intValue();
        if (cooldown <= priorCooldown) throw new IllegalStateException("native fire support was not confirmed");
        save(request.as("ACTIVE"));
    }

    private void reverse(Request request) {
        if (request.fuel() == 0) {
            save(request.as("CANCELLED"));
            return;
        }
        var debit = effect(request, false);
        if (!transfers.isQueued(debit.id())) {
            save(request.as("CANCELLED"));
            return;
        }
        switch (transfers.status(debit.id())) {
            case "PENDING" -> { return; }
            case "REFUSED" -> save(request.as("CANCELLED"));
            case "APPLIED" -> {
                var refund = effect(request, true);
                transfers.queue(refund);
                String outcome = transfers.status(refund.id());
                if (!"PENDING".equals(outcome))
                    save(request.as("APPLIED".equals(outcome) ? "CANCELLED" : "REVIEW"));
            }
            default -> save(request.as("REVIEW"));
        }
    }

    private List<Target> targets(String actor, String deployment) throws ReflectiveOperationException {
        Position position = access.position(actor, deployment);
        if (position == null) return List.of();
        CampaignFleetAPI fleet = position.fleet();
        PersonAPI commander = fleet.getCommander();
        if (commander == null || commander.isPlayer() || commander.getFleet() != fleet) return List.of();
        var battle = position.battle();
        var side = invoke(battle, "getSide", invoke(position.unit(), "isAttacker"));
        Class<?> supported = NexGroundDeployment.type(ABILITY);
        Object ability = null;
        for (Object candidate : NexGroundDeployment.list(invoke(side, "getAbilities"))) {
            if (candidate.getClass() != supported || !"fireSupport".equals(invoke(candidate, "getId"))) continue;
            if (ability != null) return List.of();
            ability = candidate;
        }
        if (ability == null || invoke(ability, "getDisabledReason", commander) != null) return List.of();
        int fuel = ((Number) invoke(ability, "getFuelCost", fleet)).intValue();
        if (fuel < 0 || fuel > 100000000) return List.of();
        int turn = NexGroundDeployment.turn(battle);
        List<Target> targets = new ArrayList<>();
        for (Object target : NexGroundDeployment.list(invoke(ability, "getTargetIndustries"))) {
            String industry = NexGroundDeployment.industryId(target);
            if (industry != null && targets.stream().noneMatch(t -> industry.equals(t.industry())))
                targets.add(new Target(industry, NexGroundDeployment.label(invoke(target, "getName")),
                        turn, fuel, fleet.getId(), ability, side, target, commander));
        }
        return targets;
    }

    private boolean pending(String actor, String deployment) {
        return rows().stream().anyMatch(row -> row.actor().equals(actor) && row.deployment().equals(deployment)
                && List.of("PAYING", "APPLYING", "REVERSING").contains(row.state()));
    }

    private List<Request> rows() { return journal.values().stream().map(Request::read).toList(); }

    private void save(Request request) { journal.put(request.id(), request.write()); }

    private static CareerTransfers.Effect effect(Request request, boolean refund) {
        return new CareerTransfers.Effect("nex-fire." + request.id() + (refund ? ".refund" : ".fuel"),
                request.actor(), "COMMODITY", Commodities.FUEL, "", refund ? request.fuel() : -request.fuel());
    }
}
