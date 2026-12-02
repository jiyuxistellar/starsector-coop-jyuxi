package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignEventListener.FleetDespawnReason;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.listeners.FleetEventListener;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.FleetData;
import com.fs.starfarer.campaign.fleet.FleetMember;
import coop.campaign.CoopNativeHullCaptain;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;

/** Local stock surrender under an already granted exclusive simulation lease for this patrol. */
public final class NativeDiktatOwnerTransfer {
    private static final String KEY = "coop.career.diktatOwnerTransfer.v1.";

    enum Stage { GOING, TERMINAL }

    record Receipt(Stage stage, FleetDespawnReason reason, String terminalEntity) { }

    private enum Phase { ATTACHING, ATTACHED, GOING, TERMINAL }

    private final SectorAPI sector;
    private final Map<String, Object> save;
    private final String owner;
    private final String scope;

    NativeDiktatOwnerTransfer(SectorAPI sector, String campaign, String authority, String owner) {
        this.sector = sector;
        this.save = sector.getPersistentData();
        this.owner = CareerBoard.word(owner, 160);
        scope = KEY + CareerBoard.hash(json(List.of(
                CareerBoard.word(campaign, 200), CareerBoard.word(authority, 160), this.owner))) + ".";
    }

    Receipt apply(NativeDiktatHandoverLedger.Escrow proof, CampaignFleetAPI recipient, FleetMemberAPI detachedOriginal,
                  BooleanSupplier exclusiveLease, BiPredicate<FleetMemberAPI, String> restoreDetached) {
        if (!authorized(proof, exclusiveLease)) return null;
        var local = read(proof);
        if (local != null && local.phase == Phase.TERMINAL) return local.receipt;
        if (!(recipient instanceof CampaignFleet patrol) || !(detachedOriginal instanceof FleetMember ship)) return null;
        if (local != null && (local.recipient != patrol || local.ship != ship)) return null;
        if (local != null && local.phase == Phase.GOING) return advanceReceipt(proof, local);

        var offer = proof.offer();
        var player = sector.getPlayerFleet();
        if (!(player instanceof CampaignFleet actor) || player == recipient || !ownsDestination(offer, actor, patrol)
                || !offer.member().equals(ship.getId()) || count(actor.getFleetData(), offer.member()) != 0) return null;
        var descriptor = NativeDiktatHullProof.decode(proof.condition());
        var captain = CoopNativeHullCaptain.Snapshot.decode(descriptor.commander()).orElseThrow();
        if (captain.kind() != CoopNativeHullCaptain.Kind.SOURCE_PLAYER
                && captain.kind() != CoopNativeHullCaptain.Kind.SOURCE_OFFICER) return null;
        var roster = patrol.getFleetData();
        if (local == null) {
            var source = source(patrol);
            if (source == null || source.getId() == null || source.getId().isBlank()
                    || ship.getFleetData() != null || count(roster, offer.member()) != 0) return null;
            var observer = new TerminalObserver(patrol, source);
            local = new Local(Phase.ATTACHING, patrol, ship, observer, null);
            retain(proof, local);
        }

        if (!patrol.getEventListeners().contains(local.observer)) patrol.addEventListener(local.observer);
        if (!patrol.getEventListeners().contains(local.observer)) return null;
        if (local.phase == Phase.ATTACHING) {
            if (ship.getFleetData() == null && count(roster, offer.member()) == 0) {
                if (!matches(ship, descriptor, captain)
                        && (!restoreDetached.test(ship, proof.condition()) || !matches(ship, descriptor, captain))) return null;
                roster.addFleetMember(ship);
            }
            // A synced roster applies native AI crew and repair normalization. Seal the exact raw state first.
            if (ship.getFleetData() != roster || count(roster, offer.member()) != 1
                    || !roster.getMembersNoSync().contains(ship) || ship.isFlagship()
                    || !matches(ship, descriptor, captain)) return null;
            local = local.at(Phase.ATTACHED);
            retain(proof, local);
        }
        if (ship.getFleetData() != roster || count(roster, offer.member()) != 1
                || !roster.getMembersNoSync().contains(ship) || ship.isFlagship()
                || !CoopNativeHullCaptain.matchesOwnerAlias(ship, captain, sector) || source(patrol) != local.observer.source)
            return null;
        if (!NativeDiktatSurrender.depart(patrol)) return null;
        var assignment = patrol.getCurrentAssignment();
        if (assignment == null || assignment.getTarget() != local.observer.source) return null;
        retain(proof, local.at(Phase.GOING));
        return new Receipt(Stage.GOING, null, "");
    }

    Receipt status(NativeDiktatHandoverLedger.Escrow proof, BooleanSupplier exclusiveLease) {
        if (!authorized(proof, exclusiveLease)) return null;
        var local = read(proof);
        if (local == null) return null;
        if (local.phase == Phase.TERMINAL) return local.receipt;
        return local.phase == Phase.GOING ? advanceReceipt(proof, local) : null;
    }

    /** Resumes a local save older than a host-authenticated terminal receipt for the same transfer. */
    Receipt sealCommitted(NativeDiktatHandoverLedger.Escrow proof, Receipt expected, BooleanSupplier exclusiveLease) {
        if (!authorized(proof, exclusiveLease) || expected == null || expected.stage != Stage.TERMINAL
                || expected.reason == null) return null;
        var local = read(proof);
        if (local == null) return null;
        if (local.phase == Phase.TERMINAL) return matchesTerminal(local.receipt, expected) ? local.receipt : null;
        if (local.phase != Phase.GOING) return null;
        var observed = nativeTerminal(local);
        if (observed != null) return matchesTerminal(observed, expected) ? seal(proof, local, observed) : null;

        var patrol = local.recipient;
        var assignment = patrol.getCurrentAssignment();
        var player = sector.getPlayerFleet();
        if (local.observer.catchupAttempted || !patrol.isAlive() || patrol.isDespawning() || patrol.getBattle() != null
                || patrol.isInHyperspaceTransition() || Boolean.TRUE.equals(patrol.getAbortDespawn())
                || !(player instanceof CampaignFleet actor) || count(actor.getFleetData(), local.ship.getId()) != 0
                || !patrol.getEventListeners().contains(local.observer)
                || local.ship.getFleetData() != patrol.getFleetData()
                || !patrol.getFleetData().getMembersNoSync().contains(local.ship)
                || !Misc.isFleetReturningToDespawn(patrol) || assignment == null
                || assignment.getTarget() != local.observer.source) return null;
        Object parameter;
        switch (expected.reason) {
            case REACHED_DESTINATION -> {
                if (!local.observer.source.getId().equals(expected.terminalEntity)) return null;
                parameter = local.observer.source;
            }
            case PLAYER_FAR_AWAY -> {
                if (!"".equals(expected.terminalEntity)) return null;
                parameter = null;
            }
            // A newer host result cannot reconstruct missing local battle rewards or officer effects.
            default -> { return null; }
        }
        local.observer.catchupAttempted = true;
        patrol.despawn(expected.reason, parameter);
        observed = nativeTerminal(local);
        if (!matchesTerminal(observed, expected)) return null;
        if (expected.reason == FleetDespawnReason.REACHED_DESTINATION)
            CampaignEngine.getInstance().reportFleetReachedEntity(patrol, local.observer.source);
        return seal(proof, local, observed);
    }

    /** The authenticated owner may bind the runtime registry to this exact reloaded patrol. */
    CampaignFleetAPI recipient(NativeDiktatHandoverLedger.Escrow proof, BooleanSupplier exclusiveLease) {
        if (!authorized(proof, exclusiveLease)) return null;
        var local = read(proof);
        return local == null ? null : local.recipient;
    }

    /** Captures the current native hull, including repairs and skill changes since surrender. */
    NativeDiktatPatrolState patrolState(NativeDiktatHandoverLedger.Escrow proof, CampaignFleetAPI retained,
                                      Function<FleetMemberAPI, String> roomMemberId) {
        var local = activePatrol(proof, retained);
        return readPatrolState(proof, retained, roomMemberId, local);
    }

    private NativeDiktatPatrolState readPatrolState(NativeDiktatHandoverLedger.Escrow proof, CampaignFleetAPI retained,
                                      Function<FleetMemberAPI, String> roomMemberId, Local local) {
        if (local == null) return null;
        var motion = NativeDiktatPatrolMotion.capture(retained);
        if (motion == null) return null;
        var roster = indexBattleRoster(local.recipient.getFleetData(), roomMemberId);
        if (roster == null || roster.isEmpty() || roster.size() > 512) return null;
        String surrendered = proof.offer().member();
        var ship = roster.get(surrendered);
        if (local.observer.surrenderedHullLost) {
            if (ship != null || local.ship.getFleetData() == retained.getFleetData()) return null;
            return new NativeDiktatPatrolState(motion.location(), motion.x(), motion.y(), roster.keySet(), null);
        }
        if (ship != local.ship || ship.getFleetData() != retained.getFleetData()) return null;
        var original = NativeDiktatHullProof.decode(proof.condition());
        var captain = CoopNativeHullCaptain.Snapshot.decode(original.commander()).orElseThrow();
        if (!CoopNativeHullCaptain.matchesOwnerAlias(ship, captain, sector)) return null;
        var hull = NativeDiktatHullProof.capture(ship, original.commander(),
                CoopNativeHullCaptain.captureBattleProfile(ship, captain, sector));
        return new NativeDiktatPatrolState(motion.location(), motion.x(), motion.y(), roster.keySet(), hull);
    }

    NativeDiktatPatrolMotion patrolMotion(NativeDiktatHandoverLedger.Escrow proof, CampaignFleetAPI retained) {
        return activePatrol(proof, retained) == null ? null : NativeDiktatPatrolMotion.capture(retained);
    }

    private Local activePatrol(NativeDiktatHandoverLedger.Escrow proof, CampaignFleetAPI retained) {
        return activePatrol(proof, retained, false);
    }

    private Local activePatrol(NativeDiktatHandoverLedger.Escrow proof, CampaignFleetAPI retained, boolean initialContact) {
        if (sector != Global.getSector() || !owner.equals(proof.offer().owner()) || retained == null) return null;
        var local = read(proof);
        if (local == null || local.phase != Phase.GOING || local.recipient != retained
                || !retained.isAlive() || retained.isDespawning() || retained.getBattle() != null && !initialContact
                || retained.isInHyperspaceTransition() || source(retained) != local.observer.source
                || !destinationKey(proof.offer(), retained) || !retained.getEventListeners().contains(local.observer)
                || local.observer.remoteDamage != null || local.observer.remoteDefeat != null) return null;
        return local;
    }

    boolean hasFrozenScene(String token, NativeDiktatEncounter.Order order, CampaignFleetAPI fleet, NativeDiktatPatrolState state) {
        if (sector != Global.getSector() || !(save.get(scope + token) instanceof List<?> row)) return false;
        var local = readRow(row);
        return local.phase == Phase.GOING && local.recipient == fleet && local.observer.encounterHold != null
                && local.observer.encounterHold.matches(order, state);
    }

    NativeDiktatPatrolState freezeEncounter(NativeDiktatHandoverLedger.Escrow proof,
            NativeDiktatEncounter.Order order, CampaignFleetAPI retained, Function<FleetMemberAPI,String> roomId) {
        return freezeEncounter(proof, order, retained, roomId, null);
    }

    NativeDiktatPatrolState freezeEncounter(NativeDiktatHandoverLedger.Escrow proof,
            NativeDiktatEncounter.Order order, CampaignFleetAPI retained, Function<FleetMemberAPI,String> roomId,
            NativeDiktatRoundReadback readback) {
        if (order.closed() || retained == null) return null;
        boolean witnessed = readback != null && order.authority().equals(owner)
                && readback.order.authority().equals(owner) && readback.order.encounter().equals(order.encounter())
                && readback.stillMatchesNative(retained, readback.observed());
        var local = activePatrol(proof, retained, witnessed
                || coop.compat.CoopFleetInteractionDialogWrapper.unstartedContact(sector, retained));
        if (local == null) return null;
        var observer = local.observer;
        var members = indexBattleRoster(local.recipient.getFleetData(), roomId);
        if (members == null || members.isEmpty()) return null;
        var previous = lastOrder(observer);
        if (witnessed && !(previous != null && previous.equals(order) && observer.encounterHold != null)
                && (!readback.order.equals(previous)
                || !json(readback.observed().wire()).equals(save.get(scope + proof.offer().token() + ".battle:" + previous.round()))))
            return null;
        if (!order.follows(previous)) {
            if (previous == null || observer.encounterHold == null
                    || !(save.get(scope + proof.offer().token() + ".battle:" + previous.round()) instanceof String applied)) return null;
            var damage = NativeDiktatBattleProof.Damage.read(CoopJson.parseObject(applied));
            if (!damage.round().equals(previous.round()) || !damage.authority().equals(previous.authority())
                    || !damage.remaining().keySet().equals(members.keySet())
                    || !observer.encounterHold.continueAfterDamage(order, members.keySet())) return null;
            observer.lastEncounterOrder = json(order.wire());
        }
        if (observer.encounterHold == null) {
            observer.encounterHold = NativeDiktatEncounter.Hold.capture(order, retained, members);
            observer.lastEncounterOrder = json(order.wire());
        }
        if (!observer.encounterHold.order().equals(order)) return null;
        return observer.encounterHold.freeze(retained, members, () -> readPatrolState(proof, retained, roomId, local));
    }

    boolean releaseEncounter(NativeDiktatHandoverLedger.Escrow proof, NativeDiktatEncounter.Order order,
                             CampaignFleetAPI retained, Function<FleetMemberAPI,String> roomId) {
        if (!order.closed() || sector != Global.getSector() || !owner.equals(proof.offer().owner())) return false;
        var local = read(proof);
        if (local == null || local.phase != Phase.GOING || local.recipient != retained) return false;
        var observer = local.observer;
        if (!order.follows(lastOrder(observer))) return false;
        if (observer.encounterHold != null) {
            if (!order.equals(observer.encounterHold.order().close()) || retained.getBattle() != null
                    || observer.remoteDamage != null || observer.remoteDefeat != null) return false;
            var members = indexBattleRoster(local.recipient.getFleetData(), roomId);
            if (members == null) return false;
            observer.encounterHold.release(retained, members);
            observer.encounterHold = null;
        }
        observer.lastEncounterOrder = json(order.wire());
        return true;
    }

    private static NativeDiktatEncounter.Order lastOrder(TerminalObserver observer) {
        return observer.lastEncounterOrder == null ? null
                : NativeDiktatEncounter.Order.read(CoopJson.parse(observer.lastEncounterOrder));
    }

    /** Keeps the first verified attachment available until the room acknowledges the same transfer. */
    NativeDiktatPatrolState attachmentState(NativeDiktatHandoverLedger.Escrow proof, CampaignFleetAPI retained,
                                           Function<FleetMemberAPI, String> roomMemberId) {
        if (sector != Global.getSector() || !owner.equals(proof.offer().owner()) || read(proof) == null) return null;
        String key = attachmentKey(proof);
        if (save.get(key) instanceof String encoded) {
            if (!(CoopJson.parse(encoded) instanceof List<?> row) || row.size() != 2 || !proof.digest().equals(row.get(0)))
                return null;
            return NativeDiktatPatrolState.read(row.get(1));
        }
        var state = patrolState(proof, retained, roomMemberId);
        if (state == null || state.surrenderedHull() == null) return null;
        save.put(key, json(List.of(proof.digest(), state.wire())));
        return state;
    }

    void closeAttachment(NativeDiktatHandoverLedger.Escrow proof) {
        if (sector == Global.getSector() && owner.equals(proof.offer().owner())) save.remove(attachmentKey(proof));
    }

    private String attachmentKey(NativeDiktatHandoverLedger.Escrow proof) {
        return scope + proof.offer().token() + ".attachment";
    }

    /** Apply a room-sealed terminal loss to the same original recipient and its registered members. */
    Receipt applyBattleDefeat(NativeDiktatHandoverLedger.Escrow proof, NativeDiktatBattleProof.Defeat defeat,
                             BooleanSupplier exclusiveLease, Function<FleetMemberAPI, String> roomMemberId) {
        if (!authorized(proof, exclusiveLease)) return null;
        var local = read(proof);
        if (local == null) return null;
        if (local.phase == Phase.TERMINAL) return battleTerminal(local.receipt) ? local.receipt : null;
        if (local.phase != Phase.GOING || local.observer.remoteDamage != null) return null;
        var patrol = local.recipient;
        var observed = nativeTerminal(local);
        if (observed != null) return battleTerminal(observed) ? seal(proof, local, observed) : null;
        if (!patrol.isAlive() || patrol.isDespawning() || patrol.getBattle() != null || patrol.isInHyperspaceTransition()
                || Boolean.TRUE.equals(patrol.getAbortDespawn()) || !patrol.getEventListeners().contains(local.observer)
                || source(patrol) != local.observer.source || !destinationKey(proof.offer(), patrol)) return null;
        var roster = patrol.getFleetData();
        var current = indexBattleRoster(roster,roomMemberId);
        if (current == null) return null;
        String encoded = json(defeat.wire());
        var pending = local.observer.remoteDefeat;
        if (pending == null) {
            String surrendered = proof.offer().member();
            boolean containsHull = current.get(surrendered) == local.ship && local.ship.getFleetData() == roster;
            if (!current.keySet().equals(defeat.lost()) || (local.observer.surrenderedHullLost
                    ? current.containsKey(surrendered) || local.ship.getFleetData() == roster : !containsHull)) return null;
            local.observer.remoteDefeat = encoded;
        } else if (!pending.equals(encoded) || !defeat.lost().containsAll(current.keySet())
                || current.containsKey(proof.offer().member()) && current.get(proof.offer().member()) != local.ship) return null;
        for (var member : current.values()) {
            if (patrol.isDespawning()) break;
            if (member.getFleetData() == roster) roster.removeFleetMember(member);
        }
        if (!roster.getMembersNoSync().isEmpty() || local.ship.getFleetData() == roster) return null;
        observed = nativeTerminal(local);
        if (observed == null && patrol.isAlive() && !patrol.isDespawning() && !local.observer.remoteDespawnAttempted) {
            local.observer.remoteDespawnAttempted = true;
            patrol.despawn(FleetDespawnReason.DESTROYED_BY_BATTLE, null);
            observed = nativeTerminal(local);
        }
        return observed != null && battleTerminal(observed) ? seal(proof, local, observed) : null;
    }

    private static boolean battleTerminal(Receipt receipt) {
        return receipt.reason == FleetDespawnReason.DESTROYED_BY_BATTLE || receipt.reason == FleetDespawnReason.NO_MEMBERS;
    }

    boolean applyBattleDamage(NativeDiktatHandoverLedger.Escrow proof, NativeDiktatBattleProof.Damage damage,
                              BooleanSupplier exclusiveLease, Function<FleetMemberAPI, String> roomMemberId) {
        return applyBattleDamage(proof, damage, exclusiveLease, roomMemberId, null);
    }

    boolean applyBattleDamage(NativeDiktatHandoverLedger.Escrow proof, NativeDiktatBattleProof.Damage damage,
                              BooleanSupplier exclusiveLease, Function<FleetMemberAPI, String> roomMemberId,
                              NativeDiktatRoundReadback readback) {
        if (!authorized(proof, exclusiveLease)) return false;
        var local = read(proof);
        if (local == null || local.phase != Phase.GOING || local.observer.remoteDefeat != null) return false;
        String encoded = json(damage.wire());
        String damageKey = scope + proof.offer().token() + ".battle:" + damage.round();
        if (encoded.equals(save.get(damageKey))) return true;
        if (save.containsKey(damageKey) || !local.recipient.isAlive() || local.recipient.isDespawning()
                || local.recipient.isInHyperspaceTransition()
                || !destinationKey(proof.offer(), local.recipient) || source(local.recipient) != local.observer.source
                || !local.recipient.getEventListeners().contains(local.observer)) return false;
        var roster = local.recipient.getFleetData();
        var current = indexBattleRoster(roster,roomMemberId);
        if (current == null) return false;
        var expected = new java.util.HashSet<>(damage.remaining().keySet());
        expected.addAll(damage.lost());
        String surrendered = proof.offer().member();
        var hold = local.observer.encounterHold;
        if (hold != null && (!hold.order().round().equals(damage.round()) || !hold.order().authority().equals(damage.authority()))) return false;
        boolean nativeAuthority = hold != null && owner.equals(damage.authority()) && hold.hasRoster(expected);
        if (!local.observer.surrenderedHullLost && !expected.contains(surrendered)
                || !current.keySet().containsAll(damage.remaining().keySet()) || !expected.containsAll(current.keySet())
                || current.containsKey(surrendered) && current.get(surrendered) != local.ship
                || local.observer.remoteDamage == null && !nativeAuthority && !current.keySet().equals(expected)) return false;
        if (local.recipient.getBattle() != null) {
            if (!nativeAuthority || readback == null || !readback.order.equals(hold.order())
                    || !readback.stillMatchesNative(local.recipient, damage) || local.observer.remoteDamage != null) return false;
            recordDamage(damage, local, damageKey, encoded, surrendered);
            return true;
        }
        if (local.observer.remoteDamage == null) local.observer.remoteDamage = encoded;
        else if (!local.observer.remoteDamage.equals(encoded)) return false;
        for (var entry : damage.remaining().entrySet()) {
            var member = current.get(entry.getKey());
            var state = entry.getValue();
            if (member.getStatus().getHullFraction() != state.hull()) member.getStatus().setHullFraction(state.hull());
            var repairs = member.getRepairTracker();
            if (repairs.getCR() != state.readiness()) {
                if (repairs.getCROverride() != null) repairs.setCROverride(state.readiness());
                else repairs.setCR(state.readiness());
            }
            // Battle status travels at the campaign roster's 0.001 precision.
            if (Math.abs(member.getStatus().getHullFraction() - state.hull()) > .001f
                    || Math.abs(repairs.getCR() - state.readiness()) > .001f) return false;
        }
        for (String id : damage.lost()) {
            var member = current.get(id);
            if (member != null && member.getFleetData() == roster) roster.removeFleetMember(member);
        }
        var confirmed = indexBattleRoster(roster,roomMemberId);
        if (confirmed == null || !damage.remaining().keySet().equals(confirmed.keySet())) return false;
        recordDamage(damage, local, damageKey, encoded, surrendered);
        return true;
    }

    private void recordDamage(NativeDiktatBattleProof.Damage damage, Local local, String damageKey,
                              String encoded, String surrendered) {
        save.put(damageKey, encoded);
        if (damage.lost().contains(surrendered)) local.observer.surrenderedHullLost = true;
        local.observer.remoteDamage = null;
    }

    private static Map<String,FleetMember> indexBattleRoster(FleetData roster, Function<FleetMemberAPI,String> roomId) {
        var indexed = new LinkedHashMap<String,FleetMember>();
        for (var member : roster.getMembersNoSync()) {
            String id = roomId.apply(member);
            if (id == null || id.isBlank() || indexed.putIfAbsent(id, member) != null) return null;
        }
        return indexed;
    }

    /** Called just before native XStream visits an attached owner-local receiver. */
    public static void prepareNativeSave(SectorAPI sector) {
        visitSavedAliases(sector, (local, captain) ->
                local.observer.aliasPrunedBySave = CoopNativeHullCaptain.ownerAliasWillBePruned(local.ship, captain, sector));
    }

    /** Called after native save, save failure, and load before normal campaign advance. */
    public static void restoreNativeSaveAliases(SectorAPI sector) {
        visitSavedAliases(sector, (local, captain) -> {
            if (local.observer.aliasPrunedBySave
                    && CoopNativeHullCaptain.restorePrunedOwnerAlias(local.ship, captain, sector))
                local.observer.aliasPrunedBySave = false;
        });
    }

    private static void visitSavedAliases(SectorAPI sector, BiConsumer<Local, CoopNativeHullCaptain.Snapshot> visit) {
        if (sector == null || sector != Global.getSector()) return;
        var data = sector.getPersistentData();
        if (data == null) return;
        for (var entry : data.entrySet()) {
            if (entry.getKey() == null || !entry.getKey().startsWith(KEY)
                    || !(entry.getValue() instanceof List<?> row) || row.size() != 5) continue;
            try {
                var proof = NativeDiktatHandoverLedger.Escrow.read(CoopJson.parseObject((String) row.get(0)));
                var local = readRow(row);
                var roster = local.recipient.getFleetData();
                if (local.recipient.isDespawning() || !local.recipient.isAlive() || local.ship.getFleetData() != roster
                        || !proof.offer().member().equals(local.ship.getId())
                        || !roster.getMembersNoSync().contains(local.ship) || count(roster, local.ship.getId()) != 1
                        || local.observer.recipient != local.recipient) continue;
                var descriptor = NativeDiktatHullProof.decode(proof.condition());
                CoopNativeHullCaptain.Snapshot.decode(descriptor.commander()).ifPresent(captain -> visit.accept(local, captain));
            } catch (RuntimeException | LinkageError failure) {
                CoopLog.warn(NativeDiktatOwnerTransfer.class, "Coop could not verify a saved Diktat owner alias", failure);
            }
        }
    }

    private Receipt advanceReceipt(NativeDiktatHandoverLedger.Escrow proof, Local local) {
        var patrol = local.recipient;
        if (patrol.isAlive() && !patrol.isDespawning()) {
            // The engine can veto a despawn after it has delivered the listener callback.
            local.observer.reason = null;
            return new Receipt(Stage.GOING, null, "");
        }
        var observed = nativeTerminal(local);
        return observed == null ? null : seal(proof, local, observed);
    }

    private static Receipt nativeTerminal(Local local) {
        var patrol = local.recipient;
        if (patrol.isAlive() && !patrol.isDespawning()) return null;
        var roster = patrol.getFleetData();
        var reason = local.observer.reason;
        if (reason == null || !roster.getMembersNoSync().isEmpty() || local.ship.getFleetData() == roster) return null;
        String destination = reason == FleetDespawnReason.REACHED_DESTINATION ? local.observer.source.getId() : "";
        return new Receipt(Stage.TERMINAL, reason, destination);
    }

    private static boolean matchesTerminal(Receipt observed, Receipt expected) {
        return observed != null && (observed.equals(expected) || observed.reason == FleetDespawnReason.NO_MEMBERS
                && expected.reason == FleetDespawnReason.DESTROYED_BY_BATTLE && "".equals(expected.terminalEntity));
    }

    private Receipt seal(NativeDiktatHandoverLedger.Escrow proof, Local local, Receipt receipt) {
        save.put(scope + proof.offer().token(), new ArrayList<>(List.of(
                json(proof.wire()), Phase.TERMINAL.name(), receipt.reason.name(), receipt.terminalEntity)));
        local.recipient.removeEventListener(local.observer);
        return receipt;
    }

    private boolean authorized(NativeDiktatHandoverLedger.Escrow proof, BooleanSupplier lease) {
        return sector == Global.getSector() && owner.equals(proof.offer().owner()) && lease.getAsBoolean();
    }

    private static boolean ownsDestination(NativeDiktatHandoverLedger.Offer offer, CampaignFleet actor, CampaignFleet patrol) {
        if (!actor.isAlive() || actor.isDespawning() || actor.isInHyperspaceTransition() || actor.getBattle() != null
                || !patrol.isAlive() || patrol.isDespawning() || patrol.isInHyperspaceTransition() || patrol.getBattle() != null
                || patrol.getAI() == null || Boolean.TRUE.equals(patrol.isNoAutoDespawn())
                || Boolean.TRUE.equals(patrol.isDoNotAdvanceAI()) || patrol.getFaction() == null
                || !Factions.DIKTAT.equals(patrol.getFaction().getId()) || patrol.getCommander() == null
                || !offer.commander().equals(patrol.getCommander().getId())
                || !NativeCareerMissions.near(actor, patrol)) return false;
        var location = patrol.getContainingLocation();
        return location != null && destinationKey(offer, patrol) && location.getFleets().contains(patrol)
                && location.getFleets().stream().filter(fleet -> fleet != null && fleet.isAlive() && !fleet.isDespawning()
                        && destinationKey(offer, fleet)).limit(2).count() == 1;
    }

    private static boolean destinationKey(NativeDiktatHandoverLedger.Offer offer, CampaignFleetAPI patrol) {
        var memory = patrol.getMemoryWithoutUpdate();
        return offer.patrol().equals(patrol.getId())
                || memory != null && offer.patrol().equals(memory.get(CoopMirrorTags.NPC_MIRROR_TAG));
    }

    private static SectorEntityToken source(CampaignFleetAPI patrol) {
        var market = Misc.getSourceMarket(patrol);
        return market == null ? Misc.getSourceEntity(patrol) : market.getPrimaryEntity();
    }

    private static long count(FleetData roster, String member) {
        return roster.getMembersNoSync().stream().filter(ship -> member.equals(ship.getId())).limit(2).count();
    }

    private boolean matches(FleetMemberAPI ship, NativeDiktatHullProof descriptor, CoopNativeHullCaptain.Snapshot captain) {
        return descriptor.matches(ship, (member, encoded) -> CoopNativeHullCaptain.matchesOwnerAlias(member, captain, sector));
    }

    private Local read(NativeDiktatHandoverLedger.Escrow proof) {
        if (!(save.get(scope + proof.offer().token()) instanceof List<?> row)) return null;
        var expected = NativeDiktatHandoverLedger.Escrow.read(CoopJson.parseObject((String) row.get(0)));
        if (!proof.equals(expected)) throw new IllegalStateException("Diktat owner transfer proof changed");
        return readRow(row);
    }

    private static Local readRow(List<?> row) {
        var phase = Phase.valueOf((String) row.get(1));
        if (phase == Phase.TERMINAL) return new Local(phase, null, null, null,
                new Receipt(Stage.TERMINAL, FleetDespawnReason.valueOf((String) row.get(2)), (String) row.get(3)));
        return new Local(phase, (CampaignFleet) row.get(2), (FleetMember) row.get(3), (TerminalObserver) row.get(4), null);
    }

    private void retain(NativeDiktatHandoverLedger.Escrow proof, Local local) {
        save.put(scope + proof.offer().token(), new ArrayList<>(List.of(json(proof.wire()), local.phase.name(),
                local.recipient, local.ship, local.observer)));
    }

    private record Local(Phase phase, CampaignFleet recipient, FleetMember ship, TerminalObserver observer, Receipt receipt) {
        Local at(Phase next) { return new Local(next, recipient, ship, observer, receipt); }
    }

    /** Saved as the same object in the native fleet listener list and the owner transfer row. */
    private static final class TerminalObserver implements FleetEventListener {
        private final CampaignFleetAPI recipient;
        private final SectorEntityToken source;
        private FleetDespawnReason reason;
        private boolean catchupAttempted;
        private boolean aliasPrunedBySave;
        private String remoteDefeat;
        private String remoteDamage;
        private String lastEncounterOrder;
        private NativeDiktatEncounter.Hold encounterHold;
        private boolean surrenderedHullLost;
        private boolean remoteDespawnAttempted;

        TerminalObserver(CampaignFleetAPI recipient, SectorEntityToken source) {
            this.recipient = recipient;
            this.source = source;
        }

        @Override
        public void reportFleetDespawnedToListener(CampaignFleetAPI fleet, FleetDespawnReason reason, Object parameter) {
            if (fleet != recipient) return;
            this.reason = switch (reason) {
                case REACHED_DESTINATION -> parameter == source ? reason : null;
                case DESTROYED_BY_BATTLE, NO_MEMBERS, PLAYER_FAR_AWAY -> reason;
                default -> null;
            };
        }

        @Override
        public void reportBattleOccurred(CampaignFleetAPI fleet, CampaignFleetAPI primaryWinner, BattleAPI battle) { }
    }
}
