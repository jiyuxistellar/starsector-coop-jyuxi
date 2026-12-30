package coop.combat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import coop.career.CoopEncounterRounds;
import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import coop.net.CoopMessages;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/**
 * An ordinary delegated fleet's host journal. A live authenticated report can be witnessed
 * before the campaign write. A later request may identify that immutable report, never replace it.
 * Only plain strings are put in the campaign save. All calls run on the campaign thread.
 */
final class CoopWorldEvidence {
    static final String KEY="coop.world.origins.v1";
    static final String INDEX="coop.world.disputes.v1";
    static final String WORLD="coop.world.lineage.v1";
    static final String PENDING="WITNESSED", APPLYING="APPLYING", DISPUTE="DISPUTED", DONE="APPLIED";
    static final String WAITING="coop.career.delegatedKillWait.v1";
    private CoopWorldEvidence() {}

    // Diagnostics never replace the full version check or become authority.
    record Observation(String version,String detail,String structure,Set<String> members) {
        Observation(String version,String detail) { this(version,detail,"",Set.of()); }
        boolean sameBody(Observation current) {
            return !structure.isEmpty() && structure.equals(current.structure) && members.equals(current.members);
        }
        static Observation held(String cause){return new Observation("","unavailable="+cause);}
    }
    static String version(CampaignFleetAPI fleet) { return inspect(fleet).version(); }
    static Observation inspect(CampaignFleetAPI fleet) {
        if(fleet==null)return Observation.held("MISSING");
        try {
            if(!fleet.isAlive()||fleet.isDespawning())return Observation.held("DEPARTING");
            if(fleet.isPlayerFleet()||fleet.isStationMode())return Observation.held("UNSUPPORTED");
            if(fleet.getBattle()!=null)return Observation.held("IN_BATTLE");
            String id=fleet.getId();
            if(id==null||id.isBlank())return Observation.held("IDENTITY");
            var ships=new TreeMap<String,String>();
            var bodies=new TreeMap<String,String>();var readiness=new TreeMap<String,String>();
            var roster=new TreeMap<String,String>();
            for(var m:fleet.getFleetData().getMembersListCopy()){
                if(m==null||m.getId()==null||m.getId().isBlank()||m.getHullSpec()==null)
                    return Observation.held("MEMBER");
                String member=m.getId(),hull=m.getHullSpec().getHullId(),variant=m.getVariant().getHullVariantId();
                String hp=Float.toHexString(m.getStatus().getHullFraction());
                float ready=m.getRepairTracker().getCR();
                if (!Float.isFinite(ready) || ready<0 || ready>1) return Observation.held("CR");
                String cr=Float.toHexString(ready);
                if(ships.putIfAbsent(member,json(List.of(hull,variant,hp,cr)))!=null)
                    return Observation.held("DUPLICATE");
                bodies.put(member,hp);readiness.put(member,cr);roster.put(member,json(List.of(hull,variant)));
            }
            if(ships.isEmpty())return Observation.held("EMPTY");
            String faction=fleet.getFaction().getId(),location=fleet.getContainingLocation().getId();
            String version=hash(json(List.of(id,faction,location,ships)));
            return new Observation(version,"count="+ships.size()+" identity="+hash(json(List.of(id,faction,location)))
                    +" roster="+hash(json(roster))+" hull="+hash(json(bodies))+" cr="+hash(json(readiness)),
                    hash(json(List.of(id,faction,location,roster,bodies))),Set.copyOf(ships.keySet()));
        }catch(RuntimeException|LinkageError unavailable){return Observation.held("NATIVE_READ");}
    }
    private static String hash(String s) { return CoopChecksum.sha256Text(s); }
    private static Map<String,String> table(Map<String,Object> data,String name) {
        return CoopDelegatedReceipt.table(data,name);
    }
    static boolean known(Map<String,Object> data,String battle) {
        return data!=null && data.get(KEY) instanceof Map<?,?> rows && rows.containsKey(battle);
    }
    private static String encode(Map<String,Object> row) {
        String raw=json(row);
        return hash(raw)+raw;
    }
    static Map<String,Object> read(Map<String,Object> data,String battle) {
        if (!known(data,battle)) return Map.of();
        String raw=table(data,KEY).get(battle);
        if (raw==null || raw.length()<65 || !hash(raw.substring(64)).equals(raw.substring(0,64)))
            throw new IllegalStateException("delegated evidence checksum");
        var row=new LinkedHashMap<String,Object>(CoopJson.parseObject(raw.substring(64)));
        if (!battle.equals(row.get("battle")) || !Objects.equals(data.get(WORLD),row.get("world"))
                || !(data.get(WORLD) instanceof String)) throw new IllegalStateException("delegated evidence lineage");
        return row;
    }
    static boolean blocked(Map<String,Object> data,String target) {
        if (data==null || target==null || !(data.get(INDEX) instanceof Map<?,?> index) || !index.containsKey(target)) return false;
        if (!(index.get(target) instanceof String battle)) return true;
        try {
            var row=read(data,battle);
            if (!DONE.equals(row.get("state")) || !targets(row).contains(target)
                    || sealedResult(data,battle,row)==null || !row.equals(read(data,battle))) return true;
            retireIndex(data,battle,row);
            return data.get(INDEX)!=index || index.containsKey(target);
        } catch (RuntimeException unavailable) {
            return true;
        }
    }
    private static void retireIndex(Map<String,Object> data,String battle,Map<String,Object> row) {
        var index=table(data,INDEX);
        for(String id:targets(row)) {
            index.remove(id,battle);
            if(data.get(INDEX)!=index || battle.equals(index.get(id))) throw new DeferredWrite(battle);
        }
    }
    static final class DeferredWrite extends IllegalStateException {
        DeferredWrite(String battle) { super("委托战果分项未写入，原场保留待核 " + battle); }
    }
    // Reissue only the exact journal bytes, never a fleet edit or payout. A changed
    // table/record is not a transient omission and must not be overwritten.
    private static void retain(Map<String,Object> data, String battle, Map<String,Object> row) {
        var rows=table(data,KEY);
        String before=rows.get(battle), expected=encode(row);
        for (int attempt=0; attempt<2; attempt++) {
            rows.put(battle,expected);
            if (data.get(KEY)!=rows) break;
            String observed=rows.get(battle);
            if (expected.equals(observed)) return;
            if (!Objects.equals(before,observed)) break;
        }
        throw new DeferredWrite(battle);
    }
    private static void mark(Map<String,Object> data,Map<String,Object> row,String state) {
        String battle=(String)row.get("battle"),target=(String)row.get("target");
        row.put("state",state);
        retain(data,battle,row);
        if (DONE.equals(state)) retireIndex(data,battle,row);
        else for (String id:targets(row)) table(data,INDEX).putIfAbsent(id,battle);
    }
    static void grant(Map<String,Object> data,String session,String actor,String lease,String encounter,String battle,
                      Set<String> players,String target,String version,String permit) {
        if (version==null || version.isBlank() || lease==null || lease.isBlank()) return;
        if (!CoopBattleIdentity.belongsTo(battle,session,actor) || !players.contains(actor)
                || known(data,battle) || blocked(data,target)) throw new IllegalStateException("invalid round grant");
        var row=new LinkedHashMap<String,Object>();
        row.put("world",data.computeIfAbsent(WORLD,k->UUID.randomUUID().toString()));
        row.put("battle",battle);row.put("actor",actor);row.put("session",session);row.put("lease",lease);
        row.put("encounter",encounter);row.put("players",List.copyOf(new TreeSet<>(players)));
        row.put("target",target);row.put("version",version);row.put("permit",permit);
        row.put("state","GRANTED");row.put("operation",UUID.randomUUID().toString());
        table(data,KEY).put(battle,encode(row));
    }
    static void mission(Map<String,Object> data,String battle,String kind) {
        var row=read(data,battle);
        if (!"GRANTED".equals(row.get("state")) || row.containsKey("station")
                || !Set.of("ARCHIVE","DIKTAT").contains(kind)) throw new IllegalStateException("invalid mission grant");
        row.put("mission",kind);
        table(data,KEY).put(battle,encode(row));
    }
    static void station(Map<String,Object> data,String battle,String state) {
        var row=read(data,battle);
        if (!"GRANTED".equals(row.get("state"))) throw new IllegalStateException("station grant");
        row.put("station",state);
        table(data,KEY).put(battle,encode(row));
    }
    static Set<String> targets(Map<String,Object> row) {
        var ids=new TreeSet<String>();
        ids.add((String)row.get("target"));
        if (row.get("wings") instanceof Map<?,?> wings) wings.keySet().forEach(k->ids.add((String)k));
        return ids;
    }
    // Capture a wing only at its authenticated native attachment, never from a result packet.
    static void attach(Map<String,Object> data,String battle,Map<String,String> wings) {
        if (wings.isEmpty() || !known(data,battle)) return;
        var row=read(data,battle);
        if (!"GRANTED".equals(row.get("state")) || row.containsKey("wings")
                || wings.containsKey(row.get("target"))) throw new IllegalStateException("delegated target list changed");
        row.put("wings",new TreeMap<>(wings));
        if (wings.entrySet().stream().anyMatch(t->blocked(data,t.getKey()) || t.getValue().isBlank())) {
            mark(data,row,"TARGET_CHANGED");return;
        }
        table(data,KEY).put(battle,encode(row));
    }
    static String checkTargets(Map<String,Object> row,java.util.function.Function<String,String> lookup) {
        if (row.get("wings") instanceof Map<?,?> wings) for (var e:wings.entrySet()) {
            if (!e.getValue().equals(lookup.apply((String)e.getKey()))) return "";
        }
        return Objects.toString(lookup.apply((String)row.get("target")),"");
    }
    private static boolean exactTargets(Map<String,Object> row,CoopBattleResult result) {
        var list=result.involvedFleetIds();
        return new TreeSet<>(list).equals(targets(row))
                && list.size()==result.destroyedFleetIds().size()+result.survivingFleets().size();
    }
    static void isolateOverlap(Map<String,Object> data,String battle) {
        if (!known(data,battle)) return;
        var row=read(data,battle);
        if ("GRANTED".equals(row.get("state"))) mark(data,row,"TARGET_CHANGED");
    }
    static void returned(Map<String,Object> data,String battle,String actor,String outcome,String lease,
                         Map<String,String> losses,String commit) {
        var row=read(data,battle);
        if (!"GRANTED".equals(row.get("state")) || !actor.equals(row.get("actor"))) return;
        row.put("outcome",outcome);row.put("returnLease",lease);row.put("losses",new TreeMap<>(losses));
        row.put("commit",hash(commit));row.put("state","RETURNED");
        table(data,KEY).put(battle,encode(row));
    }
    /** These facts are for replaying dispositions only. Never install them as live control leases. */
    static void reserveAwards(Map<String,Object> data,CoopDelegatedBattleCoordinator.Binding b,
                              Map<String,CoopBattleEntityId> kills) {
        var row=read(data,b.battleId());
        if (!"RETURNED".equals(row.get("state")) || !sameRound(data,row)) return;
        var owners=new TreeMap<String,String>();
        kills.forEach((k,v)->owners.put(k,v.wireKey()));
        row.put("kills",owners);
        row.put("enemy",Objects.toString(b.enemy(),""));row.put("location",Objects.toString(b.location(),""));
        var seats=new TreeMap<>(b.leases());
        seats.keySet().retainAll((List<?>)row.get("players"));
        row.put("seats",seats);
        row.put("awards","RESERVED");
        table(data,KEY).put(b.battleId(),encode(row));
    }
    static boolean awaitWorld(Map<String,Object> data,String battle) {
        if (!known(data,battle)) return false;
        var row=read(data,battle);
        return row.containsKey("awards") && (!DONE.equals(row.get("state"))
                || !"RELEASED".equals(row.get("awards")));
    }
    static void reserveWings(Map<String,Object> data,String battle,Set<String> wings) {
        if (wings.isEmpty() || !known(data,battle)) return;
        var row=read(data,battle);
        if (!targets(row).containsAll(wings) || wings.contains(row.get("target"))) return;
        var due=new TreeSet<>(wings);
        if (row.get("wingDue") instanceof List<?> old) for (var id:old) due.add((String)id);
        row.put("wingDue",List.copyOf(due));
        table(data,KEY).put(battle,encode(row));
    }
    /** Separate subreceipts for callbacks that may have already touched native campaign state.
     * A return from the callback is not proof of a later personal claim or transfer. */
    static boolean step(Map<String,Object> data,String battle,String key,Runnable call) {
        return step(data,battle,key,()->true,call);
    }
    static boolean step(Map<String,Object> data,String battle,String key,java.util.function.BooleanSupplier ready,Runnable call) {
        if (!known(data,battle)) { call.run();return true; }
        var row=read(data,battle);
        if (!DONE.equals(row.get("state")) || !sameRound(data,row)
                || !Set.of("RELEASING","RELEASED").contains(row.get("awards"))) return false;
        String part="step/"+key;
        if (row.containsKey(part) && !"WAITING_SOURCE".equals(row.get(part))) return "RETURNED".equals(row.get(part));
        if (!ready.getAsBoolean()) {
            if ("kills".equals(key)) table(data,WAITING).putIfAbsent(battle,(String)row.get("operation"));
            if ("WAITING_SOURCE".equals(row.get(part))) return false;
            row.put(part,"WAITING_SOURCE");
            retain(data,battle,row);
            return false;
        }
        row.put(part,"CALLING");
        retain(data,battle,row);
        boolean ok=false;
        try { call.run();ok=true; }
        finally {
            var latest=read(data,battle);
            if (!Objects.equals(latest.get("operation"),row.get("operation")) || !"CALLING".equals(latest.get(part)))
                throw new IllegalStateException("委托分项回执发生冲突");
            latest.put(part,ok?"RETURNED":"RECONCILING");
            retain(data,battle,latest);

        }
        return true;
    }
    static boolean completeSteps(Map<String,Object> data,String battle) {
        return read(data,battle).entrySet().stream().noneMatch(e->e.getKey().startsWith("step/") && !"RETURNED".equals(e.getValue()));
    }

    static boolean release(Map<String,Object> data,String battle,String state) {
        var row=read(data,battle);
        if (!DONE.equals(row.get("state")) || !sameRound(data,row)
                || !("RELEASING".equals(state)?"RESERVED":"RELEASING").equals(row.get("awards"))) return false;
        row.put("awards",state);
        retain(data,battle,row);
        if ("RELEASED".equals(state) && data.containsKey(WAITING))
            table(data,WAITING).remove(battle,row.get("operation"));
        return true;
    }
    /** No independent campaign mutation for the predecessor. Link only an actual COMMIT chain. */
    static String parentApplied(Map<String,Object> data,String child,String terminal) {
        var round=CoopEncounterRounds.get(data,child);
        if (round==null || round.parent().isEmpty() || !known(data,round.parent())
                || !CoopDelegatedReceipt.has(data,terminal)) return "";
        var parent=read(data,round.parent());
        if (!(data.get("coop.delegatedBattleJournal.v1") instanceof Map<?,?> log)
                || !round.parent().equals(log.get(child+":committedParent"))
                || !"CLOSED".equals(log.get(child+":phase")) || log.containsKey(child+":fault")
                || !round.encounter().equals(parent.get("encounter"))
                || !round.authority().equals(parent.get("actor"))
                || !round.targets().containsAll(targets(parent))
                || !sameRound(data,parent) || !"WIN".equals(parent.get("outcome"))) return "";
        if (DONE.equals(parent.get("state")) && terminal.equals(parent.get("confirmedBy"))) return round.parent();
        if (!"RETURNED".equals(parent.get("state")) || !"RESERVED".equals(parent.get("awards"))) return "";
        parent.put("confirmedBy",terminal);parent.put("child",child);
        mark(data,parent,DONE);
        return round.parent();
    }
    static boolean sameRound(Map<String,Object> data,Map<String,Object> row) {
        String id=(String)row.get("battle");
        var round=CoopEncounterRounds.get(data,id);
        return round!=null && round.authority().equals(row.get("actor")) && round.encounter().equals(row.get("encounter"))
                && new TreeSet<>(round.players()).stream().toList().equals(row.get("players"))
                && round.targets().equals(targets(row))
                && row.get("losses") instanceof Map<?,?> losses && round.players().stream().filter(idInRound->!round.authority().equals(idInRound)).allMatch(losses::containsKey)
                && data.get("coop.delegatedBattleJournal.v1") instanceof Map<?,?> events
                && losses.entrySet().stream().allMatch(e->Objects.equals(e.getValue(),events.get(id+":loss:"+e.getKey())))
                && "CLOSED".equals(events.get(id+":phase"))
                && ("READY".equals(events.get(id+":settlement")) || "WORLD_PENDING".equals(events.get(id+":settlement")))
                && Objects.equals(row.get("outcome"),events.get(id+":outcome"));
    }
    private static boolean matches(Map<String,Object> row,CoopMessages.Message m) {
        var p=CoopMessages.payload(m);
        return m.type()==CoopMessages.Type.BATTLE_RESULT && m.senderId().equals(row.get("actor"))
                && m.sessionId().equals(row.get("session")) && m.senderId().equals(p.requiredString("engagingPlayerId"))
                && m.seq()>=0 && CoopDelegatedReceipt.id(m).equals(row.get("battle"))
                && CoopStationProof.valid(row,m) && ("DIKTAT".equals(row.get("mission"))
                    ? p.optionalString("patrolReceiptV1","").length()<=100000
                    : p.optionalString("patrolReceiptV1","").isEmpty());
    }
    static CoopBattleResult result(CoopMessages.Message message) {
        var p=CoopMessages.payload(message);
        return CoopBattleResult.decode(CoopDelegatedReceipt.id(message),p.requiredString("engagingPlayerId"),
                p.requiredString("outcome"),Math.toIntExact(p.requiredLong("engagingFleetSize")),p.requiredString("body"));
    }
    // Rotate only the right to submit the first report. Never rewrite the sealed return,
    // the original seats or a previously witnessed payload (including a dispute).
    static void renewSource(Map<String,Object> data,String session,CoopDelegatedBattleCoordinator.Binding prior,
                            String next,String commit) {
        var row=read(data,prior.battleId());
        String actor=prior.authority();
        if (!"RETURNED".equals(row.get("state")) || !"RESERVED".equals(row.get("awards"))
                || !session.equals(row.get("session")) || !actor.equals(row.get("actor"))
                || !prior.target().equals(row.get("target")) || !prior.permit().equals(row.get("permit"))
                || !sameRound(data,row) || !hash(commit).equals(row.get("commit"))
                || !(row.get("seats") instanceof Map<?,?> seats)
                || !Objects.equals(seats.get(actor),row.get("returnLease"))
                || !currentSource(row,prior.leases().get(actor)) || next==null || next.isBlank()
                || row.containsKey("digest") || CoopDelegatedReceipt.has(data,prior.battleId())) return;
        row.put("submissionLease",next);
        table(data,KEY).put(prior.battleId(),encode(row));
    }
    static boolean currentSource(Map<String,Object> row,String lease) {
        return lease!=null && !lease.isBlank() && lease.equals(row.getOrDefault("submissionLease",row.get("returnLease")));
    }
    private static boolean ordinaryTarget(Map<String,Object> row) {
        return targets(row).size()==1 && !row.containsKey("mission") && !row.containsKey("station");
    }
    private static boolean observedVersion(Map<String,Object> data,Map<String,Object> row,String version) {
        // A temporary lookup failure is not evidence of a new fleet. Keep the original
        // report isolated. A readable, different revision remains permanently blocked.
        if (version.isEmpty() && ordinaryTarget(row)) {
            mark(data,row,"AWAIT_TARGET_PROOF");return false;
        }
        if (!version.equals(row.get("version"))) {mark(data,row,"TARGET_CHANGED");return false;}
        mark(data,row,PENDING);return true;
    }
    static boolean matchesSource(Map<String,Object> row,CoopMessages.Message report) {
        return matches(row,report) && exactTargets(row,result(report));
    }
    static boolean witness(Map<String,Object> data,CoopMessages.Message m,String lease,String version) {
        String battle=CoopDelegatedReceipt.id(m);
        var row=read(data,battle);
        if (row.isEmpty() || !matches(row,m) || !currentSource(row,lease) || !sameRound(data,row)) return false;
        var result=result(m);
        if (!exactTargets(row,result)) return false;
        String digest=CoopDelegatedReceipt.signature(m);
        if (digest.equals(row.get("digest"))) {
            if ("AWAIT_TARGET_PROOF".equals(row.get("state"))
                    || PENDING.equals(row.get("state")) && ordinaryTarget(row) && !version.equals(row.get("version")))
                return observedVersion(data,row,version);
            return PENDING.equals(row.get("state"));
        }
        if (DISPUTE.equals(row.get("state"))) {
            // A losing claim may arrive before the report matching the sealed return.
            if (!row.containsKey("digest") && !digest.equals(row.get("conflictingDigest"))) {
                row.put("payload",m.payloadJson());row.put("digest",digest);
                row.put("sequence",Long.toString(m.seq()));row.put("witnessLease",lease);
                mark(data,row,DISPUTE);
            }
            return false;
        }
        if (row.containsKey("digest") || !result.outcome().equals(row.get("outcome"))) {
            row.put("conflictingReport",m.payloadJson());row.put("conflictingDigest",digest);
            row.put("conflictingSequence",Long.toString(m.seq()));
            row.put("priorState",row.get("state"));
            mark(data,row,DISPUTE);return false;
        }
        if (!"RETURNED".equals(row.get("state")) || CoopDelegatedReceipt.has(data,battle)) return false;
        row.put("payload",m.payloadJson());row.put("digest",digest);row.put("sequence",Long.toString(m.seq()));
        row.put("witnessLease",lease);
        return observedVersion(data,row,version);
    }
    // Preserve the submitted bytes. Bind a native casualty plan separately so that
    // interrupted edits, side effects and cold completion all consume the same plan.
    static boolean bindDefeat(Map<String,Object> data,String battle,String digest,Observation pin,
                              Set<String> lost,boolean complete) {
        var row=read(data,battle);
        if (!digest.equals(row.get("digest")) || !sameRound(data,row)
                || !(PENDING.equals(row.get("state")) || "AWAIT_TARGET_PROOF".equals(row.get("state")))) return false;
        if (pin==null || !pin.version.equals(row.get("version")) || lost.isEmpty()
                || !pin.members.containsAll(lost) || complete!=pin.members.equals(lost)) return false;
        var proof=List.copyOf(new TreeSet<>(lost));
        if (row.containsKey("lostShips") && (!proof.equals(row.get("lostShips"))
                || !Boolean.toString(complete).equals(row.get("fleetLost")))) return false;
        row.put("lostShips",proof);row.put("fleetLost",Boolean.toString(complete));
        row.put("originalShips",List.copyOf(new TreeSet<>(pin.members)));
        table(data,KEY).put(battle,encode(row));
        return true;
    }
    static CoopBattleResult nativeResult(Map<String,Object> row,CoopBattleResult submitted) {
        if (!(row.get("lostShips") instanceof List<?> lost)) return submitted;
        String id=(String)row.get("target");
        var dead=new ArrayList<>(submitted.destroyedFleetIds());
        var alive=new ArrayList<CoopBattleResult.SurvivingFleet>();
        boolean all="true".equals(row.get("fleetLost"));
        if (dead.contains(id) && !all) return null;
        for(var f:submitted.survivingFleets()){
            if (!id.equals(f.coopFleetId())) {alive.add(f);continue;}
            var roster=new HashSet<>((List<?>)row.get("originalShips"));
            if (all && roster.equals(new HashSet<>(lost))) {dead.add(id);continue;}
            if (!f.hostMemberIds()) return null;
            roster.removeAll(lost);
            var keep=f.members().stream().filter(m->!lost.contains(m.fleetMemberId())).toList();
            if (keep.isEmpty() || keep.size()!=roster.size()
                    || !keep.stream().allMatch(m->roster.remove(m.fleetMemberId()))) return null;
            alive.add(new CoopBattleResult.SurvivingFleet(id,keep,true));
        }
        return new CoopBattleResult(submitted.battleId(),submitted.engagingPlayerId(),submitted.outcome(),
                submitted.engagingFleetSize(),dead,alive);
    }
    static CoopMessages.Message begin(Map<String,Object> data,String battle,String actor,String digest,String version) {
        var row=read(data,battle);
        boolean waiting="AWAIT_TARGET_PROOF".equals(row.get("state"));
        if ((!waiting && !PENDING.equals(row.get("state"))) || !actor.equals(row.get("actor")) || !digest.equals(row.get("digest"))
                || !currentSource(row,(String)row.get("witnessLease"))
                || !targets(row).stream().allMatch(t->battle.equals(table(data,INDEX).get(t))) || !sameRound(data,row)
                || CoopDelegatedReceipt.has(data,battle)) return null;
        // The target can enter a native battle between PREPARE and the last read before
        // APPLYING. A readable foreign revision remains a conflict even if it later reverts.
        if (waiting || !version.equals(row.get("version"))) {
            if (!ordinaryTarget(row) || !observedVersion(data,row,version)) return null;
        }
        var msg=new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,(String)row.get("session"),
                Long.parseLong((String)row.get("sequence")),0,(String)row.get("payload"),actor);
        if (!matches(row,msg) || !exactTargets(row,result(msg)) || !digest.equals(CoopDelegatedReceipt.signature(msg))
                || !result(msg).outcome().equals(row.get("outcome"))) return null;
        if (nativeResult(row,result(msg))==null) {mark(data,row,DISPUTE);return null;}
        // Old APPLYING rows used a combined writer. Never replay callbacks on an upgrade.
        row.put("splitWriter","1");
        if ("DIKTAT".equals(row.get("mission")) && targets(row).size()==1
                && result(msg).destroyedFleetIds().isEmpty()
                && !CoopMessages.payload(msg).optionalString("patrolReceiptV1","").isEmpty()) {
            row.put("patrolWriter",completion(row));
            table(data,WAITING).putIfAbsent(battle,(String)row.get("operation"));
        }
        // Publish the original target list and the NOT_STARTED boundary in the very same
        // checksummed row. An older APPLYING row without a plan stays indeterminate.
        if (!row.containsKey("mission") && !row.containsKey("station")) {
            row.put("editPlan",completion(row));
            for (String id:targets(row)) row.put("edit/"+id,"NOT_STARTED");
        }
        mark(data,row,APPLYING);
        return msg;
    }
    /** Only ordinary world edits have a durable item boundary. A failed/entered
     * native call is not idempotent and must not be repeated merely because its object vanished. */
    static void requireEdits(Map<String,Object> data,CoopBattleResult result) {
        var row=read(data,result.battleId());
        if (!APPLYING.equals(row.get("state")) || row.containsKey("station") || row.containsKey("mission")
                || !"1".equals(row.get("splitWriter")) || !exactTargets(row,result) || !sameRound(data,row))
            throw new IllegalStateException("战损持有人不一致");
        if (!completion(row).equals(row.get("editPlan")))
            throw new IllegalStateException("缺少原始战损写入计划");
    }
    static boolean editDone(Map<String,Object> data,String battle,String id) {
        var row=read(data,battle);
        if (!APPLYING.equals(row.get("state")) || !targets(row).contains(id)
                || !battle.equals(table(data,INDEX).get(id)) || !completion(row).equals(row.get("editPlan")))
            throw new IllegalStateException("战损与原战果不符");
        return "WRITTEN".equals(row.get("edit/"+id));
    }
    static boolean edit(Map<String,Object> data,String battle,String id,java.util.function.BooleanSupplier apply) {
        String key="edit/"+id;
        if (editDone(data,battle,id)) return true;
        var row=read(data,battle);
        if (!"NOT_STARTED".equals(row.get(key))) return false;
        row.put(key,"CALLING");retain(data,battle,row);
        boolean written=false;
        try { written=apply.getAsBoolean(); }
        finally {
            var live=read(data,battle);
            if (!APPLYING.equals(live.get("state")) || !row.get("editPlan").equals(live.get("editPlan"))
                    || !"CALLING".equals(live.get(key)) || !sameRound(data,live))
                throw new IllegalStateException("部分舰队战损须按原单核对");
            live.put(key,written?"WRITTEN":"RECONCILING");retain(data,battle,live);
        }
        return written;
    }
    static CoopMessages.Message resumePatrol(Map<String,Object> data,String battle,String actor,String digest,String version){
        var row=read(data,battle);
        if(!APPLYING.equals(row.get("state"))||!"DIKTAT".equals(row.get("mission"))||targets(row).size()!=1
                || !actor.equals(row.get("actor")) || !digest.equals(row.get("digest")) || !sameRound(data,row)
                || !currentSource(row,(String)row.get("witnessLease"))
                || row.containsKey("nativeDone")||!completion(row).equals(row.get("patrolWriter"))
                || !battle.equals(table(data,INDEX).get(row.get("target"))) || !version.equals(row.get("version"))
                || version.isEmpty() || CoopDelegatedReceipt.has(data,battle))return null;
        var msg=new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,(String)row.get("session"),
                Long.parseLong((String)row.get("sequence")),0,(String)row.get("payload"),actor);
        return matches(row,msg)&&digest.equals(CoopDelegatedReceipt.signature(msg))&&exactTargets(row,result(msg))
                && result(msg).outcome().equals(row.get("outcome"))&&result(msg).destroyedFleetIds().isEmpty()
                && !CoopMessages.payload(msg).optionalString("patrolReceiptV1","").isEmpty()?msg:null;
    }

    static boolean editsComplete(Map<String,Object> data,String battle) {
        var row=read(data,battle);
        var ids=targets(row);
        return !ids.isEmpty() && ids.stream().allMatch(id->editDone(data,battle,id));
    }
    static CoopMessages.Message resumeEdits(Map<String,Object> data,String battle,String actor,String digest,
                                            java.util.function.Function<String,String> version) {
        var row=read(data,battle);
        if (!APPLYING.equals(row.get("state")) || row.containsKey("nativeDone") || !row.containsKey("editPlan")
                || !actor.equals(row.get("actor")) || !digest.equals(row.get("digest")) || !sameRound(data,row)
                || !completion(row).equals(row.get("editPlan")) || CoopDelegatedReceipt.has(data,battle)
                || row.containsKey("mission") || row.containsKey("station") || (row.containsKey("wings") && !(row.get("wings") instanceof Map<?,?>))
                || !currentSource(row,(String)row.get("witnessLease"))) return null;
        Map<?,?> wings=row.get("wings") instanceof Map<?,?> stored ? stored : Map.of();
        boolean available=true;
        for (String id:targets(row)) {
            if (editDone(data,battle,id)) continue;
            Object before=id.equals(row.get("target"))?row.get("version"):wings.get(id);
            if (!"NOT_STARTED".equals(row.get("edit/"+id)) || !(before instanceof String expected)
                    || expected.isBlank()) return null;
            String observed=version.apply(id);
            if(observed==null || observed.isBlank()){available=false;continue;}
            if(!expected.equals(observed)){
                // A later matching fingerprint must not erase an observed replacement.
                // Retain WRITTEN siblings and the original hold, including after reload.
                row.put("edit/"+id,"TARGET_CHANGED");
                retain(data,battle,row);
                return null;
            }
        }
        if(!available)return null;
        var msg=new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,(String)row.get("session"),
                Long.parseLong((String)row.get("sequence")),0,(String)row.get("payload"),actor);
        return matches(row,msg) && digest.equals(CoopDelegatedReceipt.signature(msg)) && exactTargets(row,result(msg))
                && result(msg).outcome().equals(row.get("outcome"))?msg:null;
    }

    /** The original writer returned successfully. A subsequent lost ledger write may be repaired without re-running it. */
    static void writeFinished(Map<String,Object> data,CoopMessages.Message msg) {
        String battle=CoopDelegatedReceipt.id(msg);
        var row=read(data,battle);
        if (!APPLYING.equals(row.get("state")) || !matches(row,msg) || !sameRound(data,row)
                || !CoopDelegatedReceipt.signature(msg).equals(row.get("digest")))
            throw new IllegalStateException("原委托战果写入期间发生冲突");
        if (row.containsKey("editPlan") && targets(row).stream().anyMatch(id->!editDone(data,battle,id)))
            throw new IllegalStateException("仍有未确认的舰队战损");
        row.put("nativeDone",completion(row));
        retain(data,battle,row);
    }
    static CoopBattleResult sealedResult(Map<String,Object> data,String battle,Map<String,Object> row) {
        if (!DONE.equals(row.get("state")) || !battle.equals(row.get("battle"))
                || !completion(row).equals(row.get("nativeDone")) || !sameRound(data,row)) return null;
        String actor=(String)row.get("actor"),digest=(String)row.get("digest");
        if (!CoopDelegatedReceipt.confirmed(data,actor,battle,digest)) return null;
        var report=new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,(String)row.get("session"),
                Long.parseLong((String)row.get("sequence")),0,(String)row.get("payload"),actor);
        return matches(row,report) && digest.equals(CoopDelegatedReceipt.signature(report))
                && exactTargets(row,result(report)) && result(report).outcome().equals(row.get("outcome"))
                ? nativeResult(row,result(report)) : null;
    }

    private static String completion(Map<String,Object> row) {
        return hash(json(List.of(row.get("world"),row.get("operation"),row.get("battle"),row.get("digest"),
                row.get("commit"),row.get("permit"),new ArrayList<>(targets(row)))));
    }
    static boolean finishOriginal(Map<String,Object> data,String battle,String actor,String digest) {
        var row=read(data,battle);
        if (!APPLYING.equals(row.get("state")) || !actor.equals(row.get("actor")) || !digest.equals(row.get("digest"))
                || !completion(row).equals(row.get("nativeDone")) || !sameRound(data,row)
                || !targets(row).stream().allMatch(id->battle.equals(table(data,INDEX).get(id)))) return false;
        var original=new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,(String)row.get("session"),
                Long.parseLong((String)row.get("sequence")),0,(String)row.get("payload"),actor);
        if (!matches(row,original) || !exactTargets(row,result(original)) || !digest.equals(CoopDelegatedReceipt.signature(original))
                || !result(original).outcome().equals(row.get("outcome"))
                || CoopDelegatedReceipt.has(data,battle) && !CoopDelegatedReceipt.confirmed(data,actor,battle,digest)) return false;
        applied(data,original);
        return true;
    }
    static void applied(Map<String,Object> data,CoopMessages.Message m) {
        String battle=CoopDelegatedReceipt.id(m);
        var row=read(data,battle);
        if (!APPLYING.equals(row.get("state")) || !completion(row).equals(row.get("nativeDone")) || !matches(row,m)
                || !CoopDelegatedReceipt.signature(m).equals(row.get("digest"))) throw new IllegalStateException("world proof changed");
        if ("1".equals(row.get("splitWriter")))
            table(data,WAITING).putIfAbsent(battle,(String)row.get("operation"));
        CoopDelegatedReceipt.seal(data,m);
        mark(data,row,DONE);
    }
}
