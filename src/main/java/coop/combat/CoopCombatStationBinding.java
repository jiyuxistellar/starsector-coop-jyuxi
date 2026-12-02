package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.util.*;
import java.util.function.Predicate;

/** Match a station tree by parent and mount geometry; process-local module IDs are not shared IDs. */
final class CoopCombatStationBinding {
    static ShipAPI find(CoopCombatAuthorityFrame.EntityState state,
            CoopCombatNativeRuntime.State runtime,Map<String,ShipAPI> bindings,
            Collection<ShipAPI> ships,Predicate<ShipAPI> available) {
        if(ships==null)return null;
        var attachment=runtime==null?CoopCombatNativeRuntime.DETACHED:runtime.attachment();
        ShipAPI parent=attachment.parent().isEmpty()?null:bindings.get(attachment.parent());
        if(!attachment.parent().isEmpty()&&parent==null)return null;
        ShipAPI match=null;double best=Double.POSITIVE_INFINITY;boolean ambiguous=false;
        for(var ship:ships){
            if(ship==null||!available.test(ship)||ship.getHullSpec()==null
                    ||!state.specId().equals(ship.getHullSpec().getHullId())
                    ||ship.getOwner()!=(state.side()==CoopSharedCombatFrame.Side.HOSTILE?1:0))continue;
            if(parent==null){
                if(state.side()!=CoopSharedCombatFrame.Side.HOSTILE||!ship.isStation()
                        ||ship.getParentStation()!=null||ship.isStationModule())continue;
                if(match!=null)return null;match=ship;
            }else{
                if(ship.getParentStation()!=parent)continue;
                var local=CoopCombatNativeRuntime.attachment(ship,p->attachment.parent());
                double error=Math.hypot(local.x()-attachment.x(),local.y()-attachment.y());
                // Parent correction can precede the native child's next transform pass.
                // A slot position uses the current parent, avoiding a transient rotated sibling.
                var slot=ship.getStationSlot();
                if(slot!=null&&parent.getLocation()!=null){
                    var mount=slot.computePosition(parent);
                    if(mount!=null){var expected=CoopCombatNativeRuntime.compose(
                        new CoopCombatVisualMotion.Pose(parent.getLocation().x,parent.getLocation().y,parent.getFacing()),attachment);
                        // The child hull's module anchor may offset its center from the slot.
                        var anchor=ship.getModuleOffset();
                        if(anchor==null||anchor.lengthSquared()<0.01f)
                            error=Math.hypot(mount.x-expected.x(),mount.y-expected.y());
                    }
                }
                if(error+0.01<best){match=ship;best=error;ambiguous=false;}
                else if(Math.abs(error-best)<0.01)ambiguous=true;
            }
        }
        return ambiguous?null:match;
    }
}
