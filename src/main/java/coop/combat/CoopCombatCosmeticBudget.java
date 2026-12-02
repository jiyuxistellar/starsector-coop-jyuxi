package coop.combat;

/** Local-only admission of repeated hit particles. Critical beams, mines, deaths and state application are untouched. */
final class CoopCombatCosmeticBudget {
    private long last=-1,goodSince=-1;private double interval=16;private int slow;private boolean reduced;
    void frame(long now,boolean paused){
        if(last<0||now<=last||now-last>500||paused){last=now;goodSince=-1;return;}
        long dt=now-last;last=now;interval=interval*.9+dt*.1;
        if(interval>35){goodSince=-1;if(++slow>=12)reduced=true;}
        else if(interval<25){slow=0;if(goodSince<0)goodSince=now;if(now-goodSince>=2000)reduced=false;}
        else goodSince=-1;
    }
    int duplicateHitIntervalMillis(){return reduced?80:0;}
    void reset(){last=-1;goodSince=-1;interval=16;slow=0;reduced=false;}
    String statistics(){return "reducedDuplicateHitParticles="+reduced;}
}
