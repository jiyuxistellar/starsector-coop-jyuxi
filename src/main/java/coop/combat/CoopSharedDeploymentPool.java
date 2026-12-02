package coop.combat;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.util.*;
/** One authority-owned 600 DP ledger per tactical battle. Packet gaps never refund ships. */
final class CoopSharedDeploymentPool {
 static final float CAPACITY=600;
 record Entry(float cost,boolean destroyed){}
 private String battle="";private long revision;private final Map<String,Entry> entries=new LinkedHashMap<>();
 void begin(String id){if(!battle.equals(id)){battle=id;entries.clear();revision=0;}}
 String battle(){return battle;}long revision(){return revision;}
 void charge(String id,float cost){if(id==null||id.isBlank()||!Float.isFinite(cost)||cost<0||cost>10000)throw new IllegalArgumentException("deployment cost");if(!entries.containsKey(id)){entries.put(id,new Entry(cost,false));revision++;}}
 void destroyed(String id){var e=entries.get(id);if(e!=null&&!e.destroyed()){entries.put(id,new Entry(e.cost(),true));revision++;}}
 boolean contains(String id){return entries.containsKey(id);}float remaining(){float spent=0;for(var e:entries.values())if(!e.destroyed())spent+=e.cost();return CAPACITY-spent;}
 Map<String,Entry> snapshot(){return Map.copyOf(entries);}
 void accept(String id,long seq,Map<String,Entry> state){if(!battle.equals(id)||seq<=revision)return;if(seq<0||state.size()>512)throw new IllegalArgumentException("deployment state");for(var e:state.entrySet()){CoopBattleEntityId.fromWireKey(e.getKey());if(!Float.isFinite(e.getValue().cost())||e.getValue().cost()<0||e.getValue().cost()>10000)throw new IllegalArgumentException("deployment state cost");}entries.clear();entries.putAll(state);revision=seq;}
 static FleetMemberAPI strongest(Collection<FleetMemberAPI> roster,java.util.function.Predicate<FleetMemberAPI> available,float remaining){
  if(remaining<0)return null;return roster.stream().filter(Objects::nonNull).filter(m->!m.isFighterWing()&&m.canBeDeployedForCombat()).filter(available).filter(m->Float.isFinite(m.getDeploymentPointsCost())&&m.getDeploymentPointsCost()>=0&&m.getDeploymentPointsCost()<=remaining+.001f).max(Comparator.comparingDouble(FleetMemberAPI::getDeploymentPointsCost).thenComparing(FleetMemberAPI::getId)).orElse(null);
 }
}
