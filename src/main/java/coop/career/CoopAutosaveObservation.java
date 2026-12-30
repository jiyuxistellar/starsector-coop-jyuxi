package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopConnectionRole;
import coop.session.CoopSessionState;
import coop.util.CoopLog;
import java.lang.ref.WeakReference;

/** Local campaign-thread observer. No campaign storage, payloads, identifiers or extra business calls. */
public final class CoopAutosaveObservation {
    public enum Save { REQUEST, SKIPPED, CANCELLED, PERSONAL_WRITTEN, HOST_PUBLISHED, REFUSED, NO_RECEIPT, FAILED }
    enum Origin { PERIODIC, FIRST_OR_FORCED, RESUMED, EXPLICIT, NON_REFRESH }
    private enum Phase { OFF, ARMED, REQUESTED, PERSONAL, COLLECTING, AFTER_REFUSAL, ENDED, CANCELLED, UNKNOWN }
    private static final int LIMIT=160;
    private static final long WINDOW=180_000L;
    private static WeakReference<CoopAutosaveObservation> current=new WeakReference<>(null);
    private final CoopSessionState session;
    private WeakReference<SectorAPI> world=new WeakReference<>(null);
    private Object revision=new Object();
    private Phase phase=Phase.OFF;
    private long epoch, now, armedAt, sample;
    private int rows, drain;
    private boolean inTick, saving, released;
    boolean scheduled;
    private CoopConnectionRole role;

    CoopAutosaveObservation(CoopSessionState session){this.session=session;}
    private boolean live(){
        return phase==Phase.ARMED || phase==Phase.REQUESTED || phase==Phase.PERSONAL
                || phase==Phase.COLLECTING || phase==Phase.AFTER_REFUSAL;
    }
    private boolean valid(){
        return current.get()==this && epoch==session.lifecycleEpoch() && role==session.role()
                && world.get()!=null && world.get()==Global.getSector();
    }
    private void clear(Phase next){
        phase=next;
        revision=new Object();
        drain=rows=0;
        armedAt=0;
        released=false;
    }
    void detach(){
        if(current.get()==this)current.clear();
        world.clear();
        clear(Phase.OFF);
        inTick=saving=false;
    }
    private void log(String event){
        if(!live())return;
        if(!valid()){detach();return;}
        boolean limit=++rows>LIMIT;
        try {
            CoopLog.info(getClass(),"Coop autosave local seat="+(role==CoopConnectionRole.HOST?"H":"GUEST")
                    +" sample="+sample+" n="+rows+" phase="+phase+" "+(limit?"END UNKNOWN_LIMIT":event));
        } catch(RuntimeException | LinkageError ignored) { }
        if(limit)clear(Phase.UNKNOWN);
    }
    private void stop(String reason,Phase next){
        log("END "+reason);
        if(live())clear(next);
    }

    void tick(SectorAPI sector,long time,boolean guestSaving){
        try {
            if(current.get()!=this || world.get()!=sector || epoch!=session.lifecycleEpoch() || role!=session.role()){
                detach();
                if(sector==null || sector!=Global.getSector())return;
                role=session.role();
                epoch=session.lifecycleEpoch();
                world=new WeakReference<>(sector);
                current=new WeakReference<>(this);
            }
            now=time;
            inTick=true;
            saving=guestSaving;
            if(!live())return;
            if(now<armedAt || now-armedAt>=WINDOW){stop("UNKNOWN_WINDOW",Phase.UNKNOWN);return;}
            if(phase==Phase.PERSONAL && guestSaving){
                phase=Phase.COLLECTING;
                log("GUEST_SAVE_ACTIVE");
            } else if(phase==Phase.COLLECTING && !guestSaving)released=true;
        } catch(RuntimeException | LinkageError ignored){detach();}
    }
    void endTick(){
        try {
            if(inTick && released)stop("GUEST_SAVE_ENDED HOST_RESULT_UNKNOWN",Phase.ENDED);
            if(inTick && drain>0 && --drain==0)stop("POST_REFUSAL_WINDOW UNSEEN_RESULT_UNKNOWN",Phase.ENDED);
        } catch(RuntimeException | LinkageError ignored){detach();}
        inTick=false;
    }

    /** An individual file is never a verdict on the following room save. */
    public static void save(Save event){
        coop.presence.Flight.log("SAVE","PRE_BATTLE_AUTO","CALLBACK","INFO",event==null?"UNKNOWN":event.name(),"","","","");
        var o=current.get();
        if(o==null || !o.live())return;
        try {
            if(!o.valid()){o.detach();return;}
            if(event==Save.REQUEST || event==Save.SKIPPED){
                if(o.phase!=Phase.ARMED){o.stop("NEW_HANDOFF UNKNOWN",Phase.UNKNOWN);return;}
                o.phase=Phase.REQUESTED;
            }
            if(event==Save.CANCELLED){
                if(o.phase==Phase.REQUESTED || o.phase==Phase.PERSONAL || o.phase==Phase.COLLECTING)
                    o.stop("HANDOFF_CANCELLED",Phase.ENDED);
                return;
            }
            if(o.phase==Phase.ARMED){o.stop("UNKNOWN_START",Phase.UNKNOWN);return;}
            if(o.phase!=Phase.REQUESTED)return;
            switch(event){
                case REQUEST -> o.log("SAVE_REQUEST");
                case PERSONAL_WRITTEN -> {o.phase=Phase.PERSONAL;o.log("PERSONAL_WRITTEN HOST_RESULT_UNKNOWN");}
                case REFUSED -> {
                    if(o.role==CoopConnectionRole.HOST){
                        o.phase=Phase.AFTER_REFUSAL;
                        // The normal business callback can follow the refusal in a later frame.
                        o.drain=3;
                        o.log("REFUSED DISPATCH_NOT_YET_OBSERVED");
                    } else o.stop("PERSONAL_REFUSED",Phase.ENDED);
                }
                case FAILED, NO_RECEIPT -> o.stop(event.name(),Phase.UNKNOWN);
                default -> o.stop(event.name(),Phase.ENDED);
            }
        } catch(RuntimeException | LinkageError ignored){o.detach();}
    }

    boolean observingGuest(){return live() && phase!=Phase.ARMED && role==CoopConnectionRole.GUEST;}
    private static String category(String kind){
        return "SYNC".equals(kind)?"SYNC":"ACT".equals(kind)?"ACT":"OTHER";
    }
    void sent(String kind,Origin origin,boolean idle,boolean deferPoll,boolean due,
              String comparison,long seq,String decision){
        if(!observingGuest())return;
        try {
            boolean query=origin!=Origin.NON_REFRESH;
            log("DECISION kind="+category(kind)+" origin="+(due && origin==Origin.PERIODIC && !saving ? Origin.RESUMED : origin)+" saving="+(inTick?saving:"UNKNOWN")
                    +(query?" idle="+idle+" deferPoll="+deferPoll+" pendingPoll="+due+" comparison="+comparison:"")
                    +" result="+decision+" seq="+(seq<0?"NONE":seq));
        } catch(RuntimeException | LinkageError ignored){detach();}
    }

    // A scope is per invocation, including any nested work. Returning is not proof of an asset change.
    static final class Delivery {
        private final Object revision;
        private final String coordinate;
        boolean accepted, viewReturned;
        String reply="NOT_OBSERVED";
        private Delivery(Object revision,String coordinate){this.revision=revision;this.coordinate=coordinate;}
    }
    Delivery entered(String sender,String kind,long sequence,boolean parts){
        if(!live() || phase==Phase.ARMED || role!=CoopConnectionRole.HOST)return null;
        try {
            boolean sole=session.peerRegistry().snapshot().size()==1 && sender!=null && sender.equals(session.remotePlayerId());
            var d=new Delivery(revision,"source="+(sole?"SOLE_GUEST":"UNKNOWN")+" kind="+category(kind)
                    +" seq="+(parts?"UNKNOWN_PARTS":Long.toString(sequence)));
            log("BUSINESS_ENTRY "+d.coordinate);
            return d;
        } catch(RuntimeException | LinkageError ignored){detach();return null;}
    }
    void returned(Delivery d,boolean completed){
        if(d==null || d.revision!=revision)return;
        try {
            log("BUSINESS_EXIT "+d.coordinate+" reply="+d.reply+" viewReturned="+d.viewReturned+" result="
                    +(!completed?"INTERRUPTED":!d.accepted?"NOT_ADMITTED":"HANDLER_RETURNED"));
        } catch(RuntimeException | LinkageError ignored){detach();}
    }

    public record View(String status,String label,Object action) {}
    private record Button(Object revision,boolean cancel){
        @Override public String toString(){return "战前保存记录";}
    }
    public static View view(){
        var o=current.get();
        if(o==null || !o.valid() || o.role==CoopConnectionRole.NONE)return null;
        if(!o.live() && o.saving)return null;
        String status=switch(o.phase){
            case ARMED -> "等待下一次战前保存。仅记录本机，可随时取消。";
            case REQUESTED -> "正在记录本次战前保存。";
            case PERSONAL -> "个人档已写出，仍在等待共同保存。";
            case COLLECTING -> "正在采集，个人档不能证明共同保存已发布。";
            case AFTER_REFUSAL -> "共同保存被拒，正在记录后续处理。";
            case CANCELLED -> "已取消记录。";
            case ENDED -> "本次记录已结束。";
            case UNKNOWN -> "观察已停止，未记录的结果未知。";
            default -> "默认关闭。仅写本机日志，最多 3 分钟，房主与客席分别开启。";
        };
        return new View(status,o.live()?"取消战前保存记录":"仅记录下次战前保存",new Button(o.revision,o.live()));
    }
    public static boolean press(Object id){
        if(!(id instanceof Button b))return false;
        var o=current.get();
        if(o==null || b.revision!=o.revision || !o.valid())return true;
        if(b.cancel && o.live())o.stop("USER_CANCEL",Phase.CANCELLED);
        else if(!b.cancel && !o.live() && !o.saving){
            var fleet=Global.getSector().getPlayerFleet();
            if(fleet==null || fleet.getBattle()!=null)return true;
            o.clear(Phase.ARMED);
            o.armedAt=o.now;
            o.sample++;
            o.log("ARMED");
        }
        return true;
    }
}
