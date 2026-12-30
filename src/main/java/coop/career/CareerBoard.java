package coop.career;

import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Views and request receipts shared by the campaign-thread adapters. Save data uses scalar strings. */
public final class CareerBoard {
    public record Choice(String id, String label) {
        public Choice { word(id,160); word(label,320); }
        Map<String,Object> wire() {return Map.of("id",id,"label",label);}
    }
    public record Card(String id, int group, String title, String detail, String owner, String target,
                       String state, String revision, List<Choice> choices) {
        public Card {
            word(id,192); word(title,384); bounded(detail,2048); bounded(owner,160); bounded(target,200);
            word(state,80); word(revision,160);
            choices=List.copyOf(choices);
            if(group<1 || group>11 || choices.size()>32) throw new IllegalArgumentException("card bounds");
        }
        public static Card of(String id,int group,String title,String detail,String owner,String target,String state,
                              String identity,List<Choice> choices) {
            String revision=hash(CoopNexCommandLedger.json(List.of(id, identity, owner, target, state, detail,
                    choices.stream().map(Choice::wire).toList())));
            return new Card(id,group,title,detail,owner,target,state,revision,choices);
        }
        Map<String,Object> wire(){return Map.of("id",id,"group",group,"title",title,"detail",detail,"owner",owner,
                "target",target,"state",state,"revision",revision,"choices",choices.stream().map(Choice::wire).toList());}
        static Card parse(Map<String,Object> m){
            var options=new ArrayList<Choice>();
            for(var item:(List<?>)m.get("choices")){
                var c=CoopNexCommandLedger.map(item);
                options.add(new Choice((String)c.get("id"),(String)c.get("label")));
            }
            return new Card((String)m.get("id"),Math.toIntExact(((Number)m.get("group")).longValue()),
                    (String)m.get("title"),(String)m.get("detail"),(String)m.get("owner"),(String)m.get("target"),
                    (String)m.get("state"),(String)m.get("revision"),options);
        }
    }
    public interface Actions {
        List<Card> view(String player);
        String execute(String player, Card card, String option);
    }
    private final Map<String,Object> data;
    private final Actions actions;
    public CareerBoard(Map<String,Object> data,Actions actions){this.data=data;this.actions=actions;}
    public List<Card> view(String player){
        var cards=actions.view(player);
        if(coop.presence.Flight.on()&&cards!=null)try{
            // Only eager JDK containers: never walk a game-backed or lazy view.
            Class<?> t=cards.getClass();
            if(t==ArrayList.class||t==List.of().getClass()||t==List.of(0).getClass())
                for(Card c:cards)if(c!=null)coop.presence.Flight.observeCard(player,c.id,c.state,c.revision);
        }catch(RuntimeException|LinkageError ex){coop.presence.Flight.caught("CARD_VIEW_GAP","UNCHANGED",ex);}
        return cards;
    }
    static String hash(String raw){return UUID.nameUUIDFromBytes(raw.getBytes(StandardCharsets.UTF_8)).toString();}
    static String bounded(String value,int cap){
        if(value==null||value.length()>cap||value.indexOf('\0')>=0)throw new IllegalArgumentException("text bounds");
        return value;
    }
    static String word(String v,int cap){bounded(v,cap);if(v.isBlank())throw new IllegalArgumentException("empty key");return v;}
    @SuppressWarnings("unchecked")
    static Map<String,String> table(Map<String,Object> data,String key){
        Object v=data.computeIfAbsent("coop.career."+key+".v1",k->new LinkedHashMap<String,String>());
        if(!(v instanceof Map<?,?>))throw new IllegalStateException("invalid career save");
        return (Map<String,String>)v;
    }

    public String apply(String player,String request,String id,String revision,String option) {
        word(player,160);word(request,120);word(id,192);word(revision,160);word(option,160);
        var receipts=table(data,"requests");
        String key=hash(CoopNexCommandLedger.json(List.of(player,request)));
        String fingerprint=hash(CoopNexCommandLedger.json(List.of(id,revision,option)));
        String previous=receipts.get(key);
        if(previous!=null){
            var rec=CoopJson.parseObject(previous);
            boolean same=fingerprint.equals(rec.get("key"));
            trace(same?"ACT_REPLAY":"ACT_CONFLICT",player,request,id);
            String cached=same?(String)rec.get("result"):"请求编号冲突";
            evidence("ACT_RECEIPT","READ",same?"REPLAY":"CONFLICT",player,request,id,revision,option,cached);
            return cached;
        }
        var card=view(player).stream().filter(c->c.id.equals(id)).findFirst().orElse(null);
        if(card==null||!card.revision.equals(revision)||card.choices.stream().noneMatch(c->c.id.equals(option)))
            { evidence("ACT_RECEIPT","CHECK","STALE",player,request,id,revision,option,null);trace("ACT_STALE",player,request,id);return "可用操作已变化，请刷新";}
        String check="执行状态待核对";
        receipts.put(key,CoopNexCommandLedger.json(Map.of("key",fingerprint,"result",check)));
        evidence("ACT_RECEIPT","WRITE","PENDING_REVIEW",player,request,id,revision,option,check);
        String result;
        try {result=actions.execute(player,card,option);}
        catch(RuntimeException|LinkageError ex){
            coop.presence.Flight.caught("ACT_EXCEPTION","RETHROW",ex);throw ex;
        }
        evidence("ACT_EXECUTE","RETURN",coop.presence.Flight.outcome(result),player,request,id,revision,option,result);
        if(coop.presence.Flight.on())coop.presence.Flight.afterAct(player,id,request);
        receipts.put(key,CoopNexCommandLedger.json(Map.of("key",fingerprint,"result",bounded(result,600))));
        evidence("ACT_RECEIPT","WRITE","RECORDED",player,request,id,revision,option,result);
        trace("ACT_RECORDED",player,request,id);
        return result;
    }

    private static void evidence(String point,String stage,String reason,String player,String request,
                                 String id,String revision,String option,String result){
        if(!coop.presence.Flight.on())return;
        coop.presence.Flight.log("CAREER",point,stage,"INFO",reason,request,"",player,"",
                "target",coop.presence.Flight.hash("target",id),"sourceVersion",coop.presence.Flight.hash("rev",revision),
                "selection",coop.presence.Flight.hash("choice",option),"outcome",coop.presence.Flight.outcome(result),
                "sideEffect",stage.equals("RETURN")?"CALL_RETURNED":stage.equals("WRITE")?"RECEIPT_CHANGED":"EXECUTE_SKIPPED",
                "rebuildable",reason.equals("REPLAY")?"RECEIPT_ONLY":"UNKNOWN");
    }
    private static void trace(String stage,String player,String request,String id){
        if(coop.presence.Flight.on()||Boolean.getBoolean("coop.cutAudit"))
            coop.net.CoopCareerCutTrace.business(stage,player,Map.of("request",request,"id",id,"kind","ACT"));
    }
}
