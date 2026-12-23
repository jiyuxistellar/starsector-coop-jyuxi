package coop.combat;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.career.CoopEncounterRounds;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;
import coop.util.CoopLog;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Host campaign fleets held while their native encounter runs on a different machine. */
public final class CoopEncounterTargetHolds {
    private static final String SAVE_KEY = "coop.encounterTargetHolds.v1";
    private static final String STATION_REPAIRS = "stock-station-repairs-v1";

    private final Map<String, Hold> targets = new LinkedHashMap<>();
    private final Map<String, DamageAttempt> verifiedDamageChanges = new LinkedHashMap<>();
    private SectorAPI sector;
    private long refreshAt;

    private record DamageAttempt(String round, CoopPursuitDamage damage) {}

    static java.util.List<String> rosterVersion(CampaignFleetAPI fleet) {
        try {
            var data=fleet.getFleetData();
            if (data==null) return null;
            var members=data.getMembersListCopy();
            if (members==null) return null;
            var roster=new java.util.TreeSet<String>();
            for (var member:members) {
                String id=member==null ? null : member.getId();
                if (id==null || id.isBlank() || !roster.add(id)) return null;
            }
            return List.copyOf(roster);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }
    /** Stable scalar facts only. Never walk native fleet graphs while XStream is preparing a save. */
    public static Map<String,Object> savedVersions(Map<String,Object> data) {
        var result=new java.util.TreeMap<String,Object>();
        if (!data.containsKey(SAVE_KEY)) return result;
        if (!(data.get(SAVE_KEY) instanceof Map<?,?> rows)) throw new IllegalStateException("目标占用表损坏");
        for (var entry:rows.entrySet()) {
            if (!(entry.getKey() instanceof String id) || !(entry.getValue() instanceof List<?> row)
                    || row.size()<3 || !(row.get(0) instanceof CampaignFleetAPI fleet))
                throw new IllegalStateException("无法识别保存中的遭遇目标");
            var ships=rosterVersion(fleet);
            if (ships==null) throw new IllegalStateException("无法核验目标舰队 "+id);
            result.put(id,List.of(java.util.Objects.toString(fleet.getId(),""),fleet.isAlive(),fleet.isDespawning(),
                    Boolean.TRUE.equals(row.get(1)),Boolean.TRUE.equals(row.get(2)),row.size(),ships));
        }
        return result;
    }

    private record Hold(String root, CampaignFleetAPI fleet, String engineId, Boolean priorAi, Boolean priorDespawn,
                        java.util.List<String> initial) {
        Hold(String root, CampaignFleetAPI fleet, String engineId, Boolean priorAi, Boolean priorDespawn) {
            this(root,fleet,engineId,priorAi,priorDespawn,rosterVersion(fleet));
        }
        List<Object> save() {
            var row = new ArrayList<>();
            row.add(fleet);
            row.add(priorAi);
            row.add(priorDespawn);
            return row;
        }
    }
    private record Survivor(String root,String target,String round,String session,String host,String owner,
                            String campaign,String fleet,Set<String> roster,long from,long expires,boolean loaded,
                            String damage, List<PursuitWing> wings, Map<String, Set<String>> wingLosses,
                            Map<String, String> allies, String singletonState) {
        String id(){return pursuitId(round,target,wings.isEmpty() && allies.isEmpty()
                ? damage : groupFingerprint(wings, allies, singletonState));}
        String primaryState(){return wings.isEmpty() ? singletonState.isEmpty() ? damage : singletonState : wings.get(0).primaryState();}
        String wire(){
            return CoopNexCommandLedger.json(Map.ofEntries(Map.entry("root",root),Map.entry("target",target),
                    Map.entry("round",round),Map.entry("session",session),Map.entry("host",host),Map.entry("owner",owner),
                    Map.entry("campaign",campaign),Map.entry("fleet",fleet),Map.entry("roster",new ArrayList<>(new TreeSet<>(roster))),
                    Map.entry("from",from),Map.entry("expires",expires),Map.entry("loaded",loaded?1:0),
                    Map.entry("damage",damage), Map.entry("wings", encodeWings(wings)),
                    Map.entry("wingLosses", encodeWingLosses(wingLosses)), Map.entry("allies", allies),
                    Map.entry("singletonState", singletonState)));
        }
        Survivor afterLoad(){return new Survivor(root,target,round,session,host,owner,campaign,fleet,roster,from,expires,true,damage,wings,wingLosses,allies,singletonState);}
    }

    /** The native state of one supporting enemy fleet and the original primary fleet. */
    public record PursuitWing(String target, String primaryState, String state) {
        public PursuitWing {
            if (!validId(target) || !primaryState.matches("[0-9a-f-]{36}") || !state.matches("[0-9a-f-]{36}"))
                throw new IllegalArgumentException("invalid restored pursuit wing");
        }

        public String fingerprint() {
            return pursuitId(target, primaryState, state);
        }
    }

    static final int MAX_SUPPORTING = CoopEncounterRounds.MAX_SUPPORTING_FLEETS;
    static final int MAX_FLEET_ID_LENGTH = 512;

    static List<PursuitWing> canonicalWings(List<PursuitWing> wings) {
        if (wings.isEmpty() || wings.size() > MAX_SUPPORTING) throw new IllegalArgumentException("invalid supporting fleets");
        var ordered = wings.stream().sorted(java.util.Comparator.comparing(PursuitWing::target)).toList();
        String state = ordered.get(0).primaryState();
        if (ordered.stream().anyMatch(wing -> !state.equals(wing.primaryState()))
                || ordered.stream().map(PursuitWing::target).distinct().count() != ordered.size())
            throw new IllegalArgumentException("inconsistent supporting fleets");
        return ordered;
    }

    public static String groupFingerprint(List<PursuitWing> wings) {
        var ordered = canonicalWings(wings);
        if (ordered.size() == 1) return ordered.get(0).fingerprint();
        return pursuitId(ordered.get(0).primaryState(), CoopCombatStringListCodec.pack(
                ordered.stream().map(PursuitWing::fingerprint).toList()));
    }

    public static String groupFingerprint(List<PursuitWing> wings, Map<String, String> allies) {
        return groupFingerprint(wings, allies, "");
    }

    public static String groupFingerprint(List<PursuitWing> wings, Map<String, String> allies, String singletonState) {
        if (!validSingletonState(wings, allies, singletonState) || wings.isEmpty() && singletonState.isEmpty())
            throw new IllegalArgumentException("invalid singleton pursuit");
        String enemyState = wings.isEmpty() ? singletonState : groupFingerprint(wings);
        if (allies.isEmpty()) return enemyState;
        return pursuitId(enemyState, "native-allies", CoopNexCommandLedger.json(new java.util.TreeMap<>(allies)));
    }

    public static boolean validSingletonState(List<PursuitWing> wings, Map<String, String> allies, String state) {
        if (state == null) return false;
        return wings.isEmpty() && !allies.isEmpty() ? state.matches("[0-9a-f-]{36}") : state.isEmpty();
    }

    public static Map<String, String> decodeAllies(Object raw, String primary, List<PursuitWing> wings) {
        if (!(raw instanceof Map<?, ?> map) || map.size() > MAX_SUPPORTING)
            throw new IllegalArgumentException("invalid allied pursuit fleets");
        var allies = new LinkedHashMap<String, String>();
        for (var entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String id) || !validId(id) || id.equals(primary)
                    || !(entry.getValue() instanceof String state)
                    || !state.matches("[0-9a-f-]{36}") && !CoopNativeAllyLoss.isFingerprint(state)
                        && !CoopNativeAllyLoss.isTerminalFingerprint(state)
                    || wings.stream().anyMatch(wing -> id.equals(wing.target())))
                throw new IllegalArgumentException("invalid allied pursuit fleet");
            allies.put(id, state);
        }
        return Map.copyOf(allies);
    }

    public static List<List<String>> encodeWings(List<PursuitWing> wings) {
        return wings.stream().map(wing -> List.of(wing.target(), wing.primaryState(), wing.state())).toList();
    }

    public static List<PursuitWing> decodeWings(Object multi, Object old) {
        var rows = (List<?>) multi;
        var legacy = (List<?>) old;
        if (rows.isEmpty() && !legacy.isEmpty()) rows = List.of(legacy);
        if (rows.isEmpty()) return List.of();
        if (rows.size() > MAX_SUPPORTING) throw new IllegalArgumentException("invalid stored supporting fleets");
        var result = new ArrayList<PursuitWing>(rows.size());
        for (var item : rows) {
            var row = (List<?>) item;
            if (row.size() != 3) throw new IllegalArgumentException("invalid stored supporting fleet");
            result.add(new PursuitWing((String)row.get(0), (String)row.get(1), (String)row.get(2)));
        }
        return canonicalWings(result);
    }

    private static Map<String, List<String>> encodeWingLosses(Map<String, Set<String>> losses) {
        var rows = new java.util.TreeMap<String, List<String>>();
        losses.forEach((id, members) -> rows.put(id, new ArrayList<>(new TreeSet<>(members))));
        return rows;
    }

    private static Map<String, Set<String>> decodeWingLosses(Object value, List<PursuitWing> wings) {
        if (value instanceof List<?> legacy) {
            if (legacy.isEmpty()) return Map.of();
            if (wings.size() != 1) throw new IllegalArgumentException("invalid stored supporting losses");
            value = Map.of(wings.get(0).target(), legacy);
        }
        if (!(value instanceof Map<?, ?> map) || map.size() > wings.size())
            throw new IllegalArgumentException("invalid stored supporting losses");
        var result = new LinkedHashMap<String, Set<String>>();
        for (var entry : map.entrySet()) {
            String id = (String) entry.getKey();
            var members = ((List<?>)entry.getValue()).stream().map(String.class::cast).toList();
            var set = Set.copyOf(members);
            if (wings.stream().noneMatch(wing -> wing.target().equals(id)) || set.size() != members.size()
                    || set.isEmpty() || set.stream().anyMatch(member -> !CoopPursuitDamage.validId(member)))
                throw new IllegalArgumentException("invalid stored supporting loss");
            result.put(id, set);
        }
        return Map.copyOf(result);
    }

    public record ReleaseOption(String id,String owner,String label) {}
    public record PursuitOption(String id, String owner,String target, String round, String encounter, Set<String> players,
                                String label, long expires) {
        public PursuitOption { players = Set.copyOf(players); }
    }

    public static String pursuitId(String round, String target) {
        return pursuitId(round, target, "");
    }

    public static String pursuitId(String round, String target, String damage) {
        String key = round + "\0" + target;
        if (!damage.isEmpty()) key += "\0" + damage;
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }

    public static List<PursuitOption> pursuits(SectorAPI sector,String session,String host,String owner,long now) {
        if(sector==null||sector.getPersistentData()==null)return List.of();
        var options=new ArrayList<PursuitOption>();
        for(var row:saved(sector,false).values()){
            var proof=survivor(row);
            if (proof == null || !(row.get(0) instanceof CampaignFleetAPI fleet)) continue;
            var option = loadedPursuit(sector, session, host, owner, proof, fleet, now);
            if (option != null) options.add(option);
        }
        return List.copyOf(options);
    }

    private static PursuitOption loadedPursuit(SectorAPI sector, String session, String host, String owner,
                                               Survivor proof, CampaignFleetAPI fleet, long now) {
        if (!matches(proof, session, host, owner) || !validSurvivor(sector, proof, fleet, now)
                || liveRestoredHold(sector, fleet)) return null;
        var eligible = CoopDelegatedBattleCoordinator.restoredPursuitPlayers(sector.getPersistentData(), proof.round());
        var original = CoopEncounterRounds.get(sector.getPersistentData(), proof.round());
        if (eligible.size() < 2 || !eligible.contains(owner) || eligible.contains(host)
                || original == null || !original.players().containsAll(eligible)) return null;
        return new PursuitOption(proof.id(), owner, proof.target(), proof.round(), proof.root(), eligible,
                fleet.getName(), proof.expires());
    }

    static CoopNativeAllyLoss.Fleet restoredNativeAllyState(SectorAPI sector, String session, String host,
            String owner, CoopNativeAllyPreparation.RestoredQuery query, long now) {
        if (sector == null || sector.getPersistentData() == null) return null;
        var row = saved(sector, false).get(query.target());
        var proof = survivor(row);
        if (proof == null || !proof.round().equals(query.round()) || !proof.target().equals(query.target())
                || !proof.id().equals(query.proof()) || !CoopNativeAllyLoss.isFingerprint(proof.allies().get(query.ally()))
                || !(row.get(0) instanceof CampaignFleetAPI primary)
                || loadedPursuit(sector, session, host, owner, proof, primary, now) == null
                || !(primary.getContainingLocation().getEntityById(query.ally()) instanceof CampaignFleetAPI ally))
            return null;
        var state = CoopNativeAllyLoss.read(ally, FleetMemberAPI::getId);
        return proof.allies().get(query.ally()).equals(state.fingerprint()) ? state : null;
    }

    // Preflight both namespaces for the whole restored group before installing any live hold.
    private boolean availableForAdoption(java.util.Set<String> aliases,String key,CampaignFleetAPI fleet) {
        String engine=fleet.getId();
        return key!=null && !key.isBlank() && aliases.add(key) && forTarget(key)==null
                && (engine==null || key.equals(engine) || !engine.isBlank() && aliases.add(engine) && forTarget(engine)==null)
                && targets.values().stream().noneMatch(hold->hold.fleet()==fleet);
    }

    boolean adopt(SectorAPI current,String session,String host,String owner,PursuitOption option,CampaignFleetAPI fleet,long now){
        if(fleet==null||!pursuits(current,session,host,owner,now).contains(option))return false;
        if(current!=sector){clear();sector=current;}
        var row=saved(current,false).get(option.target());
        var aliases=new java.util.HashSet<String>();
        if(row==null||row.get(0)!=fleet||!availableForAdoption(aliases,option.target(),fleet))return false;
        var proof = survivor(row);
        if (proof == null) return false;
        var group = new LinkedHashMap<String, Hold>();
        var identities = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<CampaignFleetAPI, Boolean>());
        identities.add(fleet);
        for (var supporting : proof.wings()) {
            var wingRow = saved(current, false).get(supporting.target());
            if (wingRow == null || !(wingRow.get(0) instanceof CampaignFleetAPI wing)
                    || !identities.add(wing) || !availableForAdoption(aliases,supporting.target(),wing)) return false;
            group.put(supporting.target(), new Hold(option.encounter(), wing, wing.getId(),
                    (Boolean)wingRow.get(1), (Boolean)wingRow.get(2)));
        }
        targets.putAll(group);
        targets.put(option.target(),new Hold(option.encounter(),fleet,fleet.getId(),(Boolean)row.get(1),(Boolean)row.get(2)));
        return true;
    }

    CampaignFleetAPI wingFor(SectorAPI current, PursuitOption option) {
        var wings = wingsFor(current, option);
        return wings.size() == 1 ? wings.get(0) : null;
    }

    List<CampaignFleetAPI> wingsFor(SectorAPI current, PursuitOption option) {
        var row = saved(current, false).get(option.target());
        var proof = row == null ? null : survivor(row);
        if (proof == null || !proof.id().equals(option.id())) return List.of();
        var result = new ArrayList<CampaignFleetAPI>();
        for (var supporting : proof.wings()) {
            var wing = saved(current, false).get(supporting.target());
            if (wing == null || !(wing.get(0) instanceof CampaignFleetAPI fleet)) return List.of();
            result.add(fleet);
        }
        return List.copyOf(result);
    }

    void commitAdopted(String target,String id){
        if(sector==null||!targets.containsKey(target))return;
        var rows=saved(sector,false);
        var row=rows.get(target);
        if(row==null)return;
        var proof=survivor(row);
        if(proof!=null&&proof.loaded()&&proof.id().equals(id))
            rows.put(target,new ArrayList<>(row.subList(0,3)));
    }

    private static boolean liveRestoredHold(SectorAPI sector,CampaignFleetAPI fleet) {
        var bridge=CoopBattleBridge.active();
        return bridge!=null&&bridge.ownsAdoptedEncounterTarget(sector,fleet);
    }

    boolean owns(SectorAPI current,CampaignFleetAPI fleet) { return current==sector && blocked(fleet); }

    void rememberSurvivor(String root,String target,String round,String session,String host,String owner,
                          Set<String> roster,long now,long expires){
        var original=targets.get(target);
        if(sector==null||original==null||!original.root().equals(root)||host.equals(owner))return;
        var data=sector.getPersistentData();
        if(!(data.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID) instanceof String campaign)||campaign.isBlank())return;
        var rows=saved(sector,false);
        var row=rows.get(target);
        if(row==null||row.size()<3)return;
        var prior=survivor(row);
        if(prior!=null&&(prior.loaded()||!prior.round().equals(round)||prior.expires()<=expires))return;
        var entry=new Survivor(root,target,round,session,host,owner,campaign,original.engineId(),Set.copyOf(roster),
                prior==null?now:prior.from(),expires,false,"",List.of(),Map.of(),Map.of(),"");
        if(!validSurvivor(sector,entry,original.fleet(),now))return;
        var prepared=new ArrayList<>(row.subList(0,3));prepared.add(entry.wire());rows.put(target,prepared);
    }

    boolean rememberPartialSurvivor(String root, String target, String round, String session, String host,
                                    String owner, CoopPursuitDamage damage, long now, long expires) {
        return rememberVerifiedSurvivor(root, target, round, session, host, owner,
                damage.survivors().keySet(), damage, List.of(), Map.of(), Map.of(), "", now, expires);
    }

    boolean rememberPair(String root, String target, String round, String session, String host, String owner,
                         CoopPursuitPair pair, long now, long expires) {
        if (pair.allies().containsKey(target)) return false;
        for (var supporting : pair.wings()) {
            var wing = targets.get(supporting.target());
            if (wing == null || !root.equals(wing.root())) return false;
        }
        return rememberVerifiedSurvivor(root, target, round, session, host, owner,
                pair.primaryRoster(), pair.primaryDamage(), pair.wings(), pair.supportingDamage(),
                pair.allies(), pair.singletonState(), now, expires);
    }

    private boolean rememberVerifiedSurvivor(String root, String target, String round, String session, String host,
                                             String owner, Set<String> roster, CoopPursuitDamage damage,
                                             List<PursuitWing> wings, Map<String, CoopPursuitDamage> supportingDamage,
                                             Map<String, String> allies, String singletonState, long now, long expires) {
        var original = targets.get(target);
        if (sector == null || original == null || !original.root().equals(root) || host.equals(owner)) return false;
        var data = sector.getPersistentData();
        if (!(data.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID) instanceof String campaign) || campaign.isBlank()) return false;
        var rows = saved(sector, false);
        var row = rows.get(target);
        if (row == null || row.size() < 3 || row.get(0) != original.fleet()) return false;
        var prior = survivor(row);
        String fingerprint = damage == null ? "" : CoopPursuitDamage.fingerprint(damage.survivors());
        var wingLosses = new LinkedHashMap<String, Set<String>>();
        supportingDamage.forEach((id, hit) -> wingLosses.put(id, hit.lost()));
        if (prior != null && (prior.loaded() || !prior.round().equals(round) || !prior.damage().equals(fingerprint)
                || !prior.wings().equals(wings) || !prior.wingLosses().equals(wingLosses)
                || !prior.allies().equals(allies) || !prior.singletonState().equals(singletonState))) return false;
        var entry = new Survivor(root, target, round, session, host, owner, campaign, original.engineId(),
                roster, prior == null ? now : prior.from(),
                prior == null ? expires : Math.min(prior.expires(), expires), false, fingerprint, wings, wingLosses, allies, singletonState);
        var casualties = CoopEncounterRounds.casualties(data, round, target);
        if (!validSurvivorIdentity(sector, entry, original.fleet(), now)
                || !matchesCasualties(entry, casualties)
                || damage != null && !damage.lost().equals(casualties.memberIds())) return false;
        var fleet = original.fleet();
        try {
            if (!coop.career.NativeDiktatVictory.pursuitContext(fleet, target, round, true) || !validAllies(sector, entry, fleet)) return false;
            if (prior == null) {
                var supporting = new LinkedHashMap<String, CampaignFleetAPI>();
                for (var wing : wings) {
                    var fleetForWing = wingFleet(sector, entry, fleet, wing);
                    var hit = supportingDamage.get(wing.target());
                    if (fleetForWing == null || supporting.containsValue(fleetForWing) || !validWingCasualties(sector, entry, wing)
                            || (hit == null ? !validWing(sector, entry, fleet, wing)
                                : !validateOriginalDamage(wing.target(), round, fleetForWing, hit))) return false;
                    supporting.put(wing.target(), fleetForWing);
                }
                if (damage != null && !validateOriginalDamage(target, round, fleet, damage)
                        || damage == null && !entry.primaryState().isEmpty() && !matchesPrimaryState(entry, fleet)) return false;
                if (damage != null && !damage.applyTo(fleet)) return false;
                for (var wing : supporting.entrySet()) {
                    var casualty = supportingDamage.get(wing.getKey());
                    if (casualty != null && !casualty.applyTo(wing.getValue())) return false;
                }
            }
            if (!validSurvivor(sector, entry, fleet, now)) return false;
            var prepared = new ArrayList<>(row.subList(0, 3));
            prepared.add(entry.wire());
            rows.put(target, prepared);
            verifiedDamageChanges.remove(target);
            wings.forEach(wing -> verifiedDamageChanges.remove(wing.target()));
            return true;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Coop could not reconcile the exact native pursuit damage", ex);
            return false;
        }
    }

    private boolean validateOriginalDamage(String target, String round, CampaignFleetAPI fleet, CoopPursuitDamage damage) {
        var accepted = verifiedDamageChanges.get(target);
        if (accepted != null) return accepted.round().equals(round) && accepted.damage().equals(damage);
        var expected = new TreeSet<>(damage.lost());
        expected.addAll(damage.survivors().keySet());
        if (!expected.equals(CoopPursuitDamage.roster(fleet, FleetMemberAPI::getId))) return false;
        verifiedDamageChanges.put(target, new DamageAttempt(round, damage));
        return true;
    }

    void forgetSurvivor(String root){
        if(sector==null)return;
        var rows=saved(sector,false);
        for(var entry:List.copyOf(rows.entrySet())){
            var proof=survivor(entry.getValue());
            if(proof!=null&&root.equals(proof.root())&&!proof.loaded())
                rows.put(entry.getKey(),new ArrayList<>(entry.getValue().subList(0,3)));
        }
    }

    boolean validInitial(SectorAPI current,String root,String target,CampaignFleetAPI fleet) {
        var old=targets.get(target);
        if (current==null || current!=sector || old==null || !old.root().equals(root) || fleet!=old.fleet()
                || !fleet.isAlive() || fleet.isDespawning() || fleet.isPlayerFleet() || fleet.getBattle()!=null
                || !java.util.Objects.equals(fleet.getId(),old.engineId()) || old.initial()==null
                || old.initial().isEmpty() || !old.initial().equals(rosterVersion(fleet))) return false;
        var row=saved(current,false).get(target);
        return row!=null && !row.isEmpty() && row.get(0)==fleet;
    }

    boolean hold(SectorAPI current, String root, String target, CampaignFleetAPI fleet) {
        if (current == null || fleet == null || current.getPersistentData() == null) return false;
        if (current != sector) {
            clear();
            sector = current;
        }
        var existing = targets.get(target);
        if (existing != null) return root.equals(existing.root()) && fleet == existing.fleet()
                && fleet.isAlive() && !fleet.isDespawning() && java.util.Objects.equals(existing.engineId(),fleet.getId());
        // Application ids and engine ids share one lookup space. Neither may shadow an earlier alias.
        if (forTarget(target)!=null || fleet.getId()!=null && targets.containsKey(fleet.getId())) return false;
        if (!fleet.isAlive() || fleet.isDespawning() || fleet.isPlayerFleet() || fleet.getBattle() != null
                || restored(current,target,fleet)) return false;
        for (var hold : targets.values()) {
            if (fleet == hold.fleet() || fleet.getId()!=null && fleet.getId().equals(hold.engineId())) return false;
        }

        var held = new Hold(root, fleet, fleet.getId(), fleet.isDoNotAdvanceAI(), fleet.isNoAutoDespawn());
        saved(current, true).put(target, held.save());
        targets.put(target, held);
        try {
            fleet.setDoNotAdvanceAI(true);
            fleet.setNoAutoDespawn(true);
            fleet.setNoEngaging(2f);
            CoopHeldCrisisRoute.hold(current, fleet);
            return true;
        } catch (RuntimeException | LinkageError ex) {
            releaseTarget(target);
            throw ex;
        }
    }

    boolean suspendStationRepairs(SectorAPI current, String encounter, CoopStationAuthorityState.Anchor station) {
        if (current != sector) return false;
        String target = station.state().target();
        var held = targets.get(target);
        if (held == null || !encounter.equals(held.root()) || station.fleet() != held.fleet()) return false;
        var rows = saved(current, false);
        var row = rows.get(target);
        if (row == null || row.size() != 3 || row.get(0) != station.fleet()) return false;

        var repairs = station.member().getRepairTracker();
        boolean original = repairs.isSuspendRepairs();
        // Station rows never contain a mobile pursuit proof. The slot-3 marker keeps old rows readable.
        var marked = new ArrayList<>(row);
        marked.add(new ArrayList<>(List.of(STATION_REPAIRS, station.member(), original)));
        rows.put(target, marked);
        if (!original) repairs.setSuspendRepairs(true);
        return repairs.isSuspendRepairs();
    }

    private static boolean restoreStationRepairs(List<Object> row) {
        if (row == null || row.size() != 4 || !(row.get(3) instanceof List<?> marker)
                || marker.size() != 3 || !STATION_REPAIRS.equals(marker.get(0))
                || !(marker.get(1) instanceof FleetMemberAPI station)
                || !(marker.get(2) instanceof Boolean original)) return true;
        try {
            // This reference is the original native member, even if the industry already despawned it.
            var repairs = station.getRepairTracker();
            if (original || !repairs.isSuspendRepairs()) return true;
            repairs.setSuspendRepairs(false);
            return !repairs.isSuspendRepairs();
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(CoopEncounterTargetHolds.class, "Coop could not restore original station repair policy", failure);
            return false;
        }
    }

    boolean holdSupportingFleets(SectorAPI current, String encounter, Map<String, CampaignFleetAPI> fleetGroup) {
        if (current != sector || fleetGroup.isEmpty() || fleetGroup.size() > MAX_SUPPORTING) return false;
        var aliases=new java.util.HashSet<String>();
        for (var e:fleetGroup.entrySet()) {
            var fleet=e.getValue();
            if (fleet==null || e.getKey()==null || e.getKey().isBlank() || !aliases.add(e.getKey())
                    || !fleet.isAlive() || fleet.isDespawning() || fleet.isPlayerFleet() || fleet.getBattle()!=null) return false;
            String raw=fleet.getId();
            if (raw!=null && !raw.equals(e.getKey()) && !aliases.add(raw)) return false;
            var byName=forTarget(e.getKey());
            if (byName==null && restored(current,e.getKey(),fleet)) return false;
            var byId=raw==null?null:forTarget(raw);
            if (byName!=null && (targets.get(e.getKey())!=byName || !encounter.equals(byName.root())
                    || byName.fleet()!=fleet || !java.util.Objects.equals(raw,byName.engineId()))
                    || byId!=null && byId!=byName) return false;
        }
        var installed = new ArrayList<String>();
        boolean allHeld = false;
        try {
            for (var entry : fleetGroup.entrySet()) {
                boolean existing = targets.containsKey(entry.getKey());
                if (!hold(current, encounter, entry.getKey(), entry.getValue())) return false;
                if (!existing) installed.add(entry.getKey());
            }
            allHeld = true;
            return true;
        } finally {
            if (!allHeld) installed.forEach(this::releaseTarget);
        }
    }

    private Hold forTarget(String target) {
        var exact = targets.get(target);
        if (exact != null) return exact;
        for (var hold : targets.values()) {
            if (target.equals(hold.engineId())) return hold;
        }
        return null;
    }

    boolean blocked(String target) { return forTarget(target) != null; }

    boolean blocked(CampaignFleetAPI fleet) {
        return targets.values().stream().anyMatch(hold -> hold.fleet() == fleet);
    }

    private final Map<Hold,CoopWorldEvidence.Observation> proofs=new java.util.IdentityHashMap<>();
    // The fleet stays in the campaign simulation under an exclusive AI hold. The clocks
    // on its repair trackers continue. Rebase CR only within the original native instance.
    String compareHeld(String root,String target,CampaignFleetAPI fleet,CoopWorldEvidence.Observation current) {
        var held=forTarget(target);
        if (held==null || !root.equals(held.root()) || current.version().isEmpty()) return current.version();
        // While the native hold is live, a re-created fleet with an identical id and
        // roster is not the reserved object. Await the original before permitting edits.
        if (held.fleet()!=fleet) return "";
        var prior=proofs.putIfAbsent(held,current);
        if (prior==null || prior.version().equals(current.version()) || !prior.sameBody(current)) return current.version();
        return prior.version();
    }
    CoopWorldEvidence.Observation pinned(String root,String target) {
        var held=targets.get(target);
        return held!=null && root.equals(held.root()) ? proofs.get(held) : null;
    }

    boolean heldByAnother(String root, String target) {
        var held = forTarget(target);
        return held != null && !held.root().equals(root);
    }

    void refresh(long now) {
        if (targets.isEmpty() || now < refreshAt) return;
        refreshAt = now + 500;
        for (var hold : targets.values()) {
            try {
                if (hold.fleet().isAlive()) {
                    hold.fleet().setNoEngaging(2f);
                    CoopHeldCrisisRoute.hold(sector, hold.fleet());
                }
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(getClass(), "Coop could not refresh a held encounter target", ex);
            }
        }
    }

    void release(String root) {
        release(root,System.currentTimeMillis());
    }

    void release(String root,long now) {
        for (var key : List.copyOf(targets.keySet()))
            if (root.equals(targets.get(key).root())) releaseTarget(key,now);
    }

    void clear() {
        for (var key : List.copyOf(targets.keySet())) releaseTarget(key);
        verifiedDamageChanges.clear();
        sector = null;
        refreshAt = 0;
    }

    private void releaseTarget(String key) {
        releaseTarget(key,System.currentTimeMillis());
    }

    private void releaseTarget(String key,long now) {
        var hold = targets.remove(key);
        if (hold!=null) proofs.remove(hold);
        verifiedDamageChanges.remove(key);
        var row=saved(sector,false).get(key);
        var proof=row==null?null:survivor(row);
        if(proof!=null&&proof.loaded()&&validSurvivor(sector,proof,hold.fleet(),now)
                || retainedWings(sector, now, true).contains(key)){
            if(!sector.hasTransientScript(RestoredHolds.class))sector.addTransientScript(new RestoredHolds(sector));
            return;
        }
        if (restoreStationRepairs(row) && restore(sector, hold.fleet(), hold.priorAi(), hold.priorDespawn()))
            saved(sector, false).remove(key);
    }

    /** Separates recoverable original targets from holds that belonged to a lost native scene. */
    public static void clearSavedHolds(SectorAPI sector) {
        clearSavedHolds(sector,System.currentTimeMillis());
    }

    static void clearSavedHolds(SectorAPI sector,long now) {
        if (sector == null || sector.getPersistentData() == null) return;
        CoopPursuitOrders.loaded(sector);
        var data = saved(sector, false);
        boolean retained=false;
        var wings = retainedWings(sector, now, false);
        for (var entry : List.copyOf(data.entrySet())) {
            if (wings.contains(entry.getKey())) continue;
            var row = entry.getValue();
            if (row.size()<3 || !(row.get(0) instanceof CampaignFleetAPI fleet)) continue;
            var survivor=survivor(row);
            if(survivor!=null && entry.getKey().equals(survivor.target()) && validSurvivor(sector,survivor,fleet,now)){
                var bound=new ArrayList<>(row);bound.set(3,survivor.afterLoad().wire());data.put(entry.getKey(),bound);
                retained=true;
            } else if (restoreStationRepairs(row) && restore(sector, fleet, (Boolean) row.get(1), (Boolean) row.get(2))) {
                data.remove(entry.getKey());
            }
        }
        if(retained&&!sector.hasTransientScript(RestoredHolds.class))sector.addTransientScript(new RestoredHolds(sector));
        if (data.isEmpty()) sector.getPersistentData().remove(SAVE_KEY);
    }

    static boolean restored(SectorAPI sector,String target,CampaignFleetAPI fleet){
        if(sector==null||sector.getPersistentData()==null)return false;
        if (CoopWorldEvidence.blocked(sector.getPersistentData(),target)
                || fleet!=null && CoopWorldEvidence.blocked(sector.getPersistentData(),fleet.getId())) return true;
        return pendingOutsideWorldJournal(sector,target,fleet);
    }

    static boolean pendingOutsideWorldJournal(SectorAPI sector,String target,CampaignFleetAPI fleet) {
        if (CoopPursuitOrders.blocked(sector.getPersistentData(),target)
                || fleet!=null && CoopPursuitOrders.blocked(sector.getPersistentData(),fleet.getId())) return true;
        var rows = saved(sector, false);
        for(var entry:rows.entrySet()){
            var row=entry.getValue();
            var proof=survivor(row);
            if (proof == null || !proof.loaded()) continue;
            if (matchesFleet(entry.getKey(), row, target, fleet)) return true;
            for (var wing : proof.wings()) {
                if (matchesFleet(wing.target(), rows.get(wing.target()), target, fleet)) return true;
            }
        }
        return false;
    }

    private static boolean matchesFleet(String savedTarget, List<Object> row, String target, CampaignFleetAPI fleet) {
        return row != null && row.get(0) instanceof CampaignFleetAPI held
                && (held == fleet || savedTarget.equals(target) || target != null && target.equals(held.getId())
                    || fleet!=null && fleet.getId()!=null
                        && (fleet.getId().equals(savedTarget) || fleet.getId().equals(held.getId())));
    }

    private static Set<String> retainedWings(SectorAPI sector, long now, boolean loadedOnly) {
        var wingIds = new TreeSet<String>();
        for (var row : saved(sector, false).values()) {
            var proof = survivor(row);
            if (proof != null && !proof.wings().isEmpty() && (!loadedOnly || proof.loaded())
                    && row.get(0) instanceof CampaignFleetAPI fleet && validSurvivor(sector, proof, fleet, now))
                proof.wings().forEach(wing -> wingIds.add(wing.target()));
        }
        return wingIds;
    }

    public static List<ReleaseOption> releases(SectorAPI sector,String session,String host,String owner,long now){
        var options=new ArrayList<ReleaseOption>();
        for(var row:saved(sector,false).values()){
            var proof=survivor(row);
            if(proof!=null&&row.get(0) instanceof CampaignFleetAPI fleet
                    && matches(proof,session,host,owner)&&validSurvivor(sector,proof,fleet,now)&&!liveRestoredHold(sector,fleet))
                options.add(new ReleaseOption(proof.id(),owner,fleet.getName()));
        }
        return List.copyOf(options);
    }

    public static boolean releaseRestored(SectorAPI sector,String session,String host,String owner,String id,long now){
        var rows=saved(sector,false);
        for(var entry:List.copyOf(rows.entrySet())){
            var row=entry.getValue();var proof=survivor(row);
            if(proof==null||!proof.id().equals(id)||!matches(proof,session,host,owner)
                    ||!(row.get(0) instanceof CampaignFleetAPI fleet)||!validSurvivor(sector,proof,fleet,now)
                    ||liveRestoredHold(sector,fleet))continue;
            if (!releaseSavedWings(sector, proof)) return false;
            if(!restore(sector,fleet,(Boolean)row.get(1),(Boolean)row.get(2)))return false;
            rows.remove(entry.getKey());
            if(rows.isEmpty())sector.getPersistentData().remove(SAVE_KEY);
            return true;
        }
        return false;
    }

    private static boolean matches(Survivor proof,String session,String host,String owner){
        return proof.loaded()&&!proof.session().equals(session)&&proof.host().equals(host)&&proof.owner().equals(owner);
    }

    private static boolean validSurvivor(SectorAPI sector, Survivor proof, CampaignFleetAPI fleet, long now) {
        if (!validSurvivorIdentity(sector, proof, fleet, now)
                || !matchesCasualties(proof, CoopEncounterRounds.casualties(sector.getPersistentData(),
                    proof.round(), proof.target()))) return false;
        try {
            if (!coop.career.NativeDiktatVictory.pursuitContext(fleet, proof.target(), proof.round(), true)) return false;
            if (proof.primaryState().isEmpty())
                return proof.roster().equals(CoopPursuitDamage.roster(fleet, FleetMemberAPI::getId));
            var current = CoopPursuitDamage.read(fleet, FleetMemberAPI::getId);
            if (!proof.roster().equals(current.keySet())) return false;
            String state = CoopPursuitDamage.fingerprint(current);
            return proof.primaryState().equals(state) && validAllies(sector, proof, fleet)
                    && proof.wings().stream().allMatch(wing -> validWing(sector, proof, fleet, wing));
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean validAllies(SectorAPI sector, Survivor proof, CampaignFleetAPI primary) {
        if (!terminalAlliesAbsent(sector, CoopNativeAllyLoss.terminalAllyIds(proof.allies()), CampaignFleetAPI::getId))
            return false;
        var location = primary.getContainingLocation();
        for (var entry : proof.allies().entrySet()) {
            if (CoopNativeAllyLoss.isTerminalFingerprint(entry.getValue())) continue;
            if (!(location.getEntityById(entry.getKey()) instanceof CampaignFleetAPI ally)
                    || ally == primary || !entry.getKey().equals(ally.getId()) || ally.getContainingLocation() != location
                    || !ally.isAlive() || ally.isDespawning() || ally.getBattle() != null
                    || ally.isPlayerFleet() || ally.isStationMode() || CoopGuestMirrorHandle.allCurrent().containsValue(ally)
                    || !CoopPursuitDamage.hasOrdinaryNativeContext(ally)) return false;
            if (CoopNativeAllyLoss.isFingerprint(entry.getValue())) {
                var snapshot = CoopNativeAllyLoss.read(ally, FleetMemberAPI::getId);
                if (snapshot.members().isEmpty() || !entry.getValue().equals(snapshot.fingerprint())) return false;
            } else {
                var ships = CoopPursuitDamage.read(ally, FleetMemberAPI::getId);
                if (ships.isEmpty() || !entry.getValue().equals(CoopPursuitDamage.fingerprint(ships))) return false;
            }
        }
        return true;
    }

    static boolean terminalAlliesAbsent(SectorAPI sector, Set<String> terminalIds,
                                        java.util.function.Function<CampaignFleetAPI, String> fleetId) {
        if (terminalIds.isEmpty()) return true;
        try {
            var locations = sector.getAllLocations();
            if (locations == null || locations.isEmpty()) return false;
            for (var location : locations) {
                for (var fleet : location.getFleets()) {
                    if (fleet == null || !terminalIds.contains(fleetId.apply(fleet))) continue;
                    if (fleet.isAlive() && !fleet.isDespawning()
                            || !fleet.getFleetData().getMembersListCopy().isEmpty()) return false;
                }
            }
            return true;
        } catch (RuntimeException | LinkageError unreadable) {
            return false;
        }
    }

    private static boolean matchesPrimaryState(Survivor proof, CampaignFleetAPI fleet) {
        var current = CoopPursuitDamage.read(fleet, FleetMemberAPI::getId);
        return proof.roster().equals(current.keySet()) && proof.primaryState().equals(CoopPursuitDamage.fingerprint(current));
    }

    private static boolean validWing(SectorAPI sector, Survivor proof, CampaignFleetAPI primary, PursuitWing wing) {
        var fleet = wingFleet(sector, proof, primary, wing);
        if (fleet == null || !validWingCasualties(sector, proof, wing)) return false;
        var current = CoopPursuitDamage.read(fleet, FleetMemberAPI::getId);
        return !current.isEmpty() && wing.state().equals(CoopPursuitDamage.fingerprint(current))
                && java.util.Collections.disjoint(proof.wingLosses().getOrDefault(wing.target(), Set.of()), current.keySet());
    }

    private static boolean validWingCasualties(SectorAPI sector, Survivor proof, PursuitWing supporting) {
        var data = sector.getPersistentData();
        var round = CoopEncounterRounds.get(data, proof.round());
        String wing = supporting.target();
        if (round == null || !round.targets().contains(wing) || CoopEncounterRounds.defeat(data, proof.round(), wing) != null)
            return false;
        var casualties = CoopEncounterRounds.casualties(data, proof.round(), wing);
        var expected = proof.wingLosses().getOrDefault(wing, Set.of());
        return expected.isEmpty() ? casualties == null
                : casualties != null && casualties.returnSettled() && proof.owner().equals(casualties.authority())
                    && expected.equals(casualties.memberIds());
    }

    private static CampaignFleetAPI wingFleet(SectorAPI sector, Survivor proof, CampaignFleetAPI primary, PursuitWing wing) {
        if (proof.target().equals(wing.target())
                || wing.target().startsWith(CoopStationFleetIdentity.PREFIX)
                || wing.target().startsWith(coop.campaign.CoopExplorationDefenders.PREFIX)) return null;
        var row = saved(sector, false).get(wing.target());
        if (row == null || row.size() != 3 || !(row.get(0) instanceof CampaignFleetAPI fleet) || fleet == primary
                || !fleet.isAlive() || fleet.isPlayerFleet() || fleet.isStationMode() || fleet.isDespawning()
                || fleet.getBattle() != null || fleet.getContainingLocation() != primary.getContainingLocation()
                || fleet.getContainingLocation() == null || fleet.getContainingLocation().getEntityById(fleet.getId()) != fleet
                || !Boolean.TRUE.equals(fleet.isDoNotAdvanceAI()) || !Boolean.TRUE.equals(fleet.isNoAutoDespawn())
                || !CoopPursuitDamage.hasOrdinaryNativeContext(fleet)) return null;
        return fleet;
    }

    private static boolean releaseSavedWings(SectorAPI sector, Survivor proof) {
        var rows = saved(sector, false);
        boolean released = true;
        for (var supporting : proof.wings()) {
            var row = rows.get(supporting.target());
            if (row == null) continue;
            if (row.size() != 3 || !(row.get(0) instanceof CampaignFleetAPI fleet)
                    || !restore(sector, fleet, (Boolean) row.get(1), (Boolean) row.get(2))) {
                released = false;
            } else {
                rows.remove(supporting.target());
            }
        }
        return released;
    }

    private static boolean matchesCasualties(Survivor proof, CoopEncounterRounds.Casualties casualties) {
        if (proof.damage().isEmpty()) return casualties == null;
        return casualties != null && casualties.returnSettled() && proof.owner().equals(casualties.authority())
                && !casualties.memberIds().isEmpty() && java.util.Collections.disjoint(casualties.memberIds(), proof.roster());
    }

    private static boolean validSurvivorIdentity(SectorAPI sector, Survivor proof, CampaignFleetAPI fleet, long now) {
        var data=sector.getPersistentData();
        if(proof.from()<0||now<proof.from()||now>=proof.expires()||proof.expires()-proof.from()>3_600_000L
                ||!proof.campaign().equals(data.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID))
                ||!proof.host().equals(data.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID))
                ||proof.target().startsWith(CoopStationFleetIdentity.PREFIX)
                ||proof.target().startsWith(coop.campaign.CoopExplorationDefenders.PREFIX)
                ||!proof.fleet().equals(fleet.getId())||!fleet.isAlive()||fleet.isPlayerFleet()||fleet.isStationMode()
                ||fleet.isDespawning()||fleet.getBattle()!=null||fleet.getContainingLocation()==null
                ||fleet.getContainingLocation().getEntityById(proof.fleet())!=fleet
                ||!Boolean.TRUE.equals(fleet.isDoNotAdvanceAI())||!Boolean.TRUE.equals(fleet.isNoAutoDespawn())
                ||!CoopBattleIdentity.belongsTo(proof.round(),proof.session(),proof.owner())
                ||!CoopDelegatedBattleCoordinator.hasSettledSurvivorRound(data,proof.round()))return false;
        var round=CoopEncounterRounds.get(data,proof.round());
        if(round==null||!round.encounter().equals(proof.root())||!round.targets().contains(proof.target())
                ||!proof.owner().equals(round.authority())||!proof.owner().equals(round.initiator())
                ||CoopEncounterRounds.defeat(data,proof.round(),proof.target())!=null
                ||fleet.getFleetData()==null)return false;
        return true;
    }

    private static Survivor survivor(List<Object> row){
        if(row.size()!=4||!(row.get(3) instanceof String raw)||raw.length()>8 * 1024 * 1024)return null;
        try{
            var fields=CoopJson.parseObject(raw);
            var roster=((List<?>)fields.get("roster")).stream().map(String.class::cast).toList();
            if(roster.isEmpty()||roster.size()>CoopPursuitDamage.MAX_SHIPS||roster.stream().anyMatch(member->!CoopPursuitDamage.validId(member))
                    ||Set.copyOf(roster).size()!=roster.size())return null;
            var wings = decodeWings(fields.getOrDefault("wings", List.of()), fields.getOrDefault("wing", List.of()));
            var wingLosses = decodeWingLosses(fields.getOrDefault("wingLosses", Map.of()), wings);
            var allies = decodeAllies(fields.getOrDefault("allies", Map.of()), (String) fields.get("target"), wings);
            var singletonState = (String) fields.getOrDefault("singletonState", "");
            var entry=new Survivor((String)fields.get("root"),(String)fields.get("target"),(String)fields.get("round"),
                    (String)fields.get("session"),(String)fields.get("host"),(String)fields.get("owner"),
                    (String)fields.get("campaign"),(String)fields.get("fleet"),Set.copyOf(roster),
                    ((Number)fields.get("from")).longValue(),((Number)fields.get("expires")).longValue(),
                    Long.valueOf(1).equals(fields.get("loaded")),(String)fields.getOrDefault("damage",""), wings, wingLosses, allies, singletonState);
            return validId(entry.root())&&validId(entry.target())&&validId(entry.round())&&validId(entry.session())
                    &&validId(entry.host())&&validId(entry.owner())&&validId(entry.fleet())&&validId(entry.campaign())
                    &&(entry.damage().isEmpty()||entry.damage().matches("[0-9a-f-]{36}"))
                    &&wings.stream().noneMatch(wing -> entry.target().equals(wing.target()))
                    &&validSingletonState(wings, allies, singletonState)
                    &&(entry.damage().isEmpty()||entry.damage().equals(entry.primaryState()))
                    &&!entry.host().equals(entry.owner())?entry:null;
        }catch(IllegalArgumentException|ClassCastException|NullPointerException ignored){return null;}
    }

    static boolean validId(String id){return id!=null&&!id.isBlank()&&id.length()<=MAX_FLEET_ID_LENGTH;}

    static boolean refreshRestored(SectorAPI sector,long now){
        boolean waiting=false;
        var rows=saved(sector,false);
        for(var entry:List.copyOf(rows.entrySet())){
            var row=entry.getValue();var proof=survivor(row);
            if(proof==null||!proof.loaded()||!(row.get(0) instanceof CampaignFleetAPI fleet))continue;
            if(liveRestoredHold(sector,fleet)){waiting=true;continue;}
            if(validSurvivor(sector,proof,fleet,now)){
                fleet.setNoEngaging(2f);
                CoopHeldCrisisRoute.hold(sector,fleet);
                for (var supporting : proof.wings()) {
                    var wing = (CampaignFleetAPI) rows.get(supporting.target()).get(0);
                    wing.setNoEngaging(2f);
                    CoopHeldCrisisRoute.hold(sector,wing);
                }
                waiting=true;
            }else if(releaseSavedWings(sector, proof)
                    && restore(sector,fleet,(Boolean)row.get(1),(Boolean)row.get(2)))rows.remove(entry.getKey());
            else waiting=true;
        }
        if(rows.isEmpty())sector.getPersistentData().remove(SAVE_KEY);
        return waiting;
    }

    private static final class RestoredHolds implements EveryFrameScript {
        private final SectorAPI sector;
        private long check;
        private boolean done;
        RestoredHolds(SectorAPI sector){this.sector=sector;}
        @Override public void advance(float amount){
            if(Global.getSector()!=sector){done=true;return;}
            long now=System.currentTimeMillis();
            if(now>=check){check=now+500;done=!refreshRestored(sector,now);}
        }
        @Override public boolean isDone(){return done;}
        @Override public boolean runWhilePaused(){return true;}
    }

    private static boolean restore(SectorAPI sector, CampaignFleetAPI fleet, Boolean ai, Boolean despawn) {
        try {
            CoopHeldCrisisRoute.release(sector, fleet);
            if (!fleet.isAlive()) return true;
            if (Boolean.TRUE.equals(fleet.isDoNotAdvanceAI())) fleet.setDoNotAdvanceAI(ai);
            if (Boolean.TRUE.equals(fleet.isNoAutoDespawn())) fleet.setNoAutoDespawn(despawn);
            return true;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopEncounterTargetHolds.class, "Coop could not restore a held encounter target yet", ex);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<Object>> saved(SectorAPI sector, boolean create) {
        var data = sector.getPersistentData();
        Object rows = create ? data.computeIfAbsent(SAVE_KEY, key -> new LinkedHashMap<String, List<Object>>())
                : data.get(SAVE_KEY);
        return rows == null ? new LinkedHashMap<>() : (Map<String, List<Object>>) rows;
    }
}
