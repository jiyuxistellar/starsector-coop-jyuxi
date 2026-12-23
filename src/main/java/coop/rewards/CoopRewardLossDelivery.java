package coop.rewards;

import com.fs.starfarer.api.Global;
import coop.combat.CoopAllyBattleOutcome;
import coop.combat.CoopDelegatedBattleCoordinator;
import coop.net.*;
import coop.session.CoopSessionState;
import coop.rewards.CoopRewardJson.ObjectValue;
import coop.rewards.CoopRewardJson.ArrayValue;
import java.util.*;
import java.util.function.*;

/** Durable owner loss delivery; authenticated current envelopes carry original round identities.
 * The injected pump applies its normal native UI guard and persists the receipt before ACK. */
final class CoopRewardLossDelivery {
    static final String OUT="coop.ownerLossOutbox.v1", IN="coop.ownerLossInbox.v1", ACK="coop.ownerLossAcks.v1", PROOF="coop.ownerLossAccepted.v1";
    private final CoopMessageTransport net; private final CoopSessionState session;
    private final CoopRewardCampaignLedger permits; private final BiConsumer<String,ObjectValue> send;
    private final Predicate<String> applied; private final Consumer<CoopMessages.Message> apply;
    private long nextRetry;private final LongSupplier clock;private final Predicate<CoopMessages.Message> relay;
    private Map<String,Object> restoredSavedLosses;
    CoopRewardLossDelivery(CoopMessageTransport n,CoopSessionState s,CoopRewardCampaignLedger p,BiConsumer<String,ObjectValue> send,Predicate<String> applied,Consumer<CoopMessages.Message> apply,Predicate<CoopMessages.Message> relay,LongSupplier clock){net=n;session=s;permits=p;this.send=send;this.applied=applied;this.apply=apply;this.clock=clock;this.relay=relay;}
    @SuppressWarnings("unchecked") private Map<String,String> store(String key){var data=Global.getSector().getPersistentData();var old=data.get(key);if(old instanceof Map<?,?>)return (Map<String,String>)old;var made=new LinkedHashMap<String,String>();data.put(key,made);return made;}
    private void compact(){store(OUT).keySet().removeIf(id->store(ACK).containsKey(id));store(IN).keySet().removeIf(applied);var a=store(ACK);while(a.size()>256)a.remove(a.keySet().iterator().next());}
    private void save(String key,ObjectValue row){String id=row.getString("ledger");var map=store(key);String prior=map.get(id);if(prior!=null&&!sameLoss(prior,row))throw new IllegalArgumentException("changed owner loss");compact();if(prior==null&&map.size()>=256)throw new IllegalStateException("owner loss journal capacity");map.put(id,row.toString());}

    private static boolean sameLoss(String raw,ObjectValue incoming){
        var prior=new ObjectValue(raw);
        for(String field:List.of("ledger","authority","producer","owner","battle","permit","payload")){
            if(!prior.getString(field).equals(incoming.getString(field)))return false;
        }
        return CoopRewardCampaignLedger.strings(prior.getJSONArray("players"))
                .equals(CoopRewardCampaignLedger.strings(incoming.getJSONArray("players")));
    }
    void queue(CoopEncounterRecovery.Binding b,CoopAllyBattleOutcome outcome){
        if(outcome.ownerPlayerId().equals(b.local)||!b.current.players.contains(outcome.ownerPlayerId()))throw new IllegalArgumentException("loss owner");
        String ledger="shared:"+b.current.id+":"+outcome.ownerPlayerId();
        var row=new ObjectValue().put("ledger",ledger).put("authority",b.authority).put("producer",b.local).put("owner",outcome.ownerPlayerId()).put("battle",b.current.id).put("permit",b.current.permit).put("players",new ArrayValue(b.current.players))
                .put("payload",CoopMessages.allyBattleResult(b.sessionId,1,0,ledger,b.local,outcome).payloadJson());
        validate(row);save(OUT,row);nextRetry=0;
    }
    static void validate(ObjectValue row){
        if(CoopMessages.utf8Length(row.toString())>100000)throw new IllegalArgumentException("loss payload bound");
        String owner=row.getString("owner"),battle=row.getString("battle"),producer=row.getString("producer");
        for(String f:List.of("authority","producer","owner","battle","ledger")){String v=row.getString(f);if(v.isBlank()||v.length()>1024)throw new IllegalArgumentException("loss identity");}
        if(row.getString("permit").length()>1024||!row.getString("ledger").equals("shared:"+battle+":"+owner)||owner.equals(producer))throw new IllegalArgumentException("loss ledger owner");
        var a=row.getJSONArray("players");var players=CoopRewardCampaignLedger.strings(a);if(players.isEmpty()||players.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS||players.size()!=a.length()||!players.contains(owner)||!players.contains(producer))throw new IllegalArgumentException("loss participants");
        var payload=new ObjectValue(row.getString("payload"));if(!owner.equals(payload.getString("ownerPlayerId"))||!producer.equals(payload.getString("pilotPlayerId"))||!row.getString("ledger").equals(payload.getString("ledgerId")))throw new IllegalArgumentException("loss payload identity");
        var seen=new HashSet<String>();int count=0;
        for(String f:List.of("destroyed","survivors")){String text=payload.getString(f);if(text.isEmpty())continue;for(String line:text.split("\n",-1)){
            var cells=coop.campaign.CoopDelimited.split(line);if(cells.size()!=(f.equals("destroyed")?1:3)||cells.get(0).isBlank()||cells.get(0).length()>128||!seen.add(cells.get(0))||++count>256)throw new IllegalArgumentException("loss member bound");
            if(cells.size()==3)for(int i=1;i<3;i++){float v=Float.parseFloat(cells.get(i));if(!Float.isFinite(v)||v<0||v>1)throw new IllegalArgumentException("loss member value");}
        }}
    }
    boolean handle(String action,ObjectValue body,String sender){
        if(!Set.of("LOSS_OFFER","LOSS_STATE","LOSS_ACK").contains(action))return false;
        if(sender==null||!session.handshakeValidated())throw new IllegalArgumentException("unauthenticated owner loss");
        boolean host=net.role()==CoopConnectionRole.HOST;
        if(action.equals("LOSS_ACK")){
            String ledger=body.getString("ledger"),raw=store(OUT).get(ledger);if(raw==null)return true;var row=new ObjectValue(raw);
            if(host){if(!session.localPlayerId().equals(row.getString("authority"))||!sender.equals(row.getString("owner")))throw new IllegalArgumentException("foreign loss ack");}
            else if(!sender.equals(session.remotePlayerId())||!sender.equals(row.getString("authority"))||!session.localPlayerId().equals(row.getString("producer")))throw new IllegalArgumentException("foreign producer ack");
            store(ACK).put(ledger,raw);compact();return true;
        }
        var row=body.getJSONObject("loss");validate(row);String ledger=row.getString("ledger");
        if(action.equals("LOSS_OFFER")){
            if(!host||!session.localPlayerId().equals(row.getString("authority"))||!sender.equals(row.getString("producer"))||sender.equals(session.localPlayerId()))throw new IllegalArgumentException("foreign loss producer");
            permits.validateProducer(row.getString("permit"),sender,CoopRewardCampaignLedger.strings(row.getJSONArray("players")));
            if(!permits.permit(row.getString("permit")).getString("battle").equals(row.getString("battle")))throw new IllegalArgumentException("loss original round");
            String ack=store(ACK).get(ledger);if(ack!=null){if(!sameLoss(ack,row))throw new IllegalArgumentException("changed acknowledged loss");send.accept(sender,new ObjectValue().put("action","LOSS_ACK").put("ledger",ledger));}
            else{save(OUT,row);forward(row);}
        }else{
            if(host||!sender.equals(session.remotePlayerId())||!sender.equals(row.getString("authority"))||!session.localPlayerId().equals(row.getString("owner")))throw new IllegalArgumentException("foreign loss state");
            save(IN,row);accept(row);
        }return true;
    }
    private void forward(ObjectValue row){
        if(!row.getString("producer").equals(row.getString("authority"))
                &&!relay.test(new CoopMessages.Message(CoopMessages.Type.ALLY_BATTLE_RESULT,session.sessionId(),
                        net.nextSeq(),clock.getAsLong(),row.getString("payload"),row.getString("producer")))
                &&!settledDelegatedLoss(row))return;
        if(!row.getString("producer").equals(row.getString("authority"))&&!new ObjectValue(row.getString("payload")).getString("destroyed").isEmpty()){acceptedRecoveries();save(PROOF,row);acceptedRecoveries();}
        send.accept(row.getString("owner"),new ObjectValue().put("action","LOSS_STATE").put("loss",row));
    }
    private boolean settledDelegatedLoss(ObjectValue row){
        var sector=Global.getSector();
        if(sector==null||!session.localPlayerId().equals(row.getString("authority")))return false;
        var permit=permits.permit(row.getString("permit"));
        String battle=row.getString("battle"),producer=row.getString("producer"),owner=row.getString("owner");
        var players=CoopRewardCampaignLedger.strings(row.getJSONArray("players"));
        return permit!=null&&permit.has("settlementReady")&&permit.getBoolean("settlementReady")
                &&permit.has("participantsSealed")&&permit.getBoolean("participantsSealed")
                &&permit.getString("battle").equals(battle)&&permit.getString("producer").equals(producer)
                &&permit.getString("authority").equals(session.localPlayerId())
                &&CoopRewardCampaignLedger.strings(permit.getJSONArray("players")).equals(players)
                &&row.getString("payload").equals(CoopDelegatedBattleCoordinator.settledLossPayload(
                        sector.getPersistentData(),battle,producer,players,owner));
    }

    /** Restore the host outbox from already-authenticated final losses when only the direct control
     * route arrived before save/reload. The recipient still applies through the normal owner inbox. */
    private void restoreSettledLosses(Map<String,Object> data){
        if(restoredSavedLosses==data)return;
        var outbox=store(OUT);
        var acknowledged=store(ACK);
        var settled=new ArrayList<>(permits.settledDelegatedPermits());
        Collections.reverse(settled);
        for(var permit:settled){
            String battle=permit.getString("battle"),producer=permit.getString("producer");
            var players=CoopRewardCampaignLedger.strings(permit.getJSONArray("players"));
            for(String owner:players){
                if(owner.equals(producer))continue;
                String ledger="shared:"+battle+":"+owner;
                if(outbox.containsKey(ledger)||acknowledged.containsKey(ledger))continue;
                String payload=CoopDelegatedBattleCoordinator.settledLossPayload(data,battle,producer,players,owner);
                if(payload==null)continue;
                if(outbox.size()>=256)return;
                var row=new ObjectValue().put("ledger",ledger).put("authority",session.localPlayerId())
                        .put("producer",producer).put("owner",owner).put("battle",battle)
                        .put("permit",permit.getString("id")).put("players",new ArrayValue(players))
                        .put("payload",payload);
                validate(row);
                save(OUT,row);
            }
        }
        restoredSavedLosses=data;
    }

    boolean provesRecovery(ObjectValue ship,String producer,String authority){
        String ledger=ship.getString("requiredLossLedger"),raw=store(PROOF).get(ledger);if(raw==null)raw=store(ACK).get(ledger);if(raw==null)return false;
        var row=new ObjectValue(raw);if(!authority.equals(row.getString("authority"))||!producer.equals(row.getString("producer"))||!ship.getString("fixedOwner").equals(row.getString("owner"))||!ship.getString("recoveryOrigin").equals(row.getString("battle"))||!ship.getString("recoveryPermit").equals(row.getString("permit")))return false;
        String dead=new ObjectValue(row.getString("payload")).getString("destroyed");for(String line:dead.split("\n"))if(!line.isEmpty()&&coop.campaign.CoopDelimited.split(line).get(0).equals(ship.getString("memberId")))return true;return false;
    }
    void acceptedRecoveries(){
        for(String ledger:new ArrayList<>(store(PROOF).keySet())){
            var proof=new ObjectValue(store(PROOF).get(ledger));var captured=new HashSet<String>();
            for(String raw:store(CoopSharedRewardService.ROOT).values()){
                var pool=new ObjectValue(raw);if(!pool.getBoolean("accepted")||!"READY".equals(pool.getString("escrow"))||!proof.getString("authority").equals(pool.getString("authority"))||!proof.getString("producer").equals(pool.getString("producer")))continue;
                var ships=pool.getJSONArray("items");for(int i=0;i<ships.length();i++){var ship=ships.getJSONObject(i);if(ship.has("requiredLossLedger")&&ledger.equals(ship.getString("requiredLossLedger"))&&proof.getString("owner").equals(ship.getString("fixedOwner"))&&proof.getString("permit").equals(ship.getString("recoveryPermit")))captured.add(ship.getString("memberId"));}
            }
            String dead=new ObjectValue(proof.getString("payload")).getString("destroyed");boolean all=true;
            for(String line:dead.split("\n"))if(!line.isEmpty()&&!captured.contains(coop.campaign.CoopDelimited.split(line).get(0)))all=false;
            if(all)store(PROOF).remove(ledger);
        }
    }
    private void accept(ObjectValue row){String ledger=row.getString("ledger");
        if(!applied.test(ledger))apply.accept(new CoopMessages.Message(CoopMessages.Type.ALLY_BATTLE_RESULT,session.sessionId(),net.nextSeq(),clock.getAsLong(),row.getString("payload"),session.remotePlayerId()));
        if(applied.test(ledger)){send.accept("",new ObjectValue().put("action","LOSS_ACK").put("ledger",ledger));store(IN).remove(ledger);}
    }
    void tick(){
        if(!net.isConnected()||!session.handshakeValidated()||session.sessionId()==null||session.localPlayerId()==null||Global.getSector()==null)return;
        long now=clock.getAsLong();if(now<nextRetry)return;nextRetry=now+1000;compact();boolean host=net.role()==CoopConnectionRole.HOST;
        if(host)restoreSettledLosses(Global.getSector().getPersistentData());
        for(String raw:new ArrayList<>(store(OUT).values())){var row=new ObjectValue(raw);
            if(host&&session.localPlayerId().equals(row.getString("authority"))){try{forward(row);}catch(IllegalArgumentException ex){/* Existing room phase/fault stays authoritative; retain pending evidence. */}}
            else if(!host&&session.localPlayerId().equals(row.getString("producer"))&&Objects.equals(session.remotePlayerId(),row.getString("authority")))send.accept("",new ObjectValue().put("action","LOSS_OFFER").put("loss",row));
        }
        if(!host)for(String raw:new ArrayList<>(store(IN).values())){var row=new ObjectValue(raw);if(session.localPlayerId().equals(row.getString("owner"))&&Objects.equals(session.remotePlayerId(),row.getString("authority")))accept(row);}
    }
}
