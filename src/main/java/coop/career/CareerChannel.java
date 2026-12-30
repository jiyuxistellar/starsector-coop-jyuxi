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
    private final CoopAutosaveObservation autosaveObservation;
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
    private AcademyMagecPassage magecPassage;
    private JanusGateAccess janusAccess;
    private String saveScope = "";
    private NativeCareerMissions missions;
    private CareerBoard board;
    private CareerFleetRecovery fleetRecovery;
    private final Map<String,String> debrisJoined = new HashMap<>();
    private final coop.net.CoopReliableTextParts custodyParts = new coop.net.CoopReliableTextParts();
    private CareerSlipsurges slipsurges;
    private CareerTopography topography;
    private DwellerSpecimenTransfers dwellerTransfers;
    private CoopScavengerCharts scavengerCharts;
    private CareerGateHauler gateHauler;
    private CareerFacilityConstruction facilityConstruction;
    private LegacyLockerClaims legacyLockers;
    private String legacyLockerMarket = "";
    private int legacyLockerPage;
    private CareerPlanetSurveys surveys;
    private CareerBaseRumors rumors;
    private CareerLegacyProcurement legacyProcurement;
    private LegacyPaidProduction legacyPaidProduction;
    private CareerContactHulls contactHulls;
    private CareerCoreGovernors coreGovernors;
    private CareerTransfers transfers;
    private NativePatherPlanetkiller patherPlanetkiller;
    private NativeEventideGuest eventideGuest;
    private NativeKantaParley.Host kantaParleyHost;
    private NativeKantaParley.Guest kantaParleyGuest;
    private NativeKantaFavor.Host kantaFavorHost;
    private NativeKantaFavor.Guest kantaFavorGuest;
    private NativeDiktatSurrender diktatHost;
    private NativeDiktatSurrenderGuest diktatGuest;
    private NativeDiktatRoundReadback localPatrolRound;
    private Boolean localVictoryRule;
    private final Map<String,String> patrolReadbackLeases = new HashMap<>();
    private final Map<String, String> diktatTerminalLeases = new HashMap<>();
    private NativePatherPlanetkiller.Handoff requestedPather, allowedPather;
    private NativePlanetkillerUse planetkillerUse;
    private record PlanetkillerWitness(String lease,Map<String,Object> seal) {}
    private final Map<String,PlanetkillerWitness> planetkillerWitnesses=new LinkedHashMap<>();
    private NativePlanetkillerUse.Offer requestedDelivery,allowedDelivery;
    private NativeExecutorTruce executorTruce;
    private NativeExecutorTruce.Agreement requestedExecutorTruce, allowedExecutorTruce;
    private CareerEntitlements entitlements;
    private CareerOrders orders;
    private HypershuntRepairs shuntRepairs;
    private CrisisActions crisis;
    private CrisisColonyHandover knightsHandover;
    private StrayFlockRefuge flockRefuge;
    private NexGroundDeployment groundDeployment;
    private NexPersonalSpecialForcesOrders personalSpecialForces;
    private DebrisReconciliation debrisSalvage;
    private final DebrisLocalVisit localVisit=new DebrisLocalVisit();
    private final DebrisFirstVisit firstVisit=new DebrisFirstVisit();
    private CoopNearbyDistress nearbyDistress;
    private SharedBlueprintLeads blueprintLeads;
    private SharedGalatiaTutorial sharedGalatia;
    private NexPirateRecon pirateRecon;
    private InspectionOrders inspections;
    private InspectionBribes inspectionBribes;
    private CrisisTradePartnership tradePartnership;
    private CareerMercenaryContract mercenaryContract;
    private CareerColonyAccords colonyAccords;
    private CrisisPatherTithe patherTithes;
    private CrisisPirateProtection pirateProtection;
    private NexMilestoneEconomy personalMilestones;
    private NexPersonalOutposts personalOutposts;
    private CareerWormholeAnchors wormholeAnchors;
    private NativeOddityDiscovery oddityDiscovery;
    private NexPersonalDebt personalDebt;
    private NexPersonalVictory personalVictory;
    private NexMercPatrolPackage mercPatrolPackage;
    private NexAllianceBallots allianceBallots;
    private NexAutomaticAllianceBallots automaticAllianceBallots;
    private NexAllianceVoteReceipts allianceVoteReceipts;
    private NativeCareerYard yard;
    private PersonalCommissions commissions;
    private NativeIndustryInvestments investments;
    private NexStrategicFleets strategicFleets;
    private NexGuestStrategicFleets guestStrategicFleets;
    private NexGuestInvasions guestInvasions;
    private NexPersonalDispatches dispatches;
    private NexAgentOrders agentOrders;
    private NexMissionWork nexMissions;
    private CareerNexMining nexMining;
    private NexInvasionReceipts invasionReceipts;
    private Map<String,String> pending;
    private final CommissionContactFlow commissionContact = new CommissionContactFlow();

    private final CareerBoardPages.Publisher published = new CareerBoardPages.Publisher();
    private final CareerBoardPages.Receiver received = new CareerBoardPages.Receiver();
    private final Map<String,VipDockReport> vipDocks=new HashMap<>();
    private final Set<String> announcedZigguratHails = new HashSet<>();
    private List<CareerBoard.Card> visible=List.of();
    private long spySatelliteSequence=Long.MIN_VALUE;
    private List<String> assignedEndings=List.of();
    private String lease = "", notice = "";
    private long refresh, scanAt;
    private PendingInterception interception;
    private CoopMilitaryBountyOffers.Query militaryBountyQuery;
    private record PendingInterception(CareerBoard.Card card, long selectedAt) {}
    private record VipDockReport(String lease, String market, String mode, long received) {}
    public CareerChannel(CoopMessageTransport service,CoopSessionState session,LongSupplier clock,BooleanSupplier active){
        this(service,session,clock,active,Global::getSector);
    }
    public CareerChannel(CoopMessageTransport service,CoopSessionState session,LongSupplier clock,BooleanSupplier active,Supplier<SectorAPI> sectors){
        this.service=service;this.session=session;this.clock=clock;this.active=active;this.sectors=sectors;
        this.autosaveObservation=new CoopAutosaveObservation(session);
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

    public String delegatedPatrolVersion(String target,String encounter,String battle,String actor) {
        if (!host() || diktatHost==null || sector!=sectors.get()) return "";
        return diktatHost.delegatedVersion(target,encounter,battle,actor);
    }
    public boolean verifyPatrolReceipt(coop.combat.CoopBattleResult result,String target,String encounter,String receipt) {
        if (!host() || diktatHost==null || sector!=sectors.get() || receipt.length()>100000) return false;
        return diktatHost.verifyEncounter(result,target,encounter,player(),receipt.isEmpty()?null:
                NativeDiktatBattleProof.Damage.read(CoopJson.parseObject(receipt)),false);
    }

    public boolean settleWitnessedPatrol(coop.combat.CoopBattleResult result,String target,String encounter,String receipt){
        return !encounter.isEmpty() && host() && diktatHost!=null && sector==sectors.get() && receipt.length()<=100000
                && diktatHost.settleWitnessedPatrol(result,target,encounter,player(),receipt.isEmpty()?null:
                    NativeDiktatBattleProof.Damage.read(CoopJson.parseObject(receipt)));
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
    void reportGuestMercenaryPatrol(SectorAPI current, GuestMercenaryPatrolReport.Purchase purchase) {
        if (current != sector || host()) return;
        var saved = CareerBoard.table(current.getPersistentData(),"mercenaryPatrolPending."+CareerBoard.hash(player()));
        saved.putIfAbsent(purchase.id(),json(purchase.wire()));
        if (connectedCareerGuest(current)) send(session.remotePlayerId(),GuestMercenaryPatrolReport.REPORT,lease,purchase.wire());
    }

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
    boolean turnInRecoveredPlanetkiller(SectorAPI current,SectorEntityToken target,PersonAPI person,String branch,int payment,
                                         BooleanSupplier nativeTurnIn,BooleanSupplier nativeCompletion) {
        if (!connectedGuest(current) || planetkillerUse.pendingCancellation(player())!=null) return false;
        var fleet=sector.getPlayerFleet();
        var selection=NativePlanetkillerUse.offer(transfers.readyRecoveredPlanetkiller(player(),fleet),target,person,branch);
        if (selection==null) return false;
        if (!selection.equals(allowedDelivery)) {
            requestedDelivery=selection;
            refresh=0;
            return false;
        }
        requestedDelivery=allowedDelivery=null;
        return transfers.turnInSelectedPlanetkiller(player(),fleet,payment,selection,nativeTurnIn,nativeCompletion);
    }

    boolean turnInRecoveredPlanetkillerPather(SectorAPI current, SectorEntityToken target, PersonAPI contact,
            BooleanSupplier nativeTurnIn, BooleanSupplier nativeCompletion) {
        if (!connectedGuest(current) || planetkillerUse.pendingCancellation(player())!=null) return false;
        var fleet = sector.getPlayerFleet();
        var handoff = transfers.preparePather(player(), fleet, current, target, contact);
        if (handoff == null) return false;
        if (!handoff.equals(allowedPather)) {
            requestedPather = handoff;
            refresh = 0;
            return false;
        }
        requestedPather = allowedPather = null;
        requestedDelivery=allowedDelivery=null;
        refresh = 0;
        return transfers.turnInPather(player(), fleet, handoff, nativeTurnIn, nativeCompletion);
    }

    private boolean connectedGuest(SectorAPI current) {
        return service.role() == CoopConnectionRole.GUEST && bind() && sector == current
                && service.isPeerConnected(session.remotePlayerId())
                && session.lobbyReleased() && session.handshakeValidated() && session.seedLong() != null;
    }

    boolean roomMining(SectorAPI current,InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,boolean perform) {
        if(!bind() || sector!=current || !miningReady())return false;
        nexMining.observeLocal(player(),!host());
        return nexMining.manual(dialog,scopes,perform);
    }

    private boolean miningReady() {
        return nexMining!=null && session.lobbyReleased() && (host() || connectedGuest(sector));
    }

    boolean negotiateRecoveredPlanetkillerExecutor(SectorAPI current, SectorEntityToken target, PersonAPI officer,
            boolean stripped, BooleanSupplier nativeNegotiate, BooleanSupplier nativeProof) {
        if (!connectedGuest(current) || planetkillerUse.pendingCancellation(player())!=null) return false;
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

    String wreckOperation(SharedWreckSalvage.Attempt attempt,String verb){
        if(host())return SharedWreckSalvage.arbitrate(sector,player(),sector.getPlayerFleet(),attempt,verb,clock.getAsLong());
        var body=new LinkedHashMap<String,Object>(attempt.wire());body.put("verb",verb);
        send(session.remotePlayerId(),SharedWreckSalvage.REQUEST,lease,body);return null;
    }

    void transmitter(InteractionDialogAPI d,com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin field) {
        try {
            DebrisTransmitter.observe(sector,"DIALOG");
            var body=DebrisTransmitter.request(field);
            coop.util.CoopCutTrace.change("TRAP_INTENT",DebrisTransmitter.key(body),
                    ()->"owner="+coop.util.CoopCutTrace.tag(player())+" lease="+coop.util.CoopCutTrace.tag(lease));
            if(host()) {
                String record=DebrisTransmitter.resolve(sector,player(),sector.getPlayerFleet(),body);
                notice=transmitterResult(record);
            } else {
                send(session.remotePlayerId(),DebrisTransmitter.ASK,lease,body);
                notice="发现发射器，已请求房主核对这处碎片场。收到结果后再进入。";
            }
        } catch(RuntimeException|LinkageError ex){
            coop.util.CoopLog.warn(getClass(),"B16 transmitter pending",ex);
            notice="发射器事件待核对。请保留原现场，未扣打捞材料。";
        }
        d.getOptionPanel().clearOptions();
        d.getOptionPanel().addOption("离开碎片场","coopDebrisCancel");
        d.getTextPanel().addPara(notice);
    }
    private String transmitterResult(String record) {
        return "SIGNAL".equals(coop.net.CoopJson.parseObject(record).get("result"))
                ?"发射器发出了警报，余辉已采取行动。离开后请留意附近舰队。"
                :"发射器已经失效。可以重新进入此处打捞。";
    }

    void debris(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, String option) {
        if (host() && activeLocalPlayer(sector)!=null && ("salSalvage".equals(option) || "coopDebrisRetry".equals(option))) {
            notice=localVisit.click(sector,session,dialog,option,clock.getAsLong());
            dialog.getOptionPanel().clearOptions();
            dialog.getOptionPanel().addOption("离开碎片场","coopDebrisCancel");
            dialog.getTextPanel().addPara(notice);
            return;
        }
        if ("coopDebrisCancel".equals(option) && fleetRecovery!=null && connectedGuest(sector)) {
            var leave=firstVisit.leave(dialog,lease);
            if (!leave.isEmpty()) {
                fleetRecovery.clearVisitOffer();
                send(session.remotePlayerId(),DebrisFirstVisit.LEAVE,lease,leave);
            }
        }
        if (("salSalvage".equals(option) || "coopDebrisRetry".equals(option)) && fleetRecovery!=null && connectedGuest(sector)
                && fleetRecovery.resumeDialog(player(),session.seedString(),lease,dialog,this::pullArchive,
                        firstVisit.confirmation(sector,dialog,lease,option,clock.getAsLong()))) {
            notice="正在向房主核对该场地的本人原预约。未领取的货物请在联机生涯情报中查看。";
            dialog.getOptionPanel().clearOptions();
            dialog.getOptionPanel().addOption("离开碎片场","coopDebrisCancel");
            dialog.getTextPanel().addPara(notice);
            return;
        }
        String expired=firstVisit.expired(sector,dialog,lease,option,clock.getAsLong());
        if (("salSalvage".equals(option) || !expired.isEmpty()) && fleetRecovery!=null && connectedGuest(sector)
                && fleetRecovery.canStartVisit(lease)) {
            var visit=new LinkedHashMap<String,Object>(firstVisit.start(sector,service,session,lease,dialog,clock.getAsLong()));
            if (!visit.isEmpty()) {
                if (!expired.isEmpty()) visit.put("expired",expired);
                send(session.remotePlayerId(),DebrisFirstVisit.ASK,lease,visit);
                notice=expired.isEmpty()?"正在向房主登记本次打捞并核对本人舰队，尚未扣料。":
                        "原预约已超时，正在请房主核实未扣料记录。重新登记后须再次确认。";
                dialog.getOptionPanel().clearOptions();
                dialog.getOptionPanel().addOption("离开碎片场","coopDebrisCancel");
                dialog.getTextPanel().addPara(notice);
                return;
            }
            if (!firstVisit.localReason().isEmpty()) {
                DebrisReconciliation.explain(dialog,option,firstVisit.localReason());
                return;
            }
        }
        if (debrisSalvage != null) debrisSalvage.execute(dialog, option);
        else DebrisReconciliation.explain(dialog, option, "");
    }

    boolean nearbyDistressOption(InteractionDialogAPI dialog, String option) {
        if (!(dialog.getInteractionTarget() instanceof com.fs.starfarer.api.campaign.CampaignFleetAPI fleet)) return false;
        if (host()) {
            if (!CoopNearbyDistress.reserved(fleet)) return false;
            dialog.getTextPanel().addPara("这艘船正在接收另一名玩家送来的援助。");
            return true;
        }
        if (!fleet.getMemoryWithoutUpdate().contains(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG)) return false;
        if (connectedGuest(sectors.get()) && dialog.getOptionPanel().hasOption(option)) {
            var request = CoopNearbyDistress.outgoing(dialog, sector.getPlayerFleet(), option);
            if (!request.isEmpty()) {
                send(session.remotePlayerId(), CoopNearbyDistress.REQUEST, lease, request);
                dialog.getTextPanel().addPara("等待确认原舰队的求救状态。");
                return true;
            }
        }
        dialog.getTextPanel().addPara("当前无法交付救援，请核对通讯、燃料或空余舱位。");
        return true;
    }

    void triggerDistressDecoy(com.fs.starfarer.api.campaign.SectorEntityToken site) {
        if (!connectedCareerGuest(sector)) return;
        CoopDistressDecoys.queue(sector, player(), site);
        refresh = 0;
    }

    CareerBoard.Card scavengerChart(InteractionDialogAPI dialog) {
        if (dialog == null || !connectedGuest(sectors.get())
                || !(dialog.getInteractionTarget() instanceof com.fs.starfarer.api.campaign.CampaignFleetAPI target)) return null;
        String seller = target.getMemoryWithoutUpdate().getString(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG);
        if (seller == null) return null;
        return visible.stream().filter(card -> card.id().startsWith(CoopScavengerCharts.PREFIX)
                && seller.equals(card.target()) && player().equals(card.owner()) && !card.choices().isEmpty())
                .findFirst().orElse(null);
    }

    String buyScavengerChart(InteractionDialogAPI dialog, String revision) {
        var card = scavengerChart(dialog);
        return card != null && card.revision().equals(revision)
                ? submitGuest(card, card.choices().get(0), null) : "航图报价已变化，请重新查看。";
    }

    boolean blueprintReady(SectorAPI current) {
        return blueprintLeads != null && activeLocalPlayer(current) != null;
    }

    boolean blueprintGuest() {
        return !host();
    }

    void blueprintPurchased(SharedBlueprintLeads.Quote quote, com.fs.starfarer.api.impl.campaign.missions.BlueprintIntel mission) {
        blueprintLeads.purchased(quote, mission);
    }

    void blueprintSearch(SectorAPI current, InteractionDialogAPI dialog, boolean finished) {
        if (current != sector || blueprintLeads == null) return;
        if (finished) blueprintLeads.salvaged(dialog);
        else blueprintLeads.seek(dialog);
    }

    boolean blueprintCompetitorInRange(SectorEntityToken target, float range) {
        if (!host()) return false;
        for (var peer : session.peerRegistry().snapshot()) {
            if (!peer.handshakeValidated() || !peer.seedLocked() || !Objects.equals(peer.sessionId(), session.sessionId())
                    || !connected(peer.playerId())) continue;
            var fleet = CoopGuestMirrorHandle.current(peer.playerId());
            if (fleet != null && fleet.isAlive() && !fleet.isDespawning()
                    && com.fs.starfarer.api.util.Misc.getDistanceLY(fleet, target) < range) return true;
        }
        return false;
    }

    private void blueprintRequest(Map<String, Object> request) {
        if (host()) {
            blueprintLeads.acknowledge(blueprintLeads.authority(player(), sector.getPlayerFleet(), request));
        } else if (!lease.isEmpty() && connectedCareerGuest(sector)) {
            send(session.remotePlayerId(), SharedBlueprintLeads.REQUEST, lease, request);
        }
    }

    boolean sharedGalatiaGreeting(SectorEntityToken target) {
        return sharedGalatia != null && (host()
                ? activeLocalPlayer(sector) != null && sharedGalatia.blocksAuthorityGreeting(target)
                : connectedCareerGuest(sector) && sharedGalatia.blocksGreeting(target));
    }
    String activeLocalPlayer(SectorAPI current) {
        return current == sector && active.getAsBoolean() && session.lobbyReleased()
                && (host() || connectedGuest(current)) ? player() : null;
    }

    boolean connectedCareerGuest(SectorAPI current) {
        return !host() && sector==current && connectedGuest(current) && session.lobbyReleased();
    }

    boolean blocksNativeMercPatrol(SectorAPI current) {
        return connectedCareerGuest(current) || current == sector && host() && activeLocalPlayer(current) != null
                && mercPatrolPackage != null && mercPatrolPackage.reserved();
    }
    boolean privateMissionDialog(SectorAPI current, Object mission, String option) {
        if (mission==null || current!=sector || !active.getAsBoolean() || !session.lobbyReleased()) return false;
        if(!host() && mission instanceof com.fs.starfarer.api.impl.campaign.intel.ProcurementMissionIntel old)
            return connectedGuest(current) && CareerLegacyProcurement.guestManaged(old,visible);
        if(!host() && mission instanceof com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission m
                && m.getMissionId()!=null && (m.getMissionId().equals(NexMissionWork.ENDING_OPTIONS.get(option))
                || NexMissionWork.REMNANT_FRAGMENTS.equals(m.getMissionId()) && !NexMissionWork.contactAcceptOption(option)))
            return connectedGuest(current) && assignedEndings.contains(m.getMissionId());
        return host()?(nexMissions!=null && nexMissions.managed(mission)) || (legacyProcurement!=null && legacyProcurement.locked(mission)) || (contactHulls!=null && contactHulls.locked(mission)):connectedGuest(current);
    }
    void privateRaid(SectorAPI current,String actor,coop.colony.CoopRaidOutcomeSync.Outcome result) {
        if (host() && active.getAsBoolean() && sector==current && session.lobbyReleased() && connected(actor)) {
            if(pirateProtection!=null) pirateProtection.observeRaid(actor,result);
            if(missions!=null) missions.observeRaid(actor,result);
            if(nexMissions!=null) nexMissions.raid(actor,result);
        }
    }
    void pirateProtectionBattle(SectorAPI current,String round,String actor,Map<String,CampaignFleetAPI> targets) {
        if (pirateProtection!=null && host() && sector==current && session.lobbyReleased())
            pirateProtection.observeBattle(round,actor,targets);
    }
    void settlePirateProtectionBattle(SectorAPI current,String round,String actor) {
        if (pirateProtection!=null && host() && sector==current)
            pirateProtection.settleBattle(round,actor);
    }
    void releasePirateProtectionEncounter(SectorAPI current,String encounter) {
        if (pirateProtection!=null && host() && sector==current)
            pirateProtection.releaseEncounter(encounter);
    }
    boolean blocksNativeStoryChoice(SectorAPI current, String reference) {
        return host() && active.getAsBoolean() && missions != null && missions.blocksNativeStoryChoice(current, reference);
    }

    boolean blocksNativeCelestialPatrol(SectorAPI current, CampaignFleetAPI patrol) {
        return host() && active.getAsBoolean() && missions != null && missions.blocksNativeCelestialPatrol(current, patrol);
    }
    void observeEventideOutcome(SectorAPI current,InteractionDialogAPI dialog,String option,boolean after){
        if(host()&&sector==current&&active.getAsBoolean()&&missions!=null)missions.observeEventideOutcome(dialog,option,after);
    }

    private boolean eventideGuestBound(SectorAPI current) {
        // The native modal dialog may finish while the transport is reconnecting.
        return current != null && current == sector && eventideGuest != null && service.role() == CoopConnectionRole.GUEST;
    }

    boolean acceptEventideBar(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        if (!connectedGuest(current) || lease.isEmpty()) return false;
        var invitation = NativeEventideBarInvitation.fromDialog(sector, dialog, scopes);
        var dock = CoopAcademyVipDelivery.localDock(sector);
        if (invitation == null || dock == null || !invitation.market().equals(dock.market())) return false;
        sendEventideBar(eventideGuest.queueBarInvitation(invitation));
        notice = "正在登记卡斯皮安的舞会邀请";
        return true;
    }

    private void sendEventideBar(NativeEventideBarInvitation invitation) {
        var request = new LinkedHashMap<>(invitation.wire());
        var dock = CoopAcademyVipDelivery.localDock(sector);
        if (dock != null && invitation.market().equals(dock.market())) {
            request.put("dockMarket", dock.market());
            request.put("dockMode", dock.mode());
        }
        send(session.remotePlayerId(), NativeEventideBarInvitation.REQUEST, lease, request);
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

    boolean guestKantaFavor(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, String option) {
        if (current != sector || kantaFavorGuest == null) return false;
        if ("courier".equals(option)) return kantaFavorGuest.courier(dialog);
        if ("matches".equals(option)) {
            var memory = scopes.get(com.fs.starfarer.api.campaign.rules.MemKeys.LOCAL);
            var selected = memory == null ? null : memory.getString("$option");
            return selected != null && selected.startsWith(NativeKantaFavor.COURIER_OPTION) && kantaFavorGuest.courier(dialog);
        }
        if ("pledge".equals(option)) {
            var action = kantaFavorGuest.pledge(dialog, scopes);
            if (action == null) return false;
            sendKantaFavor(action);
            return true;
        }
        if (!kantaFavorGuest.courier(dialog)) return false;
        String choice = option.startsWith(NativeKantaFavor.COURIER_OPTION)
                ? option.substring(NativeKantaFavor.COURIER_OPTION.length()) : option;
        var action = kantaFavorGuest.select(dialog, choice);
        if (action != null) sendKantaFavor(action);
        return true;
    }

    private void sendKantaFavor(NativeKantaFavor.Action action) {
        if (!connectedGuest(sector) || lease.isEmpty()) return;
        var payload = new LinkedHashMap<>(action.wire());
        if (action.choice() == NativeKantaFavor.Choice.PLEDGE) {
            var dock = CoopAcademyVipDelivery.localDock(sector);
            if (dock != null && NativeKantaFavor.DEN.equals(dock.market())) {
                payload.put("dockMarket", dock.market());
                payload.put("dockMode", dock.mode());
            }
        }
        send(session.remotePlayerId(), NativeKantaFavor.REQUEST, lease, payload);
    }

    void recordKantaFavorRaid(SectorAPI current, coop.colony.CoopRaidOutcomeSync.Outcome outcome) {
        if (current != null && current == sector && kantaFavorGuest != null) kantaFavorGuest.recordRaid(outcome);
    }

    coop.colony.CoopRaidOutcomeSync.Outcome pendingKantaFavorRaid(SectorAPI current) {
        return connectedGuest(current) && kantaFavorGuest != null ? kantaFavorGuest.pendingRaid() : null;
    }

    boolean guestPlanetkillerLead(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, String option) {
        if (!connectedGuest(current) || lease.isEmpty()) return false;
        var lead = NativePlanetkillerStart.localPatherLead(current, dialog, scopes, option);
        if (lead == null) return false;
        if (NativePlanetkillerStart.LEAD.equals(option)) return NativePlanetkillerStart.showPatherOffer(dialog);
        if (!NativePlanetkillerStart.ACCEPT.equals(option) && !NativePlanetkillerStart.LIE.equals(option)) return false;
        var outbox = planetkillerLeadOutbox();
        outbox.putIfAbsent("lead", json(lead.wire()));
        sendPlanetkillerLead(outbox.get("lead"));
        dialog.getOptionPanel().clearOptions();
        dialog.getTextPanel().addPara("正在登记你与左径指挥官的约定。");
        dialog.getOptionPanel().addOption("结束通讯", "cutCommLinkNoText");
        return true;
    }

    private Map<String, String> planetkillerLeadOutbox() {
        return CareerBoard.table(sector.getPersistentData(), "planetkillerLeadOutbox." + CareerBoard.hash(saveScope));
    }

    private void sendPlanetkillerLead(String stored) {
        send(session.remotePlayerId(), NativePlanetkillerStart.REQUEST, lease, CoopJson.parseObject(stored));
    }

    boolean acceptGuestPilgrimage(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        if (!connectedGuest(current) || lease.isEmpty()) return false;
        var intro = NativePilgrimageStart.fromDialog(current, dialog, scopes);
        if (intro == null) return false;
        var outbox = pilgrimageOutbox();
        outbox.putIfAbsent("introduction", json(intro.wire()));
        send(session.remotePlayerId(), NativePilgrimageStart.REQUEST, lease, CoopJson.parseObject(outbox.get("introduction")));
        dialog.getTextPanel().addPara("坐标已接收，正在登记朝圣行程。");
        dialog.getOptionPanel().clearOptions();
        dialog.getOptionPanel().addOption("向修道者道别", "lpp_hookCurateSeeya");
        return true;
    }

    private Map<String, String> pilgrimageOutbox() {
        return CareerBoard.table(sector.getPersistentData(), "pilgrimageOutbox." + CareerBoard.hash(saveScope));
    }

    void sendGuestPilgrimageScene(SectorAPI current, InteractionDialogAPI dialog) {
        var ui = current.getCampaignUI();
        if (!connectedGuest(current) || lease.isEmpty() || dialog == null || ui == null || ui.getCurrentInteractionDialog() != dialog) return;
        send(session.remotePlayerId(), "SYNC", lease, received.nextRequest());
    }

    boolean guestJaspisSelection(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        if (!connectedGuest(current) || lease.isEmpty()) return false;
        var request = NativeKnightStart.fromDialog(current, dialog, scopes);
        if (request == null) return false;
        var outbox = knightOutbox();
        String step = request.step().name();
        outbox.putIfAbsent(step, json(request.wire()));
        send(session.remotePlayerId(), NativeKnightStart.REQUEST, lease, CoopJson.parseObject(outbox.get(step)));
        dialog.getTextPanel().addPara(request.step() == NativeKnightStart.Step.AUDIENCE
                ? "正在登记雅斯皮斯的通讯号。" : "正在登记雅斯皮斯的委托。");
        if (request.step() == NativeKnightStart.Step.COMMISSION) {
            dialog.getOptionPanel().clearOptions();
            dialog.getOptionPanel().addOption("结束通话", "cutCommLink");
        }
        return true;
    }

    private Map<String, String> knightOutbox() {
        return CareerBoard.table(sector.getPersistentData(), "jaspisOutbox." + CareerBoard.hash(saveScope));
    }

    boolean reservedJaspisSelection(SectorAPI current, String option) {
        return sector == current && host() && active.getAsBoolean() && NativeKnightStart.blocksHost(sector, option);
    }

    boolean acceptGuestVolturnPassage(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        if (!connectedGuest(current) || lease.isEmpty()) return false;
        var passage = VolturnStart.fromDialog(current, dialog, scopes);
        if (passage == null) return false;
        var outbox = volturnOutbox();
        outbox.putIfAbsent("passage", json(passage.wire()));
        VolturnStart.discardPreview(current);
        send(session.remotePlayerId(), VolturnStart.REQUEST, lease, CoopJson.parseObject(outbox.get("passage")));
        dialog.getTextPanel().addPara("正在登记本人前往伏尔图恩的乘客。");
        dialog.getOptionPanel().clearOptions();
        dialog.getOptionPanel().addOption("返回酒馆", "anh_cantinaReturn");
        return true;
    }

    private Map<String, String> volturnOutbox() {
        return CareerBoard.table(sector.getPersistentData(), "asharuPassageOutbox." + CareerBoard.hash(saveScope));
    }

    boolean acceptGuestUsurpers(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        if (!connectedGuest(current) || lease.isEmpty()) return false;
        var proposal = UsurpersOpening.fromDialog(current, dialog, scopes);
        if (proposal == null) return false;
        var outbox = usurpersOutbox();
        outbox.putIfAbsent("proposal", json(proposal.wire()));
        send(session.remotePlayerId(), UsurpersOpening.REQUEST, lease, CoopJson.parseObject(outbox.get("proposal")));
        dialog.getTextPanel().addPara("正在登记本人收到的拉姆会面坐标。");
        return true;
    }

    private Map<String, String> usurpersOutbox() {
        return CareerBoard.table(sector.getPersistentData(), "ramProposalOutbox." + CareerBoard.hash(saveScope));
    }

    boolean guestCaptiveOpening(SectorAPI current, InteractionDialogAPI dialog, Map<String,MemoryAPI> scopes) {
        if (!connectedGuest(current) || lease.isEmpty() || !NexInvasionReceipts.enabled(sector)) return false;
        var decision = NexCaptiveOpening.fromDialog(current,dialog,scopes);
        if (decision == null) return false;
        var outbox = captiveOpeningOutbox();
        String saved = outbox.putIfAbsent("decision",json(decision.wire()));
        send(session.remotePlayerId(),"SYNC",lease,received.nextRequest());
        send(session.remotePlayerId(),NexCaptiveOpening.REQUEST,lease,saved == null ? decision.wire() : CoopJson.parseObject(saved));
        dialog.getTextPanel().addPara("已提交对异响的答复。回执会显示在联机生涯情报。");
        return true;
    }

    private Map<String,String> captiveOpeningOutbox() {
        return CareerBoard.table(sector.getPersistentData(),"captiveOpeningOutbox." + CareerBoard.hash(saveScope));
    }

    boolean rememberFalseIdolsCall(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        return connectedGuest(current) && FalseIdolsOpening.rememberCall(sector, dialog, scopes);
    }

    boolean guestFalseIdolsDecision(SectorAPI current, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        if (!connectedGuest(current) || lease.isEmpty()) return false;
        var decision = FalseIdolsOpening.fromDialog(current, dialog, scopes);
        if (decision == null) return false;
        var outbox = falseIdolsOutbox();
        String saved = outbox.putIfAbsent("decision", json(decision.wire()));
        send(session.remotePlayerId(), "SYNC", lease, received.nextRequest());
        send(session.remotePlayerId(), FalseIdolsOpening.REQUEST, lease, saved == null ? decision.wire() : CoopJson.parseObject(saved));
        dialog.getTextPanel().addPara(decision.step() == FalseIdolsOpening.Step.ACCEPT
                ? "正在登记博恩纽的委托。" : "正在登记延期赴基列会面。");
        dialog.getOptionPanel().clearOptions();
        dialog.getOptionPanel().addOption("结束通讯", "cutCommLink");
        return true;
    }

    private Map<String, String> falseIdolsOutbox() {
        return CareerBoard.table(sector.getPersistentData(), "falseIdolsOutbox." + CareerBoard.hash(saveScope));
    }

    boolean reservedFalseIdolsOffer(SectorAPI current, String option) {
        return sector == current && host() && active.getAsBoolean() && FalseIdolsOpening.blocksHost(sector, option);
    }

    SectorEntityToken guestMagecDestination(SectorAPI current, SectorEntityToken source) {
        return connectedGuest(current) ? magecPassage.guestDestination(source) : null;
    }

    boolean guestMagecScan(SectorAPI current, SectorEntityToken source, boolean request) {
        if (!connectedGuest(current)) return false;
        var permit = magecPassage.guestScanRequest(source);
        if (permit == null) return false;
        if (request) send(session.remotePlayerId(), AcademyMagecPassage.SCAN, lease, permit.wire());
        return true;
    }

    void recordMagecDeparture(SectorAPI current, SectorEntityToken source, SectorEntityToken destination) {
        if (sector == current && magecPassage != null) magecPassage.departed(source, destination);
    }
    public List<CareerBoard.Card> cards() {
        if (sector == null || transfers == null) return visible;
        var wreckLoot = WreckLootReceipts.cards(sector, transfers, player());
        var salvageBalance=CareerAssetCheckpoint.creditCard(sector.getPersistentData(),player());
        var rows = new ArrayList<>(visible);
        var favor = kantaFavorGuest == null ? null : kantaFavorGuest.card();
        if (favor != null) rows.add(favor);
        if(coop.save.CoopDebrisCargo.localHold(sector.getPersistentData()))
            rows.removeIf(c->DebrisReturnTransfer.SLOT.equals(c.id()));
        rows.addAll(DebrisEvidence.cards(sector.getPersistentData(),player(),host()));
        rows.addAll(wreckLoot);
        rows.addAll(CareerAssetCheckpoint.commodityCards(sector.getPersistentData(),player()));
        rows.addAll(CareerAssetCheckpoint.creditReviews(sector.getPersistentData(),player()));
        var originalLocker=NativePlanetkillerOwnership.storageCard(sector,player());
        if (originalLocker!=null) rows.add(originalLocker);
        if (salvageBalance!=null) rows.add(salvageBalance);
        if (host() || lease.isEmpty()) return List.copyOf(rows);
        var localReceipts = CoopGuestRemnantBounty.cards(sector.getPersistentData(), session.remotePlayerId(), player());
        var cancel=planetkillerCancellationCard();
        if (cancel!=null) rows.add(cancel);
        var archive = fleetRecovery == null ? null : fleetRecovery.local(player(), session.seedString());
        rows.addAll(localReceipts);
        if (archive != null) rows.add(archive);
        return List.copyOf(rows);
    }

    private CareerBoard.Card planetkillerCancellationCard() {
        var pending=planetkillerUse.pendingCancellation(player());
        String award=pending==null?transfers.readyRecoveredPlanetkiller(player(),sector.getPlayerFleet()):pending.award();
        if (award==null || !executorTruce.canCancel(player(),award)) return null;
        return CareerBoard.Card.of(NativePlanetkillerUse.CANCEL_CARD,5,"行星杀手交付预约",
                pending==null?"原件仍由你持有。撤回尚未执行的预约后，可另选原版交付对象。":"房主正在核对原件及本次交付是否执行。",
                player(),award,pending==null?"本人持有":"等待房主核对",
                pending==null?award:pending.request(),pending==null
                        ?List.of(new CareerBoard.Choice("CANCEL_RESERVATION","撤回未执行的交付预约")):List.of());
    }

    List<CareerBoard.Card> flockRefugeCards(String actor) {
        return host() ? flockRefuge.cards(actor) : cards().stream().filter(card -> StrayFlockRefuge.CARD.equals(card.id())).toList();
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

    public void releaseMining() {
        if(nexMining!=null)nexMining.release();
    }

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
        autosaveObservation.detach();
        releaseMining();
        if (personalMilestones!=null) personalMilestones.detach();
        if (patherTithes!=null) patherTithes.releaseMirror();
        if(surveys!=null)surveys.release();
        if (guestGates != null) guestGates.reset();
        if (groundDeployment != null) groundDeployment.release();
        if (sharedGalatia != null) sharedGalatia.restoreScript();
        if (automaticAllianceBallots != null) automaticAllianceBallots.release();
        if (allianceVoteReceipts != null) allianceVoteReceipts.release();
        if (nexMissions != null) nexMissions.release();
        if (guestInvasions != null) guestInvasions.release();
        if (missions != null) missions.releaseBountyOffers();
    }

    private void bindCampaign(SectorAPI current, Map<String, Object> data, String campaign, String authority, String scope) {
        transfers = new CareerTransfers(data, scope);
        patherTithes = new CrisisPatherTithe(current,authority,transfers);
        coreGovernors = new CareerCoreGovernors(current, authority, transfers, this::verifiedVipDock);
        slipsurges = new CareerSlipsurges(current, player());
        topography = new CareerTopography(current);
        rumors = new CareerBaseRumors(current,authority,transfers);
        surveys = new CareerPlanetSurveys(current,authority,scope);
        if(!host())surveys.listen();
        debrisJoined.clear();
        firstVisit.reset();
        fleetRecovery = new CareerFleetRecovery(current, campaign, scope, clock);
        nexMining=CareerNexMining.load(current,scope);
        eventideGuest = host() ? null : new NativeEventideGuest(current, scope);
        kantaParleyHost = host() ? new NativeKantaParley.Host(current) : null;
        kantaParleyGuest = host() ? null : new NativeKantaParley.Guest(current, scope);
        kantaFavorHost = host() ? new NativeKantaFavor.Host(current, transfers, this::verifiedVipDock) : null;
        kantaFavorGuest = host() ? null : new NativeKantaFavor.Guest(current, player(), scope);
        magecPassage = new AcademyMagecPassage(current, authority, scope);
        janusAccess = new JanusGateAccess(current);
        diktatTerminalLeases.clear();
        patrolReadbackLeases.clear();
        localPatrolRound = null;
        diktatHost = host() && !campaign.isBlank() ? new NativeDiktatSurrender(current, campaign, authority,
                target -> diktatBattleHeld.test(target), (owner, member) -> diktatHullPresence.apply(owner, member)) : null;
        diktatGuest = !host() && !campaign.isBlank() ? new NativeDiktatSurrenderGuest(current, campaign, authority, player(), diktatRecipients) : null;
        executorTruce = new NativeExecutorTruce(current, transfers, scope);
        planetkillerUse=new NativePlanetkillerUse(current,transfers);
        planetkillerWitnesses.clear();
        pending = CareerBoard.table(data, "outbox." + CareerBoard.hash(scope));
        sector = current;
        debrisSalvage = new DebrisReconciliation(current, player(), clock);
        nearbyDistress = new CoopNearbyDistress(current, transfers);
        blueprintLeads = new SharedBlueprintLeads(current, player(), host(), transfers, this::blueprintRequest);
        sharedGalatia = new SharedGalatiaTutorial(current, authority, transfers);
        personalMilestones=NexInvasionReceipts.enabled(current)?new NexMilestoneEconomy(current,player(),host()):null;
        guestGates = new CoopGuestGateTransit(current, clock, trip -> {
            if (connectedGuest(current) && !lease.isEmpty())
                send(session.remotePlayerId(), CareerGateMessages.TRANSIT, lease, trip.wire());
        }, campaign.isBlank() ? "" : scope, coop.net.CoopNetStartupConfig.fromSystemProperties().reconnectGraceMillis());
        gateMessages = new CareerGateMessages(guestGates, CoopGuestMirrorHandle::current, clock);
        saveScope = "";
        lease = "";
        scanAt = 0;
        if (host()) bindHostServices(current, data, scope);
        saveScope = scope; // Only expose a completed bind. A partial bind is retried.
    }

    private void bindHostServices(SectorAPI current, Map<String, Object> data, String scope) {
        patherPlanetkiller = new NativePatherPlanetkiller(current, transfers, scope);
        entitlements = new CareerEntitlements(data, transfers, new NativeJanusConclusion(sector));
        orders=new CareerOrders(sector.getPersistentData(),transfers);
        shuntRepairs = new HypershuntRepairs(sector, transfers, actor -> actor.equals(player()) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(actor));
        crisis=new CrisisActions(sector,transfers);
        knightsHandover = new CrisisColonyHandover(sector, player(), transfers);
        flockRefuge = new StrayFlockRefuge(sector, player(), actor -> actor.equals(player())
                ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(actor), this::verifiedVipDock);
        mercenaryContract = new CareerMercenaryContract(sector, player(), transfers);
        groundDeployment = new NexGroundDeployment(sector, player(), transfers);
        pirateRecon = new NexPirateRecon(sector, player(), transfers);
        inspections = new InspectionOrders(sector, player(), this::productionParticipants);
        inspectionBribes = new InspectionBribes(sector, inspections, transfers);
        legacyProcurement = new CareerLegacyProcurement(sector,player(),transfers,this::verifiedVipDock);
        legacyPaidProduction = new LegacyPaidProduction(sector, player(), transfers, this::productionParticipants);
        dwellerTransfers = new DwellerSpecimenTransfers(data, transfers, this::productionParticipants, this::connected);
        scavengerCharts = new CoopScavengerCharts(sector, player(), transfers);
        gateHauler = new CareerGateHauler(sector, player(), transfers);
        facilityConstruction = new CareerFacilityConstruction(sector,transfers,owner -> owner.equals(player())
                ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(owner));
        legacyLockers = new LegacyLockerClaims(sector, RoomStoryUnlocks.campaign(data), player(), transfers, this::verifiedVipDock);
        colonyAccords = new CareerColonyAccords(sector,player(),this::verifiedVipDock,transfers);
        pirateProtection = new CrisisPirateProtection(sector,player(),transfers);
        boolean nexD = NexInvasionReceipts.enabled(sector);
        mercPatrolPackage = nexD ? new NexMercPatrolPackage(sector,transfers,actor -> actor.equals(player())
                ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(actor),this::verifiedVipDock) : null;
        personalOutposts = nexD ? new NexPersonalOutposts(sector,player(),transfers) : null;
        personalDebt = nexD ? new NexPersonalDebt(sector,player(),transfers) : null;
        personalVictory = nexD ? new NexPersonalVictory(sector,player(),() -> productionParticipants().keySet()) : null;
        wormholeAnchors = new CareerWormholeAnchors(sector,player(),transfers);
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
        contactHulls=new CareerContactHulls(sector,player(),orders,transfers,this::verifiedVipDock,this::productionParticipants);
        yard=new NativeCareerYard(sector, player(), orders, this::productionParticipants);
        yard.attach(contactHulls);
        investments = new NativeIndustryInvestments(sector, player(), transfers);
        strategicFleets = new NexStrategicFleets(sector, player());
        guestStrategicFleets = new NexGuestStrategicFleets(sector, player(), transfers);
        dispatches = new NexPersonalDispatches(sector, player(), transfers);
        missions=new NativeCareerMissions(sector, session.localPlayerId(), this::connected, clock,
                ()->coop.net.CoopNetStartupConfig.fromSystemProperties().reconnectGraceMillis(), transfers, entitlements,
                this::verifiedVipDock, this::verifiedSneakDock);
        agentOrders = NexAgentOrders.load(sector,player(),transfers);
        personalSpecialForces = NexPersonalSpecialForcesOrders.load(sector, player(), transfers, this::verifiedVipDock);
        guestInvasions = new NexGuestInvasions(sector, player(), transfers);
        groundDeployment.attachSponsoredInvasions(guestInvasions);
        invasionReceipts = new NexInvasionReceipts(sector, player());
        oddityDiscovery = new NativeOddityDiscovery(sector,player(),missions::registerOddityDiscovery,this::verifiedVipDock);
        nexMissions = NexMissionWork.load(sector, player(), transfers, this::verifiedVipDock, this::productionParticipants, guestInvasions,
                this::connected, clock, () -> coop.net.CoopNetStartupConfig.fromSystemProperties().reconnectGraceMillis());
        cardCommands = bindCardCommands();
        board=new CareerBoard(sector.getPersistentData(),new CareerBoard.Actions(){
            public List<CareerBoard.Card> view(String owner){missions.scan();return capture(owner);}
            public String execute(String owner,CareerBoard.Card card,String choice){return run(owner,card,choice);}
        });
    }

    private void renewLease(String next) {
        autosaveObservation.detach();
        spySatelliteSequence=Long.MIN_VALUE;
        if(!host())SpySatMissionSites.clear(sector);
        fleetRecovery.reset();
        firstVisit.reset();
        custodyParts.clear();
        if (patherTithes!=null) patherTithes.releaseMirror();
        commissionContact.clear();
        guestGates.reset();
        magecPassage.clearGrant();
        janusAccess.resetOffer();
        if (!host()) PersonalCommissions.awaitSnapshot(sector);
        if (missions != null) missions.releaseBountyOffers();
        if (strategicFleets != null) strategicFleets.clearOffers();
        if (guestStrategicFleets != null) guestStrategicFleets.clearOffers();
        if (guestInvasions != null) guestInvasions.clearOffers();
        if (dispatches != null) dispatches.clearOffers();
        if (investments != null) investments.clearOffers();
        pendingAnnounced = false;
        recoveryAnnounced = false;
        previousPoll = null;
        pollDue = false;
        lease = next;
        visible = List.of();
        assignedEndings = List.of();
        received.invalidate();
        refresh = 0;
        published.clear();
        vipDocks.clear();
        requestedPather = allowedPather = null;
        requestedDelivery=allowedDelivery=null;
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
        rows.addAll(blueprintLeads.cards(owner));
        if (!owner.equals(player())) rows.addAll(fleetRecovery.hostCards(owner,session.seedString()));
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
        if (personalSpecialForces != null) rows.addAll(personalSpecialForces.cards(owner));
        var opening = sharedGalatia.card(owner);
        if (opening != null) rows.add(opening);
        rows.addAll(dispatches.cards(owner));
        if (agentOrders!=null) rows.addAll(agentOrders.cards(owner));
        if (nexMissions != null) rows.addAll(nexMissions.cards(owner));
        rows.addAll(coreGovernors.cards(owner));
        rows.addAll(surveys.cards(owner));
        rows.addAll(rumors.cards(owner));
        rows.addAll(shuntRepairs.cards(owner));
        rows.addAll(legacyProcurement.cards(owner));
        rows.addAll(legacyPaidProduction.cards(owner, missions.activeIntel()));
        rows.addAll(dwellerTransfers.cards(owner));
        rows.addAll(scavengerCharts.cards(owner));
        rows.addAll(gateHauler.cards(owner));
        rows.addAll(facilityConstruction.cards(owner));
        rows.addAll(legacyLockers.cards(owner));
        rows.addAll(contactHulls.cards(owner));
        rows.addAll(invasionReceipts.cards(owner));
        rows.addAll(entitlements.cards(owner));
        rows.addAll(crisis.cards(missions.activeIntel()));
        rows.addAll(knightsHandover.cards(owner));
        rows.addAll(flockRefuge.cards(owner));
        var actor = owner.equals(player()) ? sector.getPlayerFleet() : coop.fleet.CoopGuestMirrorHandle.current(owner);
        rows.addAll(CrisisInterceptions.cards(sector, actor, owner, missions.activeIntel()));
        rows.addAll(NativeZigguratPatrolChoice.cards(sector, owner, actor, diktatHost));
        if (diktatHost != null) rows.addAll(diktatHost.cards(owner));
        rows.addAll(groundDeployment.cards(owner, missions.activeIntel()));
        rows.addAll(pirateRecon.cards(owner));
        rows.addAll(inspections.cards(owner, missions.activeIntel()));
        rows.addAll(inspectionBribes.cards(owner,missions.activeIntel()));
        rows.addAll(tradePartnership.cards(owner));
        rows.addAll(mercenaryContract.cards(owner));
        rows.addAll(colonyAccords.cards(owner));
        rows.addAll(patherTithes.cards(owner));
        rows.addAll(pirateProtection.cards(owner));
        if (personalOutposts != null) rows.addAll(personalOutposts.cards(owner));
        if (personalDebt != null) rows.addAll(personalDebt.cards(owner));
        if (personalVictory != null) rows.addAll(personalVictory.cards(owner));
        if (mercPatrolPackage != null) rows.addAll(mercPatrolPackage.cards(owner));
        rows.addAll(wormholeAnchors.cards(owner));
        rows.addAll(oddityDiscovery.cards(owner));
        rows.addAll(allianceBallots.cards(owner));
        if (automaticAllianceBallots != null) rows.addAll(automaticAllianceBallots.cards(owner));
        rows.addAll(allianceVoteReceipts.cards(owner));
        rows.addAll(yard.cards(owner));rows.addAll(commissions.cards(owner));
        rows.addAll(investments.cards(owner));
        rows.sort(Comparator.comparingInt(CareerBoard.Card::group).thenComparing(CareerBoard.Card::id));
        return List.copyOf(rows);
    }
    private String run(String owner,CareerBoard.Card card,String choice){
        if (NativeJanusConclusion.isConclusion(card, choice) && !missions.atAcademy(owner))
            return "请由获授权的舰队在银河学院完成拜尔德会谈";
        if (card.id().startsWith(CareerCoreGovernors.PREFIX)) return coreGovernors.execute(owner,card,choice);
        if(card.id().startsWith(CareerContactHulls.PREFIX))return contactHulls.execute(owner,card,choice);
        if(card.id().startsWith(CareerLegacyProcurement.PREFIX))return legacyProcurement.execute(owner,card,choice);
        if (card.id().startsWith(LegacyPaidProduction.PREFIX))
            return legacyPaidProduction.execute(owner, card, choice, missions.activeIntel());
        if (card.id().startsWith(DwellerSpecimenTransfers.PREFIX)) return dwellerTransfers.execute(owner, card, choice);
        if (card.id().startsWith(CoopScavengerCharts.PREFIX)) return scavengerCharts.execute(owner, card, choice);
        if (card.id().startsWith(CareerGateHauler.PREFIX)) return gateHauler.execute(owner, card, choice);
        if (card.id().startsWith(CareerFacilityConstruction.PREFIX)) return facilityConstruction.execute(owner,card,choice);
        if (card.id().startsWith(LegacyLockerClaims.PREFIX)) return legacyLockers.execute(owner, card, choice);
        if (card.id().startsWith(PersonalCommissions.SALARY)) return commissions.recheckSalary(owner,card,choice);
        if(card.id().startsWith(CareerPlanetSurveys.PREFIX))return surveys.take(owner,card,choice);
        if (card.id().startsWith(CareerColonyAccords.PREFIX))return colonyAccords.execute(owner,card,choice);
        if (card.id().startsWith(CrisisColonyHandover.PREFIX)) return knightsHandover.execute(owner,card,choice);
        if (StrayFlockRefuge.CARD.equals(card.id())) return flockRefuge.execute(owner, card, choice);
        if (mercPatrolPackage != null && NexMercPatrolPackage.CARD.equals(card.id())) return mercPatrolPackage.execute(owner,card,choice);
        if (nexMissions != null && card.id().startsWith(NexMissionWork.PREFIX)) return nexMissions.execute(owner,card,choice);
        if (agentOrders!=null && card.id().startsWith(NexAgentOrders.PREFIX)) return agentOrders.execute(owner,card,choice);
        String protectedArchive = fleetRecovery.protect(owner, card, choice, session.seedString());
        if (protectedArchive != null) return protectedArchive;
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
                new CareerCardCommands.Route(CareerMercenaryContract.PREFIX, mercenaryContract::execute),
                new CareerCardCommands.Route(CrisisPatherTithe.PREFIX, patherTithes::execute),
                new CareerCardCommands.Route(CrisisPirateProtection.PREFIX,pirateProtection::execute),
                new CareerCardCommands.Route(CareerWormholeAnchors.PREFIX,wormholeAnchors::execute),
                new CareerCardCommands.Route(id->NativeOddityDiscovery.CARD.equals(id) || NativeOddityDiscovery.INVITATION_CARD.equals(id),oddityDiscovery::execute),
                new CareerCardCommands.Route(id -> personalDebt != null && NexPersonalDebt.CARD.equals(id),
                        (owner,card,choice) -> personalDebt.execute(owner,card,choice)),
                new CareerCardCommands.Route(id -> personalOutposts != null && id.startsWith(NexPersonalOutposts.PREFIX),
                        (owner,card,choice) -> personalOutposts.execute(owner,card,choice)),
                new CareerCardCommands.Route(CrisisTradePartnership.PREFIX, (owner, card, choice) -> tradePartnership.execute(owner, card.id(), choice)),
                new CareerCardCommands.Route(NexGuestStrategicFleets.PREFIX, guestStrategicFleets::execute),
                new CareerCardCommands.Route(NexStrategicFleets.PREFIX, strategicFleets::execute),
                new CareerCardCommands.Route(NexPersonalDispatches.PREFIX, dispatches::execute),
                new CareerCardCommands.Route(NexGuestInvasions.PREFIX, guestInvasions::execute),
                new CareerCardCommands.Route(id -> personalSpecialForces != null && id.startsWith(NexPersonalSpecialForcesOrders.PREFIX),
                        (owner, card, choice) -> personalSpecialForces.execute(owner, card, choice)),
                new CareerCardCommands.Route(id -> SharedGalatiaTutorial.CARD.equals(id), sharedGalatia::execute),
                new CareerCardCommands.Route(NexAllianceBallots.CARD_PREFIX, allianceBallots::act),
                new CareerCardCommands.Route(id -> automaticAllianceBallots != null && id.startsWith(NexAutomaticAllianceBallots.PREFIX),
                        (owner, card, choice) -> automaticAllianceBallots.act(owner, card, choice)),
                new CareerCardCommands.Route(CareerEntitlements.CARD_PREFIX, entitlements::execute),
                new CareerCardCommands.Route(InspectionBribes.CARD_PREFIX, (owner, card, choice) -> {
                    String id = card.id().substring(InspectionBribes.CARD_PREFIX.length());
                    return "RECHECK".equals(choice) ? inspectionBribes.recheck(id,owner,missions.activeIntel().get(id))
                            : inspectionBribes.request(id, owner, missions.activeIntel().get(id));
                }),
                new CareerCardCommands.Route(InspectionOrders.CARD_PREFIX, (owner, card, choice) -> {
                    String id = card.id().substring(InspectionOrders.CARD_PREFIX.length());
                    return inspections.act(id, owner, choice, missions.activeIntel().get(id));
                }),
                new CareerCardCommands.Route(NexPirateRecon.PREFIX, pirateRecon::execute),
                new CareerCardCommands.Route(NexGroundDeployment.CARD_PREFIX, (owner, card, choice) ->
                        groundDeployment.execute(owner, card, choice, missions.activeIntel())),
                new CareerCardCommands.Route(CareerBaseRumors.PREFIX,rumors::execute),
                new CareerCardCommands.Route(HypershuntRepairs.PREFIX, shuntRepairs::execute),
                new CareerCardCommands.Route("crisis.", (owner, card, choice) -> {
                    String id = card.id().substring(7);
                    return crisis.request(owner, id, (com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel) missions.activeIntel().get(id), choice);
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
        if (dispatches != null) dispatches.clearOffers();
        if (investments != null) investments.clearOffers();
        if (sector != null && !visible.isEmpty() && !host()) AcademyGateBlockadeCombat.project(sector, player(), List.of());
        if (sector!=null && !host()) SpySatMissionSites.clear(sector);
        visible = List.of();
        assignedEndings = List.of();
        published.clear();
        planetkillerWitnesses.clear();
        vipDocks.clear();
        requestedPather = allowedPather = null;
        requestedDelivery=allowedDelivery=null;
        announcedZigguratHails.clear();
        requestedExecutorTruce = allowedExecutorTruce = null;
        interception = null;
        received.invalidate();
        lease = "";
        refresh = 0;
    }

    private String previousPoll;
    private boolean pollDue;

    public void tick() { tick(false); }

    public void tick(boolean guestSaving) {
        try {
            if (!bind()) {
                if (!lease.isEmpty()) clearInactive();
                return;
            }
            long now = clock.getAsLong();
            autosaveObservation.tick(sector,now,guestSaving);
            if (!host() && connectedGuest(sector)){
                fleetRecovery.retry(this::pullArchive);
            }
            if(miningReady())nexMining.observeLocal(player(),!host());
            else if(nexMining!=null)nexMining.release();
            driveInterception(now);
            if (host() && session.lobbyReleased()) observeGuestGates(now);
            if (now < refresh) {
                if (pollDue && !guestSaving && !host() && service.isPeerConnected(session.remotePlayerId())) {
                    coop.presence.Flight.log("CAREER","CAREER_TICK","BEFORE","INFO","RESUMED","","","","","timeMs",now,"deadlineMs",refresh,"held",guestSaving);
                    send(session.remotePlayerId(),"SYNC",lease,received.nextRequest(),false,CoopAutosaveObservation.Origin.RESUMED);
                }
                return;
            }
            boolean scheduled = refresh != 0;
            autosaveObservation.scheduled=scheduled;
            long priorRefresh=refresh;
            refresh = now + 1500;
            if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","CAREER_TICK","BEFORE","INFO",scheduled?"PERIODIC":"FIRST_OR_FORCED","","","","","previous",priorRefresh,"timeMs",now,"deadlineMs",refresh,"held",guestSaving,"pending",pollDue);
            DebrisTransmitter.observe(sector,"CAREER_TICK");
            refreshCareerBoard(now, scheduled && guestSaving);
        } catch (RuntimeException | LinkageError ex) {
            notice = "生涯同步等待恢复";
            CoopLog.warn(getClass(), "Career refresh failed", ex);
        } finally {
            autosaveObservation.endTick();
        }
    }

    private void refreshCareerBoard(long now, boolean deferPoll) {
        if (!host() && connectedGuest(sector)) {
            AcademyGateBlockadeCombat.project(sector, player(), visible);
            RoomStoryUnlocks.restoreEarned(sector);
        }
        if (personalMilestones!=null && session.lobbyReleased()) {
            personalMilestones.attach();
            coop.save.NexMercenaryArchive.resolveStorage(sector,player());
            NexPersonalShipSale.advance(sector,player());
        }
        if (commissionContact.waiting()) {
            String contactNotice = commissionContact.advance(sector, player(), visible, now, this::submitGuest);
            if (contactNotice != null) notice = contactNotice;
        }
        var intel = CoopCareerIntel.attach(sector, this);
        if (host()) {
            advanceHost(now);
        } else {
            if (!service.isPeerConnected(session.remotePlayerId())) return;
            synchronizeGuest(now, deferPoll);
            if (intel != null) announceGuestFollowups(intel);
        }
        reconcilePendingIntel(intel);
    }

    private void advanceHost(long now) {
        firstVisit.orders.tick(sector.getPersistentData(),now);
        if (session.lobbyReleased() && localVisit.pending(sector)) notice=localVisit.recover(sector,session);
        if (session.lobbyReleased()) {
            SharedWreckSalvage.reconcileAuthority(sector, player(), now);
            SharedWreckSalvage.flush(sector,player(),this::wreckOperation);
            debrisSalvage.reconcileAuthority();
            debrisSalvage.flush();
            blueprintLeads.advance();
            nearbyDistress.advance();
        }
        if (session.lobbyReleased()) sharedGalatia.advance();
        if (session.lobbyReleased()) kantaFavorHost.advance();
        if (session.lobbyReleased() && personalSpecialForces != null) personalSpecialForces.advance();
        commissions.payroll();
        investments.advance();
        shuntRepairs.advance();
        if (session.lobbyReleased()) facilityConstruction.advance();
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
        knightsHandover.advance();
        groundDeployment.advance();
        pirateRecon.advance();
        guestInvasions.advance();
        dispatches.advance();
        if (agentOrders!=null) agentOrders.advance();
        if (nexMissions != null) nexMissions.advance();
        coreGovernors.advance();
        guestStrategicFleets.advance();
        inspections.advance(missions.activeIntel());
        inspectionBribes.advance(missions.activeIntel());
        tradePartnership.advance();
        mercenaryContract.advance();
        patherTithes.advance();
        pirateProtection.advance();
        if (personalOutposts != null) personalOutposts.advance();
        if (personalDebt != null) personalDebt.advance();
        if (personalVictory != null) personalVictory.advance(now);
        if (mercPatrolPackage != null) mercPatrolPackage.advance();
        wormholeAnchors.advance();
        flockRefuge.advance();
        oddityDiscovery.advance();
        PersonalSecurityCode.refresh(sector, player(), true);
        colonyAccords.recover();contactHulls.advance();legacyProcurement.advance();rumors.advance();
        legacyPaidProduction.advance();
        legacyLockers.advance();
        dwellerTransfers.advance();
        scavengerCharts.advance(topography);
        gateHauler.advance();
        allianceBallots.advance();
        if (automaticAllianceBallots != null) automaticAllianceBallots.advance();
        allianceVoteReceipts.advance();
        CareerAssetCheckpoint.payCarry(sector.getPersistentData(),player(),sector.getPlayerFleet());
        visible=capture(player());
        if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","LOCAL_LIST","CHANGE","INFO","HOST_CAPTURE","","","","","count",visible.size());
        for(var effect:transfers.pending(player()))transfers.acknowledge(player(),effect.id(),transfers.apply(player(),effect,sector.getPlayerFleet()));
    }

    private void synchronizeGuest(long now, boolean deferPoll) {
        if (connectedCareerGuest(sector)) {
            PersonalSecurityCode.refresh(sector,player(),false);
            var patrols = CareerBoard.table(sector.getPersistentData(),"mercenaryPatrolPending."+CareerBoard.hash(player()));
            for (String id : patrols.keySet().stream().limit(8).toList()) {
                String row = patrols.remove(id);
                patrols.put(id,row);
                send(session.remotePlayerId(),GuestMercenaryPatrolReport.REPORT,lease,CoopJson.parseObject(row));
            }
            CoopDistressDecoys.flush(sector, player(), request -> send(session.remotePlayerId(), CoopDistressDecoys.TRIGGER, lease, request));
            SharedWreckSalvage.flush(sector,player(),this::wreckOperation);
            debrisSalvage.flush();
            blueprintLeads.advance();
            if (NexInvasionReceipts.enabled(sector)) for (var proof : NexPersonalFleetCustody.proofs(sector, player()))
                send(session.remotePlayerId(), NexPersonalFleetCustody.PROOF, lease, proof);
        }
        if(session.lobbyReleased() && connectedGuest(sector))surveys.listen();
        CoopGuestRemnantBounty.reconcilePayouts(sector.getPersistentData(), session.remotePlayerId(), player());
        if (eventideGuest.install()) notice = "原版舞会邀请已就绪。重新停靠事件湖可打开邀请";
        guestGates.retryLocal(now);
        kantaParleyGuest.install();
        kantaFavorGuest.install();
        var favorAction = kantaFavorGuest.pending();
        if (favorAction != null) sendKantaFavor(favorAction);
        var patherLead = planetkillerLeadOutbox().get("lead");
        if (patherLead != null) sendPlanetkillerLead(patherLead);
        var curate = pilgrimageOutbox().get("introduction");
        if (curate != null) send(session.remotePlayerId(), NativePilgrimageStart.REQUEST, lease, CoopJson.parseObject(curate));
        for (String request : knightOutbox().values())
            send(session.remotePlayerId(), NativeKnightStart.REQUEST, lease, CoopJson.parseObject(request));
        var volturnPassage = volturnOutbox().get("passage");
        if (volturnPassage != null) send(session.remotePlayerId(), VolturnStart.REQUEST, lease, CoopJson.parseObject(volturnPassage));
        var ramProposal = usurpersOutbox().get("proposal");
        if (ramProposal != null) send(session.remotePlayerId(), UsurpersOpening.REQUEST, lease, CoopJson.parseObject(ramProposal));
        var bornanewDecision = falseIdolsOutbox().get("decision");
        if (bornanewDecision != null) send(session.remotePlayerId(), FalseIdolsOpening.REQUEST, lease, CoopJson.parseObject(bornanewDecision));
        send(session.remotePlayerId(),"SYNC",lease,received.nextRequest(),deferPoll);
        if (NexInvasionReceipts.enabled(sector)) {
            var captiveDecision = captiveOpeningOutbox().get("decision");
            if (captiveDecision != null)
                send(session.remotePlayerId(),NexCaptiveOpening.REQUEST,lease,CoopJson.parseObject(captiveDecision));
        }
        for (var proof : kantaParleyGuest.pending(player()))
            send(session.remotePlayerId(), "KANTA_PARLEY_PROOF", lease, proof.wire());
        for (var trip : magecPassage.pending(player()))
            send(session.remotePlayerId(), AcademyMagecPassage.ARRIVAL, lease, trip.wire());
        var eventideProof = eventideGuest.pending(player());
        if (eventideProof != null) send(session.remotePlayerId(), "EVENTIDE_GUEST_RESULT", lease, eventideProof.wire());
        var eventideBar = eventideGuest.pendingBarInvitation();
        if (eventideBar != null) sendEventideBar(eventideBar);
        for(var p:List.copyOf(pending.entrySet())){
            if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","ACT_ATTEMPT","BEFORE","INFO",coop.presence.Flight.first("act-send",p.getKey())?"FIRST_OBSERVED":"RESEND",p.getKey(),"","","","subtype","ACT");
            send(session.remotePlayerId(),"ACT",lease,CoopJson.parseObject(p.getValue()));
        }
        var cancellation=planetkillerUse.pendingCancellation(player());
        if (cancellation!=null) {
            var request=new LinkedHashMap<>(cancellation.wire());
            if (cancellation.award().equals(transfers.readyRecoveredPlanetkiller(player(),sector.getPlayerFleet()))) {
                String proof=CareerAssetCheckpoint.artifactProof(sector,player());
                if (!proof.isEmpty()) request.put("artifactProof",proof);
            } else request.put("artifactProof","");
            send(session.remotePlayerId(),"PK_CANCEL_REQUEST",lease,request);
        }
        if (requestedDelivery!=null && !requestedDelivery.equals(allowedDelivery))
            send(session.remotePlayerId(),"PK_DELIVERY_REQUEST",lease,requestedDelivery.wire());
        if (requestedPather != null && !requestedPather.equals(allowedPather))
            send(session.remotePlayerId(), "PATHER_PK_REQUEST", lease, requestedPather.wire());
        var patherProof = transfers.pendingPather(player());
        if (patherProof != null) send(session.remotePlayerId(), "PATHER_PK_PROOF", lease, patherProof.wire());
        if (requestedExecutorTruce != null && !requestedExecutorTruce.equals(allowedExecutorTruce))
            send(session.remotePlayerId(), "EXECUTOR_TRUCE_REQUEST", lease, requestedExecutorTruce.wire());
        executorTruce.projectLocal(player(),sector.getPlayerFleet());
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
        return verifiedDock(player,market,null);
    }
    private boolean verifiedSneakDock(String player, String market) {
        return verifiedDock(player,market,"SNEAK");
    }
    private boolean verifiedDock(String player, String market, String mode) {
        if (player().equals(player)) {
            var local = CoopAcademyVipDelivery.localDock(sector);
            return local != null && market.equals(local.market()) && (mode==null || mode.equals(local.mode()));
        }
        var receipt = vipDocks.get(player);
        var peer = session.peerRegistry().find(player).orElse(null);
        if (receipt == null || peer == null || !connected(player) || !receipt.lease().equals(peer.peerSessionId())
                || !market.equals(receipt.market()) || mode!=null && !mode.equals(receipt.mode())) return false;
        long elapsed = clock.getAsLong() - receipt.received();
        return elapsed >= 0 && elapsed <= 4000L;
    }
    private void recordVipDock(String player, String lease, Map<String,Object> source) {
        if (!session.lobbyReleased()) return;
        missions.observeStoryQualifications(player, source);
        if (mercPatrolPackage != null) mercPatrolPackage.observe(player,source);
        if(rumors!=null)rumors.visit(player,source);
        if(colonyAccords!=null)colonyAccords.contact(player,source);
        if(patherTithes!=null)patherTithes.observe(player,source);
        if(pirateProtection!=null)pirateProtection.observe(player,source);
        if(personalOutposts!=null)personalOutposts.observe(player,source);
        if(wormholeAnchors!=null)wormholeAnchors.observe(player,source);
        if(oddityDiscovery!=null)oddityDiscovery.observe(player,source);
        if(personalDebt!=null)personalDebt.observe(player,source);
        if(contactHulls!=null)contactHulls.observe(player,source);
        if (nexMissions != null) nexMissions.contact(player,source);
        CoopGalatiaReport.receive(sector,player,source);
        if (source.get("dockMarket") instanceof String market && !market.isBlank() && market.length() <= 200
                && source.get("dockMode") instanceof String mode && CoopAcademyVipDelivery.validMode(mode)) {
            vipDocks.put(player, new VipDockReport(lease, market, mode, clock.getAsLong()));
        } else {
            vipDocks.remove(player);
        }
    }
    private static boolean allowsCareerParts(String kind,Object asset) {
        return NexPersonalFleetCustody.PROOF.equals(kind) || "SLIPSURGE_TERRAIN".equals(kind)
                || "EFFECT".equals(kind) && (NexPersonalFleetCustody.EFFECT.equals(asset) || SalvageAssets.KIND.equals(asset));
    }

    // Per-direction, per-peer powers of two keep long-battle traces bounded.
    private final Map<String,Integer> traffic=new HashMap<>();
    private String respondingTo="tick";
    private void traffic(String direction,String peer,String kind){
        if(peer==null||kind==null)return;
        String key=direction+" peer="+Integer.toHexString(peer.hashCode())+" kind="
                +(kind.matches("[A-Z_0-9]{1,56}")?kind:"OTHER")+" via="+respondingTo;
        if(traffic.size()>=512&&!traffic.containsKey(key))key=direction+" other";
        int count=traffic.merge(key,1,Integer::sum);
        if(count>=16 && Integer.bitCount(count)==1)
            CoopLog.info(getClass(),"Coop CAREER "+key+" count="+count);
    }
    // Only a repeat of the same idle board query can wait. New fields, reports,
    // nonempty work and follow-up pages must reach the normal save veto.
    private static final Set<String> POLL_FIELDS = Set.of("kind","lease","cursor","view","accordsVersion",
            "coreAdminVersion","falseIdolsEngineerObjection","falseIdolsPreviousSedge",
            "gateRegistryPage","gateRegistryRevision","knightPatherQualifications",
            "knownAncientSites","patherTitheVersion","pirateProtectionVersion","shuntRepairDays",
            "surveyVersion","surveyWork","wormholeAnchorVersion");

    private static final Set<String> NEX_POLL_FIELDS = Set.of("assignedEndings", NexAgentOrders.STANDING_REPORT,
            "decivVersion", "fragmentsVersion", "nexOutpostsVersion");

    // The standing writer emits a full snapshot. Only a byte-identical repeat
    // (checked by send) with an established board and no assignment may wait.
    private static boolean idleNexPoll(Map<String,Object> body) {
        return body.size() == POLL_FIELDS.size() + NEX_POLL_FIELDS.size()
                && body.keySet().containsAll(POLL_FIELDS) && body.keySet().containsAll(NEX_POLL_FIELDS)
                && body.get("view") instanceof String view && !view.isBlank()
                && List.of().equals(body.get("assignedEndings"))
                && body.get(NexAgentOrders.STANDING_REPORT) instanceof String report
                && !report.isBlank() && report.length() <= 24_000
                && Integer.valueOf(1).equals(body.get("decivVersion"))
                && Integer.valueOf(1).equals(body.get("fragmentsVersion"))
                && Integer.valueOf(1).equals(body.get("nexOutpostsVersion"));
    }

    private static boolean idlePoll(Map<String,Object> body) {
        return (POLL_FIELDS.containsAll(body.keySet()) || idleNexPoll(body))
                && Integer.valueOf(0).equals(body.get("cursor"))
                && Integer.valueOf(0).equals(body.get("gateRegistryPage"))
                && List.of().equals(body.get("surveyWork")) && Map.of().equals(body.get("knownAncientSites"))
                && Map.of().equals(body.get("shuntRepairDays"));
    }

    private void send(String to,String kind,String expected,Map<String,Object> fields){
        send(to,kind,expected,fields,false,CoopAutosaveObservation.Origin.EXPLICIT);
    }
    private void send(String to,String kind,String expected,Map<String,Object> fields,boolean deferPoll){
        send(to,kind,expected,fields,deferPoll,autosaveObservation.scheduled
                ? CoopAutosaveObservation.Origin.PERIODIC : CoopAutosaveObservation.Origin.FIRST_OR_FORCED);
    }
    private void send(String to,String kind,String expected,Map<String,Object> fields,boolean deferPoll,
                      CoopAutosaveObservation.Origin origin){
        Map<String,Object> envelope=new LinkedHashMap<>(fields);envelope.put("kind",kind);envelope.put("lease",expected);
        var anchorPages = new ArrayList<Map<String, Object>>();
        if (!host() && (kind.equals("SYNC") || kind.equals("ACT") || kind.equals(MCB_REQUEST))) {
            if (kind.equals("SYNC") || kind.equals("ACT")) SpySatMissionSites.writeVisit(sector,envelope);
            if (kind.equals("SYNC") || kind.equals("ACT")) NexMissionWork.writeStationInterception(sector,visible,envelope);
            if (kind.equals("SYNC") || kind.equals("ACT")) NativePilgrimVisits.writeGuestSelection(sector, envelope);
            if ((kind.equals("SYNC") || kind.equals("ACT")) && NexInvasionReceipts.enabled(sector))
                NexLegacyInvasion.advertise(sector.getPlayerFleet(), envelope);
            if (kind.equals("SYNC") && connectedGuest(sector)) {
                var triggered=CareerBoard.table(sector.getPersistentData(),DebrisTransmitter.TABLE);
                if(!triggered.isEmpty())envelope.put("transmitterIds",new ArrayList<>(triggered.keySet()));
                slipsurges.advertise(envelope);topography.write(envelope);surveys.write(envelope);
                var lockerDock = CoopAcademyVipDelivery.localDock(sector);
                String lockerMarket = lockerDock == null ? "" : lockerDock.market();
                if (!lockerMarket.equals(legacyLockerMarket)) {
                    legacyLockerPage = 0;
                    legacyLockerMarket = lockerMarket;
                }
                LegacyLockerClaims.write(sector, player(), RoomStoryUnlocks.campaign(sector.getPersistentData()), legacyLockerPage, envelope);
                envelope.put("coreAdminVersion",1);
                if (NexInvasionReceipts.enabled(sector)) {
                    envelope.put("assignedEndings", assignedEndings);
                    NexAgentOrders.writeStanding(sector, envelope);
                }
                RoomStoryUnlocks.writeGuestFindings(sector, player(), envelope);
                janusAccess.writeGuest(player(), transfers, envelope);
                NativeExplorationSites.write(sector, envelope);
                if(nexMining!=null)nexMining.writeGuest(envelope);
            }
            CareerBaseRumors.write(sector,envelope);
            CareerColonyAccords.write(sector,envelope);
            if (kind.equals("SYNC") || kind.equals("ACT")) {
                KnightPatherPatrol.write(sector,envelope);
                FalseIdolsLead.write(sector,envelope);
                FalseIdolsEngineer.write(sector,envelope);
                CrisisPatherTithe.write(sector,envelope);
                CrisisPirateProtection.write(sector,envelope);
                CareerWormholeAnchors.write(sector,envelope,anchorPages::add);
                NativeOddityDiscovery.write(sector,envelope);
                CoopGalatiaReport.write(sector,envelope);
                var ui = sector.getCampaignUI();
                AcademySurveyIntroduction.advertise(ui == null ? null : ui.getCurrentInteractionDialog(), envelope);
            }
            if (NexInvasionReceipts.enabled(sector)) {
                NexDecivView.write(sector,envelope);
                if (kind.equals("SYNC") || kind.equals("ACT")) {
                    NexMercPatrolPackage.advertise(sector,envelope);
                    NexFragmentsSupport.advertise(sector,envelope);
                    NexPersonalOutposts.write(sector,envelope);
                    NexPersonalDebt.write(sector,envelope);
                }
            }
            var dock = CoopAcademyVipDelivery.localDock(sector);
            if (dock != null) {
                envelope.put("dockMarket", dock.market());
                envelope.put("dockMode", dock.mode());
                var ui = sector.getCampaignUI();
                AcademyMainStory.advertiseBar(ui == null ? null : ui.getCurrentInteractionDialog(), envelope);
                CareerContactHulls.advertise(sector,envelope);
                NexMissionWork.writeContact(sector, envelope);
                if(NexInvasionReceipts.enabled(sector)) {
                    if (NexMissionWork.GROUND_TUTORIAL_PORT.equals(dock.market()) && sector.getPlayerFleet() != null
                            && sector.getPlayerFleet().getCargo() != null)
                        envelope.put(NexMissionWork.TUTORIAL_MARINES, sector.getPlayerFleet().getCargo().getMarines());
                    NexStabilityPackages.write(sector,envelope);
                    NexRebellionSupply.advertise(sector.getPlayerFleet(),envelope);
                    NexColonyAdministration.write(sector,envelope);
                    NexAdminDonation.write(sector,player(),envelope);
                }
            }
        }
        String payload = json(envelope);
        boolean query = !host() && "SYNC".equals(kind);
        boolean idle = query && anchorPages.isEmpty() && idlePoll(envelope);
        if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","CAREER_GENERATE","BEFORE","INFO",query?"REFRESH":"BUSINESS",envelope.get("request") instanceof String r?r:"","","","","kind",coop.presence.Flight.hash("subtype",kind),"origin",origin,"idle",idle,"mayDefer",deferPoll,"due",pollDue,"comparison","NOT_EVALUATED","target",coop.presence.Flight.hash("target",envelope.get("id") instanceof String x?x:""),"assetField",envelope.containsKey("asset"));
        if (deferPoll && idle && coop.presence.Flight.equality(payload.equals(previousPoll))) {
            // No sequence or packet yet. Re-read the current view on release.
            pollDue = true;
            autosaveObservation.sent(kind,origin,true,true,true,"SAME",-1,"DEFERRED");
        coop.presence.Flight.log("CAREER","POLL_DEFERRED","AFTER","SKIP","NOT_CREATED","","","","");
            return;
        }
        traffic("tx",to,kind);
        if (allowsCareerParts(kind,fields.get("asset")) && CoopMessages.utf8Length(payload) > 180_000) {
            var packet = new CoopMessages.Message(CoopMessages.Type.CAREER, session.sessionId(), service.nextSeq(), clock.getAsLong(), payload);
            coop.net.CoopCareerCutTrace.wire("CREATED",packet,-1,-1,to);
        coop.net.CoopCareerCutTrace.parsed("BUILT",coop.presence.Flight.on()?session.localPlayerId():null,envelope,packet);
        coop.net.CoopReliableTextParts.send(packet, service::nextSeq, part -> service.sendToPeerIfConnected(to, part));
            autosaveObservation.sent(kind,CoopAutosaveObservation.Origin.NON_REFRESH,false,false,false,
                    "UNKNOWN",-1,"PARTS_UNMATCHED");
        } else {
            var message=CoopMessages.career(session.sessionId(),service.nextSeq(),clock.getAsLong(),payload);
            coop.net.CoopCareerCutTrace.wire("CREATED",message,-1,-1,to);
        coop.net.CoopCareerCutTrace.parsed("BUILT",coop.presence.Flight.on()?session.localPlayerId():null,envelope,message);
            if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","CAREER_SEQ","READ","INFO","GENERATED",coop.presence.Flight.message(message.sessionId(),session.localPlayerId(),message.seq()),"",session.localPlayerId(),"","seq",message.seq(),"origin",origin,"idle",idle,"mayDefer",deferPoll,"comparison","NOT_EVALUATED","room",coop.presence.Flight.hash("room",message.sessionId()));
        boolean queued = service.sendToPeerIfConnected(to,message);
        if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","CAREER_QUEUE","RETURN",queued?"OK":"HOLD",queued?"QUEUED":"REFUSED",coop.presence.Flight.message(message.sessionId(),session.localPlayerId(),message.seq()),"",session.localPlayerId(),"","seq",message.seq(),"origin",origin);
            if (autosaveObservation.observingGuest()) {
                // A failed equality on the existing deferral branch is already known.
                String comparison=!query || previousPoll==null ? "NO_BASE"
                        : deferPoll && idle ? "CHANGED" : payload.equals(previousPoll) ? "SAME" : "CHANGED";
                autosaveObservation.sent(kind,query?origin:CoopAutosaveObservation.Origin.NON_REFRESH,
                        idle,deferPoll,pollDue,comparison,message.seq(),queued?"QUEUED":"NOT_QUEUED");
            }
            if (query) {
                previousPoll = queued && idle ? payload : null;
        if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","POLL_REFERENCE","WRITE","INFO","PREVIOUS_POLL",coop.presence.Flight.message(message.sessionId(),session.localPlayerId(),message.seq()),"",session.localPlayerId(),"","seq",message.seq(),"hasBaseline",previousPoll!=null,"queued",queued);
                if (queued) pollDue = false;
            }
        }
        for (var page : anchorPages) send(to, CareerWormholeAnchors.CARGO_PAGE, expected, page);
    }
    boolean openDiktatCrew(CareerBoard.Card card, CareerBoard.Choice choice) {
        if (!NativeDiktatSurrender.CREW_ASSIGNMENTS.equals(choice.id()) || !bind() || host() || lease.isEmpty()
                || !visible.contains(card) || !card.choices().contains(choice) || diktatGuest == null) return false;
        boolean opened = diktatGuest.openCrewAssignments(card);
        if (!opened) notice = "交舰申请或巡逻队位置已变化，请刷新";
        return opened;
    }
    private void pullArchive(Map<String,Object> fields) {
        send(session.remotePlayerId(), CareerFleetRecovery.PULL, lease, fields);
    }

    public void request(CareerBoard.Card card,CareerBoard.Choice choice){
        if(!bind()||!card.choices().contains(choice))return;
        if (card.id().startsWith(DebrisEvidence.PREFIX)) {
            if (DebrisReturnTransfer.SLOT.equals(card.id()) && connectedGuest(sector)) {
                var result = fleetRecovery.select(player(),session.seedString(),card,choice.id(),this::pullArchive);
                notice = result == null ? "货舱记录已变化，请刷新" : result;
            } else {
                notice = DebrisEvidence.request(sector.getPersistentData(),player(),host() && session.lobbyReleased(),card,choice);
                // A returning device without a local ticket relies on the next owner-authenticated SYNC.
                if (host()) debrisJoined.clear();
            }
            refresh = 0;
            return;
        }
        if (NativePlanetkillerUse.CANCEL_CARD.equals(card.id()) && "CANCEL_RESERVATION".equals(choice.id())
                && connectedGuest(sector) && card.equals(planetkillerCancellationCard())) {
            requestedDelivery=allowedDelivery=null;
            requestedPather=allowedPather=null;
            requestedExecutorTruce=allowedExecutorTruce=null;
            planetkillerUse.askCancellation(player(),card.target());
            notice="已申请撤回本人的交付预约";
            refresh=0;
            return;
        }
        if ((CareerAssetCheckpoint.CREDIT_CARD.equals(card.id()) || card.id().startsWith(CareerAssetCheckpoint.CREDIT_REVIEW_CARD))
                && card.owner().equals(player())) {
            if ("CONFIRM_CREDITED".equals(choice.id())) {
                notice=CareerAssetCheckpoint.confirmCredited(sector.getPersistentData(),player(),card)
                        ?"已结清本人确认到账的原单":"原单结余已变化，请刷新";
                return;
            }
            if ("RECHECK_CASH".equals(choice.id())) {
                notice=CareerAssetCheckpoint.recheckCash(sector.getPersistentData(),player(),card,sector.getPlayerFleet());
                return;
            }
            if ("CASH_OUT".equals(choice.id()) && card.equals(CareerAssetCheckpoint.creditCard(sector.getPersistentData(),player())))
                CareerAssetCheckpoint.payCarry(sector.getPersistentData(),player(),sector.getPlayerFleet());
            var remainder=CareerAssetCheckpoint.carry(sector.getPersistentData(),player());
            notice=remainder.signum()==0?"本人打捞结余已转入钱包":"仍有 "+remainder.stripTrailingZeros().toPlainString()+" 信用点留存";
            return;
        }
        if (card.id().startsWith(WreckLootReceipts.PREFIX)) {
            notice = WreckLootReceipts.claim(sector, transfers, player(), card, choice.id());
            return;
        }
        if (card.id().startsWith(SalvageCommodityReserve.CARD) && card.owner().equals(player())
                && "TAKE_REMAINDER".equals(choice.id())) {
            notice=CareerAssetCheckpoint.claimCommodity(sector.getPersistentData(),player(),card,sector.getPlayerFleet());
            return;
        }
        if (!host() && connectedGuest(sector) && card.id().startsWith("fleetArchive:") && cards().contains(card)) {
            String result = fleetRecovery.select(player(),session.seedString(),card,choice.id(),this::pullArchive);
            if (result != null) { notice=result; refresh=0; return; }
        }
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

    boolean academyContactMenu(SectorAPI current, InteractionDialogAPI dialog, String option) {
        if ("ACCEPT_INVITATION".equals(option)) return acceptAcademyInvitation(current, dialog);
        if ("RECOVER_SURVEY_CORE".equals(option)) return requestAcademySurveyCore(current, dialog);
        var target = dialog == null ? null : dialog.getInteractionTarget();
        if (current == null || target == null || !AcademyMainStory.STATION.equals(target.getId())
                || target != current.getEntityById(AcademyMainStory.STATION) || !connectedGuest(current)) return false;
        if ("RESEARCH_MENU".equals(option)) {
            if (!academyResearchMenu(dialog, "", target)) {
                refresh = 0;
                dialog.getTextPanel().addPara("正在核对银河学院的委托。可退出通讯后再查。");
            }
            if (!dialog.getOptionPanel().hasOption("cutCommLink")) dialog.getOptionPanel().addOption("结束通讯", "cutCommLink");
            return true;
        }
        var chapter = visible.stream().filter(card -> AcademyMainStory.CARD.equals(card.id())
                && player().equals(card.owner())).findFirst().orElse(null);
        var core = visible.stream().filter(card -> AcademySurveyIntroduction.CARD.equals(card.id())
                && target.getId().equals(card.target()) && player().equals(card.owner())).findFirst().orElse(null);
        var conclusion = visible.stream().filter(card -> player().equals(card.owner()) && card.choices().stream()
                .anyMatch(choice -> NativeJanusConclusion.isConclusion(card, choice.id()))).findFirst().orElse(null);
        var ziggurat = visible.stream().filter(card -> player().equals(card.owner()) && card.choices().stream()
                .anyMatch(choice -> ZigguratDebrief.REPORT.equals(choice.id()))).findFirst().orElse(null);
        if (option.isEmpty()) {
            for (var card : new CareerBoard.Card[]{chapter, core, conclusion, ziggurat}) if (card != null)
                for (var choice : card.choices()) dialog.getOptionPanel().addOption(choice.label(), "coopAcademy." + choice.id());
            boolean research = academyResearchMenu(dialog, option, target);
            boolean meeting = academyBairdMenu(dialog, option);
            return research || meeting || chapter != null || core != null || conclusion != null;
        }
        if (option.equals(AcademyResearchOffers.REQUEST) || option.startsWith(AcademyResearchOffers.OFFER))
            return academyResearchMenu(dialog, option, target);
        if (bairdMeetingChoice(option)) return academyBairdMenu(dialog, option);
        if (AcademySurveyIntroduction.RETURN.equals(option)) chapter = core;
        if (NativeJanusConclusion.CONCLUDE.equals(option)) chapter = conclusion;
        if (ZigguratDebrief.REPORT.equals(option)) chapter = ziggurat;
        if (chapter != null) {
            for (var choice : chapter.choices()) {
                if (option.equals(choice.id())) {
                    String result = submitGuest(chapter, choice, null);
                    dialog.getTextPanel().addPara(result + "。会谈结果可在生涯情报查看。");
                    ensureAcademyChapterExit(dialog, option);
                    return true;
                }
            }
        }
        refresh = 0;
        if (isFirstMeeting(option)) {
            CoopLog.info(getClass(),"GA reception retry choice="+option+" chapter="
                    +(chapter==null?"absent":chapter.choices().stream().map(CareerBoard.Choice::id).toList())
                    +" dock="+(CoopAcademyVipDelivery.localDock(current)!=null));
            dialog.getTextPanel().addPara("未取得本人的初见委托，本次未提交。正在重新核对停靠和任务进度，请结束会谈后再联系。");
        } else dialog.getTextPanel().addPara("学院接待或剧情阶段已变化。可返回学院接待菜单核对。");
        ensureAcademyChapterExit(dialog, option);
        return true;
    }

    private static boolean isFirstMeeting(String option) {
        return "INTRO".equals(option) || "INTRO_DECLINE".equals(option);
    }

    static void ensureAcademyChapterExit(InteractionDialogAPI dialog, String option) {
        if ("REPORT".equals(option)) {
            dialog.getOptionPanel().clearOptions();
            dialog.getOptionPanel().addOption("结束通讯","cutCommLink");
            return;
        }
        if (isFirstMeeting(option)) {
            // Both original branches finish with EndConversation NO_CONTINUE.
            var panel=dialog.getOptionPanel();
            panel.clearOptions();
            panel.addOption("结束会谈","gaMeetingEnd");
            return;
        }
        if ((AcademyMainStory.Chapter.ZIGGURAT.name().equals(option) || AcademyMainStory.Chapter.GATES.name().equals(option)
                || ZigguratDebrief.REPORT.equals(option))
                && !dialog.getOptionPanel().hasOption("defaultLeave")) {
            dialog.getOptionPanel().addOption("离开", "defaultLeave");
        }
    }

    private boolean academyResearchMenu(InteractionDialogAPI dialog, String option, SectorEntityToken site) {
        var market = site.getMarket();
        if (market == null) return false;
        boolean shown = false;
        for (var card : visible) {
            if (!market.getId().equals(card.target()) || !card.owner().isEmpty() && !player().equals(card.owner())) continue;
            for (var choice : card.choices()) {
                var operation = AcademyResearchFlow.operation(card, choice.id());
                if (operation == null) continue;
                if (option.isEmpty()) {
                    String label = operation == AcademyResearchFlow.Operation.REFRESH ? choice.label() : "接取委托 · " + card.title();
                    dialog.getOptionPanel().addOption(label, "coopAcademy." + card.id());
                    shown = true;
                } else if (option.equals(card.id())) {
                    dialog.getTextPanel().addPara(submitGuest(card, choice, null) + "。委托与执行进度见生涯情报。");
                    return true;
                }
            }
        }
        if (!option.isEmpty()) {
            refresh = 0;
            dialog.getTextPanel().addPara("正在刷新塞贝斯蒂安的原版委托，请重新查看可接取项目。");
            return true;
        }
        return shown;
    }

    private boolean academyBairdMenu(InteractionDialogAPI dialog, String option) {
        boolean shown = false;
        for (var card : visible) {
            if (!card.owner().isEmpty() && !player().equals(card.owner())) continue;
            for (var choice : card.choices()) {
                if (!bairdMeetingChoice(choice.id())) continue;
                if (option.isEmpty()) {
                    dialog.getOptionPanel().addOption(choice.label(), "coopAcademy." + choice.id());
                    shown = true;
                } else if (choice.id().equals(option)) {
                    dialog.getTextPanel().addPara(submitGuest(card, choice, null) + "。会谈进度见生涯情报。");
                    if (!dialog.getOptionPanel().hasOption("defaultLeave")) dialog.getOptionPanel().addOption("离开", "defaultLeave");
                    return true;
                }
            }
        }
        if (option.isEmpty()) return shown;
        refresh = 0;
        dialog.getTextPanel().addPara("请由获邀的玩家在学院继续拜尔德会谈。");
        return true;
    }

    private static boolean bairdMeetingChoice(String option) {
        return option.equals(AcademyBairdFlow.MEET) || option.equals(AcademyBairdFlow.PROBES) || option.equals(AcademyBairdFlow.FIKENHILD);
    }

    boolean academyKantaMenu(SectorAPI current, InteractionDialogAPI dialog, String option, boolean bar) {
        if (current == null || dialog == null || !connectedGuest(current)) return false;
        var target = dialog.getInteractionTarget();
        if (target == null || target.getId() == null || current.getEntityById(target.getId()) != target) return false;
        boolean checkOnly = option.startsWith("check:");
        if (checkOnly) option = option.substring("check:".length());
        boolean teaRoom = "tea".equals(option);
        boolean showing = option.isEmpty() || teaRoom;
        boolean offered = false;
        for (var card : visible) {
            if (!player().equals(card.owner())) continue;
            for (var choice : card.choices()) {
                if (!AcademyKantaJourney.fits(choice.id(), target, bar) && (bar || !AcademyGateRaids.fits(choice.id(), target))) continue;
                if (bar) return true;
                if (showing) {
                    if (AcademyKantaJourney.barChoice(choice.id()) == teaRoom) {
                        dialog.getOptionPanel().addOption(choice.label(), "coopKanta." + choice.id());
                        offered = true;
                    }
                    continue;
                }
                if (!option.equals(choice.id())) continue;
                if (checkOnly) return true;
                dialog.getTextPanel().addPara(submitGuest(card, choice, null) + "。任务进展见生涯情报。");
                if (!dialog.getOptionPanel().hasOption("defaultLeave")) dialog.getOptionPanel().addOption("离开", "defaultLeave");
                return true;
            }
        }
        if (teaRoom && offered) dialog.getOptionPanel().addOption("稍后回来", "defaultLeave");
        if (showing) return offered;
        if (checkOnly || option.isEmpty() || !AcademyKantaJourney.fits(option, target, bar) && (bar || !AcademyGateRaids.fits(option, target))) return false;
        refresh = 0;
        dialog.getTextPanel().addPara("正在核对本站的原任务、阶段及本人交接权限。");
        return true;
    }

    boolean holdsGuestKantaNegotiation(SectorAPI current) {
        return current != null && bind() && sector == current && host() && missions != null && missions.ownsGuestGateNegotiation();
    }

    boolean hamatsuKantaMenu(SectorAPI current, InteractionDialogAPI dialog, String action, boolean stationKing) {
        if (current == null || dialog == null || !connectedGuest(current)) return false;
        var station = current.getEntityById(HamatsuKanta.DEN);
        var target = dialog.getInteractionTarget();
        if (station == null || target == null || station.getMarket() == null || target.getMarket() != station.getMarket()) return false;
        for (var card : visible) {
            if (!card.id().startsWith(HamatsuKanta.CARD) || !player().equals(card.owner())
                    || !station.getMarket().getId().equals(card.target())) continue;
            for (var choice : card.choices()) {
                if (action.isEmpty()) {
                    if (!"ASK".equals(choice.id()) || stationKing)
                        dialog.getOptionPanel().addOption(choice.label(), "coopHamatsuKanta." + choice.id());
                    continue;
                }
                if (!action.equals(choice.id())) continue;
                dialog.getTextPanel().addPara(submitGuest(card, choice, null) + "。可在坎塔巢穴或生涯情报中继续。");
                dialog.getOptionPanel().addOption("查看面谈后续选项", "coopHamatsuKanta.REFRESH");
                if (!dialog.getOptionPanel().hasOption("defaultLeave")) dialog.getOptionPanel().addOption("离开", "defaultLeave");
                return true;
            }
        }
        if (action.isEmpty()) return true;
        refresh = 0;
        dialog.getTextPanel().addPara("正在核对本人在坎塔巢穴的面谈许可与原舰交割。请查看最新选项。");
        dialog.getOptionPanel().addOption("查看面谈后续选项", "coopHamatsuKanta.REFRESH");
        if (!dialog.getOptionPanel().hasOption("defaultLeave")) dialog.getOptionPanel().addOption("离开", "defaultLeave");
        return true;
    }

    boolean academyEmbassyMenu(SectorAPI current, InteractionDialogAPI dialog, String action) {
        if (current == null || dialog == null || !connectedGuest(current)) return false;
        var site = dialog.getInteractionTarget();
        boolean offered = false;
        for (var card : visible) {
            if (!player().equals(card.owner())) continue;
            for (var choice : card.choices()) {
                if (!AcademyGateJourney.embassyOption(choice.id(), site)) continue;
                if (action.isEmpty()) {
                    dialog.getOptionPanel().addOption(choice.label(), "coopEmbassy." + choice.id());
                    offered = true;
                } else if (action.equals(choice.id())) {
                    dialog.getTextPanel().addPara(submitGuest(card, choice, null) + "。会谈进度见生涯情报。");
                    dialog.getOptionPanel().addOption("离开", "defaultLeave");
                    return true;
                }
            }
        }
        if (action.isEmpty()) return offered;
        refresh = 0;
        dialog.getTextPanel().addPara("当前会谈阶段已变化，请查看生涯情报。");
        dialog.getOptionPanel().addOption("离开", "defaultLeave");
        return true;
    }

    boolean academyGateSurveyMenu(SectorAPI current, InteractionDialogAPI dialog, String command) {
        if (current == null || dialog == null || !connectedGuest(current)) return false;
        var site = dialog.getInteractionTarget();
        if (site == null) return false;
        boolean gate = site.getCustomPlugin() instanceof com.fs.starfarer.api.impl.campaign.GateEntityPlugin
                && current.getEntityById(site.getId()) == site;
        String npc = site instanceof CampaignFleetAPI fleet && fleet.getMemoryWithoutUpdate() != null
                ? fleet.getMemoryWithoutUpdate().getString(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG) : null;
        if (!gate && (npc == null || npc.isBlank())) return false;
        for (var card : visible) {
            if (!card.id().startsWith(AcademyGateSurvey.CARD) || !player().equals(card.owner())) continue;
            if (gate && card.target().equals(site.getId())) return academySurveyGateChoice(dialog, command, card);
            if (!gate) {
                if ((card.id().startsWith(AcademyGateMarketScan.CARD) || card.id().startsWith(AcademyGateParleys.CARD)
                        || card.id().startsWith(AcademyGateSurvey.SCAVENGER_CARD))
                        && card.target().equals(npc))
                    return academySurveyMarketChoice(dialog, command, card);
                var offer = card.choices().stream().filter(choice -> (AcademyGateSurvey.DONATE + npc).equals(choice.id())).findFirst().orElse(null);
                if (offer == null) continue;
                if ("vigil".equals(command)) return true;
                if ("available".equals(command)) return false;
                if ("show".equals(command)) dialog.getOptionPanel().addOption(offer.label(), "coopDonateForGateVigil");
                else dialog.getTextPanel().addPara(submitGuest(card, offer, null));
                if (!dialog.getOptionPanel().hasOption("cutCommLink")) dialog.getOptionPanel().addOption("结束通讯", "cutCommLink");
                return true;
            }
        }
        return false;
    }

    private boolean academySurveyGateChoice(InteractionDialogAPI dialog, String command, CareerBoard.Card card) {
        if ("available".equals(command)) return true;
        if ("vigil".equals(command)) return false;
        var interference = card.choices().stream().filter(choice -> AcademyGateSurvey.interferenceChoice(choice.id())
                || AcademyGateParleys.SEND.equals(choice.id())).toList();
        if ("interference".equals(command)) return !interference.isEmpty();
        if ("showInterference".equals(command) || "scan".equals(command) && !interference.isEmpty()) {
            if (interference.isEmpty()) return false;
            dialog.getOptionPanel().clearOptions();
            dialog.getTextPanel().addPara(card.detail());
            for (var choice : interference) dialog.getOptionPanel().addOption(choice.label(), choice.id());
        } else {
            String action = AcademyGateSurvey.interferenceChoice(command) || AcademyGateParleys.SEND.equals(command) ? command : "SCAN";
            var choice = card.choices().stream().filter(option -> action.equals(option.id())).findFirst().orElse(null);
            dialog.getTextPanel().addPara(choice == null ? card.state() : submitGuest(card, choice, null));
        }
        dialog.getOptionPanel().addOption("离开星门", "defaultLeave");
        return true;
    }

    private boolean academySurveyMarketChoice(InteractionDialogAPI dialog, String command, CareerBoard.Card card) {
        boolean spotScan = card.id().startsWith(AcademyGateMarketScan.CARD);
        boolean scavenger = card.id().startsWith(AcademyGateSurvey.SCAVENGER_CARD);
        if ("trade".equals(command)) return spotScan;
        if ("parley".equals(command)) return !spotScan && !scavenger;
        if ("scavenger".equals(command)) return scavenger;
        if ("showTrade".equals(command) || "showParley".equals(command) || "showScavenger".equals(command)) {
            for (var choice : card.choices()) dialog.getOptionPanel().addOption(choice.label(),
                    "RECHECK".equals(choice.id()) ? "coopGateSurveyPaymentReview" : choice.id());
            if (card.choices().isEmpty()) dialog.getTextPanel().addPara(card.state());
        } else {
            String action = "coopGateSurveyPaymentReview".equals(command) ? "RECHECK" : command;
            if (!AcademyGateMarketScan.BUY.equals(action) && AcademyGateParleys.Decision.forChoice(action) == null
                    && !AcademyGateBlockadeCombat.handles(action) && !AcademyGateSurvey.SCAVENGER_LEAVE.equals(action)
                    && !AcademyGateSurvey.SCAVENGER_CACHE.equals(action) && !"RECHECK".equals(action)) return false;
            var choice = card.choices().stream().filter(option -> action.equals(option.id())).findFirst().orElse(null);
            dialog.getTextPanel().addPara(choice == null ? card.state() : submitGuest(card, choice, null));
        }
        if (!dialog.getOptionPanel().hasOption("cutCommLink")) dialog.getOptionPanel().addOption("结束通讯", "cutCommLink");
        return true;
    }

    private boolean requestAcademySurveyCore(SectorAPI current, InteractionDialogAPI dialog) {
        if (dialog == null || !connectedGuest(current) || !(dialog.getInteractionTarget() instanceof com.fs.starfarer.api.campaign.PlanetAPI planet))
            return false;
        String target = AcademySurveyIntroduction.address(planet);
        var card = visible.stream().filter(row -> AcademySurveyIntroduction.CARD.equals(row.id())
                && row.target().equals(target) && player().equals(row.owner())).findFirst().orElse(null);
        if (card != null && !card.choices().isEmpty()) {
            dialog.getTextPanel().addPara(submitGuest(card, card.choices().get(0), null) + "。数据核心记在生涯情报。");
            return true;
        }
        refresh = 0;
        dialog.getTextPanel().addPara("正在核对这次调查发现。请保持当前行星对话。");
        return true;
    }

    private boolean acceptAcademyInvitation(SectorAPI current, InteractionDialogAPI dialog) {
        if (dialog == null || !connectedGuest(current)) return false;
        var dock = CoopAcademyVipDelivery.localDock(current);
        if (dock == null) return false;
        var quote = visible.stream().filter(card -> AcademyMainStory.INVITATION.equals(card.id())
                && dock.market().equals(card.target()) && player().equals(card.owner())).findFirst().orElse(null);
        if (quote != null && !quote.choices().isEmpty()) {
            dialog.getTextPanel().addPara(submitGuest(quote, quote.choices().get(0), null) + "。学院邀请可在生涯情报查看。");
            return true;
        }
        refresh = 0;
        dialog.getTextPanel().addPara("正在核对这份学院邀请。请在当前对话再次确认。");
        return true;
    }

    boolean confirmNexMarketInvasion(SectorAPI current, InteractionDialogAPI dialog) {
        var target = dialog == null ? null : dialog.getInteractionTarget();
        var market = target == null ? null : target.getMarket();
        if (market == null || !connectedGuest(current) || !NexInvasionReceipts.enabled(current)) return false;
        var card = visible.stream().filter(row -> row.id().startsWith(NexMissionWork.MARKET_INVASION)
                && market.getId().equals(row.target()) && player().equals(row.owner())
                && row.choices().stream().anyMatch(choice -> "conquest.assault".equals(choice.id()))).findFirst().orElse(null);
        if (card != null) for (var choice : card.choices()) {
            if (!"conquest.assault".equals(choice.id())) continue;
            String next = card.id().startsWith(NexLegacyInvasion.PREFIX)
                    ? "。旧版入侵的轮次、伤亡和撤离见生涯情报。" : "。原地面战和本人部署见生涯情报。";
            dialog.getTextPanel().addPara(submitGuest(card, choice, null) + next);
            return true;
        }
        dialog.getTextPanel().addPara("联机入侵资格仍待核对。请留在原市场附近，确认防御已清除后再试。");
        return true;
    }

    boolean acceptNexGroundTutorial(SectorAPI current, InteractionDialogAPI dialog) {
        if (dialog == null || !connectedGuest(current) || !NexInvasionReceipts.enabled(current)) return false;
        var dock = CoopAcademyVipDelivery.localDock(current);
        if (dock == null) return false;
        var quote = visible.stream().filter(row -> NexMissionWork.GROUND_TUTORIAL.equals(row.id())
                && dock.market().equals(row.target()) && player().equals(row.owner())).findFirst().orElse(null);
        if (quote != null && !quote.choices().isEmpty()) {
            dialog.getTextPanel().addPara(submitGuest(quote, quote.choices().get(0), null) + "。教程任务见生涯情报。");
            return true;
        }
        refresh = 0;
        dialog.getTextPanel().addPara("原酒馆邀请正在核对。请留在当前对话后再确认。");
        return true;
    }

    boolean blocksStockGroundTutorial(SectorAPI current) {
        if (current == null || !bind() || sector != current || !NexInvasionReceipts.enabled(current)) return false;
        if (!host()) return connectedGuest(current);
        var memory = current.getMemoryWithoutUpdate();
        return memory != null && nexMissions != null && nexMissions.managed(memory.get("$nex_gbTut_ref"));
    }

    boolean nexGroundTutorialContact(SectorAPI current, InteractionDialogAPI dialog, String action) {
        var target = dialog == null ? null : dialog.getInteractionTarget();
        var market = target == null ? null : target.getMarket();
        if (market == null || !NexMissionWork.GROUND_TUTORIAL_PORT.equals(market.getId())
                || !connectedGuest(current) || !NexInvasionReceipts.enabled(current)) return false;
        for (var row : visible) {
            if (!market.getId().equals(row.target()) || !player().equals(row.owner()) || !row.id().startsWith(NexMissionWork.PREFIX)) continue;
            if (NexMissionWork.GROUND_TUTORIAL_GUIDE.equals(row.id())) {
                if (action.isEmpty()) dialog.getOptionPanel().addOption("询问戴蒙德如何指挥地面战", "coopNexTutorial.help");
                else if ("help".equals(action)) dialog.getTextPanel().addPara(row.detail());
                else continue;
                return true;
            }
            for (var choice : row.choices()) {
                if (!"start".equals(choice.id()) && !"finish".equals(choice.id())) continue;
                if (action.isEmpty()) {
                    dialog.getOptionPanel().addOption(choice.label(), "coopNexTutorial." + choice.id());
                    return true;
                }
                if (!action.equals(choice.id())) continue;
                dialog.getTextPanel().addPara(submitGuest(row, choice, null) + "。教程进度见生涯情报。");
                return true;
            }
        }
        if (action.isEmpty()) return false;
        refresh = 0;
        dialog.getTextPanel().addPara("请由已接取教程的玩家，在伊尔姆核对戴蒙德的当前安排。");
        return true;
    }

    String deploySpySatellite(SectorAPI current,InteractionDialogAPI dialog) {
        if(!connectedGuest(current) || dialog==null || current.getCampaignUI()==null
                || current.getCampaignUI().getCurrentInteractionDialog()!=dialog)
            return "请重连房主后再部署";
        String quest=SpySatMissionSites.quest(current,dialog.getInteractionTarget());
        if(quest==null) return "当前实体不是委托的部署点";
        var fleet=current.getPlayerFleet();
        if(!NativeCareerMissions.near(fleet,dialog.getInteractionTarget())) return "请靠近原部署点";
        if(CoopKallichoreAction.detected(fleet)) return "附近舰队已发现本舰，请脱离追踪后再部署";
        for (var row:visible) if (quest.equals(row.id()) && player().equals(row.owner()))
            for (var choice:row.choices()) if (NativeSpySatDeployment.CHOICE.equals(choice.id()))
                return submitGuest(row,choice,null);
        refresh=0;
        return "部署条件正在核对，请留在原部署点";
    }

    private String submitGuest(CareerBoard.Card card, CareerBoard.Choice choice, InteractionDialogAPI dialog) {
        String request = UUID.randomUUID().toString();
        var command = Map.<String,Object>of("request",request,"id",card.id(),"revision",card.revision(),"choice",choice.id());
        if(coop.presence.Flight.on())coop.presence.Flight.log("INPUT","CAREER_SELECTION","CALLBACK","INFO","COMMAND_BUILT",request,"","","","target",coop.presence.Flight.hash("target",(String)command.get("id")),"selection",coop.presence.Flight.hash("choice",(String)command.get("choice")),"sourceVersion",coop.presence.Flight.hash("rev",(String)command.get("revision")),"actionKind","ACT");
        boolean commission = isCommissionCommand(command);
        if (pending.size() >= 8 || commission && (commissionContact.waiting() || awaitingCommissionDecision())) {
            notice = "请等待先前的操作回执";
            coop.presence.Flight.log("CAREER","ACT_PENDING","CHECK","HOLD","PENDING_LIMIT_OR_COMMISSION",request,"","","","queued",false);
            return notice;
        }
        if (card.owner().equals(player()) && visible.contains(card) && !surveys.localRequest(card, choice)) {
            notice = "本舰已掌握该行星的完整调查，当前委托已不可接取。";
            coop.presence.Flight.log("CAREER","ACT_PENDING","CHECK","HOLD","SURVEY_UNAVAILABLE",request,"","","","queued",false);
            refresh = 0;
            return notice;
        }
        pending.put(request, json(command));
        coop.presence.Flight.log("CAREER","ACT_PENDING","WRITE","INFO","LOCAL_ONLY",request,"","","","pending",true);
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
            String sender = message.senderId();
            boolean custodyTransfer = coop.net.CoopReliableTextParts.isPart(message);
            if (custodyTransfer) {
                if (!session.lobbyReleased() || !transportProven.getAsBoolean()) return;
                String scope;
                if (host()) {
                    var peer = session.peerRegistry().find(sender).orElse(null);
                    if (peer == null || !connected(sender) || !peer.seedLocked() || !peer.handshakeValidated()
                            || !Objects.equals(peer.sessionId(), session.sessionId())) return;
                    scope = sender + "|" + peer.peerSessionId();
                } else {
                    if (!Objects.equals(sender, session.remotePlayerId())) return;
                    scope = lease;
                }
                message = custodyParts.accept(scope, message, clock.getAsLong());
                if (message == null || CoopMessages.utf8Length(message.payloadJson())
                        > coop.save.CoopGuestFleetImage.MAX_PORTABLE_ASSET_CHARS + 32768) return;
            } else if (CoopMessages.utf8Length(message.payloadJson()) > 180000) return;
            var body = CoopJson.parseObject(message.payloadJson());
            String key = (String) body.get("lease");
            String kind = (String) body.get("kind");
            if (kind == null || custodyTransfer && !(host() ? NexPersonalFleetCustody.PROOF.equals(kind)
                    : allowsCareerParts(kind,body.get("asset")) && !NexPersonalFleetCustody.PROOF.equals(kind))) return;
            coop.net.CoopCareerCutTrace.wire("ASSEMBLED",message,-1,-1,sender);
        coop.net.CoopCareerCutTrace.parsed("PARSED",sender,body,message);
            traffic("rx",sender,kind);
            String outer=respondingTo;
            String observedInput=coop.presence.Flight.receive(message.sessionId(),sender,message.seq());
            respondingTo=kind.matches("[A-Z_0-9]{1,56}")?kind:"OTHER";
            try {
                if (host()) {
                    var event=autosaveObservation.entered(sender,kind,message.seq(),custodyTransfer);
                    boolean returned=false;
                    try {
                        receiveGuestCareer(sender, key, kind, body, transportProven,event);
        coop.net.CoopCareerCutTrace.parsed("HANDLER_RETURN",sender,body,message);
                        returned=true;
                    } finally {autosaveObservation.returned(event,returned);}
                } else if (Objects.equals(sender, session.remotePlayerId()) && lease.equals(key))
                    receiveHostCareer(sender, key, kind, body, message.seq(),transportProven);
            } finally {respondingTo=outer;coop.presence.Flight.received(observedInput);}
        } catch (RuntimeException | LinkageError ex) {
            notice = "操作状态待核对";
            CoopLog.warn(getClass(), "Career message rejected", ex);
        }
    }

    public void acceptGuestAssetCheckpoint(coop.save.CoopGuestSnapshot snapshot,String peerLease) {
        acceptGuestAssetCheckpoint(snapshot,peerLease,false);
    }

    public void acceptGuestAssetCheckpoint(coop.save.CoopGuestSnapshot snapshot,String peerLease,boolean provenTransport) {
        if (!host() || !bind() || !session.lobbyReleased() || !Objects.equals(session.sessionId(),snapshot.getSessionId())
                || !Objects.equals(session.seedString(),snapshot.getSeedString())) return;
        String actor=snapshot.getPlayerId();
        var peer=session.peerRegistry().find(actor).orElse(null);
        if (peer==null || !peer.seedLocked() || !peer.handshakeValidated() || !connected(actor)
                || !Objects.equals(peer.peerSessionId(),peerLease)) return;
        var save=sector.getPersistentData();
        if (!coop.save.CoopDebrisFence.accepts(save,snapshot)) return;
        String artifactProof=snapshot.getArtifactProof();
        var proof=coop.save.CoopGuestFleetImage.assetCheckpoint(snapshot);
        boolean complete=!proof.isEmpty() && !snapshot.getFleetImage().isEmpty()
                && coop.save.CoopGuestSnapshotStore.rememberComplete(save,snapshot);
        if (complete && provenTransport) firstVisit.accepted(snapshot,peerLease,clock.getAsLong());
        if (!complete) {
            if (!snapshot.getFleetImage().isEmpty()) snapshot=coop.save.CoopGuestFleetImage.walletFromComplete(snapshot);
            var wallet=coop.save.CoopGuestWalletImage.read(snapshot);
            proof=wallet!=null && coop.save.CoopGuestSnapshotStore.rememberWallet(save,snapshot)?wallet.book():Map.of();
        }
        if (!proof.isEmpty() && transfers.acceptCheckpoint(actor,proof)>0) {
            scanAt=refresh=0;
        }
        var original=transfers.readPlanetkillerProof(actor,artifactProof);
        if (!original.isEmpty()) rememberPlanetkillerWitness(actor,peerLease,original);
        else if (complete && proof.get("planetkiller") instanceof Map<?,?> seal)
            rememberPlanetkillerWitness(actor,peerLease,coop.compat.CoopNexCommandLedger.map(seal));
    }

    private void rememberPlanetkillerWitness(String actor,String peerLease,Map<String,Object> seal) {
        if (!(seal.get("award") instanceof String award) || !transfers.deliveredRecoveredPlanetkiller(actor,award)
                || !NativePlanetkillerOwnership.validEvidence(seal,actor,award)) return;
        var saved=planetkillerWitnesses.get(actor);
        if (saved==null || NativePlanetkillerOwnership.preserves(saved.seal(),seal)) {
            planetkillerWitnesses.put(actor,new PlanetkillerWitness(peerLease,seal));
            planetkillerUse.readCompletion(actor,Map.of("planetkiller",seal));
        }
    }

    private void receiveGuestCareer(String sender, String key, String kind, Map<String, Object> body,
                                    BooleanSupplier transportProven,CoopAutosaveObservation.Delivery observation) {
        var peer=session.peerRegistry().find(sender).orElse(null);
        if (peer == null || peer.status() != CoopPeerSessionRegistry.Status.CONNECTED || !peer.seedLocked()
                || !peer.handshakeValidated() || !Objects.equals(peer.sessionId(), session.sessionId())
                || !service.isPeerConnected(sender) || !(session.sessionId() + "|" + peer.peerSessionId()).equals(key)) return;
        if(observation!=null)observation.accepted=true;
        if ((kind.equals("SYNC") || kind.equals(DebrisFirstVisit.ASK) || kind.equals(CareerFleetRecovery.PULL))
                && session.lobbyReleased() && transportProven.getAsBoolean()) {
            DebrisVisitSave.restore(sector);
            firstVisit.orders.tick(sector.getPersistentData(),clock.getAsLong());
            firstVisit.orders.check(sector.getPersistentData(),sender,key,clock.getAsLong());
        }
        switch (kind) {
            case "SYNC" -> {
                recordVipDock(sender, peer.peerSessionId(), body);
                if (session.lobbyReleased() && transportProven.getAsBoolean()) {
                    if (!key.equals(debrisJoined.get(sender))) {
                        fleetRecovery.onAuthenticatedJoin(sender,session.seedString(),transportProven);
                        if (transportProven.getAsBoolean()) debrisJoined.put(sender,key);
                    }
                    var offer=fleetRecovery.registered(sender,session.seedString());
                    if (!offer.isEmpty() && transportProven.getAsBoolean())
                        send(sender,DebrisNativeResume.OFFER,key,Map.of("reservation",offer));
                    legacyLockers.observe(sender, body);
                    missions.recordGuestPilgrimageScene(sender, body);
                    if (agentOrders != null) agentOrders.observeStanding(sender, body.get(NexAgentOrders.STANDING_REPORT));
                    if (nexMissions != null) nexMissions.observeLegacyLandingCargo(sender, body.get(NexMissionWork.LEGACY_LANDING_CARGO));
                }
                coop.net.CoopCareerCutTrace.business("SYNC_OBSERVED",sender,body);
                syncCareerView(sender, key, body, transportProven,observation);
                if(observation!=null)observation.viewReturned=true;
                if (session.lobbyReleased() && transportProven.getAsBoolean()) {
                    send(sender,SpySatMissionSites.STATE,key,missions.spySatelliteSites(sender));
                    var discoveries = NativeExplorationSites.authority(sector, CoopGuestMirrorHandle.current(sender), body);
                    if (!discoveries.isEmpty()) send(sender, "ANCIENT_SITES", key, discoveries);
                    var opening = sharedGalatia.snapshot();
                    if (!opening.isEmpty()) send(sender, SharedGalatiaTutorial.STATE, key, opening);
                    var fleet = CoopGuestMirrorHandle.current(sender);
                    for (var page : blueprintLeads.snapshots(sender, fleet)) send(sender, SharedBlueprintLeads.STATE, key, page);
                    var calls = CoopNearbyDistress.signals(sector, fleet);
                    if (!calls.isEmpty()) send(sender, CoopNearbyDistress.SIGNALS, key, calls);
                    if(transportProven.getAsBoolean()) {
                        var table=CareerBoard.table(sector.getPersistentData(),DebrisTransmitter.TABLE);
                        for(var entry:table.entrySet())if(entry.getValue().startsWith("{") &&
                                !(body.get("transmitterIds") instanceof List<?> seen && seen.contains(entry.getKey())))
                            send(sender,DebrisTransmitter.DONE,key,Map.of("record",entry.getValue()));
                    }
                    var decoys = CoopDistressDecoys.snapshot(fleet);
                    if (!decoys.isEmpty()) send(sender, CoopDistressDecoys.STATE, key, decoys);
                    if (fleet != null) {
                        for (var page : debrisSalvage.snapshots(fleet.getContainingLocation()))
                            send(sender, SharedDebrisSalvage.STATE, key, page);
                    }
                }
                if(nexMining!=null && session.lobbyReleased() && transportProven.getAsBoolean()){
                    nexMining.observeLocal(player(),false);
                    var update=nexMining.authority(sender,body);
                    if(!update.isEmpty())send(sender,"NEX_MINING_STATE",key,update);
                }
            }
            case DebrisTransmitter.ASK -> {
                if(session.lobbyReleased() && transportProven.getAsBoolean()) {
                    try {
                        var record=DebrisTransmitter.resolve(sector,sender,CoopGuestMirrorHandle.current(sender),body);
                        send(sender,DebrisTransmitter.DONE,key,Map.of("record",record,"direct","yes"));
                    } catch(RuntimeException|LinkageError ex) {
                        coop.util.CoopLog.warn(getClass(),"B16 transmitter evidence pending",ex);
                        send(sender,DebrisTransmitter.DONE,key,Map.of("error","发射器尚未核实，请保留原档，检查场地位置和事件状态。"));
                    }
                }
            }
            case DebrisFirstVisit.LEAVE -> {
                if (session.lobbyReleased() && transportProven.getAsBoolean() && body.get("nonce") instanceof String nonce)
                    firstVisit.orders.leave(sector.getPersistentData(),sender,key,nonce);
            }
            case DebrisFirstVisit.ASK -> {
                if (!session.lobbyReleased() || !transportProven.getAsBoolean()) return;
                var reply=firstVisit.register(sector,sender,session.seedString(),session.sessionId(),key,
                        body,clock.getAsLong(),transportProven);
                if ("OFFERED".equals(reply.get("state")) && transportProven.getAsBoolean()) {
                    var offer=fleetRecovery.registered(sender,session.seedString());
                    if (!offer.isEmpty()) send(sender,DebrisNativeResume.OFFER,key,Map.of("reservation",offer));
                }
                if (!reply.isEmpty() && transportProven.getAsBoolean()) send(sender,DebrisFirstVisit.REPLY,key,reply);
            }
            case SharedDebrisSalvage.REQUEST -> {
                if (session.lobbyReleased() && transportProven.getAsBoolean()) {
                    var result = debrisSalvage.authority(sender, body);
                    send(sender, SharedDebrisSalvage.RESULT, key, result);
                }
            }
            case CoopNearbyDistress.REQUEST -> {
                if (session.lobbyReleased() && transportProven.getAsBoolean()) {
                    String response = nearbyDistress.request(sender, CoopGuestMirrorHandle.current(sender), body);
                    send(sender, CoopNearbyDistress.REPLY, key, Map.of("notice", response, "fleet", body.get("fleet")));
                }
            }
            case CoopDistressDecoys.TRIGGER -> {
                if (session.lobbyReleased() && transportProven.getAsBoolean()) {
                    var response = CoopDistressDecoys.trigger(sector, sender, CoopGuestMirrorHandle.current(sender), body);
                    if (!response.isEmpty()) send(sender, CoopDistressDecoys.RESULT, key, response);
                }
            }
            case SharedBlueprintLeads.REQUEST -> {
                if (session.lobbyReleased() && transportProven.getAsBoolean()) {
                    var result = blueprintLeads.authority(sender, CoopGuestMirrorHandle.current(sender), body);
                    send(sender, SharedBlueprintLeads.ACK, key, result);
                }
            }
            case CareerWormholeAnchors.CARGO_PAGE -> {
                if (session.lobbyReleased() && transportProven.getAsBoolean()) wormholeAnchors.observeInventoryPage(sender, body);
            }
            case NexPersonalFleetCustody.PROOF -> {
                if (session.lobbyReleased() && transportProven.getAsBoolean() && personalSpecialForces != null)
                    personalSpecialForces.proof(sender, body);
            }
            case SharedWreckSalvage.REQUEST -> {
                if(!session.lobbyReleased() || !transportProven.getAsBoolean())return;
                var attempt=SharedWreckSalvage.Attempt.read(body);var reply=new LinkedHashMap<String,Object>(attempt.wire());
                String decision=SharedWreckSalvage.arbitrate(sector,sender,coop.fleet.CoopGuestMirrorHandle.current(sender),attempt,
                        (String)body.get("verb"),clock.getAsLong());
                reply.put("decision",decision);send(sender,SharedWreckSalvage.RESULT,key,reply);
            }
            case "ACT" -> applyGuestAction(sender, key, peer.peerSessionId(), body);
            case "EFFECT_ACK" -> {
                String id=(String)body.get("id"),status=(String)body.get("status");
                if (!("REFUSED".equals(status) && transfers.orderDebit(id))
                        && (!"APPLIED".equals(status) || !transfers.managedResult(id))) {
                    coop.presence.Flight.log("CAREER","EFFECT_ACK_RX","DISPATCH","INFO","ACK_PATH",id,"",sender,"","outcome",coop.presence.Flight.outcome(status));
                    transfers.acknowledge(sender,id,status);
                } else coop.presence.Flight.log("CAREER","EFFECT_ACK_RX","FILTER","SKIP","MANAGED_OR_DEBIT",id,"",sender,"","outcome",coop.presence.Flight.outcome(status));
            }
            default -> {
                if (session.lobbyReleased()) receiveReleasedGuest(sender, key, kind, body, peer.peerSessionId(), transportProven);
            }
        }
    }

    private void applyGuestAction(String sender, String key, String peerLease, Map<String, Object> body) {
        recordVipDock(sender, peerLease, body);
        if (nexMissions != null) nexMissions.observeLegacyLandingCargo(sender, body.get(NexMissionWork.LEGACY_LANDING_CARGO));
        String request = (String) body.get("request");
        String result = board.apply(sender, request, (String) body.get("id"), (String) body.get("revision"),
                (String) body.get("choice"));
        if(body.get("id") instanceof String id && id.startsWith(CareerPlanetSurveys.PREFIX))
            for (var page : surveys.host(sender, Map.of("surveyVersion", 3, "surveyWork", List.of())))
                send(sender, "PERSONAL_SURVEYS", key, page);
        coop.net.CoopCareerCutTrace.business("ACT_RETURNED",sender,body);
        send(sender, "ACK", key, Map.of("request", request, "result", result));
        coop.presence.Flight.log("CAREER","ACT_REPLY","RETURN","INFO","SEND_RETURNED",request,"",sender,"","outcome",coop.presence.Flight.outcome(result));
        scanAt = refresh = 0;
    }

    private void receiveReleasedGuest(String sender, String key, String kind, Map<String, Object> body,
                                      String peerLease, BooleanSupplier transportProven) {
        if (kind.startsWith("DIKTAT_")) {
            if (diktatHost != null) receiveGuestDiktat(sender, key, kind, body, peerLease, transportProven);
            return;
        }
        switch (kind) {
            case CareerFleetRecovery.PULL -> {
                if (session.lobbyReleased() && transportProven.getAsBoolean()) fleetRecovery.serve(sender,session.seedString(),body,
                        part -> send(sender,part.containsKey(CareerFleetRecovery.DEBIT_ECHO)
                                ? CareerFleetRecovery.DEBIT_NOTICE : CareerFleetRecovery.PART,key,part),transportProven);
            }
            case CareerGateMessages.TRANSIT -> {
                if (transportProven.getAsBoolean()) gateMessages.receiveTransit(sender, peerLease, body,
                        receipt -> send(sender, CareerGateMessages.CONFIRMED, key, receipt));
            }
            case NativeKantaFavor.REQUEST -> {
                if (session.lobbyReleased() && transportProven.getAsBoolean()) {
                    var action = NativeKantaFavor.Action.read(body);
                    if (action.choice() == NativeKantaFavor.Choice.PLEDGE && NativeKantaFavor.DEN.equals(body.get("dockMarket")))
                        recordVipDock(sender, peerLease, body);
                    var result = kantaFavorHost.act(sender, action);
                    if (!result.isEmpty()) send(sender, NativeKantaFavor.STATE, key, result);
                }
            }
            case NativePlanetkillerStart.REQUEST -> {
                if (transportProven.getAsBoolean() && session.lobbyReleased()) {
                    var lead = NativePlanetkillerStart.PatherLead.read(body);
                    String response = NativePlanetkillerStart.acceptPather(sector, sender, lead);
                    if (response != null) {
                        send(sender, NativePlanetkillerStart.REPLY, key, Map.of("request", lead.request(), "result", response));
                        published.forget(sender);
                        scanAt = refresh = 0;
                    }
                }
            }
            case NativePilgrimageStart.REQUEST -> {
                if (transportProven.getAsBoolean() && session.lobbyReleased()) {
                    var intro = NativePilgrimageStart.Introduction.read(body);
                    var result = NativePilgrimageStart.accept(sector, sender, intro);
                    if (result != null) {
                        send(sender, NativePilgrimageStart.REPLY, key, Map.of("request", intro.request(), "result", result));
                        published.forget(sender);
                        scanAt = refresh = 0;
                    }
                }
            }
            case NativeKnightStart.REQUEST -> {
                if (transportProven.getAsBoolean() && session.lobbyReleased()) {
                    var request = NativeKnightStart.Request.read(body);
                    String result = NativeKnightStart.decide(sector, sender, request, verifiedVipDock(sender, NativeKnightStart.MARKET));
                    if (result != null) {
                        send(sender, NativeKnightStart.REPLY, key,
                                Map.of("id", request.id(), "step", request.step().name(), "result", result));
                        published.forget(sender);
                        scanAt = refresh = 0;
                    }
                }
            }
            case VolturnStart.REQUEST -> {
                if (transportProven.getAsBoolean() && session.lobbyReleased()) {
                    var request = VolturnStart.Passage.read(body);
                    String result = missions.acceptVolturn(sender, request, verifiedVipDock(sender, VolturnStart.ASHARU));
                    if (result != null) {
                        send(sender, VolturnStart.REPLY, key, Map.of("request", request.request(), "result", result));
                        published.forget(sender);
                        scanAt = refresh = 0;
                    }
                }
            }
            case UsurpersOpening.REQUEST -> {
                if (transportProven.getAsBoolean() && session.lobbyReleased()) {
                    var proposal = UsurpersOpening.Proposal.read(body);
                    String result = UsurpersOpening.accept(sector, sender, proposal, verifiedVipDock(sender, proposal.port()));
                    if (result != null) {
                        send(sender, UsurpersOpening.REPLY, key, Map.of("request", proposal.request(), "result", result));
                        published.forget(sender);
                        scanAt = refresh = 0;
                    }
                }
            }
            case NexCaptiveOpening.REQUEST -> {
                if (session.lobbyReleased() && transportProven.getAsBoolean() && NexInvasionReceipts.enabled(sector)) {
                    var decision = NexCaptiveOpening.Decision.read(body);
                    String result = NexCaptiveOpening.decide(sector,sender,decision,verifiedVipDock(sender,decision.port()));
                    if (result != null) {
                        send(sender,NexCaptiveOpening.REPLY,key,Map.of("id",decision.id(),"result",result));
                        published.forget(sender);
                        scanAt = refresh = 0;
                    }
                }
            }
            case FalseIdolsOpening.REQUEST -> {
                if (transportProven.getAsBoolean() && session.lobbyReleased()) {
                    var decision = FalseIdolsOpening.Decision.read(body);
                    String result = FalseIdolsOpening.decide(sector, sender, decision, verifiedVipDock(sender, decision.port()));
                    if (result != null) {
                        send(sender, FalseIdolsOpening.REPLY, key, Map.of("id", decision.id(), "result", result));
                        published.forget(sender);
                        scanAt = refresh = 0;
                    }
                }
            }
            case AcademyMagecPassage.ARRIVAL -> {
                var route = AcademyMagecPassage.Route.read(body);
                if (transportProven.getAsBoolean() && magecPassage.acceptArrival(sender, route, CoopGuestMirrorHandle.current(sender))) {
                    send(sender, AcademyMagecPassage.CONFIRMED, key, route.wire());
                    scanAt = refresh = 0;
                }
            }
            case AcademyMagecPassage.SCAN -> {
                var route = AcademyMagecPassage.Route.read(body);
                if (session.lobbyReleased() && transportProven.getAsBoolean()
                        && magecPassage.acceptScan(sender, route, CoopGuestMirrorHandle.current(sender))) {
                    send(sender, AcademyMagecPassage.GRANT, key, magecPassage.grantMessage(route));
                    scanAt = refresh = 0;
                }
            }
            case GuestMercenaryPatrolReport.REPORT -> {
                if (session.lobbyReleased() && transportProven.getAsBoolean()) {
                    var purchase = GuestMercenaryPatrolReport.Purchase.read(body);
                    if (GuestMercenaryPatrolReport.apply(sector,sender,purchase,this::verifiedVipDock))
                        send(sender,GuestMercenaryPatrolReport.ACK,key,Map.of("id",purchase.id()));
                }
            }
            case MCB_REQUEST -> {
                if (transportProven.getAsBoolean()) acceptBountyQuery(sender, key, peerLease, body);
            }
            case NativeEventideBarInvitation.REQUEST -> {
                if (transportProven.getAsBoolean()) {
                    var invitation = NativeEventideBarInvitation.read(body);
                    if (invitation.market().equals(body.get("dockMarket"))) recordVipDock(sender, peerLease, body);
                    String result = missions.acceptEventideBar(sender, invitation);
                    if (result != null) {
                        send(sender, NativeEventideBarInvitation.REPLY, key, Map.of("request", invitation.id(), "result", result));
                        published.forget(sender);
                        scanAt = refresh = 0;
                    }
                }
            }
            case "PK_CANCEL_REQUEST" -> {
                if (transportProven.getAsBoolean()) {
                    var cancellation=NativePlanetkillerUse.Cancellation.read(body);
                    var original=Map.<String,Object>of();
                    if (body.get("artifactProof") instanceof String wire) {
                        original=transfers.readPlanetkillerProof(sender,wire);
                        if (!original.isEmpty()) rememberPlanetkillerWitness(sender,peerLease,original);
                    } else {
                        var witness=planetkillerWitnesses.get(sender);
                        if (witness!=null && peerLease.equals(witness.lease())) original=witness.seal();
                    }
                    var checkpoint=original.isEmpty()?Map.<String,Object>of():Map.<String,Object>of("planetkiller",original);
                    String outcome=planetkillerUse.cancelUnexecuted(sender,cancellation,checkpoint,patherPlanetkiller,executorTruce);
                    var result=new LinkedHashMap<>(cancellation.wire());
                    result.put("result","WAIT".equals(outcome)?"PROOF_REQUIRED":outcome);
                    send(sender,"PK_CANCEL_RESULT",key,result);
                }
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
            case "PK_DELIVERY_REQUEST" -> {
                var offer=NativePlanetkillerUse.Offer.read(body);
                if (planetkillerUse.direct(sender,CoopGuestMirrorHandle.current(sender),offer))
                    send(sender,"PK_DELIVERY_ALLOWED",key,offer.wire());
            }
            case "PATHER_PK_REQUEST" -> {
                var handoff = NativePatherPlanetkiller.Handoff.read(body);
                var branch=NativePlanetkillerUse.Branch.PATHER;
                if (planetkillerUse.compatible(sender,handoff.effect(),branch,handoff.target(),handoff.role())
                        && patherPlanetkiller.authorize(sender,CoopGuestMirrorHandle.current(sender),handoff)
                        && planetkillerUse.reserve(sender,handoff.effect(),branch,handoff.target(),handoff.role()))
                    send(sender, "PATHER_PK_ALLOWED", key, handoff.wire());
            }
            case "PATHER_PK_PROOF" -> {
                var handoff = NativePatherPlanetkiller.Handoff.read(body);
                var branch=NativePlanetkillerUse.Branch.PATHER;
                if (!planetkillerUse.matches(sender,handoff.effect(),branch,handoff.target(),handoff.role())
                        && (!patherPlanetkiller.recognizes(sender,handoff)
                        || !planetkillerUse.reserve(sender,handoff.effect(),branch,handoff.target(),handoff.role()))) return;
                if (patherPlanetkiller.prove(sender,handoff)) {
                    planetkillerUse.completed(sender,handoff.effect(),branch,handoff.target(),handoff.role());
                    send(sender,"PATHER_PK_APPLIED",key,handoff.wire());
                }
            }
            case "EXECUTOR_TRUCE_REQUEST" -> {
                var agreement = NativeExecutorTruce.Agreement.read(body);
                var branch=NativePlanetkillerUse.Branch.EXECUTOR;
                if (planetkillerUse.compatible(sender,agreement.effect(),branch,agreement.target(),agreement.post())
                        && executorTruce.allowed(sender,CoopGuestMirrorHandle.current(sender),agreement)
                        && planetkillerUse.reserve(sender,agreement.effect(),branch,agreement.target(),agreement.post()))
                    send(sender,"EXECUTOR_TRUCE_ALLOWED",key,agreement.wire());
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

    private void syncCareerView(String sender, String key, Map<String, Object> body, BooleanSupplier transportProven,
                                CoopAutosaveObservation.Delivery observation) {
        boolean producedPage=replyView(sender,key,body);
        coop.presence.Flight.log("CAREER","SYNC_VIEW","RETURN","INFO",producedPage?"PAGE_RETURNED":"NO_NEW_PAGE","","",sender,"","generated",producedPage,"sideEffect","VIEW_ONLY","rebuildable","UNKNOWN");
        if(observation!=null)observation.reply=producedPage?"PAGE_CALL_RETURNED":"NO_NEW_PAGE";
        if (session.lobbyReleased()) {
            if (body.get("coreAdminVersion") instanceof Number version && version.intValue()==1) {
                var governors=coreGovernors.snapshot(sender);if (!governors.isEmpty()) send(sender,"CORE_GOVERNORS",key,governors);
            }
            if(nexMissions!=null && body.containsKey("assignedEndings")) {
                var endings=nexMissions.assignedEndings();
                if(!endings.equals(body.get("assignedEndings"))) send(sender,"NEX_ASSIGNED_ENDINGS",key,Map.of("ids",endings));
            }
            if(nexMissions!=null && body.containsKey("stabilityState")) {
                var state=nexMissions.stabilityState(sender,body);if(!state.isEmpty())send(sender,"NEX_STABILITY_RESULT",key,state);
            }
            if(nexMissions!=null && body.containsKey("governmentState")) {
                var state=nexMissions.governmentState(sender,body);if(!state.isEmpty())send(sender,"NEX_GOVERNMENT_RESULT",key,state);
            }
            if (mercPatrolPackage != null) send(sender,NexMercPatrolPackage.STATE,key,mercPatrolPackage.status(sender));
            if (nexMissions!=null && body.get("fragmentsVersion") instanceof Number version && version.intValue()==1)
                send(sender,NexFragmentsSupport.STATE,key,nexMissions.fragmentsState(sender,body.get("fragmentsDeployed")));
            if(nexMissions!=null && (body.containsKey("decivSite") || body.containsKey("decivVersion"))) {
                var state=nexMissions.decivState(sender);if(!state.isEmpty())send(sender,"NEX_DECIV_STATE",key,state);
            }
            if(body.get("accordsVersion") instanceof Number version && version.intValue()==1)send(sender,"COLONY_ACCORDS",key,colonyAccords.state());
            if (body.get("patherTitheVersion") instanceof Number version && version.intValue() == 1) {
                for (var protection : patherTithes.snapshots(sender)) send(sender,"PATHER_TITHE_PASSES",key,protection);
            }
            if (body.get("pirateProtectionVersion") instanceof Number version && version.intValue() == 1) {
                var protection=pirateProtection.snapshot();
                if(!protection.isEmpty())send(sender,"PIRATE_PROTECTION_STATUS",key,protection);
            }
            if (personalOutposts != null && body.get("nexOutpostsVersion") instanceof Number version && version.intValue() == 1) {
                var stations = personalOutposts.snapshot(sender);
                if (!stations.isEmpty()) send(sender,NexPersonalOutposts.STATE,key,stations);
            }
            if (body.get("wormholeAnchorVersion") instanceof Number version && version.intValue() == 1) {
                for (var anchors : wormholeAnchors.snapshots())
                    send(sender,CareerWormholeAnchors.STATE,key,anchors);
            }
            for (var page : surveys.host(sender, body)) send(sender, "PERSONAL_SURVEYS", key, page);
            String flockSite=StrayFlockTransport.spentSite(sector);
            if (!flockSite.isEmpty()) send(sender,"STRAY_FLOCK_SPENT_SITE",key,Map.of("site",flockSite,"refuge",flockRefuge.snapshot()));
            var lockerPage = legacyLockers.requestedPage(sender);
            if (!lockerPage.isEmpty()) send(sender, LegacyLockerClaims.PAGE, key, lockerPage);
            var scans=topography.authority(sender,key,clock.getAsLong(),body);if(!scans.isEmpty())send(sender,"TOPOGRAPHY_PROGRESS",key,scans);
            var deployment = gateHauler.snapshot();
            if (!deployment.isEmpty()) send(sender, CareerGateHauler.SNAPSHOT, key, deployment);
            for (var facility : facilityConstruction.snapshot(CoopGuestMirrorHandle.current(sender)))
                send(sender,CareerFacilityConstruction.STATE,key,Map.of("spawn",facility.spawn(),"condition",facility.condition()));
            for (var dismantled : SharedFacilitySalvage.snapshot(sector,CoopGuestMirrorHandle.current(sender)))
                send(sender,SharedFacilitySalvage.STATE,key,dismantled);
            var gateWrecks = AcademyGateDerelict.snapshot(sector, CoopGuestMirrorHandle.current(sender));
            if (!gateWrecks.isEmpty()) send(sender, AcademyGateDerelict.MESSAGE, key, gateWrecks);
            var lanes=slipsurges.snapshot(body);
            if (!lanes.isEmpty()) send(sender,"SLIPSURGE_TERRAIN",key,lanes);
            var knowledge = new LinkedHashMap<>(RoomStoryUnlocks.acceptFindingsAndSnapshot(sector, sender, body));
            coop.presence.Flight.log("CAREER","SYNC_FINDINGS","RETURN","INFO","SNAPSHOT_TAKEN","","",sender,"","count",knowledge.size(),"sideEffect","UNKNOWN","rebuildable","UNKNOWN");
            AcademyReception.snapshot(sector,sender,knowledge);
            janusAccess.snapshot(sender, body, knowledge, entitlements,
                    body.containsKey("janusInstallation") && transportProven.getAsBoolean());
            if (!knowledge.isEmpty()) send(sender, "STORY_UNLOCKS", key, knowledge);
            var eventideGrant = missions.guestEventideGrant(sender);
            if (eventideGrant != null) send(sender, "EVENTIDE_GUEST_GRANT", key, eventideGrant.wire());
            var kantaGrant = kantaParleyHost.offer(sender, CoopGuestMirrorHandle.current(sender));
            if (kantaGrant != null) send(sender, "KANTA_PARLEY_GRANT", key, kantaGrant.wire());
            var favor = kantaFavorHost.snapshot(sender);
            if (!favor.isEmpty()) send(sender, NativeKantaFavor.STATE, key, favor);
            send(sender, NativePilgrimageStart.VIEW, key, NativePilgrimageStart.view(sector, sender));
            send(sender, NativeKnightStart.VIEW, key, NativeKnightStart.view(sector, sender));
            send(sender, FalseIdolsOpening.VIEW, key, FalseIdolsOpening.view(sector, sender));
            var magecGrant = magecPassage.offer(sender, CoopGuestMirrorHandle.current(sender));
            if (magecGrant != null) send(sender, AcademyMagecPassage.GRANT, key, magecPassage.grantMessage(magecGrant));
            var hamatsuPatrol=HamatsuReturn.pursuit(sector,sender);
            if (!hamatsuPatrol.isEmpty()) send(sender,"HAMATSU_PATROL",key,hamatsuPatrol);
            replayDiktatReceipts(sender, key);
        }
        for(var effect:transfers.pending(sender)){
            if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","SYNC_EFFECT","BEFORE","INFO","EXISTING_PENDING",effect.id(),"",sender,"","pending",true,"subtype","EFFECT","sideEffect","TRANSPORT_ATTEMPT");
            send(sender,"EFFECT",key,transfers.transport(effect));
        }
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

    private void receiveHostCareer(String sender, String key, String kind, Map<String, Object> body,long sequence,BooleanSupplier transportProven) {
        if (kind.startsWith("DIKTAT_")) {
            if (diktatGuest != null && session.lobbyReleased()) receiveHostDiktat(sender, key, kind, body);
            return;
        }

        if ("STORY_UNLOCKS".equals(kind)) {
            if (connectedGuest(sector)) {
                RoomStoryUnlocks.applyRemoteSnapshot(sector, body);
                janusAccess.receive(player(), body);
                AcademyReception.apply(sector,player(),body);
            }
            return;
        }
        switch (kind) {
            case SpySatMissionSites.STATE -> {
                if(connectedCareerGuest(sector) && sequence>spySatelliteSequence) {
                    SpySatMissionSites.mirror(sector,body);
                    spySatelliteSequence=sequence;
                }
            }
            case AcademyGateDerelict.MESSAGE -> {
                if (connectedGuest(sector)) AcademyGateDerelict.receive(sector, player(), body);
            }
            case DebrisTransmitter.DONE -> {
                if(connectedCareerGuest(sector) && lease.equals(key) && transportProven.getAsBoolean()){
                    if(body.get("record") instanceof String record){
                        DebrisTransmitter.apply(sector,record);
                        if("yes".equals(body.get("direct"))) notice=transmitterResult(record);
                    } else notice=Objects.toString(body.get("error"),"发射器待核对");
                    if((body.containsKey("direct")||body.containsKey("error")) && sector.getCampaignUI()!=null)
                        sector.getCampaignUI().addMessage(notice);
                }
            }
            case DebrisFirstVisit.REPLY -> {
                if (connectedCareerGuest(sector) && transportProven.getAsBoolean()) {
                    var result=firstVisit.reply(sector,key,body,clock.getAsLong());
                    if (result!=null) notice=result;
                }
            }
            case DebrisNativeResume.OFFER -> {
                if (connectedGuest(sector) && lease.equals(key) && session.lobbyReleased() && transportProven.getAsBoolean()
                        && body.get("reservation") instanceof Map<?,?>)
                    fleetRecovery.offered(key,coop.compat.CoopNexCommandLedger.map(body.get("reservation")));
            }
            case CareerFleetRecovery.DEBIT_NOTICE -> {
                if (connectedGuest(sector) && lease.equals(key) && session.lobbyReleased()
                        && session.handshakeValidated() && service.isPeerConnected(sender) && transportProven.getAsBoolean())
                    fleetRecovery.continueDebit(body,this::pullArchive);
            }
            case CareerFleetRecovery.PART -> {
                if (connectedGuest(sector)) {
                    String result=fleetRecovery.accept(player(),session.seedString(),body,this::pullArchive,
                            () -> lease.equals(key) && session.lobbyReleased() && session.handshakeValidated()
                                    && service.isPeerConnected(sender) && transportProven.getAsBoolean());
                    if (result!=null) {notice=result;refresh=0;}
                }
            }
            case GuestMercenaryPatrolReport.ACK -> {
                if (body.get("id") instanceof String id)
                    CareerBoard.table(sector.getPersistentData(),"mercenaryPatrolPending."+CareerBoard.hash(player())).remove(id);
            }
            case SharedWreckSalvage.RESULT -> {if(connectedCareerGuest(sector))SharedWreckSalvage.result(sector,player(),body);}
            case SharedDebrisSalvage.RESULT -> { if (connectedCareerGuest(sector)) debrisSalvage.result(body); }
            case SharedDebrisSalvage.STATE -> { if (connectedCareerGuest(sector)) debrisSalvage.applySnapshot(body); }
            case CoopNearbyDistress.SIGNALS -> { if (connectedCareerGuest(sector)) CoopNearbyDistress.applySignals(sector, body); }
            case CoopDistressDecoys.STATE -> { if (connectedCareerGuest(sector)) CoopDistressDecoys.apply(sector, player(), body); }
            case CoopDistressDecoys.RESULT -> {
                if (connectedCareerGuest(sector) && CoopDistressDecoys.result(sector, player(), body)) {
                    notice = switch ((String) body.get("status")) {
                        case "triggered" -> "残骸的发信器已向附近发出信号。";
                        case "moved" -> "未能从当前位置核对发信器。请靠近原残骸后重新探索。";
                        default -> "这处发信器已经触发或失效。";
                    };
                }
            }
            case CoopNearbyDistress.REPLY -> {
                if (connectedCareerGuest(sector) && body.get("notice") instanceof String reason) {
                    var ui = sector.getCampaignUI();
                    var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
                    if (dialog != null && dialog.getInteractionTarget() instanceof com.fs.starfarer.api.campaign.CampaignFleetAPI target
                            && Objects.equals(body.get("fleet"), target.getMemoryWithoutUpdate().getString(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG)))
                        dialog.getTextPanel().addPara(reason);
                    else notice = reason;
                }
            }
            case SharedBlueprintLeads.ACK -> { if (connectedCareerGuest(sector)) blueprintLeads.acknowledge(body); }
            case SharedBlueprintLeads.STATE -> { if (connectedCareerGuest(sector)) blueprintLeads.mirror(body); }
            case SharedGalatiaTutorial.STATE -> { if (connectedCareerGuest(sector)) sharedGalatia.apply(player(), body); }
            case "ANCIENT_SITES" -> {if (connectedGuest(sector) && session.lobbyReleased()) NativeExplorationSites.apply(sector, body);}
            case CareerGateHauler.SNAPSHOT -> { if (connectedGuest(sector) && session.lobbyReleased()) CareerGateHauler.apply(sector, body); }
            case CareerFacilityConstruction.STATE -> {
                if (connectedCareerGuest(sector) && body.get("spawn") instanceof String spawn && spawn.length() <= 4096
                        && body.get("condition") instanceof String condition && condition.length() <= 128)
                    CareerFacilityConstruction.applySnapshot(sector,coop.campaign.CoopWorldEntitySpawn.decode(spawn),
                            coop.campaign.CoopObjectiveCondition.decode(condition));
            }
            case SharedFacilitySalvage.STATE -> { if (connectedCareerGuest(sector)) SharedFacilitySalvage.apply(sector,body); }
            case "PERSONAL_SURVEYS" -> {if(connectedGuest(sector) && session.lobbyReleased())surveys.guest(body);}
            case "STRAY_FLOCK_SPENT_SITE" -> {
                if (connectedGuest(sector) && session.lobbyReleased() && body.get("site") instanceof String site && site.length()<=200) {
                    StrayFlockTransport.mirrorSpentSite(sector,site);
                    StrayFlockRefuge.mirror(sector,site,body.get("refuge"));
                }
            }
            case LegacyLockerClaims.PAGE -> {
                if (connectedCareerGuest(sector) && legacyLockerMarket.equals(body.get("market"))
                        && body.get("page") instanceof Number page && page.longValue() >= 0 && page.longValue() < 8192) {
                    legacyLockerPage = page.intValue();
                    refresh = 0;
                }
            }
            case "TOPOGRAPHY_PROGRESS" -> {if(connectedGuest(sector) && session.lobbyReleased())topography.apply(body);}
            case "COLONY_ACCORDS" -> {if(connectedGuest(sector) && session.lobbyReleased())CareerColonyAccords.mirror(sector,key,body);}
            case "PATHER_TITHE_PASSES" -> {if(connectedCareerGuest(sector))patherTithes.mirror(sequence,body);}
            case "PIRATE_PROTECTION_STATUS" -> {if(connectedCareerGuest(sector))CrisisPirateProtection.mirror(sector,body);}
            case NexPersonalOutposts.STATE -> {if(connectedCareerGuest(sector) && NexInvasionReceipts.enabled(sector))NexPersonalOutposts.mirror(sector,player(),body);}
            case CareerWormholeAnchors.STATE -> {if(connectedCareerGuest(sector))CareerWormholeAnchors.mirror(sector,body);}
            case "NEX_ASSIGNED_ENDINGS" -> {
                if(connectedGuest(sector) && NexInvasionReceipts.enabled(sector) && body.get("ids") instanceof List<?> ids
                        && ids.size()<=4 && ids.stream().allMatch(id -> id instanceof String && NexMissionWork.ENDING_OPTIONS.containsValue(id)))
                    assignedEndings=ids.stream().map(String.class::cast).distinct().sorted().toList();
            }
            case "NEX_GOVERNMENT_RESULT" -> {if(connectedGuest(sector) && NexInvasionReceipts.enabled(sector))NexColonyAdministration.mirror(sector,body);}
            case NexMercPatrolPackage.STATE -> {
                if (connectedCareerGuest(sector) && NexInvasionReceipts.enabled(sector)) NexMercPatrolPackage.mirror(sector,body);
            }
            case NexFragmentsSupport.STATE -> {
                if (connectedCareerGuest(sector) && NexInvasionReceipts.enabled(sector)) NexFragmentsSupport.mirror(sector,body);
            }
            case "NEX_STABILITY_RESULT" -> {if(connectedGuest(sector) && NexInvasionReceipts.enabled(sector))NexStabilityPackages.mirror(sector,body);}
            case "NEX_DECIV_STATE" -> {
                if(connectedCareerGuest(sector) && NexInvasionReceipts.enabled(sector)) {
                    NexDecivRevival.mirror(sector,body);
                    NexDecivView.apply(sector,body);
                }
            }
            case "CORE_GOVERNORS" -> {if (connectedGuest(sector) && session.lobbyReleased()) coreGovernors.apply(body);}
            case "SLIPSURGE_TERRAIN" -> {if (connectedGuest(sector) && session.lobbyReleased()) slipsurges.apply(key,body);}
            case "NEX_MINING_STATE" -> {if(nexMining!=null && connectedGuest(sector))nexMining.apply(body);}
            case MCB_REPLY -> acceptBountyReply(body);
            case "ACK" -> acceptActionReceipt(body);
            case "EFFECT" -> applyHostEffect(sender, key, body);
            case "PAGE" -> receivePage(body);
            case "PK_DELIVERY_ALLOWED", "PATHER_PK_ALLOWED", "PATHER_PK_APPLIED", "EXECUTOR_TRUCE_ALLOWED", "EXECUTOR_TRUCE_RECEIVED", "PK_CANCEL_RESULT" ->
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
        String result=transfers.applyHosted(player(),effect,(String)body.get("assetAuthority"),sector.getPlayerFleet());
        if(!result.equals("WAIT")){
            coop.presence.Flight.log("CAREER","EFFECT_LOCAL","RETURN","INFO","ACK_PENDING",effect.id(),"",effect.player(),"","outcome",coop.presence.Flight.outcome(result));
            send(sender,"EFFECT_ACK",key,Map.of("id",effect.id(),"status",result));
            coop.presence.Flight.log("CAREER","EFFECT_ACK_TX","RETURN","INFO","SEND_RETURNED",effect.id(),"",effect.player(),"","outcome",coop.presence.Flight.outcome(result));
        }else coop.presence.Flight.log("CAREER","EFFECT_LOCAL","RETURN","HOLD","WAIT",effect.id(),"",effect.player(),"","outcome","WAIT","ack",false);
    }

    private void acceptActionReceipt(Map<String, Object> body) {
        String completed = pending.remove(body.get("request"));
        if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","ACT_ACK","READ","INFO",completed==null?"UNMATCHED":"PENDING_REMOVED",body.get("request") instanceof String request?request:"","","","","outcome",coop.presence.Flight.outcome(body.get("result") instanceof String value?value:null),"matched",completed!=null);
        coop.net.CoopCareerCutTrace.business(completed==null?"ACK_UNMATCHED":"ACK_MATCHED",session.localPlayerId(),body);
        if (completed == null) return;
        if (isCommissionCommand(CoopJson.parseObject(completed))) {
            received.invalidate();
        }
        notice = (String) body.get("result");
        commissionContact.showReceipt(sector, body.get("request"), notice);
        if(coop.presence.Flight.on()) coop.presence.Flight.log("CAREER","ACT_DISPLAY","RETURN","INFO","HANDLER_RETURNED",body.get("request") instanceof String id?id:"","","","","outcome",coop.presence.Flight.outcome(notice));
        refresh = 0;
    }

    private void receiveHostStory(String kind, Map<String, Object> body) {
        if ("HAMATSU_PATROL".equals(kind) && connectedGuest(sector) && session.lobbyReleased())
            HamatsuReturn.mirrorPursuit(sector,player(),body);
        if ("EVENTIDE_GUEST_GRANT".equals(kind) && session.lobbyReleased()
                && eventideGuest.receive(player(), NativeEventideRelay.Grant.read(body))) {
            if (eventideGuest.install()) notice = "原版舞会邀请已就绪。重新停靠事件湖可打开邀请";
        }
        if ("EVENTIDE_GUEST_COMPLETE".equals(kind)
                && eventideGuest.acknowledge(player(), NativeEventideRelay.Proof.read(body))) {
            notice = "事件湖的原版结局已在共享战役登记";
        }
        if (NativeEventideBarInvitation.REPLY.equals(kind) && body.get("request") instanceof String request
                && body.get("result") instanceof String result && eventideGuest.acknowledgeBarInvitation(request)) {
            notice = result;
            received.invalidate();
            refresh = 0;
        }
        if (CareerGateMessages.CONFIRMED.equals(kind)) gateMessages.receiveConfirmation(body);
        if ("KANTA_PARLEY_GRANT".equals(kind) && session.lobbyReleased())
            kantaParleyGuest.receive(player(), NativeKantaParley.Grant.read(body));
        if ("KANTA_PARLEY_CONFIRMED".equals(kind))
            kantaParleyGuest.acknowledge(NativeKantaParley.Proof.read(body));
        if (NativeKantaFavor.STATE.equals(kind) && session.lobbyReleased()) kantaFavorGuest.receive(body);
        if (NativePlanetkillerStart.REPLY.equals(kind) && session.lobbyReleased()) receivePlanetkillerLead(body);
        if (NativePilgrimageStart.VIEW.equals(kind) && session.lobbyReleased()) NativePilgrimageStart.project(sector, body);
        if (NativeKnightStart.VIEW.equals(kind) && session.lobbyReleased()) NativeKnightStart.project(sector, body);
        if (FalseIdolsOpening.VIEW.equals(kind) && session.lobbyReleased()) FalseIdolsOpening.project(sector, body);
        if (FalseIdolsOpening.REPLY.equals(kind) && session.lobbyReleased()) {
            var outbox = falseIdolsOutbox();
            String raw = outbox.get("decision");
            if (raw != null && FalseIdolsOpening.Decision.read(CoopJson.parseObject(raw)).id().equals(body.get("id"))) {
                outbox.remove("decision", raw);
                String result = (String) body.get("result");
                notice = switch (result) {
                    case "ACCEPTED" -> "已接取伪像，请从生涯情报接博恩纽登舰。";
                    case "DEFERRED" -> "可在基列通讯录联系博恩纽，继续讨论委托。";
                    default -> "博恩纽的接洽条件或房间委托已变化。";
                };
                received.invalidate();
                refresh = 0;
            }
        }
        if (NativeKnightStart.REPLY.equals(kind) && session.lobbyReleased()) {
            var request = NativeKnightStart.Request.read(body);
            String step = request.step().name();
            var outbox = knightOutbox();
            String raw = outbox.get(step);
            if (raw != null && request.equals(NativeKnightStart.Request.read(CoopJson.parseObject(raw)))) {
                outbox.remove(step, raw);
                notice = !"DONE".equals(body.get("result")) ? "雅斯皮斯的会面或委托条件已变化"
                        : request.step() == NativeKnightStart.Step.AUDIENCE ? "现在可在基列通讯录联络雅斯皮斯" : "已接取游侠骑士，预付款将发给本人";
                received.invalidate();
                refresh = 0;
            }
        }
        if (VolturnStart.REPLY.equals(kind) && session.lobbyReleased()) {
            var outbox = volturnOutbox();
            String raw = outbox.get("passage");
            if (raw != null && VolturnStart.Passage.read(CoopJson.parseObject(raw)).request().equals(body.get("request"))) {
                outbox.remove("passage", raw);
                notice = "ACCEPTED".equals(body.get("result")) ? "乘客已登记，请从生涯情报继续护送" : "伏尔图恩委托或接洽条件已变化";
                received.invalidate();
                refresh = 0;
            }
        }
        if (UsurpersOpening.REPLY.equals(kind) && session.lobbyReleased()) {
            var outbox = usurpersOutbox();
            String raw = outbox.get("proposal");
            if (raw != null && UsurpersOpening.Proposal.read(CoopJson.parseObject(raw)).request().equals(body.get("request"))) {
                outbox.remove("proposal", raw);
                if ("ACCEPTED".equals(body.get("result"))) {
                    sector.getMemoryWithoutUpdate().set(UsurpersOpening.PROPOSAL, true);
                    notice = "已登记拉姆会面坐标，参见生涯情报";
                } else {
                    notice = "拉姆的会面条件或房间委托已变化";
                }
                received.invalidate();
                refresh = 0;
            }
        }
        if (NexCaptiveOpening.REPLY.equals(kind) && session.lobbyReleased() && NexInvasionReceipts.enabled(sector)) {
            var outbox = captiveOpeningOutbox();
            String raw = outbox.get("decision");
            if (raw != null && NexCaptiveOpening.Decision.read(CoopJson.parseObject(raw)).id().equals(body.get("id"))) {
                outbox.remove("decision",raw);
                String result = (String)body.get("result");
                var memory = sector.getMemoryWithoutUpdate();
                if ("UNAVAILABLE".equals(result)) memory.unset(NexCaptiveOpening.SEEN);
                else memory.set(NexCaptiveOpening.SEEN,true);
                notice = switch (result) {
                    case "ACCEPTED" -> "已接取被俘核心。请查看原目标市场及联机生涯情报。";
                    case "DECLINED" -> "已向异响回绝被俘核心委托。";
                    case "TAKEN" -> "异响已收到房间内的另一份答复。";
                    default -> "异响的报价条件有变，请回酒馆重新查看。";
                };
                received.invalidate();
                refresh = 0;
            }
        }
        if (NativePilgrimageStart.REPLY.equals(kind) && session.lobbyReleased()) {
            var outbox = pilgrimageOutbox();
            String raw = outbox.get("introduction");
            if (raw != null && NativePilgrimageStart.Introduction.read(CoopJson.parseObject(raw)).request().equals(body.get("request"))) {
                outbox.remove("introduction", raw);
                notice = "ACCEPTED".equals(body.get("result")) ? "已接取卢德朝圣，参访记录见生涯情报"
                        : "圣地入口或房间的朝圣任务已变化";
                received.invalidate();
                refresh = 0;
            }
        }
        if (AcademyMagecPassage.GRANT.equals(kind) && session.lobbyReleased())
            magecPassage.receive(player(), AcademyMagecPassage.Route.read(body), "true".equals(body.get("sourceScanned")));
        if (AcademyMagecPassage.CONFIRMED.equals(kind))
            magecPassage.acknowledge(AcademyMagecPassage.Route.read(body));
    }

    private void receivePlanetkillerLead(Map<String, Object> body) {
        var outbox = planetkillerLeadOutbox();
        String saved = outbox.get("lead");
        if (saved == null) return;
        var lead = NativePlanetkillerStart.PatherLead.read(CoopJson.parseObject(saved));
        if (!lead.request().equals(body.get("request"))) return;
        notice = switch ((String) body.get("result")) {
            case "ACCEPTED" -> "已接取找回行星杀手的原版委托";
            case "TAKEN" -> "行星杀手的委托已登记";
            case "NEXUS_GONE" -> "原余晖巢穴已经失效";
            case "INELIGIBLE" -> "左径指挥官或本人殖民地的活动状态已变化";
            default -> null;
        };
        if (notice == null) return;
        if ("ACCEPTED".equals(body.get("result")) && "LIE".equals(lead.promise())) {
            var memory = sector.getCharacterData().getMemoryWithoutUpdate();
            if (!memory.getBoolean("$pkRecoveryLiedToPather")) {
                memory.set("$ethosLiar", memory.getInt("$ethosLiar") + 1);
                memory.set("$pkRecoveryLiedToPather", true);
            }
        }
        outbox.remove("lead", saved);
        received.invalidate();
        refresh = 0;
    }

    private void receivePlanetkillerResult(String kind, Map<String, Object> body) {
        if ("PK_CANCEL_RESULT".equals(kind)) {
            var cancellation=NativePlanetkillerUse.Cancellation.read(body);
            if ("PROOF_REQUIRED".equals(body.get("result")) && cancellation.equals(planetkillerUse.pendingCancellation(player()))) {
                notice="房主尚未核实原件。请将原件留在本人货舱，凭据可读后将继续核对本次预约。";
            } else if (planetkillerUse.receivedCancellation(player(),cancellation))
                notice="CANCELED".equals(body.get("result"))?"预约已撤回，可另选交付对象":"原件或原生交易已有变化，预约待核";
        }
        if ("PK_DELIVERY_ALLOWED".equals(kind)) {
            var offer=NativePlanetkillerUse.Offer.read(body);
            if (offer.equals(requestedDelivery)) {
                allowedDelivery=offer;
                notice="房主已核对本次原件交易，请再次确认交付";
            }
        }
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

    private boolean replyView(String owner, String key, Map<String, Object> request) {
        var page = published.reply(owner, request, () -> {
            ensureScan(clock.getAsLong());
            return capture(owner);
        });
        if (page != null) send(owner, "PAGE", key, page);
        return page != null;
    }

    private void receivePage(Map<String, Object> body) {
        var update = received.accept(body);
        if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","PAGE_STATE","RETURN","INFO",update.status().name(),"","","","","complete",update.status().name().equals("COMPLETE"),"before",visible.size());
        switch (update.status()) {
            case IGNORED -> { }
            case MORE -> refresh = 0;
            case BAD_DIGEST -> {
                refresh = 0;
                throw new IllegalArgumentException("view digest");
            }
            case COMPLETE -> {
                visible = update.cards();
                if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","VISIBLE_ASSIGNED","WRITE","OK","LOCAL_LIST","","","","","count",visible.size(),"written",true,"sideEffect",true,"visible",true);
                AcademyGateBlockadeCombat.project(sector, player(), visible);
                for (var card : visible) {
                    if (PersonalCommissions.ownsCard(player(), card) && !awaitingCommissionDecision())
                        PersonalCommissions.project(sector, card);
                }
            }
        }
    }
}
