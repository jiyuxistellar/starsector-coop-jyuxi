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
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATransverseJump;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicPilgrimsPath;
import com.fs.starfarer.api.impl.campaign.missions.SwordOfEventide;
import com.fs.starfarer.api.impl.campaign.missions.RecoverAPlanetkiller;
import com.fs.starfarer.api.impl.campaign.missions.ProcurementMission;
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
    private static final Map<String,Integer> OTHER=Map.ofEntries(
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
            Map.entry("exerelin.campaign.intel.diplomacy.AllianceOfferIntel",9),
            Map.entry(NexDiplomacyOutcomes.TYPE,9),
            Map.entry("exerelin.campaign.intel.groundbattle.GroundBattleIntel",10),
            Map.entry("exerelin.campaign.intel.invasion.InvasionIntel",10),
            Map.entry("exerelin.campaign.intel.invasion.CounterInvasionIntel",10),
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
    void accepted(Object mission){if(mission!=null && group(mission.getClass().getName())==2)approvals.add(mission);}

    private final NativeBountyFlow bounties;
    private final Map<String,IntelInfoPlugin> identities;
    private final Map<String,String> archive, owners, clicks, storyIdentities;
    private final Map<String,IntelInfoPlugin> active=new LinkedHashMap<>();
    private final Map<String,Card> live=new LinkedHashMap<>();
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
        this.sector=sector;this.host=host;this.connected=connected;this.now=now;this.grace=grace;this.custody=new ResearchCustody(sector.getPersistentData());
        this.entitlements=entitlements;
        this.transfers = transfers;
        this.pilgrimVisits = new NativePilgrimVisits(sector, entitlements, transfers);
        this.pilgrimFinale = new NativePilgrimFinale(sector, entitlements);
        this.eventideDuelExit = new NativeEventideDuelExit(sector);
        this.eventideOutcome = new NativeEventideOutcome(sector,host);
        this.guestEventide = new NativeEventideRelay.Host(sector);
        this.planetkillerCache = new NativePlanetkillerCache(sector, entitlements);
        var data=sector.getPersistentData();
        identities=(Map<String,IntelInfoPlugin>)data.computeIfAbsent(REFERENCES,k->new LinkedHashMap<String,IntelInfoPlugin>());
        archive=CareerBoard.table(data,"history");owners=CareerBoard.table(data,"owners");clicks=CareerBoard.table(data,"choices");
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
        academyProjects = new NativeAcademyProjectChoices(sector, host, baird, this::actorFleet, kallichore);
        choiceHandlers = List.of(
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
        var profile=NativeStorySchema.schema(cls);
        if(profile!=null)return profile.group();
        if(cls.equals("com.fs.starfarer.api.impl.campaign.missions.CustomProductionContract")
                ||cls.equals("com.fs.starfarer.api.impl.campaign.missions.CommodityProductionMission"))return 6;
        var kind=CoopMissionPolicy.forClass(cls);
        if(kind!=null && kind!=CoopMissionPolicy.Kind.PRIVATE)return 5;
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
    void scan() {
        var manager = sector.getIntelManager();
        if (manager == null) return;
        var previouslyRegistered = resumeRegisteredMissions();
        Set<String> present = new HashSet<>();
        live.clear();
        active.clear();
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
        if (intel == null || CoopGuestMilitaryBounty.owns(sector, intel)) return;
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
        if (NexDiplomacyOutcomes.TYPE.equals(type)) diplomacyOutcomes.observe(id, intel);
        else storeObservation(id, intel, observeMission(intel, id, type, group, memories));
    }

    private String registerVisibleMission(IntelInfoPlugin intel, Set<String> present) {
        if (identities.size() >= 4096) return null;
        String id = UUID.randomUUID().toString();
        identities.put(id, intel);
        present.add(id);
        if (intel instanceof GAKallichore mission) CoopKallichoreAction.advance(sector, mission, id, transfers);
        return id;
    }

    private void storeObservation(String id, IntelInfoPlugin intel, Card row) {
        if (row == null) return;
        if ("进行中".equals(row.state()) || "可接取".equals(row.state())) {
            active.put(id, intel);
            live.put(id, row);
        } else if (archive.size() < 32768 || archive.containsKey(id)) {
            archive.put(id, CoopNexCommandLedger.json(row.wire()));
        }
    }

    private IdentityHashMap<IntelInfoPlugin, String> resumeRegisteredMissions() {
        bounties.advance();
        resumeMission("jaspis-route", "the deferred Jaspis route", pilgrimFinale::reconcileJaspis);
        resumeMission("planetkiller-cache", "the native planetkiller cache", () -> planetkillerCache.resume(identities));
        var indexed = new IdentityHashMap<IntelInfoPlugin, String>();
        identities.forEach((id, intel) -> {
            indexed.put(intel, id);
            resumeContract(id, intel);
            resumeAcademyMission(id, intel);
            resumeChurchMission(id, intel);
            if (intel instanceof CoopAcademyRuinsMission mission) {
                resumeMission("ruins-distraction", "the native decivilized ruins",
                        () -> academyResearch.reconcileRuins(id, host, owners.get(id), mission));
            }
            resumeMission("research-delivery", "native Academy delivery",
                    () -> academyResearch.reconcileDelivery(id, host, owners.get(id), intel));
        });
        return indexed;
    }

    private void resumeContract(String id, IntelInfoPlugin intel) {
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
        if (intel instanceof GATransverseJump mission) {
            resumeMission("ga-transverse-jump", "transverse jump extraction", () -> {
                NativeTransverseJump.advance(sector, mission, id, entitlements);
                NativeTransverseJump.advanceDelivery(sector, mission, id, transfers);
            });
        }
        if (intel instanceof GAProjectZiggurat mission) {
            resumeMission("ziggurat-blackmail", "Ziggurat negotiation",
                    () -> CoopZigguratBlackmail.advance(sector, mission, id, transfers));
        }
        if (intel instanceof GAKallichore mission) {
            resumeMission("kallichore-delivery", "Kallichore delivery", () -> {
                CoopKallichoreAction.advance(sector, mission, id, transfers);
                NativeKallichorePatrolChoice.advance(sector, mission, id, transfers);
            });
        }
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
        baird.advance(id, intel, this::assignNativeMission);
        if (intel instanceof LuddicPilgrimsPath pilgrimage) pilgrimVisits.advance(id, pilgrimage);
        var reading = NativeMissionObservation.read(sector, intel, type, group);
        if (reading == null) return null;
        String identity = reading.identity(intel, id, storyIdentities,
                scope -> memories.computeIfAbsent(scope, this::storyMemory));
        if (group == 2) observeResearchCustody(id, intel, reading.stage());
        String owner = observedOwner(id, intel, reading.sensor());
        var bounty = bounties.observe(id, intel, owner);
        return Card.of(id, group, reading.title(), reading.detail() + (bounty == null ? "" : bounty.detail()),
                owner, bounty == null ? reading.target() : bounty.target(), reading.state(),
                type + "|" + identity + (bounty == null ? "" : bounty.revision()), List.of());
    }

    private String observedOwner(String id, IntelInfoPlugin intel, AnalyzeEntityMissionIntel sensor) {
        String owner = owners.getOrDefault(id, "");
        if (sensor != null) return sensorTask.observe(sensor, id);
        if (NativeProcurementHandoff.exact(intel)) return procurement.owner(id);
        if (NativeLegacyFreight.exact(intel)) return freight.owner(id);
        return owner;
    }

    private void observeResearchCustody(String id, IntelInfoPlugin intel, String stage) {
        if (intel instanceof CoopAcademyRuinsMission && ruinsActions.ruinsPending(id)) return;
        boolean carrying=stage.equals("GET_IN_COMMS_RANGE")||stage.equals("RETURN_TO_ACADEMY")||stage.equals("DELIVER_VIP");
        var record=custody.observe(id,stage,carrying,approvals.remove(intel),nativeActor==null?host:nativeActor);
        if (intel instanceof GADeliverVIP vip) record = vipActions.reconcileHolder(id, vip);
        if(record.state().equals("HELD"))custody.presence(id,record.holder().equals(host)||connected.test(record.holder()),now.getAsLong());
        if (stage.equals("COMPLETED") && intel instanceof CoopAcademyRuinsMission && custody.deliverable(record, host)) {
            custody.delivered(id);
        }
    }

    private void pruneMissingMissions(Set<String> present, Map<IntelInfoPlugin, String> previous) {
        // Mission creation during a Baird replay is visible to the next scan.
        identities.entrySet().removeIf(e -> !present.contains(e.getKey()) && previous.containsKey(e.getValue())
                && !awaitsNativeReceipt(e.getKey(), e.getValue()));
    }

    private boolean awaitsNativeReceipt(String id, IntelInfoPlugin intel) {
        if (planetkillerCache.pending(id) || custody.deliveryPending(id)) return true;
        if (intel instanceof GADeliverVIP && CoopAcademyVipMercSurrender.pending(sector, id)) return true;
        if (procurement.pending(id) || freight.pending(id)) return true;
        if (intel instanceof GATransverseJump) return NativeTransverseJump.deliveryPending(sector, id);
        if (intel instanceof GAProjectZiggurat) return CoopZigguratBlackmail.pending(sector, id);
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

    private final class ResearchMissions implements AcademyResearchFlow.NativeMissions {
        @Override public String assign(BaseHubMission mission, String player) {
            return assignNativeMission(mission, player);
        }

        @Override public boolean owns(String missionId, String player) {
            return player.equals(owners.get(missionId));
        }

        @Override public void refreshAccepted(BaseHubMission mission, String player) {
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
        return assignNativeMission(identities, owners, mission, player);
    }

    @SuppressWarnings("unchecked")
    static boolean registerGuestMobileBounty(Map<String, Object> data, IntelInfoPlugin mission, String player) {
        var identities = (Map<String, IntelInfoPlugin>) data.computeIfAbsent(REFERENCES,
                key -> new LinkedHashMap<String, IntelInfoPlugin>());
        var owners = CareerBoard.table(data, "owners");
        String id = assignNativeMission(identities, owners, mission, player);
        return player.equals(owners.get(id));
    }

    private static String assignNativeMission(Map<String, IntelInfoPlugin> identities, Map<String, String> owners,
                                              IntelInfoPlugin mission, String player) {
        for (var entry : identities.entrySet()) {
            if (entry.getValue() == mission) {
                owners.putIfAbsent(entry.getKey(), player);
                return entry.getKey();
            }
        }
        if (identities.size() >= 4096) throw new IllegalStateException("Native mission identity journal full");
        String id = UUID.randomUUID().toString();
        identities.put(id, mission);
        owners.put(id, player);
        return id;
    }

    private CampaignFleetAPI actorFleet(String player) {
        return player.equals(host) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(player);
    }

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
        if (intel instanceof GAKallichore && !player.equals(host) && CoopKallichoreAction.usesActorAction(option)) return false;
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
        if (!(mission instanceof LuddicKnightErrant) && !(mission instanceof SwordOfEventide)
                && !(mission instanceof RecoverAPlanetkiller) && !(mission instanceof LuddicPilgrimsPath)) return false;
        String identity = savedIdentity(current, mission);
        String owner = identity == null ? null : owners.get(identity);
        return owner != null && !owner.equals(host) && !owner.equals(nativeActor);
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
    List<Card> cards(String player) {
        List<Card> rows = new ArrayList<>();
        for (Card row : live.values()) rows.add(liveCard(row, player));
        if (!player.equals(host)) {
            rows.addAll(academyResearch.cards(player, actorFleet(player)));
            rows.addAll(bounties.cards(player));
        }
        rows.addAll(diplomacyOutcomes.cards(player));
        for (String raw : archive.values()) rows.add(archivedCard(raw, player));
        return rows;
    }

    private Card liveCard(Card row, String player) {
        var intel = active.get(row.id());
        var schema = NativeStorySchema.schema(intel.getClass().getName());
        var contract = NativeContractMissions.kind(intel);
        var opts = new ArrayList<Choice>();
        contracts.addChoices(contract, intel, row.id(), player, opts);
        addDialogChoices(row, player, intel, schema, opts);
        academyProjects.add(row, player, intel, dialog, opts);

        var record = row.group() == 2 ? custody.get(row.id()) : null;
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
        if (ruinsActions.canRecoverData(intel, row.owner(), record, player)) opts.add(new Choice(AcademyRuinsMissionActions.RECOVER_DATA, "派遣小队取得遗迹资料"));
        String note = "";
        if (intel instanceof CoopAcademyRuinsMission ruins && !player.equals(host) && connected.test(player)) {
            note = ruinsActions.encounterChoices(row, player, ruins, record, opts);
        }
        if (!player.equals(host) && mayRecoverArtifact(intel, row.owner(), record, player)) {
            opts.add(new Choice(CoopAcademyArtifactPickup.CHOICE, "派遣打捞队取得任务物件"));
        }
        return note;
    }

    private String addDeliveryChoices(Card row, String player, IntelInfoPlugin intel, ResearchCustody.Entry record,
                                      String pickupNote, List<Choice> opts) {
        String surrender = vipActions.addChoices(row.id(), player, intel, record, opts);
        var probe = probes.choices(row, player, intel, record, opts);
        if (ruinsActions.canTransmitData(intel, record, player)) opts.add(new Choice(AcademyRuinsMissionActions.TRANSMIT_DATA, "使用通讯中继发送资料"));
        if (record == null || record.state().equals("BEFORE"))
            return probe.custodyNote().isEmpty() ? pickupNote : probe.custodyNote();
        if (mayEscrow(intel, record, player)) opts.add(new Choice("ESCROW", "接手离线玩家的交付权"));
        if (canReturnArtifact(intel, record, player)) opts.add(new Choice("RETURN_WIDGET", "向委托人交付废船物件"));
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
        boolean zigguratSalePending = intel instanceof GAProjectZiggurat && CoopZigguratBlackmail.pending(sector, row.id());
        boolean storyLocked = zigguratSalePending || kallichorePending || transverseBound || probePending || eventideOwnerLocked;
        boolean offerAssignment = mayChangeAssignment(row, intel, record, contract, storyLocked, finaleStatus);
        boolean hostOnly = intel instanceof GADataFromRuins && !(intel instanceof CoopAcademyRuinsMission)
                || intel instanceof GAProbePackage probe && !CoopAcademyProbe.supported(probe)
                || intel instanceof GATransverseJump jump && !NativeTransverseJump.canBind(sector, jump);
        if (offerAssignment) {
            if (row.owner().isEmpty() && (!hostOnly || player.equals(host))) opts.add(new Choice("TAKE", "接手此任务"));
            else if (player.equals(row.owner())) opts.add(new Choice("RELEASE", "交回执行权"));
        }
        return finaleStatus;
    }

    private boolean mayChangeAssignment(Card row, IntelInfoPlugin intel, ResearchCustody.Entry record,
                                        NativeContractMissions.Kind contract, boolean storyLocked, String finaleStatus) {
        if (intel instanceof CoopAcademyRuinsMission && ruinsActions.ruinsPending(row.id())) return false;
        if (bounties.hasPrivateOwner(intel) || contract != NativeContractMissions.Kind.NONE || storyLocked) return false;
        if (pilgrimVisits.pending(row.id()) || planetkillerCache.pending(row.id()) || !finaleStatus.isEmpty()) return false;
        if (!baird.state(row.id()).isEmpty() || record != null && !record.state().equals("BEFORE")) return false;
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

    private Card archivedCard(String raw, String player) {
        var row = Card.parse(CoopJson.parseObject(raw));
        String procurementNote = procurement.note(row.id());
        row = NativeMissionCardText.appendArchiveNote(row, procurementNote.isEmpty() ? freight.note(row.id()) : procurementNote);
        row = NativeMissionCardText.appendArchiveNote(row, sensorTask.note(row.id()));
        if (row.group() == 2) {
            if (custody.deliveryPending(row.id()))
                row = NativeMissionCardText.reviseArchive(row, "已提交交付，等待原生结果核对", List.of());
            row = NativeMissionCardText.appendArchiveNote(row, CoopAcademyVipMercSurrender.note(sector, row.id(), player));
        }
        String finale = pilgrimFinale.note(row.id());
        String status = finale.isEmpty() ? eventideStatus(row.id()) : finale;
        boolean deferJaspis = pilgrimage.mayDeferJaspis(row.id(), row.owner(), player);
        if (status.isEmpty() && !deferJaspis) return row;
        var choices = deferJaspis ? List.of(new Choice(NativePilgrimFinale.DEFER_JASPIS, "暂缓前往基列修道院")) : List.<Choice>of();
        return NativeMissionCardText.reviseArchive(row, status, choices);
    }

    private boolean mayEscrow(Object intel,ResearchCustody.Entry entry,String player){
        boolean held = intel instanceof GADerelictArtifact && artifactStillHeld(entry)
                && sector.getMemoryWithoutUpdate().get("$gaDA_ref") == intel;
        if (!held) held = ruinsActions.dataStillHeld(intel, entry) || vipActions.stillHeld(intel, entry)
                || intel instanceof GAProbePackage probe && CoopAcademyProbe.carrying(sector, probe, entry);
        return held && custody.canTake(entry,player,now.getAsLong(),grace.getAsLong())
                && !connected.test(entry.holder());
    }
    private boolean artifactStillHeld(ResearchCustody.Entry entry){
        return entry!=null && "RETURN_TO_ACADEMY".equals(entry.stage())
                && sector.getMemoryWithoutUpdate().getBoolean("$gaDA_gotWidget")
                && !sector.getMemoryWithoutUpdate().getBoolean("$gaDA_returnedWidget");
    }
    private boolean canReturnArtifact(Object intel,ResearchCustody.Entry e,String player){
        if(!(intel instanceof GADerelictArtifact mission)
                ||!custody.deliverable(e,player)||!artifactStillHeld(e))return false;
        var giver=mission.getPerson();var market=giver==null?null:giver.getMarket();
        return market!=null&&giver.getMemoryWithoutUpdate().getBoolean("$gaDA_returnHere")
                &&sector.getMemoryWithoutUpdate().get("$gaDA_ref")==mission
                &&near(player.equals(host)?sector.getPlayerFleet():CoopGuestMirrorHandle.current(player),market.getPrimaryEntity());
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
        return intel instanceof GADerelictArtifact mission && (owner.isEmpty() || owner.equals(player))
                && record != null && "BEFORE".equals(record.state())
                && CoopAcademyArtifactPickup.available(sector, mission, actorFleet(player)) != null;
    }



    String execute(String player, Card card, String choice) {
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
                || !CoopAcademyArtifactPickup.take(sector, (GADerelictArtifact) intel, actorFleet(player)))
            return new NativeReply("废船目标、当前执行人或附近敌情已变化");
        owners.putIfAbsent(id, player);
        custody.observe(id, GADerelictArtifact.Stage.RETURN_TO_ACADEMY.name(), true, true, player);
        return new NativeReply("已取得废船任务物件，持有人和交付权已登记");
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
        if (CoopZigguratBlackmail.isChoice(choice)) {
            if (!(active.get(card.id()) instanceof GAProjectZiggurat mission) || player.equals(host)
                    || !card.owner().isEmpty() && !player.equals(card.owner())
                    || !CoopZigguratBlackmail.begin(sector, mission, card.id(), player, choice, actorFleet(player), dialog, transfers)) {
                return new NativeReply("海盗联系人、谈判报价或任务执行权已变化");
            }
            owners.putIfAbsent(card.id(), player);
            return new NativeReply("已登记谈判，等待本人剧情点及原版交易回执");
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

    private NativeReply chooseCustodyAction(String player, Card card, String choice) {
        if(choice.equals("ESCROW")){
            var e=custody.get(card.id());
            if(!mayEscrow(active.get(card.id()),e,player)||!custody.take(card.id(),e.version(),player,now.getAsLong(),grace.getAsLong()))return new NativeReply("持有状态已变化");
            owners.put(card.id(),player);return new NativeReply("交付权已转入任务托管");
        }
        if(choice.equals("RETURN_WIDGET")){
            var intel=active.get(card.id());var e=custody.get(card.id());
            if(!canReturnArtifact(intel,e,player)||!custody.beginDelivery(card.id(),player))return new NativeReply("交付地点或持有人已变化");
            var m=(BaseHubMission)intel;
            sector.getMemoryWithoutUpdate().set("$gaDA_returnedWidget",true);
            m.checkStageChangesAndTriggers(null,null);
            custody.confirmNativeDelivery(card.id(),host,m);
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
        if ("TAKE".equals(choice)) {
            if (intel instanceof GATransverseJump jump && !player.equals(host)
                    && !NativeTransverseJump.bind(sector, jump, id, player)) return "原生巡逻组已活动或任务条件已变化";
            owners.put(id, player);
        } else {
            owners.remove(id, player);
        }
        clicks.put(id, UUID.randomUUID().toString());
        return "已处理";
    }

    private String ownershipLock(String id, IntelInfoPlugin intel) {
        if (intel instanceof SwordOfEventide mission && locksEventideOwner(id, mission)) return "原生决斗已经开始或离场结果待核对";
        if (bounties.hasPrivateOwner(intel)) return "这份原生移动赏金属于最初接取的玩家";
        if (intel instanceof CoopAcademyRuinsMission && ruinsActions.ruinsPending(id)) return "正在核对当前执行人的原版遗迹行动";
        if (intel instanceof GAProbePackage probe && (CoopAcademyProbe.traceLocked(sector, probe, id)
                || CoopAcademyProbe.pending(sector, id) || CoopAcademyProbePather.ownerLocked(probe)))
            return "当前执行人已追踪拾荒舰队或正在等待原生回执";
        return null;
    }

    private String selectStoryDialog(String player, String id, String choice) {
        var intel=active.get(id);
        if(!nativeOption(intel,choice,player))return "该原生选项已关闭";
        owners.putIfAbsent(id,player);
        clicks.put(id,UUID.randomUUID().toString());
        nativeActor=player;
        try {
            dialog.getPlugin().optionSelected(NativeStorySchema.LABELS.get(choice), choice);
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
