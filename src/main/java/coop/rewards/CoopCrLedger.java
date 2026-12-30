package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.fleet.CoopShipLoadout;
import coop.net.*;
import coop.session.CoopSessionState;
import coop.rewards.CoopRewardJson.ObjectValue;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.function.BiConsumer;
import static coop.rewards.CoopCrGuard.*;

/** Experimental G01. The legacy loss journal is the only source of tactical outcomes.
 * These independent line items neither delay LOSS_ACK nor authorize another LOSS_STATE. */
final class CoopCrLedger {
    private final CoopSessionState session;
    private final BiConsumer<String,ObjectValue> send;
    private final Runnable changed;
    private final CoopRewardCampaignLedger permits;
    private record Pin(String round,String actor,WeakReference<FleetMemberAPI> ship,
                       String fit,float base,float effective,float cap,float hull){}
    private static final Map<Object,Map<String,Pin>> pins=new WeakHashMap<>();
    // A refresh may disqualify a member but never establish a second origin.
    // Remember retired rounds even if a subsequent roster temporarily goes empty.
    private static final Map<Object,Set<String>> sampledRounds=new WeakHashMap<>();
    private record Seen(String ledger,String owner,String member,Pin pin,String payload) {}
    // A direct ally result can win the race with its journal envelope. It is *not* a
    // permit. Keep the actual write witness live only until the identical envelope arrives.
    private static final Map<Object,Map<List<String>,Seen>> direct=new WeakHashMap<>();
    private static Map<List<String>,Seen> pending(){
        return direct.computeIfAbsent(Global.getSector(),k->new HashMap<>());
    }
    static boolean unresolved(Map<String,Object> store,String owner,String member){
        if(Global.getSector()==null||Global.getSector().getPersistentData()!=store)return false;
        var seen=direct.get(Global.getSector());
        if(seen==null)return false;
        for(var entry:seen.values())if(owner==null||owner.equals(entry.owner)&&member.equals(entry.member))return true;
        return false;
    }
    static void beforeDirect(CoopSessionState s,CoopMessages.AllyBattleResult result,String payload){
        if(!active()||Global.getSector()==null)return;
        var seat=s.localPlayerId();var op=result.ledgerId();
        if(!seat.equals(result.outcome().ownerPlayerId())||!op.startsWith("shared:")||!op.endsWith(":"+seat))return;
        for(var entry:rows(data()).entrySet()){
            var r=read(entry.getKey(),entry.getValue());
            if(op.equals(r.get("ledger")))return;
        }
        for(var ship:result.outcome().survivors()){
            String member=ship.memberId();
            var p=pins.getOrDefault(Global.getSector(),Map.of()).get(member);
            if(p==null||!op.equals("shared:"+p.round+":"+seat)||!seat.equals(p.actor))continue;
            var m=p.ship.get();
            if(m==null||!p.fit.equals(fit(m))||!same(p.base,m.getRepairTracker().getBaseCR())
                    ||!same(p.effective,m.getRepairTracker().getCR())||!same(p.hull,m.getStatus().getHullFraction()))continue;
            pending().putIfAbsent(List.of(op,member),new Seen(op,seat,member,p,payload));
        }
    }
    private static final List<String> FACTS=List.of("source","before","beforeCR","after","afterCR","verdict");
    CoopCrLedger(CoopSessionState s,BiConsumer<String,ObjectValue> sender,Runnable callback,CoopRewardCampaignLedger permits){
        session=s;send=sender;changed=callback;this.permits=permits;
    }
    private static boolean same(float a,float b){return Math.abs(a-b)<0.00001f;}
    private static String fit(FleetMemberAPI m){
        return hash(List.of(m.getHullSpec().getHullId(),CoopShipLoadout.capture(m.getVariant())));
    }
    private static Map<String,Object> data(){return Global.getSector().getPersistentData();}
    static void roster(CoopSessionState s,String round){
        if(!active()||round==null||round.isBlank()||Global.getSector()==null)return;
        var sector=Global.getSector();
        var current=pins.computeIfAbsent(sector,k->new HashMap<>());
        boolean fresh=sampledRounds.computeIfAbsent(sector,k->new HashSet<>()).add(round);
        if(!fresh&&current.values().stream().noneMatch(p->round.equals(p.round)))return;
        if(fresh){current.clear();coop.presence.Flight.log("CR","PIN_RESET","WRITE","INFO","NEW_ROUND","",round,"","");}
        var fleet=sector.getPlayerFleet();
        if(fleet==null||fleet.getFleetData()==null){current.clear();return;}
        var members=fleet.getFleetData().getMembersListCopy();
        if(members==null){current.clear();return;}
        var seen=new HashSet<String>();
        for(var m:members){
            if(m==null||m.getId()==null)continue;
            var t=m.getRepairTracker();
            String key=m.getId();
            if(!seen.add(key)||t==null||m.getStatus()==null||m.getHullSpec()==null||m.getVariant()==null){
                current.remove(key);
                if(coop.presence.Flight.on()) coop.presence.Flight.log("CR","PIN_REMOVE","CHANGE","HOLD","DUPLICATE_OR_INCOMPLETE","",round,"",key,"member",coop.presence.Flight.ref(m),"tracker",coop.presence.Flight.ref(t));
                continue;
            }
            if(!fresh){
                var prior=current.get(key);
                if(prior!=null&&(prior.ship.get()!=m||!prior.fit.equals(fit(m))||!same(prior.cap,t.getMaxCR())))
                {
                    current.remove(key);
                    if(coop.presence.Flight.on()) coop.presence.Flight.log("CR","PIN_REMOVE","CHANGE","HOLD","OBJECT_FIT_CAP","",round,prior.actor,key,"member",coop.presence.Flight.ref(m),"tracker",coop.presence.Flight.ref(t));
                }
                continue;
            }
            Pin fixed=new Pin(round,s.localPlayerId(),new WeakReference<>(m),fit(m),
                    t.getBaseCR(),t.getCR(),t.getMaxCR(),m.getStatus().getHullFraction());
            current.put(key,fixed);
            if(coop.presence.Flight.on()) coop.presence.Flight.log("CR","PIN_OWNER","WRITE","INFO","ORIGINAL_SAMPLE","",round,fixed.actor,key,
                "member",coop.presence.Flight.ref(m),"tracker",coop.presence.Flight.ref(t),"fit",coop.presence.Flight.hash("fit",fixed.fit),"base",fixed.base,
                "effective",fixed.effective,"cap",fixed.cap,"hull",fixed.hull,"unit","CR");
        }
        current.keySet().retainAll(seen);
    }
    private static Pin pin(Map<String,String> r){
        var p=pins.getOrDefault(Global.getSector(),Map.of()).get(r.get("member"));
        if(p==null||!r.get("battle").equals(p.round)||!r.get("owner").equals(p.actor))return null;
        var fleet=Global.getSector().getPlayerFleet();
        if(fleet==null||fleet.getFleetData()==null)return null;
        var list=fleet.getFleetData().getMembersListCopy();
        if(list==null)return null;
        int count=0;
        for(var m:list)if(m!=null&&r.get("member").equals(m.getId())){
            if(p.ship.get()!=m||!p.fit.equals(fit(m))||!same(m.getRepairTracker().getMaxCR(),p.cap))return null;
            count++;
        }
        if(coop.presence.Flight.on()) coop.presence.Flight.log("CR","PIN_UNIQUE","CHANGE",count==1?"OK":"HOLD","MEMBER_COUNT",r.get("ledger"),r.get("battle"),r.get("owner"),r.get("member"),"expected",1,"actual",count);
        return count==1?p:null;
    }
    static String branch(String original,String host){
        return hash(List.of(data().get("coop.campaignId"),data().get("coop.seedString"),original,host));
    }
    static String origin(ObjectValue loss){
        return hash(List.of(loss.getString("payload"),loss.getString("permit"),loss.getString("producer"),
                loss.getString("authority"),loss.getString("ledger"),
                new ArrayList<>(new TreeSet<>(CoopRewardCampaignLedger.strings(loss.getJSONArray("players"))))));
    }
    private static String state(Map<String,String> r){return r.get("state");}
    private static void stage(Map<String,String> r,String state){
        var oldState=r.put("state",state); save(data(),r);
        if(coop.presence.Flight.on())coop.presence.Flight.log("CR","LEDGER_STATE","WRITE","HOLD".equals(state)?"HOLD":"OK","HOLD".equals(state)?coop.presence.Flight.code(r.get("reason")):state,r.get("ledger"),r.get("battle"),r.get("owner"),r.get("member"),"role",coop.presence.Flight.code(r.get("role")),"old",coop.presence.Flight.code(oldState),"to",state,"proof",coop.presence.Flight.code(r.get("verdict")),"tactical",coop.presence.Flight.number(r.get("tactical")),"before",coop.presence.Flight.number(r.get("before")),"after",coop.presence.Flight.number(r.get("after")),"actual",coop.presence.Flight.number(r.get("actual")),"target",coop.presence.Flight.number(r.get("target")),"observed",coop.presence.Flight.number(r.get("observed")),"receipt",r.containsKey("receipt"));
    }
    private static void hold(Map<String,String> r,String reason){
        r.put("reason",reason); stage(r,"HOLD");
    }
    // This opt-in marker is carried by the envelope only. A historical OUT/IN or
    // restoration from the delegated journal is never upgraded into a new CR item.
    ObjectValue envelope(String action,ObjectValue loss){
        var msg=new ObjectValue().put("action",action).put("loss",loss);
        if(active())for(var entry:rows(data()).entrySet()){
            var r=read(entry.getKey(),entry.getValue());
            if(loss.getString("ledger").equals(r.get("ledger"))&&origin(loss).equals(r.get("origin"))){
                msg.put("crSession",r.get("session")).put("crBranch",r.get("branch"));break;
            }
        }
        return msg;
    }
    boolean marked(ObjectValue msg,ObjectValue loss){
        if(!active()||!msg.has("crSession")||!msg.has("crBranch"))return false;
        String original=msg.getString("crSession");
        if(!branch(original,loss.getString("authority")).equals(msg.getString("crBranch")))return false;
        if(session.sessionId().equals(original))return true;
        // Replays from a new room can only query an already sealed, identical operation.
        for(var e:rows(data()).entrySet()){
            var row=read(e.getKey(),e.getValue());
            if(original.equals(row.get("session"))&&origin(loss).equals(row.get("origin")))return true;
        }
        return false;
    }
    void register(ObjectValue loss,String role){
        if(!active())return;
        String op=loss.getString("ledger"),actor=loss.getString("authority"),origin=origin(loss);
        var saved=rows(data());
        var members=new HashSet<String>();
        for(var entry:saved.entrySet()){
            var prev=read(entry.getKey(),entry.getValue());
            if(op.equals(prev.get("ledger"))){
                check(origin.equals(prev.get("origin"))&&role.equals(prev.get("role")));
                members.add(prev.get("member"));
            }
        }
        String survivors=new ObjectValue(loss.getString("payload")).getString("survivors");
        if(survivors.isEmpty())return;
        for(String line:survivors.split("\n")){
            var cells=coop.campaign.CoopDelimited.split(line);String member=cells.get(0);
            if(members.contains(member))continue;
            var r=new TreeMap<String,String>();
            for(String key:List.of("authority","producer","owner","permit","battle","ledger"))r.put(key,loss.getString(key));
            String dead=new ObjectValue(loss.getString("payload")).getString("destroyed");
            String first=(dead.isEmpty()?survivors:dead).split("\n",2)[0];
            r.put("witness",coop.campaign.CoopDelimited.split(first).get(0));
            r.put("origin",origin);r.put("campaign",(String)data().get("coop.campaignId"));r.put("role",role);
            r.put("session",session.sessionId());r.put("branch",branch(session.sessionId(),actor));
            r.put("encounter",hash(List.of(actor,r.get("permit"),r.get("battle"))));
            r.put("member",member);r.put("v","1");r.put("hull",cells.get(1));r.put("tactical",cells.get(2));
            if(role.equals("OWNER")){
                var p=pin(r);
                Seen witness=pending().get(List.of(op,member));
                boolean prior=Boolean.TRUE.equals(data().get("coop.appliedSharedLoss:"+op));
                if(p==null||prior&&(witness==null||witness.pin!=p||!loss.getString("payload").equals(witness.payload)
                        ||!witness.payload.equals(data().get("coop.confirmedHullLoss:"+op)))){
                    if(coop.presence.Flight.on())coop.presence.Flight.log("CR","PIN_MISSING","CHECK","HOLD",p==null?"ORIGINAL_PIN":"DIRECT_RECEIPT",op,r.get("battle"),r.get("owner"),member,"prior",prior);
                    trace(p==null?"unbound=ORIGINAL_PIN":"unbound=DIRECT_RECEIPT",r,true);
                    hold(r,"UNBOUND");continue;
                }
                var m=p.ship.get();var t=m.getRepairTracker();
                // Preserve the original short circuit. Never re-read a live value for a log.
                String difference=null;
                float base=Float.NaN,effective=Float.NaN,hull=Float.NaN;
                if(!same(p.base,p.effective))difference="PIN_BASE_EFFECTIVE";
                else if(!prior){
                    if(!same(base=t.getBaseCR(),p.base))difference="BASE";
                    else if(!same(effective=t.getCR(),p.effective))difference="EFFECTIVE";
                    else if(!same(p.hull,hull=m.getStatus().getHullFraction()))difference="HULL";
                }
                if(difference!=null){
                    hold(r,"BEFORE_CHANGED");
                    if(coop.presence.Flight.on())coop.presence.Flight.log("CR","PIN_COMPARE","CHECK","HOLD",difference,op,r.get("battle"),r.get("owner"),member,
                        "prior",prior,"member",coop.presence.Flight.ref(m),"tracker",coop.presence.Flight.ref(t),"expected",p.base,"base",base,"effective",effective,"hull",hull,
                        "baseCr",p.base,"effectiveCr",p.effective,"hp",p.hull,"unit","CR");
                    traceDifference(r,p,prior,difference,base,effective,hull);
                    continue;
                }
                r.put("fit",p.fit);r.put("initial",Float.toString(p.base));
                r.put("cap",Float.toString(p.cap));r.put("initialHull",Float.toString(p.hull));
            }
            stage(r,"WAIT");
            if(role.equals("OWNER"))pending().remove(List.of(op,member));
        }
    }
    private void traceDifference(Map<String,String> row,Pin pin,boolean prior,String first,
                                 float base,float effective,float hull){
        try {
            if(session.role()!=CoopConnectionRole.GUEST || !coop.util.CoopDebug.diagnosticsEnabled())return;
            // pin(row) already checked the owner, round and one unique, identical original.
            trace("beforeDifference first="+first+" prior="+prior+" sameRound=true sameOriginal=true"
                    +" pinBase="+pin.base+" pinEffective="+pin.effective+" pinHull="+pin.hull
                    +" liveBase="+("PIN_BASE_EFFECTIVE".equals(first)?"?":Float.toString(base))
                    +" liveEffective="+("EFFECTIVE".equals(first)||"HULL".equals(first)?Float.toString(effective):"?")
                    +" liveHull="+("HULL".equals(first)?Float.toString(hull):"?"),row,true);
        } catch(RuntimeException | LinkageError ignored){coop.presence.Flight.caught("CATCH_CR_LEDGER","EXISTING_HANDLER",ignored); }
    }
    private static float number(Map<String,String> r,String key){return Float.parseFloat(r.get(key));}
    private static boolean readback(Map<String,String> r,Pin p,float target){
        if(p==null||!p.fit.equals(r.get("fit"))||!same(p.base,number(r,"initial")))return false;
        var m=p.ship.get();var t=m.getRepairTracker();
        return same(checked(r,"OWNER_HULL",m.getStatus().getHullFraction()),number(r,"hull"))
                &&same(checked(r,"OWNER_BASE",t.getBaseCR()),target)
                &&same(checked(r,"OWNER_EFFECTIVE",t.getCR()),target)
                &&same(checked(r,"OWNER_CAP",t.getMaxCR()),number(r,"cap"))&&target<=p.cap+.00001f;
    }
    private static float checked(Map<String,String> r,String point,float value){
        if(coop.presence.Flight.on())coop.presence.Flight.log("CR",point,"READ","INFO","ORIGINAL_TERM",r.get("ledger"),r.get("battle"),r.get("owner"),r.get("member"),"actual",value,"evaluated",true);
        return value;
    }
    void delivered(ObjectValue loss){
        if(!active())return;
        String op=loss.getString("ledger");
        if(!loss.getString("payload").equals(data().get("coop.confirmedHullLoss:"+op))
                ||!Boolean.TRUE.equals(data().get("coop.appliedSharedLoss:"+op)))return;
        for(var entry:rows(data()).entrySet()){
            var r=read(entry.getKey(),entry.getValue());
            if(!op.equals(r.get("ledger"))||!"WAIT".equals(state(r))||!"OWNER".equals(r.get("role")))continue;
            check(origin(loss).equals(r.get("origin")));
            if(!readback(r,pin(r),number(r,"tactical"))){hold(r,"LOSS_READBACK");continue;}
            r.put("actual",r.get("tactical"));stage(r,"OBSERVED");
        }
    }
    private static String fee(Map<String,String> r){
        var facts=new TreeMap<String,String>();
        for(String k:FACTS)facts.put(k,Objects.requireNonNull(r.get(k)));
        return hash(List.of(id(r),r.get("origin"),facts));
    }
    static void nativeResult(CoopEncounterRecovery.Binding b,String owner,String member,String sourceMember,
            float tactical,float beforeBase,float beforeEffective,float afterBase,float afterEffective,String verdict){
        submit(b,owner,member,sourceMember,tactical,beforeBase,beforeEffective,afterBase,afterEffective,verdict,false);
    }
    static void recoverOrigin(CoopEncounterRecovery.Binding b,String owner,String member,String sourceMember,
            float tactical,float beforeBase,float beforeEffective,float afterBase,float afterEffective,String verdict){
        submit(b,owner,member,sourceMember,tactical,beforeBase,beforeEffective,afterBase,afterEffective,verdict,true);
    }
    private static void submit(CoopEncounterRecovery.Binding b,String owner,String member,String sourceMember,
            float tactical,float beforeBase,float beforeEffective,float afterBase,float afterEffective,String verdict,boolean recovery){
        check(b.sector==Global.getSector());
        // Experimental overlapping fees have no v1 representation.
        check(!"EXTENDED".equals(verdict));
        for(var entry:rows(data()).entrySet()){
            var r=read(entry.getKey(),entry.getValue());
            if(!b.current.id.equals(r.get("battle"))||!owner.equals(r.get("owner"))||!member.equals(r.get("member")))continue;
            check(b.local.equals(r.get("producer"))&&b.current.permit.equals(r.get("permit"))
                    &&b.authority.equals(r.get("authority"))&&b.sessionId.equals(r.get("session")));
            if("HOLD".equals(state(r))){
                if(!recovery){coop.presence.Flight.log("CR","NATIVE_ENTRY","CHECK","HOLD","EXISTING_HOLD",r.get("ledger"),b.current.id,owner,member);return;}
                check("MIRROR_ORIGIN".equals(r.get("reason")) && "MIRROR_ORIGIN".equals(r.get("verdict"))
                        && sourceMember.equals(r.get("source")) && !r.containsKey("fee")
                        && same(number(r,"before"),beforeBase) && same(number(r,"beforeCR"),beforeEffective)
                        && same(number(r,"after"),afterBase) && same(number(r,"afterCR"),afterEffective)
                        && branch(r.get("session"),b.authority).equals(r.get("branch")));
                r.remove("reason");
            }else if(recovery)check(r.containsKey("fee"));
            String prior=r.get("fee");
            r.put("source",Objects.toString(sourceMember,""));r.put("verdict",verdict);
            r.put("before",Float.toString(beforeBase));r.put("beforeCR",Float.toString(beforeEffective));
            r.put("after",Float.toString(afterBase));r.put("afterCR",Float.toString(afterEffective));
            if(prior!=null){check(prior.equals(fee(r)));
                coop.presence.Flight.log("CR","NATIVE_ENTRY","VERIFY","SKIP","FEE_ALREADY_SEEN",r.get("ledger"),b.current.id,owner,member);return;}
            if(!same(number(r,"tactical"),tactical)||!valid(r)){hold(r,verdict);return;}
            r.put("fee",fee(r));stage(r,"READY");return;
        }
        coop.presence.Flight.log("CR","NATIVE_ENTRY","CHECK","HOLD","NO_MATCHING_ROW","",b.current.id,owner,member);
        throw new IllegalStateException("战备凭据缺少原战损分项");
    }
    static void verifyComplete(Map<String,Object> store,Map<String,String> r){
        check(r.get("branch").equals(hash(List.of(store.get("coop.campaignId"),store.get("coop.seedString"),
                r.get("session"),r.get("authority")))));
        check(valid(r)&&fee(r).equals(r.get("fee"))&&receipt(r).equals(r.get("receipt")));
        if("OWNER".equals(r.get("role")))check(same(number(r,"observed"),target(r))
                &&same(number(r,"target"),target(r))&&same(number(r,"actual"),number(r,"tactical")));
    }
    private static boolean valid(Map<String,String> r){
        float a=number(r,"before"),z=number(r,"after"),t=number(r,"tactical");
        return !r.get("source").isBlank()&&a<=1&&z>=0&&z<=a&&same(a,number(r,"beforeCR"))
                &&same(z,number(r,"afterCR"))&&("EXACT".equals(r.get("verdict"))&&same(t,a)&&z<a
                        ||"ZERO".equals(r.get("verdict"))&&same(t,z));
    }
    private static float target(Map<String,String> r){
        return number(r,"tactical")-("ZERO".equals(r.get("verdict"))?0:number(r,"before")-number(r,"after"));
    }
    private static String receipt(Map<String,String> r){
        return hash(List.of(id(r),r.get("fee"),r.get("owner"),r.get("hull"),Float.toString(target(r))));
    }
    // Only the frame which performed the native call can create this fact. In
    // particular, a replay cannot turn a bare intent into a completed debit.
    private void witness(Map<String,String> r,Pin p,float target){
        if(pin(r)!=p||!readback(r,p,target)){hold(r,"UNCERTAIN_WRITE");return;}
        r.put("observed",Float.toString(p.ship.get().getRepairTracker().getBaseCR()));
        stage(r,"WITNESSED");
    }
    private void apply(Map<String,String> r){
        if("WRITING".equals(state(r))){hold(r,"MISSING_WRITE_FACT");return;}
        var p=pin(r);
        float finalCr=target(r);
        if(coop.presence.Flight.on()) coop.presence.Flight.log("CR","OWNER_TARGET","READ","INFO","ZERO".equals(r.get("verdict"))?"NO_ADDITION":"PENDING_WRITE",
                r.get("ledger"),r.get("battle"),r.get("owner"),r.get("member"),"tacticalCr",coop.presence.Flight.number(r.get("tactical")),
                "before",coop.presence.Flight.number(r.get("before")),"after",coop.presence.Flight.number(r.get("after")),"target",finalCr,"unit","CR");
        if("OBSERVED".equals(state(r))){
            if(!readback(r,p,number(r,"actual"))||!same(p.base,number(r,"before"))||finalCr<0){
                hold(r,"OWNER_CHANGED");return;
            }
            r.put("target",Float.toString(finalCr));
            stage(r,"WRITING");
            if(!"ZERO".equals(r.get("verdict"))){
                var m=p.ship.get();
                coop.debug.CoopOwnFleetProbe.noteSanctionedWrite(m,"approved CR settlement");
                try {
                    m.getRepairTracker().setCR(finalCr);
        if(coop.presence.Flight.on())coop.presence.Flight.log("CR","OWNER_SET","RETURN","INFO","READBACK_REQUIRED",r.get("ledger"),r.get("battle"),r.get("owner"),r.get("member"),"target",finalCr);
                } catch(RuntimeException|LinkageError failure) {coop.presence.Flight.caught("CATCH_CR_LEDGER","EXISTING_HANDLER",failure);
                    // A setter may throw after mutating the ship. Record the
                    // immediate readback only, and propagate the original failure.
                    try {witness(r,p,finalCr);}
                    catch(RuntimeException|LinkageError secondary){coop.presence.Flight.caught("CATCH_CR_LEDGER","EXISTING_HANDLER",secondary);failure.addSuppressed(secondary);}
                    throw failure;
                }
            }
            witness(r,p,finalCr);
        }
        if(!"WITNESSED".equals(state(r)))return;
        if(!same(number(r,"target"),finalCr)||!same(number(r,"observed"),finalCr)
                ||!readback(r,p,finalCr)){hold(r,"AFTER_CHANGED");return;}
        if(!"ZERO".equals(r.get("verdict")))p.ship.get().setStatUpdateNeeded(true);
        r.put("receipt",receipt(r));stage(r,"DONE");
        if(coop.presence.Flight.on())coop.presence.Flight.log("CR","OWNER_VERIFIED","READBACK","OK","EXACT_TARGET",r.get("ledger"),r.get("battle"),r.get("owner"),r.get("member"),
             "before",coop.presence.Flight.number(r.get("actual")),"after",coop.presence.Flight.number(r.get("observed")),
             "tacticalCr",coop.presence.Flight.number(r.get("tactical")),"target",finalCr,"unit","CR","receipt",true,"verified",true,"role",coop.presence.Flight.code(r.get("role")),"basis",coop.presence.Flight.code(r.get("verdict")));
        changed.run();
    }
    private boolean host(){return session.role()==CoopConnectionRole.HOST;}
    String lease(String peer){
        if(!session.handshakeValidated()||session.seedString()==null
                ||!session.seedString().equals(data().get("coop.seedString")))return null;
        if(!host())return Objects.equals(session.remotePlayerId(),peer)?session.peerSessionId():null;
        var v=session.peerRegistry().find(peer).orElse(null);
        return v!=null&&v.handshakeValidated()&&v.seedLocked()&&session.sessionId().equals(v.sessionId())
                ?session.peerRegistry().peerSessionId(peer):null;
    }
    private final Set<String> attempts=new HashSet<>();
    private void emit(String action,String peer,Map<String,String> r){
        var lease=lease(peer);
        if(lease==null||lease.isBlank())return;
        var msg=new ObjectValue().put("action",action).put("lease",lease).put("id",id(r))
                .put("fee",r.get("fee")).put("origin",r.get("origin"));
        if(action.equals("CR_ACK")||action.equals("CR_RECEIVED"))msg.put("receipt",r.get("receipt"));
        else for(String k:FACTS)msg.put(k,r.get(k));
        send.accept(host()?peer:"",msg);
        if(coop.presence.Flight.on())coop.presence.Flight.log("CR","CR_DISPATCH","CHANGE","INFO",action,r.get("ledger"),r.get("battle"),r.get("owner"),r.get("member"),"peer",coop.presence.Flight.hash("actor",peer),"receipt",r.containsKey("receipt"));
        if(attempts.size()<1024 && attempts.add(action+":"+id(r)+":"+lease))trace("sent="+action,r,true);
    }
    // An authenticated producer and a matching CLOSED loss do not establish deployment.
    // The host freezes one deployment witness per eligible seat, not one per hull.
    private boolean eligible(Map<String,String> r){
        if(r.get("producer").equals(r.get("authority")))return true;
        var permit=permits.permit(r.get("permit"));
        return permit!=null && r.get("battle").equals(permit.getString("battle"))
                && r.get("producer").equals(permit.getString("producer"))
                && r.get("authority").equals(permit.getString("authority"))
                && permit.getBoolean("participantsSealed") && permit.getBoolean("settlementReady")
                && permits.deployedForReadiness(r.get("permit"),r.get("owner"),r.get("witness"));
    }
    void tick(){
        if(!active())return;
        for(var entry:rows(data()).entrySet()){
            var r=read(entry.getKey(),entry.getValue());
            if(!"READY".equals(state(r)))continue;
            if(!valid(r)||!fee(r).equals(r.get("fee")))continue;
            if(host()&&session.localPlayerId().equals(r.get("authority"))&&eligible(r))emit("CR_STATE",r.get("owner"),r);
            else if(!host()&&session.localPlayerId().equals(r.get("producer"))
                    &&r.get("authority").equals(session.remotePlayerId()))emit("CR_OFFER",r.get("authority"),r);
        }
    }
    boolean handle(String action,ObjectValue msg,String sender){
        if(!action.startsWith("CR_"))return false;
        if(!active()||sender==null||!session.handshakeValidated()||msg.getString("lease").isBlank()
                ||!msg.getString("lease").equals(lease(sender)))return true;
        String key=msg.getString("id"),raw=rows(data()).get(key);
        if(raw==null){coop.presence.Flight.log("CR","CR_NO_ENTRY","CHANGE","HOLD","NOT_REGISTERED",key,"",sender,"");return true;} // Sender will retry after the original transfer.
        var r=read(key,raw);
        check(r.get("origin").equals(msg.getString("origin"))&&branch(r.get("session"),r.get("authority")).equals(r.get("branch")));
        if(attempts.size()<1024 && attempts.add("receive:"+action+":"+key+":"+msg.getString("lease")))trace("received="+action,r,true);
        if("EXTENDED".equals(r.get("verdict")))return true;
        String local=session.localPlayerId();
        if(host())check(local.equals(r.get("authority"))&&"HOST".equals(r.get("role")));
        else check(sender.equals(session.remotePlayerId())&&sender.equals(r.get("authority")));
        if(action.equals("CR_ACK")||action.equals("CR_RECEIVED")){
            check(host()?action.equals("CR_ACK")&&sender.equals(r.get("owner"))
                    :action.equals("CR_RECEIVED")&&local.equals(r.get("producer"))&&"PRODUCER".equals(r.get("role")));
            check(("READY".equals(state(r))||"DONE".equals(state(r)))&&msg.getString("fee").equals(r.get("fee"))
                    &&receipt(r).equals(msg.getString("receipt")));
            r.put("receipt",receipt(r));stage(r,"DONE");
            if(coop.presence.Flight.on())coop.presence.Flight.log("CR","CR_CONFIRM","WRITE","OK",action,r.get("ledger"),r.get("battle"),r.get("owner"),r.get("member"),"role",coop.presence.Flight.code(r.get("role")),"peer",coop.presence.Flight.hash("actor",sender),"ack",true);
            return true;
        }
        check(host()?action.equals("CR_OFFER")&&sender.equals(r.get("producer"))&&!r.get("permit").isBlank()
                :action.equals("CR_STATE")&&local.equals(r.get("owner"))&&"OWNER".equals(r.get("role")));
        if("HOLD".equals(state(r))||!host()&&"WAIT".equals(state(r))){
            if(coop.presence.Flight.on())coop.presence.Flight.log("CR","CR_VISIBILITY","CHANGE","HOLD","NOT_READY",r.get("ledger"),r.get("battle"),r.get("owner"),r.get("member"),"status",coop.presence.Flight.code(state(r)));return true;}
        for(String k:FACTS)r.put(k,msg.getString(k));
        check(valid(r)&&fee(r).equals(msg.getString("fee"))&&(!r.containsKey("fee")||fee(r).equals(r.get("fee"))));
        r.put("fee",fee(r));
        if("DONE".equals(state(r))){
            if(coop.presence.Flight.on())coop.presence.Flight.log("CR","CR_DUPLICATE","CHANGE","SKIP","PRIOR_COMPLETION",r.get("ledger"),r.get("battle"),r.get("owner"),r.get("member"));
            emit(host()?"CR_RECEIVED":"CR_ACK",sender,r);return true;
        }
        if(host()&&!eligible(r)){if(coop.presence.Flight.on())coop.presence.Flight.log("CR","CR_VISIBILITY","CHANGE","HOLD","NOT_ELIGIBLE",r.get("ledger"),r.get("battle"),r.get("owner"),r.get("member"));return true;}
        if(host()){stage(r,"READY");emit("CR_STATE",r.get("owner"),r);}
        else {
            check("OBSERVED".equals(state(r))||"WRITING".equals(state(r))||"WITNESSED".equals(state(r)));
            apply(r);
            if("DONE".equals(state(r)))emit("CR_ACK",sender,r);
        }
        return true;
    }
}
