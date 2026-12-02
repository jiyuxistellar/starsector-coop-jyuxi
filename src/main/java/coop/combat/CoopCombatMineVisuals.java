package coop.combat;

import com.fs.starfarer.api.combat.MissileAPI;
import coop.combat.CoopCombatAuthorityFrame.*;

/** Audited base-game phase mines only. Does not replay mine scripts, steering or explosions. */
final class CoopCombatMineVisuals {
    private CoopCombatMineVisuals(){}
    private static String sourceWeapon(String spec){
        if(spec==null)return null;
        return switch(spec){case "minelayer_mine"->"minelayer1";case "minelayer_mine_heavy"->"minelayer2";case "riftbeam_minelayer_mine"->"riftbeam_minelayer";case "riftcascade_minelayer_mine"->"riftcascade_minelayer";case "riftlance_minelayer_mine"->"riftlance_minelayer";case "rift_lightning_minelayer_mine"->"rift_lightning_minelayer";default->null;};
    }
    static String sourceWeapon(EntityState state){
        if(state.kind()!=CoopSharedCombatFrame.EntityKind.MISSILE||!state.sourceSlotId().isEmpty())return null;
        String weapon=sourceWeapon(state.specId());
        return weapon!=null&&(state.sourceWeaponId().isEmpty()||state.sourceWeaponId().equals(weapon))?weapon:null;
    }
    static MineVisual capture(MissileAPI missile){
        try{
            if(!missile.isMine())return null;
            // Native render replaces base alpha with a nonnegative override; it does not multiply.
            float alpha=missile.getSpriteAlphaOverride();if(alpha<0)alpha=missile.getCurrentBaseAlpha();
            return new MineVisual(missile.isMinePrimed(),Math.max(0,missile.getUntilMineExplosion()),
                    missile.getMineExplosionRange(),missile.getGlowRadius(),Math.max(0,Math.min(1,alpha)),missile.isRenderGlowAbove());
        }catch(RuntimeException|LinkageError ex){return null;}
    }
    static void render(MissileAPI missile,MineVisual state){
        if(state==null||!("minelayer_mine".equals(missile.getProjectileSpecId())||"minelayer_mine_heavy".equals(missile.getProjectileSpecId())))return;
        float alpha=state.spriteAlpha();if(alpha>=1||alpha<=0)return;
        float level=alpha<.5f?alpha*2:(1-alpha)*2;
        missile.setJitter(CoopCombatMineVisuals.class,new java.awt.Color(255,155,255,70),level,15,0,(1-alpha)*50);
    }
    static void apply(MissileAPI missile,MineVisual state){
        if(state==null)return;
        missile.setMine(true);missile.setMinePrimed(state.primed());
        missile.setUntilMineExplosion(state.untilExplosion());missile.setMineExplosionRange(state.explosionRange());
        // Native setGlowRadius allocates a renderer. Reuse it when the sampled radius is unchanged.
        if(missile.getGlowRadius()!=state.glowRadius())missile.setGlowRadius(state.glowRadius());
        missile.setRenderGlowAbove(state.renderGlowAbove());missile.setSpriteAlphaOverride(state.spriteAlpha());
        // Both audited sprite-backed base mines use this exact GuidedProximityFuseAI relation.
        // Read the actual behavior parameter; no local fuse progression or guessed ping timing.
        var params=missile.getBehaviorSpecParams();
        if(params!=null){double ping=params.optDouble("pingRadius",0);
            if(Double.isFinite(ping)&&ping>0)missile.setShineBrightness((float)Math.max(0,Math.min(1,state.glowRadius()/(ping*.25)))*.4f);}
    }
}
