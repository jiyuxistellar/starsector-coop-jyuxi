package coop.rewards;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.*;
import coop.combat.CoopBattleEntityId;
import coop.compat.CoopEncounterBattleIdentity;
import coop.rewards.CoopEncounterRecovery.*;
import coop.util.CoopLog;
import java.lang.ref.WeakReference;
import java.util.*;

/** Bounded local observations. Never used as recovery data or returned to a caller. */
final class CoopCrTrace {
    static boolean enabled() {
        return CoopCrObservation.active()!=null;
    }
    private static String tag(String value) { return CoopCrGuard.hash(value).substring(0,12); }
    static void log(String line) {
        try { CoopLog.info(CoopCrTrace.class,"Coop CR trace "+line); }
        catch (RuntimeException | LinkageError ignored) { }
    }
    private static String same(Object a,Object b) { return a==null||b==null?"?":String.valueOf(a==b); }
    private record Origin(WeakReference<FleetMemberAPI> member,WeakReference<CampaignFleetAPI> fleet,
                          WeakReference<RepairTrackerAPI> tracker) {}
    private final Map<String,Origin> entries=new HashMap<>();
    private final Map<Participant,Origin> seals=new IdentityHashMap<>();
    private int lines;
    final CoopCrInputTrace input;
    CoopCrTrace(boolean pair){input=pair?new CoopCrInputTrace():null;}

    static void placement(CoopEncounterRecovery recovery,BattleAPI battle,String round,String key,
                          String path,FleetMemberAPI resolved,ShipAPI body) {
        try {
            var active=CoopCrObservation.active();
            if (active==null) return;
            boolean start="input-resolved".equals(path);
            boolean preview=start || "input-pre-spawn".equals(path);
            if (preview && (active.input==null || !active.input.begin(start))) return;
            String route=switch(path){case "input","manifest","reuse" -> path; default -> "unknown";};
            if (preview && (battle==null || !CoopCrObservation.owns(active,CoopEncounterBattleIdentity.original(battle)))) return;
            if (battle==null) { log("stage="+route+" round="+tag(round)+" battle=ABSENT source=?"); return; }
            var b=recovery.get(battle);
            if (b==null || !b.current.id.equals(round) || b.current.outcomes!=null) {
                if (!preview) log("stage="+route+" round="+tag(round)+" battle=UNBOUND source=?");
                return;
            }
            var id=CoopBattleEntityId.fromWireKey(key);
            if (!b.current.players.contains(id.playerId()) || b.local.equals(id.playerId())) return;
            String original=id.localEntityId();
            if (original.startsWith("fleet-member:")) original=original.substring("fleet-member:".length());
            var trace=b.current.trace;
            if (trace==null || trace!=active) return;
            if (preview) {
                trace.input.observe(start,battle,key,id.playerId(),original,resolved);
                return;
            }
            if (trace.lines++>=192) return;
            try {
                var actual=body.getFleetMember();
                trace.origin(battle,b.current,id.playerId(),original,key,actual,route,resolved);
            } finally {
                // Even an unreadable first ship must not be silently replaced by a later ship.
                if (trace.input!=null && "input".equals(route)) trace.input.finish();
            }
        } catch (RuntimeException | LinkageError unavailable) { log("stage=placement status=UNREADABLE"); }
    }

    static void registered(BattleAPI battle,Participant p,String key) {
        try {
            var t=p.round.trace;
            if (t!=null && t.lines++<192) t.origin(battle,p.round,p.owner,p.memberId,key,p.member,"registered",null);
        } catch (RuntimeException | LinkageError unavailable) { log("stage=registered status=UNREADABLE"); }
    }

    private void origin(BattleAPI battle,Round round,String owner,String original,String key,
                        FleetMemberAPI member,String stage,FleetMemberAPI resolved) {
        var prior=entries.get(key);
        CampaignFleetAPI source=null;
        RepairTrackerAPI tracker=null;
        String state="NO_MEMBER",tracking="?";
        if (member!=null) {
            try { source=battle.getSourceFleet(member); state=source==null?"NULL":"PRESENT"; }
            catch (RuntimeException | LinkageError ignored) { state="UNREADABLE"; }
            try { tracker=member.getRepairTracker(); tracking=tracker==null?"NULL":"PRESENT"; }
            catch (RuntimeException | LinkageError ignored) { tracking="UNREADABLE"; }
        }
        if (prior==null) entries.put(key,new Origin(new WeakReference<>(member),new WeakReference<>(source),new WeakReference<>(tracker)));
        String labels=" round="+tag(round.id)+" owner="+tag(owner)+" member="+tag(original);
        String details=input!=null && "input".equals(stage)
                ?input.placed(this,battle,labels,key,owner,original,resolved,member,source,tracker,state):"";
        log("stage="+stage+labels+" battle=BOUND resolvedSame="+same(resolved,member)+" source="+state+" tracker="+tracking
                +compare(prior,member,source,tracker)+details);
    }
    private static String compare(Origin prior,FleetMemberAPI member,Object source,Object tracker) {
        if (prior==null) return " entryMember=? entrySource=? entryTracker=?";
        return " entryMember="+same(prior.member.get(),member)+" entrySource="+same(prior.fleet.get(),source)
                +" entryTracker="+same(prior.tracker.get(),tracker);
    }
    static void sealed(Participant p,CampaignFleetAPI source,RepairTrackerAPI tracker,String origin) {
        try {
            var t=p.round.trace;
            if(t==null || t.lines++>=384)return;
            t.seals.putIfAbsent(p,new Origin(new WeakReference<>(p.member),new WeakReference<>(source),new WeakReference<>(tracker)));
            for(var e:p.round.participants.entrySet())if(e.getValue()==p) {
                log("stage=seal round="+tag(p.round.id)+" owner="+tag(p.owner)+" member="+tag(p.memberId)
                        +" source="+origin+compare(t.entries.get(e.getKey()),p.member,source,tracker));
                break;
            }
        } catch (RuntimeException | LinkageError ignored) { }
    }

    // Lives only within the wrapper's current callback, including nested callbacks.
    static final class Window {
        private final Map<Participant,Point> before=new IdentityHashMap<>();
        private Object firstSide;
        private Round firstRound;
        private record Point(Object source,Object tracker,IdentityHashMap<RepairTrackerAPI.CREvent,String> events) {}
        private static String category(String text) {
            if (text==null) return "OTHER";
            return switch(text) {
                case "deployed in combat" -> "DEPLOY";
                case "retreated from lost engagement" -> "RETREAT";
                case "hull damage sustained" -> "HULL";
                case "weapon and engine damage sustained" -> "EQUIPMENT";
                case "missile weapons used in combat" -> "MISSILE";
                case "extended deployment" -> "EXTENDED";
                default -> "OTHER";
            };
        }
        private static String count(List<FleetMemberAPI> list,FleetMemberAPI member) {
            if (list==null || list.size()>512) return "?";
            int n=0;
            for(var m:list) if(m==member)n++;
            return n+"/"+list.size();
        }
        void observe(long cb,CoopEncounterRecovery recovery,BattleAPI dialog,BattleAPI resultBattle,
                     Binding resultBinding,EngagementResultAPI result,String stage) {
            String prefix="cb="+cb+" stage="+stage;
            try {
                var battle=CoopEncounterBattleIdentity.original(dialog);
                var observed=CoopEncounterBattleIdentity.original(resultBattle);
                String state=observed==null?"ABSENT":battle==null?"NO_CONTEXT":observed!=battle?"DIFFERENT":
                        resultBinding==null?"UNBOUND":"BOUND";
                var b=battle==null?null:recovery.get(battle);
                log(prefix+" resultBattle="+state+" contextBound="+(b!=null));
                if(b==null || observed!=null && (battle!=observed || b!=resultBinding) || stage.equals("aborted"))return;
                var round=b.current;
                if(round.trace==null || round.trace!=CoopCrObservation.active())return;
                var side=result.didPlayerWin()?result.getWinnerResult():result.getLoserResult();
                var returned=round.returnSource==null?null:round.returnSource.get();
                boolean pre=stage.equals("before");
                if(pre) { firstSide=side; firstRound=round; }
                prefix+=" round="+tag(round.id);
                log(prefix+" returnedSide="+same(returned,side)+" sameSide="+same(firstSide,side)
                        +" sameRound="+same(firstRound,round));
                if(side==null || returned!=side || firstRound!=round || firstSide!=side || round.outcomes==null)return;
                var deployed=side.getDeployed();var retreated=side.getRetreated();var reserve=side.getReserves();
                var destroyed=side.getDestroyed();var disabled=side.getDisabled();
                int n=0;
                for(var p:round.participants.values()){
                    if(++n>64){log(prefix+" truncated=true");break;}
                    if(p.ambiguous || p.loss || p.round!=round)continue;
                    var m=p.member;
                    String line=prefix+" owner="+tag(p.owner)+" member="+tag(p.memberId)
                            +" basis="+(observed==null?"DIALOG_ONLY":"RESULT");
                    try {
                        line+=" deployed="+count(deployed,m)+" retreated="+count(retreated,m)
                                +" reserve="+count(reserve,m)+" destroyed="+count(destroyed,m)+" disabled="+count(disabled,m);
                        var source=battle.getSourceFleet(m);
                        var tracker=m.getRepairTracker();
                        var prior=before.get(p);
                        Origin seal=round.trace==null?null:round.trace.seals.get(p);
                        if(seal!=null)line+=" sealMember="+same(seal.member.get(),m)
                                +" sealSource="+same(seal.fleet.get(),source)+" sealTracker="+same(seal.tracker.get(),tracker);
                        line+=" source="+(source==null?"NULL":"PRESENT")+" tracker="+(tracker==null?"NULL":"PRESENT")
                                +" priorMember="+(prior!=null)+" sameSource="+(prior==null?"?":same(prior.source,source))
                                +" sameTracker="+(prior==null?"?":same(prior.tracker,tracker));
                        if(tracker==null){log(line+" events=?");continue;}
                        line+=" base="+tracker.getBaseCR()+" effective="+tracker.getCR();
                        var recent=tracker.getRecentEvents();
                        var events=new IdentityHashMap<RepairTrackerAPI.CREvent,String>();
                        boolean complete=recent!=null && recent.size()<=64;
                        if(complete)for(var e:recent)
                            if(e==null || events.put(e,category(e.getText()))!=null){complete=false;break;}
                        if(pre)before.put(p,new Point(source,tracker,complete?events:null));
                        var types=new TreeMap<String,Integer>();
                        if(complete)for(var type:events.values())types.merge(type,1,Integer::sum);
                        line+=" events="+(complete?types:"?");
                        if(complete && prior!=null && prior.events!=null && prior.tracker==tracker){
                            var added=new TreeMap<String,Integer>();
                            var amounts=new TreeMap<String,Double>();
                            for(var e:events.entrySet())if(!prior.events.containsKey(e.getKey())){
                                added.merge(e.getValue(),1,Integer::sum);
                                amounts.merge(e.getValue(),(double)e.getKey().getCrAmount(),Double::sum);
                            }
                            int removed=0;
                            for(var e:prior.events.keySet())if(!events.containsKey(e))removed++;
                            line+=" added="+added+" addedCR="+amounts+" removed="+removed;
                        }else line+=" added=?";
                        log(line);
                    }catch(RuntimeException | LinkageError ignored){log(line+" status=UNREADABLE");}
                }
            } catch(RuntimeException | LinkageError ignored){log(prefix+" status=UNREADABLE");}
        }
    }
}
