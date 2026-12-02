package coop.combat;

import coop.config.CoopOptionsRegistry;
import coop.config.CoopOptionsStore;

/** Presentation fidelity only. Authority, lifecycle, hit events and ownership never depend on it. */
record CoopCombatSyncDetail(boolean ballistics,boolean missiles,boolean fighters) {
    static final CoopCombatSyncDetail PRECISE=new CoopCombatSyncDetail(true,true,true);
    static final CoopCombatSyncDetail LIGHT=new CoopCombatSyncDetail(false,false,false);
    static CoopCombatSyncDetail configured(){
        var options=CoopOptionsStore.system();
        return new CoopCombatSyncDetail(options.bool(CoopOptionsRegistry.ACCURATE_BALLISTICS),
                options.bool(CoopOptionsRegistry.ACCURATE_MISSILES),options.bool(CoopOptionsRegistry.ACCURATE_FIGHTERS));
    }
    long interval(CoopSharedCombatFrame.EntityKind kind){
        return switch(kind){case PROJECTILE->ballistics?0:150;case MISSILE->missiles?0:100;case FIGHTER->fighters?0:100;default->0;};
    }
    boolean nativeTransient(CoopSharedCombatFrame.EntityKind kind){return CoopCombatEntityStream.transientKind(kind)&&interval(kind)>0;}
    String statistics(){return "accurateBallistics="+ballistics+" accurateMissiles="+missiles+" accurateFighters="+fighters;}
}
