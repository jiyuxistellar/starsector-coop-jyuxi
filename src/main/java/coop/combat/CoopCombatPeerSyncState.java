package coop.combat;
import java.util.*;
/** One authenticated recipient, one battle/authority epoch. Ages use the local injected clock; cross-peer progress uses authority simulation only. */
final class CoopCombatPeerSyncState {
 enum Mode { NORMAL, REDUCED, RECOVERING, HELD }
 final String player,peerId,lease,session,battle,epoch;long producedAt,lastSent,remoteReceivedLocal,remoteAppliedLocal;
 Mode mode=Mode.NORMAL;long appliedTick=-1,receivedTick=-1,eventAck,baselineVersion,appliedSim,lastReport,lastApplied,nextSend;
 long queueAge,queueBytes,lag,replacements,baselineAttempts,lastRecovery,delivered,windowStart,windowSent;
 long reportedP50,reportedP95,reportedP99,baselineRecoveries;int normalInterval=33;int queueDepth,bad,good;String recoveryToken="",failure="";
 String recoveryTrigger="";long recoveryTriggerAt;
 private final long[] application=new long[128];private int samples,cursor;
 CoopCombatPeerSyncState(String player,String lease,String session,String battle,String epoch){this.player=Objects.requireNonNull(player);this.peerId=player;this.lease=Objects.requireNonNull(lease);this.session=session;this.battle=battle;this.epoch=epoch;}
 void report(long received,long applied,long sim,long authoritySim,long oldest,int depth,long bytes,long event,long applicationUs,long now){
  if(applied<appliedTick||received<applied||sim<0||oldest<0||depth<0||bytes<0)return;
  if(applied>appliedTick)lastApplied=now;appliedTick=applied;receivedTick=received;appliedSim=sim;lastReport=now;queueAge=oldest;queueDepth=depth;queueBytes=bytes;eventAck=Math.max(eventAck,event);
  lag=Math.max(0,authoritySim-sim);application[(cursor++&127)]=Math.max(0,applicationUs);samples=Math.min(application.length,samples+1);
  boolean slow=lag>300||queueAge>200||depth>64||percentile(.95)>8000;
  if(slow){good=0;bad++;if(mode==Mode.NORMAL&&bad>=2)mode=Mode.REDUCED;}else if(lag<120&&queueAge<80&&depth<16){bad=0;good++;if(mode==Mode.NORMAL&&normalInterval>33&&good>=4){normalInterval=normalInterval>50?50:33;good=0;}}
 }
 boolean needsBaseline(long now){return mode!=Mode.HELD&&(lag>1000||queueAge>1000||lastReport>0&&now-lastApplied>3000)&&now-lastRecovery>=2000;}
 boolean wantsNormal(){return mode==Mode.REDUCED&&good>=4;}
 boolean due(long now,boolean congested){long interval=mode==Mode.NORMAL?normalInterval:mode==Mode.REDUCED?100:250;if(congested)interval=Math.max(interval,100);if(mode==Mode.HELD||now<nextSend)return false;nextSend=now+interval;if(windowStart==0)windowStart=now;return true;}
 long percentile(double p){if(samples==0)return 0;var copy=Arrays.copyOf(application,samples);Arrays.sort(copy);return copy[Math.min(samples-1,(int)Math.ceil(samples*p)-1)];}
 void beginBaseline(String token,long now){good=bad=0;if(now-lastRecovery>30000)baselineAttempts=0;if(++baselineAttempts>3){mode=Mode.HELD;failure="baseline retry limit";return;}mode=Mode.RECOVERING;lastRecovery=now;recoveryToken=token;baselineVersion++;}
 void committed(String token,long cutEvent,boolean normal,long now){if(!token.equals(recoveryToken)||mode!=Mode.RECOVERING)return;eventAck=Math.max(eventAck,cutEvent);mode=normal?Mode.NORMAL:Mode.REDUCED;normalInterval=normal?66:33;baselineRecoveries++;baselineAttempts=0;failure="";lastApplied=now;good=bad=0;recoveryToken="";}
}
