package coop.combat;
import com.fs.starfarer.api.combat.*;
import java.util.*;
final class CoopCombatWeaponSlots {
 private record Entry(List<WeaponAPI> topology,Map<String,WeaponAPI> slots){}
 private final Map<ShipAPI,Entry> entries=new IdentityHashMap<>();
 Map<String,WeaponAPI> slots(ShipAPI ship){return slots(ship,ship.getAllWeapons());}
 Map<String,WeaponAPI> slots(ShipAPI ship,List<WeaponAPI> weapons){if(weapons==null)weapons=List.of();var old=entries.get(ship);boolean same=old!=null&&old.topology.size()==weapons.size();if(same)for(int i=0;i<weapons.size();i++)if(old.topology.get(i)!=weapons.get(i)){same=false;break;}if(same)return old.slots;var map=new HashMap<String,WeaponAPI>();for(var w:weapons)if(w!=null&&w.getSlot()!=null)map.putIfAbsent(w.getSlot().getId(),w);entries.put(ship,new Entry(new ArrayList<>(weapons),map));return map;}
 void forget(ShipAPI ship){entries.remove(ship);}
 void retain(Collection<ShipAPI> ships){if(ships==null){entries.clear();return;}var live=Collections.newSetFromMap(new IdentityHashMap<ShipAPI,Boolean>());live.addAll(ships);entries.keySet().removeIf(s->!live.contains(s));}
}
