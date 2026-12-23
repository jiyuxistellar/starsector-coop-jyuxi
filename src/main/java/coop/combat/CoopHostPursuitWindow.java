package coop.combat;

import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopNativeOptionConfirmation;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopNetStartupConfig;
import java.util.*;
import java.util.function.LongSupplier;

/** Host-participating return menu only. Never infer a battle outcome from a link failure. */
final class CoopHostPursuitWindow {
    static final String KEY="coop.career.pursuitChoiceExpiry.v1";
    private final LongSupplier clock;
    private final long grace;
    private Long deadline;
    private long observed=Long.MIN_VALUE;
    private String token="";
    private final Set<String> closed=new HashSet<>();
    CoopHostPursuitWindow(LongSupplier clock,long grace) {
        this.clock=clock;
        this.grace=Math.min(3600000L,Math.max(0,grace));
    }
    static long configured() {
        try { return CoopNetStartupConfig.fromSystemProperties().reconnectGraceMillis(); }
        catch (RuntimeException ex) { return CoopNetStartupConfig.DEFAULT_RECONNECT_GRACE_SECONDS*1000L; }
    }
    void bind(String handoff) { token=handoff; deadline=null; }
    private long now() { return observed=Math.max(observed,clock.getAsLong()); }
    void drop(String handoff,long until) {
        if (token.isEmpty() || !token.equals(handoff)) return;
        long start=now();
        long local=start>Long.MAX_VALUE-grace?Long.MAX_VALUE:start+grace;
        long first=Math.min(local,until);
        deadline=deadline==null?first:Math.min(deadline,first);
    }
    boolean disconnected(){return deadline!=null;}
    boolean expired(){return deadline!=null && now()>=deadline;}
    void renewed(){deadline=null;}

    static OptionId freeExit(OptionPanelAPI panel,Map<OptionId,Object> choices) {
        if (panel==null || panel.getOptionDataBeingConfirmed()!=null) return null;
        for (var id:List.of(OptionId.CONTINUE_LEAVE,OptionId.LET_THEM_GO)) {
            Object actual=choices.get(id);
            if ((actual==id || actual==OptionId.LEAVE) && panel.hasOption(actual)
                    && CoopNativeOptionConfirmation.canRelay(panel,actual)) return id;
        }
        return null;
    }

    boolean closed(Map<String,Object> data,String round) {
        return !round.isEmpty() && (closed.contains(round) || data!=null && data.get(KEY) instanceof Map<?,?> journal
                && journal.containsKey(round));
    }
    @SuppressWarnings("unchecked")
    boolean retire(Map<String,Object> data,String round,String owner,String handoff,String target,String state) {
        String key=round.isEmpty()?handoff:round;
        closed.add(key);
        if (data==null || key.isEmpty()) return false;
        var journal=(Map<String,String>)data.computeIfAbsent(KEY,k->new LinkedHashMap<String,String>());
        String record=CoopNexCommandLedger.json(List.of(round,owner,handoff,target,state));
        // A pre-callback receipt is a one-way fence. It is not proof of target disposition.
        if (state.equals("EXPIRED")) return journal.putIfAbsent(key,record)==null;
        return journal.replace(key,CoopNexCommandLedger.json(List.of(round,owner,handoff,target,"EXPIRED")),record);
    }
}
