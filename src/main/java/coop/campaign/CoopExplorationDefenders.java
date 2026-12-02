package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import java.util.*;

/** Memory-held exploration defenders are not necessarily members of LocationAPI.getFleets(). */
public final class CoopExplorationDefenders {
 public static final String PREFIX="defender-entity:";
 private static final String KEY="$coopExplorationDefenderId";
 private static SectorAPI cachedSector;
 private static long refreshAt;
 private static List<CampaignFleetAPI> cached=List.of();
 private static final Map<String,Long> requested=new LinkedHashMap<>();
 private CoopExplorationDefenders(){}
 public static synchronized List<CampaignFleetAPI> targets(SectorAPI sector){
  if(sector!=cachedSector || System.nanoTime()>=refreshAt)refresh(sector);
  return cached;
 }
 public static synchronized void refresh(SectorAPI sector){
  if(cachedSector!=sector)requested.clear();
  cachedSector=sector;refreshAt=System.nanoTime()+500_000_000L;
  var result=new ArrayList<CampaignFleetAPI>();var seen=Collections.newSetFromMap(new IdentityHashMap<CampaignFleetAPI,Boolean>());
  List<LocationAPI> locations;
  try{locations=sector==null?null:sector.getAllLocations();}catch(RuntimeException | LinkageError ex){locations=null;}
  if(locations!=null)for(var location:locations){
   List<SectorEntityToken> entities;
   try{entities=location==null?null:location.getAllEntities();}catch(RuntimeException | LinkageError ex){continue;}
   if(entities==null)continue;
   for(var entity:entities){
    try {
    if(entity==null || entity instanceof CampaignFleetAPI || entity.getId()==null)continue;
    var memory=entity.getMemoryWithoutUpdate();
    var fleet=memory==null?null:memory.getFleet("$defenderFleet");
    if(fleet==null || fleet.getMemoryWithoutUpdate()==null || !seen.add(fleet))continue;
    fleet.getMemoryWithoutUpdate().set(KEY,PREFIX+entity.getId());result.add(fleet);
    }catch(RuntimeException | LinkageError ex){/* An unreadable mod entity cannot cancel the whole scan. */}
   }
  }
  cached=List.copyOf(result);
 }
 /** Discover identities without revealing every dormant defense fleet on the campaign map. */
 public static boolean active(CampaignFleetAPI fleet){
  try {
   if(fleet.getBattle()!=null)return true;
   var sector=Global.getSector();var ui=sector==null?null:sector.getCampaignUI();var dialog=ui==null?null:ui.getCurrentInteractionDialog();
   if(dialog!=null && dialog.getInteractionTarget()==fleet)return true;
   Long until=requested.get(id(fleet));return until!=null && System.nanoTime()<until;
  }catch(RuntimeException | LinkageError ex){return false;}
 }
 public static synchronized void requested(SectorAPI sector,String id){
  targets(sector);
  if(resolve(sector,id)==null)return;
  requested.put(id,System.nanoTime()+30_000_000_000L);
  while(requested.size()>128)requested.remove(requested.keySet().iterator().next());
 }
 public static String id(CampaignFleetAPI fleet){
  try {
   if(fleet==null || fleet.getMemoryWithoutUpdate()==null)return "";
   Object value=fleet.getMemoryWithoutUpdate().get(KEY);
   return value instanceof String s && s.startsWith(PREFIX)?s:"";
  } catch(RuntimeException | LinkageError ex){return "";}
 }
 public static CampaignFleetAPI resolve(SectorAPI sector,String id){
  if(sector==null || id==null || !id.startsWith(PREFIX))return null;
  var entity=sector.getEntityById(id.substring(PREFIX.length()));
  var memory=entity==null?null:entity.getMemoryWithoutUpdate();
  var fleet=memory==null?null:memory.getFleet("$defenderFleet");
  if(fleet!=null&&fleet.getMemoryWithoutUpdate()!=null)fleet.getMemoryWithoutUpdate().set(KEY,id);
  return fleet;
 }
 public static LocationAPI location(SectorAPI sector,CampaignFleetAPI fleet){
  if(fleet==null)return null;
  var actual=fleet.getContainingLocation();if(actual!=null)return actual;
  var origin=origin(sector,fleet);return origin==null?null:origin.getContainingLocation();
 }
 public static org.lwjgl.util.vector.Vector2f position(SectorAPI sector,CampaignFleetAPI fleet){
  if(fleet==null)return null;
  if(fleet.getContainingLocation()!=null)return fleet.getLocation();
  var origin=origin(sector,fleet);return origin==null?null:origin.getLocation();
 }
 /** Only a confirmed destroyed result may retire the current memory-held defender. No reward grant. */
 public static boolean markDefeated(SectorAPI sector,CampaignFleetAPI fleet){return markDefeated(sector,id(fleet),fleet);}
 public static synchronized boolean markDefeated(SectorAPI sector,String identity,CampaignFleetAPI fleet){
  if(sector==null||identity==null||!identity.startsWith(PREFIX)||fleet==null)return false;
  if(CoopStockDerelictWake.blocksGenericRetirement(sector,identity.substring(PREFIX.length())))return false;
  return retireDefender(sector,identity,fleet);
 }
 static synchronized boolean retireWithStockCounter(SectorAPI sector,String identity,CampaignFleetAPI fleet){
  var origin=sector.getEntityById(identity.substring(PREFIX.length()));
  if(origin==null||origin.getMemoryWithoutUpdate().getFleet("$defenderFleet")!=fleet)return false;
  fleet.getMemoryWithoutUpdate().clear();
  fleet.clearAssignments();
  fleet.deflate();
  return retireDefender(sector,identity,fleet);
 }
 private static boolean retireDefender(SectorAPI sector,String identity,CampaignFleetAPI fleet){
  var origin=sector.getEntityById(identity.substring(PREFIX.length()));
  var memory=origin==null?null:origin.getMemoryWithoutUpdate();
  if(memory==null||memory.getFleet("$defenderFleet")!=fleet)return false;
  memory.set("$defenderFleetDefeated",true);
  memory.unset("$hasDefenders");memory.unset("$defenderFleet");
  origin.removeScriptsOfClass(com.fs.starfarer.api.impl.campaign.rulecmd.salvage.FleetAdvanceScript.class);
  requested.remove(identity);cached=cached.stream().filter(candidate->candidate!=fleet).toList();
  return true;
 }
 public static SectorEntityToken origin(CampaignFleetAPI fleet){return origin(Global.getSector(),fleet);}
 public static SectorEntityToken origin(SectorAPI sector,CampaignFleetAPI fleet){
  String id=id(fleet);
  if(id.isBlank()||sector==null)return null;
  var entity=sector.getEntityById(id.substring(PREFIX.length()));
  return entity!=null && entity.getMemoryWithoutUpdate()!=null
      && entity.getMemoryWithoutUpdate().getFleet("$defenderFleet")==fleet?entity:null;
 }
}
