package coop.career;

import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.handshake.CoopChecksum;
import java.util.*;
import java.util.function.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Ordered, observed changes to a single original surrendered patrol. Every retry verifies
 * the whole prefix as well as the still-untouched members, including the crew complement. */
final class PatrolDamageProgress {
    private PatrolDamageProgress() {}
    private enum Part { HULL, READINESS, DEPART }
    private record Edit(String id,Part part,float value) {}
    static boolean apply(Map<String,Object> save,String key,String version,NativeDiktatPatrolState baseline,
                         NativeDiktatBattleProof.Damage damage,BooleanSupplier owns,
                         Supplier<List<? extends FleetMemberAPI>> members,Consumer<FleetMemberAPI> remove) {
        if(version.isBlank()||!owns.getAsBoolean()||!baseline.roster().equals(baseline.ships().keySet()))return false;
        var edits=new ArrayList<Edit>();
        var expected=new TreeMap<>(baseline.ships());
        var all=new HashSet<>(damage.remaining().keySet());all.addAll(damage.lost());
        if(!all.equals(expected.keySet()))return false;
        for(var e:new TreeMap<>(damage.remaining()).entrySet()){
            String id=e.getKey();var start=expected.get(id);var end=e.getValue();
            if(start.integrity()!=end.hull())edits.add(new Edit(id,Part.HULL,end.hull()));
            if(start.readiness()!=end.readiness())edits.add(new Edit(id,Part.READINESS,end.readiness()));
        }
        for(String id:new TreeSet<>(damage.lost()))edits.add(new Edit(id,Part.DEPART,0));
        String fingerprint=CoopChecksum.sha256Text(json(List.of(key,version,baseline.wire(),damage.wire())));
        String first=fingerprint+"/0";
        Object raw=save.get(key);
        int completed=0;
        if(raw!=null){
            if(!(raw instanceof String state)||!state.startsWith(fingerprint+"/"))return false;
            try {completed=Integer.parseInt(state.substring(65));}catch(NumberFormatException invalid){return false;}
            if(completed<0||completed>edits.size()||!state.equals(fingerprint+"/"+completed))return false;
        }
        for(int i=0;i<completed;i++)advance(expected,edits.get(i));
        var actual=index(members.get());
        if(!matches(actual,expected))return false;
        if(raw==null&&save.putIfAbsent(key,first)!=null)return false;
        for(int i=completed;i<edits.size();i++){
            Edit edit=edits.get(i);
            var ship=actual.get(edit.id());
            if(!owns.getAsBoolean()||!expected.get(edit.id()).equals(NativeDiktatPatrolState.Ship.capture(ship)))return false;
            String prior=fingerprint+"/"+i,entered=prior+"/CALLING";
            if(!save.replace(key,prior,entered))return false;
            boolean returned=false;
            try{
                switch(edit.part()){
                    case HULL -> ship.getStatus().setHullFraction(edit.value());
                    case READINESS -> {
                        var repair=ship.getRepairTracker();
                        if(repair instanceof com.fs.starfarer.campaign.fleet.RepairTracker stock && stock.getCROverride()!=null)
                            stock.setCROverride(edit.value());
                        else repair.setCR(edit.value());
                    }
                    case DEPART -> remove.accept(ship);
                }
                returned=true;
            }catch(RuntimeException|LinkageError interrupted){ /* read the same fleet before yielding */ }
            if(!owns.getAsBoolean())return false;
            var old=expected.get(edit.id());
            advance(expected,edit);
            boolean unchanged,done;
            if(edit.part()==Part.DEPART){
                var now=index(members.get());done=matches(now,expected);
                expected.put(edit.id(),old);unchanged=matches(now,expected)&&now.get(edit.id())==ship;
                expected.remove(edit.id());
                if(done)actual=now;
            }else{
                var seen=NativeDiktatPatrolState.Ship.capture(ship);
                done=expected.get(edit.id()).equals(seen);unchanged=old.equals(seen);
            }
            if(!save.replace(key,entered,done?fingerprint+"/"+(i+1):unchanged?prior:prior+"/REVIEW"))return false;
            if(!returned||!done)return false;
        }
        return owns.getAsBoolean() && matches(index(members.get()),expected)
                && (fingerprint+"/"+edits.size()).equals(save.get(key));
    }
    private static Map<String,FleetMemberAPI> index(List<? extends FleetMemberAPI> members){
        var result=new HashMap<String,FleetMemberAPI>();
        for(var m:members)if(m==null||m.getId()==null||result.put(m.getId(),m)!=null)return Map.of();
        return result;
    }
    private static boolean matches(Map<String,FleetMemberAPI> observed,Map<String,NativeDiktatPatrolState.Ship> expected){
        if(!observed.keySet().equals(expected.keySet()))return false;
        for(var e:observed.entrySet())
            if(!NativeDiktatPatrolState.Ship.capture(e.getValue()).equals(expected.get(e.getKey())))return false;
        return true;
    }
    private static void advance(Map<String,NativeDiktatPatrolState.Ship> expected,Edit edit){
        var ship=expected.get(edit.id());
        if(edit.part()==Part.DEPART)expected.remove(edit.id());
        else expected.put(edit.id(),new NativeDiktatPatrolState.Ship(ship.hull(),
                edit.part()==Part.HULL?edit.value():ship.integrity(),
                edit.part()==Part.READINESS?edit.value():ship.readiness(),ship.crew(),ship.marines()));
    }
}
