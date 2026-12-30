package coop.net;

import java.util.Map;
import java.util.function.Supplier;
import coop.util.CoopLog;
import static coop.util.CoopCutTrace.tag;

/** Optional evidence only. No body, lease, free-form kind or cleartext business key. */
public final class CoopCareerCutTrace {
    private CoopCareerCutTrace() {}
    private static final String[] FIELDS={"request","id","revision","choice","dockMarket","dockMode",
            "asset","result","effect","body","state","snapshotPart","owner","hostSequence"};
    private static String key(Object value){return value instanceof String s?tag(s):"-";}
    private static long number(Object value){return value instanceof Long n?n:-1;}
    private static String fields(Map<String,Object> body){
        StringBuilder mask=new StringBuilder();
        for(String name:FIELDS)mask.append(body.containsKey(name)?'1':'0');
        String kind=body.get("kind") instanceof String s?s:"";
        String label=switch(kind){
            case "SYNC","ACT","ACK","PAGE","EFFECT","EFFECT_ACK" -> kind;
            default -> tag(kind);
        };
        return " kind="+label+" bits="+mask+" request="+key(body.get("request"))+" op="+key(body.get("id"))
                +" dock="+key(body.get("dockMarket"))+" effect="+key(body.get("effect"))
                +" result="+key(body.get("result"))+" owner="+key(body.get("owner"))
                +" probe="+number(body.get("hostSequence"))+" batch="+number(body.get("batch"))
                +" offset="+number(body.get("snapshotPart"))+" total="+number(body.get("total"));
    }
    public static void event(String stage,Supplier<String> detail){
        if(!Boolean.getBoolean("coop.cutAudit"))return;
        try {
            CoopLog.info(CoopCareerCutTrace.class,"Coop observation "+stage+" ns="+System.nanoTime()
                    +" utcMs="+System.currentTimeMillis()+" "+detail.get());
        } catch(RuntimeException|LinkageError unavailable){
            // Diagnostics must not decide admission, execution or publication.
        }
    }
    public static void business(String stage,String seat,Map<String,Object> body){
        if(coop.presence.Flight.on())try{fieldsAt(stage,seat,body,-1,-1,"",false);}catch(RuntimeException|LinkageError ex){coop.presence.Flight.caught("CAREER_OBSERVE","NO_METADATA",ex);}
        event(stage,()->"seat="+tag(seat)+fields(body));
    }
    // This path only observes already available local envelope coordinates.
    static void local(String stage,CoopMessages.Message msg,CoopPeerLink peer){
        if(!coop.presence.Flight.on() || msg==null)return;
        try{
            switch(msg.type()){
                case CAREER,SAVE_CUT_REQUEST,SAVE_CUT_REPLY,SAVE_CHECKPOINT,SAVE_CHECKPOINT_RESULT ->
                    record(stage,msg,peer==null?-1:peer.attachGeneration(),peer==null?-1:peer.slot(),peer==null?null:peer.senderId());
                default -> {}
            }
        }catch(RuntimeException|LinkageError ex){coop.presence.Flight.caught("LOCAL_QUEUE","METADATA_UNAVAILABLE",ex);}
    }
    public static void wire(String stage,CoopMessages.Message msg,long generation,int slot,String peer){
        if(coop.presence.Flight.on()&&msg!=null&&(msg.type()==CoopMessages.Type.CAREER||msg.type()==CoopMessages.Type.SAVE_CUT_REQUEST||msg.type()==CoopMessages.Type.SAVE_CUT_REPLY))record(stage,msg,generation,slot,peer);
        if(msg==null || (msg.type()!=CoopMessages.Type.CAREER && msg.type()!=CoopMessages.Type.SAVE_CUT_REQUEST
                && msg.type()!=CoopMessages.Type.SAVE_CUT_REPLY) || !Boolean.getBoolean("coop.cutAudit"))return;
        event(stage,()->{
            String info=" decode=unavailable";
            try {
                String json=msg.payloadJson();
                if(CoopReliableTextParts.isPart(msg)){
                    // The writer emits metadata before the base64 data field. Never copy
                    // or parse the data itself for diagnostics, including full-size parts.
                    String prefix=json.substring(0,Math.min(512,json.length()));
                    int end=prefix.indexOf(",\"data\":\"");
                    if(end>0)info=fields(CoopJson.parseObject(prefix.substring(0,end)+"}"));
                }else if(json.length()<=262144)info=fields(CoopJson.parseObject(json));
            } catch(RuntimeException malformed){ /* retain the envelope coordinates */ }
            return "session="+tag(msg.sessionId())+" from="+tag(msg.senderId())+" peer="+tag(peer)
                    +" gen="+generation+" slot="+slot+" seq="+msg.seq()+" type="+msg.type()+info;
        });
    }

    private static String field(Map<String,Object> body,String k){return body.get(k) instanceof String s?s:"";}
    private static Object numeric(Map<String,Object> body,String k){return body.get(k) instanceof Number n?n.longValue():null;}
    private static String category(String kind){
        return switch(kind){
            case "SYNC","ACT","ACK","PAGE","EFFECT","EFFECT_ACK","PERSONAL_SURVEYS" -> kind;
            default -> kind.isEmpty()?"UNKNOWN":"OTHER";
        };
    }
    private static void fieldsAt(String stage,String player,Map<String,Object> body,long seq,long generation,String room,boolean block){
        String kind=field(body,"kind");
        coop.presence.Flight.log("CAREER","CAREER_FIELDS",stage,block?"HOLD":"INFO",category(kind),field(body,"request"),"",player,"",
                "tx",coop.presence.Flight.hash("op",coop.presence.Flight.message(room,player,seq)),"conn",generation,"seq",seq,"room",coop.presence.Flight.hash("room",room),"subtype",category(kind),"observed",coop.presence.Flight.hash("subtype",kind),
                "target",coop.presence.Flight.hash("target",field(body,"id")),"revision",coop.presence.Flight.hash("rev",field(body,"revision")),
                "selection",coop.presence.Flight.hash("choice",field(body,"choice")),"owner",coop.presence.Flight.hash("actor",field(body,"owner")),
                "opResultPresent",body.containsKey("result"),"assetField",body.containsKey("asset"),"effects",body.containsKey("effect"),
                "batch",numeric(body,"batch"),"offset",numeric(body,"snapshotPart"),"total",numeric(body,"total"),
                "sideEffect",stage.equals("ACT_REPLAY")||stage.equals("ACT_CONFLICT")||stage.equals("ACT_STALE")?"EXECUTE_SKIPPED":"UNKNOWN",
                "rebuild",stage.equals("ACT_REPLAY")?"REQUEST_RECEIPT":"UNKNOWN");
    }
    public static void parsed(String stage,String player,Map<String,Object> body,CoopMessages.Message msg) {
        if(!coop.presence.Flight.on())return;
        try{fieldsAt(stage,player,body,msg.seq(),-1,msg.sessionId(),false);}
        catch(RuntimeException|LinkageError ex){coop.presence.Flight.caught("FIELDS_GAP","NO_METADATA",ex);}
    }
        static void record(String stage,CoopMessages.Message msg,long generation,int slot,String peer){
        if(!coop.presence.Flight.on())return;
        try{
            boolean block=stage.endsWith("_BLOCK")||stage.equals("TX_REFUSED")||stage.equals("TX_NO_TARGET");
            boolean career=msg.type()==CoopMessages.Type.CAREER;
            String who=msg.senderId();
            coop.presence.Flight.log(career?"CAREER":"SAVE","LOCAL_ENVELOPE",stage,block?"HOLD":"INFO",msg.type().name(),coop.presence.Flight.message(msg.sessionId(),who,msg.seq()),"",who,"",
                     "peer",coop.presence.Flight.hash("actor",peer),"room",coop.presence.Flight.hash("room",msg.sessionId()),"conn",generation,"slot",slot,"seq",msg.seq());
            // Envelope only. Subtype comes from the creator or the normal decoder when it runs.
        }catch(RuntimeException|LinkageError ex){coop.presence.Flight.caught("META_READ","NO_METADATA",ex);}
    }
}
