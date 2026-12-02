package coop.combat;
import com.fs.starfarer.api.combat.*;
/** Shared combat has one real-time clock; retain phase collision and per-ship effects. */
final class CoopCombatClock {
    static final String KEY="coop_shared_combat_clock";
    static void maintain(CombatEngineAPI engine){
        var stat=engine.getTimeMult();if(stat==null)return;
        stat.unmodify(KEY);
        float value=stat.getModifiedValue();
        if(Float.isFinite(value)&&value>0)stat.modifyMult(KEY,1f/value);
    }
    static void clear(CombatEngineAPI engine){if(engine!=null&&engine.getTimeMult()!=null)engine.getTimeMult().unmodify(KEY);}
}
