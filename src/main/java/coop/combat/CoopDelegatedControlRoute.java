package coop.combat;

import coop.net.CoopMessages;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

import static coop.net.CoopMessages.Type.*;

/** Wire identity and direction rules for the room host's delegated combat relay. */
final class CoopDelegatedControlRoute {
    private static final Set<CoopMessages.Type> CONTROL = Set.of(
            COMBAT_SYNC, DEPLOYMENT_POOL, BATTLE_TRANSITION, COMBAT_ENTITY_ACK, COMBAT_ENTITY_REQUEST, COMBAT_PAUSE,
            FLEET_COMMAND_REQUEST, FLEET_COMMAND_RESULT);
    private static final Set<String> AUTHORITY_SYNC = Set.of("HELLO", "BEGIN", "PART", "COMMIT", "EVENT", "HELD", "INPUT_ACK");
    private static final Set<String> REPLICA_SYNC = Set.of("REPORT", "REQUEST", "ACK", "EVENT_ACK", "INPUT");
    private static final Set<String> REPLICA_DEPLOYMENT = Set.of("REQUEST", "PLAN");

    private CoopDelegatedControlRoute() {}

    static boolean handles(CoopMessages.Type type) {
        return CONTROL.contains(type);
    }

    static boolean directed(CoopMessages.Type type) {
        return type == COMBAT_SYNC || type == COMBAT_PAUSE || type == FLEET_COMMAND_REQUEST || type == FLEET_COMMAND_RESULT;
    }

    static boolean checkTacticalControl(CoopMessages.Message message, CoopMessages.Payload payload,
                                        CoopDelegatedBattleCoordinator.Binding binding, CoopBattleTransition.Phase phase) {
        boolean authority = binding.authority().equals(message.senderId());
        switch (message.type()) {
            case COMBAT_SYNC -> {
                if (!(authority ? AUTHORITY_SYNC : REPLICA_SYNC).contains(payload.requiredString("action")))
                    throw new IllegalArgumentException("delegated sync direction");
                if ("INPUT".equals(payload.requiredString("action")) && phase!=CoopBattleTransition.Phase.ACTIVE) return false;
            }
            case DEPLOYMENT_POOL -> {
                String action = payload.requiredString("action");
                if (!(authority ? "STATE".equals(action) : REPLICA_DEPLOYMENT.contains(action)))
                    throw new IllegalArgumentException("delegated deployment direction");
                if (!authority && phase != CoopBattleTransition.Phase.ACTIVE) return false;
            }
            case COMBAT_PAUSE -> {
                if (phase != CoopBattleTransition.Phase.ACTIVE) return false;
                checkPause(payload, authority);
            }
            case FLEET_COMMAND_REQUEST -> {
                var request = CoopMessages.parseFleetCommandRequest(message);
                return phase == CoopBattleTransition.Phase.ACTIVE && !authority && binding.battleId().equals(request.battleId())
                        && message.senderId().equals(request.playerId());
            }
            case FLEET_COMMAND_RESULT -> {
                var result = CoopMessages.parseFleetCommandResult(message);
                return phase == CoopBattleTransition.Phase.ACTIVE && authority && binding.battleId().equals(result.battleId())
                        && payload.requiredString("target").equals(result.playerId());
            }
            default -> {
                if (authority) throw new IllegalArgumentException("authority cannot acknowledge its replica");
            }
        }
        return true;
    }

    private static void checkPause(CoopMessages.Payload payload, boolean authority) {
        String action = payload.requiredString("action");
        if (!(authority ? "STATE" : "ACK").equals(action)) throw new IllegalArgumentException("delegated pause direction");
        String epoch = payload.requiredString("epoch");
        long revision = payload.requiredLong("revision");
        long paused = authority ? payload.requiredLong("paused") : 0;
        if (epoch.isBlank() || epoch.length() > 128 || revision < 0 || paused < 0 || paused > 1)
            throw new IllegalArgumentException("delegated pause state");
    }

    static String directedRecipient(CoopMessages.Message message, CoopMessages.Payload payload,
                                     CoopDelegatedBattleCoordinator.Binding binding) {
        boolean authority = binding.authority().equals(message.senderId());
        String target = payload.requiredString("target");
        if (!(authority ? binding.replicas().contains(target) : binding.authority().equals(target)))
            throw new IllegalArgumentException("delegated sync recipient");
        String owner = authority ? target : message.senderId();
        if (!Objects.equals(payload.requiredString("lease"), binding.leases().get(owner)))
            throw new IllegalArgumentException("delegated sync lease");
        return target;
    }

    static String lossRound(String ledgerId, String owner) {
        String prefix = "shared:";
        String suffix = ":" + owner;
        int end = ledgerId.length() - suffix.length();
        return end > prefix.length() && ledgerId.startsWith(prefix) && ledgerId.endsWith(suffix)
                ? ledgerId.substring(prefix.length(), end) : "";
    }

    static void checkFinalLoss(CoopBattleTransition.Phase phase, String previous, String payload) {
        boolean replay = payload.equals(previous);
        if (!phase.returnPending() && !(phase == CoopBattleTransition.Phase.CLOSED && replay))
            throw new IllegalArgumentException("delegated loss owner/authority/phase");
        if (previous != null && !replay) throw new IllegalArgumentException("changed final loss journal");
    }

    static CoopMessages.Message unwrap(CoopMessages.Message message, CoopMessages.Payload payload,
                                       CoopDelegatedBattleCoordinator.Binding binding) {
        String actor = payload.requiredString("actor");
        if (!binding.players().contains(actor)) throw new IllegalArgumentException("delegated actor");
        var type = CoopMessages.Type.valueOf(payload.requiredString("type"));
        if (!handles(type)) throw new IllegalArgumentException("delegated control type");
        return new CoopMessages.Message(type, message.sessionId(), message.seq(), message.sentAtMillis(),
                payload.requiredString("payload"), actor);
    }

    static void checkForwardedPause(CoopMessages.Message message, CoopDelegatedBattleCoordinator.Binding binding,
                                    String player, String lease) {
        var payload = CoopMessages.payload(message);
        boolean state = "STATE".equals(payload.requiredString("action"));
        if (!binding.battleId().equals(payload.requiredString("battleId"))
                || !player.equals(payload.requiredString("target"))
                || !(state ? binding.authority().equals(message.senderId())
                        && Objects.equals(lease, payload.requiredString("lease"))
                        : "ACK".equals(payload.requiredString("action")) && player.equals(binding.authority())
                        && Objects.equals(binding.leases().get(message.senderId()), payload.requiredString("lease"))))
            throw new IllegalArgumentException("delegated pause envelope");
    }

    static Set<String> terminalWithdrawals(CoopMessages.Message message, CoopMessages.Payload payload,
                                           CoopDelegatedBattleCoordinator.Binding binding) {
        var terminal = CoopMessages.parseBattleTransition(message);
        if (!binding.authority().equals(message.senderId()) || !binding.battleId().equals(terminal.battleId())
                || !terminal.transitionId().equals("st1." + binding.battleId())
                || terminal.action() != CoopMessages.BattleTransitionAction.RETURN_BEGIN)
            throw new IllegalArgumentException("terminal replay identity");
        var withdrawn = new LinkedHashSet<>(CoopCombatEngineReplica.unpack(payload.requiredString("withdrawn")));
        if (!binding.replicas().containsAll(withdrawn)) throw new IllegalArgumentException("terminal withdrawal roster");
        return withdrawn;
    }

    static boolean cancellationMatches(CoopDelegatedBattleCoordinator.Binding binding, CoopMessages.Payload payload,
                                       String player, String lease) {
        return player.equals(payload.requiredString("targetPlayer")) && Objects.equals(lease, payload.requiredString("lease"))
                && binding.authority().equals(payload.requiredString("authority"))
                && binding.permit().equals(payload.requiredString("permit"))
                && binding.target().equals(payload.requiredString("target"))
                && binding.location().equals(payload.requiredString("location"))
                && binding.players().equals(Set.copyOf(CoopCombatEngineReplica.unpack(payload.requiredString("players"))));
    }
}
