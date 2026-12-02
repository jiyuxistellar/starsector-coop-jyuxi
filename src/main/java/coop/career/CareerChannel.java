package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopDiktatHullPresence;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.*;
import coop.session.*;
import coop.util.CoopLog;
import java.util.*;
import java.util.function.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Host snapshots and actions over authenticated peer leases. Incomplete pages never replace a complete view. */
public final class CareerChannel {
    private static final String RESTORED_TARGET_PREFIX = "battle-release.";
    private static final String RESTORED_PURSUIT_PREFIX = "battle-pursuit.";
    private static final String RESUME_PURSUIT = "RESUME_PURSUIT";
    private static final String MCB_REQUEST = "MILITARY_BOUNTY_PREVIEW";
    private static final String MCB_REPLY = "MILITARY_BOUNTY_PREVIEW_REPLY";
    private final CoopMessageTransport service;
    private CareerCardCommands cardCommands;
    private final CoopSessionState session;
    private final LongSupplier clock;
    private final BooleanSupplier active;
    private final Supplier<SectorAPI> sectors;
    private BiPredicate<String, String> nativeZigguratOwned = (player, member) -> false;
    private Predicate<String> zigguratTargetHeld = target -> true;
    private BiFunction<String, String, CoopDiktatHullPresence> diktatHullPresence = (owner, member) -> CoopDiktatHullPresence.UNKNOWN;
    private Predicate<String> diktatBattleHeld = target -> true;
    private BiFunction<String, coop.campaign.CoopNativeHullCaptain.Alias, PersonAPI> diktatCaptain = (owner, alias) -> null;
    private DiktatRecipient diktatRecipients = new DiktatRecipient() { };
    private Predicate<com.fs.starfarer.api.campaign.CampaignFleetAPI> diktatCanDelegate = patrol -> false;
    private Predicate<String> gateTransportProven = sender -> false;
    private BiPredicate<String, com.fs.starfarer.api.campaign.econ.MarketAPI> commissionDock = (owner, market) -> false;
    private SectorAPI sector;
    private CoopGuestGateTransit guestGates;
    private CareerGateMessages gateMessages;
    private String saveScope = "";
    private NativeCareerMissions missions;
    private CareerBoard board;
    private CareerTransfers transfers;
    private NativePatherPlanetkiller patherPlanetkiller;
    private NativeEventideGuest eventideGuest;
    private NativeKantaParley.Host kantaParleyHost;
    private NativeKantaParley.Guest kantaParleyGuest;
    private NativeDiktatSurrender diktatHost;
    private NativeDiktatSurrenderGuest diktatGuest;
    private NativeDiktatRoundReadback localPatrolRound;
    private Boolean localVictoryRule;
    private final Map<String,String> patrolReadbackLeases = new HashMap<>();
    private final Map<String, String> diktatTerminalLeases = new HashMap<>();
    private NativePatherPlanetkiller.Handoff requestedPather, allowedPather;
    private NativeExecutorTruce executorTruce;
    private NativeExecutorTruce.Agreement requestedExecutorTruce, allowedExecutorTruce;
    private CareerEntitlements entitlements;
    private CareerOrders orders;
    private CrisisActions crisis;
    private NexGroundDeployment groundDeployment;
    private NexPirateRecon pirateRecon;
    private InspectionOrders inspections;
    private InspectionBribes inspectionBribes;
    private CrisisTradePartnership tradePartnership;
    private NexAllianceBallots allianceBallots;
    private NexAutomaticAllianceBallots automaticAllianceBallots;
    private NexAllianceVoteReceipts allianceVoteReceipts;
    private NativeCareerYard yard;
    private PersonalCommissions commissions;
    private NativeIndustryInvestments investments;
    private NexStrategicFleets strategicFleets;
    private NexGuestStrategicFleets guestStrategicFleets;
    private NexGuestInvasions guestInvasions;
    private NexInvasionReceipts invasionReceipts;
    private Map<String,String> pending;
    private final CommissionContactFlow commissionContact = new CommissionContactFlow();

    private final CareerBoardPages.Publisher published = new CareerBoardPages.Publisher();
    private final CareerBoardPages.Receiver received = new CareerBoardPages.Receiver();
    private final Map<String,VipDockReport> vipDocks=new HashMap<>();
    private final Set<String> announcedZigguratHails = new HashSet<>();
    private List<CareerBoard.Card> visible=List.of();
    private String lease = "", notice = "";
    private long refresh, scanAt;
    private PendingInterception interception;
    private CoopMilitaryBountyOffers.Query militaryBountyQuery;
    private record PendingInterception(CareerBoard.Card card, long selectedAt) {}
    private record VipDockReport(String lease, String market, long received) {}
    public CareerChannel(CoopMessageTransport service,CoopSessionState session,LongSupplier clock,BooleanSupplier active){
        this(service,session,clock,active,Global::getSector);
    }
    public CareerChannel(CoopMessageTransport service,CoopSessionState session,LongSupplier clock,BooleanSupplier active,Supplier<SectorAPI> sectors){
        this.service=service;this.session=session;this.clock=clock;this.active=active;this.sectors=sectors;
    }
    public void setNativeZigguratOwnership(BiPredicate<String, String> ownership, Predicate<String> targetHeld) {
        nativeZigguratOwned = Objects.requireNonNull(ownership);
        zigguratTargetHeld = Objects.requireNonNull(targetHeld);
    }
    public void setNativeDiktatCustody(BiFunction<String, String, CoopDiktatHullPresence> presence,
                                      Predicate<String> battleHeld) {
        diktatHullPresence = Objects.requireNonNull(presence);
        diktatBattleHeld = Objects.requireNonNull(battleHeld);
    }

    public interface DiktatRecipient {
        default String battleMemberId(String id, com.fs.starfarer.api.campaign.CampaignFleetAPI fleet,
                                      com.fs.starfarer.api.fleet.FleetMemberAPI member) { return ""; }
        default com.fs.starfarer.api.campaign.CampaignFleetAPI tracked(String id) { return null; }
        default com.fs.starfarer.api.campaign.CampaignFleetAPI retained(String id) { return null; }
        default boolean retain(String id, com.fs.starfarer.api.campaign.CampaignFleetAPI target) { return false; }
        default boolean rebind(String id, com.fs.starfarer.api.campaign.CampaignFleetAPI target,
                               com.fs.starfarer.api.fleet.FleetMemberAPI alreadyAttached) { return false; }
        default boolean member(String id, com.fs.starfarer.api.campaign.CampaignFleetAPI target,
                               com.fs.starfarer.api.fleet.FleetMemberAPI member, String original) { return false; }
        default boolean finish(String id, com.fs.starfarer.api.campaign.CampaignFleetAPI target) { return false; }
        default boolean ownsSavedBattleRecipient(String id, com.fs.starfarer.api.campaign.CampaignFleetAPI target) { return false; }
        default String savedBattleMemberId(String id, com.fs.starfarer.api.campaign.CampaignFleetAPI target,
                                           com.fs.starfarer.api.fleet.FleetMemberAPI member) { return ""; }
        default boolean reserveCombatPatrol(String target, com.fs.starfarer.api.campaign.CampaignFleetAPI fleet,
                                            String encounter, String round, long revision) { return false; }
        default boolean continueCombatPatrol(String target, com.fs.starfarer.api.campaign.CampaignFleetAPI fleet,
                                             String encounter, String round, long revision, String priorRound) { return false; }
        default void releaseCombatPatrol(String round) {}
        default boolean recordBattleSurvivors(String id, com.fs.starfarer.api.campaign.CampaignFleetAPI target,
                                              Set<String> survivors) { return false; }
    }

    public void setDiktatRecipient(DiktatRecipient recipients, Predicate<com.fs.starfarer.api.campaign.CampaignFleetAPI> canDelegate) {
        diktatRecipients = Objects.requireNonNull(recipients);
        diktatCanDelegate = Objects.requireNonNull(canDelegate);
    }

    public boolean holdsDiktatSurrenderTarget(String patrol) {
        if (!host() || patrol == null || patrol.isBlank()) return false;
        var current = sectors.get();
        var authority = session.localPlayerId();
        if (authority == null || authority.isBlank() || current == null || current.getPersistentData() == null
                || !(current.getPersistentData().get(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID) instanceof String campaign)
                || campaign.isBlank()) return false;
        if (sector == current && diktatHost != null) return diktatHost.holds(patrol);
        // Read the authoritative save even before this campaign's CareerChannel has bound its runtime.
        String key = "coop.career.diktatHandover." + CareerBoard.hash(json(List.of(campaign, authority))) + ".v1";
        if (!(current.getPersistentData().get(key) instanceof Map<?, ?> rows)) return false;
        return NativeDiktatHandoverLedger.holdsSavedTarget(rows, patrol);
    }

    public boolean supportsDiktatVictory(CampaignFleetAPI patrol) {
        if (!host() || sector == null || sector != sectors.get() || NativeDiktatVictory.triggerState(patrol) != 1) return false;
        if (localVictoryRule == null) localVictoryRule = NativeDiktatVictory.loadedRule();
        return localVictoryRule;
    }

    public boolean awaitingDiktatAttachment(CampaignFleetAPI fleet) {
        return host() && diktatHost != null && sector == sectors.get() && diktatHost.awaitingOwnerAttachment(fleet);
    }

    public boolean attachedDiktatPatrol(String target) {
        return host() && diktatHost != null && sector == sectors.get() && diktatHost.attachedPatrol(target) != null;
    }

    public boolean canResumeDiktatPatrol(String target, String encounter, String previousRound, String authority,
                                         com.fs.starfarer.api.campaign.CampaignFleetAPI fleet) {
        return host() && diktatHost != null && sector == sectors.get()
                && diktatHost.canResumePatrol(target, encounter, previousRound, authority, fleet);
    }

    /** Empty means an ordinary target, null means the native owner has not confirmed this exact round. */
    public String prepareDiktatEncounter(String encounter, String round, String authority, String target) {
        if (!holdsDiktatSurrenderTarget(target)) return "";
        if (diktatHost == null || sector != sectors.get()) return null;
        var entry = diktatHost.attachedPatrol(target);
        var order = diktatHost.requestEncounter(entry, encounter, round, authority);
        if (order == null) return null;
        if (!currentPatrolLease(entry)) return null;
        return diktatHost.preparedScene(entry, order);
    }

    private boolean currentPatrolLease(NativeDiktatHandoverLedger.Entry entry) {
        var peer = session.peerRegistry().find(entry.offer().owner()).orElse(null);
        return peer != null && service.isPeerConnected(peer.playerId())
                && peer.peerSessionId() != null && peer.peerSessionId().equals(patrolReadbackLeases.get(entry.offer().token()));
    }

    public boolean prepareHostPatrolRound(CampaignFleetAPI fleet, String encounter, String round) {
        if (!host() || fleet == null || diktatHost == null || sector != sectors.get()) return false;
        var entry = diktatHost.attachedPatrol(fleet.getId());
        var order = diktatHost.requestEncounter(entry, encounter, round, player());
        if (order == null || !currentPatrolLease(entry)) return false;
        var prepared = diktatHost.prepareHostRound(entry, order, fleet, localPatrolRound);
        if (prepared == null) return false;
        localPatrolRound = prepared;
        return true;
    }

    public boolean retainHostPatrolReturn(String round, BattleAPI battle, com.fs.starfarer.api.combat.EngagementResultAPI result) {
        return host() && diktatHost != null && sector == sectors.get() && localPatrolRound != null
                && localPatrolRound.order.round().equals(round) && localPatrolRound.order.authority().equals(player())
                && diktatHost.retainHostReturn(localPatrolRound, battle, result);
    }

    public String sharedHostPatrolScene(String round) {
        return host() && diktatHost != null && sector == sectors.get() && localPatrolRound != null
                && player().equals(localPatrolRound.order.authority()) ? diktatHost.hostScene(localPatrolRound, round) : null;
    }

    public boolean installDiktatScene(String target, String round, String authority, String encoded) {
        return installDiktatScene(target, round, authority, encoded, targetFleet -> false);
    }

    public boolean installDiktatScene(String target, String round, String authority, String encoded,
                                      Predicate<com.fs.starfarer.api.campaign.CampaignFleetAPI> retireInitialDialog) {
        if (host() || sector == null || sector != sectors.get()) return false;
        var scene = NativeDiktatScene.read(target, round, authority, encoded, diktatRecipients);
        if (scene == null) return false;
        boolean authorityHere = authority.equals(player());
        var route = scene.route();
        var source = route == null ? null : route.resolveSource(sector);
        if (authorityHere && route != null && !canObservePatrolVictory(scene.patrol(), source)) return false;
        if (authorityHere && localPatrolRound != null && localPatrolRound.order.equals(scene.order())) {
            return localPatrolRound.sameScene(scene.order(), scene.patrol(), scene.baseline());
        }

        boolean owned = diktatRecipients.ownsSavedBattleRecipient(target, scene.patrol());
        if (!scene.install(player(), authorityHere, owned, diktatRecipients, diktatGuest, localPatrolRound, retireInitialDialog)) {
            return false;
        }
        return !authorityHere || startPatrolReadback(scene, source, owned);
    }

    private boolean canObservePatrolVictory(CampaignFleetAPI patrol, MarketAPI source) {
        if (localVictoryRule == null) localVictoryRule = NativeDiktatVictory.loadedRule();
        return localVictoryRule && source != null && patrol.getAI() != null && NativeDiktatVictory.triggerState(patrol) >= 0;
    }

    private boolean startPatrolReadback(NativeDiktatScene scene, MarketAPI source, boolean owned) {
        var patrol = scene.patrol();
        String target = scene.target();
        String round = scene.order().round();
        if (source != null && !NativeDiktatVictory.install(patrol, source.getId())) {
            if (!owned) diktatRecipients.releaseCombatPatrol(round);
            return false;
        }

        localPatrolRound = new NativeDiktatRoundReadback(target, scene.order(), patrol, scene.baseline(),
                member -> owned ? diktatRecipients.savedBattleMemberId(target, patrol, member)
                                : diktatRecipients.battleMemberId(target, patrol, member));
        if (source != null) {
            NativeDiktatVictory.markScene(patrol, target, round);
            localPatrolRound.watchVictory(source.getPrimaryEntity());
        }
        return true;
    }

    public void witnessDiktatReturn(String round, com.fs.starfarer.api.campaign.BattleAPI battle,
                                    com.fs.starfarer.api.combat.EngagementResultAPI result) {
        if (localPatrolRound != null && localPatrolRound.order.round().equals(round))
            localPatrolRound.witness(battle, result);
    }

    public String readDiktatReturn(String round, com.fs.starfarer.api.campaign.BattleAPI battle,
                                   com.fs.starfarer.api.combat.EngagementResultAPI result) {
        if (localPatrolRound == null || !localPatrolRound.order.round().equals(round)) return "";
        var damage = localPatrolRound.surviving(battle,result);
        return damage == null ? "" : json(damage.wire());
    }

    public coop.combat.CoopBattleResult.SurvivingFleet observedDiktatFleet(String round, String target) {
        return localPatrolRound != null && localPatrolRound.target.equals(target)
                && localPatrolRound.order.round().equals(round) ? localPatrolRound.observedFleet() : null;
    }

    public String diktatResultReceipt(String round) {
        if (localPatrolRound == null || !localPatrolRound.order.round().equals(round)
                || localPatrolRound.observed() == null) return "";
        return json(localPatrolRound.observed().wire());
    }

    public boolean acceptDiktatRound(String target, String encounter, String round, String authority, String raw) {
        if (!host() || diktatHost == null || sector != sectors.get() || raw.length() > 100_000) return false;
        var damage = NativeDiktatBattleProof.Damage.read(CoopJson.parseObject(raw));
        return damage.round().equals(round) && damage.authority().equals(authority)
                && diktatHost.acceptRoundDamage(target, encounter, damage);
    }

    public String readDiktatVictoryMenu(String round, com.fs.starfarer.api.campaign.BattleAPI battle, InteractionDialogAPI dialog) {
        if (localPatrolRound == null || !localPatrolRound.order.round().equals(round)) return "";
        var menu = localPatrolRound.victoryMenu(battle, dialog);
        return menu == null ? "" : menu.name();
    }

    public boolean acceptDiktatVictoryMenu(String target, String encounter, String round, String authority, String choice) {
        return host() && diktatHost != null && sector == sectors.get() && diktatHost.recordVictoryMenu(target, encounter, round,
                authority, NativeDiktatVictory.Menu.valueOf(choice));
    }

    public boolean diktatRoundApplied(String target, String round) {
        if (!holdsDiktatSurrenderTarget(target)) return true;
        if (!host() || diktatHost == null || sector != sectors.get()) return false;
        var entry = diktatHost.attachedPatrol(target);
        return entry != null && NativeDiktatBattleProof.appliedDamage(sector.getPersistentData(), entry.offer(), round) != null;
    }

    public boolean canSettleDiktatEncounter(coop.combat.CoopBattleResult result, String target, String encounter, String receipt) {
        return !encounter.isEmpty() && host() && diktatHost != null && sector == sectors.get() && receipt.length() <= 100_000
                && diktatHost.canSettleEncounter(result, target, encounter, player(), receipt.isEmpty() ? null
                        : NativeDiktatBattleProof.Damage.read(CoopJson.parseObject(receipt)));
    }

    public void releaseDiktatProjection(String round) {
        if (!host()) diktatRecipients.releaseCombatPatrol(round);
    }

    public void releaseDiktatEncounter(String encounter) {
        if (host() && diktatHost != null && sector == sectors.get()) diktatHost.closeEncounter(encounter);
    }

    public void recordDiktatBattleResult(coop.combat.CoopBattleResult result) {
        if (host() && diktatHost != null && sector == sectors.get()) diktatHost.recordBattleResult(player(),result);
    }
    public void setNativeDiktatCaptainResolver(BiFunction<String, coop.campaign.CoopNativeHullCaptain.Alias, PersonAPI> resolver) {
        diktatCaptain = Objects.requireNonNull(resolver);
    }
    public void setGuestGateTransportProof(Predicate<String> proof) { gateTransportProven = Objects.requireNonNull(proof); }
    public void setCommissionDock(BiPredicate<String, com.fs.starfarer.api.campaign.econ.MarketAPI> claim) {
        commissionDock = Objects.requireNonNull(claim);
    }
    private boolean connected(String id){return player().equals(id)||session.peerRegistry().find(id).map(p->p.status()==CoopPeerSessionRegistry.Status.CONNECTED&&service.isPeerConnected(id)).orElse(false);}
    public void accepted(Object mission){if(bind()&&host())missions.accepted(mission);}
    boolean requestMilitaryBounty(SectorAPI current, InteractionDialogAPI dialog,
                                  Map<String, MemoryAPI> memory, boolean bar) {
        if (!connectedGuest(current) || lease.isEmpty()) return false;
        var selection = CoopMilitaryBountyOffers.nativeSelection(dialog, memory, bar);
        var dock = CoopAcademyVipDelivery.localDock(current);
        if (selection == null || dock == null || !selection.market().equals(dock.market())) return false;
        militaryBountyQuery = selection;
        send(session.remotePlayerId(), MCB_REQUEST, lease, selection.wire());
        return true;
    }
    void recordNativeRemnantAcceptance(SectorAPI current,
            com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty bounty) {
        if (host() && bind() && sector == current) missions.recordNativeRemnantAcceptance(bounty);
    }
    private boolean host(){return service.role()==CoopConnectionRole.HOST;}
    public String player(){return session.localPlayerId();}
    boolean turnInRecoveredPlanetkiller(SectorAPI current, int payment, java.util.function.BooleanSupplier nativeTurnIn,
                                         java.util.function.BooleanSupplier nativeCompletion) {
        if (!connectedGuest(current)
                || !transfers.turnInRecoveredPlanetkiller(player(), sector.getPlayerFleet(), payment, nativeTurnIn, nativeCompletion)) return false;
        requestedPather = allowedPather = null;
        return true;
    }

    boolean turnInRecoveredPlanetkillerPather(SectorAPI current, SectorEntityToken target, PersonAPI contact,
            BooleanSupplier nativeTurnIn, BooleanSupplier nativeCompletion) {
        if (!connectedGuest(current)) return false;
        var fleet = sector.getPlayerFleet();
        var handoff = transfers.preparePather(player(), fleet, current, target, contact);
        if (handoff == null) return false;
        if (!handoff.equals(allowedPather)) {
            requestedPather = handoff;
            refresh = 0;
            return false;
        }
        requestedPather = allowedPather = null;
        refresh = 0;
        return transfers.turnInPather(player(), fleet, handoff, nativeTurnIn, nativeCompletion);
    }

    private boolean connectedGuest(SectorAPI current) {
        return service.role() == CoopConnectionRole.GUEST && bind() && sector == current
                && service.isPeerConnected(session.remotePlayerId())
                && session.lobbyReleased() && session.handshakeValidated() && session.seedLong() != null;
    }

    boolean negotiateRecoveredPlanetkillerExecutor(SectorAPI current, SectorEntityToken target, PersonAPI officer,
            boolean stripped, BooleanSupplier nativeNegotiate, BooleanSupplier nativeProof) {
        if (!connectedGuest(current)) return false;
        var fleet = sector.getPlayerFleet();
        var agreement = executorTruce.eligible(player(), fleet, target, officer, stripped);
        if (agreement == null) return false;
        if (!agreement.equals(allowedExecutorTruce)) {
            requestedExecutorTruce = agreement;
            refresh = 0;
            return false;
        }
        requestedExecutorTruce = allowedExecutorTruce = null;
        refresh = 0;
        return executorTruce.negotiate(player(), fleet, agreement, nativeNegotiate, nativeProof);
    }

    boolean blocksNativeStoryChoice(SectorAPI current, String reference) {
        return host() && active.getAsBoolean() && missions != null && missions.blocksNativeStoryChoice(current, reference);
    }
    void observeEventideOutcome(SectorAPI current,InteractionDialogAPI dialog,String option,boolean after){
        if(host()&&sector==current&&active.getAsBoolean()&&missions!=null)missions.observeEventideOutcome(dialog,option,after);
    }

    private boolean eventideGuestBound(SectorAPI current) {
        // The native modal dialog may finish while the transport is reconnecting.
        return current != null && current == sector && eventideGuest != null && service.role() == CoopConnectionRole.GUEST;
    }

    boolean permitsGuestEventide(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        return eventideGuestBound(current) && eventideGuest.permits(dialog, scopes);
    }

    String guestEventideDuelResult(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        return eventideGuestBound(current) ? eventideGuest.stockDuelResult(dialog, scopes) : "";
    }

    boolean runGuestEventideSelection(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes,
                                      String option, BooleanSupplier runStock) {
        if (!eventideGuestBound(current)) return false;
        return "soe_duelStart".equals(option) ? eventideGuest.start(dialog, scopes, runStock)
                : eventideGuest.finish(dialog, scopes, option, runStock);
    }

    boolean runGuestEventideResult(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes,
                                   BooleanSupplier runStock) {
        return eventideGuestBound(current) && eventideGuest.result(dialog, scopes, runStock);
    }

    boolean runGuestKantaParley(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes,
                                String option, BooleanSupplier runStock) {
        if (current != sector || kantaParleyGuest == null || service.role() != CoopConnectionRole.GUEST) return false;
        return option.isEmpty() ? kantaParleyGuest.open(dialog, scopes, runStock)
                : kantaParleyGuest.select(dialog, scopes, option, runStock);
    }
    public List<CareerBoard.Card> cards() {
        if (host() || sector == null || lease.isEmpty()) return visible;
        var localReceipts = CoopGuestRemnantBounty.cards(sector.getPersistentData(), session.remotePlayerId(), player());
        if (localReceipts.isEmpty()) return visible;
        var rows = new ArrayList<>(visible);
        rows.addAll(localReceipts);
        return List.copyOf(rows);
    }
    private boolean pendingAnnounced;
    private boolean recoveryAnnounced;
    List<CoopRecoveryOnly.Followup> recoveryFollowups(){
        return host()||sector==null?List.of():CoopRecoveryOnly.previousFollowups(sector.getPersistentData(),
                session.sessionId(),session.remotePlayerId(),player());
    }
    public List<coop.rewards.CoopSharedRewardService.PendingPool> pendingRewards(){
        var bridge=coop.combat.CoopBattleBridge.active();
        return bridge==null?List.of():bridge.pendingCampaignRewards();
    }
    CareerPendingView pendingView(SectorAPI current, boolean onlyActionable) {
        var rewards = pendingRewards();
        var recovery = recoveryFollowups();
        var specimens = CoopDwellerHullmods.pending(current);
        var rows = cards().stream()
                .filter(card -> !onlyActionable || !card.choices().isEmpty())
                .map(card -> new CareerPendingView.Row(card, card.choices().stream()
                        .filter(choice -> !NativeGileadBook.OFFER_CHOICE.equals(choice.id())
                                || NativeGileadBook.canOffer(current))
                        .toList()))
                .toList();
        return new CareerPendingView(player(), notice(), rewards, recovery, specimens, rows);
    }
    public void openReward(String id){
        var bridge=coop.combat.CoopBattleBridge.active();
        notice=bridge!=null&&bridge.openPendingCampaignReward(id)?"返回大地图后将打开所选战后事项":"该事项已处理";
    }
    public String notice(){return notice;}
    private boolean bind() {
        var current = sectors.get();
        if(!active.getAsBoolean()||current==null||current.getPersistentData()==null||session.localPlayerId()==null
                ||session.sessionId()==null||(!host()&&session.peerSessionId()==null)) {
            commissionContact.clear();
            releaseCampaignBindings();
            return false;
        }
        Map<String, Object> data = current.getPersistentData();
        String campaign = String.valueOf(data.getOrDefault(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID, ""));
        String authority = host() ? player() : session.remotePlayerId();
        String scope = campaign + "|" + authority + "|" + player();
        if (current != sector || !scope.equals(saveScope)) {
            releaseCampaignBindings();
            bindCampaign(current, data, campaign, authority, scope);
        }
        String next = session.sessionId() + "|" + (host() ? session.localPlayerId() : session.peerSessionId());
        if (!next.equals(lease)) renewLease(next);
        if (automaticAllianceBallots != null) automaticAllianceBallots.attach();
        if (!host() && session.lobbyReleased()) guestGates.attach();
        return true;
    }

    private void releaseCampaignBindings() {
        if (guestGates != null) guestGates.reset();
        if (groundDeployment != null) groundDeployment.release();
        if (automaticAllianceBallots != null) automaticAllianceBallots.release();
        if (allianceVoteReceipts != null) allianceVoteReceipts.release();
        if (guestInvasions != null) guestInvasions.release();
        if (missions != null) missions.releaseBountyOffers();
    }

    private void bindCampaign(SectorAPI current, Map<String, Object> data, String campaign, String authority, String scope) {
        transfers = new CareerTransfers(data, scope);
        eventideGuest = host() ? null : new NativeEventideGuest(current, scope);
        kantaParleyHost = host() ? new NativeKantaParley.Host(current) : null;
        kantaParleyGuest = host() ? null : new NativeKantaParley.Guest(current, scope);
        diktatTerminalLeases.clear();
        patrolReadbackLeases.clear();
        localPatrolRound = null;
        diktatHost = host() && !campaign.isBlank() ? new NativeDiktatSurrender(current, campaign, authority,
                target -> diktatBattleHeld.test(target), (owner, member) -> diktatHullPresence.apply(owner, member)) : null;
        diktatGuest = !host() && !campaign.isBlank() ? new NativeDiktatSurrenderGuest(current, campaign, authority, player(), diktatRecipients) : null;
        executorTruce = new NativeExecutorTruce(current, transfers, scope);
        pending = CareerBoard.table(data, "outbox." + CareerBoard.hash(scope));
        sector = current;
        guestGates = new CoopGuestGateTransit(current, clock, trip -> {
            if (connectedGuest(current) && !lease.isEmpty())
                send(session.remotePlayerId(), CareerGateMessages.TRANSIT, lease, trip.wire());
        });
        gateMessages = new CareerGateMessages(guestGates, CoopGuestMirrorHandle::current, clock);
        saveScope = scope;
        lease = "";
        scanAt = 0;
        if (host()) bindHostServices(current, data, scope);
    }

    private void bindHostServices(SectorAPI current, Map<String, Object> data, String scope) {
        patherPlanetkiller = new NativePatherPlanetkiller(current, transfers, scope);
        entitlements = new CareerEntitlements(data, transfers, new NativeJanusConclusion(sector));
        orders=new CareerOrders(sector.getPersistentData(),transfers);
        crisis=new CrisisActions(sector,transfers);
        groundDeployment = new NexGroundDeployment(sector, player(), transfers);
        pirateRecon = new NexPirateRecon(sector, player(), transfers);
        inspections = new InspectionOrders(sector, player(), this::productionParticipants);
        inspectionBribes = new InspectionBribes(sector, inspections, transfers);
        tradePartnership = new CrisisTradePartnership(sector, player(), actor -> {
            if (!connected(actor)) return null;
            return actor.equals(player()) ? sector.getPlayerFleet() : coop.fleet.CoopGuestMirrorHandle.current(actor);
        });
        var allianceDiplomacy = new NexCollectiveDiplomacy(sector, player());
        allianceBallots = new NexAllianceBallots(data, player(), () -> productionParticipants().keySet(), allianceDiplomacy);
        if (coop.compat.CoopNativeAllianceVoteHook.available()) {
            automaticAllianceBallots = new NexAutomaticAllianceBallots(sector, player(),
                    () -> productionParticipants().keySet(),
                    () -> host() && active.getAsBoolean() && session.lobbyReleased(), clock, allianceDiplomacy);
        }
        allianceVoteReceipts = new NexAllianceVoteReceipts(sector, player(),
                () -> host() && active.getAsBoolean() && session.lobbyReleased());
        allianceVoteReceipts.attach();
        commissions=new PersonalCommissions(sector,player(),transfers,commissionDock);
        yard=new NativeCareerYard(sector, player(), orders, this::productionParticipants);
        investments = new NativeIndustryInvestments(sector, player(), transfers);
        strategicFleets = new NexStrategicFleets(sector, player());
        guestStrategicFleets = new NexGuestStrategicFleets(sector, player(), transfers);
        guestInvasions = new NexGuestInvasions(sector, player(), transfers);
        groundDeployment.attachSponsoredInvasions(guestInvasions);
        invasionReceipts = new NexInvasionReceipts(sector, player());
        missions=new NativeCareerMissions(sector, session.localPlayerId(), this::connected, clock,
                ()->coop.net.CoopNetStartupConfig.fromSystemProperties().reconnectGraceMillis(), transfers, entitlements, this::verifiedVipDock);
        cardCommands = bindCardCommands();
        board=new CareerBoard(sector.getPersistentData(),new CareerBoard.Actions(){
            public List<CareerBoard.Card> view(String owner){missions.scan();return capture(owner);}
            public String execute(String owner,CareerBoard.Card card,String choice){return run(owner,card,choice);}
        });
    }

    private void renewLease(String next) {
        commissionContact.clear();
        guestGates.reset();
        if (!host()) PersonalCommissions.awaitSnapshot(sector);
        if (missions != null) missions.releaseBountyOffers();
        if (strategicFleets != null) strategicFleets.clearOffers();
        if (guestStrategicFleets != null) guestStrategicFleets.clearOffers();
        if (guestInvasions != null) guestInvasions.clearOffers();
        if (investments != null) investments.clearOffers();
        pendingAnnounced = false;
        recoveryAnnounced = false;
        lease = next;
        visible = List.of();
        received.invalidate();
        refresh = 0;
        published.clear();
        vipDocks.clear();
        requestedPather = allowedPather = null;
        announcedZigguratHails.clear();
        requestedExecutorTruce = allowedExecutorTruce = null;
        interception = null;
        militaryBountyQuery = null;
    }

    private Map<String, String> productionParticipants() {
        Map<String, String> players = new LinkedHashMap<>();
        players.put(player(), session.localPlayerInfo() == null ? player() : session.localPlayerInfo().name());
        for (var peer : session.peerRegistry().snapshot()) {
            if (peer.handshakeValidated() && peer.seedLocked()
                    && Objects.equals(peer.sessionId(), session.sessionId())
                    && peer.status() != CoopPeerSessionRegistry.Status.DISCONNECTED) {
                players.put(peer.playerId(), peer.name());
            }
        }
        return players;
    }

    private List<CareerBoard.Card> capture(String owner){
        List<CareerBoard.Card> rows=new ArrayList<>(missions.cards(owner));
        for(var restored:coop.combat.CoopEncounterTargetHolds.releases(sector,session.sessionId(),player(),owner,clock.getAsLong())) {
            String target=Objects.toString(restored.label(),"原目标舰队");
            rows.add(CareerBoard.Card.of(RESTORED_TARGET_PREFIX+restored.id(),3,"原战斗幸存舰队",target,
                    restored.owner(),"","等待发起者确认",restored.id(),
                    List.of(new CareerBoard.Choice("RELEASE_SURVIVOR","解除这支舰队的联机锁定"))));
        }
        for(var restored:coop.combat.CoopEncounterTargetHolds.pursuits(sector,session.sessionId(),player(),owner,clock.getAsLong())){
            if(!restored.players().stream().allMatch(this::connected))continue;
            rows.add(CareerBoard.Card.of(RESTORED_PURSUIT_PREFIX+restored.id(),3,"接回原战斗追击",
                    Objects.toString(restored.label(),"原目标舰队"),owner,restored.target(),"原参战者已连接",restored.round(),
                    List.of(new CareerBoard.Choice(RESUME_PURSUIT,"打开原目标的追击选项"))));
        }
        rows.addAll(strategicFleets.cards(owner, guestStrategicFleets.visibleInOwnerOrders(owner)));
        rows.addAll(guestStrategicFleets.cards(owner));
        rows.addAll(guestInvasions.cards(owner));
        rows.addAll(invasionReceipts.cards(owner));
        rows.addAll(entitlements.cards(owner));
        rows.addAll(crisis.cards(missions.activeIntel()));
        var actor = owner.equals(player()) ? sector.getPlayerFleet() : coop.fleet.CoopGuestMirrorHandle.current(owner);
        rows.addAll(CrisisInterceptions.cards(sector, actor, owner, missions.activeIntel()));
        rows.addAll(NativeZigguratPatrolChoice.cards(sector, owner, actor, diktatHost));
        if (diktatHost != null) rows.addAll(diktatHost.cards(owner));
        rows.addAll(groundDeployment.cards(owner, missions.activeIntel()));
        rows.addAll(pirateRecon.cards(owner));
        rows.addAll(inspections.cards(owner, missions.activeIntel()));
        rows.addAll(inspectionBribes.cards(missions.activeIntel()));
        rows.addAll(tradePartnership.cards(owner));
        rows.addAll(allianceBallots.cards(owner));
        if (automaticAllianceBallots != null) rows.addAll(automaticAllianceBallots.cards(owner));
        rows.addAll(allianceVoteReceipts.cards(owner));
        rows.addAll(yard.cards(owner));rows.addAll(commissions.cards(owner));
        rows.addAll(investments.cards(owner));
        rows.sort(Comparator.comparingInt(CareerBoard.Card::group).thenComparing(CareerBoard.Card::id));
        return List.copyOf(rows);
    }
    private String run(String owner,CareerBoard.Card card,String choice){
        if(card.id().startsWith(RESTORED_TARGET_PREFIX)&&"RELEASE_SURVIVOR".equals(choice)){
            return coop.combat.CoopEncounterTargetHolds.releaseRestored(sector,session.sessionId(),player(),owner,
                    card.id().substring(RESTORED_TARGET_PREFIX.length()),clock.getAsLong())
                    ?"原舰队锁定已解除":"原舰队状态或重连宽限期已变化";
        }
        if (card.id().startsWith(NativeZigguratPatrolChoice.PREFIX))
            return NativeZigguratPatrolChoice.execute(sector, card, owner, coop.fleet.CoopGuestMirrorHandle.current(owner), choice, transfers, commissions, diktatHost);
        if (diktatHost != null && card.id().startsWith(NativeDiktatSurrender.CARD_PREFIX) && NativeDiktatSurrender.WITHDRAW.equals(choice))
            return diktatHost.withdrawOffer(owner, card);
        if (CrisisInterceptions.isContact(card, choice)) return "请由实际玩家在本机打开原生遭遇";
        return cardCommands.run(owner, card, choice);
    }

    private CareerCardCommands bindCardCommands() {
        return new CareerCardCommands(List.of(
                new CareerCardCommands.Route(CrisisTradePartnership.PREFIX, (owner, card, choice) -> tradePartnership.execute(owner, card.id(), choice)),
                new CareerCardCommands.Route(NexGuestStrategicFleets.PREFIX, guestStrategicFleets::execute),
                new CareerCardCommands.Route(NexStrategicFleets.PREFIX, strategicFleets::execute),
                new CareerCardCommands.Route(NexGuestInvasions.PREFIX, guestInvasions::execute),
                new CareerCardCommands.Route(NexAllianceBallots.CARD_PREFIX, allianceBallots::act),
                new CareerCardCommands.Route(id -> automaticAllianceBallots != null && id.startsWith(NexAutomaticAllianceBallots.PREFIX),
                        (owner, card, choice) -> automaticAllianceBallots.act(owner, card, choice)),
                new CareerCardCommands.Route(CareerEntitlements.CARD_PREFIX, entitlements::execute),
                new CareerCardCommands.Route(InspectionBribes.CARD_PREFIX, (owner, card, choice) -> {
                    String id = card.id().substring(InspectionBribes.CARD_PREFIX.length());
                    return inspectionBribes.request(id, owner, missions.activeIntel().get(id));
                }),
                new CareerCardCommands.Route(InspectionOrders.CARD_PREFIX, (owner, card, choice) -> {
                    String id = card.id().substring(InspectionOrders.CARD_PREFIX.length());
                    return inspections.act(id, owner, choice, missions.activeIntel().get(id));
                }),
                new CareerCardCommands.Route(NexPirateRecon.PREFIX, pirateRecon::execute),
                new CareerCardCommands.Route(NexGroundDeployment.CARD_PREFIX, (owner, card, choice) ->
                        groundDeployment.execute(owner, card, choice, missions.activeIntel())),
                new CareerCardCommands.Route("crisis.", (owner, card, choice) -> {
                    String id = card.id().substring(7);
                    return crisis.request(owner, id, (com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel) missions.activeIntel().get(id));
                }),
                new CareerCardCommands.Route(NativeIndustryInvestments::handles, investments::execute),
                new CareerCardCommands.Route("commission.", commissions::execute),
                new CareerCardCommands.Route(id -> id.startsWith("yard.") || id.startsWith("order."), yard::execute)
        ), missions::execute);
    }

    private void clearInactive() {
        commissionContact.clear();
        if (strategicFleets != null) strategicFleets.clearOffers();
        if (guestStrategicFleets != null) guestStrategicFleets.clearOffers();
        if (guestInvasions != null) guestInvasions.clearOffers();
        if (investments != null) investments.clearOffers();
        visible = List.of();
        published.clear();
        vipDocks.clear();
        requestedPather = allowedPather = null;
        announcedZigguratHails.clear();
        requestedExecutorTruce = allowedExecutorTruce = null;
        interception = null;
        received.invalidate();
        lease = "";
        refresh = 0;
    }

    public void tick() {
        try {
            if (!bind()) {
                if (!lease.isEmpty()) clearInactive();
                return;
            }
            long now = clock.getAsLong();
            driveInterception(now);
            if (host() && session.lobbyReleased()) observeGuestGates(now);
            if (now < refresh) return;
            refresh = now + 1500;
            refreshCareerBoard(now);
        } catch (RuntimeException | LinkageError ex) {
            notice = "生涯同步等待恢复";
            CoopLog.warn(getClass(), "Career refresh failed", ex);
        }
    }

    private void refreshCareerBoard(long now) {
        if (commissionContact.waiting()) {
            String contactNotice = commissionContact.advance(sector, player(), visible, now, this::submitGuest);
            if (contactNotice != null) notice = contactNotice;
        }
        var intel = CoopCareerIntel.attach(sector, this);
        if (host()) {
            advanceHost(now);
        } else {
            if (!service.isPeerConnected(session.remotePlayerId())) return;
            synchronizeGuest(now);
            if (intel != null) announceGuestFollowups(intel);
        }
        reconcilePendingIntel(intel);
    }

    private void advanceHost(long now) {
        commissions.payroll();
        investments.advance();
        if(sector.getClock()!=null)orders.advance(sector.getClock().getTimestamp(),yard);
        ensureScan(now);
        CoopZigguratRecovery.offer(sector, entitlements,
                (owner, member) -> connected(owner) && nativeZigguratOwned.test(owner, member), zigguratTargetHeld);
        entitlements.advance();
        if (session.lobbyReleased()) {
            RoomStoryUnlocks.advanceHost(sector, player());
            if (diktatHost != null) diktatHost.maintainOwnerFences();
            patherPlanetkiller.advance();
            executorTruce.advance();
        }
        NativeZigguratPatrolChoice.advance(sector, transfers, commissions);
        crisis.advance(missions.activeIntel());
        groundDeployment.advance();
        pirateRecon.advance();
        guestInvasions.advance();
        guestStrategicFleets.advance();
        inspections.advance(missions.activeIntel());
        inspectionBribes.advance(missions.activeIntel());
        tradePartnership.advance();
        allianceBallots.advance();
        if (automaticAllianceBallots != null) automaticAllianceBallots.advance();
        allianceVoteReceipts.advance();
        visible=capture(player());
        for(var effect:transfers.pending(player()))transfers.acknowledge(player(),effect.id(),transfers.apply(player(),effect,sector.getPlayerFleet()));
    }

    private void synchronizeGuest(long now) {
        CoopGuestRemnantBounty.reconcilePayouts(sector.getPersistentData(), session.remotePlayerId(), player());
        if (eventideGuest.install()) notice = "原版舞会邀请已就绪。重新停靠事件湖可打开邀请";
        guestGates.retryLocal(now);
        kantaParleyGuest.install();
        send(session.remotePlayerId(),"SYNC",lease,received.nextRequest());
        for (var proof : kantaParleyGuest.pending(player()))
            send(session.remotePlayerId(), "KANTA_PARLEY_PROOF", lease, proof.wire());
        var eventideProof = eventideGuest.pending(player());
        if (eventideProof != null) send(session.remotePlayerId(), "EVENTIDE_GUEST_RESULT", lease, eventideProof.wire());
        for(var p:List.copyOf(pending.entrySet()))send(session.remotePlayerId(),"ACT",lease,CoopJson.parseObject(p.getValue()));
        if (requestedPather != null && !requestedPather.equals(allowedPather))
            send(session.remotePlayerId(), "PATHER_PK_REQUEST", lease, requestedPather.wire());
        var patherProof = transfers.pendingPather(player());
        if (patherProof != null) send(session.remotePlayerId(), "PATHER_PK_PROOF", lease, patherProof.wire());
        if (requestedExecutorTruce != null && !requestedExecutorTruce.equals(allowedExecutorTruce))
            send(session.remotePlayerId(), "EXECUTOR_TRUCE_REQUEST", lease, requestedExecutorTruce.wire());
        for (var proof : executorTruce.pending(player()))
            send(session.remotePlayerId(), "EXECUTOR_TRUCE_PROOF", lease, proof.wire());
    }

    private void announceGuestFollowups(CoopCareerIntel intel) {
        if(!recoveryAnnounced&&!recoveryFollowups().isEmpty())
            recoveryAnnounced=intel.announceClosedNativeStage(sector.getCampaignUI());
        var hails = visible.stream().filter(card -> card.id().startsWith(NativeZigguratPatrolChoice.PREFIX)
                && !card.choices().isEmpty() && !announcedZigguratHails.contains(card.id()))
                .map(CareerBoard.Card::id).toList();
        if (!hails.isEmpty() && intel.announcePendingRewards(sector.getCampaignUI(), 0, hails.size()))
            announcedZigguratHails.addAll(hails);
    }

    private void reconcilePendingIntel(CoopCareerIntel intel) {
        CoopDwellerHullmods.reconcilePending(sector);
        if (intel != null && !pendingAnnounced && (host() || received.hasCompleteVersion())) {
            int story = (int) visible.stream().filter(c -> c.group() == 3 && !c.choices().isEmpty()).count()
                    + CoopDwellerHullmods.pending(sector).size();
            pendingAnnounced = intel.announcePendingRewards(sector.getCampaignUI(), pendingRewards().size(), story);
        }
    }

    private void observeGuestGates(long now) {
        for (var peer : session.peerRegistry().snapshot()) {
            String sender = peer.playerId();
            if (peer.status() == CoopPeerSessionRegistry.Status.CONNECTED && peer.seedLocked()
                    && peer.handshakeValidated() && Objects.equals(peer.sessionId(), session.sessionId())
                    && peer.peerSessionId() != null && service.isPeerConnected(sender)) {
                guestGates.observe(sender, peer.peerSessionId(), CoopGuestMirrorHandle.current(sender), now);
            } else guestGates.forget(sender);
        }
    }
    private void ensureScan(long now){if(now>=scanAt){missions.scan();scanAt=now+1200;}}
    private void driveInterception(long now) {
        var queued = interception;
        if (queued == null) return;
        if ((!host() && !service.isPeerConnected(session.remotePlayerId())) || now - queued.selectedAt() < 0
                || now - queued.selectedAt() > 12_000 || !visible.contains(queued.card())) {
            interception = null;
            notice = "拦截目标或有效期已变化，请重新选择";
        } else {
            var card=queued.card();
            var bridge=coop.combat.CoopBattleBridge.active();
            String result=card.id().startsWith(RESTORED_PURSUIT_PREFIX)
                    ? bridge==null?"暂无法接回原战斗":bridge.openRestoredPursuit(sector,
                        card.id().substring(RESTORED_PURSUIT_PREFIX.length()),card.target())
                    : CrisisInterceptions.open(sector, card, !host());
            if (result != null) {
                interception = null;
                notice = result;
            }
        }
    }
    private boolean verifiedVipDock(String player, String market) {
        if (player().equals(player)) {
            var local = CoopAcademyVipDelivery.localDock(sector);
            return local != null && market.equals(local.market());
        }
        var receipt = vipDocks.get(player);
        var peer = session.peerRegistry().find(player).orElse(null);
        if (receipt == null || peer == null || !connected(player) || !receipt.lease().equals(peer.peerSessionId())
                || !market.equals(receipt.market())) return false;
        long elapsed = clock.getAsLong() - receipt.received();
        return elapsed >= 0 && elapsed <= 4000L;
    }
    private void recordVipDock(String player, String lease, Map<String,Object> source) {
        if (source.get("dockMarket") instanceof String market && !market.isBlank() && market.length() <= 200
                && source.get("dockMode") instanceof String mode && CoopAcademyVipDelivery.validMode(mode)) {
            vipDocks.put(player, new VipDockReport(lease, market, clock.getAsLong()));
        } else {
            vipDocks.remove(player);
        }
    }
    private void send(String to,String kind,String expected,Map<String,Object> fields){
        Map<String,Object> envelope=new LinkedHashMap<>(fields);envelope.put("kind",kind);envelope.put("lease",expected);
        if (!host() && (kind.equals("SYNC") || kind.equals("ACT") || kind.equals(MCB_REQUEST))) {
            if (kind.equals("SYNC") && connectedGuest(sector)) {
                RoomStoryUnlocks.writeGuestFindings(sector, player(), envelope);
            }
            var dock = CoopAcademyVipDelivery.localDock(sector);
            if (dock != null) {
                envelope.put("dockMarket", dock.market());
                envelope.put("dockMode", dock.mode());
            }
        }
        service.sendToPeerIfConnected(to,CoopMessages.career(session.sessionId(),service.nextSeq(),clock.getAsLong(),json(envelope)));
    }
    boolean openDiktatCrew(CareerBoard.Card card, CareerBoard.Choice choice) {
        if (!NativeDiktatSurrender.CREW_ASSIGNMENTS.equals(choice.id()) || !bind() || host() || lease.isEmpty()
                || !visible.contains(card) || !card.choices().contains(choice) || diktatGuest == null) return false;
        boolean opened = diktatGuest.openCrewAssignments(card);
        if (!opened) notice = "交舰申请或巡逻队位置已变化，请刷新";
        return opened;
    }
    public void request(CareerBoard.Card card,CareerBoard.Choice choice){
        if(!bind()||!card.choices().contains(choice))return;
        if(!host()&&RESUME_PURSUIT.equals(choice.id())&&card.id().startsWith(RESTORED_PURSUIT_PREFIX)
                &&card.owner().equals(player())&&visible.contains(card)){
            interception=new PendingInterception(card,clock.getAsLong());
            notice="请返回大地图，核对原目标的追击选项";
            return;
        }
        if (CrisisInterceptions.isContact(card, choice.id())) {
            if (!card.owner().equals(player()) || !visible.contains(card)) {
                notice = "拦截目标已变化，请刷新";
                return;
            }
            interception = new PendingInterception(card, clock.getAsLong());
            notice = "返回大地图后将打开这支舰队的原生遭遇选项";
            return;
        }
        if (choice.id().equals(CoopAcademyVipDelivery.CHOICE) && CoopAcademyVipDelivery.localDock(sector) == null) {
            notice = "请先停靠贵宾运输的指定市场，再确认交接";
            return;
        }
        if (NativeEventideInvitation.CHOICE.equals(choice.id()) || NativeEventideRelay.START.equals(choice.id())) {
            var dock = CoopAcademyVipDelivery.localDock(sector);
            if (dock == null || !NativeEventideInvitation.MARKET.equals(dock.market())) {
                notice = "请先停靠事件湖，再处理原版舞会邀请";
                return;
            }
        }
        if(host()){notice=board.apply(player(),UUID.randomUUID().toString(),card.id(),card.revision(),choice.id());scanAt=refresh=0;tick();return;}
        submitGuest(card, choice, null);
    }

    String requestContactCommission(SectorAPI current, InteractionDialogAPI dialog, boolean resign) {
        if (!connectedGuest(current)) return "联机会话或联系人已变化，可返回市场后重新联系。";
        boolean hadOffer = commissionContact.waiting();
        String result = commissionContact.request(current, player(), dialog, resign, visible,
                this::awaitingCommissionDecision, clock.getAsLong(), this::submitGuest);
        if (!hadOffer && commissionContact.waiting()) refresh = 0;
        return result;
    }

    private String submitGuest(CareerBoard.Card card, CareerBoard.Choice choice, InteractionDialogAPI dialog) {
        String request = UUID.randomUUID().toString();
        var command = Map.<String,Object>of("request",request,"id",card.id(),"revision",card.revision(),"choice",choice.id());
        boolean commission = isCommissionCommand(command);
        if (pending.size() >= 8 || commission && (commissionContact.waiting() || awaitingCommissionDecision())) {
            notice = "请等待先前的操作回执";
            return notice;
        }
        pending.put(request, json(command));
        if (dialog != null) commissionContact.submitted(request, dialog);
        if (commission) PersonalCommissions.awaitSnapshot(sector);
        notice = "等待房主确认";
        refresh = 0;
        tick();
        return notice;
    }

    private boolean isCommissionCommand(Map<String, Object> command) {
        if (PersonalCommissions.cardId(player()).equals(command.get("id"))) return true;
        return NativeZigguratPatrolChoice.DIKTAT_RESIGN_REFUSE.equals(command.get("choice"))
                && command.get("id") instanceof String id && id.startsWith(NativeZigguratPatrolChoice.PREFIX);
    }

    private boolean awaitingCommissionDecision() {
        return pending.values().stream().map(CoopJson::parseObject).anyMatch(this::isCommissionCommand);
    }

    public void handle(CoopMessages.Message message) {
        handle(message, () -> gateTransportProven.test(message.senderId()));
    }

    public void handle(CoopMessages.Message message, BooleanSupplier transportProven) {
        try {
            if (!bind() || !Objects.equals(session.sessionId(), message.sessionId())
                    || message.type() != CoopMessages.Type.CAREER) return;
            if (CoopMessages.utf8Length(message.payloadJson()) > 180000) return;
            var body = CoopJson.parseObject(message.payloadJson());
            String sender = message.senderId();
            String key = (String) body.get("lease");
            String kind = (String) body.get("kind");
            if (kind == null) return;
            if (host()) receiveGuestCareer(sender, key, kind, body, transportProven);
            else if (Objects.equals(sender, session.remotePlayerId()) && lease.equals(key))
                receiveHostCareer(sender, key, kind, body);
        } catch (RuntimeException | LinkageError ex) {
            notice = "操作状态待核对";
            CoopLog.warn(getClass(), "Career message rejected", ex);
        }
    }

    private void receiveGuestCareer(String sender, String key, String kind, Map<String, Object> body,
                                    BooleanSupplier transportProven) {
        var peer=session.peerRegistry().find(sender).orElse(null);
        if (peer == null || peer.status() != CoopPeerSessionRegistry.Status.CONNECTED || !peer.seedLocked()
                || !peer.handshakeValidated() || !Objects.equals(peer.sessionId(), session.sessionId())
                || !service.isPeerConnected(sender) || !(session.sessionId() + "|" + peer.peerSessionId()).equals(key)) return;
        switch (kind) {
            case "SYNC" -> {
                recordVipDock(sender, peer.peerSessionId(), body);
                syncCareerView(sender, key, body);
            }
            case "ACT" -> applyGuestAction(sender, key, peer.peerSessionId(), body);
            case "EFFECT_ACK" -> transfers.acknowledge(sender, (String) body.get("id"), (String) body.get("status"));
            default -> {
                if (session.lobbyReleased()) receiveReleasedGuest(sender, key, kind, body, peer.peerSessionId(), transportProven);
            }
        }
    }

    private void applyGuestAction(String sender, String key, String peerLease, Map<String, Object> body) {
        recordVipDock(sender, peerLease, body);
        String request = (String) body.get("request");
        String result = board.apply(sender, request, (String) body.get("id"), (String) body.get("revision"),
                (String) body.get("choice"));
        send(sender, "ACK", key, Map.of("request", request, "result", result));
        scanAt = refresh = 0;
    }

    private void receiveReleasedGuest(String sender, String key, String kind, Map<String, Object> body,
                                      String peerLease, BooleanSupplier transportProven) {
        if (kind.startsWith("DIKTAT_")) {
            if (diktatHost != null) receiveGuestDiktat(sender, key, kind, body, peerLease, transportProven);
            return;
        }
        switch (kind) {
            case CareerGateMessages.TRANSIT -> {
                if (transportProven.getAsBoolean()) gateMessages.receiveTransit(sender, peerLease, body,
                        receipt -> send(sender, CareerGateMessages.CONFIRMED, key, receipt));
            }
            case MCB_REQUEST -> {
                if (transportProven.getAsBoolean()) acceptBountyQuery(sender, key, peerLease, body);
            }
            default -> receiveGuestStory(sender, key, kind, body);
        }
    }

    private void acceptBountyQuery(String sender, String key, String peerLease, Map<String, Object> body) {
        recordVipDock(sender, peerLease, body);
        var request = CoopMilitaryBountyOffers.Query.read(body);
        String result = missions.prepareMilitaryBounty(sender, request);
        send(sender, MCB_REPLY, key, Map.of("request", request.id(), "result", result));
        published.forget(sender);
        scanAt = refresh = 0;
    }

    private void receiveGuestStory(String sender, String key, String kind, Map<String, Object> body) {
        switch (kind) {
            case "KANTA_PARLEY_PROOF" -> {
                var proof = NativeKantaParley.Proof.read(body);
                if (kantaParleyHost.prove(sender, proof)) send(sender, "KANTA_PARLEY_CONFIRMED", key, proof.wire());
            }
            case "PATHER_PK_REQUEST" -> {
                var handoff = NativePatherPlanetkiller.Handoff.read(body);
                if (patherPlanetkiller.authorize(sender, CoopGuestMirrorHandle.current(sender), handoff))
                    send(sender, "PATHER_PK_ALLOWED", key, handoff.wire());
            }
            case "PATHER_PK_PROOF" -> {
                var handoff = NativePatherPlanetkiller.Handoff.read(body);
                if (patherPlanetkiller.prove(sender, handoff)) send(sender, "PATHER_PK_APPLIED", key, handoff.wire());
            }
            case "EXECUTOR_TRUCE_REQUEST" -> {
                var agreement = NativeExecutorTruce.Agreement.read(body);
                if (executorTruce.allowed(sender, CoopGuestMirrorHandle.current(sender), agreement))
                    send(sender, "EXECUTOR_TRUCE_ALLOWED", key, agreement.wire());
            }
            case "EXECUTOR_TRUCE_PROOF" -> {
                var proof = NativeExecutorTruce.Proof.read(body);
                if (executorTruce.confirm(sender, proof)) send(sender, "EXECUTOR_TRUCE_RECEIVED", key, proof.wire());
            }
            case "EVENTIDE_GUEST_RESULT" -> confirmEventideResult(sender, key, body);
        }
    }

    private void confirmEventideResult(String sender, String key, Map<String, Object> body) {
        var proof = NativeEventideRelay.Proof.read(body);
        if (!missions.completeGuestEventide(sender, proof)) return;
        send(sender, "EVENTIDE_GUEST_COMPLETE", key, proof.wire());
        scanAt = refresh = 0;
    }

    private void receiveGuestDiktat(String sender, String key, String kind, Map<String, Object> body,
                                    String peerLease, BooleanSupplier transportProven) {
        switch (kind) {
            case "DIKTAT_HULL_CANDIDATE", "DIKTAT_HULL_DETACHED" -> handleDiktatHandover(sender, key, kind, body);
            case "DIKTAT_HULL_OWNER_ATTACHED", "DIKTAT_PATROL_ROUND_ACK", "DIKTAT_HULL_OWNER_POSITION" -> {
                if (transportProven.getAsBoolean()) receiveDiktatPatrol(sender, kind, body, peerLease);
            }
            default -> receiveDiktatSettlement(sender, key, kind, body);
        }
    }

    private void handleDiktatHandover(String sender, String key, String kind, Map<String, Object> body) {
        var proof = NativeDiktatHandoverLedger.Escrow.read(body);
        var decision = receiveDiktatProof(sender, proof, "DIKTAT_HULL_CANDIDATE".equals(kind));
        if (decision != null && (decision.stage() == NativeDiktatHandoverLedger.Stage.CANCELLED
                || decision.stage() == NativeDiktatHandoverLedger.Stage.COMMITTED
                || decision.stage() == NativeDiktatHandoverLedger.Stage.OWNER_AUTHORIZED)) {
            send(sender, "DIKTAT_HULL_DECISION", key, decision.wire());
            refresh = scanAt = 0;
        }
    }

    private void receiveDiktatPatrol(String sender, String kind, Map<String, Object> body, String peerLease) {
        if ("DIKTAT_HULL_OWNER_ATTACHED".equals(kind)) {
            var proof = NativeDiktatHandoverLedger.Escrow.read(body);
            var state = body.containsKey("patrolState") ? NativeDiktatPatrolState.read(body.get("patrolState")) : null;
            var decision = diktatHost.ownerAttached(sender, proof, state);
            if (decision != null) refresh = scanAt = 0;
        }
        if ("DIKTAT_PATROL_ROUND_ACK".equals(kind)) {
            var order = NativeDiktatEncounter.Order.read(body.get("order"));
            var state = body.containsKey("patrolState") ? NativeDiktatPatrolState.read(body.get("patrolState")) : null;
            String token = (String) body.get("token");
            if (diktatHost.encounterReply(sender, token, (String) body.get("conditionDigest"), order, state,
                    order.authority().equals(player()) ? localPatrolRound : null)) {
                if (order.closed()) patrolReadbackLeases.remove(token);
                else patrolReadbackLeases.put(token, peerLease);
            }
        }
        if ("DIKTAT_HULL_OWNER_POSITION".equals(kind)) {
            diktatHost.updateOwnerPatrol(sender, (String) body.get("token"), (String) body.get("conditionDigest"),
                    NativeDiktatPatrolMotion.read(body.get("position")));
        }
    }

    private void receiveDiktatSettlement(String sender, String key, String kind, Map<String, Object> body) {
        switch (kind) {
            case "DIKTAT_HULL_OWNER_DAMAGE_APPLIED" -> {
                var proof = NativeDiktatHandoverLedger.Escrow.read(body);
                var damage = NativeDiktatBattleProof.Damage.read(CoopNexCommandLedger.map(body.get("battleDamage")));
                if (diktatHost.acknowledgeBattleDamage(sender, proof, damage)) refresh = scanAt = 0;
            }
            case "DIKTAT_PATROL_WITHDRAWAL_ACK" -> acknowledgePatrolWithdrawal(sender, body);
            case "DIKTAT_HULL_OWNER_FINISHED" -> finishPatrolHandover(sender, key, body);
            case "DIKTAT_HULL_DECLINED" -> sendHandoverDecision(sender, key,
                    diktatHost.withdraw(sender, NativeDiktatHandoverLedger.Entry.read(body)));
            case "DIKTAT_HULL_CLOSED" -> {
                var decision = NativeDiktatHandoverLedger.Entry.read(body);
                if (diktatHost.acknowledges(sender, decision)) diktatTerminalLeases.put(decision.offer().token(), key);
            }
        }
    }

    private void acknowledgePatrolWithdrawal(String sender, Map<String, Object> body) {
        var decision = NativeDiktatHandoverLedger.Entry.read(body);
        var entry = diktatHost.attachedPatrol(decision.offer().patrol());
        if (!decision.equals(entry) || !sender.equals(entry.offer().owner())) return;
        diktatHost.encounterOrders(entry).acknowledgeWithdrawal(NativeDiktatEncounter.Order.read(body.get("order")));
    }

    private void finishPatrolHandover(String sender, String key, Map<String, Object> body) {
        var proof = NativeDiktatHandoverLedger.Escrow.read(body);
        var terminal = new NativeDiktatHandoverLedger.OwnerTerminal((String) body.get("reason"), (String) body.get("destination"));
        var decision = diktatHost.ownerFinished(sender, proof, terminal, target ->
                target.equals(proof.offer().patrol()) && NativeDiktatBattleProof.destroyed(
                        sector.getPersistentData(), player(), proof.offer()));
        if (decision != null && decision.stage() == NativeDiktatHandoverLedger.Stage.COMMITTED)
            sendHandoverDecision(sender, key, decision);
    }

    private void sendHandoverDecision(String sender, String key, NativeDiktatHandoverLedger.Entry decision) {
        if (decision == null) return;
        send(sender, "DIKTAT_HULL_DECISION", key, decision.wire());
        refresh = scanAt = 0;
    }

    private void syncCareerView(String sender, String key, Map<String, Object> body) {
        replyView(sender,key,body);
        if (session.lobbyReleased()) {
            var knowledge = RoomStoryUnlocks.acceptFindingsAndSnapshot(sector, sender, body);
            if (!knowledge.isEmpty()) send(sender, "STORY_UNLOCKS", key, knowledge);
            var eventideGrant = missions.guestEventideGrant(sender);
            if (eventideGrant != null) send(sender, "EVENTIDE_GUEST_GRANT", key, eventideGrant.wire());
            var kantaGrant = kantaParleyHost.offer(sender, CoopGuestMirrorHandle.current(sender));
            if (kantaGrant != null) send(sender, "KANTA_PARLEY_GRANT", key, kantaGrant.wire());
            replayDiktatReceipts(sender, key);
        }
        for(var effect:transfers.pending(sender))send(sender,"EFFECT",key,effect.wire());
    }

    private void replayDiktatReceipts(String sender, String key) {
        if (diktatHost == null) return;
        for (var saved : diktatHost.decisions(sender)) {
            var decision = diktatHost.finishOwner(saved);
            if (decision == null) continue;
            if (key.equals(diktatTerminalLeases.get(decision.offer().token()))) continue;
            if (diktatHost.publishable(decision)) send(sender, "DIKTAT_HULL_DECISION", key, decision.wire());
            if (decision.stage() == NativeDiktatHandoverLedger.Stage.OWNER_ATTACHED)
                replayAttachedPatrol(sender, key, decision);
        }
    }

    private void replayAttachedPatrol(String sender, String key, NativeDiktatHandoverLedger.Entry decision) {
        var damage = NativeDiktatBattleProof.pendingDamage(sector.getPersistentData(), decision.offer());
        if (damage != null) {
            var bodyWithDamage = decision.wire();
            bodyWithDamage.put("battleDamage", damage.wire());
            send(sender, "DIKTAT_PATROL_BATTLE_DAMAGE", key, bodyWithDamage);
            return;
        }
        var defeat = NativeDiktatBattleProof.defeat(sector.getPersistentData(), player(), decision.offer());
        if (defeat != null) {
            var bodyWithDefeat = decision.wire();
            bodyWithDefeat.put("battleDefeat", defeat.wire());
            send(sender, "DIKTAT_PATROL_BATTLE_DEFEAT", key, bodyWithDefeat);
        } else {
            var orders = diktatHost.encounterOrders(decision);
            var withdrawal = orders.withdrawal();
            if (withdrawal != null && !orders.ownerWithdrew(withdrawal)) {
                if (diktatHost.recordVictoryMenu(decision.offer().patrol(), withdrawal.encounter(),
                        withdrawal.round(), withdrawal.authority(), NativeDiktatVictory.Menu.WITHDRAW)) {
                    var request = decision.wire();
                    request.put("order", withdrawal.wire());
                    send(sender, "DIKTAT_PATROL_WITHDRAWAL", key, request);
                }
                return;
            }
            var order = orders.current();
            if (order != null && !order.closed() && !diktatBattleHeld.test(decision.offer().patrol())) {
                orders.close(order.encounter());
                order = orders.current();
            }
            if (order != null && !orders.confirmed(order)) {
                var request = decision.wire();
                request.put("order", order.wire());
                send(sender, "DIKTAT_PATROL_ROUND", key, request);
            }
        }
    }

    private void receiveHostCareer(String sender, String key, String kind, Map<String, Object> body) {
        if (kind.startsWith("DIKTAT_")) {
            if (diktatGuest != null && session.lobbyReleased()) receiveHostDiktat(sender, key, kind, body);
            return;
        }

        if ("STORY_UNLOCKS".equals(kind)) {
            if (connectedGuest(sector)) RoomStoryUnlocks.applyRemoteSnapshot(sector, body);
            return;
        }
        switch (kind) {
            case MCB_REPLY -> acceptBountyReply(body);
            case "ACK" -> acceptActionReceipt(body);
            case "EFFECT" -> applyHostEffect(sender, key, body);
            case "PAGE" -> receivePage(body);
            case "PATHER_PK_ALLOWED", "PATHER_PK_APPLIED", "EXECUTOR_TRUCE_ALLOWED", "EXECUTOR_TRUCE_RECEIVED" ->
                    receivePlanetkillerResult(kind, body);
            default -> receiveHostStory(kind, body);
        }
    }

    private void acceptBountyReply(Map<String, Object> body) {
        if (militaryBountyQuery != null
                && militaryBountyQuery.id().equals(body.get("request"))) {
            militaryBountyQuery = null;
            notice = (String) body.get("result");
            received.invalidate();
            refresh = 0;
        }
    }

    private void applyHostEffect(String sender, String key, Map<String, Object> body) {
        var effect=CareerTransfers.Effect.parse(body);
        String result=transfers.apply(player(),effect,sector.getPlayerFleet());
        if(!result.equals("WAIT"))send(sender,"EFFECT_ACK",key,Map.of("id",effect.id(),"status",result));
    }

    private void acceptActionReceipt(Map<String, Object> body) {
        String completed = pending.remove(body.get("request"));
        if (completed == null) return;
        if (isCommissionCommand(CoopJson.parseObject(completed))) {
            received.invalidate();
        }
        notice = (String) body.get("result");
        commissionContact.showReceipt(sector, body.get("request"), notice);
        refresh = 0;
    }

    private void receiveHostStory(String kind, Map<String, Object> body) {
        if ("EVENTIDE_GUEST_GRANT".equals(kind) && session.lobbyReleased()
                && eventideGuest.receive(player(), NativeEventideRelay.Grant.read(body))) {
            if (eventideGuest.install()) notice = "原版舞会邀请已就绪。重新停靠事件湖可打开邀请";
        }
        if ("EVENTIDE_GUEST_COMPLETE".equals(kind)
                && eventideGuest.acknowledge(player(), NativeEventideRelay.Proof.read(body))) {
            notice = "事件湖的原版结局已在共享战役登记";
        }
        if (CareerGateMessages.CONFIRMED.equals(kind)) gateMessages.receiveConfirmation(body);
        if ("KANTA_PARLEY_GRANT".equals(kind) && session.lobbyReleased())
            kantaParleyGuest.receive(player(), NativeKantaParley.Grant.read(body));
        if ("KANTA_PARLEY_CONFIRMED".equals(kind))
            kantaParleyGuest.acknowledge(NativeKantaParley.Proof.read(body));
    }

    private void receivePlanetkillerResult(String kind, Map<String, Object> body) {
        if ("PATHER_PK_ALLOWED".equals(kind)) {
            var handoff = NativePatherPlanetkiller.Handoff.read(body);
            if (handoff.equals(requestedPather)) {
                allowedPather = handoff;
                notice = "房主已核对行星杀手原件，请确认向卢德左径交付";
            }
        }
        if ("PATHER_PK_APPLIED".equals(kind)) {
            var handoff = NativePatherPlanetkiller.Handoff.read(body);
            if (handoff.equals(transfers.pendingPather(player()))) {
                transfers.finishPather(player(), handoff);
                notice = "卢德左径的永久协议已在共享战役生效";
            }
        }
        if ("EXECUTOR_TRUCE_ALLOWED".equals(kind)) {
            var agreement = NativeExecutorTruce.Agreement.read(body);
            if (agreement.equals(requestedExecutorTruce)) {
                allowedExecutorTruce = agreement;
                notice = "房主已核对行星杀手原件，可以确认谈判";
            }
        }
        if ("EXECUTOR_TRUCE_RECEIVED".equals(kind)) {
            executorTruce.finish(player(), NativeExecutorTruce.Proof.read(body));
        }
    }

    private void receiveHostDiktat(String sender, String key, String kind, Map<String, Object> body) {
        switch (kind) {
            case "DIKTAT_HULL_DECISION" ->
                    replyToHandover(sender, key, diktatGuest.receive(NativeDiktatHandoverLedger.Entry.read(body)));
            case "DIKTAT_PATROL_WITHDRAWAL" -> {
                var decision = NativeDiktatHandoverLedger.Entry.read(body);
                var order = NativeDiktatEncounter.Order.read(body.get("order"));
                if (diktatGuest.withdrawAfterVictory(decision, order)) send(sender, "DIKTAT_PATROL_WITHDRAWAL_ACK", key, body);
            }
            case "DIKTAT_PATROL_ROUND" -> {
                var reply = diktatGuest.receiveEncounter(NativeDiktatHandoverLedger.Entry.read(body),
                        NativeDiktatEncounter.Order.read(body.get("order")), localPatrolRound);
                if (reply != null) send(sender, "DIKTAT_PATROL_ROUND_ACK", key, reply);
            }
            case "DIKTAT_PATROL_BATTLE_DEFEAT" -> {
                var decision = NativeDiktatHandoverLedger.Entry.read(body);
                var defeat = NativeDiktatBattleProof.Defeat.read(CoopNexCommandLedger.map(body.get("battleDefeat")));
                replyToHandover(sender, key, diktatGuest.receiveBattleDefeat(decision, defeat));
            }
            case "DIKTAT_PATROL_BATTLE_DAMAGE" -> {
                var decision = NativeDiktatHandoverLedger.Entry.read(body);
                var damage = NativeDiktatBattleProof.Damage.read(CoopNexCommandLedger.map(body.get("battleDamage")));
                replyToHandover(sender, key, diktatGuest.receiveBattleDamage(decision, damage, localPatrolRound));
            }
        }
    }

    private void replyToHandover(String sender, String key, NativeDiktatSurrenderGuest.Reply reply) {
        if (reply != null) send(sender, "DIKTAT_HULL_" + reply.kind().name(), key, reply.wire());
    }

    private NativeDiktatHandoverLedger.Entry receiveDiktatProof(String owner, NativeDiktatHandoverLedger.Escrow proof, boolean preview) {
        var hull = NativeDiktatHullProof.decode(proof.condition());
        var captain = coop.campaign.CoopNativeHullCaptain.Snapshot.decode(hull.commander()).orElseThrow();
        Function<coop.campaign.CoopNativeHullCaptain.Alias, PersonAPI> aliases = alias -> diktatCaptain.apply(owner, alias);
        boolean callerCaptain = captain.kind() == coop.campaign.CoopNativeHullCaptain.Kind.SOURCE_PLAYER
                || captain.kind() == coop.campaign.CoopNativeHullCaptain.Kind.SOURCE_OFFICER;
        if (callerCaptain) {
            if (!proof.offer().member().equals(captain.memberId()) || !proof.offer().member().equals(hull.condition().memberId())) return null;
            return preview ? diktatHost.approveOwner(owner, proof, patrol ->
                    diktatCanDelegate.test(patrol) && hull.materializeBattleCandidate(captain) != null)
                    : diktatHost.authorizeOwner(owner, proof);
        }
        BiPredicate<com.fs.starfarer.api.fleet.FleetMemberAPI, String> checkCaptain = (member, raw) ->
                coop.campaign.CoopNativeHullCaptain.matches(member, captain, aliases);
        BiFunction<NativeDiktatHandoverLedger.Offer, String, com.fs.starfarer.api.fleet.FleetMemberAPI> materialize = (offer, raw) -> {
            return hull.materialize(offer.member(), (ship, source) -> {
                coop.campaign.CoopNativeHullCaptain.install(ship, captain, aliases);
                return true;
            }, checkCaptain);
        };
        BiPredicate<com.fs.starfarer.api.fleet.FleetMemberAPI, String> verify = (member, raw) -> hull.matches(member, checkCaptain);
        return preview ? diktatHost.approve(owner, proof, materialize, verify)
                : diktatHost.acceptEscrow(owner, proof, materialize, verify, offer ->
                        NativeZigguratPostPatrol.abortSecondForSurrender(sector, owner, offer.member()));
    }

    private void replyView(String owner, String key, Map<String, Object> request) {
        var page = published.reply(owner, request, () -> {
            ensureScan(clock.getAsLong());
            return capture(owner);
        });
        if (page != null) send(owner, "PAGE", key, page);
    }

    private void receivePage(Map<String, Object> body) {
        var update = received.accept(body);
        switch (update.status()) {
            case IGNORED -> { }
            case MORE -> refresh = 0;
            case BAD_DIGEST -> {
                refresh = 0;
                throw new IllegalArgumentException("view digest");
            }
            case COMPLETE -> {
                visible = update.cards();
                for (var card : visible) {
                    if (PersonalCommissions.ownsCard(player(), card) && !awaitingCommissionDecision())
                        PersonalCommissions.project(sector, card);
                }
            }
        }
    }
}
