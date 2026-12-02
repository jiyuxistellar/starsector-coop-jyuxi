package coop.net;
import java.util.*;
/** Validated UDP only. Fixed per-sender lanes, round-robin drain, explicit overflow generation. */
final class CoopFairDatagramQueue {
 static final int CAP=512,BYTES=512*1200,LANES=4;
 private record Item(String value,long at,int bytes){}
 private final LinkedHashMap<String,ArrayDeque<Item>> lanes=new LinkedHashMap<>();private final Map<String,Integer> bytes=new HashMap<>();
 private int cursor;private long overflows;
 synchronized void add(String value){String sender=CoopMessages.parseDatagramHeader(value).senderId();var lane=lanes.get(sender);if(lane==null){if(lanes.size()>=LANES){lanes.entrySet().removeIf(e->{if(e.getValue().isEmpty()){bytes.remove(e.getKey());return true;}return false;});if(lanes.size()>=LANES){overflows++;return;}}lane=new ArrayDeque<>();lanes.put(sender,lane);}int n=CoopMessages.utf8Length(value);if(lane.size()>=CAP||bytes.getOrDefault(sender,0)+n>BYTES){overflows++;return;}lane.add(new Item(value,System.nanoTime(),n));bytes.merge(sender,n,Integer::sum);}
 synchronized String poll(){if(lanes.isEmpty())return null;var keys=new ArrayList<>(lanes.keySet());for(int i=0;i<keys.size();i++){String key=keys.get(Math.floorMod(cursor++,keys.size()));var lane=lanes.get(key);var item=lane.poll();if(item!=null){bytes.merge(key,-item.bytes,Integer::sum);return item.value;}}return null;}
 synchronized long overflows(){return overflows;}
 synchronized long oldestMillis(){long now=System.nanoTime(),age=0;for(var lane:lanes.values())if(!lane.isEmpty())age=Math.max(age,(now-lane.peek().at)/1_000_000);return age;}
 synchronized int size(){int n=0;for(var lane:lanes.values())n+=lane.size();return n;}
 synchronized void clear(){lanes.clear();bytes.clear();cursor=0;overflows=0;}
}
