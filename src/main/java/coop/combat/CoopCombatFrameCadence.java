package coop.combat;

/** One sample per rendered combat callback by default, with no catch-up burst. */
final class CoopCombatFrameCadence {
    private final int interval;
    private final long minimumMillis;
    private long lastAt=Long.MIN_VALUE, calls, sent;
    CoopCombatFrameCadence(){this(Integer.getInteger("coop.combat.syncFrameInterval",1));}
    CoopCombatFrameCadence(int interval){this(interval,0);}
    CoopCombatFrameCadence(int interval,long minimumMillis){this.interval=Math.max(1,Math.min(6,interval));this.minimumMillis=Math.max(0,minimumMillis);}
    boolean due(long now,boolean paused,boolean backlogged){
        if(now==lastAt)return false;
        if(lastAt!=Long.MIN_VALUE&&now>lastAt&&now-lastAt<minimumMillis)return false;
        if(lastAt!=Long.MIN_VALUE&&now>lastAt&&(paused||backlogged)&&now-lastAt<(paused?200:100))return false;
        if(!paused&&!backlogged&&calls++%interval!=0)return false;
        lastAt=now;sent++;return true;
    }
    void reset(){lastAt=Long.MIN_VALUE;calls=sent=0;}
    String statistics(){return "frameSyncInterval="+interval+" minimumSampleMillis="+minimumMillis+" frameSamples="+sent;}
}
