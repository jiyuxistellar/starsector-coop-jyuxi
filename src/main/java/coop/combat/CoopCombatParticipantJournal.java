package coop.combat;

import com.fs.starfarer.api.combat.ShipAPI;
import java.util.*;
import java.util.function.Function;

/** Authority-only record of ships actually deployed, retained across CombatEngine disposal. */
final class CoopCombatParticipantJournal {
    private final Map<String,ShipAPI> ships=new LinkedHashMap<>();
    boolean witnessed(String entity, ShipAPI ship) { return ships.get(entity) == ship; }

    void observe(List<ShipAPI> current,Function<ShipAPI,String> mapper) {
        observe(current,mapper,null);
    }
    void observe(List<ShipAPI> current,Function<ShipAPI,String> mapper,java.util.function.BiConsumer<String,ShipAPI> firstObservation) {
        if(current==null)return;
        for(ShipAPI ship:current) {
            if(ship==null)continue;
            String id=mapper.apply(ship);if(id==null || id.isBlank())continue;
            CoopBattleEntityId.fromWireKey(id);
            if(ships.size()<256 || ships.containsKey(id)){var previous=ships.get(id);if(previous!=ship){if(firstObservation!=null)firstObservation.accept(id,ship);ships.put(id,ship);}}
        }
    }
    List<CoopAllyBattleOutcome> finish() {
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
                if(!Float.isFinite(max) || max<=0 || !Float.isFinite(hp) || !Float.isFinite(cr))
                    throw new IllegalStateException("unreadable authority participant result");
                survivors.get(id.playerId()).add(new CoopAllyBattleOutcome.Survivor(member,hp/max,cr));
            }
        }
        List<CoopAllyBattleOutcome> results=new ArrayList<>();
        for(String owner:losses.keySet())results.add(new CoopAllyBattleOutcome(owner,losses.get(owner),survivors.get(owner)));
        return results;
    }
    void clear(){ships.clear();}
}
