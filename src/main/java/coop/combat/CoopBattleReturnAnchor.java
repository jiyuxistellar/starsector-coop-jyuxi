package coop.combat;

import com.fs.starfarer.api.campaign.*;
import java.util.Map;

/** One local campaign position, captured before encounter staging can move the player's fleet. */
final class CoopBattleReturnAnchor {
    private final SectorAPI sector;private final CampaignFleetAPI fleet;private final LocationAPI location;
    private final float x,y,facing;private boolean restored;
    private CoopBattleReturnAnchor(SectorAPI sector,CampaignFleetAPI fleet){this.sector=sector;this.fleet=fleet;location=fleet.getContainingLocation();var at=fleet.getLocation();if(location==null||at==null||!Float.isFinite(at.x)||!Float.isFinite(at.y))throw new IllegalStateException("campaign return anchor unavailable");x=at.x;y=at.y;facing=fleet.getFacing();}
    static CoopBattleReturnAnchor capture(SectorAPI sector){if(sector==null||sector.getPlayerFleet()==null)throw new IllegalStateException("campaign player unavailable");return new CoopBattleReturnAnchor(sector,sector.getPlayerFleet());}
    String describe(){return new org.json.JSONObject(Map.of("location",location.getId(),"x",Float.toString(x),"y",Float.toString(y))).toString();}
    void restore(){if(restored)return;if(fleet.getContainingLocation()!=location){if(fleet.getContainingLocation()!=null)fleet.getContainingLocation().removeEntity(fleet);location.addEntity(fleet);}sector.setCurrentLocation(location);fleet.getLocation().set(x,y);fleet.setFacing(facing);restored=true;}
}
