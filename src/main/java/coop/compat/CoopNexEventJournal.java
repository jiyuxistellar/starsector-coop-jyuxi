package coop.compat;

import coop.net.CoopJson;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.*;

/** Durable facts, not reward instructions. Acknowledgement never mutates native assets. */
public final class CoopNexEventJournal {
    public static final String HOST_KEY="coop.nex.events.host.v1", GUEST_KEY="coop.nex.events.guest.v1";
    public static final int MAX_EVENTS=8192, PAGE_SIZE=12;
    public record Event(long index,String domain,String id,String label,String result) {
        public Event {
            if(index<=0)throw new IllegalArgumentException("event index");
            text(domain,48);text(id,160);text(label,240);text(result,1024);
            if(domain.isBlank()||id.isBlank())throw new IllegalArgumentException("event identity");
        }
        public Map<String,Object> data(){return Map.of("index",index,"domain",domain,"id",id,"label",label,"result",result);}
        public static Event from(Object raw){var m=map(raw);return new Event(number(m,"index"),str(m,"domain"),str(m,"id"),str(m,"label"),str(m,"result"));}
    }
    private final Map<String,Object> saved;
    private final boolean host;
    private String stream="";
    private final List<Event> events=new ArrayList<>();
    private final List<String> checkpoints=new ArrayList<>();
    public CoopNexEventJournal(Map<String,Object> saved,boolean host){
        this.saved=Objects.requireNonNull(saved);this.host=host;
        Object raw=saved.get(host?HOST_KEY:GUEST_KEY);
        if(raw!=null){
            if(!(raw instanceof String s))throw new IllegalStateException("invalid event journal");
            var root=CoopJson.parseObject(s);stream=identity(str(root,"stream"));
            if(!(root.get("events") instanceof List<?> rows)||rows.size()>MAX_EVENTS)throw new IllegalStateException("event journal cap");
            for(Object row:rows){Event e=Event.from(row);if(e.index()!=events.size()+1L)throw new IllegalStateException("event journal gap");events.add(e);}
        }else if(host){stream=UUID.randomUUID().toString();persist();}
    }
    private static String identity(String value){text(value,160);if(value.isBlank())throw new IllegalArgumentException("empty stream");return value;}
    private void persist(){saved.put(host?HOST_KEY:GUEST_KEY,json(Map.of("stream",stream,"events",events.stream().map(Event::data).toList())));}
    public String stream(){return stream;}
    public long cursor(){return events.size();}
    public List<Event> events(){return List.copyOf(events);}
    public Event append(String domain,String id,String label,String result){
        if(!host)throw new IllegalStateException("guest cannot append host facts");
        Event proposed=new Event(events.size()+1L,domain,id,label,result);
        // A corrected final result is a new fact; identical repeated scans are not.
        for(int i=events.size()-1;i>=0;i--){Event old=events.get(i);if(old.domain().equals(domain)&&old.id().equals(id)){
            if(old.label().equals(label)&&old.result().equals(result))return old;break;
        }}
        if(events.size()>=MAX_EVENTS)throw new IllegalStateException("事件记录已满，停止新增并保留旧记录，请导出检查");
        events.add(proposed);persist();return proposed;
    }
    public String token(long cursor){
        if(cursor<0||cursor>events.size())throw new IllegalArgumentException("cursor range");
        while(checkpoints.size()<=cursor){int index=checkpoints.size();String body=index==0?stream:checkpoints.get(index-1)+"\n"+json(events.get(index-1).data());checkpoints.add(digest(body));}
        return checkpoints.get((int)cursor);
    }
    private static String digest(String body){
        try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }
    public boolean validCursor(String stream,long cursor,String token){return this.stream.equals(stream)&&cursor>=0&&cursor<=events.size()&&token(cursor).equals(token);}
    public Map<String,Object> page(long cursor){
        if(!host||cursor<0||cursor>events.size())throw new IllegalArgumentException("page cursor");
        int end=(int)Math.min(events.size(),cursor+PAGE_SIZE);
        return Map.of("stream",stream,"base",cursor,"baseToken",token(cursor),"events",events.subList((int)cursor,end).stream().map(Event::data).toList());
    }
    /** Validate the entire page before committing any row. Wrong streams never overwrite saves. */
    public void receive(Map<String,Object> page){
        if(host)throw new IllegalStateException("host cannot receive authoritative events");
        String incoming=identity(str(page,"stream"));long base=number(page,"base");
        if(!(page.get("events") instanceof List<?> rows)||rows.size()>PAGE_SIZE)throw new IllegalArgumentException("event page cap");
        if(!stream.isEmpty()&&!stream.equals(incoming))throw new IllegalStateException("事件来源已变化，请核对双方战役存档");
        if(base>events.size())throw new IllegalArgumentException("event gap");
        String expected;
        if(stream.isEmpty()){
            if(base!=0||!events.isEmpty())throw new IllegalArgumentException("new stream must start at zero");
            // Check the empty-stream checkpoint without mutating this journal.
            var temporary=new CoopNexEventJournal(new HashMap<>(),true);temporary.stream=incoming;expected=temporary.token(0);
        }else expected=token(base);
        if(!expected.equals(str(page,"baseToken")))throw new IllegalArgumentException("event checkpoint mismatch");
        List<Event> append=new ArrayList<>();long index=base;
        for(Object raw:rows){Event e=Event.from(raw);if(e.index()!=++index)throw new IllegalArgumentException("non-contiguous page");
            if(e.index()<=events.size()){if(!events.get((int)e.index()-1).equals(e))throw new IllegalStateException("原生事件历史发生分叉，禁止覆盖已保存结果");}
            else append.add(e);
        }
        if(events.size()+append.size()>MAX_EVENTS)throw new IllegalStateException("event inbox full");
        stream=incoming;events.addAll(append);persist();
    }
}
