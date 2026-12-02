package coop.combat;

/** Wall-clock stream watchdog; short jitter is handled by native motion, not by this guard. */
final class CoopCombatStreamHealth {
    static final long STALL_MILLIS=2_000;
    private long started=-1;
    boolean update(boolean active,boolean connected,long receivedAt,long now){
        if(!active){reset();return false;}
        if(started<0)started=now;
        long reference=receivedAt>0?receivedAt:started;
        return !connected||now>=reference&&now-reference>=STALL_MILLIS;
    }
    void reset(){started=-1;}
}
