package coop.combat;

import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import coop.combat.CoopCombatAuthorityFrame.EntityState;

/** Native movement between sparse samples; consume each entity revision at most once. */
final class CoopCombatTransientMotion {
    private long tick=Long.MIN_VALUE;
    boolean apply(DamagingProjectileAPI object,EntityState state,CoopCombatVisualMotion.Pose pose,long next){
        if(next<=tick)return false;
        var at=object.getLocation();boolean first=tick==Long.MIN_VALUE;
        double error=Math.hypot(pose.x()-at.x,pose.y()-at.y);
        float blend=first||error>600?1:.2f;
        at.x+=(pose.x()-at.x)*blend;at.y+=(pose.y()-at.y)*blend;
        var v=object.getVelocity();v.x+=(state.velocityX()-v.x)*blend;v.y+=(state.velocityY()-v.y)*blend;
        float turn=((pose.facing()-object.getFacing())%360+540)%360-180;
        object.setFacing(object.getFacing()+turn*blend);tick=next;return true;
    }
}
