package coop.combat;

/** BattleOnline write/parseShipWeaponsString: 14-bit angle, bit 0 disabled, bit 1 firing.
 * Presentation quantization only. Weapon damage, cooldown and ammo retain our authority model.
 * Reference: Flanshwright / 手电筒_FW, BattleOnline 2026-07-16.
 */
final class CoopCombatWeaponBits {
    static boolean active(com.fs.starfarer.api.combat.WeaponAPI weapon){
        // Beams can report live emission outside a projectile-style burst window.
        if(weapon.isBeam())return weapon.isFiring()||weapon.isInBurst();
        var spec=weapon.getSpec();return spec!=null&&spec.getBurstSize()>1?weapon.isInBurst():weapon.isFiring();
    }
    static int pack(float angle,boolean disabled,boolean firing){
        if(!Float.isFinite(angle))throw new IllegalArgumentException("weapon angle");
        float normalized=((angle%360f)+360f)%360f;
        int rotation=((int)(normalized*16384f/360f))&16383;
        return (rotation<<2)|(disabled?1:0)|(firing?2:0);
    }
    static float angle(int bits){return (bits>>>2)*360f/16384f;}
    static boolean disabled(int bits){return (bits&1)!=0;}
    static boolean firing(int bits){return (bits&2)!=0;}
}
