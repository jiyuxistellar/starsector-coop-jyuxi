package coop.combat;
import java.util.*;
/** Bounded sender journal; world damage is never replayed as a second damage operation. */
final class CoopCombatReliableEvents {
 static final int LIMIT=8192;
 record Signal(String entity,long tick){}
 record Event(long sequence,CoopCombatAuthorityFrame.HitEvent hit,CoopCombatAuthorityFrame.Removal removal,Signal signal,long simulation){}
 private final Map<String,String> systems=new HashMap<>();
 private final ArrayDeque<Event> events=new ArrayDeque<>();private final Map<String,Long> hits=new LinkedHashMap<>();private final Map<String,CoopCombatAuthorityFrame.Removal> deaths=new LinkedHashMap<>();
 private long sequence;
 long sequence(){return sequence;}int pending(){return events.size();}
 void capture(CoopCombatAuthorityFrame frame,long now){
  hits.entrySet().removeIf(e->now-e.getValue()>5000);var fresh=new ArrayList<Event>();var freshHits=new HashSet<String>();var freshDeaths=new HashSet<String>();long next=sequence;
  for(var h:frame.hitEvents())if(!hits.containsKey(h.eventId())&&freshHits.add(h.eventId()))fresh.add(new Event(++next,h,null,null,frame.simulationMillis()));
  for(var r:frame.removals()){var old=deaths.get(r.entityId());if((old==null||r.tick()>old.tick())&&freshDeaths.add(r.entityId()))fresh.add(new Event(++next,null,r,null,frame.simulationMillis()));}
  var signatures=new HashMap<String,String>();var disabled=new HashMap<String,TreeSet<String>>();for(var weapon:frame.weapons())if(weapon.disabled())disabled.computeIfAbsent(weapon.shipEntityId(),k->new TreeSet<>()).add(weapon.slotId()+":"+weapon.weaponId());
  var details=new HashMap<String,CoopCombatAuthorityFrame.ShipState>();for(var d:frame.shipStates())details.put(d.entityId(),d);
  for(var e:frame.entities())if(CoopCombatEntityReconciler.isShip(e.kind())&&e.alive()){var d=details.get(e.entityId());String signature=e.ownerPlayerId()+":"+e.shieldPresent()+":"+e.shieldActive()+":"+(d==null?"":d.phased()+":"+d.visual().systemId()+":"+d.visual().systemState())+":"+disabled.getOrDefault(e.entityId(),new TreeSet<>());signatures.put(e.entityId(),signature);if(!signature.equals(systems.get(e.entityId())))fresh.add(new Event(++next,null,null,new Signal(e.entityId(),frame.authorityTick()),frame.simulationMillis()));}
  if(systems.size()+signatures.keySet().stream().filter(id->!systems.containsKey(id)).count()>16384)throw new IllegalStateException("reliable system identity bound");
  if(events.size()+fresh.size()>LIMIT||deaths.size()+freshDeaths.stream().filter(id->!deaths.containsKey(id)).count()>32768)throw new IllegalStateException("reliable combat journal bound; recipient recovery required");
  for(var e:fresh){events.add(e);if(e.hit!=null)hits.put(e.hit.eventId(),now);else if(e.removal!=null)deaths.put(e.removal.entityId(),e.removal);}sequence=next;systems.putAll(signatures);
 }
 List<Event> after(long ack,int limit){var result=new ArrayList<Event>();for(var e:events)if(e.sequence>ack){result.add(e);if(result.size()>=limit)break;}return List.copyOf(result);}
 void acknowledged(long allPeers){while(!events.isEmpty()&&events.peekFirst().sequence<=allPeers)events.removeFirst();}
 List<CoopCombatAuthorityFrame.Removal> tombstones(){return List.copyOf(deaths.values());}
 static CoopCombatAuthorityFrame frame(CoopCombatAuthorityFrame scope,List<Event> events){var hits=new ArrayList<CoopCombatAuthorityFrame.HitEvent>();var removals=new ArrayList<CoopCombatAuthorityFrame.Removal>();for(var e:events){if(e.hit!=null)hits.add(e.hit);else if(e.removal!=null)removals.add(e.removal);}return new CoopCombatAuthorityFrame(scope.sessionId(),scope.battleId(),scope.authorityPlayerId(),scope.authorityTick(),events.stream().mapToLong(Event::simulation).min().orElse(scope.simulationMillis()),List.of(),List.of(),hits,List.of(),removals,List.of(),scope.authorityMillis());}
}
