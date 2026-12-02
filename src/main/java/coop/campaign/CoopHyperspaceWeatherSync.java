package coop.campaign;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellState;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker;
import coop.net.*;
import coop.session.CoopSessionState;
import org.json.*;
import java.util.*;

/** Bounded native cloud patches around all four players. The original terrain and fleet
 * snapshots remain responsible for effects and owner-resolved hull/CR; no damage RPCs. */
public final class CoopHyperspaceWeatherSync {
 public static final int RADIUS=12,MAX_CELLS=2500,MAX_BYTES=480_000;
 private static final String MIRROR_GUARD="coop_weather_mirror";
 private static final Map<HyperspaceTerrainPlugin,Set<Long>> pulseCells=new WeakHashMap<>();
 private final Map<CampaignFleetAPI,Boolean> guardedMirrors=new IdentityHashMap<>();
 private long epoch=-1,previousClock=-1;private Long pulseSeed;
 private String centerKey="";private Set<Long> regionKeys=Set.of();
 private final Map<Long,CellStateTracker> remoteCells=new HashMap<>();
 private final CoopNetService net;private final CoopSessionState session;
 private long nextSend,lastSeq=-1;private String acceptedSession="";
 public CoopHyperspaceWeatherSync(CoopNetService net,CoopSessionState session){this.net=net;this.session=session;}
 public void reset(){nextSend=0;lastSeq=-1;acceptedSession="";epoch=previousClock=-1;pulseSeed=null;
  restoreNativePulses();
  for(var fleet:guardedMirrors.keySet())try{var mem=fleet.getMemoryWithoutUpdate();if(mem!=null&&MIRROR_GUARD.equals(mem.get(HyperspaceTerrainPlugin.STORM_STRIKE_TIMEOUT_KEY)))mem.unset(HyperspaceTerrainPlugin.STORM_STRIKE_TIMEOUT_KEY);}catch(RuntimeException ignored){}
  guardedMirrors.clear();remoteCells.clear();centerKey="";regionKeys=Set.of();
 }
 /** Save only original native flickers, not session-only clock adapters. Reinstalled next tick. */
 public static void restoreNativePulses(){
  for(var entry:pulseCells.entrySet()){var active=entry.getKey().getActiveCells();if(active==null)continue;
   for(long key:entry.getValue()){int i=(int)(key>>>32),j=(int)key;if(i<active.length&&active[i]!=null&&j<active[i].length){var c=active[i][j];if(c!=null&&c.flicker instanceof CoopStormPulse){c.flicker=new com.fs.starfarer.api.util.FlickerUtilV2();c.flicker.newBurst();}}}
  }pulseCells.clear();
 }
 private static void retainPulses(HyperspaceTerrainPlugin p,Set<Long> keys){
  var old=pulseCells.get(p);if(old==null)return;var active=p.getActiveCells();
  old.removeIf(k->{if(keys.contains(k))return false;var c=active[(int)(k>>>32)][(int)(long)k];if(c!=null&&c.flicker instanceof CoopStormPulse){c.flicker=new com.fs.starfarer.api.util.FlickerUtilV2();c.flicker.newBurst();}return true;});
 }
 private static long key(int i,int j){return ((long)i<<32)|(j&0xffffffffL);}
 private static void pulse(HyperspaceTerrainPlugin p,CellStateTracker c,long epoch,long seed){
  if(c==null||!c.isStorming())return;long cellSeed=CoopStormPulse.seed(seed,c.i,c.j);
  if(!(c.flicker instanceof CoopStormPulse f)||!f.matches(epoch,cellSeed)){c.flicker=new CoopStormPulse(epoch,cellSeed);c.flicker.advance(0);
   pulseCells.computeIfAbsent(p,unused->new HashSet<>()).add(key(c.i,c.j));}
 }
 private void protectMirrors(SectorAPI sector){
  var mirrors=Collections.newSetFromMap(new IdentityHashMap<CampaignFleetAPI,Boolean>());
  mirrors.addAll(coop.fleet.CoopGuestMirrorHandle.allCurrent().values());
  if(net.role()==CoopConnectionRole.GUEST&&sector.getHyperspace()!=null&&sector.getHyperspace().getFleets()!=null)
   for(var f:sector.getHyperspace().getFleets())if(f!=null&&f!=sector.getPlayerFleet()&&f.getMemoryWithoutUpdate()!=null&&f.getMemoryWithoutUpdate().contains(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG))mirrors.add(f);
  for(var fleet:mirrors){
   var mem=fleet.getMemoryWithoutUpdate();if(mem==null)continue;var k=HyperspaceTerrainPlugin.STORM_STRIKE_TIMEOUT_KEY;
   if(!mem.contains(k)||MIRROR_GUARD.equals(mem.get(k))){mem.set(k,MIRROR_GUARD,1f);guardedMirrors.put(fleet,true);}
   fleet.removeScriptsOfClass(com.fs.starfarer.api.impl.campaign.terrain.HyperStormBoost.class);
  }
  guardedMirrors.keySet().removeIf(fleet->!mirrors.contains(fleet));
 }
 static List<int[]> centers(HyperspaceTerrainPlugin plugin,SectorAPI sector){
  var result=new ArrayList<int[]>();var player=sector.getPlayerFleet();
  if(player!=null&&player.getContainingLocation()==sector.getHyperspace())result.add(plugin.getTile(player.getLocation()));
  for(var fleet:coop.fleet.CoopGuestMirrorHandle.allCurrent().values())if(result.size()<4&&fleet.getContainingLocation()==sector.getHyperspace())result.add(plugin.getTile(fleet.getLocation()));
  result.removeIf(c->c==null||c.length<2);return result;
 }
 static Set<Long> region(HyperspaceTerrainPlugin plugin,List<int[]> centers){
  var keys=new LinkedHashSet<Long>();var tiles=plugin.getTiles();
  for(var center:centers)for(int i=Math.max(0,center[0]-RADIUS);i<=Math.min(tiles.length-1,center[0]+RADIUS);i++)
   for(int j=Math.max(0,center[1]-RADIUS);j<=Math.min(tiles[i].length-1,center[1]+RADIUS);j++)keys.add(key(i,j));
  return keys;
 }
 static void advanceRemote(HyperspaceTerrainPlugin p,Set<Long> keys,int[] hostCenter,float days,long seed){advanceRemote(p,keys,hostCenter,days,seed,new HashMap<>());}
 static void advanceRemote(HyperspaceTerrainPlugin p,Set<Long> keys,int[] hostCenter,float days,long seed,Map<Long,CellStateTracker> retained){
  if(days<=0)return;var active=p.getActiveCells();var auto=automatic(p,false);if(auto==null)return;
  int nativeRadius=(int)((10000+p.getExtraDistanceAroundPlayerToAdvanceStormCells())/p.getTileSize()+1);
  float period=5;
  period=coop.presence.CoopWeatherAccess.period(p);
  for(long key:keys){int i=(int)(key>>>32),j=(int)key;
   // The native advance already owns this rectangle, even with the player in a system.
   if(hostCenter!=null&&Math.abs(i-hostCenter[0])<=nativeRadius&&Math.abs(j-hostCenter[1])<=nativeRadius){retained.remove(key);continue;}
   var cell=active[i][j];
   // Native clears a four-cell ring outside its rectangle. Preserve our remote cell through
   // that clearing instead of restarting WAIT every frame as a player crosses that boundary.
   if(cell==null&&retained.containsKey(key))active[i][j]=cell=retained.get(key);
   if(cell==null&&auto[i][j]==1){var random=new Random(CoopStormPulse.seed(seed,i,j));active[i][j]=cell=new CellStateTracker(i,j,period*1.5f*random.nextFloat(),period*(.5f+.5f*random.nextFloat()));}
   if(cell==null)continue;
   if(auto[i][j]!=1&&cell.isStorming()&&!cell.isWaning())cell.wane(period*(.5f+.5f*new Random(CoopStormPulse.seed(seed,i,j)).nextFloat()));
   cell.advance(days);if(cell.isOff()){active[i][j]=null;retained.remove(key);}else retained.put(key,cell);
  }
 }
 static HyperspaceTerrainPlugin plugin(SectorAPI sector){
  if(sector==null||sector.getHyperspace()==null||sector.getHyperspace().getTerrainCopy()==null)return null;
  for(var terrain:sector.getHyperspace().getTerrainCopy())if(terrain!=null&&terrain.getPlugin() instanceof HyperspaceTerrainPlugin p)return p;
  return null;
 }
 public void tick(SectorAPI sector,long now){
  if(!net.isConnected()||!session.handshakeValidated()||session.seedLong()==null||session.sessionId()==null||sector==null)return;
  protectMirrors(sector);var plugin=plugin(sector);if(plugin==null)return;
  if(net.role()!=CoopConnectionRole.HOST){
   var keys=pulseCells.get(plugin);if(keys!=null&&pulseSeed!=null){for(long k:new ArrayList<>(keys)){var c=plugin.getActiveCells()[(int)(k>>>32)][(int)k];pulse(plugin,c,epoch,pulseSeed);}}
   return;
  }
  var centers=centers(plugin,sector);
  var names=new StringBuilder();for(var c:centers)names.append(c[0]).append(',').append(c[1]).append(';');
  if(!centerKey.equals(names.toString())){centerKey=names.toString();regionKeys=region(plugin,centers);remoteCells.keySet().retainAll(regionKeys);retainPulses(plugin,regionKeys);}
  var keys=regionKeys;
  if(centers.isEmpty()){previousClock=sector.getClock()==null?-1:sector.getClock().getTimestamp();return;}
  var clock=sector.getClock();float days=0;
  if(clock!=null){if(epoch<0)epoch=clock.getTimestamp();if(previousClock>=0)days=Math.max(0,Math.min(.25f,clock.getElapsedDaysSince(previousClock)));previousClock=clock.getTimestamp();}
  var player=sector.getPlayerFleet();int[] nativeCenter=player==null?null:plugin.getTile(player.getLocationInHyperspace()==null?player.getLocation():player.getLocationInHyperspace());
  advanceRemote(plugin,keys,nativeCenter,days,session.seedLong(),remoteCells);
  if(epoch>=0)for(long k:keys)pulse(plugin,plugin.getActiveCells()[(int)(k>>>32)][(int)k],epoch,session.seedLong());
  if(now<nextSend||net.outboundBacklogged())return;nextSend=now+1000;
  String payload=captureRegions(plugin,centers,epoch,session.seedLong());
  if(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=MAX_BYTES)
   net.send(new CoopMessages.Message(CoopMessages.Type.HYPERSPACE_WEATHER,session.sessionId(),net.nextSeq(),now,payload));
 }
 public void handle(CoopMessages.Message message,SectorAPI sector){
  if(message==null||message.type()!=CoopMessages.Type.HYPERSPACE_WEATHER||net.role()!=CoopConnectionRole.GUEST||!net.isConnected()||!Objects.equals(session.sessionId(),message.sessionId())
      ||!Objects.equals(session.remotePlayerId(),message.senderId()))return;
  if(!acceptedSession.equals(message.sessionId())){acceptedSession=message.sessionId();lastSeq=-1;}
  if(message.seq()<=lastSeq)return;
  var plugin=plugin(sector);if(plugin==null)return;
  apply(plugin,message.payloadJson());lastSeq=message.seq();
  try{var json=new JSONObject(message.payloadJson());if(json.has("pulseEpoch")){epoch=json.getLong("pulseEpoch");pulseSeed=json.getLong("pulseSeed");}}catch(JSONException ex){throw new IllegalArgumentException(ex);}
 }
 private static float privateFloat(CellStateTracker cell,String name){return coop.presence.CoopWeatherAccess.timer(cell,name);}
 private static int[][] automatic(HyperspaceTerrainPlugin plugin,boolean next){return coop.presence.CoopWeatherAccess.grid(plugin,next);}
 private static int autoCell(int[][] grid,int i,int j){return grid==null?-1:grid[i][j];}
 public static String capture(HyperspaceTerrainPlugin plugin,int ci,int cj){
  return captureRegions(plugin,List.of(new int[]{ci,cj}),-1,0);
 }
 static String captureRegions(HyperspaceTerrainPlugin plugin,List<int[]> centers,long epoch,long seed){
  int[][] tiles=plugin.getTiles();var active=plugin.getActiveCells();var auto=automatic(plugin,false);var next=automatic(plugin,true);
  if(tiles==null||active==null||tiles.length==0||tiles[0].length==0)throw new IllegalArgumentException("weather grid not initialized");
  var rows=new JSONArray();
  for(long key:region(plugin,centers)){int i=(int)(key>>>32),j=(int)key;
    CellStateTracker c=i<active.length&&active[i]!=null&&j<active[i].length?active[i][j]:null;
    rows.put(new JSONArray(List.of(i,j,tiles[i][j],c==null?"OFF":c.state.name(),c==null?0f:c.wait,
        c==null?0f:c.signal,c==null?0f:c.wane,c==null?0f:privateFloat(c,"maxSignal"),c==null?0f:privateFloat(c,"maxWane"),autoCell(auto,i,j),autoCell(next,i,j))));
   }
  float[] origin=plugin.getTileCenter(0,0);
  var json=new JSONObject(Map.of("version",1,"width",tiles.length,"height",tiles[0].length,
      "tileSize",plugin.getTileSize(),"originX",origin[0],"originY",origin[1],"cells",rows));
  try{if(epoch>=0){json.put("pulseEpoch",epoch);json.put("pulseSeed",seed);}}catch(JSONException ex){throw new IllegalArgumentException(ex);}
  return json.toString();
 }
 private record Cell(int i,int j,int tile,CellState state,float waitTime,float signal,float wane,float maxSignal,float maxWane,int automatic,int next){}
 private static float finite(JSONArray row,int i) throws JSONException {float f=(float)row.getDouble(i);if(!Float.isFinite(f)||Math.abs(f)>1_000_000||(i>=7&&f<0))throw new IllegalArgumentException("weather timer");return f;}
 private static boolean matches(float expected,double actual){return Double.isFinite(actual)&&Math.abs(expected-actual)<=.01;}
 public static void apply(HyperspaceTerrainPlugin plugin,String payload){
  try {
  if(payload==null||payload.length()>MAX_BYTES)throw new IllegalArgumentException("weather size");
  var p=new JSONObject(payload);int[][] tiles=plugin.getTiles();var active=plugin.getActiveCells();var auto=automatic(plugin,false);var next=automatic(plugin,true);float[] origin=plugin.getTileCenter(0,0);
  if(p.getInt("version")!=1||tiles==null||active==null||tiles.length!=p.getInt("width")||tiles[0].length!=p.getInt("height")
      ||!matches(plugin.getTileSize(),p.getDouble("tileSize"))
      ||!matches(origin[0],p.getDouble("originX"))||!matches(origin[1],p.getDouble("originY")))
   throw new IllegalArgumentException("weather geometry mismatch");
  var rows=p.getJSONArray("cells");if(rows.length()>MAX_CELLS)throw new IllegalArgumentException("weather count");
  var cells=new ArrayList<Cell>();var seen=new HashSet<Long>();
  for(int n=0;n<rows.length();n++){
   var row=rows.getJSONArray(n);if(row.length()!=11)throw new IllegalArgumentException("weather row");int i=row.getInt(0),j=row.getInt(1);
   if(i<0||i>=tiles.length||j<0||j>=tiles[i].length||i>=active.length||active[i]==null||j>=active[i].length||!seen.add(((long)i<<32)|j))
    throw new IllegalArgumentException("weather coordinate");
   cells.add(new Cell(i,j,row.getInt(2),CellState.valueOf(row.getString(3)),finite(row,4),finite(row,5),finite(row,6),finite(row,7),finite(row,8),row.getInt(9),row.getInt(10)));
   for(int k=9;k<=10;k++){
    int value=row.getInt(k);int[][] grid=k==9?auto:next;
    // Native automaton is three-state: 0 -> 1 (live) -> 2 (refractory) -> 0.
    // Rejecting 2 discards every otherwise valid patch containing a fading cell.
    if(value< -1||value>2 || (value>=0 && (grid==null||i>=grid.length||grid[i]==null||j>=grid[i].length)))
        throw new IllegalArgumentException("weather automaton coordinate");
   }
  }
  long pulseEpoch=p.has("pulseEpoch")?p.getLong("pulseEpoch"):-1;long pulseSeed=p.has("pulseEpoch")?p.getLong("pulseSeed"):0;
  if(p.has("pulseEpoch")&&pulseEpoch<0)throw new IllegalArgumentException("weather epoch");
  var receivedKeys=new HashSet<Long>();for(var c:cells)receivedKeys.add(key(c.i,c.j));
  retainPulses(plugin,receivedKeys);pulseCells.put(plugin,new HashSet<>(receivedKeys));
  // Validate the complete patch before changing a single native cell.
  for(var c:cells){
   tiles[c.i][c.j]=c.tile;
   if(c.automatic>=0)auto[c.i][c.j]=c.automatic;
   if(c.next>=0)next[c.i][c.j]=c.next;
   if(c.state==CellState.OFF){active[c.i][c.j]=null;continue;}
   var previous=active[c.i][c.j];
   var value=new CellStateTracker(c.i,c.j,c.waitTime,c.maxSignal);value.wane(c.maxWane);
   if(c.state==CellState.STORM || c.state==CellState.STORM_WANE){
       if(previous!=null && (previous.state==CellState.STORM || previous.state==CellState.STORM_WANE))value.flicker=previous.flicker;
       if(value.flicker==null){value.flicker=new com.fs.starfarer.api.util.FlickerUtilV2();value.flicker.newBurst();}
   }
   value.state=c.state;value.wait=c.waitTime;value.signal=c.signal;value.wane=c.wane;active[c.i][c.j]=value;
   if(pulseEpoch>=0)pulse(plugin,value,pulseEpoch,pulseSeed);
  }
  plugin.forceClearSampleCache();
  }catch(JSONException ex){throw new IllegalArgumentException("Invalid weather packet",ex);}
 }
}
