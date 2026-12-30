package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.GameState;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessageTransport;
import coop.net.CoopNetStartupConfig;
import coop.session.CoopSessionState;
import coop.util.CoopLog;
import coop.rewards.CoopRewardJson.*;
import java.util.*;
import java.util.function.BiConsumer;

/** Equal per-encounter character XP, with native credit offsets and durable monotone receipts.
 * The room host relays grants even when only guests fought. Never copies lifetime XP or levels.
 */
final class CoopSharedBattleExperience {
    static final String JOURNAL="coop.sharedBattleXp.v1",RECEIPTS="coop.sharedBattleXpReceipts.v1",REPORTS="coop.sharedBattleXpReports.v1";
    private static final long MAX=1_000_000_000_000L;
    private final CoopMessageTransport service;private final CoopSessionState session;
    private final CoopRewardCampaignLedger permits;
    private final BiConsumer<String,ObjectValue> send;
    private long nextRetry;
    CoopSharedBattleExperience(CoopMessageTransport service,CoopSessionState session,CoopRewardCampaignLedger permits,BiConsumer<String,ObjectValue> send){this.service=service;this.session=session;this.permits=permits;this.send=send;}
    private boolean host(){return service.role()==CoopConnectionRole.HOST;}
    private String authority(){return host()?session.localPlayerId():session.remotePlayerId();}
    private static boolean combat(){return Global.getSettings()!=null&&Global.getSettings().getCurrentState()==GameState.COMBAT;}
    @SuppressWarnings("unchecked") private Map<String,String> store(String key){var data=Global.getSector().getPersistentData();var old=data.get(key);if(old instanceof Map<?,?>)return (Map<String,String>)old;var map=new LinkedHashMap<String,String>();data.put(key,map);return map;}
    private String key(String id){return authority()+":"+id;}
    private ObjectValue row(String id){var raw=store(JOURNAL).get(key(id));return raw==null?null:new ObjectValue(raw);}
    // Retry only the same immutable ledger write, before publishing or mutating
    // character XP. Never repeat a native API call to repair a lost receipt.
    private void record(String book,String id,String raw){
        String before=store(book).get(id);
        if(raw.equals(before))return;
        for(int i=0;i<2;i++){
            store(book).put(id,raw);
            String after=store(book).get(id);
            if(raw.equals(after))return;
            if(!Objects.equals(before,after))break;
        }
        throw new IllegalStateException("battle XP receipt unavailable or changed; retain save");
    }
    private void save(ObjectValue p){record(JOURNAL,p.getString("authority")+":"+p.getString("id"),p.toString());}
    private ObjectValue receipt(String id){var raw=store(RECEIPTS).get(key(id));return raw==null?new ObjectValue().put("credited","0").put("state","APPLIED"):new ObjectValue(raw);}
    private void receipt(String id,ObjectValue p){record(RECEIPTS,key(id),p.toString());}
    private static long amount(ObjectValue p,String field){long value=Long.parseLong(p.getString(field));if(value<0||value>MAX)throw new IllegalArgumentException("battle XP bounds");return value;}
    private static Set<String> players(ObjectValue p){var rows=p.getJSONArray("players");if(rows.length()<1||rows.length()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS)throw new IllegalArgumentException("XP participant cap");var ids=CoopRewardCampaignLedger.strings(rows);
        if(ids.size()!=rows.length()||ids.stream().anyMatch(String::isBlank))throw new IllegalArgumentException("XP participant identity");
        return ids;}
    private void scope(Set<String> players){if(players.isEmpty()||players.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS)throw new IllegalArgumentException("battle XP participants");for(String player:players)if(!player.equals(session.localPlayerId())&&session.peerRegistry().find(player).isEmpty())throw new IllegalArgumentException("unknown battle XP participant");}
    private void capacity(Map<String,String> map,String id){if(map.size()>=2048&&!map.containsKey(id))throw new IllegalStateException("battle XP journal full; retain save");}

    /** Called only around a native encounter callback. delta excludes unrelated campaign time. */
    void nativeGain(String encounter,String permit,Set<String> participants,long delta){
        nativeGain(encounter,permit,participants,delta,null);
    }
    void nativeGain(String encounter,String permit,Set<String> participants,long delta,CoopEncounterRecovery.Round round){
        boolean sealed=host() && round!=null && round.outcomes!=null && round.permit.isEmpty()
                && round.eligible().equals(participants) && permit.isEmpty();
        if(Global.getSector()==null||delta<=0||delta>MAX||!participants.contains(session.localPlayerId()))return;
        if(host()){if(!sealed)scope(participants);}else {
            var authorized=permits.permit(permit);
            if(authorized==null||!players(authorized).equals(participants))throw new IllegalArgumentException("unscoped native XP participant");
        }
        String id=permit.isEmpty()?"native:"+UUID.nameUUIDFromBytes(encounter.getBytes(java.nio.charset.StandardCharsets.UTF_8)):"permit:"+permit;
        var credit=receipt(id);if(!credit.getString("state").equals("APPLIED"))throw new IllegalStateException("uncertain XP receipt; no replay");
        long cumulative=Math.addExact(amount(credit,"credited"),delta);if(cumulative>MAX)throw new IllegalArgumentException("battle XP cap");
        capacity(store(RECEIPTS),key(id));
        credit.put("credited",Long.toString(cumulative));receipt(id,credit); // Native XP already exists: never add it twice.
        var report=new ObjectValue().put("action","XP_REPORT").put("id",id).put("authority",authority()).put("permit",permit).put("players",new ArrayValue(participants)).put("amount",Long.toString(cumulative));
        if(host())accept(report,session.localPlayerId(),sealed);else{capacity(store(REPORTS),key(id));record(REPORTS,key(id),report.toString());send.accept("",report);}
        coop.presence.Flight.log("REWARD","NATIVE_XP","WRITE","OK","OBSERVED",id,"",session.localPlayerId(),"","delta",delta,"amount",cumulative,"unit","XP");
        CoopLog.info(getClass(),"Coop battle XP native id="+id+" owner="+session.localPlayerId()+" nativeDelta="+delta+" encounterCredit="+cumulative);
        nextRetry=0;
    }
    private void accept(ObjectValue report,String sender,boolean sealed){
        if(!host()||!session.localPlayerId().equals(report.getString("authority")))throw new IllegalArgumentException("foreign battle XP authority");
        String id=report.getString("id"),permit=report.getString("permit");long earned=amount(report,"amount");var participants=players(report);
        if(id.isBlank()||id.length()>128||earned==0)throw new IllegalArgumentException("battle XP identity");
        ObjectValue old=row(id);
        if(!sender.equals(session.localPlayerId())){
            if(!id.equals("permit:"+permit))throw new IllegalArgumentException("unscoped battle XP report");
            var p=permits.permit(permit);
            if(p==null||!players(p).equals(participants)||!participants.contains(sender))throw new IllegalArgumentException("unauthorized battle XP report");
            if(old==null)permits.validateProducer(permit,sender,participants);
            permits.requireReady(permit);
            participants=permits.payable(permit);
            if(participants.isEmpty())return;
        }else if(!sealed)scope(participants);
        if(old==null){capacity(store(JOURNAL),key(id));old=new ObjectValue().put("id",id).put("authority",authority()).put("permit",permit).put("players",new ArrayValue(participants)).put("amount","0").put("acks",new ObjectValue());}
        if(!players(old).equals(participants)||!old.getString("permit").equals(permit))throw new IllegalArgumentException("changed XP participants/permit");
        if(earned>amount(old,"amount"))old.put("amount",Long.toString(earned));
        save(old);publish(old);nextRetry=0;
    }
    private ObjectValue state(ObjectValue p){return new ObjectValue(p.toString()).put("action","XP_STATE");}
    private void publish(ObjectValue p){
        for(String player:players(p)){
            if(player.equals(session.localPlayerId())){if(apply(p))ack(p,player);}
            else send.accept(player,state(p));
        }
    }
    private void ack(ObjectValue p,String player){p.getJSONObject("acks").put(player,p.getString("amount"));save(p);}
    private boolean apply(ObjectValue p){
        if(!permits.currentAward(p)||combat()||!players(p).contains(session.localPlayerId()))return false;
        var sector=Global.getSector();var stats=sector==null?null:sector.getPlayerStats();if(stats==null)return false;
        String id=p.getString("id");var r=receipt(id);long credited=amount(r,"credited"),target=amount(p,"amount");
        if(!r.getString("state").equals("APPLIED"))return false;
        if(credited>=target){coop.presence.Flight.log("REWARD","XP_EXISTING","CHANGE","SKIP","ALREADY_PAID",id,"",session.localPlayerId(),"","paid",credited,"due",target,"dedup",true);return true;}
        long before=stats.getXP(),delta=target-credited,expected=Math.addExact(before,delta);
        capacity(store(RECEIPTS),key(id));r.put("state","APPLYING").put("before",Long.toString(before)).put("target",Long.toString(target));receipt(id,r);
        try{
            // Exact top-up: do not consume the receiver's bonus XP or multiply an already
            // bonus-inclusive native award a second time. Native level-up rules still run.
            stats.addXP(delta,null,false,false,false);
            long actual=stats.getXP();
            coop.presence.Flight.log("REWARD","XP_VERIFY","READBACK",actual==expected?"OK":"FAIL","NATIVE_XP",id,"",session.localPlayerId(),"","unit","XP","expected",expected,"actual",actual,"before",before,"delta",delta,"evaluated",true,"exceptionAllowed",false,"rule","XP_EXACT");
            if(actual!=expected)throw new IllegalStateException("native XP top-up was not exact");
            stats.levelUpIfNeeded();
            r.put("credited",Long.toString(target)).put("state","APPLIED");receipt(id,r);
            var ui=sector.getCampaignUI();if(ui!=null)ui.addMessage("参战经验补足：+"+delta+"（本场每人累计 "+target+"）");
            CoopLog.info(getClass(),"Coop battle XP applied id="+id+" player="+session.localPlayerId()+" topUp="+delta+" encounterTotal="+target+" xpBefore="+before+" xpAfter="+stats.getXP()+" level="+stats.getLevel());
            return true;
        }catch(RuntimeException|LinkageError ex){coop.presence.Flight.caught("CATCH_SHARED_BATTLE_EXPERIENCE","EXISTING_HANDLER",ex);CoopLog.warn(getClass(),"Coop battle XP application uncertain; preserve save, no blind replay id="+id,ex);return false;}
    }
    void tick(){
        if(Global.getSector()==null||!service.isConnected()||combat())return;
        long now=System.currentTimeMillis();if(now<nextRetry)return;nextRetry=now+5000;
        // Received state is durable even if it arrived during combat or before player stats existed.
        for(String raw:new ArrayList<>(store(JOURNAL).values())){
            var p=new ObjectValue(raw);if(!authority().equals(p.getString("authority")))continue;
            if(host()){if(players(p).contains(session.localPlayerId())&&apply(p))ack(p,session.localPlayerId());}
            else {
                var r=receipt(p.getString("id"));
                if((!r.has("ackSent")||amount(r,"ackSent")<amount(p,"amount"))&&apply(p))acknowledgeLocal(p);
            }
        }
        if(host())for(String raw:new ArrayList<>(store(JOURNAL).values())){
            var p=new ObjectValue(raw);if(!authority().equals(p.getString("authority")))continue;
            if(!permits.currentAward(p))continue;
            var a=p.getJSONObject("acks");for(String player:players(p))if(!player.equals(session.localPlayerId())&&(!a.has(player)||amount(a,player)<amount(p,"amount")))send.accept(player,state(p));
        }else for(String raw:store(REPORTS).values()){var p=new ObjectValue(raw);if(authority().equals(p.getString("authority")))send.accept("",p);}
    }
    private void acknowledgeLocal(ObjectValue p){
        var stats=Global.getSector().getPlayerStats();
        send.accept("",new ObjectValue().put("action","XP_ACK").put("id",p.getString("id")).put("amount",p.getString("amount")).put("xp",Long.toString(stats.getXP())).put("level",stats.getLevel()));
        var r=receipt(p.getString("id"));r.put("ackSent",p.getString("amount"));receipt(p.getString("id"),r);
    }
    boolean handle(String action,ObjectValue body,String sender){
        if(!action.startsWith("XP_"))return false;
        if(Global.getSector()==null)return true;
        if(host()){
            if(action.equals("XP_REPORT")){accept(body,sender,false);return true;}
            if(action.equals("XP_ACK")){
                var p=row(body.getString("id"));if(p==null||!players(p).contains(sender))return true;
                long acknowledged=amount(body,"amount");if(acknowledged>amount(p,"amount"))throw new IllegalArgumentException("future XP ack");
                var a=p.getJSONObject("acks");
                // An older grant carries the guest's older raw character snapshot as well.
                if(a.has(sender)&&acknowledged<amount(a,sender))return true;
                a.put(sender,Long.toString(acknowledged));
                if(body.has("xp")&&body.has("level")){long xp=Long.parseLong(body.getString("xp"));int level=body.getInt("level");if(xp<0||level<1||level>1000)throw new IllegalArgumentException("XP progress bounds");var progress=p.has("progress")?p.getJSONObject("progress"):new ObjectValue();progress.put(sender,new ObjectValue().put("xp",Long.toString(xp)).put("level",level));p.put("progress",progress);}
                save(p);
            }
        }else if(action.equals("XP_STATE")&&authority().equals(sender)&&sender.equals(body.getString("authority"))){
            String id=body.getString("id");var participants=players(body);long earned=amount(body,"amount");
            if(id.isBlank()||id.length()>128||participants.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS||!participants.contains(session.localPlayerId()))throw new IllegalArgumentException("XP grant scope");
            if(!permits.currentAward(body))return true;
            var previous=row(id);if(previous!=null&&(!players(previous).equals(participants)||!previous.getString("permit").equals(body.getString("permit"))))throw new IllegalArgumentException("changed XP grant scope");
            if(previous==null||earned>=amount(previous,"amount")){capacity(store(JOURNAL),key(id));save(body);}
            var report=store(REPORTS).get(key(id));if(report!=null&&earned>=amount(new ObjectValue(report),"amount"))store(REPORTS).remove(key(id));
            var current=row(id);if(apply(current))acknowledgeLocal(current);
        }
        return true;
    }
}
