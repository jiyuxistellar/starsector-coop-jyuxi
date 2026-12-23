package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignEventListener.FleetDespawnReason;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.fleet.FleetData;
import coop.fleet.CoopDiktatHullPresence;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.HashSet;
import java.util.UUID;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import static coop.career.NativeDiktatHandoverLedger.Stage.*;

/** Authoritative native patrol counterpart of the guest hull escrow. */
final class NativeDiktatSurrender {
    static final String CARD_PREFIX = "diktat-custody/";
    static final String CREW_ASSIGNMENTS = "OPEN_NATIVE_CREW_ASSIGNMENTS";
    static final String WITHDRAW = "WITHDRAW_SURRENDER";
    private static final String COMMIT = "$coopDiktatSurrenderToken";
    private static final String ATTACHED = "$coopDiktatSurrenderAttachedDigest";
    private static final String OWNER_FENCE = "$coopDiktatOwnerRecipientToken";
    private static final String REASON = "gaPZ";
    private final SectorAPI sector;
    private Boolean stockVictoryRule;
    private final NativeDiktatHandoverLedger ledger;
    private final Predicate<String> battleHoldsTarget;
    private final BiFunction<String, String, CoopDiktatHullPresence> rosterPresence;

    NativeDiktatSurrender(SectorAPI sector, String campaign, Predicate<String> battleHoldsTarget,
                         BiFunction<String, String, CoopDiktatHullPresence> rosterPresence) {
        this(sector, new NativeDiktatHandoverLedger(sector.getPersistentData(), campaign), battleHoldsTarget, rosterPresence);
    }

    NativeDiktatSurrender(SectorAPI sector, String campaign, String authority, Predicate<String> battleHoldsTarget,
                         BiFunction<String, String, CoopDiktatHullPresence> rosterPresence) {
        this(sector, new NativeDiktatHandoverLedger(sector.getPersistentData(),
                coop.compat.CoopNexCommandLedger.json(List.of(campaign, authority)),
                NativeDiktatCommitJournal.nativeStore(Global.getSettings(), campaign, authority)), battleHoldsTarget, rosterPresence);
    }

    NativeDiktatSurrender(SectorAPI sector, NativeDiktatHandoverLedger ledger, Predicate<String> battleHoldsTarget,
                         BiFunction<String, String, CoopDiktatHullPresence> rosterPresence) {
        this.sector = sector;
        this.ledger = ledger;
        this.battleHoldsTarget = battleHoldsTarget;
        this.rosterPresence = rosterPresence;
    }

    List<NativeDiktatHandoverLedger.Entry> decisions(String player) { return ledger.decisions(player); }

    void maintainOwnerFences() {
        for (var grant : ledger.activeOwnerGrants()) publishable(grant);
        for (var waiting : ledger.awaitingCaptains()) {
            var offer = waiting.offer();
            if (CoopGuestMirrorHandle.current(offer.owner()) == null) continue;
            var patrol = original(offer);
            if (patrol == null || !selectedBranch(offer, patrol) || !eligibleContact(offer, patrol)
                    || rosterPresence.apply(offer.owner(), offer.member()) == CoopDiktatHullPresence.ABSENT)
                ledger.cancel(offer.owner(), offer.token());
        }
    }

    boolean acknowledges(String owner, NativeDiktatHandoverLedger.Entry decision) {
        return (decision.stage() == COMMITTED || decision.stage() == CANCELLED)
                && decision.equals(ledger.entry(owner, decision.offer().token()));
    }

    NativeDiktatHandoverLedger.Entry withdraw(String owner, NativeDiktatHandoverLedger.Entry decision) {
        var token = decision.offer().token();
        var current = ledger.entry(owner, token);
        return decision.stage() == APPROVED && decision.equals(current) && ledger.cancel(owner, token)
                ? ledger.entry(owner, token) : null;
    }

    List<CareerBoard.Card> cards(String owner) {
        return decisions(owner).stream().filter(decision -> decision.stage() != CANCELLED).map(decision -> {
            String state = switch (decision.stage()) {
                case AWAITING_CAPTAIN -> "等候舰主安排指挥人选";
                case COMMITTED -> "交舰已登记";
                case COMMITTING -> "正在核对狮卫接收";
                case OWNER_AUTHORIZED -> "等待狮卫在舰主战役接收原舰";
                case OWNER_ATTACHED -> "狮卫已接收原舰并返航";
                case OWNER_TERMINAL -> "正在核对狮卫返航结果";
                case ESCROWED -> "原舰已托管";
                case APPROVED -> "等待舰主交出原舰";
                default -> "正在核对原舰";
            };
            var choices = switch (decision.stage()) {
                case AWAITING_CAPTAIN -> List.of(new CareerBoard.Choice(CREW_ASSIGNMENTS, "打开舰队安排舰长"),
                        new CareerBoard.Choice(WITHDRAW, "撤回交舰申请"));
                case OFFERED, APPROVED, ESCROWED -> List.of(new CareerBoard.Choice(WITHDRAW, "撤回交舰申请"));
                default -> List.<CareerBoard.Choice>of();
            };
            String detail = decision.stage() == AWAITING_CAPTAIN
                    ? "泽古拉特仍在你的舰队中。要保留舰长，请更换旗舰或将该舰军官调回待命，完成后退出舰队或改装页。房主会核对舰况并继续交舰。"
                    : "泽古拉特级";
            return CareerBoard.Card.of(CARD_PREFIX + decision.offer().token(), 1, "辛达交舰",
                    detail, owner, decision.offer().patrol(), state, decision.stage().name(), choices);
        }).toList();
    }

    String withdrawOffer(String owner, CareerBoard.Card card) {
        String token = card.id().substring(CARD_PREFIX.length());
        return ledger.cancel(owner, token) ? "交舰申请已撤回，托管原舰将退回舰主" : "交舰状态已变化，请刷新";
    }

    boolean holds(String patrol) { return ledger.holds(patrol); }

    boolean ownsDialogue(String owner, String patrol) {
        return holds(patrol) || ledger.decisions(owner).stream().anyMatch(row ->
                row.stage() == AWAITING_CAPTAIN && row.offer().patrol().equals(patrol));
    }

    NativeDiktatHandoverLedger.Offer offer(String owner, CampaignFleetAPI patrol, String member,
                                         NativeDiktatHandoverLedger.Choice choice, NativeDiktatDialogue.Scene scene,
                                         String contract) {
        if (patrol == null || patrol.getCommander() == null) return null;
        var permit = new NativeDiktatHandoverLedger.Offer(UUID.randomUUID().toString(), owner, patrol.getId(),
                patrol.getCommander().getId(), member, choice, scene.revision(), contract);
        if (!eligibleContact(permit, patrol) || rosterPresence.apply(owner, member) != CoopDiktatHullPresence.PRESENT) return null;
        return ledger.offer(permit) ? permit : null;
    }

    NativeDiktatHandoverLedger.Entry approve(String owner, NativeDiktatHandoverLedger.Escrow candidate,
            BiFunction<NativeDiktatHandoverLedger.Offer, String, FleetMemberAPI> materialize,
            BiPredicate<FleetMemberAPI, String> matches) {
        var permit = candidate.offer();
        var current = ledger.entry(owner, permit.token());
        if (current == null || !permit.equals(current.offer())) return null;
        if (current.stage() != OFFERED && current.stage() != AWAITING_CAPTAIN) return current;
        if (!(sector.getEntityById(permit.patrol()) instanceof CampaignFleetAPI patrol)
                || !isOriginalPatrol(permit, patrol) || !selectedBranch(permit, patrol)) {
            ledger.cancel(owner, permit.token());
            return ledger.entry(owner, permit.token());
        }
        if (!eligibleContact(permit, patrol) || rosterPresence.apply(owner, permit.member()) != CoopDiktatHullPresence.PRESENT) return current;
        // Test the receiving engine and references before the guest gives up an actual ship.
        var ship = materialize.apply(permit, candidate.condition());
        if (ship == null || ship.getFleetData() != null || !permit.member().equals(ship.getId())
                || !matches.test(ship, candidate.condition())) {
            ledger.cancel(owner, permit.token());
        } else {
            ledger.approve(owner, candidate);
        }
        return ledger.entry(owner, permit.token());
    }

    NativeDiktatHandoverLedger.Entry approveOwner(String owner, NativeDiktatHandoverLedger.Escrow candidate,
                                                  Predicate<CampaignFleetAPI> canDelegate) {
        var permit = candidate.offer();
        var current = ledger.entry(owner, permit.token());
        if (current == null || !permit.equals(current.offer())) return null;
        if (current.stage() != OFFERED && current.stage() != AWAITING_CAPTAIN) return current;
        var patrol = original(permit);
        if (patrol == null || !selectedBranch(permit, patrol)) {
            ledger.cancel(owner, permit.token());
            return ledger.entry(owner, permit.token());
        }
        if (!eligibleContact(permit, patrol) || rosterPresence.apply(owner, permit.member()) != CoopDiktatHullPresence.PRESENT) return current;
        if (!canDelegate.test(patrol)) {
            ledger.awaitCaptain(owner, permit);
            return ledger.entry(owner, permit.token());
        }
        var route = NativeDiktatRecipientRoute.capture(sector, patrol);
        if (route == null) ledger.cancel(owner, permit.token());
        else ledger.approve(owner, candidate, route);
        return ledger.entry(owner, permit.token());
    }

    NativeDiktatHandoverLedger.Entry authorizeOwner(String owner, NativeDiktatHandoverLedger.Escrow proof) {
        var permit = proof.offer();
        var current = ledger.entry(owner, permit.token());
        if (current == null || !proof.equals(current.escrow()) || current.ownerRoute() == null) return null;
        var patrol = original(permit);
        if (patrol == null) return current;
        if (current.stage() == OWNER_AUTHORIZED || current.stage() == OWNER_ATTACHED)
            return fence(patrol, current) ? current : null;
        if (current.stage() != APPROVED && current.stage() != ESCROWED) return current;
        if (!selectedBranch(permit, patrol) || !current.ownerRoute().equals(NativeDiktatRecipientRoute.capture(sector, patrol))) {
            ledger.cancel(owner, permit.token());
            return ledger.entry(owner, permit.token());
        }
        if (!eligibleContact(permit, patrol) || !ledger.escrow(owner, proof)
                || rosterPresence.apply(owner, permit.member()) != CoopDiktatHullPresence.ABSENT) return ledger.entry(owner, permit.token());
        var grant = ledger.authorizeOwner(owner, proof, current.ownerRoute());
        return grant != null && fence(patrol, grant) ? grant : null;
    }

    boolean publishable(NativeDiktatHandoverLedger.Entry grant) {
        if (grant.stage() != OWNER_AUTHORIZED && grant.stage() != OWNER_ATTACHED) return true;
        var patrol = original(grant.offer());
        return patrol != null && fence(patrol, grant);
    }

    NativeDiktatHandoverLedger.Entry ownerAttached(String owner, NativeDiktatHandoverLedger.Escrow proof) {
        var prior = ledger.entry(owner, proof.offer().token());
        if (prior == null || prior.ownerRoute() == null || !proof.equals(prior.escrow()) || !publishable(prior)) return null;
        if (prior.stage() != OWNER_AUTHORIZED && prior.stage() != OWNER_ATTACHED) return prior;
        if (!NativeZigguratPostPatrol.abortSecondForSurrender(sector, owner, proof.offer().member())) return prior;
        return ledger.ownerAttached(owner, proof);
    }

    NativeDiktatHandoverLedger.Entry ownerAttached(String owner, NativeDiktatHandoverLedger.Escrow proof,
                                                   NativeDiktatPatrolState state) {
        var permit = proof.offer();
        var prior = ledger.entry(owner, permit.token());
        if (prior == null || !proof.equals(prior.escrow())
                || prior.stage() != OWNER_AUTHORIZED && prior.stage() != OWNER_ATTACHED) return null;
        if (prior.stage() == OWNER_ATTACHED) return prior;
        if (NativeDiktatHullProof.decode(proof.condition()).battleCaptain() == null)
            return state == null ? ownerAttached(owner, proof) : null;
        if (state == null || !prior.ownerRoute().departureLocation().equals(state.location())
                || CoopWorldIdentityRegistry.resolveLocation(sector, state.location()) == null) return null;
        var fleet = original(permit);
        if (fleet == null || fleet.getFleetData() == null) return null;
        var ids = new HashSet<String>();
        for (var member : membersBeforeFleetSync(fleet.getFleetData())) {
            if (member == null || member.getId() == null || !ids.add(member.getId())) return null;
        }
        if (ids.contains(permit.member()) || !state.matchesRecipient(proof, ids, false)) return null;
        return ownerAttached(owner, proof);
    }

    boolean awaitingOwnerAttachment(CampaignFleetAPI fleet) {
        if (fleet == null || fleet.getMemoryWithoutUpdate() == null) return false;
        var token = fleet.getMemoryWithoutUpdate().get(OWNER_FENCE);
        if (token == null) return false;
        for (var entry : ledger.activeOwnerGrants())
            if (entry.stage() == OWNER_AUTHORIZED && entry.offer().token().equals(token)
                    && original(entry.offer()) == fleet) return true;
        return false;
    }

    NativeDiktatHandoverLedger.Entry attachedPatrol(String target) {
        for (var entry : ledger.activeOwnerGrants())
            if (entry.stage() == OWNER_ATTACHED && target.equals(entry.offer().patrol())
                    && NativeDiktatHullProof.decode(entry.escrow().condition()).battleCaptain() != null) return entry;
        return null;
    }

    NativeDiktatEncounter.Orders encounterOrders(NativeDiktatHandoverLedger.Entry entry) {
        return new NativeDiktatEncounter.Orders(sector.getPersistentData(), entry.escrow());
    }

    boolean canResumePatrol(String target, String encounter, String previousRound, String authority, CampaignFleetAPI fleet) {
        var entry = attachedPatrol(target);
        if (entry == null || fleet == null || original(entry.offer()) != fleet || fleet.getBattle() != null
                || !entry.offer().token().equals(fleet.getMemoryWithoutUpdate().get(OWNER_FENCE))) return false;
        var orders = encounterOrders(entry);
        var previous = orders.current();
        if (previous == null || !orders.permitsPursuit(previous) || !previous.encounter().equals(encounter) || !previous.round().equals(previousRound)
                || !previous.authority().equals(authority) || previous.closed() && !orders.confirmed(previous)) return false;
        var save = sector.getPersistentData();
        var damage = NativeDiktatBattleProof.appliedDamage(save, entry.offer(), previousRound);
        if (damage == null || !damage.authority().equals(authority)
                || NativeDiktatBattleProof.pendingDamage(save, entry.offer()) != null) return false;
        var surviving = new HashSet<String>();
        for (var ship : membersBeforeFleetSync(fleet.getFleetData())) {
            if (ship == null || !surviving.add(ship.getId())) return false;
        }
        return surviving.equals(damage.remaining().keySet());
    }

    NativeDiktatEncounter.Order requestEncounter(NativeDiktatHandoverLedger.Entry entry,
            String encounter, String round, String authority) {
        if (entry == null || !entry.equals(ledger.entry(entry.offer().owner(), entry.offer().token()))
                || entry.stage() != OWNER_ATTACHED || original(entry.offer()) == null
                || !battleHoldsTarget.test(entry.offer().patrol())
                || NativeDiktatBattleProof.pendingDamage(sector.getPersistentData(), entry.offer()) != null) return null;
        var journal = encounterOrders(entry);
        var previous = journal.current();
        var withdrawal = journal.withdrawal();
        if (journal.withdrawn(encounter) || withdrawal != null && !journal.ownerWithdrew(withdrawal)
                || previous != null && previous.encounter().equals(encounter) && !previous.round().equals(round)
                    && !journal.permitsPursuit(previous)) return null;
        if (previous != null && !previous.closed() && previous.encounter().equals(encounter)
                && previous.authority().equals(authority) && !previous.round().equals(round)
                && NativeDiktatBattleProof.appliedDamage(sector.getPersistentData(), entry.offer(), previous.round()) != null)
            return journal.pursue(previous, round);
        return journal.request(encounter, round, authority);
    }

    boolean encounterReply(String sender, String token, String digest, NativeDiktatEncounter.Order order,
                           NativeDiktatPatrolState state) {
        return encounterReply(sender, token, digest, order, state, null);
    }

    boolean encounterReply(String sender, String token, String digest, NativeDiktatEncounter.Order order,
                           NativeDiktatPatrolState state, NativeDiktatRoundReadback previous) {
        var entry = ledger.entry(sender, token);
        if (entry == null || entry.stage() != OWNER_ATTACHED || !entry.escrow().digest().equals(digest)) return false;
        var orders = encounterOrders(entry);
        if (!order.equals(orders.current())) return false;
        if (order.closed()) return state == null && orders.acknowledgeClose(order);
        var permit = entry.offer();
        var fleet = original(permit);
        if (state == null || state.ships().isEmpty() || !battleHoldsTarget.test(permit.patrol()) || fleet == null
                || fleet.getBattle() != null && !continuesHostBattle(previous, order, fleet)
                || !permit.token().equals(fleet.getMemoryWithoutUpdate().get(OWNER_FENCE))
                || NativeDiktatBattleProof.pendingDamage(sector.getPersistentData(), permit) != null
                || fleet.getContainingLocation() == null
                || !state.location().equals(CoopWorldIdentityRegistry.locationKey(fleet.getContainingLocation()))) return false;
        var ids = new HashSet<String>();
        for (var member : membersBeforeFleetSync(fleet.getFleetData())) {
            if (member == null || !ids.add(member.getId())) return false;
        }
        ids.remove(permit.member());
        return state.matchesRecipient(entry.escrow(), ids,
                NativeDiktatBattleProof.surrenderedHullAlreadyLost(sector.getPersistentData(), permit))
                && orders.accept(order, state);
    }

    private static boolean continuesHostBattle(NativeDiktatRoundReadback previous, NativeDiktatEncounter.Order next,
                                               CampaignFleetAPI fleet) {
        return previous != null && previous.fleet == fleet && previous.observed() != null
                && previous.order.encounter().equals(next.encounter()) && previous.order.authority().equals(next.authority())
                && previous.order.revision() + 1 == next.revision()
                && previous.belongsTo(coop.compat.CoopEncounterBattleIdentity.original(fleet.getBattle()));
    }

    NativeDiktatRoundReadback prepareHostRound(NativeDiktatHandoverLedger.Entry entry, NativeDiktatEncounter.Order order,
                                               CampaignFleetAPI expected, NativeDiktatRoundReadback previous) {
        var fleet = original(entry.offer());
        var orders = encounterOrders(entry);
        var baseline = orders.baseline(order);
        if (fleet != expected || baseline == null || !battleHoldsTarget.test(entry.offer().patrol())
                || !entry.offer().token().equals(fleet.getMemoryWithoutUpdate().get(OWNER_FENCE))) return null;
        if (previous != null && previous.sameScene(order, fleet, baseline)) return previous;
        if (fleet.getBattle() == null) {
            if (preparedScene(entry, order) == null) return null;
        } else {
            if (!continuesHostBattle(previous, order, fleet) || orders.withdrawn(order.encounter())
                    || !NativeDiktatPatrolProjection.matchesHostRoster(fleet, entry.offer().member(), baseline)) return null;
            int trigger = NativeDiktatVictory.triggerState(fleet);
            if (trigger < 0 || trigger == 1 && (!Boolean.TRUE.equals(stockVictoryRule) && !NativeDiktatVictory.loadedRule()
                    || !orders.armVictory(order))) return null;
            if (trigger == 1) NativeDiktatVictory.markScene(fleet, entry.offer().patrol(), order.round());
        }
        var bound = new NativeDiktatRoundReadback(entry.offer().patrol(), order, fleet, baseline, FleetMemberAPI::getId);
        if (orders.armed(order)) {
            var market = entry.ownerRoute().resolveSource(sector);
            if (market == null) return null;
            bound.watchVictory(market.getPrimaryEntity());
        }
        return bound;
    }

    /** Stock has already applied these losses on this very fleet; only its owner needs a replay. */
    boolean retainHostReturn(NativeDiktatRoundReadback local, com.fs.starfarer.api.campaign.BattleAPI battle,
                             com.fs.starfarer.api.combat.EngagementResultAPI result) {
        var entry = attachedPatrol(local.target);
        if (entry == null || !battleHoldsTarget.test(local.target)
                || !local.order.equals(encounterOrders(entry).current())
                || !entry.offer().token().equals(local.fleet.getMemoryWithoutUpdate().get(OWNER_FENCE))) return false;
        var save = sector.getPersistentData();
        var damage = local.surviving(battle, result);
        if (damage != null) return NativeDiktatBattleProof.retainDamage(save, entry.offer(), damage);
        var defeat = local.destroyed(battle, result);
        return defeat != null && NativeDiktatBattleProof.retainNativeDefeat(save, entry.offer(), defeat);
    }

    String preparedScene(NativeDiktatHandoverLedger.Entry entry, NativeDiktatEncounter.Order order) {
        var state = encounterOrders(entry).baseline(order);
        if (state == null || state.ships().isEmpty()) return null;
        var fleet = original(entry.offer());
        if (fleet == null || fleet.getBattle() != null || !battleHoldsTarget.test(entry.offer().patrol())
                || !entry.offer().token().equals(fleet.getMemoryWithoutUpdate().get(OWNER_FENCE))) return null;
        var orders = encounterOrders(entry);
        int trigger = NativeDiktatVictory.triggerState(fleet);
        if (trigger < 0 || orders.withdrawn(order.encounter())) return null;
        if (trigger == 1) {
            if (stockVictoryRule == null) stockVictoryRule = NativeDiktatVictory.loadedRule();
            if (!stockVictoryRule || entry.ownerRoute().resolveSource(sector) == null || !orders.armVictory(order)) return null;
        } else if (orders.armed(order)) return null;
        if (!NativeDiktatPatrolProjection.install(fleet, entry.offer().member(), state, FleetMemberAPI::getId)) return null;
        if (trigger == 1) NativeDiktatVictory.markScene(fleet, entry.offer().patrol(), order.round());
        return encodeScene(entry, order, state, trigger == 1);
    }

    /** The already-prepared host dialog has a native Battle: serialize its sealed order without changing that Battle. */
    String hostScene(NativeDiktatRoundReadback prepared, String round) {
        if (prepared == null || !prepared.order.round().equals(round) || !battleHoldsTarget.test(prepared.target)) return null;
        var entry = attachedPatrol(prepared.target);
        if (entry == null || original(entry.offer()) != prepared.fleet) return null;
        var journal = encounterOrders(entry);
        var order = journal.current();
        if (!prepared.order.equals(order) || order.closed()) return null;
        var baseline = journal.baseline(order);
        return baseline != null && prepared.sameScene(order, prepared.fleet, baseline)
                ? encodeScene(entry, order, baseline, journal.armed(order)) : null;
    }

    private static String encodeScene(NativeDiktatHandoverLedger.Entry entry, NativeDiktatEncounter.Order order,
                                      NativeDiktatPatrolState state, boolean victoryRule) {
        var offer = entry.offer();
        var scene = new java.util.ArrayList<Object>(List.of(offer.patrol(), offer.owner(), offer.member(), offer.token(),
                order.wire(), state.wire()));
        if (victoryRule) scene.add(entry.ownerRoute().wire());
        return coop.compat.CoopNexCommandLedger.json(scene);
    }

    boolean recordVictoryMenu(String target, String encounter, String round, String authority, NativeDiktatVictory.Menu menu) {
        var entry = attachedPatrol(target);
        if (entry == null) return false;
        var journal = encounterOrders(entry);
        var order = journal.current();
        if (order == null || !order.round().equals(round) || !order.encounter().equals(encounter)
                || !order.authority().equals(authority) || !journal.armed(order)) return false;
        var fleet = original(entry.offer());
        if (fleet == null || !entry.offer().token().equals(fleet.getMemoryWithoutUpdate().get(OWNER_FENCE))) return false;
        if (menu == NativeDiktatVictory.Menu.PURSUE) {
            if (NativeDiktatVictory.triggerState(fleet) != 1 || !journal.recordMenu(order, menu)) return false;
            NativeDiktatVictory.markPursuit(fleet, target, round);
            return true;
        }
        var source = entry.ownerRoute().resolveSource(sector);
        if (source == null || !journal.recordMenu(order, menu)) return false;
        return NativeDiktatVictory.apply(fleet, source.getPrimaryEntity(), journal.withdrawal(), false);
    }

    boolean acceptRoundDamage(String target, String encounter, NativeDiktatBattleProof.Damage damage) {
        var entry = attachedPatrol(target);
        if (entry == null) return false;
        var orders = encounterOrders(entry);
        var order = orders.current();
        if (order == null || order.closed() || !order.encounter().equals(encounter) || !order.round().equals(damage.round())
                || !order.authority().equals(damage.authority()) || !battleHoldsTarget.test(target)) return false;
        var baseline = orders.baseline(order);
        var reported = new HashSet<>(damage.lost());
        reported.addAll(damage.remaining().keySet());
        if (baseline == null || !reported.equals(baseline.roster())) return false;
        var save = sector.getPersistentData();
        var previous = NativeDiktatBattleProof.appliedDamage(save, entry.offer(), damage.round());
        if (previous != null) return previous.equals(damage);
        var pending = NativeDiktatBattleProof.pendingDamage(save, entry.offer());
        if (pending != null) return pending.equals(damage);
        var patrol = original(entry.offer());
        if (patrol == null || patrol.getBattle() != null
                || !entry.offer().token().equals(patrol.getMemoryWithoutUpdate().get(OWNER_FENCE))) return false;
        var indexed = new java.util.HashMap<String,FleetMemberAPI>();
        for (var member : membersBeforeFleetSync(patrol.getFleetData()))
            if (indexed.put(member.getId(), member) != null) return false;
        // A final ordinary campaign result may already have applied the same observed casualties.
        if (!reported.containsAll(indexed.keySet()) || !indexed.keySet().containsAll(damage.remaining().keySet())) return false;
        for (var id : damage.remaining().keySet()) {
            var ship = indexed.get(id);
            if (!baseline.ships().get(id).hull().equals(ship.getHullSpec().getHullId())) return false;
        }
        for (var row : damage.remaining().entrySet()) {
            var ship = indexed.get(row.getKey());
            var state = row.getValue();
            if (Math.abs(ship.getStatus().getHullFraction() - state.hull()) > .00001f) ship.getStatus().setHullFraction(state.hull());
            var repair = ship.getRepairTracker();
            if (Math.abs(repair.getCR() - state.readiness()) > .00001f) {
                if (repair instanceof com.fs.starfarer.campaign.fleet.RepairTracker stock && stock.getCROverride() != null)
                    stock.setCROverride(state.readiness());
                else repair.setCR(state.readiness());
            }
            if (Math.abs(ship.getStatus().getHullFraction() - state.hull()) > .001f
                    || Math.abs(repair.getCR() - state.readiness()) > .001f) return false;
        }
        for (String lost : damage.lost()) {
            var ship = indexed.get(lost);
            if (ship != null) patrol.getFleetData().removeFleetMember(ship);
        }
        var remaining = membersBeforeFleetSync(patrol.getFleetData()).stream().map(FleetMemberAPI::getId).toList();
        return remaining.size() == damage.remaining().size() && damage.remaining().keySet().containsAll(remaining)
                && NativeDiktatBattleProof.retainDamage(save, entry.offer(), damage);
    }

    String delegatedVersion(String target,String encounter,String battle,String actor) {
        var entry=attachedPatrol(target);
        if (entry==null) return "";
        var fleet=original(entry.offer());
        if (fleet==null || fleet.getBattle()!=null
                || !entry.offer().token().equals(fleet.getMemoryWithoutUpdate().get(OWNER_FENCE))) return "";
        return encounterOrders(entry).delegatedVersion(encounter,battle,actor);
    }
    boolean settleWitnessedPatrol(coop.combat.CoopBattleResult result,String target,String encounter,String host,
                                   NativeDiktatBattleProof.Damage damage) {
        if(!verifyEncounter(result,target,encounter,host,damage,false))return false;
        if(result.destroyedFleetIds().contains(target))return damage==null;
        var entry=attachedPatrol(target);
        if(entry==null||damage==null||!battleHoldsTarget.test(target))return false;
        var patrol=original(entry.offer());
        var orders=encounterOrders(entry);
        var order=orders.current();
        String version=delegatedVersion(target,encounter,result.battleId(),result.engagingPlayerId());
        if(version.isBlank()||patrol==null||order==null)return false;
        var save=sector.getPersistentData();
        String key="coop.diktatPatrolDamage.v1.cursor."+entry.offer().token()+"."+CareerBoard.hash(order.round());
        boolean complete=PatrolDamageProgress.apply(save,key,version,orders.baseline(order),damage,
                ()->sector==Global.getSector() && order.equals(orders.current()) && original(entry.offer())==patrol
                    && battleHoldsTarget.test(target) && patrol.getBattle()==null
                    && entry.offer().token().equals(patrol.getMemoryWithoutUpdate().get(OWNER_FENCE)),
                ()->membersBeforeFleetSync(patrol.getFleetData()),ship->patrol.getFleetData().removeFleetMember(ship));
        return complete && version.equals(delegatedVersion(target,encounter,result.battleId(),result.engagingPlayerId()))
                && NativeDiktatBattleProof.retainDamage(save,entry.offer(),damage);
    }

    boolean canSettleEncounter(coop.combat.CoopBattleResult result, String target, String encounter, String host,
                               NativeDiktatBattleProof.Damage reported) {
        return verifyEncounter(result,target,encounter,host,reported,true);
    }
    boolean verifyEncounter(coop.combat.CoopBattleResult result,String target,String encounter,String host,
                            NativeDiktatBattleProof.Damage reported,boolean write) {
        var entry = attachedPatrol(target);
        if (entry == null) return false;
        var orders = encounterOrders(entry);
        var order = orders.current();
        if (order == null || order.closed() || !order.encounter().equals(encounter)
                || !order.round().equals(result.battleId()) || !order.authority().equals(result.engagingPlayerId())) return false;
        var baseline = orders.baseline(order);
        if (baseline == null || baseline.ships().isEmpty()) return false;
        if (result.destroyedFleetIds().contains(target)) {
            var defeat = NativeDiktatBattleProof.defeat(sector.getPersistentData(), host, entry.offer());
            return reported == null && defeat != null && defeat.round().equals(order.round())
                    && defeat.authority().equals(order.authority())
                    && defeat.lost().equals(baseline.roster())
                    && result.survivingFleets().stream().noneMatch(f -> target.equals(f.coopFleetId()));
        }
        var saved = sector.getPersistentData();
        var pending = NativeDiktatBattleProof.pendingDamage(saved, entry.offer());
        var observed = pending == null ? NativeDiktatBattleProof.appliedDamage(saved, entry.offer(), order.round()) : pending;
        if (reported != null && observed != null && !observed.equals(reported)) return false;
        var damage = reported == null ? observed : reported;
        return NativeDiktatBattleProof.matchesRoundRoster(result, target, baseline, damage)
                && (!write || acceptRoundDamage(target, encounter, damage));
    }

    void closeEncounter(String encounter) {
        for (var entry : ledger.activeOwnerGrants()) {
            if (entry.stage() == OWNER_ATTACHED) {
                var journal=encounterOrders(entry);
                var order=journal.current();
                if (order!=null && order.encounter().equals(encounter)
                        && sector.getPersistentData().get("coop.world.disputes.v1") instanceof java.util.Map<?,?> held
                        && order.round().equals(held.get(entry.offer().patrol()))) continue;
                journal.close(encounter);
            }
        }
    }

    boolean updateOwnerPatrol(String owner, String token, String digest, NativeDiktatPatrolMotion motion) {
        if (sector != Global.getSector()) return false;
        var entry = ledger.entry(owner, token);
        if (entry == null || entry.stage() != OWNER_ATTACHED || !entry.escrow().digest().equals(digest)) return false;
        var permit = entry.offer();
        if (battleHoldsTarget.test(permit.patrol())
                || NativeDiktatBattleProof.pendingDamage(sector.getPersistentData(), permit) != null) return false;
        var patrol = original(permit);
        return patrol != null && fence(patrol, entry) && motion.apply(sector, patrol);
    }

    NativeDiktatHandoverLedger.Entry ownerFinished(String owner, NativeDiktatHandoverLedger.Escrow proof,
                                                   NativeDiktatHandoverLedger.OwnerTerminal terminal,
                                                   Predicate<String> verifiedDestruction) {
        var permit = proof.offer();
        if (battleHoldsTarget.test(permit.patrol())
                || NativeDiktatBattleProof.pendingDamage(sector.getPersistentData(), permit) != null) return null;
        if ("DESTROYED_BY_BATTLE".equals(terminal.reason()) && !verifiedDestruction.test(permit.patrol())) return null;
        var current = ledger.entry(owner, permit.token());
        if (current != null && current.stage() == OWNER_AUTHORIZED) {
            if (!proof.equals(current.escrow()) || NativeDiktatHullProof.decode(proof.condition()).battleCaptain() != null)
                return null;
            ownerAttached(owner, proof);
        }
        var receipt = ledger.ownerTerminal(owner, proof, terminal);
        if (receipt == null || receipt.stage() == COMMITTED) return receipt;
        return finishOwner(receipt);
    }

    void recordBattleResult(String host, coop.combat.CoopBattleResult result) {
        var save = sector.getPersistentData();
        for (var decision : ledger.activeOwnerGrants()) {
            if (decision.stage() != OWNER_ATTACHED || !result.involvedFleetIds().contains(decision.offer().patrol())) continue;
            var order = encounterOrders(decision).current();
            if (order != null && order.round().equals(result.battleId())) continue;
            var damage = NativeDiktatBattleProof.surviving(save,host,decision.offer(),result);
            if (damage != null) NativeDiktatBattleProof.retainDamage(save,decision.offer(),damage);
        }
    }

    boolean acknowledgeBattleDamage(String actor, NativeDiktatHandoverLedger.Escrow proof, NativeDiktatBattleProof.Damage damage) {
        var entry = ledger.entry(actor,proof.offer().token());
        return entry != null && entry.stage() == OWNER_ATTACHED && proof.equals(entry.escrow())
                && NativeDiktatBattleProof.acknowledgeDamage(sector.getPersistentData(),entry.offer(),damage);
    }

    NativeDiktatHandoverLedger.Entry finishOwner(NativeDiktatHandoverLedger.Entry receipt) {
        if (receipt.stage() != OWNER_TERMINAL) return receipt;
        var permit = receipt.offer();
        if (battleHoldsTarget.test(permit.patrol())) return receipt;
        var terminal = receipt.ownerTerminal();
        var patrol = original(permit);
        if (patrol != null) {
            if (!fence(patrol, receipt)) return receipt;
            var reason = FleetDespawnReason.valueOf(terminal.reason());
            var market = receipt.ownerRoute().resolveSource(sector);
            if (reason == FleetDespawnReason.REACHED_DESTINATION && market == null) return receipt;
            var destination = reason == FleetDespawnReason.REACHED_DESTINATION ? market.getPrimaryEntity() : null;
            patrol.despawn(reason, destination);
            if (patrol.isAlive() && !patrol.isDespawning()) return receipt;
            if (destination != null) CampaignEngine.getInstance().reportFleetReachedEntity(patrol, destination);
        } else if (sector.getEntityById(permit.patrol()) != null) {
            return receipt;
        }
        if (!NativeZigguratPostPatrol.abortSecondForSurrender(sector, permit.owner(), permit.member())) return receipt;
        ledger.committed(permit.owner(), receipt.escrow());
        return ledger.entry(permit.owner(), permit.token());
    }

    private CampaignFleetAPI original(NativeDiktatHandoverLedger.Offer permit) {
        return sector.getEntityById(permit.patrol()) instanceof CampaignFleetAPI patrol && isOriginalPatrol(permit, patrol)
                ? patrol : null;
    }

    private boolean fence(CampaignFleetAPI patrol, NativeDiktatHandoverLedger.Entry grant) {
        var memory = patrol.getMemoryWithoutUpdate();
        String token = grant.offer().token();
        if (memory.contains(OWNER_FENCE) && !token.equals(memory.get(OWNER_FENCE))) return false;
        if (patrol.getBattle() != null || battleHoldsTarget.test(grant.offer().patrol())) return false;
        if (!memory.contains(OWNER_FENCE)) memory.set(OWNER_FENCE, token);
        patrol.setDoNotAdvanceAI(true);
        patrol.setNoAutoDespawn(true);
        patrol.setNoEngaging(2f);
        memory.set(MemFlags.FLEET_IGNORES_OTHER_FLEETS, true);
        return token.equals(memory.get(OWNER_FENCE)) && Boolean.TRUE.equals(patrol.isDoNotAdvanceAI())
                && Boolean.TRUE.equals(patrol.isNoAutoDespawn());
    }

    NativeDiktatHandoverLedger.Entry acceptEscrow(String owner, NativeDiktatHandoverLedger.Escrow proof,
            BiFunction<NativeDiktatHandoverLedger.Offer, String, FleetMemberAPI> materialize,
            BiPredicate<FleetMemberAPI, String> matches, Predicate<NativeDiktatHandoverLedger.Offer> abortSecond) {
        var permit = proof.offer();
        var current = ledger.entry(owner, permit.token());
        if (current == null || !permit.equals(current.offer()) || current.stage() == CANCELLED) return current;
        if (current.stage() == COMMITTED) return proof.equals(current.escrow()) ? current : null;
        var target = sector.getEntityById(permit.patrol());
        if (!(target instanceof CampaignFleetAPI patrol) || !isOriginalPatrol(permit, patrol)) {
            ledger.cancel(owner, permit.token());
            return ledger.entry(owner, permit.token());
        }
        if (battleHoldsTarget.test(permit.patrol()) || patrol.getBattle() != null) return current;
        if (current.stage() != COMMITTING && !selectedBranch(permit, patrol)) {
            ledger.cancel(owner, permit.token());
            return ledger.entry(owner, permit.token());
        }
        if (current.stage() != COMMITTING && !eligibleContact(permit, patrol)) return current;
        if (!ledger.escrow(owner, proof)) return null;
        if (rosterPresence.apply(owner, permit.member()) != CoopDiktatHullPresence.ABSENT) return ledger.entry(owner, permit.token());

        var memory = patrol.getMemoryWithoutUpdate();
        var recipient = patrol.getFleetData();
        if (recipient == null) return ledger.entry(owner, permit.token());
        var matching = membersBeforeFleetSync(recipient).stream()
                .filter(ship -> permit.member().equals(ship.getId())).limit(2).toList();
        boolean attached = memory.contains(ATTACHED);
        if (attached && (matching.isEmpty() || !proof.digest().equals(memory.get(ATTACHED))))
            return ledger.entry(owner, permit.token());
        if (matching.isEmpty() && current.stage() != COMMITTING && memory.contains(COMMIT)) {
            ledger.cancel(owner, permit.token());
            return ledger.entry(owner, permit.token());
        }
        if (!matching.isEmpty() && (matching.size() != 1 || current.stage() != COMMITTING
                || !permit.token().equals(memory.get(COMMIT)))) return ledger.entry(owner, permit.token());
        FleetMemberAPI ship = matching.isEmpty() ? materialize.apply(permit, proof.condition()) : matching.get(0);
        if (ship == null || !permit.member().equals(ship.getId()) || (!attached && !matches.test(ship, proof.condition())))
            return ledger.entry(owner, permit.token());
        if (!ledger.beginCommit(owner, proof)) return ledger.entry(owner, permit.token());
        if (matching.isEmpty()) {
            if (ship.getFleetData() != null) return ledger.entry(owner, permit.token());
            memory.set(COMMIT, permit.token());
            if (!permit.token().equals(memory.get(COMMIT))) return ledger.entry(owner, permit.token());
            recipient.addFleetMember(ship);
        }
        if (ship.getFleetData() != recipient || !membersBeforeFleetSync(recipient).contains(ship))
            return ledger.entry(owner, permit.token());
        if (!attached) {
            // Capture the transfer before native AI fleet sync may replace the crew and advance repairs.
            if (!matches.test(ship, proof.condition())) return ledger.entry(owner, permit.token());
            memory.set(ATTACHED, proof.digest());
        }
        if (!proof.digest().equals(memory.get(ATTACHED))) return ledger.entry(owner, permit.token());
        if (!depart(patrol) || !abortSecond.test(permit)) return ledger.entry(owner, permit.token());
        ledger.committed(owner, proof);
        return ledger.entry(owner, permit.token());
    }

    private static List<? extends FleetMemberAPI> membersBeforeFleetSync(FleetDataAPI fleetData) {
        return fleetData instanceof FleetData stock ? stock.getMembersNoSync() : fleetData.getMembersListCopy();
    }

    private boolean selectedBranch(NativeDiktatHandoverLedger.Offer permit, CampaignFleetAPI patrol) {
        var contact = new NativeDiktatDialogue.Contact(permit.owner(), permit.patrol(), permit.commander(), permit.member());
        var scene = NativeDiktatDialogue.read(patrol.getMemoryWithoutUpdate(), contact);
        String contract = PersonalCommissions.activeContract(sector, permit.owner(), com.fs.starfarer.api.impl.campaign.ids.Factions.DIKTAT);
        return scene != null && permit.revision().equals(scene.revision()) && permit.contract().equals(contract);
    }

    private boolean eligibleContact(NativeDiktatHandoverLedger.Offer permit, CampaignFleetAPI patrol) {
        var actor = CoopGuestMirrorHandle.current(permit.owner());
        if (!isOriginalPatrol(permit, patrol) || actor == null || !actor.isAlive()
                || actor.getBattle() != null || actor.isInHyperspaceTransition()
                || !NativeCareerMissions.near(actor, patrol) || battleHoldsTarget.test(permit.patrol())) return false;
        var assignment = patrol.getCurrentAssignment();
        return assignment != null && assignment.getAssignment() == FleetAssignment.INTERCEPT && assignment.getTarget() == actor;
    }

    private static boolean isOriginalPatrol(NativeDiktatHandoverLedger.Offer permit, CampaignFleetAPI patrol) {
        if (!patrol.isAlive() || patrol.isDespawning() || patrol.isInHyperspaceTransition()
                || NativeZigguratPostPatrol.branch(patrol) != NativeZigguratPostPatrol.Branch.DIKTAT
                || patrol.getCommander() == null || !permit.commander().equals(patrol.getCommander().getId())) return false;
        var memory = patrol.getMemoryWithoutUpdate();
        return permit.owner().equals(memory.get(NativeZigguratPostPatrol.OWNER))
                && permit.member().equals(memory.get(NativeZigguratPostPatrol.MEMBER));
    }

    static boolean depart(CampaignFleetAPI patrol) {
        var memory = patrol.getMemoryWithoutUpdate();
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, REASON, false, -1f);
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF, REASON, false, -1f);
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, REASON, true, -1f);
        Misc.makeUnimportant(patrol, REASON);
        if (departureQueued(patrol)) return true;
        if (patrol.getAI() != null) patrol.getAI().setActionTextOverride(null);
        if (patrol.getAI() instanceof ModularFleetAIAPI ai && ai.getTacticalModule() != null)
            ai.getTacticalModule().forceTargetReEval();
        Misc.giveStandardReturnToSourceAssignments(patrol, true);
        return departureQueued(patrol);
    }

    private static boolean departureQueued(CampaignFleetAPI patrol) {
        var assignment = patrol.getCurrentAssignment();
        if (!Misc.isFleetReturningToDespawn(patrol) || assignment == null || assignment.getTarget() == null
                || assignment.getAssignment() == null) return false;
        return switch (assignment.getAssignment()) {
            case GO_TO_LOCATION, GO_TO_LOCATION_AND_DESPAWN, ORBIT_PASSIVE -> true;
            default -> false;
        };
    }
}
