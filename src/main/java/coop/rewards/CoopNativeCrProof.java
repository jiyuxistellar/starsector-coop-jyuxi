package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.*;
import coop.compat.CoopEncounterBattleIdentity;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.rewards.CoopEncounterRecovery.*;
import coop.util.CoopLog;
import java.lang.ref.WeakReference;
import java.util.*;

/**
 * Same-round, same-object native receipt. This class never writes readiness and never
 * replaces the tactical loss packet. The campaign ledger owns the durable receipt.
 */
final class CoopNativeCrProof {
    record Receipt(String owner,String member,String source,float tactical,float beforeBase,
                   float beforeEffective,float afterBase,float afterEffective,String verdict) {}
    private record Event(RepairTrackerAPI.CREvent ref,String text,float amount,String id) {}
    private record Sample(CampaignFleetAPI fleet, RepairTrackerAPI tracker, String engine, float base,
                          float effective,float cap,float cost,List<Event> events,String reason) {}
    private record Hull(Participant participant, float tactical, Sample sealed) {}
    private record Return(Sample sample, boolean retreat,float penalty,String reason) {}
    private final List<Hull> hulls=new ArrayList<>();
    private final Map<Hull,Return> before=new IdentityHashMap<>();
    private final WeakReference<BattleAPI> battle;
    private WeakReference<EngagementResultAPI> result;
    private WeakReference<EngagementResultForFleetAPI> side;
    private boolean conflicting,closed;
    private record Pending(Hull hull,Return first,Return last,boolean won) {}
    private final List<Pending> pending=new ArrayList<>();
    boolean pending(){return !pending.isEmpty();}

    CoopNativeCrProof(Binding b,BattleAPI battle) {
        this.battle=new WeakReference<>(CoopEncounterBattleIdentity.original(battle));
        if(coop.presence.Flight.on())coop.presence.Flight.log("CR","PROOF_SEAL","BEFORE","INFO","ROSTER","",b.current.id,"","","rows",b.current.participants.size());
        for(var p:b.current.participants.values()){
            if(p.loss || p.ambiguous){coop.presence.Flight.log("CR","SEAL_EXCLUDED","CHECK","SKIP",p.loss?"LOSS":"AMBIGUOUS","",p.round.id,p.owner,p.memberId);continue;}
            for(var outcome:b.current.outcomes)if(outcome.ownerPlayerId().equals(p.owner))
                for(var survivor:outcome.survivors())if(survivor.memberId().equals(p.memberId))
                    hulls.add(new Hull(p,survivor.cr(),read(b,battle,p,false)));
        }
    }

    private static Sample read(Binding b,BattleAPI battle,Participant p,boolean history){
        String engine="";
        try {
            FleetMemberAPI m=p.member;
            engine=Objects.toString(m.getId(),"");
            var source=battle.getSourceFleet(m);
            var tracker=m.getRepairTracker();
            if(coop.presence.Flight.on())coop.presence.Flight.log("CR","NATIVE_SOURCE",history?"RETURN":"SEAL",source==null?"HOLD":"INFO",source==null?"SOURCE_NULL":"PRESENT","",p.round.id,p.owner,p.memberId,"fleet",coop.presence.Flight.ref(source),"tracker",coop.presence.Flight.ref(tracker),"member",coop.presence.Flight.ref(m),"engine",coop.presence.Flight.hash("engine",engine));
        if(tracker==null)return unavailable(engine,"TRACKER_MISSING");
            String reason="";
            String detail=source==null?"SOURCE_NULL":source==b.fleet||source.isPlayerFleet()?"SOURCE_LOCAL":
                    source.getMemoryWithoutUpdate()==null||!source.getMemoryWithoutUpdate().getBoolean(CoopMirrorTags.PLAYER_MIRROR_TAG)
                    ?"MISSING_TAG":CoopGuestMirrorHandle.bindingStatus(p.owner,source);
            if("BOUND".equals(detail)&&!CoopGuestMirrorHandle.confirmsSource(p.owner,source,engine,p.memberId))
                detail="MEMBER_MAPPING";
            if(!"BOUND".equals(detail))reason="MIRROR_ORIGIN";
            else if(!onRoster(battle,source,m,engine))reason="MIRROR_ROSTER";
            if(!history)CoopCrTrace.sealed(p,source,tracker,detail);
            if(!history || !reason.isEmpty())note(p,history?"return":"seal",detail);
            if(m.isMothballed())reason="MOTHBALLED";
            var recent=history?tracker.getRecentEvents():null;
            var events=recent==null?null:recent.stream()
                    .map(e->new Event(e,e.getText(),e.getCrAmount(),e.id)).toList();
            float base=tracker.getBaseCR(),effective=tracker.getCR(),cap=tracker.getMaxCR(),cost=m.getDeployCost();
            CoopReturnAudit.sample(b,p,source,tracker,detail,reason,base,effective,events);
            if(!unit(base)||!unit(effective)||!unit(cap)||cap<=0||base>cap+EPS||!unit(cost))reason="INVALID_CR";
            else if(!same(base,effective))reason="EFFECTIVE_OVERRIDE";
            if(coop.presence.Flight.on())coop.presence.Flight.log("CR","CR_SAMPLE",history?"RETURN":"SEAL",reason.isEmpty()?"OK":"HOLD",reason.isEmpty()?"READABLE":reason,"",p.round.id,p.owner,p.memberId,"source",coop.presence.Flight.code(detail),"base",base,"effective",effective,"cap",cap,"cost",cost,"eventCount",events==null?null:events.size());
        return new Sample(source,tracker,engine,safe(base),safe(effective),cap,cost,events,reason);
        } catch(RuntimeException | LinkageError unavailable) {coop.presence.Flight.caught("CATCH_NATIVE_CR_PROOF","EXISTING_HANDLER",unavailable);
            CoopLog.warn(CoopNativeCrProof.class,"Quarantined unreadable native CR source",unavailable);
            return unavailable(engine,"SOURCE_UNREADABLE");
        }
    }
    private static void note(Participant p,String step,String detail){
        coop.presence.Flight.log("CR","PROOF_RESULT",step.equals("paired")?"PAIR":step.equals("retry")?"RETRY":"ORIGIN",("ZERO".equals(detail)||"EXACT".equals(detail)||"BOUND".equals(detail))?"OK":"HOLD",coop.presence.Flight.code(detail),"",p.round.id,p.owner,p.memberId);
        try{CoopLog.info(CoopNativeCrProof.class,"Coop CR sample="+step+" origin="+detail
                +" owner="+CoopCrGuard.hash(p.owner).substring(0,12)
                +" member="+CoopCrGuard.hash(p.memberId).substring(0,12)
                +" round="+CoopCrGuard.hash(p.round.id).substring(0,12));}
        catch(RuntimeException|LinkageError ignored){coop.presence.Flight.caught("CATCH_NATIVE_CR_PROOF","EXISTING_HANDLER",ignored);}
    }
    private static Sample unavailable(String engine,String reason){
        return new Sample(null,null,engine,-1,-1,-1,-1,null,reason);
    }
    private static final float EPS=.000002f;
    private static boolean unit(float f){return f>=0&&f<=1;}
    private static float safe(float f){return unit(f)?f:-1;}
    private static boolean same(float a,float b){return Math.abs(a-b)<=EPS;}

    private static boolean onRoster(BattleAPI battle,CampaignFleetAPI source,FleetMemberAPI member,String id){
        var roster=source.getFleetData();
        int local=matches(roster.getMembersListCopy(),member,id);
        if(local!=0)return local==1;
        // RC8 can temporarily move the live member into the combined player fleet.
        // The snapshot alone is not evidence of a survivor. Require both identities
        // as well as the live getSourceFleet and keyed mirror checks in read().
        var combined=battle.getPlayerCombined();
        return combined!=null && combined!=source && matches(roster.getSnapshot(),member,id)==1
                && matches(combined.getFleetData().getMembersListCopy(),member,id)==1;
    }

    // A different object with the same engine id, a duplicate or an unobservable list
    // cannot be treated as evidence for a native deployment.
    private static int matches(List<FleetMemberAPI> list,FleetMemberAPI member,String id){
        if(list==null)return -1;
        int n=0;
        for(var entry:list) {
            if(entry==member)n++;
            else if(entry==null || id.equals(entry.getId()))return -1;
        }
        return n;
    }
    private static Return returned(Binding b,BattleAPI battle,Hull hull,EngagementResultForFleetAPI side,boolean won){
        var p=hull.participant;
        var s=read(b,battle,p,true);
        if(!s.reason.isEmpty() && !"MIRROR_ORIGIN".equals(s.reason))return new Return(s,false,0,s.reason);
        try {
            boolean retreat=matches(side.getRetreated(),p.member,s.engine)==1;
            if(side.isWinner()!=won || side.getGoal()==null
                    || matches(side.getDeployed(),p.member,s.engine)!=(retreat?0:1)
                    || matches(side.getRetreated(),p.member,s.engine)!=(retreat?1:0)
                    || matches(side.getReserves(),p.member,s.engine)!=0
                    || matches(side.getDestroyed(),p.member,s.engine)!=0
                    || matches(side.getDisabled(),p.member,s.engine)!=0)
                return new Return(s,false,0,"NO_UNIQUE_DEPLOYMENT");
            float extra=retreat&&!won&&side.getGoal()!=FleetGoal.ESCAPE
                    ?s.cost*Global.getSettings().getFloat("crLossMultForRetreatInLoss"):0;
            return new Return(s,retreat,extra,Float.isFinite(extra)&&extra>=0?s.reason:"RETREAT_RULE");
        } catch(RuntimeException | LinkageError unavailable){coop.presence.Flight.caught("CATCH_NATIVE_CR_PROOF","EXISTING_HANDLER",unavailable);
            CoopLog.warn(CoopNativeCrProof.class,"Quarantined unreadable native CR return",unavailable);
            return new Return(s,false,0,"DEPLOYMENT_UNREADABLE");
        }
    }
    private static boolean sameSource(Sample x,Sample y){
        return x.fleet==y.fleet&&x.tracker==y.tracker&&x.engine.equals(y.engine)
                &&same(x.cap,y.cap)&&same(x.cost,y.cost);
    }
    /**
     * RC8 FleetEncounterContext.applyCREffect and applyExtendedCRLossIfNeeded. Only fresh
     * immutable event deltas can attest additional damage. Never infer them from a balance.
     */
    private static float charges(Return pre,Return post,float tactical){
        var a=pre.sample;
        float fixed=a.cost+pre.penalty;
        var prior=a.events;
        var now=post.sample.events;
        if(prior==null && now==null)return fixed;
        if(prior==null || now==null)return Float.NaN;
        var old=new IdentityHashMap<RepairTrackerAPI.CREvent,Event>();
        for(var e:prior)if(old.put(e.ref,e)!=null)return Float.NaN;
        var added=new HashSet<String>();
        float extra=0;
        for(var e:now){
            var saved=old.remove(e.ref);
            if(saved!=null) {
                if(!saved.equals(e))return Float.NaN;
                continue;
            }
            if(e.id!=null || e.text==null || !added.add(e.text) || !unit(-e.amount))return Float.NaN;
            switch(e.text) {
                case "deployed in combat" -> {if(!same(-e.amount,a.cost))return Float.NaN;}
                case "retreated from lost engagement" -> {if(!same(-e.amount,pre.penalty))return Float.NaN;}
                case "hull damage sustained","weapon and engine damage sustained","missile weapons used in combat" ->
                        extra-=e.amount;
                case "extended deployment" -> {
                    // RC8 applies the deployment cost, then brings CR down to
                    // tactical - cost. The owner's loss already includes this part.
                    if(!added.contains("deployed in combat") || !(tactical<a.base)
                            || !same(-e.amount,a.base-tactical) || extra!=0
                            || added.contains("retreated from lost engagement"))return Float.NaN;
                    extra-=e.amount;
                }
                default -> {return Float.NaN;}
            }
        }
        if(!old.isEmpty() || a.cost>0&&!added.contains("deployed in combat")
                || pre.penalty>0&&!added.contains("retreated from lost engagement"))return Float.NaN;
        return fixed+extra;
    }
    private static String verdict(Binding b,Hull h,Return pre,Return post){
        var p=h.participant;
        if(p.round!=b.current || !b.current.eligible().contains(p.owner)
                || (!b.host && b.current.permit.isBlank()))return "UNAUTHORIZED_ROUND";
        var seal=h.sealed;var a=pre.sample;var z=post.sample;
        if(!seal.reason.isEmpty())return seal.reason;
        if(!pre.reason.isEmpty())return pre.reason;
        if(!post.reason.isEmpty())return post.reason;
        if(!sameSource(seal,a)||!sameSource(a,z))return "SOURCE_CHANGED";
        if(coop.presence.Flight.on())coop.presence.Flight.log("CR","CR_BEFORE_COMPARE","CHECK",same(seal.base,a.base)?"OK":"HOLD","ORIGINAL_SAMPLES","",h.participant.round.id,h.participant.owner,h.participant.memberId,"before",seal.base,"after",a.base,"tacticalCr",h.tactical,"unit","CR","sameSource",true);
        if(!same(seal.base,a.base))return "BEFORE_CHANGED";
        if(pre.retreat!=post.retreat || !same(pre.penalty,post.penalty))return "DEPLOYMENT_CHANGED";
        float charge=charges(pre,post,h.tactical);
        if(coop.presence.Flight.on())coop.presence.Flight.log("CR","CHARGE_CHECK","CHECK","INFO","NOT_OWNER_DEBIT","",h.participant.round.id,h.participant.owner,h.participant.memberId,"before",a.base,"after",z.base,"charge",charge,"unit","CR","retreated",pre.retreat,"debit","UNKNOWN");
        if(!same(Math.max(0,a.base-charge),z.base))return "FEE_UNPROVEN";
        if(same(h.tactical,z.base))return "ZERO";
        if(!same(h.tactical,a.base) || z.base>=a.base){
            if(h.tactical>z.base && h.tactical<a.base && a.events!=null && z.events!=null
                    && z.events.stream().anyMatch(e->"extended deployment".equals(e.text)
                    && a.events.stream().noneMatch(old->old.ref==e.ref)))note(p,"overlap","EXTENDED_DEPLOYMENT");
            return "TACTICAL_OVERLAP";
        }
        return "EXACT";
    }

    List<Receipt> measure(Binding b,EngagementResultAPI callback,boolean after,boolean aborted){
        if(closed || hulls.isEmpty() || b.current.crProof!=this || battle.get()==null
                || CoopEncounterBattleIdentity.original(callback.getBattle())!=battle.get())return List.of();
        boolean won=callback.didPlayerWin();
        var returned=won?callback.getWinnerResult():callback.getLoserResult();
        // The same encounter may have a paid child round. A stale native callback
        // cannot close its receipt or replace its saved pre-state.
        for(var prior:b.rounds.values())if(prior!=b.current){
            var proof=prior.crProof;
            if(returned!=null && prior.returnSource!=null && prior.returnSource.get()==returned
                    || proof!=null && proof.result!=null && (proof.result.get()==callback
                    || returned!=null && proof.side.get()==returned))return List.of();
        }
        if(!after){
            if(result!=null){conflicting=true;return List.of();}
            result=new WeakReference<>(callback);
            side=new WeakReference<>(returned);
            if(returned==null || b.current.returnSource!=null&&b.current.returnSource.get()!=returned)conflicting=true;
            if(!conflicting)for(var h:hulls)before.put(h,returned(b,battle.get(),h,returned,won));
            return List.of();
        }
        closed=true;
        var rows=new ArrayList<Receipt>();
        for(var h:hulls){
            var a=before.get(h);
            var z=returned==null?null:returned(b,battle.get(),h,returned,won);
            String verdict=aborted?"CALLBACK_ABORTED":
                    conflicting||result==null||result.get()!=callback||side.get()!=returned||a==null||z==null?
                            "CALLBACK_PAIR":verdict(b,h,a,z);
            note(h.participant,"paired",verdict);
        if(coop.presence.Flight.on())coop.presence.Flight.log("CR","CALLBACK_RESULT","AFTER",("EXACT".equals(verdict)||"ZERO".equals(verdict))?"OK":"HOLD",coop.presence.Flight.code(verdict),"",h.participant.round.id,h.participant.owner,h.participant.memberId,"tactical",h.tactical,"before",a==null?null:a.sample.base,"after",z==null?null:z.sample.base,"retreat",a==null?null:a.retreat,"penalty",a==null?null:a.penalty,"withdrawn",aborted,"conflict",conflicting);
            if("MIRROR_ORIGIN".equals(verdict) && a!=null && z!=null
                    && h.sealed.reason.isEmpty() && a.reason.isEmpty() && sameSource(h.sealed,a.sample)
                    && (z.sample.fleet==null || z.sample.fleet==a.sample.fleet &&
                        "UNPUBLISHED".equals(CoopGuestMirrorHandle.bindingStatus(h.participant.owner,z.sample.fleet)))
                    && z.sample.tracker==a.sample.tracker && z.sample.engine.equals(a.sample.engine)
                    && z.retreat==a.retreat && same(z.penalty,a.penalty))
                {pending.add(new Pending(h,a,z,won));
                    coop.presence.Flight.log("CR","PENDING_ORIGIN","WRITE","HOLD","MIRROR_ORIGIN","",h.participant.round.id,h.participant.owner,h.participant.memberId,"pending",true);}
            rows.add(new Receipt(h.participant.owner,h.participant.memberId,h.sealed.engine,h.tactical,
                    a==null?-1:a.sample.base,a==null?-1:a.sample.effective,
                    z==null?-1:z.sample.base,z==null?-1:z.sample.effective,verdict));
        }
        before.clear();
        hulls.clear();
        return List.copyOf(rows);
    }

    // Missing post-callback routing can be rechecked. Never take a new balance
    // as evidence of a past debit. Both original readings must already exist.
    void retry(Binding b){
        var original=battle.get();
        var returned=side==null?null:side.get();
        if(original==null || returned==null || b.current.crProof!=this){pending.clear();return;}
        for(var it=pending.iterator();it.hasNext();){
            var gap=it.next();
            var h=gap.hull;
            var p=h.participant;
            var m=p.member;
            var source=original.getSourceFleet(m);
            var expected=gap.first.sample.fleet;
            var status=CoopGuestMirrorHandle.bindingStatus(p.owner,expected);
        if(coop.presence.Flight.on())coop.presence.Flight.log("CR","RETRY_ORIGIN","CHANGE","INFO","PRECHECK","",p.round.id,p.owner,p.memberId,"source",coop.presence.Flight.ref(source),"prior",coop.presence.Flight.ref(expected),"status",coop.presence.Flight.code(status),"sameSource",source==expected);
            if(source!=null&&source!=expected || status.equals("OTHER_FLEET")){
                note(p,"retry","SOURCE_CHANGED");it.remove();continue;
            }
            if(source==null || status.equals("UNPUBLISHED"))continue;
            if(p.round!=b.current || p.ambiguous || p.loss){it.remove();continue;}
            var now=returned(b,original,h,returned,gap.won);
            var last=gap.last.sample;
            var next=now.sample;
            String result=verdict(b,h,gap.first,now);
            if(next.tracker!=last.tracker || !next.engine.equals(last.engine)
                    || !same(next.base,last.base) || !same(next.effective,last.effective)
                    || !same(next.cap,last.cap) || !same(next.cost,last.cost)
                    || !Objects.equals(next.events,last.events) || !Set.of("ZERO","EXACT").contains(result)){
                note(p,"retry","PROOF_CHANGED");it.remove();continue;
            }
            var pre=gap.first.sample;
            CoopCrLedger.recoverOrigin(b,p.owner,p.memberId,h.sealed.engine,h.tactical,
                    pre.base,pre.effective,last.base,last.effective,result);
            note(p,"retry",result);it.remove();
        }
    }
}
