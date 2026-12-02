package coop.compat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import coop.rewards.CoopSharedRewardService;
import java.util.*;
/** Native eligibility without an ally-only exclusion for authenticated player casualties.
 * Flags are temporary; native probabilities, no-recovery restrictions and preparation stay intact.
 */
final class CoopGuestShipRecoveryScope {
 static void run(InteractionDialogPlugin plugin,CoopSharedRewardService rewards,Set<String> players,Object option,Runnable action){
  if(rewards==null||players.isEmpty()||(option!=null&&!CoopEncounterSideView.settlement(option))||!(plugin.getContext() instanceof FleetEncounterContext context)||context.getBattle()==null){action.run();return;}
  Set<FleetMemberAPI> members=Collections.newSetFromMap(new IdentityHashMap<>());var battle=context.getBattle();
  collect(members,battle.getPlayerSideSnapshot());collect(members,battle.getPlayerSide());
  var sector=Global.getSector();var actual=sector==null?null:sector.getPlayerFleet();
  if(actual!=null){collect(members,List.of(actual));var side=context.getDataFor(actual);if(side!=null&&side.getOwnCasualties()!=null)for(var loss:side.getOwnCasualties())if(loss.getMember()!=null)members.add(loss.getMember());}
  var changed=new ArrayList<FleetMemberAPI>();var recoveryPlayers=rewards.recoveryPlayers(battle,players);
  try{for(var member:members){var owner=rewards.recoveryOwnerFor(member);if(member.isAlly()&&owner!=null&&recoveryPlayers.contains(owner.playerId())){changed.add(member);member.setAlly(false);}}action.run();}
  finally{for(var member:changed)try{member.setAlly(true);}catch(RuntimeException|LinkageError ex){coop.util.CoopLog.warn(CoopGuestShipRecoveryScope.class,"Coop could not restore recovery ally flag member="+member.getId(),ex);}}
 }
 private static void collect(Set<FleetMemberAPI> members,List<CampaignFleetAPI> fleets){if(fleets==null)return;for(var f:fleets)if(f!=null&&f.getFleetData()!=null){var current=f.getFleetData().getMembersListCopy();if(current!=null)members.addAll(current);var snapshot=f.getFleetData().getSnapshot();if(snapshot!=null)members.addAll(snapshot);}members.remove(null);}
}
