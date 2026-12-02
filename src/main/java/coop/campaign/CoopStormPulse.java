package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.util.FlickerUtilV2;

/** Shared campaign-clock lightning, rendered/struck by the original terrain plugin.
 * No RPC applies damage. A fleet's owning game still resolves native damage and publishes its
 * normal hull/CR snapshot; mirrors must not roll another damage result or storm boost. */
public final class CoopStormPulse extends FlickerUtilV2 {
    private final long epoch,seed;
    private long lastBurst=Long.MIN_VALUE;
    private double lastTime=Double.NaN;
    private boolean peak,stopped;
    private float brightness,angle;
    CoopStormPulse(long epoch,long seed){this.epoch=epoch;this.seed=seed;}
    boolean matches(long epoch,long seed){return this.epoch==epoch&&this.seed==seed;}
    static long seed(long world,int i,int j){long x=world^((long)i<<32)^(j&0xffffffffL);x=(x^(x>>>30))*0xbf58476d1ce4e5b9L;x=(x^(x>>>27))*0x94d049bb133111ebL;return x^(x>>>31);}
    private double time(){var sector=Global.getSector();return sector==null||sector.getClock()==null?0:Math.max(0,sector.getClock().getElapsedDaysSince(epoch)*7d);}
    // Package-visible deterministic clock injection for simulation tests.
    void sample(double time){
        if(!Double.isFinite(time)||time<0||Double.compare(time,lastTime)==0)return;
        if(!Double.isNaN(lastTime)&&time<lastTime){peak=false;return;}
        double period=1.5+((seed>>>8)&1023)/1024d*2,offset=(seed&1023)/1024d*period;
        long burst=(long)Math.floor((time+offset)/period);double within=(time+offset)-burst*period;
        peak=!stopped&&!Double.isNaN(lastTime)&&time>lastTime&&burst!=lastBurst&&within<.25;
        brightness=stopped?0:(float)Math.max(0,1-within/.25);
        angle=(seed(seed,(int)burst,(int)(burst>>>32))&0xffffff)*360f/0x1000000;
        lastBurst=burst;lastTime=time;
    }
    @Override public void advance(float amount){sample(time());if(amount<=0)peak=false;}
    @Override public float getBrightness(){return brightness;}
    @Override public float getAngle(){return angle;}
    @Override public boolean isPeakFrame(){return peak;}
    @Override public float getWait(){return 0;}
    @Override public int getNumBursts(){return stopped?0:1;}
    @Override public void newBurst(){ /* shared clock, never restart from a received snapshot */ }
    @Override public void newWait(){ }
    @Override public void setWait(float wait){ }
    @Override public void setNumBursts(int count){ }
    @Override public void stop(){stopped=true;brightness=0;peak=false;}
}
