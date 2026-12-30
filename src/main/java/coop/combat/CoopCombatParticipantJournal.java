package coop.combat;

import com.fs.starfarer.api.combat.ShipAPI;
import java.util.*;
import java.util.function.Function;

/** Authority-only record of ships actually deployed, retained across CombatEngine disposal. */
final class CoopCombatParticipantJournal {
    private final Set<String> conflicts=new HashSet<>();
    private final Map<String,ShipAPI> ships=new LinkedHashMap<>();
    ShipAPI recorded(String key){return conflicts.contains(key)?null:ships.get(key);}
    boolean has(String entity){return ships.containsKey(entity);}
    boolean witnessed(String entity, ShipAPI ship) { return ships.get(entity) == ship; }

    void observe(List<ShipAPI> current,Function<ShipAPI,String> mapper) {
        observe(current,mapper,null);
    }
    void observe(List<ShipAPI> current,Function<ShipAPI,String> mapper,java.util.function.BiConsumer<String,ShipAPI> firstObservation) {
        if(current==null)return;
        for(ShipAPI ship:current) {
            if(ship==null || ship.isShuttlePod() || ship.isFighter() || ship.isDrone()
                    || ship.isStationModule() || ship.getParentStation()!=null)continue;
            String id=mapper.apply(ship);if(id==null || id.isBlank())continue;
            CoopBattleEntityId.fromWireKey(id);
            var previous=ships.get(id);
        if(coop.presence.Flight.on() && previous!=ship)coop.presence.Flight.log("BATTLE","TACTICAL_BODY","READ","INFO",previous==null?"FIRST":"REPLACED",id,"","","","old",coop.presence.Flight.ref(previous),"body",coop.presence.Flight.ref(ship));
            if(previous==ship)continue;
            if(previous!=null) {
                // RC8 may keep a second wrapper after flagship disposal. Do not
                // let a later wrapper resurrect a witnessed wreck or displace
                // the first live body merely by list order.
                if(previous.getFleetMember()!=ship.getFleetMember()){
                    if(conflicts.add(id) && firstObservation!=null)firstObservation.accept(id,ship);
                    continue;
                }
                if(previous.isHulk() || previous.getHitpoints()<=0
                        || (!ship.isHulk() && ship.getHitpoints()>0))continue;
            }else if(ships.size()>=256)throw new IllegalStateException("participant journal capacity");
            if(firstObservation!=null)firstObservation.accept(id,ship);
            ships.put(id,ship);
        if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","TACTICAL_ENTRY","WRITE","OK","DEPLOYED",id,"","","","body",coop.presence.Flight.ref(ship));
        }
    }
    List<CoopAllyBattleOutcome> finish() {
        if(!conflicts.isEmpty())throw new IllegalStateException("ambiguous deployed member identity");
        Map<String,List<String>> losses=new LinkedHashMap<>();
        Map<String,List<CoopAllyBattleOutcome.Survivor>> survivors=new LinkedHashMap<>();
        for(var entry:ships.entrySet()) {
            var id=CoopBattleEntityId.fromWireKey(entry.getKey());
            String member=id.localEntityId().replaceFirst("^fleet-member:","");
            var ship=entry.getValue();
            losses.computeIfAbsent(id.playerId(),k->new ArrayList<>());
            survivors.computeIfAbsent(id.playerId(),k->new ArrayList<>());
            // Missing from a later roster is never itself evidence of destruction (retreat exists).
            if(ship.isHulk() || ship.getHitpoints()<=0f)losses.get(id.playerId()).add(member);
            else {
                float max=ship.getMaxHitpoints();float hp=ship.getHitpoints();float cr=ship.getCurrentCR();
        coop.presence.Flight.log("CR","TACTICAL_END","READ","INFO","SURVIVOR",entry.getKey(),"",id.playerId(),member,"hp",hp,"max",max,"tactical",cr);
                if(!Float.isFinite(max) || max<=0 || !Float.isFinite(hp) || !Float.isFinite(cr))
                    throw new IllegalStateException("unreadable authority participant result");
                survivors.get(id.playerId()).add(new CoopAllyBattleOutcome.Survivor(member,hp/max,cr));
            }
        }
        List<CoopAllyBattleOutcome> results=new ArrayList<>();
        for(String owner:losses.keySet())results.add(new CoopAllyBattleOutcome(owner,losses.get(owner),survivors.get(owner)));
        return results;
    }
    void clear(){ships.clear();conflicts.clear();}
}
