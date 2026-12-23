package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.intel.AnalyzeEntityMissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryMissionIntel;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.academy.GACelestialObject;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAOutpost;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATalkToBaird;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATransverseJump;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAReturnHamatsu;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.RaidSecretOutpostMission;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicPilgrimsPath;
import com.fs.starfarer.api.impl.campaign.missions.SwordOfEventide;
import com.fs.starfarer.api.impl.campaign.missions.RecoverAPlanetkiller;
import com.fs.starfarer.api.impl.campaign.missions.ProcurementMission;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import com.fs.starfarer.api.impl.campaign.missions.SmugglingMission;
import com.fs.starfarer.api.impl.campaign.missions.ANewHope;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import coop.career.CareerBoard.Card;
import coop.career.NativeMissionChoice.NativeReply;
import coop.career.CareerBoard.Choice;
import coop.compat.CoopNativeOptionConfirmation;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.rewards.CoopMissionPolicy;
import coop.util.CoopLog;
import java.util.*;

/** Reads only visible native Intel. Choices are bound to a concrete mission, dialog, actor and option. */
final class NativeCareerMissions {
    private static final Map<String,Integer> PERSONAL_MISSIONS = Map.ofEntries(
            Map.entry("com.fs.starfarer.api.impl.campaign.missions.CheapCommodityMission", 6),
            Map.entry("com.fs.starfarer.api.impl.campaign.missions.HandMeDownFreighter", 6),
            Map.entry("com.fs.starfarer.api.impl.campaign.missions.PirateSystemBounty", 5),
            Map.entry("com.fs.starfarer.api.impl.campaign.missions.SurplusShipHull", 6),
            Map.entry("com.fs.starfarer.api.impl.campaign.missions.SecurityCodes", 5),
            Map.entry("com.fs.starfarer.api.impl.campaign.missions.HijackingMission", 6),
            Map.entry("exerelin.campaign.intel.missions.GroundBattleTutorial", 10),
            Map.entry("exerelin.campaign.intel.missions.BuildStation", 11),
            Map.entry("exerelin.campaign.intel.missions.ConquestMissionContact", 10),
            Map.entry("exerelin.campaign.intel.missions.SupplyRebellion", 10),
            Map.entry("exerelin.campaign.intel.missions.remnant.OmegaWeapons", 11),
            Map.entry("exerelin.campaign.intel.missions.remnant.RemnantCustomProductionContract", 6),
            Map.entry("exerelin.campaign.intel.missions.remnant.RemnantSurplusShipHull", 6),
            Map.entry("exerelin.campaign.intel.missions.remnant.SellAICore", 6),
            Map.entry("exerelin.campaign.intel.missions.BuyShip", 6),
            Map.entry("exerelin.campaign.intel.missions.Nex_DisruptIndustry", 5),
            Map.entry("exerelin.campaign.intel.missions.MilitarySystemBounty", 5),
            Map.entry("exerelin.campaign.intel.missions.Nex_TacticallyBombardColony", 5));
    private static final Map<String,Integer> OTHER=Map.ofEntries(
            Map.entry("com.fs.starfarer.api.impl.campaign.missions.SmugglingMission",5),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.misc.GateHaulerIntel",5),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.misc.WormholeIntel",5),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.bar.events.PlanetaryShieldIntel",5),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.group.TTMercenaryAttack",8),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.group.TTMercenaryReversedAttack",8),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.events.ttcr.TriTachyonCommerceRaiding",8),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel",8),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel",8),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel",8),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI",8),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.group.PerseanLeaguePunitiveExpedition",8),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.group.PerseanLeagueBlockade",8),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.group.SindrianDiktatPunitiveExpedition",8),
            Map.entry("com.fs.starfarer.api.impl.campaign.intel.group.KnightsOfLuddTakeoverExpedition",8),
            Map.entry("exerelin.campaign.intel.Nex_PunitiveExpeditionIntel",8),
            Map.entry("exerelin.campaign.intel.hostileactivity.NexHostileActivityEventIntel",8),
            Map.entry("exerelin.campaign.intel.hostileactivity.PoliceRaidFGI",8),
            Map.entry("exerelin.campaign.intel.fleets.NexBlockadeFGI",8),
            Map.entry("exerelin.campaign.intel.diplomacy.AllianceOfferIntel",9),
            Map.entry(NexDiplomacyOutcomes.TYPE,9),
            Map.entry("exerelin.campaign.intel.groundbattle.GroundBattleIntel",10),
            Map.entry(NexAuthorizedInvasion.GROUND_BATTLE_TYPE,10),
            Map.entry(NexDirectConquest.TYPE,10),
            Map.entry("exerelin.campaign.intel.missions.remnant.RemnantCustomBounty",11),
            Map.entry("exerelin.campaign.intel.missions.remnant.RemnantDeadDropMission",11));
    static final String REFERENCES="coop.career.nativeIdentity.v1";
    static final String OWNERS="coop.career.owners.v1";
    private final SectorAPI sector;
    private final String host;
    private final ResearchCustody custody;
    private final AcademyResearchFlow academyResearch;
    private final NexDiplomacyOutcomes diplomacyOutcomes;
    private final NativeSensorTask sensorTask;
    private final NativeProcurementHandoff procurement;
    private final NativeLegacyFreight freight;
    private final AcademyBairdFlow baird;
    private final AcademyFieldActions academyField;
    private final AcademyGateJourney gates;
    private final AcademyGateSurvey gateSurvey;
    private final AcademyKantaJourney kantaJourney;
    private final AcademyGateRaids gateRaids;
    private final AcademyMainStory academyMain;
    private final ZigguratInvestigation zigguratInvestigation;
    private final ZigguratDebrief zigguratDebrief;
    private final AcademySurveyIntroduction academySurvey;
    private final AcademyCoureuseLeads coureuse;
    private final AcademyCelestialPatrol celestialPatrol;
    private final NativeStoryWaypoints waypoints;
    private final VolturnPassage volturn;
    private final HamatsuReturn hamatsu;
    private final AcademyArtifactHandoff artifactHandoff;
    private final NativeFieldContracts fieldContracts;
    private final NativeRaidAssignments raidAssignments;
    private final MarketRaidContracts marketRaids;
    private final NativeCommodityProduction commodityProduction;
    private final NativePassengerContracts passengers;
    private final NativeSmugglingShipment smuggling;
    private final StrayFlockTransport flockTransport;
    private final NativeKnightField knightField;
    private final KnightPatherPatrol knightPatrol;
    private final FalseIdolsLead falseIdolsLead;
    private final Map<String,String> personalOwners;
    private final List<NativeMissionChoice> choiceHandlers;
    private final AcademyProbeMissionActions probes;
    private final AcademyVipMissionActions vipActions;
    private final AcademyRuinsMissionActions ruinsActions;
    private final NativePilgrimageActions pilgrimage;
    private final NativeContractMissions contracts;
    private final NativeAcademyProjectChoices academyProjects;
    private final AcademyKallichoreMissionActions kallichore;
    private final CareerTransfers transfers;
    private final CareerEntitlements entitlements;
    private final NativePilgrimVisits pilgrimVisits;
    private final NativeHesperusPayment hesperusPayment;
    private final NativePilgrimFinale pilgrimFinale;
    private final NativeEventideDuelExit eventideDuelExit;
    private final NativeEventideOutcome eventideOutcome;
    private final NativeEventideRelay.Host guestEventide;
    private final NativePlanetkillerCache planetkillerCache;
    private final java.util.function.Predicate<String> connected;
    private final java.util.function.BiPredicate<String,String> docked;
    private final java.util.function.LongSupplier now, grace;
    private final Set<Object> approvals=Collections.newSetFromMap(new IdentityHashMap<>());
    private String nativeActor;
    void accepted(Object mission) {
        if (!(mission instanceof IntelInfoPlugin intel)) return;
        if (group(mission.getClass().getName()) == 2) approvals.add(mission);
        if (PERSONAL_MISSIONS.containsKey(mission.getClass().getName())) {
            String actor = nativeActor == null ? host : nativeActor;
            String id = assignNativeMission(intel, actor);
            personalOwners.putIfAbsent(id, owners.get(id));
        }
    }

    private final NativeBountyFlow bounties;
    private final Map<String,IntelInfoPlugin> identities;
    private final Map<String,String> archive, owners, clicks, storyIdentities;
    private final Map<String,IntelInfoPlugin> active=new LinkedHashMap<>();
    private final Map<String,Card> live=new LinkedHashMap<>();
    private final Map<String,List<String>> crisisDetails = new HashMap<>();
    private final Set<String> failures=new HashSet<>();
    private final Map<String,String> dialogVersions=new HashMap<>();
    private InteractionDialogAPI dialog;
    private Object plugin;
    private SectorEntityToken target;

    @SuppressWarnings("unchecked")
    NativeCareerMissions(SectorAPI sector,String host,java.util.function.Predicate<String> connected,
                         java.util.function.LongSupplier now,java.util.function.LongSupplier grace,
                         CareerTransfers transfers,CareerEntitlements entitlements,
                         java.util.function.BiPredicate<String,String> docked){
        this(sector,host,connected,now,grace,transfers,entitlements,docked,(actor,market) -> false);
    }

    @SuppressWarnings("unchecked")
    NativeCareerMissions(SectorAPI sector,String host,java.util.function.Predicate<String> connected,
                         java.util.function.LongSupplier now,java.util.function.LongSupplier grace,
                         CareerTransfers transfers,CareerEntitlements entitlements,
                         java.util.function.BiPredicate<String,String> docked,
                         java.util.function.BiPredicate<String,String> sneakDock){
        this.sector=sector;this.host=host;this.connected=connected;this.now=now;this.grace=grace;this.custody=new ResearchCustody(sector.getPersistentData());
        this.entitlements=entitlements;
        artifactHandoff = new AcademyArtifactHandoff(sector, custody, this::present, this::actorFleet);
        personalOwners = CareerBoard.table(sector.getPersistentData(), "personalNativeMissions");
        hamatsu = new HamatsuReturn(sector, host, transfers, docked);
        raidAssignments = new NativeRaidAssignments(sector,transfers);
        marketRaids = new MarketRaidContracts(sector,host,transfers,this::actorFleet,docked,connected,now,grace);
        fieldContracts = new NativeFieldContracts(sector, host, transfers, this::actorFleet, docked);
        volturn = new VolturnPassage(sector, host, transfers, this::actorFleet, docked);
        this.transfers = transfers;
        this.pilgrimVisits = new NativePilgrimVisits(sector, entitlements, transfers);
        this.pilgrimFinale = new NativePilgrimFinale(sector, host, transfers, entitlements);
        this.eventideDuelExit = new NativeEventideDuelExit(sector);
        this.eventideOutcome = new NativeEventideOutcome(sector,host);
        this.guestEventide = new NativeEventideRelay.Host(sector);
        this.planetkillerCache = new NativePlanetkillerCache(sector, entitlements);
        var data=sector.getPersistentData();
        identities=(Map<String,IntelInfoPlugin>)data.computeIfAbsent(REFERENCES,k->new LinkedHashMap<String,IntelInfoPlugin>());
        commodityProduction = new NativeCommodityProduction(sector,identities);
        archive=CareerBoard.table(data,"history");owners=CareerBoard.table(data,"owners");clicks=CareerBoard.table(data,"choices");
        passengers = new NativePassengerContracts(sector,host,transfers,owners,this::actorFleet,docked,connected,now,grace);
        smuggling = new NativeSmugglingShipment(sector,host,transfers,owners,this::actorFleet,sneakDock,connected,now,grace);
        flockTransport = new StrayFlockTransport(sector,host,transfers,this::actorFleet,docked,owners);
        knightField=new NativeKnightField(sector,host,transfers,this::actorFleet,docked,owners);
        knightPatrol = new KnightPatherPatrol(sector, host, transfers, this::actorFleet, owners);
        falseIdolsLead = new FalseIdolsLead(sector,transfers,docked,this::actorFleet);
        hesperusPayment = new NativeHesperusPayment(pilgrimVisits, host, owners::get, this::actorFleet, docked);
        storyIdentities=CareerBoard.table(data,"storyIdentities");
        bounties = new NativeBountyFlow(sector, host, connected, this::actorFleet, entitlements, now, docked);
        baird = new AcademyBairdFlow(sector, transfers);
        this.docked = docked;
        academyResearch = new AcademyResearchFlow(sector, entitlements, custody, transfers, new ResearchMissions());
        diplomacyOutcomes = new NexDiplomacyOutcomes(sector, host);
        sensorTask = new NativeSensorTask(sector, host, transfers);
        procurement = new NativeProcurementHandoff(sector, host, transfers, connected, now, grace);
        freight = new NativeLegacyFreight(sector, host, transfers, actor -> host.equals(actor) || connected.test(actor),
                now, grace);
        vipActions = new AcademyVipMissionActions(sector, host, connected, this::actorFleet, docked, custody, transfers);
        probes = new AcademyProbeMissionActions(sector, host, connected, this::actorFleet, docked, custody, transfers, owners);
        ruinsActions = new AcademyRuinsMissionActions(sector, host, connected, this::actorFleet, custody, transfers, owners);
        pilgrimage = new NativePilgrimageActions(host, owners, this::actorFleet, docked, pilgrimVisits, hesperusPayment, pilgrimFinale);
        contracts = new NativeContractMissions(sensorTask, procurement, freight, this::actorFleet, docked);
        kallichore = new AcademyKallichoreMissionActions(sector, host, this::actorFleet, docked, owners, transfers);
        zigguratInvestigation = new ZigguratInvestigation(sector, transfers, docked);
        zigguratDebrief = new ZigguratDebrief(sector, transfers, docked);
        academyProjects = new NativeAcademyProjectChoices(sector, host, baird, this::actorFleet, kallichore,
                zigguratInvestigation, zigguratDebrief);
        waypoints = new NativeStoryWaypoints(sector, host, this::actorFleet, docked, transfers);
        academyField = new AcademyFieldActions(sector, host, this::actorFleet, docked);
        gates = new AcademyGateJourney(sector, transfers, docked);
        gateSurvey = new AcademyGateSurvey(sector, transfers);
        kantaJourney = new AcademyKantaJourney(sector, transfers, docked);
        gateRaids = new AcademyGateRaids(sector, transfers);
        academyMain = new AcademyMainStory(sector, transfers, docked);
        academySurvey = new AcademySurveyIntroduction(sector, transfers, docked);
        coureuse = new AcademyCoureuseLeads(sector, transfers, docked);
        celestialPatrol = new AcademyCelestialPatrol(sector, transfers, this::actorFleet);
        choiceHandlers = List.of(
                (player, card, action) -> chooseFalseIdolsLead(player,card,action),
                (player, card, action) -> smuggling.choose(card.id(),active.get(card.id()),player,action),
                (player, card, action) -> flockTransport.chooseBoarding(card.id(),active.get(card.id()),player,action),
                (player, card, action) -> knightField.choose(card.id(),active.get(card.id()),player,action),
                (player, card, action) -> passengers.choose(card.id(),active.get(card.id()),player,action),
                (player, card, action) -> marketRaids.execute(card.id(), active.get(card.id()), player, owners.get(card.id()), action),
                (player, card, action) -> hamatsu.execute(card.id(), active.get(card.id()), owners.get(card.id()), player, action),
                (player, card, action) -> fieldContracts.execute(card.id(), active.get(card.id()), owners.get(card.id()), player, action, dialog),
                (player, card, action) -> volturn.execute(card.id(), active.get(card.id()), owners.get(card.id()), player, action),
                (p, c, action) -> waypoints.execute(active.get(c.id()), owners.get(c.id()), p, action, dialog),
                (p, c, action) -> academyField.execute(p, active.get(c.id()), owners.get(c.id()), action),
                this::chooseGateVisit,
                this::chooseCoureuseLead,
                (player, card, choice) -> pilgrimage.chooseVisit(player, card, choice, active.get(card.id())),
                this::chooseDuelExit,
                (player, card, choice) -> pilgrimage.chooseFinale(player, card, choice, active.get(card.id())),
                this::chooseRecoveryTarget,
                (player, card, choice) -> pilgrimage.chooseShrine(player, card, choice, active.get(card.id()), dialog),
                (player, card, choice) -> kallichore.execute(player, card, choice, active.get(card.id())),
                (player, card, choice) -> contracts.execute(player, card, choice, active.get(card.id())),
                this::chooseEventideInvitation,
                (player, card, choice) -> vipActions.execute(player, card.id(), choice, active.get(card.id())),
                (player, card, choice) -> this.probes.execute(player, card, choice, active.get(card.id())),
                (player, card, choice) -> this.ruinsActions.execute(player, card, choice, active.get(card.id())),
                this::chooseAcademyAction,
                this::chooseZigguratAction,
                this::chooseCustodyAction,
                this::chooseBairdAction);
    }
    static String savedIdentity(SectorAPI sector, Object intel) {
        var data = sector.getPersistentData();
        if (data == null || !(data.get(REFERENCES) instanceof Map<?, ?> references)) return null;
        for (var entry : references.entrySet()) {
            if (entry.getValue() == intel && entry.getKey() instanceof String id) return id;
        }
        return null;
    }

    static int group(String cls){
        if("coop.career.CoopProductionContract".equals(cls))cls="com.fs.starfarer.api.impl.campaign.missions.CustomProductionContract";
        if("coop.career.CoopRemnantProductionContract".equals(cls))cls=ContactProduction.NEX;
        var profile=NativeStorySchema.schema(cls);
        if(profile!=null)return profile.group();
        var personal = PERSONAL_MISSIONS.get(cls);
        if (personal != null) return personal;
        if(cls.equals("com.fs.starfarer.api.impl.campaign.missions.CustomProductionContract")
                ||cls.equals("com.fs.starfarer.api.impl.campaign.missions.CommodityProductionMission"))return 6;
        var kind=CoopMissionPolicy.forClass(cls);
        if(kind!=null && kind!=CoopMissionPolicy.Kind.PRIVATE)return 5;
        if(coop.compat.CoopNexCrisisTarget.supports(cls))return 10;
        return OTHER.getOrDefault(cls,0);
    }
    static boolean near(CampaignFleetAPI fleet,SectorEntityToken site){
        if(fleet==null||site==null||fleet.getContainingLocation()==null||fleet.getContainingLocation()!=site.getContainingLocation()
                ||fleet.getLocation()==null||site.getLocation()==null)return false;
        float dx=fleet.getLocation().x-site.getLocation().x,dy=fleet.getLocation().y-site.getLocation().y;
        float range=Math.max(250f,fleet.getRadius()+site.getRadius()+100f);
        return dx*dx+dy*dy<=range*range;
    }
    Map<String,IntelInfoPlugin> activeIntel(){return Collections.unmodifiableMap(active);}
    void releaseBountyOffers(){
        bounties.release();
    }

    String prepareMilitaryBounty(String player, CoopMilitaryBountyOffers.Query query) {
        return bounties.prepareMilitary(player, query);
    }
    void observeRaid(String actor,coop.colony.CoopRaidOutcomeSync.Outcome outcome) {
        if (sector.getEconomy()==null || host.equals(actor) || !actor.equals(outcome.actingPlayerId())) return;
        var market=sector.getEconomy().getMarket(outcome.marketId());
        if (market!=null && near(actorFleet(actor),market.getPrimaryEntity())) {
            raidAssignments.raid(actor,market,outcome,identities,owners);
            CoopCommerceRetaliation.raid(sector, actor, outcome);
        }
    }
    void scan() {
        var manager = sector.getIntelManager();
        if (manager == null) return;
        resumeMission("pk-original-nexus", "the original planetkiller lead", () -> NativePlanetkillerStart.resume(sector));
        resumeMission("lpp-curate-introduction", "the original pilgrimage", () -> NativePilgrimageStart.resume(sector));
        resumeMission("lke-jaspis-commission", "the original Jaspis commission", () -> NativeKnightStart.resume(sector));
        resumeMission("anh-asharu-passage", "the original Asharu passage", () -> VolturnStart.resume(sector, volturn));
        resumeMission("sdtu-ram-proposal", "the original Ram proposal", () -> UsurpersOpening.resume(sector));
        resumeMission("bffi-bornanew-commission", "the original Bornanew commission", () -> FalseIdolsOpening.resume(sector));
        academyResearch.advances.advance(identities);
        raidAssignments.reconcile(identities, owners);
        marketRaids.pruneHostStarts(identities.keySet());
        marketRaids.advance(identities);
        resumeMission("hamatsu-original-pickup", "the original Hamatsu recovery", () ->
                hamatsu.resumeGuestPickup(identities, connected, this::assignNativeMission));
        hamatsu.reconcile(identities, owners);
        resumeMission("ga-gate-survey", "the original Gate scans and Luddic vigil", gateSurvey::advance);
        waypoints.reconcile(identities, owners);
        fieldContracts.reconcile(identities, owners, dialog);
        volturn.reconcile(identities);
        flockTransport.advance(identities);
        knightField.advance(identities);
        knightPatrol.advance(identities);
        celestialPatrol.advance();
        var previouslyRegistered = resumeRegisteredMissions();
        Set<String> present = new HashSet<>();
        live.clear();
        active.clear();
        crisisDetails.clear();
        var seen = Collections.newSetFromMap(new IdentityHashMap<IntelInfoPlugin, Boolean>());
        var memories = new EnumMap<NativeStorySchema.Scope, MemoryAPI>(NativeStorySchema.Scope.class);
        seen.addAll(manager.getIntel());
        for (var intel : seen) inspectVisibleMission(intel, previouslyRegistered, present, memories);
        pruneMissingMissions(present, previouslyRegistered);
        storyIdentities.keySet().retainAll(present);
        updateStoryDialog();
    }

    private void inspectVisibleMission(IntelInfoPlugin intel, Map<IntelInfoPlugin, String> previouslyRegistered,
                                      Set<String> present, Map<NativeStorySchema.Scope, MemoryAPI> memories) {
        if (intel == null || intel instanceof com.fs.starfarer.api.impl.campaign.missions.BlueprintIntel
                || CoopGuestMilitaryBounty.owns(sector, intel)) return;
        String type = intel.getClass().getName();
        int group = group(type);
        if (group == 0) return;
        if (intel.getClass() == GenericRaidFGI.class && !((GenericRaidFGI) intel).isPlayerTargeted()) return;
        String id = previouslyRegistered.get(intel);
        // A hidden mission already in the save still owns its identity.
        if (id != null) present.add(id);
        try {
            if (intel.isHidden()) return;
            String visibleId = id == null ? registerVisibleMission(intel, present) : id;
            if (visibleId != null) observeVisibleMission(intel, visibleId, type, group, memories);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            if (failures.add(type)) CoopLog.warn(getClass(), "Could not read career intel " + type, ex);
        }
    }

    private void observeVisibleMission(IntelInfoPlugin intel, String id, String type, int group,
                                       Map<NativeStorySchema.Scope, MemoryAPI> memories) throws ReflectiveOperationException {
        marketRaids.observe(id,intel);
        if (NexDiplomacyOutcomes.TYPE.equals(type)) diplomacyOutcomes.observe(id, intel);
        else storeObservation(id, intel, observeMission(intel, id, type, group, memories));
    }

    private String registerVisibleMission(IntelInfoPlugin intel, Set<String> present) {
        String id = UUID.randomUUID().toString();
        identities.put(id, intel);
        present.add(id);
        if (intel instanceof GAKallichore mission) resumeKallichore(id, mission);
        return id;
    }

    private void storeObservation(String id, IntelInfoPlugin intel, Card row) {
        if (row == null) return;
        if ("进行中".equals(row.state()) || "可接取".equals(row.state())) {
            active.put(id, intel);
            live.put(id, row);
        } else {
            archive.put(id, CoopNexCommandLedger.json(row.wire()));
        }
    }

    private IdentityHashMap<IntelInfoPlugin, String> resumeRegisteredMissions() {
        bounties.advance();
        resumeMission("jaspis-route", "the deferred Jaspis route", pilgrimFinale::reconcileJaspis);
        resumeMission("planetkiller-cache", "the native planetkiller cache", () -> planetkillerCache.resume(identities));
        var indexed = new IdentityHashMap<IntelInfoPlugin, String>();
        new LinkedHashMap<>(identities).forEach((id, intel) -> {
            resumeContract(id, intel);
            resumeAcademyMission(id, intel);
            resumeChurchMission(id, intel);
            if (intel instanceof GADataFromRuins mission) {
                resumeMission("ruins-distraction", "the native decivilized ruins",
                        () -> academyResearch.reconcileRuins(id, host, owners.get(id), mission));
                resumeMission("ruins-delivery", "the original data transmission",
                        () -> ruinsActions.resumeDelivery(id, mission));
            }
            resumeMission("research-delivery", "native Academy delivery",
                    () -> academyResearch.reconcileDelivery(id, host, owners.get(id), intel));
        });
        identities.forEach((id, intel) -> indexed.put(intel, id));
        return indexed;
    }

    private void resumeContract(String id, IntelInfoPlugin intel) {
        resumeMission("personal-production","the native production payment",() -> commodityProduction.resume(id,intel));
        resumeMission("passenger-custody","the original passenger or evidence contract",() -> passengers.resume(id,intel));
        if (NativeSmugglingShipment.exact(intel) && smuggling.active(id))
            resumeMission("smuggling","the native smuggling shipment",() -> smuggling.advance(id,intel));
        if (NativeProcurementHandoff.exact(intel)) {
            resumeMission("procurement-handoff", "the native procurement handoff",
                    () -> procurement.advance((ProcurementMission) intel, id));
        }
        if (NativeLegacyFreight.exact(intel)) {
            resumeMission("freight-handoff", "the native freight handoff",
                    () -> freight.advance((DeliveryMissionIntel) intel, id));
        }
        if (NativeSensorTask.exact(intel)) {
            resumeMission("sensor-handoff", "the native sensor contract",
                    () -> sensorTask.advance((AnalyzeEntityMissionIntel) intel, id));
        }
    }

    private void resumeAcademyMission(String id, IntelInfoPlugin intel) {
        if (intel instanceof com.fs.starfarer.api.impl.campaign.missions.academy.GAIntro2 mission)
            resumeMission("ga-survey-introduction", "the original Academy data core", () -> academySurvey.resume(id, mission));
        if (intel instanceof com.fs.starfarer.api.impl.campaign.missions.academy.GATalkToSebestyen mission)
            resumeMission("ga-initial-report", "Sebestyen's original Academy introduction", () -> academyMain.finishIntroduction(id, mission));
        if (intel instanceof GATalkToBaird mission && baird.awaitingOutcome(id))
            resumeMission("ga-baird-meeting", "Baird's original Academy meeting", () -> baird.advance(id, mission, this::assignNativeMission));
        if (intel instanceof BaseHubMission research && AcademyResearchStanding.handles(research))
            resumeMission("ga-research-standing", "the original Academy field standing", () ->
                    AcademyResearchStanding.reconcile(sector, id, research, host, owners.get(id)));
        if (intel instanceof GACelestialObject mission) {
            String owner = owners.get(id);
            resumeMission("ga-celestial-patrol", "the original Left Path scan patrol", () -> celestialPatrol.observe(id, mission,
                    host.equals(owner) ? null : owner));
        }
        if (intel instanceof GAAtTheGates mission && owners.containsKey(id) && !host.equals(owners.get(id))) {
            resumeMission("ga-gates-travel", "the original Gates travel triggers", () -> {
                NexMissionTravel.bind(mission, owners.get(id));
                gates.resumeDiplomacy(id, mission, owners.get(id));
                gates.resumePrototype(id, mission);
                kantaJourney.resume(id, mission, owners.get(id));
                gateRaids.resume(id, mission, owners.get(id));
                AcademyMagecPassage.resume(sector, host, id, mission);
            });
        }
        if (intel instanceof com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse mission && owners.containsKey(id)
                && !host.equals(owners.get(id))) {
            resumeMission("ga-coureuse-leads", "the original Coureuse field investigation", () -> coureuse.advance(id, mission, owners.get(id)));
        }
        if (intel instanceof GADerelictArtifact mission) {
            String owner = owners.getOrDefault(id, host);
            resumeMission("ga-artifact-custody", "the original Academy artifact custody", () -> {
                CoopAcademyArtifactPickup.resumeLead(sector, mission, id, transfers);
                CoopAcademyArtifactPickup.resumePickup(sector, mission, id, custody);
                if (!fieldContracts.pending(id)) CoopAcademyArtifactPickup.recoverAfterBattle(sector, mission, id,
                        host.equals(owner) ? null : owner, custody);
                CoopAcademyArtifactReturn.resume(sector, mission, custody, id, host, transfers);
            });
        }
        if (intel instanceof GATransverseJump mission) {
            resumeMission("ga-transverse-jump", "transverse jump extraction", () -> {
                String owner = owners.get(id);
                if (owner != null && !host.equals(owner) && present(owner) && !NativeTransverseJump.bound(sector, id))
                    NativeTransverseJump.bind(sector, mission, id, owner);
                NativeTransverseJump.advance(sector, mission, id, entitlements);
                NativeTransverseJump.advanceDelivery(sector, mission, id, transfers);
            });
        }
        if (intel instanceof GAProjectZiggurat mission) {
            resumeMission("ziggurat-blackmail", "Ziggurat negotiation",
                    () -> CoopZigguratBlackmail.advance(sector, mission, id, transfers));
            resumeMission("ziggurat-investigation", "the original Ziggurat investigation", () -> {
                CoopZigguratEncounter.bindArrival(sector, mission, id, host);
                String owner = owners.get(id);
                if (owner != null && !host.equals(owner)) {
                    NexMissionTravel.bind(mission, owner);
                    CoopZigguratEncounter.resumeScan(sector, mission, owner);
                }
                zigguratInvestigation.resume(id, mission);
                zigguratDebrief.finish(id, mission, owner);
            });
        }
        if (intel instanceof GAKallichore mission)
            resumeMission("kallichore-delivery", "Kallichore delivery", () -> resumeKallichore(id, mission));
    }

    private void resumeKallichore(String id, GAKallichore mission) {
        CoopKallichoreAction.advance(sector, mission, id, transfers);
        var record = custody.get(id);
        if (mission.getCurrentStage() == GAKallichore.Stage.RETURN_TO_ACADEMY && record != null && ResearchCustody.carries(record)) {
            String carrier = record.executor();
            owners.put(id, carrier);
            custody.presence(id, present(carrier), now.getAsLong());
            CoopKallichorePatrol.follow(mission, carrier);
        }
        NativeKallichorePatrolChoice.advance(sector, mission, id, transfers);
    }

    private void resumeChurchMission(String id, IntelInfoPlugin intel) {
        if (intel instanceof LuddicPilgrimsPath mission) {
            resumeMission("pilgrimage-finale", "the native Gilead finale", () -> {
                pilgrimFinale.advance(id, mission);
                hesperusPayment.advance(id, mission);
            });
        }
        if (intel instanceof SwordOfEventide mission) {
            resumeMission("eventide-duel", "the native Eventide departure", () -> {
                eventideDuelExit.reconcile(id, mission);
                eventideOutcome.reconcile(id, mission);
                guestEventide.reconcile(id, mission);
            });
        }
    }

    private void resumeMission(String key, String description, Runnable reconcile) {
        try {
            reconcile.run();
        } catch (RuntimeException | LinkageError ex) {
            if (failures.add(key)) CoopLog.warn(getClass(), "Could not reconcile " + description, ex);
        }
    }

    private Card observeMission(IntelInfoPlugin intel, String id, String type, int group,
                                Map<NativeStorySchema.Scope, MemoryAPI> memories) throws ReflectiveOperationException {
        if (intel instanceof LuddicPilgrimsPath pilgrimage) pilgrimVisits.advance(id, pilgrimage);
        var reading = NativeMissionObservation.read(sector, intel, type, group);
        if (reading == null) return null;
        if (reading.crisisPages().size() > 1) crisisDetails.put(id,reading.crisisPages());
        String identity = reading.identity(intel, id, storyIdentities,
                scope -> memories.computeIfAbsent(scope, this::storyMemory));
        if (PERSONAL_MISSIONS.containsKey(type)) {
            personalOwners.putIfAbsent(id, owners.getOrDefault(id, host));
        }
        if (tracksResearchCustody(group, intel)) observeResearchCustody(id, intel, reading.stage());
        String owner = observedOwner(id, intel, reading.sensor());
        var bounty = bounties.observe(id, intel, owner);
        return Card.of(id, group, reading.title(), reading.detail() + (bounty == null ? "" : bounty.detail()),
                owner, bounty == null ? reading.target() : bounty.target(), reading.state(),
                type + "|" + identity + (bounty == null ? "" : bounty.revision()), List.of());
    }

    private String observedOwner(String id, IntelInfoPlugin intel, AnalyzeEntityMissionIntel sensor) {
        String owner = owners.getOrDefault(id, personalOwners.getOrDefault(id, ""));
        if (sensor != null) return sensorTask.observe(sensor, id);
        if (NativeProcurementHandoff.exact(intel)) return procurement.owner(id);
        if (NativeLegacyFreight.exact(intel)) return freight.owner(id);
        return owner;
    }

    private void observeResearchCustody(String id, IntelInfoPlugin intel, String stage) {
        if(intel!=null && intel.getClass()==GADataFromRuins.class)LegacyRuinsRelay.bind(sector,(GADataFromRuins)intel);
        if (intel instanceof GADataFromRuins && ruinsActions.ruinsPending(id)) return;
        boolean carrying=stage.equals("GET_IN_COMMS_RANGE")||stage.equals("RETURN_TO_ACADEMY")||stage.equals("DELIVER_VIP");
        var record=custody.observe(id,stage,carrying,approvals.remove(intel),nativeActor==null?host:nativeActor);
        if (intel instanceof GADeliverVIP vip) record = vipActions.reconcileHolder(id, vip);
        if (record != null && ResearchCustody.carries(record)) {
            custody.presence(id, present(record.executor()), now.getAsLong());
            if (intel instanceof GADerelictArtifact) owners.put(id, record.executor());
        }
    }

    private boolean present(String player) { return host.equals(player) || connected.test(player); }

    private static boolean tracksResearchCustody(int group, Object intel) {
        return group == 2 || !AcademyAdvances.family(intel).isEmpty();
    }

    private void pruneMissingMissions(Set<String> present, Map<IntelInfoPlugin, String> previous) {
        // Preserve missions registered later in the scan until they can be observed.
        identities.entrySet().removeIf(e -> !present.contains(e.getKey()) && previous.containsKey(e.getValue())
                && !awaitsNativeReceipt(e.getKey(), e.getValue()));
    }

    private boolean awaitsNativeReceipt(String id, IntelInfoPlugin intel) {
        if (!receiptChoices(id, intel, owners.getOrDefault(id, "")).isEmpty()) return true;
        if (intel instanceof GATalkToBaird && baird.awaitingOutcome(id)) return true;
        if (smuggling.active(id) || flockTransport.pending(id) || knightField.pending(id)
                || NexMissionWork.fragmentsSalvagePending(sector,id)) return true;
        if (marketRaids.active(id) || passengers.pending(id) || waypoints.pending(id) || StrayFlockReport.pending(sector,id) || academyResearch.advances.retained(id) || fieldContracts.pending(id) || planetkillerCache.pending(id) || custody.deliveryPending(id)) return true;
        if (intel instanceof com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse && coureuse.pending(id)) return true;
        if (intel instanceof GAReturnHamatsu && hamatsu.processing(id)) return true;
        if (intel instanceof GAAtTheGates && (gates.diplomacyPending(id) || gateRaids.pending(id)
                || NativeJanusConclusion.awaitingOutcome(entitlements, id))) return true;
        if (intel instanceof GADerelictArtifact && (CoopAcademyArtifactReturn.standingPending(sector, id)
                || CoopAcademyArtifactPickup.following(sector, id))) return true;
        if (intel instanceof GADeliverVIP && (CoopAcademyVipSurrender.pending(sector, id) || CoopAcademyVipMercSurrender.pending(sector, id)
                || CoopAcademyVipMercDecoy.pending(sector, id)
                || CoopAcademyVipParley.pending(sector, id)
                || CoopAcademyVipDelivery.guestHandoverPending(sector, id))) return true;
        if (!AcademyAdvances.family(intel).isEmpty() && AcademyAdvances.turnInPending(sector, id)) return true;
        if (procurement.pending(id) || freight.pending(id)) return true;
        if (intel instanceof GATransverseJump) return NativeTransverseJump.deliveryPending(sector, id);
        if (intel instanceof GAProjectZiggurat) return zigguratPending(id);
        if (intel instanceof GAProbePackage) return CoopAcademyProbe.pending(sector, id);
        if (intel instanceof SwordOfEventide) return eventideDuelExit.pending(id) || eventideOutcome.pending(id)
                || guestEventide.pending(id);
        if (intel instanceof LuddicPilgrimsPath) return !pilgrimFinale.note(id).isEmpty() || pilgrimVisits.pending(id);
        return intel instanceof GAKallichore && (CoopKallichoreAction.hasPending(sector, id)
                || NativeKallichorePatrolChoice.pending(sector, id));
    }

    private void updateStoryDialog() {
        var ui = sector.getCampaignUI();
        var current = ui == null ? null : ui.getCurrentInteractionDialog();
        var nextPlugin = current == null ? null : current.getPlugin();
        var nextTarget = current == null ? null : current.getInteractionTarget();
        if (current != dialog || nextPlugin != plugin || nextTarget != target) {
            dialogVersions.clear();
            dialog = current;
            plugin = nextPlugin;
            target = nextTarget;
        }
        if (current == null || nextTarget == null) return;
        for (var entry : active.entrySet()) observeStoryDialog(entry.getKey(), entry.getValue(), current, nextTarget);
    }

    private void observeStoryDialog(String id, IntelInfoPlugin intel, InteractionDialogAPI current, SectorEntityToken site) {
        if (intel instanceof LuddicPilgrimsPath mission) {
            String owner = owners.getOrDefault(id, host);
            pilgrimVisits.rememberMarketVisits(id, mission, owner, current);
            if (!owner.equals(host)) pilgrimFinale.remember(id, mission, owner, current);
            return;
        }
        if (!(intel instanceof GAAtTheGates mission)) return;
        String owner = owners.get(id);
        if (owner == null || host.equals(owner) || !near(CoopGuestMirrorHandle.current(owner), site)) return;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory != null && memory.get("$gaATG_ref") == mission)
            NativeJanusConclusion.offer(entitlements, id, owner, mission, current);
    }

    void recordNativeRemnantAcceptance(com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty bounty) {
        bounties.recordNativeAcceptance(bounty, this::assignNativeMission);
    }

    void recordGuestPilgrimageScene(String owner, Map<String, Object> payload) {
        if (!(payload.get(NativePilgrimVisits.REMOTE_SELECTION) instanceof List<?> receipt) || receipt.size() != 3
                || !(receipt.get(0) instanceof String address) || address.isBlank() || address.length() > 200
                || !(receipt.get(1) instanceof String option) || option.length() > 100 || !(receipt.get(2) instanceof String judgment)) return;
        var memory = sector.getMemoryWithoutUpdate();
        if (!(memory.get(NativePilgrimVisits.REF) instanceof LuddicPilgrimsPath mission)) return;
        String id = savedIdentity(sector, mission);
        if (id == null || !owner.equals(owners.get(id))) return;
        var site = coop.seed.CoopWorldIdentityRegistry.resolveEntity(sector, address);
        var fleet = actorFleet(owner);
        if (site == null || fleet == null || !fleet.isAlive() || fleet.getBattle() != null || !near(fleet, site)) return;
        pilgrimVisits.rememberGuestHesperus(id, mission, site, judgment);
        pilgrimVisits.rememberGuestVisit(id, mission, owner, site, option);
        pilgrimFinale.rememberGuest(id, mission, owner, site.getMarket(), option);
    }

    String registerOddityDiscovery(com.fs.starfarer.api.impl.campaign.missions.academy.GADetectHyperspaceOddity mission,String owner) {
        approvals.add(mission);
        return assignNativeMission(mission,owner);
    }

    private final class ResearchMissions implements AcademyResearchFlow.NativeMissions {
        @Override public String assign(BaseHubMission mission, String player) {
            return assignNativeMission(mission, player);
        }

        @Override public boolean owns(String missionId, String player) {
            return player.equals(owners.get(missionId));
        }

        @Override public void refreshAccepted(BaseHubMission mission, String player) {
            if (mission instanceof GATransverseJump jump && !player.equals(host)) {
                String id = savedIdentity(sector, mission);
                if (id != null) NativeTransverseJump.bind(sector, jump, id, player);
            }
            approvals.add(mission);
            nativeActor = player;
            try {
                scan();
            } finally {
                nativeActor = null;
            }
        }
    }

    private String assignNativeMission(IntelInfoPlugin mission, String player) {
        String id = assignNativeMission(identities, owners, mission, player);
        if (mission instanceof GAAtTheGates gates && !host.equals(player)) AcademyMagecPassage.resume(sector, host, id, gates);
        if (mission instanceof GAProjectZiggurat project && !host.equals(player)) {
            CoopZigguratEncounter.bindArrival(sector, project, id, host);
            NexMissionTravel.bind(project, player);
        }
        return id;
    }

    static boolean registerGuestMobileBounty(Map<String, Object> data, IntelInfoPlugin mission, String player) {
        return registerOwnedMission(data, mission, player) != null;
    }

    static boolean registerContactMission(SectorAPI sector, BaseHubMission mission, String player) {
        var data=sector.getPersistentData();
        String id=registerOwnedMission(data,mission,player);
        if (id==null) return false;
        if (NativePassengerContracts.contactMission(mission)) return NativePassengerContracts.assignContact(sector,id,mission,player);
        var personal=CareerBoard.table(data,"personalNativeMissions");
        personal.putIfAbsent(id,player);
        return player.equals(personal.get(id));
    }

    static boolean registeredContactMission(SectorAPI sector,Object mission) {
        if (sector==null || CareerContactMissions.of(mission)==null) return false;
        String id=savedIdentity(sector,mission);
        if (NativePassengerContracts.contactMission(mission)) return id!=null && NativePassengerContracts.contactRegistered(sector,id);
        return id!=null && sector.getPersistentData().get("coop.career.personalNativeMissions.v1") instanceof Map<?,?> personal
                && personal.containsKey(id);
    }

    static boolean registerPlanetkillerLead(SectorAPI sector, RecoverAPlanetkiller mission, String player) {
        return registerOwnedMission(sector.getPersistentData(), mission, player) != null;
    }

    static boolean registerPilgrimage(SectorAPI sector, LuddicPilgrimsPath mission, String player) {
        return registerOwnedMission(sector.getPersistentData(), mission, player) != null;
    }

    static boolean registerKnight(SectorAPI sector, LuddicKnightErrant mission, String player) {
        return registerOwnedMission(sector.getPersistentData(), mission, player) != null;
    }

    static String registerVolturn(SectorAPI sector, ANewHope mission, String player) {
        return registerOwnedMission(sector.getPersistentData(), mission, player);
    }

    static boolean registerUsurpers(SectorAPI sector, TheUsurpers mission, String player) {
        return registerOwnedMission(sector.getPersistentData(), mission, player) != null;
    }

    static boolean registerFalseIdols(SectorAPI sector, BornanewFilesFalseIdols mission, String player) {
        return registerOwnedMission(sector.getPersistentData(), mission, player) != null;
    }

    String acceptVolturn(String actor, VolturnStart.Passage offer, boolean dockedAtAsharu) {
        return VolturnStart.accept(sector, volturn, actor, offer, dockedAtAsharu);
    }

    @SuppressWarnings("unchecked")
    static String registerOwnedMission(Map<String, Object> data, IntelInfoPlugin mission, String player) {
        var identities = (Map<String, IntelInfoPlugin>) data.computeIfAbsent(REFERENCES,
                key -> new LinkedHashMap<String, IntelInfoPlugin>());
        var owners = CareerBoard.table(data, "owners");
        String id = assignNativeMission(identities, owners, mission, player);
        return player.equals(owners.get(id)) ? id : null;
    }

    static String registerRemoteCommodity(SectorAPI sector,
            com.fs.starfarer.api.impl.campaign.missions.CheapCommodityMission mission, String player) {
        var data = sector.getPersistentData();
        String id = registerOwnedMission(data, mission, player);
        if (id == null) return null;
        var privateOwners = CareerBoard.table(data, "personalNativeMissions");
        privateOwners.putIfAbsent(id, player);
        return player.equals(privateOwners.get(id)) ? id : null;
    }

    private static String assignNativeMission(Map<String, IntelInfoPlugin> identities, Map<String, String> owners,
                                              IntelInfoPlugin mission, String player) {
        for (var entry : identities.entrySet()) {
            if (entry.getValue() == mission) {
                owners.putIfAbsent(entry.getKey(), player);
                return entry.getKey();
            }
        }
        String id = UUID.randomUUID().toString();
        identities.put(id, mission);
        owners.put(id, player);
        return id;
    }

    private CampaignFleetAPI actorFleet(String player) {
        return player.equals(host) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(player);
    }

    boolean atAcademy(String player) { return gates.atAcademy(player, actorFleet(player)); }

    private MemoryAPI storyMemory(NativeStorySchema.Scope scope){
        return switch(scope){
            case GLOBAL -> sector.getMemoryWithoutUpdate();
            case PLAYER -> {
                var character=sector.getCharacterData();
                yield character==null?null:character.getMemoryWithoutUpdate();
            }
            case ACADEMY_MARKET -> {
                var station=sector.getEntityById("station_galatia_academy");
                var market=station==null?null:station.getMarket();
                yield market==null?null:market.getMemoryWithoutUpdate();
            }
            case EPIPHANY_MARKET -> {
                var economy=sector.getEconomy();
                var market=economy==null?null:economy.getMarket("epiphany");
                yield market==null?null:market.getMemoryWithoutUpdate();
            }
            case AZTLAN_RELAY -> {
                var relay=sector.getEntityById("aztlan_relay");
                yield relay==null?null:relay.getMemoryWithoutUpdate();
            }
        };
    }
    static String status(String stage, boolean ending) {
        return NativeMissionObservation.status(stage, ending);
    }
    private boolean nativeOption(Object intel,String option,String player){
        if(dialog==null||plugin==null||dialog.getOptionPanel()==null||target==null)return false;
        if (CoopZigguratBlackmail.blocksFree(sector, intel, option)) return false;
        if (intel instanceof GAProjectZiggurat && !player.equals(host) && ZigguratInvestigation.handlesNative(option)) return false;
        if (intel instanceof GAAtTheGates && !player.equals(host)
                && List.of("gaATG_returnLokeEnd", "gaATG_daudMeetingSetupEnd", "gaATG_daudMeeting14").contains(option)) return false;
        if (intel instanceof GAKallichore && !player.equals(host) && CoopKallichoreAction.usesActorAction(option)) return false;
        if (intel instanceof com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse && !player.equals(host)
                && AcademyCoureuseLeads.usesActorAction(option)) return false;
        var schema=NativeStorySchema.schema(intel.getClass().getName());
        if(schema==null||!schema.options().contains(option)||!schema.references(sector.getMemoryWithoutUpdate(),intel))return false;
        if (intel instanceof LuddicKnightErrant knight && !NativeKnightOptions.permits(knight, sector, target, option))
            return false;
        var fleet=player.equals(host)?sector.getPlayerFleet():CoopGuestMirrorHandle.current(player);
        return near(fleet,target)&&dialog.getOptionPanel().hasOption(option)&&CoopNativeOptionConfirmation.canRelay(dialog.getOptionPanel(),option);
    }
    boolean blocksNativeStoryChoice(SectorAPI current, String reference) {
        if (sector != current) return false;
        var global = current.getMemoryWithoutUpdate();
        if (global == null) return false;
        var mission = global.get(reference);
        if (mission instanceof RaidSecretOutpostMission || mission instanceof com.fs.starfarer.api.impl.campaign.missions.RuinsDataSwapMission) {
            String identity = savedIdentity(current, mission);
            return identity != null && passengers.locked(identity);
        }
        if (mission instanceof com.fs.starfarer.api.impl.campaign.missions.ANewHope) {
            String identity=savedIdentity(current,mission);
            return identity!=null && volturn.reservedForGuest(identity);
        }
        if (!(mission instanceof GAOutpost) && !(mission instanceof GADerelictArtifact) && !(mission instanceof GACelestialObject)
                && !(mission instanceof GAProjectZiggurat)
                && !(mission instanceof LuddicKnightErrant) && !(mission instanceof SwordOfEventide)
                && !(mission instanceof TheUsurpers)
                && !(mission instanceof com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols)
                && !(mission instanceof RecoverAPlanetkiller) && !(mission instanceof LuddicPilgrimsPath)) return false;
        String identity = savedIdentity(current, mission);
        if (identity != null && mission instanceof LuddicKnightErrant && knightField.awaitingHandover(identity)) return true;
        String owner = identity == null ? null : owners.get(identity);
        return owner != null && !owner.equals(host) && !owner.equals(nativeActor);
    }
    boolean blocksNativeCelestialPatrol(SectorAPI current, CampaignFleetAPI patrol) {
        if (sector != current) return false;
        if (celestialPatrol.reserves(patrol)) return true;
        var memory = sector.getMemoryWithoutUpdate();
        return memory != null && memory.get(AcademyFieldActions.CELESTIAL_REFERENCE) instanceof GACelestialObject mission
                && blocksNativeStoryChoice(current, AcademyFieldActions.CELESTIAL_REFERENCE)
                && AcademyCelestialPatrol.assignedOriginal(mission, patrol);
    }
    void observeEventideOutcome(InteractionDialogAPI dialog,String option,boolean after){
        if(nativeActor!=null&&!host.equals(nativeActor))return;
        if(after){eventideOutcome.onStockMarketReturn(dialog);return;}
        var memory=sector.getMemoryWithoutUpdate();
        if(memory==null||!(memory.get(NativeEventideInvitation.REF) instanceof SwordOfEventide mission))return;
        String id=savedIdentity(sector,mission);
        if(id!=null&&eventideOutcome.prepare(id,mission,owners.getOrDefault(id,host),dialog,option))owners.putIfAbsent(id,host);
    }

    private String eventideStatus(String id){
        String shared = guestEventide.note(id);
        if (!shared.isEmpty()) return shared;
        String outcome=eventideOutcome.note(id);
        return outcome.isEmpty()?eventideDuelExit.note(id):outcome;
    }
    private boolean locksEventideOwner(String id,SwordOfEventide mission){
        return guestEventide.pending(id)||eventideOutcome.pending(id)||eventideDuelExit.locksOwner(id,mission);
    }

    NativeEventideRelay.Grant guestEventideGrant(String actor) {
        for (var entry : identities.entrySet()) {
            if (entry.getValue() instanceof SwordOfEventide eventide && actor.equals(owners.get(entry.getKey()))) {
                var grant = guestEventide.grant(entry.getKey(), eventide, actor);
                if (grant != null) return grant;
            }
        }
        return null;
    }

    boolean completeGuestEventide(String sender, NativeEventideRelay.Proof proof) {
        String id = proof.grant().quest();
        var mission = identities.get(id);
        return guestEventide.complete(sender, proof, mission instanceof SwordOfEventide eventide ? eventide : null, owners.get(id));
    }

    String acceptEventideBar(String actor, NativeEventideBarInvitation invitation) {
        var receipt = CareerBoard.table(sector.getPersistentData(), "eventideBarInvitation");
        if (actor.equals(receipt.get("actor")) && receipt.containsKey("quest")) return "已接取事件湖邀请，请前往事件湖赴会";
        var memory = sector.getMemoryWithoutUpdate();
        var current = memory.get(NativeEventideInvitation.REF);
        if (receipt.containsKey("actor") && !actor.equals(receipt.get("actor"))
                || current != null && !actor.equals(receipt.get("actor"))
                || current == null && memory.getBoolean(NativeEventideBarInvitation.ALREADY_INVITED))
            return "房间已有这份舞会邀请，可在生涯情报查看进展";
        var fleet = actorFleet(actor);
        var market = sector.getEconomy() == null ? null : sector.getEconomy().getMarket(invitation.market());
        if (!present(actor) || host.equals(actor) || !NativeEventideBarInvitation.originalMarket(market)
                || fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null
                || !near(fleet, market.getPrimaryEntity()) || !docked.test(actor, invitation.market())) return null;
        if (PersonalCommissions.activeContract(sector, actor, com.fs.starfarer.api.impl.campaign.ids.Factions.HEGEMONY).isEmpty())
            return "需要本人有效的霸主委任才能接取这份邀请";
        receipt.putIfAbsent("actor", actor);
        SwordOfEventide mission = current instanceof SwordOfEventide original ? original : NativeEventideBarInvitation.begin(market);
        if (mission == null) {
            if (!memory.contains(NativeEventideInvitation.REF)) receipt.remove("actor", actor);
            return null;
        }
        if (!NativeEventideRelay.awaitingInvitation(sector, mission)) return null;
        String id = assignNativeMission(mission, actor);
        if (!actor.equals(owners.get(id))) return "原版舞会邀请已有执行人";
        receipt.put("quest", id);
        return "已接取事件湖邀请，请前往事件湖赴会";
    }
    List<Card> cards(String player) {
        List<Card> rows = new ArrayList<>();
        for (Card row : live.values()) if (visibleTo(row.id(), player)) {
            rows.add(liveCard(row, player));
            var details = crisisDetails.getOrDefault(row.id(),List.of());
            for (int page = 1; page < details.size(); page++) {
                String title = row.title().length() > 340 ? row.title().substring(0,340) : row.title();
                rows.add(Card.of(row.id()+".details."+page,row.group(),title+" · " + (page+1) + "/" + details.size(),
                        details.get(page),row.owner(),row.target(),row.state(),row.revision(),List.of()));
            }
        }
        if (!player.equals(host)) {
            var chapter = academyMain.card(player, actorFleet(player));
            if (chapter != null) rows.add(chapter);
            var invitation = academyMain.barCard(player, actorFleet(player));
            if (invitation != null) rows.add(invitation);
            rows.addAll(academySurvey.cards(player, actorFleet(player)));
            rows.addAll(academyResearch.cards(player, actorFleet(player)));
            rows.addAll(bounties.cards(player));
        }
        rows.addAll(diplomacyOutcomes.cards(player));
        rows.addAll(flockTransport.cards(player));
        rows.addAll(hamatsu.receipts(player));
        rows.addAll(hamatsu.kantaCards(player, identities, owners));
        if (!host.equals(player)) rows.addAll(gateSurvey.cards(player, actorFleet(player)));
        if (!host.equals(player)) rows.addAll(celestialPatrol.cards(player));
        for (var entry : active.entrySet()) if (entry.getValue() instanceof LuddicKnightErrant)
            rows.addAll(knightPatrol.cards(entry.getKey(),entry.getValue(),player));
        for (var entry : archive.entrySet()) if (visibleTo(entry.getKey(), player)) rows.add(archivedCard(entry.getValue(), player));
        return rows;
    }

    void observeStoryQualifications(String player, Map<String,Object> report) {
        academyMain.observeBar(player, report);
        academySurvey.observe(player, report);
        knightPatrol.observe(player,report);
        falseIdolsLead.observe(player,report);
        waypoints.engineer().observe(player,report);
        fieldContracts.observeSpySat(player,report);
    }

    Map<String,Object> spySatelliteSites(String player) {
        return SpySatMissionSites.snapshot(sector,player,active);
    }

    private NativeReply chooseFalseIdolsLead(String player,Card card,String action) {
        if (!action.startsWith(FalseIdolsLead.PREFIX)) return null;
        var mission = active.get(card.id());
        boolean allowed = !host.equals(player) || FalseIdolsLead.PICKUP.equals(action)
                && mission instanceof BornanewFilesFalseIdols idols && FalseIdolsOpening.boardingPort(sector, idols) != null;
        boolean result = allowed && player.equals(owners.get(card.id())) && falseIdolsLead.choose(mission,player,action);
        return new NativeReply(result ? "已登记本人在原任务地点的决定" : "原任务阶段、地点或执行人已变化");
    }

    private NativeReply chooseGateVisit(String player, Card card, String action) {
        boolean kanta = action.startsWith(AcademyKantaJourney.PREFIX);
        if (AcademyGateRaids.handles(action)) {
            if (host.equals(player) || !player.equals(owners.get(card.id())) || !(active.get(card.id()) instanceof GAAtTheGates mission)
                    || kantaJourney.pending(card.id())) return new NativeReply("原任务或当前执行人已变化");
            return new NativeReply(gateRaids.choose(card.id(), mission, player, actorFleet(player), action));
        }
        if (!kanta && !action.startsWith(AcademyGateJourney.PREFIX)) return null;
        boolean accepted = !host.equals(player) && player.equals(owners.get(card.id()))
                && active.get(card.id()) instanceof GAAtTheGates mission
                && (kanta ? !gateRaids.pending(card.id()) && kantaJourney.choose(card.id(), mission, player, actorFleet(player), action)
                : gates.choose(card.id(), mission, player, actorFleet(player), action));
        return new NativeReply(accepted ? AcademyKantaJourney.DECLINE.equals(action) ? "暂不安排会面" : "已登记本人会面或交接"
                : "原人物、任务阶段或执行人已变化");
    }

    boolean ownsGuestGateNegotiation() {
        var memory = sector.getMemoryWithoutUpdate();
        var mission = memory == null ? null : memory.get("$gaATG_ref");
        if (!(mission instanceof GAAtTheGates)) return false;
        var id = savedIdentity(sector, mission);
        return id != null && owners.containsKey(id) && !host.equals(owners.get(id));
    }

    private NativeReply chooseCoureuseLead(String player, Card card, String action) {
        if (!action.startsWith(AcademyCoureuseLeads.PREFIX)) return null;
        boolean accepted = !host.equals(player) && player.equals(owners.get(card.id()))
                && active.get(card.id()) instanceof com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse mission
                && coureuse.choose(card.id(), mission, player, actorFleet(player), action);
        return new NativeReply(accepted ? "已登记本人取得的研究线索或选择" : "原目标、任务阶段或执行人已变化");
    }

    private Card liveCard(Card row, String player) {
        var intel = active.get(row.id());
        var schema = NativeStorySchema.schema(intel.getClass().getName());
        var contract = NativeContractMissions.kind(intel);
        var opts = new ArrayList<>(receiptChoices(row.id(), intel, player));
        contracts.addChoices(contract, intel, row.id(), player, opts);
        opts.addAll(passengers.choices(row.id(),intel,player));
        opts.addAll(smuggling.choices(row.id(),intel,player));
        opts.addAll(flockTransport.boarding(row.id(),intel,player));
        opts.addAll(knightField.choices(row.id(),intel,player));
        if (player.equals(row.owner())) {
            var fieldChoices = falseIdolsLead.cards(intel,player);
            if (!host.equals(player)) opts.addAll(fieldChoices);
            else if (intel instanceof BornanewFilesFalseIdols idols && FalseIdolsOpening.boardingPort(sector, idols) != null)
                fieldChoices.stream().filter(choice -> FalseIdolsLead.PICKUP.equals(choice.id())).forEach(opts::add);
        }
        addDialogChoices(row, player, intel, schema, opts);
        academyProjects.add(row, player, intel, dialog, opts);
        opts.addAll(waypoints.choices(intel,row.owner(),player,dialog));
        var fieldAction = academyField.available(intel, row.owner(), player);
        if (fieldAction != null) opts.add(fieldAction);
        if (!host.equals(player) && player.equals(row.owner()) && intel instanceof GAAtTheGates mission) {
            var fleet = actorFleet(player);
            opts.addAll(gates.choices(mission, player, fleet));
            if (!gateRaids.pending(row.id())) opts.addAll(kantaJourney.choices(row.id(), mission, player, fleet));
            if (!kantaJourney.pending(row.id())) opts.addAll(gateRaids.choices(row.id(), mission, player, fleet));
            if (gates.atAcademy(player, fleet)) NativeJanusConclusion.offerAtAcademy(entitlements, row.id(), player, mission);
        }
        if (!host.equals(player) && player.equals(row.owner())
                && intel instanceof com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse mission)
            opts.addAll(coureuse.choices(row.id(), mission, player, actorFleet(player)));
        opts.addAll(marketRaids.choices(row.id(),intel,player,row.owner()));
        opts.addAll(fieldContracts.choices(row.id(),intel,row.owner(),player,dialog));
        opts.addAll(hamatsu.choices(row.id(),intel,row.owner(),player));
        var passage = volturn.available(row.id(), intel, row.owner(), player);
        if (passage != null) opts.add(passage);
        opts.addAll(volturn.fieldChoices(row.id(),intel,player));

        var record = tracksResearchCustody(row.group(), intel) || intel instanceof GAKallichore ? custody.get(row.id()) : null;
        String ruins = addResearchPickupChoices(row, player, intel, record, opts);
        boolean mayLeaveDuel = addStoryTargetChoices(row, player, intel, opts);
        String custodyNote = addDeliveryChoices(row, player, intel, record, ruins, opts);
        String finale = addOwnershipChoices(row, player, intel, record, contract, opts);

        String version = cardVersion(row, record, contract, schema, mayLeaveDuel, opts);
        String detail = cardDetail(row, player, intel, contract, custodyNote, finale);
        return Card.of(row.id(), row.group(), row.title(), detail, row.owner(), row.target(), row.state(), version, opts);
    }

    private void addDialogChoices(Card row, String player, IntelInfoPlugin intel, NativeStorySchema.Schema schema,
                                  List<Choice> opts) {
        if (schema == null || !row.owner().isEmpty() && !player.equals(row.owner())) return;
        for (String option : schema.options()) {
            if (nativeOption(intel, option, player)) opts.add(new Choice(option, NativeStorySchema.LABELS.get(option)));
        }
    }

    private String cardVersion(Card row, ResearchCustody.Entry record, NativeContractMissions.Kind contract,
                               NativeStorySchema.Schema schema, boolean mayLeaveDuel, List<Choice> opts) {
        String academy = baird.state(row.id());
        String receipt = contracts.version(contract, row.id());
        boolean hasDialogChoices = !opts.isEmpty() && dialog != null && schema != null && !schema.options().isEmpty();
        String dialogId = mayLeaveDuel || hasDialogChoices
                ? dialogVersions.computeIfAbsent(row.id(), id -> UUID.randomUUID().toString()) : "";
        return NativeMissionCardText.version(row.revision(), clicks.getOrDefault(row.id(), "0"), record, academy, receipt, dialogId);
    }

    private String cardDetail(Card row, String player, IntelInfoPlugin intel, NativeContractMissions.Kind contract,
                              String custodyNote, String finale) {
        String status = intel instanceof SwordOfEventide ? eventideStatus(row.id()) : finale;
        String bribe = intel instanceof LuddicPilgrimsPath ? hesperusPayment.note(row.id(), player) : "";
        String sale = intel instanceof GAProjectZiggurat ? CoopZigguratBlackmail.note(sector, row.id(), player) : "";
        String patrol = intel instanceof GAKallichore ? NativeKallichorePatrolChoice.note(sector, row.id(), player) : "";
        return NativeMissionCardText.detail(row.detail(), patrol, sale, custodyNote, status, bribe, contracts.note(contract, row.id()));
    }

    private String addResearchPickupChoices(Card row, String player, IntelInfoPlugin intel, ResearchCustody.Entry record,
                                            List<Choice> opts) {
        if (ruinsActions.canRecoverData(row.id(), intel, row.owner(), record, player))
            opts.add(new Choice(AcademyRuinsMissionActions.RECOVER_DATA, "派遣小队取得遗迹资料"));
        String note = "";
        if (intel instanceof GADataFromRuins ruins && !player.equals(host) && connected.test(player)) {
            note = ruinsActions.encounterChoices(row, player, ruins, record, opts);
        }
        if (!player.equals(host) && mayRecoverArtifact(intel, row.owner(), record, player)) {
            opts.add(new Choice(CoopAcademyArtifactPickup.CHOICE, "派遣打捞队取得任务物件"));
        }
        if (intel instanceof GADerelictArtifact mission && canInvestigateWreck(row.owner(), record, player) && !player.equals(host))
            opts.addAll(CoopAcademyArtifactPickup.leadChoices(sector, mission, row.id(), actorFleet(player)));
        return note;
    }

    private String addDeliveryChoices(Card row, String player, IntelInfoPlugin intel, ResearchCustody.Entry record,
                                      String pickupNote, List<Choice> opts) {
        String surrender = vipActions.addChoices(row.id(), player, intel, record, opts);
        var probe = probes.choices(row, player, intel, record, opts);
        if (ruinsActions.canTransmitData(row.id(), intel, record, player))
            opts.add(new Choice(AcademyRuinsMissionActions.TRANSMIT_DATA, "使用通讯中继发送资料"));
        if (record == null || record.state().equals("BEFORE"))
            return probe.custodyNote().isEmpty() ? pickupNote : probe.custodyNote();
        if (mayEscrow(row.id(), intel, record, player)) opts.add(new Choice("ESCROW", "接手离线玩家的交付权"));
        if (intel instanceof GADerelictArtifact artifact) {
            if ("UNKNOWN".equals(record.state()) && AcademyArtifactHandoff.held(sector, artifact, record))
                opts.add(new Choice(CoopAcademyArtifactPickup.RECHECK, "核对旧档中的原取物回执"));
            if (canReturnArtifact(row.id(), artifact, player)) opts.add(new Choice("RETURN_WIDGET", "向委托人交付废船物件"));
            if (AcademyArtifactHandoff.held(sector, artifact, record))
                artifactHandoff.choices(row.id(), "废船物件", player, artifactTeammates(true), opts);
        }
        if (intel instanceof GAKallichore mission && !host.equals(player)
                && CoopKallichoreAction.canTransfer(sector, mission, row.id(), record))
            artifactHandoff.choices(row.id(), "卡利科里档案与石像鬼", player, artifactTeammates(false), opts);
        return NativeMissionCardText.custody(record, probe.delivery(), surrender);
    }

    private boolean addStoryTargetChoices(Card row, String player, IntelInfoPlugin intel, List<Choice> opts) {
        if (row.owner().isEmpty() || row.owner().equals(player)) {
            if (intel instanceof RecoverAPlanetkiller mission) addPlanetkillerChoices(mission, player, opts);
            if (intel instanceof LuddicPilgrimsPath mission) pilgrimage.addChoices(row, player, mission, dialog, opts);
        }
        if (mayDeclineEventide(intel, row.owner(), player)) {
            opts.add(new Choice(NativeEventideInvitation.CHOICE, "拒绝事件湖舞会邀请"));
        }
        if (mayStartGuestEventide(row.id(), intel, row.owner(), player)) {
            opts.add(new Choice(NativeEventideRelay.START, "由本人出席事件湖的原版舞会"));
        }
        boolean mayLeaveDuel = intel instanceof SwordOfEventide mission && mayLeaveEventideDuel(row.id(), mission, player);
        if (mayLeaveDuel) opts.add(new Choice(NativeEventideDuelExit.CHOICE, NativeEventideDuelExit.LABEL));
        return mayLeaveDuel;
    }

    private void addPlanetkillerChoices(RecoverAPlanetkiller recovery, String player, List<Choice> opts) {
        var fleet = actorFleet(player);
        var relay = NativePlanetkillerRelay.available(sector, recovery, PersonalCommissions.forPlayer(sector, player), fleet);
        if (relay != null) opts.add(new Choice(NativePlanetkillerRelay.action(relay), "用速子科技委任代码取得坐标"));
        if (!host.equals(player)) {
            var cache = planetkillerCache.available(recovery, fleet);
            if (cache != null) opts.add(new Choice(NativePlanetkillerCache.action(cache), "回收已解除防御的行星杀手藏匿点"));
        }
    }

    private String addOwnershipChoices(Card row, String player, IntelInfoPlugin intel,
                                       ResearchCustody.Entry record, NativeContractMissions.Kind contract, List<Choice> opts) {
        boolean kallichorePending = intel instanceof GAKallichore && CoopKallichoreAction.hasPending(sector, row.id());
        boolean transverseBound = intel instanceof GATransverseJump && NativeTransverseJump.bound(sector, row.id());
        addTransverseJumpChoices(row, player, intel, opts);
        boolean probePending = intel instanceof GAProbePackage probe
                && (CoopAcademyProbe.pending(sector, row.id()) || CoopAcademyProbe.traceLocked(sector, probe, row.id())
                    || CoopAcademyProbePather.ownerLocked(probe));
        String finaleStatus = intel instanceof LuddicPilgrimsPath ? pilgrimFinale.note(row.id()) : "";
        boolean eventideOwnerLocked = intel instanceof SwordOfEventide mission && locksEventideOwner(row.id(), mission);
        boolean zigguratPending = intel instanceof GAProjectZiggurat && zigguratPending(row.id());
        boolean storyLocked = zigguratPending || kallichorePending || transverseBound || probePending || eventideOwnerLocked;
        boolean offerAssignment = mayChangeAssignment(row, intel, record, contract, storyLocked, finaleStatus);
        boolean hostOnly = intel instanceof GADataFromRuins ruins && !LegacyRuinsRelay.assignable(ruins)
                || intel instanceof GAProbePackage probe && !CoopAcademyProbe.assignmentSupported(sector,probe)
                || intel instanceof GATransverseJump jump && !NativeTransverseJump.canBind(sector, jump);
        boolean personalReissue = offerAssignment && mayReissueGuestRescue(row.id(), intel, player);
        if (personalReissue) opts.add(new Choice(LegacyAcademyRecovery.REISSUE, "在学院重开已失去原目标的营救"));
        if (offerAssignment && hostOnly && LegacyAcademyRecovery.unresolved(sector,intel)
                && (row.owner().isEmpty() || host.equals(row.owner()))) {
            if (host.equals(player)) {
                opts.add(new Choice(LegacyAcademyRecovery.REVIEW, "核对学院原目标并恢复委托"));
                if (docked.test(host,CoopKallichoreAction.ACADEMY_MARKET) && LegacyAcademyRecovery.canReissue(sector,intel))
                    opts.add(new Choice(LegacyAcademyRecovery.REISSUE, "旧目标已消失，在学院结束旧记录并重新接单"));
            } else if (!personalReissue && LegacyAcademyRecovery.pending(sector,row.id()).isEmpty()) {
                opts.add(new Choice(LegacyAcademyRecovery.ASK, "请房主恢复原版学院委托"));
            }
            if (finaleStatus.isEmpty()) finaleStatus = LegacyAcademyRecovery.pending(sector,row.id()).isEmpty()
                    ? "旧档缺少原目标或遭遇凭据，可请求恢复。" : "已登记原生学院委托的恢复请求。";
        }
        if (offerAssignment) {
            if (row.owner().isEmpty() && (!hostOnly || player.equals(host))) opts.add(new Choice("TAKE", "接手此任务"));
            else if (player.equals(row.owner())) opts.add(new Choice("RELEASE", "交回执行权"));
        }
        if (player.equals(row.owner().isEmpty() ? host : row.owner()) && commodityProduction.mayHandOver(row.id(), intel, player)) {
            CoopGuestMirrorHandle.allCurrent().forEach((recipient, fleet) -> {
                if (connected.test(recipient) && !host.equals(recipient) && !player.equals(recipient)) {
                    var name = fleet.getName();
                    if (name == null || name.isBlank() || name.length() > 140) name = recipient;
                    opts.add(new Choice(NativeCommodityProduction.LEGACY_CHOICE + CareerBoard.hash(recipient),
                            "将次月起的生产合同交给 " + name));
                }
            });
        }
        return finaleStatus;
    }

    private boolean mayReissueGuestRescue(String id, IntelInfoPlugin intel, String player) {
        String owner = owners.getOrDefault(id, "");
        return !host.equals(player) && present(player) && (owner.isEmpty() || owner.equals(player))
                && intel instanceof GATransverseJump && !NativeTransverseJump.bound(sector, id)
                && docked.test(player, CoopKallichoreAction.ACADEMY_MARKET)
                && NativeCareerMissions.near(actorFleet(player), sector.getEntityById(CoopKallichoreAction.ACADEMY))
                && LegacyAcademyRecovery.canReissue(sector, intel);
    }

    private boolean mayChangeAssignment(Card row, IntelInfoPlugin intel, ResearchCustody.Entry record,
                                        NativeContractMissions.Kind contract, boolean storyLocked, String finaleStatus) {
        if (remnantOutcomeLocked(row.id()) || captiveCoresLocked(row.id(),intel) || volturn.locked(row.id())
                || NativeSmugglingShipment.exact(intel) || flockTransport.pending(row.id()) || knightField.pending(row.id())
                || knightPatrol.locked(row.id(), intel)
                || NexMissionWork.fragmentsSalvagePending(sector,row.id())) return false;
        if (NativeFieldContracts.fieldDialogInUse(intel, dialog) || NativePassengerContracts.outpostDialogInUse(intel, dialog)) return false;
        if (marketRaids.locked(row.id()) || commodityProduction.locked(row.id()) || passengers.locked(row.id()) || StrayFlockReport.pending(sector,row.id()) || raidAssignments.locked(row.id()) || PERSONAL_MISSIONS.containsKey(intel.getClass().getName()) || volturn.processing(row.id()) || fieldContracts.pending(row.id()) || hamatsu.processing(row.id())) return false;
        if (intel instanceof GADataFromRuins && ruinsActions.ruinsPending(row.id())) return false;
        if ((intel instanceof TheUsurpers || intel instanceof BornanewFilesFalseIdols) && waypoints.pending(row.id())) return false;
        if (intel instanceof GADerelictArtifact && CoopAcademyArtifactPickup.following(sector, row.id())) return false;
        if (intel instanceof GAAtTheGates && (gates.diplomacyPending(row.id()) || kantaJourney.pending(row.id()) || gateRaids.pending(row.id()))) return false;
        if (intel instanceof com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse && coureuse.pending(row.id())) return false;
        if (bounties.hasPrivateOwner(intel) || contract != NativeContractMissions.Kind.NONE || storyLocked) return false;
        if (pilgrimVisits.pending(row.id()) || planetkillerCache.pending(row.id()) || !finaleStatus.isEmpty()) return false;
        if (!baird.state(row.id()).isEmpty() || record != null && !record.state().equals("BEFORE")) return false;
        if (row.group() == 6 && NativeCommodityProduction.mayAssign(intel)) return true;
        return switch (row.group()) {
            case 1, 2, 4, 5, 11 -> true;
            default -> false;
        };
    }

    private void addTransverseJumpChoices(Card row, String player, IntelInfoPlugin intel, List<Choice> opts) {
        if (!(intel instanceof GATransverseJump jump) || player.equals(host) || !player.equals(row.owner())) return;
        if (NativeTransverseJump.canExtract(sector, jump, row.id(), player))
            opts.add(new Choice(NativeTransverseJump.CHOICE, "接回研究人员并登记横轴跳跃补丁"));
        if (NativeTransverseJump.canDeliver(sector, jump, row.id(), player, market -> docked.test(player, market)))
            opts.add(new Choice(NativeTransverseJump.HAND_IN, "向塞贝斯蒂安交接研究人员"));
    }

    private boolean visibleTo(String id, String player) {
        String personalOwner = personalOwners.get(id);
        return personalOwner == null || player.equals(personalOwner);
    }

    private Card archivedCard(String raw, String player) {
        var row = Card.parse(CoopJson.parseObject(raw));
        String procurementNote = procurement.note(row.id());
        row = NativeMissionCardText.appendArchiveNote(row, procurementNote.isEmpty() ? freight.note(row.id()) : procurementNote);
        row = NativeMissionCardText.appendArchiveNote(row, sensorTask.note(row.id()));
        if (tracksResearchCustody(row.group(), identities.get(row.id()))) {
            if (custody.deliveryPending(row.id()))
                row = NativeMissionCardText.reviseArchive(row, "已提交交付，等待原生结果核对", List.of());
            row = NativeMissionCardText.appendArchiveNote(row, CoopAcademyVipMercSurrender.note(sector, row.id(), player));
        }
        String finale = pilgrimFinale.note(row.id());
        String status = finale.isEmpty() ? eventideStatus(row.id()) : finale;
        var choices = new ArrayList<>(receiptChoices(row.id(), identities.get(row.id()), player));
        if (pilgrimage.mayDeferJaspis(row.id(), row.owner(), player))
            choices.add(new Choice(NativePilgrimFinale.DEFER_JASPIS, "暂缓前往基列修道院"));
        if (status.isEmpty() && choices.isEmpty()) return row;
        return NativeMissionCardText.reviseArchive(row, status, choices);
    }

    private boolean mayEscrow(String id, Object intel,ResearchCustody.Entry entry,String player){
        String family=AcademyAdvances.family(intel);
        boolean held=!family.isEmpty() && entry!=null && "RETURN_TO_ACADEMY".equals(entry.stage())
                && sector.getMemoryWithoutUpdate().get("$"+family+"_ref")==intel && sector.getMemoryWithoutUpdate().getBoolean("$"+family+"_needToReturn")
                && !sector.getMemoryWithoutUpdate().getBoolean("$"+family+"_completed");
        held |= intel instanceof GADerelictArtifact artifact && AcademyArtifactHandoff.held(sector, artifact, entry);
        held |= intel instanceof GAKallichore mission && !host.equals(player) && actorFleet(player) != null
                && CoopKallichoreAction.canTransfer(sector, mission, id, entry);
        if (!held) held = ruinsActions.dataStillHeld(intel, entry) || vipActions.stillHeld(intel, entry)
                || intel instanceof GAProbePackage probe && CoopAcademyProbe.carrying(sector, probe, entry);
        return held && present(player) && custody.canTake(entry,player,now.getAsLong(),grace.getAsLong())
                && !present(entry.executor());
    }
    private Set<String> artifactTeammates(boolean includeHost) {
        var seats = new TreeSet<>(CoopGuestMirrorHandle.allCurrent().keySet());
        if (includeHost) seats.add(host);
        else seats.remove(host);
        return seats;
    }
    private boolean canReturnArtifact(String id, GADerelictArtifact mission, String player) {
        return present(player) && !fieldContracts.pending(id)
                && CoopAcademyArtifactReturn.available(sector, mission, custody, id, player, actorFleet(player));
    }
    private boolean mayDeclineEventide(Object intel, String owner, String player) {
        if (!(intel instanceof SwordOfEventide mission) || !owner.isEmpty() && !owner.equals(player)) return false;
        String id = savedIdentity(sector, mission);
        if (id == null || guestEventide.pending(id)) return false;
        var market = NativeEventideInvitation.available(sector, mission);
        return market != null && near(actorFleet(player), market.getPrimaryEntity()) && docked.test(player, market.getId());
    }

    private boolean mayStartGuestEventide(String id, Object intel, String owner, String player) {
        if (host.equals(player) || !connected.test(player) || !owner.isEmpty() && !owner.equals(player)
                || !(intel instanceof SwordOfEventide mission) || !guestEventide.available(id, mission)) return false;
        var market = NativeEventideInvitation.destination(sector, mission);
        var fleet = actorFleet(player);
        return fleet != null && fleet.isAlive() && fleet.getBattle() == null && market != null
                && near(fleet, market.getPrimaryEntity()) && docked.test(player, market.getId());
    }

    private boolean mayLeaveEventideDuel(String identity, SwordOfEventide mission, String player) {
        return !player.equals(host) && eventideDuelExit.permits(identity, mission, player, dialog)
                && near(actorFleet(player), dialog.getInteractionTarget());
    }
    private boolean mayRecoverArtifact(Object intel, String owner, ResearchCustody.Entry record, String player) {
        return intel instanceof GADerelictArtifact mission && canInvestigateWreck(owner, record, player)
                && CoopAcademyArtifactPickup.available(sector, mission, actorFleet(player)) != null;
    }

    private static boolean canInvestigateWreck(String owner, ResearchCustody.Entry record, String player) {
        return (owner.isEmpty() || owner.equals(player)) && record != null && "BEFORE".equals(record.state());
    }



    private static final String RECHECK_MISSION = "RECHECK_MISSION.";

    private List<Choice> receiptChoices(String id, IntelInfoPlugin intel, String player) {
        var choices = new ArrayList<Choice>();
        if (intel instanceof GAProbePackage) {
            if (CoopAcademyProbeEarly.reviewable(sector, id, player)) choices.add(receiptChoice("earlyProbe", "拾荒者仪器包"));
            if (CoopAcademyProbePather.reviewable(sector, id, player)) choices.add(receiptChoice("patherProbe", "左径巡逻交涉"));
        } else if (intel instanceof GADataFromRuins) {
            if (CoopAcademyRuinsDistraction.reviewable(sector, id, player)) choices.add(receiptChoice("ruinsDistraction", "遗迹补给和资料"));
            if (CoopAcademyRuinsParley.reviewable(sector, id, player)) choices.add(receiptChoice("ruinsParley", "遗迹海盗交涉"));
        } else if (intel instanceof GAOutpost) {
            if (fieldContracts.outpostReviewable(id, player)) choices.add(receiptChoice("outpost", "学院前哨谈判"));
        } else if (!AcademyAdvances.family(intel).isEmpty()) {
            String label = intel instanceof com.fs.starfarer.api.impl.campaign.missions.academy.GARansomResearcher
                    ? "学院研究员赎金" : "学院技术物品采购退款";
            if (fieldContracts.purchaseReviewable(id, player)) choices.add(receiptChoice("artifactPurchase", label));
        } else if (intel instanceof GADeliverVIP) {
            if (CoopAcademyVipMercDecoy.reviewable(sector, id, player)) choices.add(receiptChoice("mercDecoy", "佣兵诱饵"));
            if (CoopAcademyVipMercSurrender.reviewable(sector, id, player)) choices.add(receiptChoice("mercSurrender", "佣兵交接"));
            if (CoopAcademyVipParley.reviewable(sector, id, player)) choices.add(receiptChoice("vipParley", "贵宾伏击交涉"));
        } else if (intel instanceof GAProjectZiggurat) {
            if (CoopZigguratBlackmail.reviewable(sector, id, player)) choices.add(receiptChoice("blackmail", "勒索材料报价"));
            if (zigguratInvestigation.reviewable(id, player)) choices.add(receiptChoice("culann", "库兰铸造厂付款"));
        } else if (intel instanceof BornanewFilesFalseIdols) {
            if (waypoints.engineer().reviewable(id, player)) choices.add(receiptChoice("engineer", "原化验费"));
            if (idolsChoices().reviewable(id, player)) choices.add(receiptChoice("idols", "原手套委托"));
        } else if (intel instanceof LuddicKnightErrant) {
            if (knightField.reviewable(id, player)) choices.add(receiptChoice("knight", "游侠骑士决定"));
        } else if (intel instanceof ANewHope) {
            if (volturn.reviewable(id, player)) choices.add(receiptChoice("volturn", "伏尔图恩巡逻交涉"));
        } else if (intel instanceof LuddicPilgrimsPath) {
            if (hesperusPayment.reviewable(id, player)) choices.add(receiptChoice("hesperus", "赫斯珀勒斯贿赂"));
        } else if (intel instanceof SmugglingMission) {
            if (smuggling.reviewable(id, player)) choices.add(receiptChoice("smuggling", "走私货物交接"));
        } else if (MarketRaidContracts.Contract.of(intel) != null && marketRaids.reviewable(id, player)) {
            choices.add(receiptChoice("raidParley", "港口和平交接退款"));
        }
        return choices;
    }

    private FalseIdolsChoices idolsChoices() { return new FalseIdolsChoices(sector, docked, transfers); }

    private static Choice receiptChoice(String route, String title) {
        return new Choice(RECHECK_MISSION + route, "复核原单 · " + title);
    }

    private String recheckReceipt(String actor, String id, String choice) {
        var mission = identities.get(id);
        if (!id.equals(savedIdentity(sector, mission))
                || receiptChoices(id, mission, actor).stream().noneMatch(option -> choice.equals(option.id())))
            return "原任务或回执归属已变化";
        switch (choice.substring(RECHECK_MISSION.length())) {
            case "earlyProbe" -> CoopAcademyProbeEarly.recheck(sector, (GAProbePackage) mission, id, custody, transfers);
            case "patherProbe" -> CoopAcademyProbePather.recheck(sector, (GAProbePackage) mission, id, transfers);
            case "ruinsDistraction" -> CoopAcademyRuinsDistraction.recheck(sector, (GADataFromRuins) mission, id, custody, transfers);
            case "ruinsParley" -> CoopAcademyRuinsParley.recheck(sector, (GADataFromRuins) mission, id, custody.get(id), transfers);
            case "outpost" -> fieldContracts.recheckOutpost(id, (GAOutpost) mission, owners.get(id));
            case "artifactPurchase" -> fieldContracts.recheckPurchase(id, actor);
            case "mercDecoy" -> CoopAcademyVipMercDecoy.recheck(sector, (GADeliverVIP) mission, id, custody, transfers);
            case "mercSurrender" -> CoopAcademyVipMercSurrender.recheck(sector, (GADeliverVIP) mission, id, custody, transfers);
            case "vipParley" -> CoopAcademyVipParley.recheck(sector, (GADeliverVIP) mission, id, custody, transfers);
            case "blackmail" -> CoopZigguratBlackmail.recheck(sector, (GAProjectZiggurat) mission, id, transfers);
            case "culann" -> zigguratInvestigation.recheck(id, (GAProjectZiggurat) mission);
            case "engineer" -> waypoints.engineer().recheck(id, (BornanewFilesFalseIdols) mission, owners.get(id));
            case "idols" -> idolsChoices().recheck(id, (BornanewFilesFalseIdols) mission, owners);
            case "knight" -> knightField.recheck(id, (LuddicKnightErrant) mission);
            case "volturn" -> volturn.recheck(id, (ANewHope) mission);
            case "hesperus" -> hesperusPayment.recheck(id, (LuddicPilgrimsPath) mission);
            case "smuggling" -> smuggling.recheck(id, (SmugglingMission) mission);
            case "raidParley" -> marketRaids.recheckParley(id, (BaseHubMission) mission);
            default -> { return "原任务回执已变化"; }
        }
        return receiptChoices(id, mission, actor).stream().anyMatch(option -> choice.equals(option.id()))
                ? "仍缺原单回执，保留本次记录" : "已复核原单，按本次记录续办";
    }

    String execute(String player, Card card, String choice) {
        if (AcademyMainStory.CARD.equals(card.id()) && !player.equals(host))
            return academyMain.execute(player, actorFleet(player), card, choice, this::assignNativeMission);
        if (AcademyMainStory.INVITATION.equals(card.id()) && !player.equals(host))
            return academyMain.acceptBar(player, actorFleet(player), card, choice, this::assignNativeMission);
        if (AcademySurveyIntroduction.CARD.equals(card.id()) && !player.equals(host))
            return academySurvey.execute(player, actorFleet(player), card, choice, this::assignNativeMission);
        if (choice.startsWith(RECHECK_MISSION)) return recheckReceipt(player, card.id(), choice);
        if (card.id().startsWith(HamatsuReturn.RECEIPT)) return hamatsu.recheck(player,card,choice,identities);
        if (card.id().startsWith(HamatsuKanta.CARD)) return hamatsu.executeKanta(card, player, choice, identities, owners);
        if (card.id().startsWith(AcademyGateSurvey.CARD)) return gateSurvey.choose(player, actorFleet(player), card, choice);
        if (card.id().startsWith(AcademyCelestialPatrol.PREFIX)) return celestialPatrol.choose(card, player, choice);
        if (card.id().startsWith(StrayFlockTransport.PREFIX)) return flockTransport.choose(player,card,choice);
        if (card.id().startsWith(KnightPatherPatrol.PREFIX)) {
            String id = card.id().substring(KnightPatherPatrol.PREFIX.length());
            return knightPatrol.choose(id,active.get(id),player,card,choice);
        }
        if(academyResearch.advances.handles(card))return academyResearch.advances.repay(player,actorFleet(player),card,choice);
        String bountyResult = bounties.select(player, card, choice);
        if (bountyResult != null) return bountyResult;
        for (var handler : choiceHandlers) {
            var reply = handler.execute(player, card, choice);
            if (reply != null) return reply.text();
        }
        return chooseOwnershipOrStory(player, card, choice);
    }

    private NativeReply chooseDuelExit(String player, Card card, String choice) {
        if (NativeEventideDuelExit.CHOICE.equals(choice)) {
            if (!(active.get(card.id()) instanceof SwordOfEventide mission) || !mayLeaveEventideDuel(card.id(), mission, player)) {
                return new NativeReply("决斗离场选项或执行权已变化");
            }
            nativeActor = player;
            try {
                if (!eventideDuelExit.begin(card.id(), mission, player, dialog)) return new NativeReply("决斗离场选项或执行权已变化");
                scan();
                return new NativeReply(eventideDuelExit.note(card.id()));
            } finally {
                nativeActor = null;
            }
        }
        return null;
    }

    private NativeReply chooseRecoveryTarget(String player, Card card, String choice) {
        if (choice.startsWith(NativePlanetkillerCache.ACTION_PREFIX)) return recoverPlanetkillerCache(player, card.id(), choice);
        if (CoopAcademyArtifactPickup.CHOICE.equals(choice)) return recoverAcademyArtifact(player, card.id());
        if (CoopAcademyArtifactPickup.FOLLOW_LEAD.equals(choice) || CoopAcademyArtifactPickup.TAKE_CREW.equals(choice))
            return investigateArtifactWreck(player, card.id(), choice);
        if (choice.startsWith(NativePlanetkillerRelay.ACTION_PREFIX)) return requestPlanetkillerCoordinates(player, card.id(), choice);
        return null;
    }

    private NativeReply recoverPlanetkillerCache(String player, String id, String choice) {
        String owner = owners.getOrDefault(id, "");
        if (host.equals(player) || !owner.isEmpty() && !owner.equals(player) || !(active.get(id) instanceof RecoverAPlanetkiller recovery))
            return new NativeReply("任务执行权已变化");
        var actor = actorFleet(player);
        var cache = planetkillerCache.available(recovery, actor);
        if (cache == null || !NativePlanetkillerCache.action(cache).equals(choice)) return new NativeReply("藏匿点或原生防御状态已变化");
        owners.putIfAbsent(id, player);
        return new NativeReply(planetkillerCache.begin(id, recovery, player, actor, choice)
                ? "已登记回收，可在生涯情报中核对物品" : "藏匿点或原生防御状态已变化");
    }

    private NativeReply recoverAcademyArtifact(String player, String id) {
        var intel = active.get(id);
        if (!mayRecoverArtifact(intel, owners.getOrDefault(id, ""), custody.get(id), player)
                || !CoopAcademyArtifactPickup.take(sector, (GADerelictArtifact) intel, id, player, actorFleet(player), custody))
            return new NativeReply("废船目标、当前执行人或附近敌情已变化");
        owners.putIfAbsent(id, player);
        return new NativeReply(custody.deliverable(custody.get(id), player)
                ? "已取得废船任务物件，持有人和交付权已登记" : "取件已登记，等待原生结果核对");
    }

    private NativeReply investigateArtifactWreck(String player, String id, String choice) {
        if (host.equals(player) || !(active.get(id) instanceof GADerelictArtifact mission)
                || !canInvestigateWreck(owners.getOrDefault(id, ""), custody.get(id), player)
                || !CoopAcademyArtifactPickup.followLead(sector, mission, id, player, actorFleet(player), choice, transfers))
            return new NativeReply("原废船、当前执行人或附近敌情已变化");
        owners.putIfAbsent(id, player);
        return new NativeReply(CoopAcademyArtifactPickup.following(sector, id)
                ? "已登记调查，等待原舰队生成" : "已调查原废船，后续原舰队见生涯情报");
    }

    private NativeReply requestPlanetkillerCoordinates(String player, String id, String choice) {
        var intel = active.get(id);
        String owner = owners.getOrDefault(id, "");
        if (!(intel instanceof RecoverAPlanetkiller recovery) || !owner.isEmpty() && !owner.equals(player))
            return new NativeReply("任务执行权已变化");
        String faction = PersonalCommissions.forPlayer(sector, player);
        var actor = actorFleet(player);
        var relay = NativePlanetkillerRelay.available(sector, recovery, faction, actor);
        if (relay == null || !NativePlanetkillerRelay.action(relay).equals(choice)) return new NativeReply("中继站、委任或原生剧情状态已变化");
        owners.putIfAbsent(id, player);
        return new NativeReply(NativePlanetkillerRelay.contact(sector, recovery, faction, actor, choice)
                ? "已取得原生任务坐标" : "原生坐标状态待核对");
    }

    private NativeReply chooseEventideInvitation(String player, Card card, String choice) {
        if (NativeEventideRelay.START.equals(choice)) {
            var intel = active.get(card.id());
            if (!mayStartGuestEventide(card.id(), intel, owners.getOrDefault(card.id(), ""), player)
                    || !guestEventide.issue(card.id(), (SwordOfEventide) intel, player)) return new NativeReply("舞会邀请、停靠或执行权已变化");
            owners.put(card.id(), player);
            return new NativeReply("出席权已确认，请在本人舰队打开事件湖原版舞会邀请");
        }
        if (NativeEventideInvitation.CHOICE.equals(choice)) {
            var intel = active.get(card.id());
            if (!mayDeclineEventide(intel, owners.getOrDefault(card.id(), ""), player)) return new NativeReply("邀请或停靠状态已变化");
            owners.putIfAbsent(card.id(), player);
            return new NativeReply(NativeEventideInvitation.decline(sector, (SwordOfEventide) intel)
                    ? "已拒绝舞会邀请" : "原生邀请状态待核对");
        }
        return null;
    }

    private NativeReply chooseAcademyAction(String player, Card card, String choice) {
        var researchOperation = AcademyResearchFlow.operation(card, choice);
        if (researchOperation != null)
            return new NativeReply(academyResearch.execute(researchOperation, host, player, card, actorFleet(player)));
        return null;
    }

    private NativeReply chooseZigguratAction(String player, Card card, String choice) {
        if (ZigguratDebrief.REPORT.equals(choice)) {
            if (!(active.get(card.id()) instanceof GAProjectZiggurat mission) || player.equals(host)
                    || !player.equals(owners.get(card.id())) || !zigguratDebrief.begin(card.id(), mission, player, actorFleet(player)))
                return new NativeReply("调查人、学院停靠或原任务阶段已变化");
            return new NativeReply("已向拜尔德交付扫描，个人酬劳见任务情报");
        }
        if (choice.startsWith(ZigguratInvestigation.PREFIX)) {
            if (!(active.get(card.id()) instanceof GAProjectZiggurat mission) || player.equals(host)
                    || !card.owner().isEmpty() && !player.equals(card.owner())
                    || !zigguratInvestigation.choose(card.id(), mission, player, actorFleet(player), choice))
                return new NativeReply("调查人、原地点或任务阶段已变化");
            owners.putIfAbsent(card.id(), player);
            return new NativeReply("已登记原调查步骤，进展及回执见任务情报");
        }
        if (CoopZigguratBlackmail.isChoice(choice)) {
            if (!(active.get(card.id()) instanceof GAProjectZiggurat mission) || player.equals(host)
                    || !card.owner().isEmpty() && !player.equals(card.owner())
                    || !CoopZigguratBlackmail.beginGuest(sector, mission, card.id(), player, choice, actorFleet(player), docked, transfers)
                    && !CoopZigguratBlackmail.begin(sector, mission, card.id(), player, choice, actorFleet(player), dialog, transfers)) {
                return new NativeReply("海盗联系人、谈判报价或任务执行权已变化");
            }
            owners.putIfAbsent(card.id(), player);
            return new NativeReply("已登记谈判，可在任务情报查看成交与付款结果");
        }
        if (CoopZigguratEncounter.SCAN.equals(choice)) {
            if (!(active.get(card.id()) instanceof GAProjectZiggurat mission) || player.equals(host)
                    || !card.owner().isEmpty() && !player.equals(card.owner())) return new NativeReply("执行人或任务阶段已变化");
            String operation = CareerBoard.hash(CoopNexCommandLedger.json(
                    List.of(player, card.id(), card.revision(), choice)));
            if (!CoopZigguratEncounter.scan(sector, mission, actorFleet(player), player, operation, card.revision())) {
                return new NativeReply("舰船、距离或任务阶段已变化");
            }
            owners.putIfAbsent(card.id(), player);
            return new NativeReply("黑站舰船扫描已交给学院任务。可从原生舰队对话发起战斗");
        }
        return null;
    }

    private boolean zigguratPending(String id) {
        return CoopZigguratBlackmail.pending(sector, id) || zigguratInvestigation.pending(id) || zigguratDebrief.pending(id);
    }

    private NativeReply chooseCustodyAction(String player, Card card, String choice) {
        String id = card.id();
        var intel = active.get(id);
        if(choice.equals("ESCROW")){
            var e=custody.get(id);
            if(!mayEscrow(id,intel,e,player)||!custody.take(id,e.version(),player,now.getAsLong(),grace.getAsLong()))return new NativeReply("持有状态已变化");
            owners.put(id,player);
            if (intel instanceof GADeliverVIP vip) CoopAcademyVipDelivery.routeFailureStanding(sector, vip, id, host, player);
            if (intel instanceof GAKallichore mission) CoopKallichorePatrol.follow(mission, player);
            return new NativeReply("交付权已转入任务托管");
        }
        if (AcademyArtifactHandoff.handles(choice)) {
            var record = custody.get(id);
            boolean derelict = intel instanceof GADerelictArtifact artifact && AcademyArtifactHandoff.held(sector, artifact, record);
            boolean kallichoreArchive = intel instanceof GAKallichore mission && !host.equals(player)
                    && CoopKallichoreAction.canTransfer(sector, mission, id, record);
            if (!derelict && !kallichoreArchive) return new NativeReply("原委托或交付权已变化");
            String result = artifactHandoff.choose(id, player, choice, artifactTeammates(derelict));
            var custodyAfter = custody.get(id);
            if (custodyAfter != null && ResearchCustody.carries(custodyAfter)) {
                String carrier = custodyAfter.executor();
                owners.put(id, carrier);
                if (intel instanceof GAKallichore mission) CoopKallichorePatrol.follow(mission, carrier);
            }
            return new NativeReply(result);
        }
        if (!(intel instanceof GADerelictArtifact artifact)) return null;
        if (CoopAcademyArtifactPickup.RECHECK.equals(choice)) {
            scan();
            var record = custody.get(card.id());
            return new NativeReply(record != null && ResearchCustody.carries(record)
                    ? "已用原取物回执核对持有人" : "暂缺能确认持有人的原取物回执，已保留任务与物件");
        }
        if(choice.equals("RETURN_WIDGET")){
            if(!canReturnArtifact(card.id(),artifact,player)||!custody.beginDelivery(card.id(),player))
                return new NativeReply("交付地点或持有人已变化");
            CoopAcademyArtifactReturn.resume(sector, artifact, custody, card.id(), host, transfers);
            return new NativeReply(custody.get(card.id()).deliveryPending()?"已提交交付，等待原生结果核对":"原生委托已完成");
        }
        return null;
    }

    private NativeReply chooseBairdAction(String player, Card card, String choice) {
        if (choice.equals(AcademyBairdFlow.MEET) || choice.equals(AcademyBairdFlow.PROBES)
                || choice.equals(AcademyBairdFlow.FIKENHILD)) {
            if (!(active.get(card.id()) instanceof com.fs.starfarer.api.impl.campaign.missions.academy.GATalkToBaird intro)
                    || player.equals(host) || !card.owner().isEmpty() && !player.equals(card.owner())) {
                return new NativeReply("会谈条件或执行人已变化");
            }
            String result = baird.execute(card.id(), intro, player, actorFleet(player), choice, this::assignNativeMission);
            if (!baird.state(card.id()).isEmpty()) owners.putIfAbsent(card.id(), player);
            return new NativeReply(result);
        }
        return null;
    }

    private String chooseOwnershipOrStory(String player, Card card, String choice) {
        if (Set.of(LegacyAcademyRecovery.ASK,LegacyAcademyRecovery.REVIEW,LegacyAcademyRecovery.REISSUE).contains(choice)) {
            var mission = active.get(card.id());
            if (!LegacyAcademyRecovery.unresolved(sector,mission)) return "原委托已恢复，请刷新情报";
            if (LegacyAcademyRecovery.ASK.equals(choice)) {
                if (player.equals(host) || !card.owner().isEmpty()) return "委托归属已变化";
                LegacyAcademyRecovery.request(sector,card.id(),player);
                return "已请房主核对本次原生委托";
            }
            if (LegacyAcademyRecovery.REISSUE.equals(choice)) {
                String owner = owners.getOrDefault(card.id(), "");
                boolean allowed = player.equals(host) ? (owner.isEmpty() || player.equals(owner))
                        && docked.test(player, CoopKallichoreAction.ACADEMY_MARKET) : mayReissueGuestRescue(card.id(), mission, player);
                if (!allowed || !LegacyAcademyRecovery.reissue(sector,mission,card.id()))
                    return "旧目标或已有行动记录发生变化，需保留原任务";
                owners.remove(card.id(),player);
                return "已结束找不到目标的旧记录。重新联系塞贝斯蒂安可接原版委托";
            }
            if (!player.equals(host) || !card.owner().isEmpty() && !host.equals(card.owner())) return "委托归属已变化";
            if (mission instanceof GATransverseJump jump && NativeTransverseJump.confirmOriginalRescue(sector,jump,card.id())) {
                owners.remove(card.id(),host);
                return "已恢复原目标的接手入口，可以在同一任务继续营救";
            }
            owners.put(card.id(),host);
            return "已交房主从原生对话继续。若目标确已消失，可在学院重新接单";
        }
        if (choice.startsWith(NativeCommodityProduction.LEGACY_CHOICE)) {
            if (!player.equals(owners.getOrDefault(card.id(), host))
                    || !(active.get(card.id()) instanceof com.fs.starfarer.api.impl.campaign.missions.CommodityProductionMission mission))
                return "原合同暂不可移交";
            for (String recipient : CoopGuestMirrorHandle.allCurrent().keySet()) {
                if (host.equals(recipient) || player.equals(recipient) || !connected.test(recipient)
                        || !choice.equals(NativeCommodityProduction.LEGACY_CHOICE + CareerBoard.hash(recipient))) continue;
                if (!commodityProduction.handOver(card.id(), mission, player, recipient)) break;
                owners.put(card.id(), recipient);
                return "已移交余下的生产合同，本月原账不改，从次月按接手人殖民地产量结算";
            }
            return "原合同或客机席位已变化";
        }
        if ("TAKE".equals(choice) || "RELEASE".equals(choice)) return changeOwner(player, card.id(), choice);
        if (NativeTransverseJump.CHOICE.equals(choice)) {
            if (!(active.get(card.id()) instanceof GATransverseJump jump)
                    || !player.equals(owners.get(card.id())) || player.equals(host)) return "研究人员营救权限已变化";
            return NativeTransverseJump.extract(sector, jump, card.id(), player, entitlements)
                    ? "研究人员已登舰，房间成员将同步获得横轴跳跃补丁" : "目标、敌情或原生回执已变化";
        }
        if (NativeTransverseJump.HAND_IN.equals(choice)) {
            if (!(active.get(card.id()) instanceof GATransverseJump jump) || player.equals(host)
                    || !player.equals(owners.get(card.id()))
                    || !NativeTransverseJump.deliver(sector, jump, card.id(), player,
                    market -> docked.test(player, market), transfers)) return "交接人、学院停靠或原生任务阶段已变化";
            return NativeTransverseJump.deliveryPending(sector, card.id()) ? "原生交接结果待核对" : "研究人员已交接";
        }
        return selectStoryDialog(player, card.id(), choice);
    }

    private String changeOwner(String player, String id, String choice) {
        var intel = active.get(id);
        String locked = ownershipLock(id, intel);
        if (locked != null) return locked;
        if (intel instanceof BornanewFilesFalseIdols idols) {
            boolean take = "TAKE".equals(choice);
            if (take ? owners.containsKey(id) : !player.equals(owners.get(id))) return "原伪像委托的执行人已变化";
            if (!FalseIdolsLead.prepareHandoff(sector, idols, player)) return "原左径拦截舰或战斗结果仍待核对";
        }
        if ("TAKE".equals(choice)) {
            if (!host.equals(player) && !passengers.assign(id,intel,player)) return "无法核对原有乘客、遗迹目标或任务阶段";
            if (!host.equals(player) && NativeCommodityProduction.exact(intel)
                    && !commodityProduction.assign(id,(com.fs.starfarer.api.impl.campaign.missions.CommodityProductionMission)intel,player))
                return "原生商品生产合同已开始付款，或无法核对本次归属";
            if (!host.equals(player) && MarketRaidContracts.Contract.of(intel)!=null && !marketRaids.assign(id,(BaseHubMission)intel,player)) return "原生港口突袭任务目前无法移交";
            if (!host.equals(player) && NativeRaidAssignments.supported(intel) && !raidAssignments.assign(id,(BaseHubMission)intel,player)) return "原生军事委托目前无法移交";
            if (intel instanceof GATransverseJump jump && !player.equals(host)
                    && !NativeTransverseJump.bind(sector, jump, id, player)) return "原生巡逻组已活动或任务条件已变化";
            if (intel instanceof ANewHope passage && (!player.equals(host) || volturn.reservedForGuest(id))
                    && !volturn.assign(id,passage,player)) return "原伏尔图恩巡逻舰或航线无法核对";
            if (intel instanceof LuddicKnightErrant knight) knightField.bindTravel(id, knight, player);
            if (intel instanceof BornanewFilesFalseIdols idols) NexMissionTravel.bind(idols,player);
            if (NativeDeadDrops.exact(intel)) NexMissionTravel.bind((BaseHubMission) intel, player);
            if (intel instanceof GADataFromRuins ruins && !player.equals(host)) {
                if (!LegacyRuinsRelay.assignable(ruins)) return "旧档遗迹或原版海盗遭遇无法核对";
                CoopAcademyRuinsMission.bindPirateRange(ruins, player);
            }
            owners.put(id, player);
            if (intel instanceof GAAtTheGates gates && !host.equals(player)) AcademyMagecPassage.resume(sector, host, id, gates);
        } else {
            if (intel instanceof ANewHope passage && volturn.assignedTo(id, player) && !volturn.release(id, passage, player))
                return "当前乘客或巡逻舰无法安全交接";
            if (owners.remove(id, player)) {
                if (intel instanceof LuddicKnightErrant knight) knightField.bindTravel(id, knight, null);
                if (intel instanceof BornanewFilesFalseIdols idols) NexMissionTravel.bind(idols, null);
                if (NativeDeadDrops.exact(intel)) NexMissionTravel.bind((BaseHubMission) intel, host);
            }
        }
        if (intel instanceof BaseHubMission research && AcademyResearchStanding.handles(research))
            AcademyResearchStanding.reconcile(sector, id, research, host, owners.get(id));
        clicks.put(id, UUID.randomUUID().toString());
        return "已处理";
    }

    private String ownershipLock(String id, IntelInfoPlugin intel) {
        if (intel instanceof GACelestialObject && AcademyCelestialPatrol.awaitingPayment(sector, id))
            return "正在核对当前执行人对原左径巡逻的付款";
        if (intel instanceof GADerelictArtifact && CoopAcademyArtifactPickup.following(sector, id)) return "需先确认废船调查结果";
        if (intel instanceof GAAtTheGates && gates.diplomacyPending(id)) return "需先确认本人的达乌德会谈回执";
        if (intel instanceof GAAtTheGates && kantaJourney.pending(id)) return "需先确认本人的坎塔或科顿会谈回执";
        if (intel instanceof GAAtTheGates && gateRaids.pending(id)) return "需先确认本人的原突袭和撤离结果";
        if (intel instanceof GAAtTheGates mission && mission.getCurrentStage() == GAAtTheGates.Stage.ZAL_TO_GALATIA
                && NativeJanusConclusion.blocksNativeSelection(sector)) return "请由已获授权的舰队完成学院会谈";
        if (NexMissionWork.fragmentsSalvagePending(sector,id)) return "母舰打捞物正在登记给实际执行人";
        if (knightField.pending(id) || knightPatrol.locked(id,intel)) return "游侠骑士的原拦截舰或待结算答复已绑定执行人";
        if (flockTransport.pending(id)) return "幸存者运输登记在实际舰队名下";
        if (NativeSmugglingShipment.exact(intel)) return "请通过走私货物托管和交接转交";
        if (remnantOutcomeLocked(id)) return "余晖防御战的本人报酬或损失已登记";
        if (captiveCoresLocked(id,intel)) return "请通过被俘核心的托管凭据转交";
        if (intel instanceof BaseHubMission mission && NexMissionWork.LOST_SCIENTIST.equals(mission.getMissionId())
                && CareerBoard.table(sector.getPersistentData(),NexScientistJourney.PAPER_TABLE).containsKey(id))
            return "请通过文员困局的论文托管凭据转交";
        if (volturn.locked(id)) return "原伏尔图恩巡逻舰已锁定本次乘客的护送人";
        if (volturn.processing(id)) return "即将抵达，正在登记原乘客交付结果";
        if (intel instanceof TheUsurpers && waypoints.pending(id)) return "正在核对安全屋或原任务行动的回执";
        if (intel instanceof BornanewFilesFalseIdols && waypoints.pending(id)) return "正在核对伪像的付款、登陆或交卷回执";
        if (NativeFieldContracts.fieldDialogInUse(intel, dialog) || NativePassengerContracts.outpostDialogInUse(intel, dialog)) return "当前现场对话尚未结束";
        if (passengers.locked(id)) return "请通过原委托的托管和交接按钮转交";
        if (commodityProduction.locked(id)) return "该生产合同按已登记的殖民地产量向执行人付款";
        if (marketRaids.locked(id)) return "此港口突袭已绑定受托人和原生报酬";
        if (raidAssignments.locked(id)) return "军事委托已绑定受托人和原生报酬";
        if (!AcademyAdvances.family(intel).isEmpty() && custody.get(id)!=null && ResearchCustody.carries(custody.get(id))) return "该物品或乘客已登记，请由执行人交付，掉线超过宽限期可由队友接手";
        if (fieldContracts.pending(id)) return "当前执行人的现场交易或陆战行动正在结算";
        if (intel instanceof GAProjectZiggurat && zigguratPending(id)) return "泽古拉特调查人的付款或交卷正在结算";
        if (intel instanceof SwordOfEventide mission && locksEventideOwner(id, mission)) return "原生决斗已经开始或离场结果待核对";
        if (bounties.hasPrivateOwner(intel)) return "这份原生移动赏金属于最初接取的玩家";
        if (intel instanceof GADataFromRuins && ruinsActions.ruinsPending(id)) return "正在核对当前执行人的原版遗迹行动";
        if (intel instanceof com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse && coureuse.pending(id))
            return "原任务已登记调查付款或库鲁兹的护送人";
        if (intel instanceof GAProbePackage probe && (CoopAcademyProbe.traceLocked(sector, probe, id)
                || CoopAcademyProbe.pending(sector, id) || CoopAcademyProbePather.ownerLocked(probe)))
            return "当前执行人已追踪拾荒舰队或正在等待原生回执";
        return null;
    }

    private boolean remnantOutcomeLocked(String id) {
        return CareerBoard.table(sector.getPersistentData(), "salvationOwnerOutcome").containsKey(id);
    }

    private boolean captiveCoresLocked(String id, IntelInfoPlugin intel) {
        return intel instanceof BaseHubMission mission && "nex_remM1".equals(mission.getMissionId())
                && ("RETURN_CORES".equals(String.valueOf(mission.getCurrentStage()))
                || CareerBoard.table(sector.getPersistentData(), NexCaptiveCores.TABLE).containsKey(id));
    }
    private String selectStoryDialog(String player, String id, String choice) {
        var intel=active.get(id);
        if(!nativeOption(intel,choice,player))return "该原生选项已关闭";
        owners.putIfAbsent(id,player);
        clicks.put(id,UUID.randomUUID().toString());
        nativeActor=player;
        try {
            dialog.getPlugin().optionSelected(NativeStorySchema.LABELS.get(choice), choice);
            if (!player.equals(host) && ("nex_remLostSci_findScientist9Keep".equals(choice) || "nex_remLostSci_findScientist9Destroy".equals(choice))
                    && "exerelin.campaign.intel.missions.remnant.RemnantLostScientist".equals(intel.getClass().getName())) {
                var memory=sector.getCharacterData().getMemory();
                boolean destroyed=choice.endsWith("Destroy");
                if (memory.contains("$nex_remLostSci_destroyedPaper") && memory.getBoolean("$nex_remLostSci_destroyedPaper")==destroyed)
                    CareerBoard.table(sector.getPersistentData(),NexScientistJourney.PAPER_TABLE).putIfAbsent(id,
                            CoopNexCommandLedger.json(Map.of("actor",player,"paper",destroyed?"destroyed":"kept")));
            }
            scan();
            if (intel instanceof LuddicKnightErrant knight) {
                return NativeKnightOptions.verified(knight, sector.getMemoryWithoutUpdate(), choice)
                        ? "原生剧情已推进" : "原生剧情状态待核对";
            }
        } finally {
            nativeActor = null;
        }
        clicks.put(id, UUID.randomUUID().toString());
        return "已处理";
    }
}
