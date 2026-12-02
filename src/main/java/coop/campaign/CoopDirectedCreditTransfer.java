package coop.campaign;

import coop.net.CoopMessages;
import java.util.*;
import org.json.JSONObject;

/** Addressed gifts. Host routes; only the named recipient credits, and only an application receipt
 * completes the gift. A lost transport ACK never authorizes a speculative refund. */
public final class CoopDirectedCreditTransfer {
    public record Recipient(String playerId,String name) {
        public Recipient{playerId=coop.util.CoopText.requireText(playerId,"playerId");name=name==null||name.isBlank()?playerId:name.trim();}
        public String label(){return name+"（"+playerId+"）";}
    }
    public interface Context {
        String localId(); String hostId(); boolean host(); boolean active();
        List<Recipient> players(); boolean online(String id);
        String mintId(); boolean send(String recipient,Envelope envelope);
        long now();
    }
    public record Envelope(String ledgerId,String from,String to,int amount,String stage) {
        public Envelope {
            for(String s:List.of(ledgerId,from,to))if(s==null||s.isBlank()||s.length()>256)throw new IllegalArgumentException("invalid transfer identity");
            if(from.equals(to)||amount<=0||amount>CoopCreditTransfer.MAX_AMOUNT
                    ||!Set.of("REQUEST","DELIVER","APPLIED","COMMITTED","REJECTED").contains(stage))throw new IllegalArgumentException("invalid directed transfer");
        }
        Envelope stage(String next){return new Envelope(ledgerId,from,to,amount,next);}
        boolean same(Envelope other){return other!=null&&ledgerId.equals(other.ledgerId)&&from.equals(other.from)&&to.equals(other.to)&&amount==other.amount;}
        String json(){try{return new JSONObject().put("directed",1).put("ledgerId",ledgerId).put("reason","gift").put("from",from).put("to",to).put("amount",0).put("transferAmount",amount).put("stage",stage).toString();}catch(Exception e){throw new IllegalArgumentException(e);}}
        static Envelope parse(String json){try{var j=new JSONObject(json);if(j.getInt("directed")!=1)throw new IllegalArgumentException("unsupported transfer");if(j.getLong("amount")!=0)throw new IllegalArgumentException("legacy grant cannot be directed");long amount=Long.parseLong(j.get("transferAmount").toString());if(amount<=0||amount>CoopCreditTransfer.MAX_AMOUNT)throw new IllegalArgumentException("invalid amount");return new Envelope(j.getString("ledgerId"),j.getString("from"),j.getString("to"),(int)amount,j.getString("stage"));}catch(Exception e){throw new IllegalArgumentException("invalid directed transfer",e);}}
    }
    public static boolean directed(CoopMessages.Message message){return message.type()==CoopMessages.Type.CREDITS_GRANT&&message.payloadJson().contains("\"directed\"");}
    public static CoopMessages.Message message(String session,long sequence,long now,Envelope e){return new CoopMessages.Message(CoopMessages.Type.CREDITS_GRANT,session,sequence,now,e.json());}
    private static final int CAP=4096;
    private final CoopCreditTransfer.Engine engine;
    private final Context context;
    private final Map<String,String> fallback=new LinkedHashMap<>();
    private long retryAt;
    private int retryCursor;
    CoopDirectedCreditTransfer(CoopCreditTransfer.Engine engine,Context context){this.engine=engine;this.context=context;}
    private Map<String,String> journal(){var map=engine.creditJournal(context.localId());return map==null?fallback:map;}
    private Envelope get(String prefix,String id){String raw=journal().get(prefix+id);return raw==null?null:Envelope.parse(raw);}
    private void put(String prefix,Envelope e){journal().put(prefix+e.ledgerId(),e.json());}
    private boolean full(String prefix){return journal().keySet().stream().filter(k->k.startsWith(prefix)).count()>=CAP;}
    public List<Recipient> recipients(){
        if(!context.active())return List.of();
        var result=new LinkedHashMap<String,Recipient>();
        for(var p:context.players())if(!p.playerId().equals(context.localId())&&context.online(p.playerId()))result.put(p.playerId(),p);
        return List.copyOf(result.values());
    }
    public String label(String id){return context.players().stream().filter(p->p.playerId().equals(id)).findFirst().map(Recipient::label).orElse(id);}
    public boolean canSendTo(String id){return recipients().stream().anyMatch(p->p.playerId().equals(id));}
    public long pendingCount(){return journal().entrySet().stream().filter(e->e.getKey().startsWith("send:")&&Envelope.parse(e.getValue()).stage().equals("REQUEST")).count();}
    public CoopCreditTransfer.Result send(String to,int amount){
        if(amount<=0||amount>CoopCreditTransfer.MAX_AMOUNT)return CoopCreditTransfer.Result.BAD_AMOUNT;
        if(!canSendTo(to))return CoopCreditTransfer.Result.NO_RECIPIENT;
        if(full("send:"))return CoopCreditTransfer.Result.SEND_FAILED;
        if(engine.credits()<amount)return CoopCreditTransfer.Result.INSUFFICIENT_FUNDS;
        var e=new Envelope(context.mintId(),context.localId(),to,amount,"REQUEST");
        if(!engine.addCredits(-amount))return CoopCreditTransfer.Result.SEND_FAILED;
        put("send:",e);
        engine.feed("已提交向 "+label(to)+" 转账 "+CoopCreditTransfer.format(amount)+" 信用点，正在等待到账确认。");
        route(context.hostId(),e);return CoopCreditTransfer.Result.SENT;
    }
    private void route(String recipient,Envelope e){
        if(recipient.equals(context.localId()))handle(context.localId(),e);
        else try{context.send(recipient,e);}catch(RuntimeException|LinkageError ignored){/* pending journal drives retry */}
    }
    public void handle(String sender,Envelope e){
        if(!context.active())return;
        switch(e.stage()){
            case "REQUEST"->{
                if(!context.host()||!e.from().equals(sender)||context.players().stream().noneMatch(p->p.playerId().equals(sender)))return;
                var old=get("host:",e.ledgerId());
                if(old!=null){if(!old.same(e))return;dispatch(old);return;}
                // Refuse before delivery if there is no such connected recipient. A transfer
                // already offered may have been applied: never reject it just for a later drop.
                if(full("host:")){route(e.from(),e.stage("REJECTED"));return;}
                var accepted=e.stage(context.online(e.to())?"DELIVER":"REJECTED");
                put("host:",accepted);dispatch(accepted);
            }
            case "DELIVER"->{
                if(!sender.equals(context.hostId())||!e.to().equals(context.localId()))return;
                var old=get("received:",e.ledgerId());
                if(old!=null){if(old.same(e))route(context.hostId(),old);return;}
                if(full("received:")){route(context.hostId(),e.stage("REJECTED"));return;}
                if(!engine.addCredits(e.amount()))return; // no fleet yet: retry instead of acknowledging a missing credit
                var applied=e.stage("APPLIED");put("received:",applied);
                String line=label(e.from())+" 向你转入了 "+CoopCreditTransfer.format(e.amount())+" 信用点。";
                engine.feed(line);try{engine.intel(line);}catch(RuntimeException|LinkageError ignored){}
                route(context.hostId(),applied);
            }
            case "APPLIED"->{
                if(!context.host()||!sender.equals(e.to()))return;
                var old=get("host:",e.ledgerId());if(old==null||!old.same(e)||old.stage().equals("REJECTED"))return;
                var done=e.stage("COMMITTED");put("host:",done);dispatch(done);
            }
            case "COMMITTED","REJECTED"->{
                if(context.host()&&sender.equals(e.to())&&e.stage().equals("REJECTED")){
                    var old=get("host:",e.ledgerId());if(old==null||!old.same(e)||!old.stage().equals("DELIVER"))return;
                    put("host:",e);dispatch(e);return;
                }
                if(!sender.equals(context.hostId())||!e.from().equals(context.localId()))return;
                var pending=get("send:",e.ledgerId());if(pending==null||!pending.same(e)||!pending.stage().equals("REQUEST"))return;
                if(e.stage().equals("REJECTED")&&!engine.addCredits(e.amount()))return;
                put("send:",e);
                engine.feed(e.stage().equals("COMMITTED")?"向 "+label(e.to())+" 转账 "+CoopCreditTransfer.format(e.amount())+" 信用点已到账。":"转账未受理，"+CoopCreditTransfer.format(e.amount())+" 信用点已退回你的账户。");
            }
        }
    }
    private void dispatch(Envelope e){route(e.stage().equals("DELIVER")?e.to():e.from(),e);}
    public void tick(){
        if(!context.active()||context.now()<retryAt)return;retryAt=context.now()+2000;
        int budget=16;
        var entries=new ArrayList<>(journal().entrySet());
        for(int visited=0;visited<entries.size()&&budget>0;visited++){
            var entry=entries.get(Math.floorMod(retryCursor++,entries.size()));
            if(entry.getKey().startsWith("send:")){var e=Envelope.parse(entry.getValue());if(e.stage().equals("REQUEST")){route(context.hostId(),e);budget--;}}
            else if(context.host()&&entry.getKey().startsWith("host:")){var e=Envelope.parse(entry.getValue());if(e.stage().equals("DELIVER")){dispatch(e);budget--;}}
        }
    }
}
