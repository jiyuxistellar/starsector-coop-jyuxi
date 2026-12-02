package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignEventListener.FleetDespawnReason;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CoreUITabId;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.campaign.CoopNativeHullCaptain;
import coop.campaign.CoopNativeShipVariant;
import coop.campaign.CoopPersonalReputation;
import coop.fleet.CoopMirrorTags;
import coop.fleet.CoopNativeHullCondition;

import java.util.Map;
import java.util.function.Function;

/** Guest-side campaign custody, invoked only for decisions accepted from the current host lease. */
final class NativeDiktatSurrenderGuest {
    enum Response { CANDIDATE, DETACHED, DECLINED, OWNER_ATTACHED, OWNER_POSITION, OWNER_FINISHED, OWNER_DAMAGE_APPLIED, CLOSED }

    record Reply(Response kind, Map<String, Object> wire) { }

    private final SectorAPI sector;
    private final String actor;
    private final NativeDiktatHullEscrow escrow;
    private final NativeDiktatOwnerTransfer ownerTransfer;
    private final CareerChannel.DiktatRecipient recipients;
    private final Map<String,NativeDiktatHandoverLedger.Offer> waitingForCaptain = new java.util.LinkedHashMap<>();

    NativeDiktatSurrenderGuest(SectorAPI sector, String campaign, String authority, String actor,
                              CareerChannel.DiktatRecipient recipients) {
        this.sector = sector;
        this.actor = actor;
        this.recipients = recipients;
        escrow = new NativeDiktatHullEscrow(sector.getPersistentData(), campaign, authority, actor);
        ownerTransfer = new NativeDiktatOwnerTransfer(sector, campaign, authority, actor);
    }

    Reply receive(NativeDiktatHandoverLedger.Entry decision) {
        var permit = decision.offer();
        var fleet = sector.getPlayerFleet();
        if (sector != Global.getSector() || fleet == null || !actor.equals(permit.owner())) return null;
        if (decision.stage() != NativeDiktatHandoverLedger.Stage.AWAITING_CAPTAIN) waitingForCaptain.remove(permit.token());
        return switch (decision.stage()) {
            case AWAITING_CAPTAIN -> {
                if (waitingForCaptain.size() >= 128 && !waitingForCaptain.containsKey(permit.token())) yield null;
                waitingForCaptain.put(permit.token(), permit);
                if (editingFleet(sector) || !localPatrol(fleet, permit)) yield null;
                yield reply(Response.CANDIDATE, escrow.preview(permit, fleet, ship -> {
                    var alias = CoopNativeHullCaptain.capture(ship, fleet.getFleetData(), sector.getPlayerPerson());
                    if (sourceCaptain(alias)) return null;
                    return NativeDiktatHullProof.capture(ship, alias.encode(), null).encode();
                }));
            }
            case OFFERED -> localPatrol(fleet, permit)
                    ? reply(Response.CANDIDATE, escrow.preview(permit, fleet, ship -> capture(fleet, ship, true))) : null;
            case APPROVED -> {
                var proof = escrow.pending(decision);
                if (proof == null && editingFleet(sector)) yield null;
                if (proof == null && decision.ownerRoute() != null && !ownerRouteReady(fleet, decision)) yield null;
                if (proof == null && localPatrol(fleet, permit)) {
                    var readApprovedCondition = captureApproved(fleet, decision);
                    proof = escrow.detach(decision, fleet, readApprovedCondition);
                    if (proof == null && escrow.approvalOutdated(decision, fleet, readApprovedCondition))
                        yield new Reply(Response.DECLINED, decision.wire());
                }
                yield reply(Response.DETACHED, proof);
            }
            case ESCROWED, COMMITTING -> reply(Response.DETACHED,
                    escrow.detach(decision, fleet, captureApproved(fleet, decision)));
            case OWNER_AUTHORIZED, OWNER_ATTACHED -> deliver(decision, fleet);
            case OWNER_TERMINAL -> null;
            case COMMITTED -> {
                if (!ownerTerminalSettled(decision) || !escrow.reconcile(decision, fleet,
                        captureApproved(fleet, decision), this::adjustStanding)) yield null;
                if (decision.ownerRoute() != null) ownerTransfer.closeAttachment(decision.escrow());
                yield new Reply(Response.CLOSED, decision.wire());
            }
            case CANCELLED -> escrow.restore(decision, fleet, (ship, proof) -> restoreCondition(fleet, ship, proof))
                    ? new Reply(Response.CLOSED, decision.wire()) : null;
        };
    }

    /** Stock Fleet and Refit keep their displayed members until the player leaves the tab. */
    static boolean editingFleet(SectorAPI current) {
        var ui = current.getCampaignUI();
        var tab = ui == null ? null : ui.getCurrentCoreTab();
        return tab == CoreUITabId.FLEET || tab == CoreUITabId.REFIT;
    }

    boolean openCrewAssignments(CareerBoard.Card card) {
        String prefix = NativeDiktatSurrender.CARD_PREFIX;
        if (!actor.equals(card.owner()) || !card.id().startsWith(prefix) || sector != Global.getSector()) return false;
        var offer = waitingForCaptain.get(card.id().substring(prefix.length()));
        var fleet = sector.getPlayerFleet();
        if (offer == null || !card.target().equals(offer.patrol()) || fleet == null || fleet.getBattle() != null
                || !fleet.isAlive() || fleet.isDespawning() || fleet.isInHyperspaceTransition()
                || !localPatrol(fleet, offer) || !CoopZigguratRecovery.owns(fleet, offer.member()) || sector.getCampaignUI() == null)
            return false;
        sector.getCampaignUI().showCoreUITab(CoreUITabId.FLEET);
        return true;
    }

    boolean hasFrozenScene(String token, NativeDiktatEncounter.Order order, CampaignFleetAPI fleet, NativeDiktatPatrolState state) {
        return ownerTransfer.hasFrozenScene(token, order, fleet, state);
    }

    Map<String,Object> receiveEncounter(NativeDiktatHandoverLedger.Entry decision, NativeDiktatEncounter.Order order,
                                        NativeDiktatRoundReadback readback) {
        var offer = decision.offer();
        if (sector != Global.getSector() || decision.stage() != NativeDiktatHandoverLedger.Stage.OWNER_ATTACHED
                || !actor.equals(offer.owner())) return null;
        var proof = decision.escrow();
        var patrol = ownerTransfer.recipient(proof, () -> true);
        if (patrol == null || !recipients.ownsSavedBattleRecipient(offer.patrol(), patrol)) return null;
        Function<FleetMemberAPI,String> memberId = m -> recipients.savedBattleMemberId(offer.patrol(), patrol, m);
        var reply = new java.util.LinkedHashMap<String,Object>();
        reply.put("token", offer.token());
        reply.put("conditionDigest", proof.digest());
        reply.put("order", order.wire());
        if (order.closed()) return ownerTransfer.releaseEncounter(proof, order, patrol, memberId) ? reply : null;
        var state = ownerTransfer.freezeEncounter(proof, order, patrol, memberId, readback);
        if (state == null) return null;
        reply.put("patrolState", state.wire());
        return reply;
    }

    boolean withdrawAfterVictory(NativeDiktatHandoverLedger.Entry decision, NativeDiktatEncounter.Order order) {
        var offer = decision.offer();
        if (sector != Global.getSector() || !actor.equals(offer.owner()) || order.closed()
                || decision.stage() != NativeDiktatHandoverLedger.Stage.OWNER_ATTACHED) return false;
        var patrol = ownerTransfer.recipient(decision.escrow(), () -> true);
        var source = decision.ownerRoute().resolveSource(sector);
        return source != null && patrol != null && recipients.ownsSavedBattleRecipient(offer.patrol(), patrol)
                && NativeDiktatVictory.apply(patrol, source.getPrimaryEntity(), order, true);
    }

    Reply receiveBattleDefeat(NativeDiktatHandoverLedger.Entry decision, NativeDiktatBattleProof.Defeat defeat) {
        var offer = decision.offer();
        if (sector != Global.getSector() || !actor.equals(offer.owner())
                || decision.stage() != NativeDiktatHandoverLedger.Stage.OWNER_ATTACHED) return null;
        var proof = decision.escrow();
        var recipient = ownerTransfer.recipient(proof, () -> true);
        var result = ownerTransfer.applyBattleDefeat(proof, defeat,
                () -> recipient == null || recipients.ownsSavedBattleRecipient(offer.patrol(), recipient),
                member -> recipients.savedBattleMemberId(offer.patrol(), recipient, member));
        return result == null ? null : terminal(decision, result, recipient);
    }

    Reply receiveBattleDamage(NativeDiktatHandoverLedger.Entry decision, NativeDiktatBattleProof.Damage damage,
                             NativeDiktatRoundReadback readback) {
        var offer = decision.offer();
        if (sector != Global.getSector() || !actor.equals(offer.owner())
                || decision.stage() != NativeDiktatHandoverLedger.Stage.OWNER_ATTACHED) return null;
        var proof = decision.escrow();
        var recipient = ownerTransfer.recipient(proof, () -> true);
        if (recipient == null || !ownerTransfer.applyBattleDamage(proof, damage,
                () -> recipients.ownsSavedBattleRecipient(offer.patrol(), recipient),
                member -> recipients.savedBattleMemberId(offer.patrol(), recipient, member), readback)) return null;
        if (!recipients.recordBattleSurvivors(offer.patrol(), recipient, damage.remaining().keySet())) return null;
        var body = proof.wire();
        body.put("battleDamage", damage.wire());
        return new Reply(Response.OWNER_DAMAGE_APPLIED, body);
    }

    private boolean ownerTerminalSettled(NativeDiktatHandoverLedger.Entry decision) {
        var receipt = decision.ownerTerminal();
        if (receipt == null) return true;
        var proof = decision.escrow();
        var patrol = ownerTransfer.recipient(proof, () -> true);
        var observed = ownerTransfer.status(proof, () -> true);
        if (patrol == null && observed == null) return true; // This save precedes native attachment.
        var reason = FleetDespawnReason.valueOf(receipt.reason());
        String destination = "";
        if (reason == FleetDespawnReason.REACHED_DESTINATION) {
            var source = decision.ownerRoute().resolveSource(sector);
            if (source == null) return false;
            destination = source.getPrimaryEntity().getId();
        }
        boolean actuallyTerminal = observed != null && observed.stage() == NativeDiktatOwnerTransfer.Stage.TERMINAL;
        if (!actuallyTerminal && patrol != null && recipients.retained(decision.offer().patrol()) != patrol
                && !recipients.rebind(decision.offer().patrol(), patrol, escrow.originalForOwnerDelivery(decision))) return false;
        var expected = new NativeDiktatOwnerTransfer.Receipt(NativeDiktatOwnerTransfer.Stage.TERMINAL, reason, destination);
        if (ownerTransfer.sealCommitted(proof, expected, () -> true) == null) return false;
        return patrol == null || recipients.finish(decision.offer().patrol(), patrol);
    }

    private boolean ownerRouteReady(CampaignFleetAPI fleet, NativeDiktatHandoverLedger.Entry decision) {
        var route = decision.ownerRoute();
        var patrol = recipients.tracked(decision.offer().patrol());
        return patrol != null && localPatrol(fleet, decision.offer()) && patrol.getContainingLocation() == fleet.getContainingLocation()
                && route.departureLocation().equals(coop.seed.CoopWorldIdentityRegistry.locationKey(patrol.getContainingLocation()))
                && route.resolveSource(sector) != null;
    }

    private Reply deliver(NativeDiktatHandoverLedger.Entry decision, CampaignFleetAPI fleet) {
        var permit = decision.offer();
        var route = decision.ownerRoute();
        var proof = decision.escrow();
        // This method is called only while consuming an authenticated host decision on the active lease.
        var savedPatrol = ownerTransfer.recipient(proof, () -> true);
        var local = ownerTransfer.status(proof, () -> true);
        if (local != null && local.stage() == NativeDiktatOwnerTransfer.Stage.TERMINAL)
            return terminal(decision, local, savedPatrol);
        var original = escrow.originalForOwnerDelivery(decision);
        var patrol = recipients.retained(permit.patrol());
        if (patrol == null && savedPatrol != null && recipients.rebind(permit.patrol(), savedPatrol, original)) patrol = savedPatrol;
        if (local != null && patrol != null && decision.stage() == NativeDiktatHandoverLedger.Stage.OWNER_ATTACHED
                && recipients.ownsSavedBattleRecipient(permit.patrol(), patrol)) return ownerPosition(proof, patrol);
        if (local != null && patrol != null && original != null && recipients.member(permit.patrol(), patrol, original, permit.member()))
            return ownerAttached(decision, patrol);
        if (local != null) return null;
        var source = route.resolveSource(sector);
        if (source == null) return null;
        if (patrol == null) {
            if (!ownerRouteReady(fleet, decision)) return null;
            patrol = recipients.tracked(permit.patrol());
            if (!recipients.retain(permit.patrol(), patrol)) return null;
        }
        if (original == null && escrow.detach(decision, fleet, captureApproved(fleet, decision)) != null)
            original = escrow.originalForOwnerDelivery(decision);
        if (original == null || patrol.getAI() == null) return null;
        var memory = patrol.getMemoryWithoutUpdate();
        if (patrol.getCommander() == null || !permit.commander().equals(patrol.getCommander().getId()))
            patrol.setCommander(route.commander().mirror());
        memory.set(com.fs.starfarer.api.impl.campaign.ids.MemFlags.MEMORY_KEY_SOURCE_MARKET, source.getId());
        patrol.setDoNotAdvanceAI(false);
        patrol.setNoAutoDespawn(false);
        CampaignFleetAPI recipient = patrol;
        var result = ownerTransfer.apply(proof, recipient, original,
                () -> recipients.retained(permit.patrol()) == recipient,
                (ship, condition) -> restoreCondition(fleet, ship, condition));
        if (result == null || !recipients.member(permit.patrol(), recipient, original, permit.member())) return null;
        if (result.stage() == NativeDiktatOwnerTransfer.Stage.TERMINAL) return terminal(decision, result, recipient);
        return ownerAttached(decision, recipient);
    }

    private Reply ownerAttached(NativeDiktatHandoverLedger.Entry decision, CampaignFleetAPI patrol) {
        var proof = decision.escrow();
        if (decision.stage() == NativeDiktatHandoverLedger.Stage.OWNER_ATTACHED) return ownerPosition(proof, patrol);
        if (!adjustStanding(proof)) return null;
        if (NativeDiktatHullProof.decode(proof.condition()).battleCaptain() == null)
            return reply(Response.OWNER_ATTACHED, proof);
        var state = ownerTransfer.attachmentState(proof, patrol,
                member -> recipients.savedBattleMemberId(proof.offer().patrol(), patrol, member));
        if (state == null) return null;
        var body = proof.wire();
        body.put("patrolState", state.wire());
        return new Reply(Response.OWNER_ATTACHED, body);
    }

    private Reply ownerPosition(NativeDiktatHandoverLedger.Escrow proof, CampaignFleetAPI patrol) {
        var motion = ownerTransfer.patrolMotion(proof, patrol);
        if (motion == null || !adjustStanding(proof)) return null;
        return new Reply(Response.OWNER_POSITION, Map.of("token", proof.offer().token(),
                "conditionDigest", proof.digest(), "position", motion.wire()));
    }

    private Reply terminal(NativeDiktatHandoverLedger.Entry decision, NativeDiktatOwnerTransfer.Receipt receipt,
                           CampaignFleetAPI originalRecipient) {
        if (!adjustStanding(decision.escrow())) return null;
        var recipient = recipients.retained(decision.offer().patrol());
        if (recipient == null) recipient = originalRecipient;
        if (recipient != null && !recipients.finish(decision.offer().patrol(), recipient)) return null;
        if (decision.stage() == NativeDiktatHandoverLedger.Stage.OWNER_AUTHORIZED
                && NativeDiktatHullProof.decode(decision.escrow().condition()).battleCaptain() != null)
            return ownerAttached(decision, recipient);
        var wire = new java.util.LinkedHashMap<>(decision.escrow().wire());
        var reason = receipt.reason();
        // Both native defeat paths require the same independently settled host battle receipt.
        wire.put("reason", reason == FleetDespawnReason.NO_MEMBERS ? FleetDespawnReason.DESTROYED_BY_BATTLE.name() : reason.name());
        wire.put("destination", reason == FleetDespawnReason.REACHED_DESTINATION
                ? decision.ownerRoute().destination() : "");
        return new Reply(Response.OWNER_FINISHED, wire);
    }

    private static Reply reply(Response kind, NativeDiktatHandoverLedger.Escrow proof) {
        return proof == null ? null : new Reply(kind, proof.wire());
    }

    private Function<FleetMemberAPI, String> captureApproved(CampaignFleetAPI fleet, NativeDiktatHandoverLedger.Entry decision) {
        return ship -> capture(fleet, ship, NativeDiktatHullProof.decode(decision.escrow().condition()).battleCaptain() != null);
    }

    private String capture(CampaignFleetAPI fleet, FleetMemberAPI ship, boolean includeBattleProfile) {
        var alias = CoopNativeHullCaptain.capture(ship, fleet.getFleetData(), sector.getPlayerPerson());
        var battleCaptain = includeBattleProfile && sourceCaptain(alias)
                ? CoopNativeHullCaptain.captureBattleProfile(ship, alias, sector) : null;
        return NativeDiktatHullProof.capture(ship, alias.encode(), battleCaptain).encode();
    }

    private static boolean sourceCaptain(CoopNativeHullCaptain.Snapshot alias) {
        return alias.kind() == CoopNativeHullCaptain.Kind.SOURCE_PLAYER || alias.kind() == CoopNativeHullCaptain.Kind.SOURCE_OFFICER;
    }

    private boolean restoreCondition(CampaignFleetAPI fleet, FleetMemberAPI ship, String encoded) {
        var earlier = NativeDiktatHullProof.decode(encoded);
        if (!earlier.name().equals(ship.getShipName()) || ship.getFleetData() != null) return false;
        if (!CoopNativeShipVariant.matches(ship.getVariant(), earlier.variant())) {
            var originalFit = CoopNativeShipVariant.materialize(earlier.variant(), earlier.condition().baseHullId());
            ship.setVariant(originalFit, false, true);
            if (!CoopNativeShipVariant.matches(ship.getVariant(), earlier.variant())) return false;
        }
        var captain = CoopNativeHullCaptain.Snapshot.decode(earlier.commander()).orElseThrow();
        if (sector.getPlayerFleet() != fleet || !CoopNativeHullCaptain.restoreOwner(ship, captain, sector)) return false;
        if (!CoopNativeHullCondition.matches(ship, earlier.condition())) CoopNativeHullCondition.install(ship, earlier.condition());
        return CoopNativeHullCondition.matches(ship, earlier.condition());
    }

    private boolean adjustStanding(NativeDiktatHandoverLedger.Escrow proof) {
        var permit = proof.offer();
        var branch = permit.choice();
        float delta = switch (branch) {
            case DIRECT -> .05f;
            case COMMISSIONED -> .10f;
            case AFTER_RESIGNATION -> -.20f;
        };
        var limit = branch == NativeDiktatHandoverLedger.Choice.AFTER_RESIGNATION ? RepLevel.INHOSPITABLE : RepLevel.COOPERATIVE;
        return "APPLIED".equals(CoopPersonalReputation.applyFaction(sector, actor, permit.token() + ".surrender",
                proof.digest(), Factions.DIKTAT, delta, limit));
    }

    private static boolean localPatrol(CampaignFleetAPI fleet, NativeDiktatHandoverLedger.Offer permit) {
        var location = fleet.getContainingLocation();
        if (location == null) return false;
        return location.getFleets().stream().filter(candidate -> candidate != null && candidate != fleet && candidate.isAlive()
                && !candidate.isDespawning() && candidate.getBattle() == null && candidate.isVisibleToPlayerFleet()
                && candidate.getMemoryWithoutUpdate() != null
                && permit.patrol().equals(candidate.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG))
                && candidate.getFaction() != null && Factions.DIKTAT.equals(candidate.getFaction().getId())
                && NativeCareerMissions.near(fleet, candidate)).limit(2).count() == 1;
    }
}
