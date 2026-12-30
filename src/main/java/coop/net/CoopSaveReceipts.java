package coop.net;

import java.util.*;

/** Latest host publication only. No mutation of asset or reward ledgers.
 * A published host file and a complete set of personal files are distinct facts. */
final class CoopSaveReceipts {
    private final String room, request;
    private final Map<String,String> bindings=new TreeMap<>(), states=new TreeMap<>();
    private long number;
    CoopSaveReceipts(String room,String request,Map<String,CoopSaveExchange.Seat> seats) {
        this.room=room;this.request=request;
        seats.forEach((id,seat)->bindings.put(id,CoopSaveExchange.binding(request,id,seat.lease())));
    }
    void sent(long id) {
        if(number!=0 || id<=0) throw new IllegalStateException("共同保存发布序号无效");
        number=id;
        if(coop.presence.Flight.on()) for(String seat:bindings.keySet()) coop.presence.Flight.log("SAVE","EXPECTED_SEAT","REGISTER","INFO","PERSONAL_PENDING",request,"",seat,"","id",id,"expected",bindings.size());
    }
    boolean matches(String session,String batch,String player,String bind){
        return number>0 && room.equals(session) && request.equals(batch)
            && player!=null && bind!=null && bind.equals(bindings.get(player));
    }
    boolean open(String player) {
        return !states.containsKey(player) || CoopMessages.CHECKPOINT_RESULT_DEFERRED.equals(states.get(player));
    }
    long number(){return number;}
    boolean record(String session,String batch,long id,String player,String bind,String outcome){
        if(!matches(session,batch,player,bind) || number!=id || !open(player)
                || outcome.equals(states.get(player))
                || !(CoopMessages.CHECKPOINT_RESULT_DEFERRED.equals(outcome)
                    || CoopMessages.CHECKPOINT_RESULT_ABANDONED.equals(outcome)
                    || CoopMessages.CHECKPOINT_RESULT_SAVED.equals(outcome))) return false;
        states.put(player,outcome);
        coop.presence.Flight.log("SAVE","PERSONAL_RESULT","WRITE","INFO",coop.presence.Flight.saveOutcome(outcome),request,"",player,"","checkpoint",id,"outcome",coop.presence.Flight.saveOutcome(outcome),"recorded",states.size(),"expected",bindings.size());
        return true;
    }
    boolean complete(){
        return !bindings.isEmpty() && bindings.keySet().stream()
                .allMatch(id->CoopMessages.CHECKPOINT_RESULT_SAVED.equals(states.get(id)));
    }
}
