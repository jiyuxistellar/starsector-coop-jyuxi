package coop.career;

import coop.combat.CoopBattleResult;
import coop.combat.CoopDelegatedBattleCoordinator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** A recipient loss must name the handed-over hull in this original patrol's sealed winning round. */
final class NativeDiktatBattleProof {
    private NativeDiktatBattleProof() {}

    static boolean destroyed(Map<String, Object> save, String host, NativeDiktatHandoverLedger.Offer transfer) {
        return defeat(save, host, transfer) != null;
    }

    record Defeat(String round, String authority, Set<String> lost) {
        Defeat {
            CareerBoard.word(round, 800);
            CareerBoard.word(authority, 160);
            lost = Set.copyOf(lost);
            if (lost.isEmpty() || lost.size() > 512) throw new IllegalArgumentException("invalid recipient casualty count");
            lost.forEach(member -> CareerBoard.word(member, 256));
        }

        Map<String, Object> wire() {
            return Map.of("round", round, "authority", authority, "lost", List.copyOf(new TreeSet<>(lost)));
        }

        static Defeat read(Map<String, Object> wire) {
            if (!(wire.get("lost") instanceof List<?> rows) || rows.isEmpty() || rows.size() > 512)
                throw new IllegalArgumentException("invalid recipient casualty list");
            var lost = new TreeSet<String>();
            for (Object row : rows) {
                if (!(row instanceof String id) || !lost.add(id)) throw new IllegalArgumentException("ambiguous recipient casualty");
            }
            return new Defeat((String) wire.get("round"), (String) wire.get("authority"), lost);
        }
    }

    record Injury(float hull, float readiness) {
        Injury {
            if (!Float.isFinite(hull) || hull <= 0f || hull > 1f
                    || !Float.isFinite(readiness) || readiness < 0f || readiness > 1f)
                throw new IllegalArgumentException("invalid surviving recipient hull or readiness");
        }
    }

    record Damage(String round, String authority, Set<String> lost, Map<String, Injury> remaining) {
        Damage {
            CareerBoard.word(round, 800);
            CareerBoard.word(authority, 160);
            lost = Set.copyOf(lost);
            remaining = Map.copyOf(remaining);
            if (remaining.isEmpty() || lost.size() + remaining.size() > 512
                    || remaining.keySet().stream().anyMatch(lost::contains))
                throw new IllegalArgumentException("invalid surviving recipient roster");
            lost.forEach(member -> CareerBoard.word(member, 256));
            remaining.keySet().forEach(member -> CareerBoard.word(member, 256));
        }

        Map<String, Object> wire() {
            var roster = new ArrayList<List<Object>>();
            new TreeMap<>(remaining).forEach((id, injury) -> roster.add(List.of(
                    id, Float.toHexString(injury.hull()), Float.toHexString(injury.readiness()))));
            return Map.of("round", round, "authority", authority, "lost", List.copyOf(new TreeSet<>(lost)), "remaining", roster);
        }

        static Damage read(Map<String, Object> wire) {
            if (!(wire.get("lost") instanceof List<?> losses) || !(wire.get("remaining") instanceof List<?> survivors)
                    || losses.size() + survivors.size() > 512) throw new IllegalArgumentException("invalid recipient roster size");
            var lost = new TreeSet<String>();
            for (Object row : losses) {
                if (!(row instanceof String id) || !lost.add(id)) throw new IllegalArgumentException("ambiguous recipient casualty");
            }
            var damage = new LinkedHashMap<String, Injury>();
            for (Object row : survivors) {
                if (!(row instanceof List<?> ship) || ship.size() != 3
                        || damage.putIfAbsent((String) ship.get(0), new Injury(Float.parseFloat((String) ship.get(1)),
                        Float.parseFloat((String) ship.get(2)))) != null) throw new IllegalArgumentException("ambiguous surviving recipient");
            }
            return new Damage((String) wire.get("round"), (String) wire.get("authority"), lost, damage);
        }
    }

    static boolean matchesRoundRoster(CoopBattleResult result, String target, NativeDiktatPatrolState baseline,
                                      Damage damage) {
        if (damage == null || !damage.authority().equals(result.engagingPlayerId()) || !damage.round().equals(result.battleId())
                || result.destroyedFleetIds().contains(target)) return false;
        var fleets = result.survivingFleets().stream().filter(f -> target.equals(f.coopFleetId())).toList();
        if (fleets.size() != 1 || !fleets.get(0).hostMemberIds()) return false;
        var ids = new TreeSet<String>();
        for (var member : fleets.get(0).members()) {
            var id = member.fleetMemberId();
            var original = baseline.ships().get(id);
            var injury = damage.remaining().get(id);
            if (original == null || injury == null || !original.hull().equals(member.hullId()) || !ids.add(id)
                    || !injury.equals(new Injury(member.hullFraction(), member.cr()))) return false;
        }
        if (!ids.equals(damage.remaining().keySet())) return false;
        ids.addAll(damage.lost());
        return ids.equals(baseline.roster());
    }

    static Damage surviving(Map<String, Object> save, String host, NativeDiktatHandoverLedger.Offer transfer,
                            CoopBattleResult result) {
        if (save == null || !"WIN".equals(result.outcome())) return null;
        var committed = CoopEncounterRounds.get(save, result.battleId());
        String target = transfer.patrol(), authority = result.engagingPlayerId();
        if (committed == null || !authority.equals(committed.authority()) || !committed.players().contains(authority)
                || !committed.targets().contains(target) || CoopEncounterRounds.defeat(save, result.battleId(), target) != null
                || !host.equals(authority) && !CoopDelegatedBattleCoordinator.settledTargetWin(save, result.battleId(), authority, target))
            return null;
        var casualties = CoopEncounterRounds.casualties(save, result.battleId(), target);
        if (casualties != null && (!authority.equals(casualties.authority()) || !casualties.returnSettled())) return null;
        var fleets = result.survivingFleets().stream().filter(fleet -> target.equals(fleet.coopFleetId())).toList();
        if (fleets.size() != 1 || !fleets.get(0).hostMemberIds() || fleets.get(0).members().isEmpty()
                || result.destroyedFleetIds().contains(target)) return null;
        Set<String> lost = casualties == null ? Set.of() : casualties.memberIds();
        var remaining = new LinkedHashMap<String, Injury>();
        for (var member : fleets.get(0).members()) {
            if (remaining.putIfAbsent(member.fleetMemberId(), new Injury(member.hullFraction(), member.cr())) != null) return null;
        }
        if (!lost.contains(transfer.member()) && !remaining.containsKey(transfer.member())
                && !surrenderedHullAlreadyLost(save, transfer)) return null;
        return new Damage(result.battleId(), authority, lost, remaining);
    }

    private static String damageKey(NativeDiktatHandoverLedger.Offer transfer) {
        return "coop.diktatPatrolDamage.v1." + transfer.token();
    }

    static Damage pendingDamage(Map<String, Object> save, NativeDiktatHandoverLedger.Offer transfer) {
        Object raw = save.get(damageKey(transfer));
        return raw instanceof String encoded ? Damage.read(coop.net.CoopJson.parseObject(encoded)) : null;
    }

    static Damage appliedDamage(Map<String,Object> save, NativeDiktatHandoverLedger.Offer transfer, String round) {
        Object raw = save.get(damageKey(transfer) + ".applied:" + round);
        return raw instanceof String encoded ? Damage.read(coop.net.CoopJson.parseObject(encoded)) : null;
    }

    static boolean retainDamage(Map<String, Object> save, NativeDiktatHandoverLedger.Offer transfer, Damage damage) {
        var pending = pendingDamage(save, transfer);
        if (pending != null) return pending.equals(damage);
        String receipt = damageKey(transfer) + ".applied:" + damage.round();
        String body = coop.compat.CoopNexCommandLedger.json(damage.wire());
        if (save.containsKey(receipt)) return body.equals(save.get(receipt));
        if (save.containsKey(damageKey(transfer) + ".nativeDefeat")) return false;
        save.put(damageKey(transfer), body);
        return true;
    }

    static boolean acknowledgeDamage(Map<String, Object> save, NativeDiktatHandoverLedger.Offer transfer, Damage damage) {
        if (!damage.equals(pendingDamage(save, transfer))) return false;
        save.put(damageKey(transfer) + ".applied:" + damage.round(), coop.compat.CoopNexCommandLedger.json(damage.wire()));
        if (damage.lost().contains(transfer.member())) save.put(damageKey(transfer) + ".surrenderedHullLost", Boolean.TRUE);
        save.remove(damageKey(transfer));
        return true;
    }

    static boolean surrenderedHullAlreadyLost(Map<String,Object> save, NativeDiktatHandoverLedger.Offer transfer) {
        return Boolean.TRUE.equals(save.get(damageKey(transfer) + ".surrenderedHullLost"));
    }

    static Defeat defeat(Map<String, Object> save, String host, NativeDiktatHandoverLedger.Offer transfer) {
        if (save == null || host == null || host.isBlank()) return null;
        if (save.get(damageKey(transfer) + ".nativeDefeat") instanceof String raw) {
            var proof = Defeat.read(coop.net.CoopJson.parseObject(raw));
            if (host.equals(proof.authority())) return proof;
        }
        for (var casualties : CoopEncounterRounds.casualtiesForTarget(save, transfer.patrol())) {
            if (!casualties.returnSettled() || !casualties.memberIds().contains(transfer.member())
                    && !surrenderedHullAlreadyLost(save, transfer)) continue;
            var round = CoopEncounterRounds.get(save, casualties.round());
            var defeat = CoopEncounterRounds.defeat(save, casualties.round(), transfer.patrol());
            if (round == null || defeat == null || !defeat.returnSettled()
                    || !round.targets().contains(transfer.patrol()) || !round.authority().equals(casualties.authority())
                    || !round.authority().equals(defeat.authority())) continue;
            // The host's native bridge creates target defeat facts only on its winning callback.
            if (host.equals(round.authority()) || CoopDelegatedBattleCoordinator.settledVictory(
                    save, round.id(), round.authority(), transfer.patrol()))
                return new Defeat(round.id(), round.authority(), casualties.memberIds());
        }
        return null;
    }

    static boolean retainNativeDefeat(Map<String, Object> save, NativeDiktatHandoverLedger.Offer transfer,
                                      Defeat defeat) {
        if (!defeat.lost().contains(transfer.member()) && !surrenderedHullAlreadyLost(save, transfer)
                || pendingDamage(save, transfer) != null || appliedDamage(save, transfer, defeat.round()) != null) return false;
        String value = coop.compat.CoopNexCommandLedger.json(defeat.wire());
        Object prior = save.putIfAbsent(damageKey(transfer) + ".nativeDefeat", value);
        return prior == null || value.equals(prior);
    }
}
