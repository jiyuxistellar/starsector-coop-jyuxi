package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopConnectionRole;
import coop.session.CoopSessionState;
import coop.util.CoopLog;
import java.lang.ref.WeakReference;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One local host bridge, one explicit choice, one newly bound round. No campaign storage. */
public final class CoopCrObservation {
    private static volatile WeakReference<CoopCrObservation> current=new WeakReference<>(null);
    private enum State { OFF, READY, ACTIVE, CANCELLED, ENDED, TOO_LATE }
    private final CoopSessionState session;
    private final BooleanSupplier busy, attached;
    private final Consumer<Boolean> install;
    private State state=State.OFF;
    private Object revision=new Object();
    private long epoch;
    private String player;
    private WeakReference<SectorAPI> sector=new WeakReference<>(null);
    private WeakReference<BattleAPI> battle=new WeakReference<>(null);
    private CoopEncounterRecovery.Round round;

    public CoopCrObservation(CoopSessionState session,BooleanSupplier busy,Consumer<Boolean> install,BooleanSupplier attached) {
        this.session=session;
        this.busy=busy;
        this.install=install;
        this.attached=attached;
        var old=current.get();
        if(old!=null)old.close();
        current=new WeakReference<>(this);
    }

    private boolean live(){return state==State.READY || state==State.ACTIVE;}
    private boolean samePlayer(){
        return current.get()==this && session.role()==CoopConnectionRole.HOST
                && epoch==session.lifecycleEpoch() && Objects.equals(player,session.localPlayerId())
                && sector.get()!=null && sector.get()==Global.getSector();
    }
    private void change(State next){
        state=next;
        revision=new Object();
        try { CoopLog.info(getClass(),"Coop CR local state="+next+" attached="+attached.getAsBoolean()); }
        catch(RuntimeException | LinkageError ignored){ }
    }
    private void stop(State next){
        if(!live())return;
        if(round!=null){
            if(round.trace!=null && round.trace.input!=null)round.trace.input.finish();
            round.trace=null;
        }
        round=null;
        battle.clear();
        sector.clear();
        player=null;
        try {install.accept(false);} catch(RuntimeException | LinkageError ignored){ }
        change(next);
    }
    public void reset(){
        stop(State.ENDED);
        revision=new Object();
        state=State.OFF;
    }
    public void close(){
        reset();
        if(current.get()==this)current.clear();
    }
    /** A local scene can end without ever acquiring an eligible recovery binding. */
    public void unboundEnd(){if(state==State.READY)stop(State.ENDED);}

    public record View(String status,String label,Object action) {}
    private record Action(Object revision, long epoch, String player, boolean cancel) {
        @Override public String toString(){return "战备记录";}
    }
    public static View view(){
        var c=current.get();
        if(c==null)return null;
        try {
            if(c.live()&&!c.samePlayer())c.stop(State.ENDED);
            if(c.session.role()!=CoopConnectionRole.HOST)return null;
            if(c.state==State.ACTIVE)return new View("正在记录本轮，返回后自动结束。","",null);
            boolean cancel=c.state==State.READY;
            if(!cancel && c.busy.getAsBoolean())return new View("本场已开始，不能中途开启记录。","",null);
            var text=switch(c.state){
                case READY -> "已就绪，下一场只记录本机战备，结束后自动关闭。";
                case ENDED -> "记录已结束，当前关闭。";
                case TOO_LATE -> "本场未记录。请在下一次接战前开启。";
                case CANCELLED -> "已取消，当前关闭。";
                default -> "默认关闭。仅写入本机日志，不改变战备或保存规则。";
            };
            return new View(text,cancel?"取消战备记录":"仅记录下一场战备",
                    new Action(c.revision,c.session.lifecycleEpoch(),c.session.localPlayerId(),cancel));
        } catch(RuntimeException | LinkageError ignored){return null;}
    }
    public static boolean press(Object button){
        if(!(button instanceof Action a))return false;
        var c=current.get();
        if(c==null || c.revision!=a.revision)return true;
        try {
            if(a.cancel){if(c.state==State.READY)c.stop(State.CANCELLED);return true;}
            if(c.live() || c.busy.getAsBoolean() || c.session.role()!=CoopConnectionRole.HOST
                    || a.epoch!=c.session.lifecycleEpoch() || a.player==null
                    || !a.player.equals(c.session.localPlayerId()))return true;
            var world=Global.getSector();
            var fleet=world==null?null:world.getPlayerFleet();
            if(fleet==null)return true;
            if(fleet.getBattle()!=null){c.change(State.TOO_LATE);return true;}
            c.epoch=a.epoch;
            c.player=a.player;
            c.sector=new WeakReference<>(world);
            c.install.accept(true);
            if(c.attached.getAsBoolean())c.change(State.READY);
            else c.install.accept(false);
        } catch(RuntimeException | LinkageError ignored){c.stop(State.ENDED);}
        return true;
    }

    static void bound(CoopSessionState session,BattleAPI battle,CoopEncounterRecovery.Binding binding,boolean fresh){
        var c=current.get();
        if(c==null || c.session!=session || !c.live())return;
        try {
            if(!c.samePlayer() || !binding.host || binding.sector!=c.sector.get() || binding.epoch!=c.epoch
                    || !Objects.equals(c.player,binding.local) || !c.attached.getAsBoolean()){
                c.stop(State.ENDED);return;
            }
            if(c.state==State.ACTIVE){
                if(c.round!=binding.current || c.battle.get()!=battle)c.stop(State.ENDED);
                return;
            }
            if(!fresh || binding.current.players.size()<2){c.stop(State.ENDED);return;}
            c.battle=new WeakReference<>(battle);
            c.round=binding.current;
            c.round.trace=new CoopCrTrace(binding.current.players.size()==2);
            c.change(State.ACTIVE);
        }catch(RuntimeException | LinkageError ignored){c.stop(State.ENDED);}
    }
    static CoopCrTrace active(){
        var c=current.get();
        if(c==null || c.state!=State.ACTIVE)return null;
        try {if(c.samePlayer() && c.battle.get()!=null)return c.round.trace;}
        catch(RuntimeException | LinkageError ignored){ }
        c.stop(State.ENDED);
        return null;
    }
    static boolean owns(CoopCrTrace token,BattleAPI observed){
        var c=current.get();
        return token!=null && c!=null && c.round!=null && c.round.trace==token
                && observed!=null && c.battle.get()==observed;
    }
    static void returned(CoopCrTrace token, BattleAPI observed){
        var c=current.get();
        if(c!=null && owns(token,observed))c.stop(State.ENDED);
    }
    static void release(CoopSessionState session,BattleAPI battle){
        var c=current.get();
        if(c!=null && c.session==session && battle!=null && c.battle.get()==battle)c.stop(State.ENDED);
    }
}
