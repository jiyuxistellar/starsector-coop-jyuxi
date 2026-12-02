package coop.combat;

/** Map a sampled shot into the displayed source hull frame once, at emission. */
final class CoopCombatShotOrigin {
    record Launch(CoopCombatVisualMotion.Pose pose,float vx,float vy) {}
    static Launch map(CoopCombatVisualMotion.Pose shot,float vx,float vy,
                      CoopCombatVisualMotion.Pose sampledHull,CoopCombatVisualMotion.Pose displayedHull){
        double turn=Math.toRadians(displayedHull.facing()-sampledHull.facing());
        float c=(float)Math.cos(turn),s=(float)Math.sin(turn);
        float x=shot.x()-sampledHull.x(),y=shot.y()-sampledHull.y();
        return new Launch(new CoopCombatVisualMotion.Pose(displayedHull.x()+x*c-y*s,displayedHull.y()+x*s+y*c,
                (shot.facing()+displayedHull.facing()-sampledHull.facing()+720)%360),vx*c-vy*s,vx*s+vy*c);
    }
}
