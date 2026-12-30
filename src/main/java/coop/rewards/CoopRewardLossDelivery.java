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
    // Scoped to this runtime. Cold retries require the sealed journal and permit
    // or a new authenticated offer. Never borrow the producer's new lease on a timer.
    private final Map<String,String> authorized = new HashMap<>();
    private long nextRetry;private final LongSupplier clock;private final Predicate<CoopMessages.Message> relay;
    private Map<String,Object> restoredSavedLosses;
    private final CoopCrLedger cr;
    // A marker proves opt-in, not that a pre-return report may be forwarded. Keep
    // both races local to this live campaign. Neither cache is a new loss queue.
    private record CrLink(String session,String branch,String origin,String raw) {}
    // A pump may be rebuilt after the ordinary ACK. Keep only the same live
    // sector's immutable wire facts. The maps do not retain a sector or a fleet.
    private static final Map<Object,Map<String,CrLink>> onHost=new WeakHashMap<>();
    private static final Map<Object,Map<String,CrLink>> onOwner=new WeakHashMap<>();
    private static Map<String,CrLink> links(Map<Object,Map<String,CrLink>> bySector){
        if(!CoopCrGuard.active()||Global.getSector()==null)return Map.of();
        return bySector.computeIfAbsent(Global.getSector(),k->new LinkedHashMap<>());
    }
    static boolean waitingForOriginal(Map<String,Object> data){
        var sector=Global.getSector();
        return sector!=null && sector.getPersistentData()==data
                && !onHost.getOrDefault(sector,Map.of()).isEmpty();
    }
    Runnable crChanged=()->{};
    CoopRewardLossDelivery(CoopMessageTransport n,CoopSessionState s,CoopRewardCampaignLedger p,BiConsumer<String,ObjectValue> send,Predicate<String> applied,Consumer<CoopMessages.Message> apply,Predicate<CoopMessages.Message> relay,LongSupplier clock){net=n;session=s;permits=p;this.send=send;this.applied=applied;this.apply=apply;this.clock=clock;this.relay=relay;cr=new CoopCrLedger(s,send,()->crChanged.run(),p);}
    private Map<String,String> store(String key){
        return journal(Global.getSector().getPersistentData(),key);
    }
    @SuppressWarnings("unchecked")
    static Map<String,String> journal(Map<String,Object> data,String key){
        Object old=data.get(key);
        if(old instanceof Map<?,?> rows){
            for(var row:rows.entrySet()){
                if(!(row.getKey() instanceof String id) || id.isBlank()
                        || !(row.getValue() instanceof String value) || value.isBlank())
                    throw new IllegalStateException("Invalid reward row "+key);
            }
            return (Map<String,String>)old;
        }
        if(data.containsKey(key))throw new IllegalStateException("Invalid reward journal "+key);
        var made=new LinkedHashMap<String,String>();
        if(data.putIfAbsent(key,made)!=null || data.get(key)!=made)
            throw new IllegalStateException("Cannot initialize reward journal "+key);
        return made;
    }
    private void compact(){
        var out=store(OUT);
        var receipts=store(ACK);
        for(var id:List.copyOf(out.keySet())){
            String ack=receipts.get(id);
            if(ack==null)continue;
            var raw=out.get(id);
            var row=new ObjectValue(raw);
            validate(row);
            if(!id.equals(row.getString("ledger")) || !sameLoss(ack,row))
                throw new IllegalStateException("conflicting loss receipt");
            if(store(ACK)!=receipts || !ack.equals(receipts.get(id)) || store(OUT)!=out
                    || !out.remove(id,raw) || store(OUT)!=out || out.containsKey(id))
                throw new IllegalStateException("unconfirmed loss removal");
            authorized.remove(id);
        }
        store(IN).keySet().removeIf(applied);
        while(receipts.size()>256){
            var id=receipts.keySet().iterator().next();
            receipts.remove(id);
            if(receipts.containsKey(id))throw new IllegalStateException("unconfirmed receipt pruning");
        }
    }
    private void persist(String key,String id,String raw){
        var map=store(key);
        String prior=map.get(id);
        if(prior!=null && !sameLoss(prior,new ObjectValue(raw)))throw new IllegalArgumentException("changed owner loss");
        if(prior==null){
            if(!ACK.equals(key) && map.size()>=256)throw new IllegalStateException("owner loss journal capacity");
            map.put(id,raw);
        }
        if(store(key)!=map || !Objects.equals(prior==null?raw:prior,map.get(id)))
            throw new IllegalStateException("unconfirmed loss write "+key);
    }
    private void save(String key,ObjectValue row){
        String id=row.getString("ledger");
        compact();
        if(OUT.equals(key)){
            var ack=store(ACK).get(id);
            if(ack!=null){
                if(!sameLoss(ack,row))throw new IllegalArgumentException("changed acknowledged loss");
                return;
            }
        }
        persist(key,id,row.toString());
    }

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
        validate(row);save(OUT,row);cr.register(row,b.host?"HOST":"PRODUCER");nextRetry=0;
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
    private void remember(Map<String,CrLink> pending,ObjectValue row){
        String op=row.getString("ledger");
        if(pending.size()>=256&&!pending.containsKey(op))
            throw new IllegalStateException("战备原件待核已满，保留原单，暂停新增分项");
        String sid=session.sessionId();
        pending.putIfAbsent(op,new CrLink(sid,CoopCrLedger.branch(sid,row.getString("authority")),
                CoopCrLedger.origin(row),row.toString()));
    }
    private boolean matches(CrLink first,ObjectValue row){
        return first!=null && CoopCrGuard.active() && first.session().equals(session.sessionId())
                && first.branch().equals(CoopCrLedger.branch(first.session(),row.getString("authority")))
                && first.origin().equals(CoopCrLedger.origin(row)) && sameLoss(first.raw(),row);
    }
    private void bindAcknowledged(ObjectValue row){
        String op=row.getString("ledger");
        if(matches(links(onHost).get(op),row)&&settledDelegatedLoss(row)){
            cr.register(row,"HOST");
            links(onHost).remove(op);
        }
    }
    // A new owner delivery can be reconstructed from the host's closed direct
    // journal before its producer's opt-in arrives. Only an authenticated CR_STATE
    // addressed to this exact first write can bind the missing fee. No LOSS retry.
    private void bindOwner(ObjectValue body,String sender){
        if(links(onOwner).isEmpty() || !CoopCrGuard.active() || net.role()!=CoopConnectionRole.GUEST
                || sender==null || !sender.equals(session.remotePlayerId()) || body.getString("lease").isBlank()
                || !body.getString("lease").equals(cr.lease(sender)))return;
        var data=Global.getSector().getPersistentData();
        for(var first:List.copyOf(links(onOwner).values())){
            if(!first.origin().equals(body.getString("origin")))continue;
            var row=new ObjectValue(first.raw());
            String op=row.getString("ledger"),owner=row.getString("owner");
            if(!matches(first,row) || !owner.equals(session.localPlayerId()) || !sender.equals(row.getString("authority"))
                    || !applied.test(op) || !row.getString("payload").equals(data.get("coop.confirmedHullLoss:"+op)))return;
            String battle=row.getString("battle");
            String encounter=CoopCrGuard.hash(List.of(sender,row.getString("permit"),battle));
            String survivors=new ObjectValue(row.getString("payload")).getString("survivors");
            for(String line:survivors.split("\n")){
                String member=coop.campaign.CoopDelimited.split(line).get(0);
                var id=CoopCrGuard.id(Map.of("campaign",(String)data.get("coop.campaignId"),"branch",first.branch(),
                        "session",first.session(),"encounter",encounter,"battle",battle,"ledger",op,"owner",owner,"member",member));
                if(!id.equals(body.getString("id")))continue;
                // A lost OBSERVED write leaves an already registered OWNER item.
                // Its original tactical receipt is final. Only retry the readback.
                if(!CoopCrLedger.unresolved(data,owner,member) && !CoopCrGuard.rows(data).containsKey(id))continue;
                // register checks the direct write witness, original member reference,
                // fit and payload again for every hull before permitting readback.
                cr.register(row,"OWNER");
                cr.delivered(row);
                links(onOwner).remove(op);
                return;
            }
        }
    }
    boolean handle(String action,ObjectValue body,String sender){
        if("CR_STATE".equals(action))bindOwner(body,sender);
        if(cr.handle(action,body,sender))return true;
        if(!Set.of("LOSS_OFFER","LOSS_STATE","LOSS_ACK").contains(action))return false;
        if(sender==null||!session.handshakeValidated())throw new IllegalArgumentException("unauthenticated owner loss");
        boolean host=net.role()==CoopConnectionRole.HOST;
        if(action.equals("LOSS_ACK")){
            String ledger=body.getString("ledger"),raw=store(OUT).get(ledger);if(raw==null){
                coop.presence.Flight.log("BATTLE","LOSS_ACK","READ","SKIP","NO_OPEN_ENTRY",ledger,"",sender,"");return true;}var row=new ObjectValue(raw);
            if(host){if(!session.localPlayerId().equals(row.getString("authority"))||!sender.equals(row.getString("owner")))throw new IllegalArgumentException("foreign loss ack");}
            else if(!sender.equals(session.remotePlayerId())||!sender.equals(row.getString("authority"))||!session.localPlayerId().equals(row.getString("producer")))throw new IllegalArgumentException("foreign producer ack");
            if (host && !row.getString("producer").equals(row.getString("authority"))
                    && !alreadyAuthorized(row) && !settledDelegatedLoss(row))
                throw new IllegalArgumentException("loss ack before authenticated delivery");
            validate(row);
            if(!ledger.equals(row.getString("ledger")))throw new IllegalArgumentException("loss receipt identity");
            persist(ACK,ledger,raw);
            compact();
            coop.presence.Flight.log("BATTLE","LOSS_ACK","WRITE","OK","ACK_RECORDED",ledger,"",sender,"");
            return true;
        }
        var row=body.getJSONObject("loss");validate(row);String ledger=row.getString("ledger");
        if(action.equals("LOSS_OFFER")){
            if(!host||!session.localPlayerId().equals(row.getString("authority"))||!sender.equals(row.getString("producer"))||sender.equals(session.localPlayerId()))throw new IllegalArgumentException("foreign loss producer");
            permits.validateProducer(row.getString("permit"),sender,CoopRewardCampaignLedger.strings(row.getJSONArray("players")));
            if(!permits.permit(row.getString("permit")).getString("battle").equals(row.getString("battle")))throw new IllegalArgumentException("loss original round");
            String ack=store(ACK).get(ledger);
            if(ack!=null){
                if(!sameLoss(ack,row))throw new IllegalArgumentException("changed acknowledged loss");
                send.accept(sender,new ObjectValue().put("action","LOSS_ACK").put("ledger",ledger));
                coop.presence.Flight.log("BATTLE","LOSS_ACK","RETURN","INFO","PRIOR_RECEIPT",ledger,"",sender,"");
                if(cr.marked(body,row)){
                    remember(links(onHost),row);
                    bindAcknowledged(row);
                }
            }else{
                save(OUT,row);
                if(cr.marked(body,row))remember(links(onHost),row);
                forward(row,true);
            }
        }else{
            if(host||!sender.equals(session.remotePlayerId())||!sender.equals(row.getString("authority"))||!session.localPlayerId().equals(row.getString("owner")))throw new IllegalArgumentException("foreign loss state");
            if(!matchesOwnerReceipt(row))throw new IllegalArgumentException("changed original owner receipt");
            save(IN,row);if(cr.marked(body,row))cr.register(row,"OWNER");accept(row);
            coop.presence.Flight.log("BATTLE","LOSS_STATE","RETURN","INFO","ACCEPT_RETURNED",ledger,"",sender,"");
        }return true;
    }
    private boolean alreadyAuthorized(ObjectValue row) {
        String prior=authorized.get(row.getString("ledger"));
        return prior!=null && sameLoss(prior,row);
    }
    private void forward(ObjectValue row,boolean fromProducer){
        if(!row.getString("producer").equals(row.getString("authority")) && !alreadyAuthorized(row)) {
            if (!settledDelegatedLoss(row) && !(fromProducer && relay.test(new CoopMessages.Message(
                    CoopMessages.Type.ALLY_BATTLE_RESULT, session.sessionId(), net.nextSeq(), clock.getAsLong(),
                    row.getString("payload"),row.getString("producer"))))) return;
            authorized.put(row.getString("ledger"),row.toString());
        }
        if(!row.getString("producer").equals(row.getString("authority"))&&!new ObjectValue(row.getString("payload")).getString("destroyed").isEmpty()){acceptedRecoveries();save(PROOF,row);acceptedRecoveries();}
        String observedLedger;
        if(matches(links(onHost).get(observedLedger=row.getString("ledger")),row)){
            cr.register(row,"HOST");
            links(onHost).remove(row.getString("ledger"));
        }
        String observedOwner;
        send.accept(observedOwner=row.getString("owner"),cr.envelope("LOSS_STATE",row));
        coop.presence.Flight.log("BATTLE","LOSS_FORWARD","CHANGE","INFO","SEND_RETURNED",observedLedger,"",observedOwner,"");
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
    private static boolean matchesOwnerReceipt(ObjectValue row) {
        var data=Global.getSector().getPersistentData();
        String key="coop.confirmedHullLoss:"+row.getString("ledger");
        return !data.containsKey(key) || row.getString("payload").equals(data.get(key));
    }
    private void accept(ObjectValue row){String ledger=row.getString("ledger");
        if(!matchesOwnerReceipt(row)){coop.presence.Flight.log("BATTLE","LOSS_RECEIVE","CHECK","HOLD","OWNER_MISMATCH",ledger,"","","");return;}
        if(!applied.test(ledger))apply.accept(new CoopMessages.Message(CoopMessages.Type.ALLY_BATTLE_RESULT,session.sessionId(),net.nextSeq(),clock.getAsLong(),row.getString("payload"),session.remotePlayerId()));
        if(applied.test(ledger) && matchesOwnerReceipt(row)){
            CoopBattleAssetAudit.acknowledged(session,row);
            send.accept("",new ObjectValue().put("action","LOSS_ACK").put("ledger",ledger));
            coop.presence.Flight.log("BATTLE","LOSS_ACK","RETURN","INFO","OWNER_SEND_RETURNED",ledger,"","","");
            try {
                store(IN).remove(ledger);
                cr.delivered(row);
            } catch(RuntimeException | LinkageError interrupted){
                // The sender no longer owes LOSS_STATE. Keep this exact envelope
                // in the same live sector for its authenticated CR_STATE retry.
                if(CoopCrGuard.active() && !new ObjectValue(row.getString("payload")).getString("survivors").isEmpty())
                    remember(links(onOwner),row);
                throw interrupted;
            }
            if(CoopCrGuard.active()&&!row.getString("producer").equals(row.getString("authority"))){
                String survivors=new ObjectValue(row.getString("payload")).getString("survivors");
                if(!survivors.isEmpty())for(String line:survivors.split("\n")){
                    if(CoopCrLedger.unresolved(Global.getSector().getPersistentData(),row.getString("owner"),
                            coop.campaign.CoopDelimited.split(line).get(0))){remember(links(onOwner),row);break;}
                }
            }
        }
    }
    void tick(){
        if(!net.isConnected()||!session.handshakeValidated()||session.sessionId()==null||session.localPlayerId()==null||Global.getSector()==null)return;
        long now=clock.getAsLong();if(now<nextRetry)return;nextRetry=now+1000;compact();boolean host=net.role()==CoopConnectionRole.HOST;
        if(host){
            restoreSettledLosses(Global.getSector().getPersistentData());
            for(String op:List.copyOf(links(onHost).keySet())){
                String ack=store(ACK).get(op);
                if(ack!=null)bindAcknowledged(new ObjectValue(ack));
            }
        }
        for(String raw:new ArrayList<>(store(OUT).values())){var row=new ObjectValue(raw);
            if(host&&session.localPlayerId().equals(row.getString("authority"))){forward(row,false);}
            else if(!host&&session.localPlayerId().equals(row.getString("producer"))&&Objects.equals(session.remotePlayerId(),row.getString("authority")))send.accept("",cr.envelope("LOSS_OFFER",row));
        }
        if(!host)for(String raw:new ArrayList<>(store(IN).values())){var row=new ObjectValue(raw);if(session.localPlayerId().equals(row.getString("owner"))&&Objects.equals(session.remotePlayerId(),row.getString("authority")))accept(row);}
        cr.tick();
    }
}
