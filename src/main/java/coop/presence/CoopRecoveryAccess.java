package coop.presence;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.util.*;
import java.lang.reflect.Field;
/** Typed native candidate access in the trusted system loader; no arbitrary reflection interface. */
public final class CoopRecoveryAccess {
 private static Field field(String name){try{var f=FleetInteractionDialogPluginImpl.class.getDeclaredField(name);f.setAccessible(true);return f;}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}}
 private static final Field NORMAL=field("recoverableShips"),STORY=field("storyRecoverableShips"),CHECKED=field("didRecoveryCheck");
 private static final java.lang.reflect.Method WINNING;
 static{try{WINNING=FleetInteractionDialogPluginImpl.class.getDeclaredMethod("winningPath");WINNING.setAccessible(true);}catch(ReflectiveOperationException e){throw new ExceptionInInitializerError(e);}}
 public static void refreshWinningPath(FleetInteractionDialogPluginImpl plugin){try{WINNING.invoke(plugin);}catch(java.lang.reflect.InvocationTargetException e){if(e.getCause() instanceof RuntimeException r)throw r;if(e.getCause() instanceof Error r)throw r;throw new IllegalStateException(e.getCause());}catch(IllegalAccessException e){throw new IllegalStateException(e);}}
 @SuppressWarnings("unchecked") public static boolean addEnemyCandidates(FleetInteractionDialogPluginImpl plugin,List<FleetMemberAPI> candidates){
  try{if(!CHECKED.getBoolean(plugin))return false;var normal=(List<FleetMemberAPI>)NORMAL.get(plugin);var story=(List<FleetMemberAPI>)STORY.get(plugin);if(normal==null)return false;boolean changed=false;
   var ids=new HashSet<String>();for(var m:normal)ids.add(m.getId());if(story!=null)for(var m:story)ids.add(m.getId());
   for(var m:candidates)if(ids.add(m.getId())){normal.add(m);changed=true;}return changed;
  }catch(IllegalAccessException e){throw new IllegalStateException(e);}
 }
 /** Move only candidates already approved by native recovery into the no-point list. */
 @SuppressWarnings("unchecked") public static boolean waiveStoryCost(FleetInteractionDialogPluginImpl plugin){
  try{if(!CHECKED.getBoolean(plugin))return false;var normal=(List<FleetMemberAPI>)NORMAL.get(plugin);var story=(List<FleetMemberAPI>)STORY.get(plugin);
   if(normal==null||story==null||story.isEmpty())return false;
   var ids=new HashSet<String>();for(var m:normal)ids.add(m.getId());for(var m:story)if(ids.add(m.getId()))normal.add(m);story.clear();return true;
  }catch(IllegalAccessException e){throw new IllegalStateException(e);}
 }
 public static List<FleetMemberAPI> initializedCandidates(FleetInteractionDialogPluginImpl plugin){
  try{if(!CHECKED.getBoolean(plugin))return null;
   var result=new ArrayList<FleetMemberAPI>();var seen=new HashSet<String>();
   for(var field:List.of(NORMAL,STORY)){var value=field.get(plugin);if(value instanceof List<?> rows)for(var row:rows)if(row instanceof FleetMemberAPI member&&seen.add(member.getId()))result.add(member);}
   return List.copyOf(result);
  }catch(IllegalAccessException e){throw new IllegalStateException(e);}
 }
 /** Remove only hulls already escrowed into an owner choice; prevents a later native duplicate. */
 @SuppressWarnings("unchecked") public static void removeEscrowedCandidates(FleetInteractionDialogPluginImpl plugin,Set<String> ids){
  try{if(!CHECKED.getBoolean(plugin))return;for(var field:List.of(NORMAL,STORY)){var value=field.get(plugin);if(value instanceof List<?> rows)((List<FleetMemberAPI>)rows).removeIf(m->ids.contains(m.getId()));}}
  catch(IllegalAccessException e){throw new IllegalStateException(e);}
 }
 private CoopRecoveryAccess(){}
}
