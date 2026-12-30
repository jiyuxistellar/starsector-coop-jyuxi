package coop.combat;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.util.*;
/** Selection belongs to this player's native deployment, never another participant's flagship. */
final class CoopCombatDeploymentSelection {
 static List<FleetMemberAPI> members(CombatEngineAPI engine,CampaignFleetAPI own) {
  if(engine==null||own==null||own.getFleetData()==null){if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","SELECTION_SCOPE","CHANGE","SKIP","NO_OWNER","","","","","engine",coop.presence.Flight.ref(engine));return List.of();}
  var manager=engine.getFleetManager(0);if(manager==null){if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","SELECTION_SCOPE","CHANGE","SKIP","NO_MANAGER","","","","","engine",coop.presence.Flight.ref(engine));return List.of();}
  Map<String,FleetMemberAPI> owned=new HashMap<>();var roster=own.getFleetData().getMembersListCopy();
  if(roster!=null)for(var m:roster)if(m!=null)owned.put(m.getId(),m);
  var snapshot=own.getFleetData().getSnapshot();
  if(snapshot!=null)for(var m:snapshot)if(m!=null)owned.put(m.getId(),m);
  var deployed=manager.getDeployedCopy();if(deployed==null){if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","SELECTION_SCOPE","CHANGE","SKIP","NO_DEPLOYED_LIST","","","","","engine",coop.presence.Flight.ref(engine));return List.of();}
  Map<String,FleetMemberAPI> result=new TreeMap<>();
  for(var m:deployed)if(m!=null&&!m.isFighterWing()&&owned.containsKey(m.getId()))result.put(m.getId(),m);
  // Recreated authoritative bodies may replace a native deployment without a native roster row.
  // Keep those already-in-play, owned hulls in the manifest without deploying a reserved flagship.
  var ships=engine.getShips();
  if(ships!=null)for(var ship:ships)if(ship!=null&&!ship.isShuttlePod()&&!ship.isFighter()
      &&!ship.isStationModule()&&ship.getParentStation()==null&&ship.isAlive()&&!ship.isHulk()
      &&ship.getOwner()==0&&engine.isEntityInPlay(ship)&&owned.containsKey(ship.getFleetMemberId()))
   result.put(ship.getFleetMemberId(),owned.get(ship.getFleetMemberId()));
  if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","SELECTION_SCOPE","CHANGE","INFO",result.isEmpty()?"EMPTY_AT_SAMPLE":"MEMBERS_PRESENT","","","","","engine",coop.presence.Flight.ref(engine),"count",result.size());
  if(coop.presence.Flight.on())coop.presence.Flight.selection(engine,owned,result);
        return List.copyOf(result.values());
 }
 static boolean contains(List<FleetMemberAPI> members,String id){return members.stream().anyMatch(m->Objects.equals(m.getId(),id));}
 static ShipAPI pilot(CombatEngineAPI engine,List<FleetMemberAPI> members){
  var current=engine.getPlayerShip();
  // Deploying an escort is not a request to transfer command away from the native shuttle.
  if(current!=null&&!current.isShuttlePod()&&current.isAlive()&&!current.isHulk()
      &&current.getOwner()==0&&contains(members,current.getFleetMemberId()))return current;
  return null;
 }
}
