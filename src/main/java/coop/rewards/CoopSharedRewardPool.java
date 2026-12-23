package coop.rewards;
import coop.net.CoopNetStartupConfig;
import java.util.*;
import java.util.function.IntUnaryOperator;
/** One host-resolved pool. Claims are sealed per participant; random values never come from peers. */
public final class CoopSharedRewardPool {
 public record Award(String itemId,String winner,Map<String,Integer> rolls){public Award{rolls=Collections.unmodifiableMap(new LinkedHashMap<>(rolls));}}
 private final Set<String> participants,items;
 private final Map<String,Set<String>> claims=new LinkedHashMap<>();
 private List<Award> awards;
 public CoopSharedRewardPool(Collection<String> players,Collection<String> items){
  this.participants=Set.copyOf(players);this.items=Set.copyOf(items);
  if(participants.isEmpty()||participants.size()!=players.size()||participants.stream().anyMatch(String::isBlank)||participants.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS||this.items.size()>256)throw new IllegalArgumentException("pool bounds");
 }
 public boolean submit(String player,Set<String> wanted){
  if(!participants.contains(player)||!items.containsAll(wanted))throw new IllegalArgumentException("invalid reward claim");
  Set<String> copy=Set.copyOf(wanted),prior=claims.get(player);
  if(prior!=null){if(!prior.equals(copy))throw new IllegalStateException("claim already sealed");return false;}
  if(awards!=null)throw new IllegalStateException("pool resolved");claims.put(player,copy);return true;
 }
 public boolean ready(){return claims.keySet().containsAll(participants);}
 public List<Award> resolve(IntUnaryOperator random){
  if(awards!=null)return awards;if(!ready())throw new IllegalStateException("waiting for players");
  List<Award> result=new ArrayList<>();
  for(String item:new TreeSet<>(items)){
   List<String> contenders=new ArrayList<>();for(String p:new TreeSet<>(participants))if(claims.get(p).contains(item))contenders.add(p);
   if(contenders.isEmpty())continue;
   Map<String,Integer> finalRolls=new LinkedHashMap<>();int round=0;
   while(contenders.size()>1){
    if(++round>1024)throw new IllegalStateException("random source keeps tying; pool remains pending");
    finalRolls.clear();int high=-1;for(String p:contenders){int roll=random.applyAsInt(101);if(roll<0||roll>100)throw new IllegalArgumentException("roll bounds");finalRolls.put(p,roll);high=Math.max(high,roll);}
    List<String> top=new ArrayList<>();for(String p:contenders)if(finalRolls.get(p)==high)top.add(p);contenders=top;
   }
   result.add(new Award(item,contenders.get(0),finalRolls));
  }
  return awards=List.copyOf(result);
 }
}
