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
    public List<Card> view(String player){return actions.view(player);}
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
            return fingerprint.equals(rec.get("key"))?(String)rec.get("result"):"请求编号冲突";
        }
        var card=view(player).stream().filter(c->c.id.equals(id)).findFirst().orElse(null);
        if(card==null||!card.revision.equals(revision)||card.choices.stream().noneMatch(c->c.id.equals(option)))
            return "可用操作已变化，请刷新";
        if(receipts.size()>=32768)return "战役操作记录已满";
        String check="执行状态待核对";
        receipts.put(key,CoopNexCommandLedger.json(Map.of("key",fingerprint,"result",check)));
        String result=actions.execute(player,card,option);
        receipts.put(key,CoopNexCommandLedger.json(Map.of("key",fingerprint,"result",bounded(result,600))));
        return result;
    }
}
