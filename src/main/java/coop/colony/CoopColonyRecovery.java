package coop.colony;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import coop.net.*;
import coop.session.CoopSessionState;
import java.util.*;
import java.util.function.LongSupplier;

/** Reuses COLONY_* envelopes; native apply and current-world identity remain
 * at one explicit engine capability. No live object is stored in persistentData. */
public final class CoopColonyRecovery implements AutoCloseable {
    public static final String ROOT="coop.colonyRecovery.v1";
    public enum Target { MISSING, VACANT, COLONY, OCCUPIED }
    public record Snapshot(CoopColonySync.Event event, CoopColonyManagement.State management) {
        public Snapshot {
            Objects.requireNonNull(event);
            if(management!=null&&!event.marketId().equals(management.marketId()))
                throw new IllegalArgumentException("colony/management target mismatch");
        }
    }
    /** One capability: current native colony world. identity includes the accepted shared
     * coop.campaignId, seedString and S56 structural fingerprint, not native local campaign UUID. */
    public interface World {
        Object scope();
        String identity();
        Map<String,Object> persistentData();
        List<Snapshot> colonies(String reporter);
        Target inspect(String planet,String market);
        Object targetIdentity(String planet,String market);
        /** Strict native proof: existing storage cargo, complete stack/ship/credit reads, all zero. */
        default boolean storageEmpty(String planet,String market){return false;}
        /** Null for older adapters, empty for unproven stock, or the digest of the exact, origin-identified stored hulls. */
        default String legacyHullProof(String planet,String market){return null;}
        default boolean sealStorage(String planet,String market,String token) { return false; }
        default boolean storageIsolatedDuringDock(String market) { return false; }
        /** Durable reservation is scoped to this native Market, never just a matching id. */
        default boolean reserveTarget(String planet,String market,String token){return false;}
        default boolean ownsReservation(String planet,String market,String token){return false;}
        /** Absolute lifecycle AND current-management apply; true only after checked postconditions.
         * Never calls vanilla founding UI/costs, grants cargo, or counts a new founding statistic. */
        boolean apply(Snapshot snapshot);
        CampaignUIAPI ui();
        void notice(String text);
        /** Only a new remote LIVE founding, after durable authority commit; never import/baseline. */
        default void acceptedLive(Snapshot snapshot){}
        default void recordLiveOwner(Snapshot snapshot) {}
        /** Keeps the receiving adapter's legacy diagnostic ledger in step; never counts founding. */
        default void stateCommitted(Snapshot snapshot){}
    }
    private static final int MAX_PLANETS=512,MAX_PENDING=32,MAX_PER_PEER=8,MAX_ATTEMPTS=30;
    private static final long EXPIRY=120_000L,RETRY=2_000L;
    private final CoopMessageTransport transport;
    private final CoopSessionState session;
    private final LongSupplier clock;
    private final World world;
    private Object scope;private Map<String,Object> persistent;
    private String identity="",sessionId="";private long epoch;
    private boolean closed,baselineArmed=true;
    private Set<String> peers=Set.of();
    private final Map<String,String> guestProposed=new HashMap<>();
    // A rejected LEGACY request is evidence of the local baseline. Never promote
    // it to a colony, stock receipt or permission to overwrite subsequent edits.
    private record FacilityWitness(String connection, Object target, Snapshot host, long revision) {}
    private final Map<String,FacilityWitness> facilityWitnesses=new HashMap<>();
    private final Map<String,Pending> pending=new LinkedHashMap<>();
    private final Map<String, DeferredStorageState> deferredStorageStates = new LinkedHashMap<>();
    private record SharedLocker(Envelope state,String peer,String connection,Object target) {}
    private final Map<String,SharedLocker> lockerOffers=new HashMap<>();
    private final Map<String,SharedLocker> lockerChoices=new HashMap<>();
    private Prompt prompt;
    private final Set<String> authorityConflictNotices=new HashSet<>();
    private record Envelope(String action,long revision,long base,String nonce,Snapshot snapshot,String reason) { }
    private record Saved(long revision,String operation,Snapshot snapshot) { }
    private record DeferredStorageState(String market, long revision, CoopMessages.Message message) { }
    private static final class Pending {
        final Envelope envelope;final String peer,peerSession;final long deadline;
        Object target;boolean approved;int attempts;long retryAt;
        Pending(Envelope e,String peer,String peerSession,long now,boolean approved){
            envelope=e;this.peer=peer;this.peerSession=peerSession;deadline=now+EXPIRY;this.approved=approved;
        }
    }
    public CoopColonyRecovery(CoopMessageTransport transport,CoopSessionState session,
                              LongSupplier clock,World world){
        this.transport=Objects.requireNonNull(transport);this.session=Objects.requireNonNull(session);
        this.clock=Objects.requireNonNull(clock);this.world=Objects.requireNonNull(world);
    }
    private boolean host(){return transport.role()==CoopConnectionRole.HOST;}
    private boolean active(){return !closed&&session.sessionId()!=null&&session.seedLong()!=null
            &&session.handshakeValidated()&&world.scope()!=null&&world.persistentData()!=null
            &&world.identity()!=null&&!world.identity().isBlank();}
    private boolean sync(){
        if(!active())return false;
        var data=world.persistentData();var key=world.identity();
        if(scope!=world.scope()||persistent!=data||!identity.equals(key)
                ||!sessionId.equals(session.sessionId())||epoch!=session.lifecycleEpoch()){
            clearTransient();scope=world.scope();persistent=data;identity=key;
            sessionId=session.sessionId();epoch=session.lifecycleEpoch();
        }
        return true;
    }
    private boolean stillCurrent(){return active()&&scope==world.scope()&&persistent==world.persistentData()
            &&identity.equals(world.identity())&&sessionId.equals(session.sessionId())&&epoch==session.lifecycleEpoch();}
    private String peerEpoch(String id){
        if(!host())return Objects.equals(id,session.remotePlayerId())&&transport.isConnected()?session.sessionId():"";
        var p=session.peerRegistry().find(id).orElse(null);
        return p!=null&&p.handshakeValidated()&&p.seedLocked()&&transport.isPeerConnected(id)
                &&p.status()==coop.session.CoopPeerSessionRegistry.Status.CONNECTED?p.peerSessionId():"";
    }
    @SuppressWarnings("unchecked") private Map<String,Object> child(Map<String,Object> parent,String key){
        var old=parent.get(key);if(old==null){var created=new LinkedHashMap<String,Object>();parent.put(key,created);return created;}
        if(!(old instanceof Map<?,?>))throw new IllegalStateException("invalid colony recovery journal");
        return (Map<String,Object>)old;
    }
    private Map<String,Object> rows(){return child(child(persistent,ROOT),identity);}
    private Map<String,Object> records(){return child(rows(),"planets");}
    private Map<String,Object> decisions(){return child(rows(),"rejectedLegacy");}
    private Map<String,Object> quarantine(){return child(rows(),"incompleteApply");}
    private static final String STORAGE_AUTHORITY_CONFLICT = "AUTHORITY_CONFLICT";
    private Map<String,Object> blockedStorage(){return child(rows(),"blockedStorage");}
    private Map<String,Object> legacyIntents(){return child(rows(),"legacyIntents");}
    /** Storage safety fence, evaluated before Phase12 model or engine inventory writes. */
    public boolean blocksStorageMarket(String market){
        if(!sync()||host())return false;
        if(blockedStorage().containsKey(market))return true;
        for(var s:world.colonies(session.localPlayerId()))if(s.event().marketId().equals(market)){
            String planet=s.event().planetId();
            if(saved(planet)==null&&!hasOutboxPlanet(planet))return true;
        }
        return false;
    }
    /** A host STATE was received and the existing local colony could not be safely paired. */
    public boolean storageAuthorityConflicts(String market) {
        return sync() && !host() && STORAGE_AUTHORITY_CONFLICT.equals(blockedStorage().get(market));
    }

    private boolean matchingColony(Snapshot incoming) {
        var e=incoming.event();
        return world.colonies(session.localPlayerId()).stream().anyMatch(local->e.planetId().equals(local.event().planetId()) && metadataCompatible(local,incoming));
    }
    private boolean currentLocker(SharedLocker offer) {
        if(offer==null || host() || !stillCurrent() || !transport.isConnected() || offer.connection().isBlank()
                || !offer.peer().equals(session.remotePlayerId()) || !offer.connection().equals(peerEpoch(offer.peer())))return false;
        var e=offer.state().snapshot().event();
        return saved(e.planetId())==null && !hasOutboxPlanet(e.planetId()) && storageAuthorityConflicts(e.marketId())
                && offer.target()!=null && world.targetIdentity(e.planetId(),e.marketId())==offer.target()
                && world.inspect(e.planetId(),e.marketId())==Target.COLONY;
    }
    public boolean chooseLegacyStorage(String market,boolean confirm) {
        if(!sync() || host())return false;
        var offer=lockerOffers.get(market);
        if(!currentLocker(offer) || !matchingColony(offer.state().snapshot()))return false;
        if(confirm)lockerChoices.put(market,offer);
        return true;
    }
    private void finishLockerChoices() {
        for(var pair:List.copyOf(lockerChoices.entrySet())) {
            String market=pair.getKey();var offer=pair.getValue();
            if(!currentLocker(offer) || lockerOffers.get(market)!=offer) {lockerChoices.remove(market);continue;}
            if(world.storageIsolatedDuringDock(market))continue;
            lockerChoices.remove(market);
            var e=offer.state();var snapshot=e.snapshot();String planet=snapshot.event().planetId();
            if(!matchingColony(snapshot))continue;
            String token=UUID.nameUUIDFromBytes((identity+"|"+session.localPlayerId()+"|"+planet+"|"+e.nonce()).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            if(!world.sealStorage(planet,market,token) || !world.storageEmpty(planet,market)){
                world.notice("旧仓未完成封存，共享仓储仍保持隔离。");continue;
            }
            blockedStorage().remove(market);save(e.revision(),e.nonce(),snapshot);
            lockerOffers.remove(market);deferredStorageStates.remove(planet);legacyIntents().remove(planet);
            world.notice("本机旧仓已封存。再次停靠即可打开房主的共享仓库。");
        }
    }
    private void recordStorageAuthorityConflict(String market) {
        Object prior = blockedStorage().get(market);
        if (!"LEGACY_DECLINED".equals(prior) && !"LEGACY_CHANGED".equals(prior)) {
            blockedStorage().put(market, STORAGE_AUTHORITY_CONFLICT);
        }
    }
    private String reservation(Envelope e){return identity+"\n"+e.nonce();}
    private void rememberIncomplete(Pending p){
        var e=p.envelope;var row=new LinkedHashMap<String,Object>();row.put("nonce",e.nonce());row.put("peer",p.peer);
        row.put("action",e.action());row.put("base",Long.toString(e.base()));row.put("colony",e.snapshot().event().encode());
        row.put("mgmt",e.snapshot().management()==null?"":e.snapshot().management().encode());
        quarantine().put(e.snapshot().event().planetId(),row);
    }
    private boolean sameIncomplete(String peer,Envelope e){
        var raw=quarantine().get(e.snapshot().event().planetId());
        if(!(raw instanceof Map<?,?> r)||!peer.equals(r.get("peer"))||!e.nonce().equals(r.get("nonce"))
                ||!e.action().equals(r.get("action"))||!Long.toString(e.base()).equals(r.get("base")))return false;
        var old=new Snapshot(CoopColonySync.decode(Objects.toString(r.get("colony"),"")),
            Objects.toString(r.get("mgmt"),"").isBlank()?null:CoopColonyManagement.decode(Objects.toString(r.get("mgmt"))));
        return canonical(old).equals(canonical(e.snapshot()))&&world.ownsReservation(e.snapshot().event().planetId(),e.snapshot().event().marketId(),reservation(e));
    }
    public long committedRevision(String planet){return sync()?revision(planet):0;}
    public Map<String,Object> pendingManagementEdits() {
        return !host() && sync() ? child(child(rows(), "managementEdits"), session.localPlayerId()) : Map.of();
    }

    public boolean enqueueManagementEdit(String editId, Map<String, Object> edit) {
        if (host() || !sync()) return false;
        pendingManagementEdits().put(editId, edit);
        return true;
    }

    /** A paid native facility flag is independent of the legacy storage conflict.
     * No stock, queue, administrator, owner, AI core or equipment can move on this path.
     * It neither adopts a colony revision nor changes a personal story point balance. */
    public long witnessedImprovementRevision(String planet,CoopColonyManagement.Edit edit) {
        if (!sync() || host() || edit==null || edit.before()==null
                || !session.localPlayerId().equals(edit.after().actingPlayerId())
                || !improvementOnly(edit.before(),edit.after()) || hasOutboxPlanet(planet)
                || pending.containsKey(planet) || quarantine().containsKey(planet)
                || guestProposed.containsKey(planet) || !pendingManagementEdits().isEmpty()) return -1;
        var market=edit.after().marketId();
        var w=facilityWitnesses.get(planet);
        if (w==null || w.revision()<=0 || saved(planet)!=null
                || !STORAGE_AUTHORITY_CONFLICT.equals(blockedStorage().get(market))
                || !legacyIntents().containsKey(planet) || w.target()==null
                || w.target()!=world.targetIdentity(planet,market) || w.connection().isBlank()
                || !w.connection().equals(peerEpoch(session.remotePlayerId()))
                || world.inspect(planet,market)!=Target.COLONY || world.storageIsolatedDuringDock(market)
                || !world.storageEmpty(planet,market) || !edit.before().sameStateAs(w.host().management())) return -1;
        var live=world.colonies(session.localPlayerId()).stream().filter(s->planet.equals(s.event().planetId())).toList();
        if(live.size()!=1 || !edit.after().sameStateAs(live.get(0).management())) return -1;
        var e=live.get(0).event();var a=w.host().event();
        if (!a.marketId().equals(market) || !market.equals(e.marketId()) || !a.planetId().equals(planet)
                || !a.factionId().equals(e.factionId()) || !a.name().equals(e.name()) || a.size()!=e.size()
                || !e.queue().isEmpty() || !a.queue().isEmpty()) return -1;
        return w.revision();
    }

    public static boolean improvementOnly(CoopColonyManagement.State before,CoopColonyManagement.State after) {
        if(before==null || after==null || !before.queue().isEmpty() || !after.queue().isEmpty()) return false;
        var ids=new HashSet<String>();
        var rows=new ArrayList<CoopColonyManagement.IndustryState>();
        int count=0;
        for(var row:before.industries()) {
            if(!ids.add(row.industryId()))return false;
            if("commerce".equals(row.industryId()) && !row.improved()
                    && row.buildState()==CoopColonyManagement.BuildState.NONE){
                rows.add(new CoopColonyManagement.IndustryState(row.industryId(),row.aiCoreId(),true,
                        row.buildState(),row.upgradeId(),row.specialItemId(),row.specialItemData()));
                count++;
            } else rows.add(row);
        }
        return count==1 && new CoopColonyManagement.State("check",before.marketId(),before.actingPlayerId(),
                before.freePort(),before.immigrationClosed(),before.immigrationIncentives(),
                before.useStockpilesForShortages(),rows,before.queue()).sameStateAs(after);
    }

    public enum FacilityPlan { HOLD, COMMERCE, COMMERCE_AND_MAJORITY }

    private static FacilityPlan facilityHeld(String market, String reason) {
        coop.util.CoopLog.info(CoopColonyRecovery.class,
                "Coop facility proof held market="+market+" reason="+reason);
        return FacilityPlan.HOLD;
    }

    /** Storage pairing remains separate. A fresh host facility witness cannot
     * accept a legacy colony, seal its stock or acknowledge a local proposal. */
    public boolean canProjectFacilities(String planet,String market) {
        return facilityPlan(planet,market)==FacilityPlan.COMMERCE;
    }

    public FacilityPlan facilityPlan(String planet,String market) {
        if (!sync() || host() || hasOutboxPlanet(planet) || pending.containsKey(planet)
                || quarantine().containsKey(planet) || guestProposed.containsKey(planet))
            return facilityHeld(market,"pending-colony");
        if (!pendingManagementEdits().isEmpty()
                || world.storageIsolatedDuringDock(market) || world.inspect(planet,market)!=Target.COLONY)
            return facilityHeld(market,"edit-dock-or-target");
        Object block=blockedStorage().get(market);
        if (!legacyIntents().containsKey(planet)) return block==null || STORAGE_AUTHORITY_CONFLICT.equals(block)
                ? FacilityPlan.COMMERCE : facilityHeld(market,"storage");
        var w=facilityWitnesses.get(planet);
        if (!STORAGE_AUTHORITY_CONFLICT.equals(block) || saved(planet)!=null || w==null)
            return facilityHeld(market,w==null ? "host-witness" : "conflict-or-version");
        if (w.target()==null
                || w.target()!=world.targetIdentity(planet,market) || w.connection().isBlank()
                || !w.connection().equals(peerEpoch(session.remotePlayerId()))
                || !world.storageEmpty(planet,market))return facilityHeld(market,"target-connection-or-stock");
        if (!(legacyIntents().get(planet) instanceof Map<?,?> row)
                || !(row.get("nonce") instanceof String nonce) || nonce.isBlank()
                || !(row.get("colony") instanceof String c) || !(row.get("mgmt") instanceof String m)) return facilityHeld(market,"intent");
        Snapshot initial=new Snapshot(CoopColonySync.decode(c),CoopColonyManagement.decode(m));
        if (!session.localPlayerId().equals(initial.event().actingPlayerId())
                || !session.localPlayerId().equals(initial.management().actingPlayerId())
                || !market.equals(initial.event().marketId()) || !planet.equals(initial.event().planetId()))return facilityHeld(market,"owner-or-planet");
        var local=world.colonies(session.localPlayerId()).stream().filter(x -> x.event().planetId().equals(planet)).toList();
        if(local.size()!=1 || !canonical(initial).equals(canonical(local.get(0))))return facilityHeld(market,"local-change");
        if (onlyMissingCommerce(initial,w.host())) return FacilityPlan.COMMERCE;
        if (onlyMissingCommerceAndMajority(initial,w.host())) return FacilityPlan.COMMERCE_AND_MAJORITY;
        return facilityHeld(market,"host-delta");
    }


    // D3-01 has two positive host facts. Require a complete match after adding just these
    // two. A missing host fact, a suppressed effect or a changed local condition is not consent.
    static boolean onlyMissingCommerceAndMajority(Snapshot local,Snapshot host) {
        var e=local.event();
        var h=host.event();
        if (!"player".equals(e.factionId()) || !"FULL".equals(e.surveyLevel())
                || !e.storageUnlocked() || e.submarkets().contains("open_market")
                || !h.submarkets().contains("open_market") || local.management()==null
                || e.conditions().stream().anyMatch(c -> "luddic_majority".equals(c.conditionId())))return false;
        var conditions=new ArrayList<>(e.conditions());
        conditions.add(new CoopColonySync.ConditionState("luddic_majority",true));
        // Do not normalize away an unrelated local or host condition for this additional path.
        var byId=Comparator.comparing(CoopColonySync.ConditionState::conditionId);
        if(!conditions.stream().sorted(byId).toList().equals(h.conditions().stream().sorted(byId).toList()))
            return false;
        var projected=new CoopColonySync.Event("pair",e.kind(),e.planetId(),e.marketId(),e.actingPlayerId(),
                e.name(),e.factionId(),e.size(),e.freePort(),e.surveyLevel(),e.storageUnlocked(),conditions,
                e.industries(),e.submarkets(),e.queue());
        return onlyMissingCommerce(new Snapshot(projected,local.management()),host);
    }

    static boolean onlyMissingCommerce(Snapshot local,Snapshot host){
        var e=local.event();var h=host.event();var m=local.management();
        if(e.kind()!=CoopColonySync.Kind.FOUNDED || host.management()==null || !e.queue().isEmpty()
                || !m.queue().isEmpty() || e.industries().contains("commerce")
                || m.industries().stream().anyMatch(i->i.industryId().equals("commerce")))return false;
        var facilities=new ArrayList<>(e.industries());facilities.add("commerce");
        var markets=new ArrayList<>(e.submarkets());
        if(!markets.contains("open_market")&&h.submarkets().contains("open_market"))markets.add("open_market");
        var projected=new CoopColonySync.Event("projected",e.kind(),e.planetId(),e.marketId(),e.actingPlayerId(),
                e.name(),e.factionId(),e.size(),e.freePort(),e.surveyLevel(),e.storageUnlocked(),e.conditions(),
                facilities,markets,e.queue());
        var rows=new ArrayList<>(m.industries());
        rows.add(new CoopColonyManagement.IndustryState("commerce","",false,CoopColonyManagement.BuildState.NONE,"","",""));
        var management=new CoopColonyManagement.State("projected",m.marketId(),m.actingPlayerId(),m.freePort(),
                m.immigrationClosed(),m.immigrationIncentives(),m.useStockpilesForShortages(),rows,m.queue());
        return canonical(new Snapshot(projected,management)).equals(canonical(host));
    }

    public boolean managementEditCommitted(String actor, String editId) {
        return host() && sync() && child(rows(), "managementReceipts").containsKey(actor + ":" + editId);
    }

    public void commitManagementEdit(String actor, String editId) {
        if (host() && sync()) child(rows(), "managementReceipts").put(actor + ":" + editId, "committed");
    }
    public boolean isAbandoned(String planet){if(!sync())return false;var r=saved(planet);return r!=null&&r.snapshot().event().kind()==CoopColonySync.Kind.ABANDONED;}
    @SuppressWarnings("unchecked") private Saved saved(String planet){
        var old=records().get(planet);if(old==null)return null;
        if(!(old instanceof Map<?,?> m))throw new IllegalStateException("invalid colony recovery record");
        long rev=Long.parseLong(Objects.toString(m.get("revision"),""));
        if(rev<1)throw new IllegalStateException("invalid colony recovery revision");
        var event=CoopColonySync.decode(Objects.toString(m.get("colony"),""));
        var mgmt=Objects.toString(m.get("mgmt"),"");
        return new Saved(rev,Objects.toString(m.get("operation"),""),
                new Snapshot(event,mgmt.isBlank()?null:CoopColonyManagement.decode(mgmt)));
    }
    private void save(long revision,String operation,Snapshot snapshot){
        var map=records();String planet=snapshot.event().planetId();
        if(!map.containsKey(planet)&&map.size()>=MAX_PLANETS)throw new IllegalStateException("colony recovery journal capacity");
        var row=new LinkedHashMap<String,Object>();row.put("revision",Long.toString(revision));
        row.put("operation",operation);row.put("colony",snapshot.event().encode());
        row.put("mgmt",snapshot.management()==null?"":snapshot.management().encode());map.put(planet,row);
        if(!host())world.stateCommitted(snapshot);
    }
    private long revision(String planet){var r=saved(planet);return r==null?0:r.revision();}
    private static String canonical(Snapshot s){
        var e=s.event();
        var conditions=e.conditions().stream()
                .filter(condition -> CoopColonyConditions.replicates(condition.conditionId()))
                .sorted(Comparator.comparing(CoopColonySync.ConditionState::conditionId)).toList();
        var industries=new ArrayList<>(e.industries());Collections.sort(industries);
        var submarkets=new ArrayList<>(e.submarkets());Collections.sort(submarkets);
        var normalized=new CoopColonySync.Event("state",e.kind(),e.planetId(),e.marketId(),"state",e.name(),e.factionId(),e.size(),
                e.freePort(),e.surveyLevel(),e.storageUnlocked(),conditions,industries,submarkets,e.queue());
        String management="";
        if(s.management()!=null){var m=s.management();var ordered=new ArrayList<>(m.industries());ordered.sort(Comparator.comparing(CoopColonyManagement.IndustryState::industryId));
            management=new CoopColonyManagement.State("state",m.marketId(),"state",m.freePort(),m.immigrationClosed(),m.immigrationIncentives(),m.useStockpilesForShortages(),ordered,m.queue()).contentHash();}
        return normalized.encode()+"\n"+management;
    }
    /** Existing H/G worlds may be at opposite sides of the same construction completion.
     * Only metadata is adopted here. No industry/queue/assets are applied by this predicate. */
    private static boolean metadataCompatible(Snapshot local,Snapshot authority){
        if(canonical(local).equals(canonical(authority)))return true;
        // The founding/lifecycle fields include exact name/faction/size/condition survey flags,
        // industry ID set, submarket set and queue. Queue-consumption ambiguity stays isolated.
        if(!canonical(new Snapshot(local.event(),null)).equals(canonical(new Snapshot(authority.event(),null))))return false;
        var a=local.management();var b=authority.management();if(a==null||b==null)return false;
        if(a.freePort()!=b.freePort()||a.immigrationClosed()!=b.immigrationClosed()
                ||a.immigrationIncentives()!=b.immigrationIncentives()
                ||a.useStockpilesForShortages()!=b.useStockpilesForShortages()||!a.queue().equals(b.queue()))return false;
        var left=new TreeMap<String,CoopColonyManagement.IndustryState>();
        var right=new TreeMap<String,CoopColonyManagement.IndustryState>();
        for(var i:a.industries())if(left.put(i.industryId(),timingIndustry(i))!=null)return false;
        for(var i:b.industries())if(right.put(i.industryId(),timingIndustry(i))!=null)return false;
        return left.equals(right);
    }
    private static CoopColonyManagement.IndustryState timingIndustry(CoopColonyManagement.IndustryState i){
        if((i.buildState()==CoopColonyManagement.BuildState.BUILDING||i.buildState()==CoopColonyManagement.BuildState.NONE)
                &&i.upgradeId().isEmpty())return new CoopColonyManagement.IndustryState(i.industryId(),i.aiCoreId(),i.improved(),
                        CoopColonyManagement.BuildState.NONE,"",i.specialItemId(),i.specialItemData());
        return i; // UPGRADING/changed target or any asset/configuration difference stays exact.
    }
    private void send(String to,String action,long revision,long base,String nonce,Snapshot s,String reason){
        String proof=null;
        if(host() && "STATE".equals(action) && s.event().kind()==CoopColonySync.Kind.FOUNDED) {
            proof=world.legacyHullProof(s.event().planetId(),s.event().marketId());
        }
        var wire=message(s.event().kind()==CoopColonySync.Kind.FOUNDED?CoopMessages.Type.COLONY_FOUNDED:CoopMessages.Type.COLONY_ABANDONED,
                sessionId,transport.nextSeq(),clock.getAsLong(),action,identity,revision,base,nonce,s,reason,proof);
        if(host())transport.sendToPeerIfConnected(to,wire);else transport.send(wire);
    }
    private void state(String to,Saved requested){
        Saved current=validatedAuthorityForSend(requested);
        if(current!=null)send(to,"STATE",current.revision(),0,current.operation(),current.snapshot(),"");
    }

    private Saved validatedAuthorityForSend(Saved requested){
        if(!host()||requested==null||!stillCurrent())return null;
        String planet=requested.snapshot().event().planetId();
        // Current row, not the caller's snapshot: first peer may have just created a tombstone.
        // Subsequent peers must not increment the same native loss a second time.
        Saved current=saved(planet);if(current==null)return null;
        if(pending.containsKey(planet)||quarantine().containsKey(planet))return null;
        var event=current.snapshot().event();Target target;
        try{target=world.inspect(planet,event.marketId());}
        catch(RuntimeException|LinkageError unavailable){target=Target.MISSING;}
        if(event.kind()==CoopColonySync.Kind.FOUNDED&&target==Target.COLONY)return current;
        if(event.kind()==CoopColonySync.Kind.ABANDONED&&target==Target.VACANT)return current;
        if(event.kind()==CoopColonySync.Kind.FOUNDED&&target==Target.VACANT){
            // This is H observing a real, fully absent native colony, not a guest claim and not
            // an instruction to touch the H engine. No native teardown/cargo/cost/statistic here.
            var tombstone=new Snapshot(CoopColonySync.Event.abandoned(
                    "native-loss:"+UUID.randomUUID(),session.localPlayerId(),planet,event.marketId()),null);
            save(current.revision()+1,"native-loss:"+UUID.randomUUID(),tombstone);
            world.stateCommitted(tombstone);
            return saved(planet);
        }
        // MISSING: cannot prove destruction. OCCUPIED: other authority/native state exists.
        // A tombstone against a currently real H colony is likewise ambiguous, so do not use it
        // to destroy G's market. Do not fabricate restoration or automatically overwrite either.
        String notice=planet+"|"+current.revision()+"|"+target;
        if(authorityConflictNotices.size()>=MAX_PLANETS)authorityConflictNotices.clear();
        if(authorityConflictNotices.add(notice))world.notice(
                "主机殖民记录与当前位置状态尚未一致，未发送旧殖民状态；请保留存档并检查这处市场："+planet);
        return null;
    }
    private void broadcast(Saved r){
        for(var p:session.peerRegistry().snapshot())if(!peerEpoch(p.playerId()).isBlank())state(p.playerId(),r);
    }
    private void result(String to,Envelope e,String reason){send(to,"RESULT",revision(e.snapshot().event().planetId()),e.base(),e.nonce(),e.snapshot(),reason);}
    /** Native action already happened locally. Only this entry may submit LIVE, never a legacy scan. */
    public void onLocal(Snapshot snapshot){
        if(!sync())return;var e=snapshot.event();
        if(!Objects.equals(e.actingPlayerId(),session.localPlayerId()))throw new IllegalArgumentException("foreign local colony author");
        String op=UUID.randomUUID().toString();long base=revision(e.planetId());
        if(host()){
            // Native action is the successful engine-apply boundary. The caller invokes this only
            // after captureChecked sees the native postconditions, including abandonment.
            save(base+1,op,snapshot);world.recordLiveOwner(snapshot);quarantine().remove(e.planetId());pending.remove(e.planetId());broadcast(saved(e.planetId()));
        }else{
            var out=child(rows(),"outbox");
            if(out.size()>=MAX_PENDING)throw new IllegalStateException("colony recovery outbox capacity");
            boolean deferred=hasOutboxPlanet(e.planetId());
            var row=new LinkedHashMap<String,Object>();row.put("colony",e.encode());row.put("mgmt",snapshot.management()==null?"":snapshot.management().encode());row.put("base",deferred?"deferred":Long.toString(base));
            out.put(op,row);if(!deferred)send(session.remotePlayerId(),"LIVE",0,base,op,snapshot,"");
        }
    }
    public boolean handle(CoopMessages.Message message){
        if(message.type()!=CoopMessages.Type.COLONY_FOUNDED&&message.type()!=CoopMessages.Type.COLONY_ABANDONED)return false;
        var p=CoopMessages.payload(message);String action=p.optionalString("colonyRecovery","");if(action.isBlank())return true; // No unscoped bypass into the old void applier.
        if(!sync()||!sessionId.equals(message.sessionId())||!identity.equals(p.requiredString("worldKey")))return true;
        var sender=message.senderId();if(sender==null||peerEpoch(sender).isBlank())return true;
        var snapshot=new Snapshot(CoopColonySync.decode(p.requiredString("colony")),
                p.optionalString("mgmt","").isBlank()?null:CoopColonyManagement.decode(p.requiredString("mgmt")));
        if((snapshot.event().kind()==CoopColonySync.Kind.FOUNDED)!=(message.type()==CoopMessages.Type.COLONY_FOUNDED))return true;
        var e=new Envelope(action,p.optionalLong("revision",0),p.optionalLong("baseRevision",0),p.requiredString("nonce"),snapshot,p.optionalString("reason",""));
        if(e.nonce().isBlank()||e.nonce().length()>128)return true;
        String planet=snapshot.event().planetId();
        if(host()){
            if(!Set.of("LIVE","LEGACY").contains(action)||!sender.equals(snapshot.event().actingPlayerId())
                    ||snapshot.management()!=null&&!sender.equals(snapshot.management().actingPlayerId()))return true;
            if(snapshot.event().kind()==CoopColonySync.Kind.FOUNDED
                    &&(snapshot.event().size()<1||snapshot.event().size()>100||!"player".equals(snapshot.event().factionId())||snapshot.management()==null))return true;
            Saved known=saved(planet);boolean resuming=sameIncomplete(sender,e);
            if(quarantine().containsKey(planet)&&!resuming){result(sender,e,"UNRESOLVED_PARTIAL");return true;}
            if(known!=null&&known.operation().equals(e.nonce())){state(sender,known);return true;}
            if(action.equals("LIVE")&&snapshot.event().kind()==CoopColonySync.Kind.ABANDONED
                    &&(known==null||!known.snapshot().event().marketId().equals(snapshot.event().marketId()))){result(sender,e,"UNKNOWN_COLONY");return true;}
            if(action.equals("LIVE")&&e.base()!=revision(planet)){if(known!=null&&action.equals("LIVE"))state(sender,known);result(sender,e,"STALE_REVISION");return true;}
            if(action.equals("LEGACY")){
                if(e.base()!=0){result(sender,e,"STALE_REVISION");return true;}
                if(known!=null){
                    if(known.snapshot().event().kind()==CoopColonySync.Kind.FOUNDED)state(sender,known);
                    result(sender,e,known.snapshot().event().kind()==CoopColonySync.Kind.FOUNDED?"HOST_MARKET_EXISTS":"LEGACY_CONFLICT");return true;
                }
                if(snapshot.event().kind()!=CoopColonySync.Kind.FOUNDED||!"true".equals(p.optionalString("storageEmpty",""))||decisions().containsKey(planet)){
                    result(sender,e,"LEGACY_CONFLICT");return true;
                }
                var target=world.inspect(planet,snapshot.event().marketId());
                if((target==Target.COLONY||target==Target.OCCUPIED)&&!resuming){
                    if(target==Target.COLONY)for(var local:world.colonies(session.localPlayerId()))
                        if(local.event().planetId().equals(planet)&&local.event().marketId().equals(snapshot.event().marketId())){
                            save(1,"host-baseline:"+UUID.randomUUID(),local);state(sender,saved(planet));break;
                        }
                    result(sender,e,"HOST_MARKET_EXISTS");return true;
                }
            }
            if(action.equals("LIVE")&&snapshot.event().kind()==CoopColonySync.Kind.FOUNDED){
                var target=world.inspect(planet,snapshot.event().marketId());
                if((target==Target.COLONY||target==Target.OCCUPIED)&&!resuming){if(known!=null)state(sender,known);result(sender,e,"HOST_MARKET_EXISTS");return true;}
            }
            var prior=pending.get(planet);
            if(prior!=null){if(prior.envelope.nonce().equals(e.nonce())&&prior.peer.equals(sender))return true;result(sender,e,"TARGET_BUSY");return true;}
            if(pending.size()>=MAX_PENDING||pending.values().stream().filter(x->x.peer.equals(sender)).count()>=MAX_PER_PEER){result(sender,e,"QUEUE_FULL");return true;}
            var added=new Pending(e,sender,peerEpoch(sender),clock.getAsLong(),action.equals("LIVE"));pending.put(planet,added);
            if(added.approved)attempt(planet,added);
        }else{
            if(!Objects.equals(sender,session.remotePlayerId()))return true;
            if(action.equals("RESULT")){
                var raw=child(rows(),"outbox").get(e.nonce());
                boolean ownLive=false;
                if(raw instanceof Map<?,?> m)ownLive=Objects.equals(m.get("colony"),snapshot.event().encode())
                        &&Objects.equals(m.get("mgmt"),snapshot.management()==null?"":snapshot.management().encode());
                boolean ownLegacy=e.nonce().equals(guestProposed.get(planet));
                if(!ownLive&&!ownLegacy)return true;
                // A rejection/expiry is not an apply ACK. Retain durable LIVE intent for a later
                // authenticated reconnect; an explicit conflicting authority remains visible.
                if(ownLegacy){
                    guestProposed.remove(planet);
                    if(Set.of("HOST_REJECTED","LEGACY_CONFLICT").contains(e.reason())){
                        blockedStorage().put(snapshot.event().marketId(),"LEGACY_DECLINED");legacyIntents().remove(planet);
                    }
                }
                world.notice(switch(e.reason()){
                    case "HOST_REJECTED" -> "主机选择不合并这处旧殖民地，本地副本未因此删除。";
                    case "EXPIRED_OR_DISCONNECTED" -> "殖民地恢复等待已结束，尚未收到主机确认。";
                    case "HOST_MARKET_EXISTS","LEGACY_CONFLICT","TARGET_CHANGED","STALE_REVISION" -> "主机这处位置已有更新或弃置记录，未覆盖主机当前状态。";
                    default -> "殖民地恢复尚未完成，请稍后在连接正常时重试。";
                });return true;
            }
            if(!action.equals("STATE")||e.revision()<1)return true;
            var deferred = deferredStorageStates.get(planet);
            if (deferred != null && deferred.revision() > e.revision()) return true;
            String stateMarket = snapshot.event().marketId();
            facilityWitnesses.remove(planet);
            var oldOffer=lockerOffers.get(stateMarket);
            if(oldOffer!=null && e.revision()<oldOffer.state().revision())return true;
            if(oldOffer!=null && (e.revision()!=oldOffer.state().revision() || !e.nonce().equals(oldOffer.state().nonce())
                    || !canonical(snapshot).equals(canonical(oldOffer.state().snapshot())))) {
                lockerOffers.remove(stateMarket);lockerChoices.remove(stateMarket);
            }
            String authorityProof=p.optionalString("legacyHullProof","");
            boolean stockChecked=!authorityProof.isEmpty();
            if ((STORAGE_AUTHORITY_CONFLICT.equals(blockedStorage().get(stateMarket)) || stockChecked && saved(planet)==null)
                    && world.storageIsolatedDuringDock(stateMarket)) {
                // The player can still add local stock during this dock. Recheck actual assets
                // after the locker is closed, before accepting any authority over its contents.
                if (deferred != null || deferredStorageStates.size() < MAX_PENDING) {
                    deferredStorageStates.put(planet, new DeferredStorageState(stateMarket, e.revision(), message));
                }
                return true;
            }
            deferredStorageStates.remove(planet);
            var known=saved(planet);
            // An exact LIVE acknowledgement describes a native action already completed here.
            // Never replay its founding/teardown over newer local management or native progress.
            var ownRaw=child(rows(),"outbox").get(e.nonce());
            if(ownRaw instanceof Map<?,?> m){
                var submitted=new Snapshot(CoopColonySync.decode(Objects.toString(m.get("colony"),"")),
                    Objects.toString(m.get("mgmt"),"").isBlank()?null:CoopColonyManagement.decode(Objects.toString(m.get("mgmt"))));
                if(canonical(submitted).equals(canonical(snapshot))&&(known==null||e.revision()>known.revision())){
                    save(e.revision(),e.nonce(),snapshot);child(rows(),"outbox").remove(e.nonce());resendOutbox(planet);return true;
                }
            }
            if(known==null&&world.inspect(planet,snapshot.event().marketId())==Target.COLONY){
                String market = snapshot.event().marketId();
                boolean legacyApproval=e.nonce().equals(guestProposed.get(planet));
                Object storageState = blockedStorage().get(market);
                boolean needsProof = legacyApproval || stockChecked || STORAGE_AUTHORITY_CONFLICT.equals(storageState);
                boolean matchedHulls = !legacyApproval && authorityProof.matches("[0-9a-f]{64}")
                        && authorityProof.equals(world.legacyHullProof(planet,market));
                if(!"LEGACY_DECLINED".equals(storageState) && !"LEGACY_CHANGED".equals(storageState)
                        &&(!needsProof || matchedHulls || world.storageEmpty(planet,market))){
                    for(var local:world.colonies(session.localPlayerId()))if(local.event().planetId().equals(planet)
                            &&metadataCompatible(local,snapshot)){
                        save(e.revision(),e.nonce(),snapshot);blockedStorage().remove(snapshot.event().marketId());legacyIntents().remove(planet);guestProposed.remove(planet);child(rows(),"outbox").remove(e.nonce());return true;
                    }
                }
                if(legacyApproval){
                    // The native copy may have changed while H was deciding. A matching nonce
                    // approves only that proposal; it cannot erase later local cores/items/builds.
                    blockedStorage().put(snapshot.event().marketId(),"LEGACY_CHANGED");
                    guestProposed.remove(planet);legacyIntents().remove(planet);
                    world.notice("等待确认期间本地殖民地已有变化，未用旧恢复结果覆盖；本地状态已保留，请核对双方存档。");
                    return true;
                }
                if(!sameIncomplete(sender,e)&&!hasOutboxPlanet(planet)&&!world.storageEmpty(planet,market)){
                    recordStorageAuthorityConflict(market);
                    if(e.snapshot().event().kind()==CoopColonySync.Kind.FOUNDED && matchingColony(snapshot) && !lockerOffers.containsKey(market) && lockerOffers.size()<MAX_PLANETS) {
                        lockerOffers.put(market,new SharedLocker(e,sender,peerEpoch(sender),world.targetIdentity(planet,market)));
                    }
                    world.notice("旧仓存在独立库存，已隔离。可在该港查看封存本机旧仓和接入共享仓库的选项。");return true;
                }
                // Normal LIVE confirmation is authenticated by the durable actual outgoing intent.
                boolean ownLive=false;var raw=child(rows(),"outbox").get(e.nonce());
                if(raw instanceof Map<?,?> m){
                    var submitted=new Snapshot(CoopColonySync.decode(Objects.toString(m.get("colony"),"")),
                        Objects.toString(m.get("mgmt"),"").isBlank()?null:CoopColonyManagement.decode(Objects.toString(m.get("mgmt"))));
                    ownLive=canonical(submitted).equals(canonical(snapshot));
                }
                // A denied legacy request never authorizes deletion/overwrite of the guest's old
                // copy. A matching approval nonce, or actual LIVE outbox, is the explicit merge.
                if(!ownLive&&!sameIncomplete(sender,e)&&!e.nonce().equals(guestProposed.get(planet))){
                    recordStorageAuthorityConflict(market);
                    if (legacyIntents().containsKey(planet) && facilityWitnesses.size()<MAX_PLANETS
                            && e.revision()>0 && snapshot.event().kind()==CoopColonySync.Kind.FOUNDED
                            && snapshot.management()!=null && world.storageEmpty(planet,market)) {
                        facilityWitnesses.put(planet,new FacilityWitness(peerEpoch(sender),
                                world.targetIdentity(planet,market),snapshot,e.revision()));
                    }
                    world.notice("对方副本信息与主机殖民记录冲突，尚未自动合并。");return true;
                }
            }
            if(known!=null&&e.revision()<known.revision())return true;
            if(known!=null&&e.revision()==known.revision()){
                if(canonical(known.snapshot()).equals(canonical(snapshot)))child(rows(),"outbox").remove(e.nonce());
                else world.notice("殖民地权威版本与内容冲突，未覆盖本地状态。");
                return true;
            }
            var prior=pending.get(planet);
            if(prior!=null&&prior.envelope.revision()>=e.revision())return true;
            if(prior==null&&pending.size()>=MAX_PENDING)return true;
            var added=new Pending(e,sender,peerEpoch(sender),clock.getAsLong(),true);pending.put(planet,added);attempt(planet,added);
        }
        return true;
    }
    private boolean valid(Pending p){return stillCurrent()&&clock.getAsLong()<=p.deadline&&p.peerSession.equals(peerEpoch(p.peer));}
    private void attempt(String planet,Pending p){
        if(pending.get(planet)!=p||!p.approved||!valid(p))return;
        p.attempts++;p.retryAt=clock.getAsLong()+RETRY;
        var e=p.envelope;var s=e.snapshot();var target=world.inspect(planet,s.event().marketId());
        if(p.target==null){
            if(target==Target.MISSING)return;
            if(host()&&e.action().equals("LEGACY")&&target!=Target.VACANT&&!sameIncomplete(p.peer,e)){result(p.peer,e,"HOST_MARKET_EXISTS");pending.remove(planet);return;}
            p.target=world.targetIdentity(planet,s.event().marketId());if(p.target==null)return;
        }else if(p.target!=world.targetIdentity(planet,s.event().marketId())){
            if(host())result(p.peer,e,"TARGET_CHANGED");pending.remove(planet);return;
        }
        if(host()&&e.base()!=revision(planet)){result(p.peer,e,"STALE_REVISION");pending.remove(planet);return;}
        if(!records().containsKey(planet)&&records().size()>=MAX_PLANETS){if(host())result(p.peer,e,"JOURNAL_FULL");pending.remove(planet);return;}
        // Incomplete native changes are never silently adopted by H's next bootstrap scan.
        if(!world.ownsReservation(planet,s.event().marketId(),reservation(e))
                &&!world.reserveTarget(planet,s.event().marketId(),reservation(e)))return;
        rememberIncomplete(p);
        boolean applied;try{applied=world.apply(s);}catch(RuntimeException|LinkageError failure){applied=false;}
        if(!applied||!stillCurrent())return;
        long rev=host()?e.base()+1:e.revision();save(rev,e.nonce(),s);quarantine().remove(planet);pending.remove(planet);
        if(host() && e.action().equals("LIVE")) world.recordLiveOwner(s);
        if(host()&&e.action().equals("LIVE")&&s.event().kind()==CoopColonySync.Kind.FOUNDED)world.acceptedLive(s);
        if(host()){world.stateCommitted(s);broadcast(saved(planet));}else{child(rows(),"outbox").remove(e.nonce());blockedStorage().remove(s.event().marketId());legacyIntents().remove(planet);guestProposed.remove(planet);}
    }
    public void rearmBaselines(){baselineArmed=true;guestProposed.clear();facilityWitnesses.clear();}
    public void tick(){
        if(!sync())return;long now=clock.getAsLong();
        if(!host() && !lockerChoices.isEmpty())finishLockerChoices();
        if (!deferredStorageStates.isEmpty() && transport.isConnected()) {
            for (var row : new ArrayList<>(deferredStorageStates.entrySet())) {
                if (world.storageIsolatedDuringDock(row.getValue().market())) continue;
                deferredStorageStates.remove(row.getKey());
                handle(row.getValue().message());
            }
        }
        for(var row:new ArrayList<>(pending.entrySet())){
            var p=row.getValue();
            if(!valid(p)||p.attempts>=MAX_ATTEMPTS){
                if(host()&&stillCurrent()&&!peerEpoch(p.peer).isBlank())result(p.peer,p.envelope,"EXPIRED_OR_DISCONNECTED");
                pending.remove(row.getKey());continue;
            }
            if(p.approved&&now>=p.retryAt)attempt(row.getKey(),p);
        }
        if(prompt!=null&&prompt.dialog!=null){
            var ui=world.ui();
            if(ui==null||ui.getCurrentInteractionDialog()!=prompt.dialog||prompt.dialog.getPlugin()!=prompt){
                var p=prompt.pendingProposal;String planet=p.envelope.snapshot().event().planetId();
                if(pending.get(planet)==p){pending.remove(planet);if(valid(p))result(p.peer,p.envelope,"CLOSED_WITHOUT_APPROVAL");}
                prompt=null; // Never dismiss the unrelated current UI.
            }
        }
        var current=new LinkedHashSet<String>();
        if(host()){
            for(var peer:session.peerRegistry().snapshot())if(!peerEpoch(peer.playerId()).isBlank())current.add(peer.playerId()+"|"+peerEpoch(peer.playerId()));
        }else if(transport.isConnected())current.add(Objects.toString(session.remotePlayerId(),""));
        if(!current.equals(peers)){peers=Set.copyOf(current);baselineArmed=true;guestProposed.clear();facilityWitnesses.clear();}
        if(baselineArmed&&!current.isEmpty()){
            baselineArmed=false;
            if(host()){
                // Bootstrap H's existing canonical colonies into its journal. Never treat the
                // guest's absence as abandonment; only verified native H absence can form a tombstone.
                for(var s:world.colonies(session.localPlayerId())){
                    var e=s.event();if(pending.containsKey(e.planetId())||quarantine().containsKey(e.planetId())
                            ||world.inspect(e.planetId(),e.marketId())!=Target.COLONY)continue;
                    var known=saved(e.planetId());
                    if(known==null){save(1,"host-baseline:"+UUID.randomUUID(),s);}
                    else if(!canonical(known.snapshot()).equals(canonical(s))){
                        // A rejoin baseline is a fresh authoritative read, not a new founding or cost.
                        save(known.revision()+1,"host-baseline:"+UUID.randomUUID(),s);
                    }
                    world.stateCommitted(s); // Legacy diagnostics follow real H state, without a statistic.
                }
                for(var id:new ArrayList<>(records().keySet()))broadcast(saved(id));
            }else{
                resendOutbox();
                for(var s:world.colonies(session.localPlayerId())){
                    var e=s.event();if(saved(e.planetId())!=null||pending.containsKey(e.planetId())||hasOutboxPlanet(e.planetId())||guestProposed.containsKey(e.planetId())||Set.of("LEGACY_DECLINED","LEGACY_CHANGED",STORAGE_AUTHORITY_CONFLICT).contains(Objects.toString(blockedStorage().get(e.marketId()),"")))continue;
                    if(!world.storageEmpty(e.planetId(),e.marketId())){
                        if(blockedStorage().put(e.marketId(),"UNMERGED_LEGACY")==null)
                            world.notice("旧殖民地仓储非空或无法完整读取，尚未安全合并；本地库存已保留并隔离同步。");
                        continue;
                    }
                    String nonce;Snapshot proposal=s;var old=legacyIntents().get(e.planetId());
                    if(old instanceof Map<?,?> m){
                        nonce=Objects.toString(m.get("nonce"));
                        proposal=new Snapshot(CoopColonySync.decode(Objects.toString(m.get("colony"))),CoopColonyManagement.decode(Objects.toString(m.get("mgmt"))));
                    }else{
                        nonce=UUID.randomUUID().toString();var row=new LinkedHashMap<String,Object>();row.put("nonce",nonce);
                        row.put("colony",s.event().encode());row.put("mgmt",s.management().encode());legacyIntents().put(e.planetId(),row);
                    }
                    guestProposed.put(e.planetId(),nonce);
                    send(session.remotePlayerId(),"LEGACY",0,0,nonce,proposal,"");
                }
            }
        }
        if(host()&&prompt==null){
            var ui=world.ui();
            if(ui!=null&&!ui.isShowingMenu()&&ui.getCurrentCoreTab()==null&&ui.getCurrentInteractionDialog()==null&&!ui.isShowingDialog()){
                for(var p:pending.values())if(!p.approved&&valid(p)&&now>=p.retryAt){
                    p.retryAt=now+RETRY;
                    var e=p.envelope.snapshot().event();
                    if(world.inspect(e.planetId(),e.marketId())!=Target.VACANT&&!sameIncomplete(p.peer,p.envelope))continue;
                    p.target=world.targetIdentity(e.planetId(),e.marketId());
                    prompt=new Prompt(p);if(!ui.showInteractionDialog(prompt,null))prompt=null;break;
                }
            }
        }
    }
    private boolean hasOutboxPlanet(String planet){
        for(var raw:child(rows(),"outbox").values())if(raw instanceof Map<?,?> m
                &&CoopColonySync.decode(Objects.toString(m.get("colony"),"")).planetId().equals(planet))return true;
        return false;
    }
    private void resendOutbox(){resendOutbox(null);}
    @SuppressWarnings("unchecked") private void resendOutbox(String onlyPlanet){
        var sent=new HashSet<String>();
        for(var entry:new ArrayList<>(child(rows(),"outbox").entrySet())){
            if(!(entry.getValue() instanceof Map<?,?> m))throw new IllegalStateException("invalid colony outbox");
            var snapshot=new Snapshot(CoopColonySync.decode(Objects.toString(m.get("colony"),"")),
                    Objects.toString(m.get("mgmt"),"").isBlank()?null:CoopColonyManagement.decode(Objects.toString(m.get("mgmt"))));
            String planet=snapshot.event().planetId();if(onlyPlanet!=null&&!onlyPlanet.equals(planet)||!sent.add(planet))continue;
            if("deferred".equals(m.get("base")))((Map<String,Object>)m).put("base",Long.toString(revision(planet)));
            send(session.remotePlayerId(),"LIVE",0,Long.parseLong(Objects.toString(m.get("base"))),entry.getKey(),snapshot,"");
        }
    }
    private final class Prompt implements InteractionDialogPlugin {
        private final Pending pendingProposal;private InteractionDialogAPI dialog;private boolean used;
        Prompt(Pending p){pendingProposal=p;}
        public void init(InteractionDialogAPI d){
            dialog=d;var p=pendingProposal;var e=p.envelope.snapshot().event();
            String name=session.peerRegistry().find(p.peer).map(x->x.name()).orElse("客机");
            d.getTextPanel().addPara("对方副本信息："+name+" 提出恢复旧档殖民地“"+e.name()+"”（"+e.planetId()+"）。");
            d.getTextPanel().addPara("对方声明仓储全空（物资0、存放舰船0、仓储积分0），本次不迁移任何库存。此殖民地只存在于对方副本，旧版本没有可靠的创建/弃置记录。确认仅补回主机当前缺失的殖民地，不再扣除殖民消耗；主机已有市场或已弃殖民记录不会覆盖。");
            d.getOptionPanel().addOption("确认补回这处殖民地","confirm:"+p.envelope.nonce());
            d.getOptionPanel().addOption("不合并，保留主机当前状态","reject:"+p.envelope.nonce());
            d.setOptionOnEscape("不合并，保留主机当前状态","reject:"+p.envelope.nonce());
        }
        public void optionSelected(String text,Object data){
            if(used||prompt!=this||dialog==null||world.ui()==null||world.ui().isShowingMenu()||world.ui().getCurrentCoreTab()!=null
                    ||world.ui().getCurrentInteractionDialog()!=dialog||dialog.getPlugin()!=this)return;
            var p=pendingProposal;var e=p.envelope;String planet=e.snapshot().event().planetId();
            boolean yes=Objects.equals(data,"confirm:"+e.nonce()),no=Objects.equals(data,"reject:"+e.nonce());if(!yes&&!no)return;
            used=true;prompt=null;
            if(valid(p)&&pending.get(planet)==p&&e.base()==revision(planet)){
                if(no){decisions().put(planet,"REJECTED");pending.remove(planet);result(p.peer,e,"HOST_REJECTED");}
                else if(saved(planet)==null&&!decisions().containsKey(planet)
                        &&(world.inspect(planet,e.snapshot().event().marketId())==Target.VACANT||sameIncomplete(p.peer,e))
                        &&p.target!=null&&p.target==world.targetIdentity(planet,e.snapshot().event().marketId())){p.approved=true;attempt(planet,p);}
                else{pending.remove(planet);result(p.peer,e,"TARGET_CHANGED");}
            }
            dialog.dismiss();
        }
        public void advance(float amount){
            if(!valid(pendingProposal)||pending.get(pendingProposal.envelope.snapshot().event().planetId())!=pendingProposal){
                if(dialog!=null&&world.ui()!=null&&world.ui().getCurrentInteractionDialog()==dialog&&dialog.getPlugin()==this)dialog.dismiss();
                if(prompt==this)prompt=null;
            }
        }
        public void optionMousedOver(String text,Object data){}
        public void backFromEngagement(com.fs.starfarer.api.combat.EngagementResultAPI result){}
        public Object getContext(){return null;}
        public Map<String,MemoryAPI> getMemoryMap(){return Map.of();}
    }
    private void clearTransient(){
        if(prompt!=null&&prompt.dialog!=null&&world.ui()!=null&&world.ui().getCurrentInteractionDialog()==prompt.dialog
                &&prompt.dialog.getPlugin()==prompt)prompt.dialog.dismiss();
        prompt=null;lockerChoices.clear();lockerOffers.clear();pending.clear();deferredStorageStates.clear();guestProposed.clear();facilityWitnesses.clear();authorityConflictNotices.clear();peers=Set.of();baselineArmed=true;
    }
    @Override public void close(){if(closed)return;clearTransient();closed=true;}
    /** Flat, explicit wire factory; keeps the original event payload format and message types. */
    public static CoopMessages.Message message(CoopMessages.Type type,String session,long seq,long now,
            String action,String world,long revision,long base,String nonce,Snapshot snapshot,String reason){
        return message(type,session,seq,now,action,world,revision,base,nonce,snapshot,reason,null);
    }
    private static CoopMessages.Message message(CoopMessages.Type type,String session,long seq,long now,
            String action,String world,long revision,long base,String nonce,Snapshot snapshot,String reason,String proof){
        var fields=new LinkedHashMap<String,Object>();fields.put("colonyRecovery",action);fields.put("worldKey",world);
        if(proof!=null)fields.put("legacyHullProof",proof.isEmpty()?"UNPROVEN":proof);
        fields.put("revision",revision);fields.put("baseRevision",base);fields.put("nonce",nonce);
        if("LEGACY".equals(action))fields.put("storageEmpty","true");
        fields.put("colony",snapshot.event().encode());fields.put("mgmt",snapshot.management()==null?"":snapshot.management().encode());fields.put("reason",reason);
        var out=new StringBuilder("{");boolean first=true;
        for(var f:fields.entrySet()){
            if(!first)out.append(',');first=false;out.append('"').append(f.getKey()).append("\":");
            if(f.getValue() instanceof Long n)out.append(n);
            else out.append('"').append(CoopJson.escape(Objects.toString(f.getValue(),""))).append('"');
        }
        out.append('}');if(CoopMessages.utf8Length(out.toString())>200000)throw new IllegalArgumentException("colony recovery payload too large");
        return new CoopMessages.Message(type,session,seq,now,out.toString());
    }
}
