package coop.net;

import coop.save.*;
import java.util.*;
import java.util.function.*;
import static coop.handshake.CoopChecksum.sha256Text;
import static coop.compat.CoopNexCommandLedger.json;

/** A single pre-publication round. The budget is shared by every seat and retransmission. */
final class CoopSaveExchange {
    static final long LIMIT=15_000_000_000L;
    record Seat(String lease,long generation,long watermark) {}
    record Reply(long sequence,String digest,CoopGuestSnapshot image,boolean held,String receipt) {}
    private final Map<String,Seat> seats;
    private final Map<String,Reply> replies=new TreeMap<>();
    private final Map<String,Set<Long>> sent=new HashMap<>();
    private final Map<String,Long> acknowledged=new HashMap<>();
    private final CoopReliableTextParts parts=new CoopReliableTextParts();
    private final String session,request,campaign,seed;
    private final LongSupplier monotonic;
    private long start;
    private boolean closed,complete;
    CoopSaveExchange(String session,String request,String campaign,String seed,Map<String,Seat> seats,LongSupplier time) {
        this.session=session;this.request=request;this.campaign=campaign;this.seed=seed;
        this.seats=Map.copyOf(seats);monotonic=time;
    }
    private String world="";
    void requireWorld(String local) {
        if (local==null || local.isBlank() || closed || !sent.isEmpty() || !world.isEmpty()) throw invalid("world");
        world=local;
    }
    void verifyWorld(String local) {
        if (world.isEmpty() || !world.equals(local)) throw invalid("world");
    }
    static String binding(String request,String player,String lease) {
        return sha256Text(json(List.of(request,player,lease)));
    }
    String requestId(){return request;}
    CoopSaveReceipts publication(){return new CoopSaveReceipts(session,request,seats);}
    void cancelProbes(BiConsumer<String,String> send) {
        for(String player:sent.keySet())send.accept(player,json(Map.of(
                "request",request,"owner",player,"bind",binding(request,player,seats.get(player).lease()),
                "decision","abort")));
    }
    String probe(String player,long sequence) { return probe(player,sequence,""); }
    String probe(String player,long sequence,String proof) {
        return probe(player,sequence,proof,List.of());
    }
    String probe(String player,long sequence,String proof,List<List<String>> sites) {
        var fields=new LinkedHashMap<String,Object>();
        fields.put("request",request);fields.put("owner",player);
        fields.put("bind",binding(request,player,seats.get(player).lease));
        if(!proof.isEmpty())fields.put("appliedReturn",proof);
        if(world.startsWith("{")){
            var cut=CoopJson.parseObject(world);
            if(cut.get("relations") instanceof String digest && cut.get("cursor") instanceof String cursor){
                fields.put("relations",digest);fields.put("cursor",cursor);
                if(!sites.isEmpty() && json(sites).getBytes(java.nio.charset.StandardCharsets.UTF_8).length<240000){
                    fields.put("commissions",sites);
                    fields.put("siteSeal",sha256Text(json(List.of(fields.get("bind"),sequence,cursor,sites))));
                }
            }
        }
        String encoded=json(fields);
        // A failed encoding must not create an outstanding probe or abort target.
        sent.computeIfAbsent(player,k->new HashSet<>()).add(sequence);
        return encoded;
    }
    static List<?> commissions(String bind,long sequence,String cursor,Map<?,?> fields) {
        if(!(fields.get("commissions") instanceof List<?> rows))return List.of();
        if(!sha256Text(json(List.of(bind,sequence,cursor,rows))).equals(fields.get("siteSeal")))
            throw new IllegalStateException("设施切点与本次请求不符");
        return rows;
    }
    static String response(String request,String player,String lease,CoopGuestSnapshot image) {
        return response(request,player,lease,image,0);
    }
    static String response(String request,String player,String lease,CoopGuestSnapshot image,long seen) {
        return response(request,player,lease,image,seen,"");
    }
    static String response(String request,String player,String lease,CoopGuestSnapshot image,long seen,String world) {
        return response(request,player,lease,image,seen,world,"");
    }
    static String response(String request,String player,String lease,CoopGuestSnapshot image,long seen,String world,String receipt) {
        String encoded=image==null?"":image.encodeBody();
        return json(Map.of("request",request,"owner",player,"bind",binding(request,player,lease),
                "holdReceipt",receipt,"hostSequence",seen,"world",world,"body",encoded,"digest",sha256Text(encoded),"state",image==null?"HELD":"IMAGE"));
    }
    void accept(CoopMessages.Message message,long generation,long now) {
        String who=message.senderId();
        if (closed || who==null || !session.equals(message.sessionId())
                || message.type()!=CoopMessages.Type.SAVE_CUT_REPLY) return;
        coop.util.CoopLog.info(getClass(),"Coop cut RX request="+request+" seat="+who+" seq="+message.seq()+" connection="+generation);
        var seat=seats.get(who);
        if (seat==null || seat.generation!=generation || message.seq()<=seat.watermark) return;
        var full=parts.accept(who,message,now);
        if (full==null || full.seq()<=seat.watermark) return;
        var payload=CoopJson.parseObject(full.payloadJson());
        if (!request.equals(payload.get("request")) || !who.equals(payload.get("owner"))
                || !binding(request,who,seat.lease).equals(payload.get("bind"))) return;
        if (!(payload.get("hostSequence") instanceof Long seen) || !sent.getOrDefault(who,Set.of()).contains(seen)) return;
        if (!world.isEmpty() && !world.equals(payload.get("world"))) {
            var changed=new TreeSet<String>();
            try {
                var remote=CoopJson.parseObject((String)payload.get("world"));
                CoopJson.parseObject(world).forEach((key,value)->{
                    if (!Objects.equals(value,remote.get(key))) changed.add(key);
                });
            } catch (RuntimeException malformed) {coop.presence.Flight.caught("CATCH_SAVE_EXCHANGE","EXISTING_HANDLER",malformed); changed.add("format"); }
            throw invalid(who+"/世界事件不一致 "+changed);
        }
        String body=(String)payload.get("body");
        boolean held="HELD".equals(payload.get("state"));
        if (body==null || !sha256Text(body).equals(payload.get("digest")) || held!=body.isEmpty()
                || (!held && !"IMAGE".equals(payload.get("state")))) throw invalid(who);
        var image=held?null:CoopGuestSnapshot.decodeBody(body);
        if (!held && (!matches(who,image) || !session.equals(image.getSessionId()))) throw invalid(who);
        Object evidence=payload.getOrDefault("holdReceipt","");
        if (!(evidence instanceof String token) || (!token.isEmpty() && (!held || !token.matches("[a-f0-9]{64}")))) throw invalid(who);
        var reply=new Reply(full.seq(),sha256Text(body),image,held,token);
        acknowledged.putIfAbsent(who,seen);
        var prior=replies.putIfAbsent(who,reply);
        if (prior!=null && (!prior.digest.equals(reply.digest) || !prior.receipt.equals(reply.receipt))) throw invalid(who);
        coop.presence.Flight.log("SAVE","REPLY_VERIFIED","AFTER",prior==null?"OK":"SKIP",prior==null?"MATCH":"DUPLICATE",request,"",who,"","conn",generation,"seq",full.seq(),"held",held);
        CoopCareerCutTrace.wire(prior==null?"VERIFIED":"DUPLICATE",full,generation,-1,who);
        coop.util.CoopLog.info(getClass(),"Coop cut VERIFIED request="+request+" seat="+who+" seq="+full.seq()
                +" probe="+seen+" held="+held+" digest="+reply.digest+" duplicate="+(prior!=null));
    }
    private boolean matches(String who,CoopGuestSnapshot image) {
        return image!=null && who.equals(image.getPlayerId()) && campaign!=null && !campaign.isBlank()
                && campaign.equals(image.getCampaignId()) && seed!=null && seed.equals(image.getSeedString())
                && CoopGuestFleetImage.recoverable(image);
    }
    private static IllegalStateException invalid(String who) {
        return new IllegalStateException("个人档案与本次保存回执不符，请同步后重试 "+who);
    }
    void collect(Consumer<String> send,Runnable poll,Runnable idle) {
        if (closed) throw invalid("closed");
        start=monotonic.getAsLong();
        coop.presence.Flight.log("SAVE","COLLECT_BEGIN","START","INFO","RESPONSE_BUDGET",request,"","","","limitNs",LIMIT,"seats",seats.size(),"room",coop.presence.Flight.hash("room",session),"world",coop.presence.Flight.hash("world",campaign));
        long next=0;
        try {
            while (replies.size()<seats.size()) {
                long elapsed=monotonic.getAsLong()-start;
                if (elapsed<0 || elapsed>=LIMIT) {
                    var missing=new TreeSet<>(seats.keySet());missing.removeAll(replies.keySet());
                    coop.util.CoopLog.warn(getClass(),"Coop cut TIMEOUT request="+request+" missing="+missing+" verified="+replies.keySet());
                    coop.presence.Flight.log("SAVE","COLLECT_TIMEOUT","CHECK","HOLD","EXPIRED",request,"","","","elapsedNs",elapsed,"limitNs",LIMIT,"missing",missing.size());
        throw invalid("timeout");
                }
                if (elapsed>=next) {
                    coop.presence.Flight.log("SAVE","COLLECT_SEND","BEFORE","INFO",next==0?"FIRST":"RETRY",request,"","","","elapsedNs",elapsed,"remainingNs",LIMIT-elapsed,"verified",replies.size());
        for (var id:seats.keySet()) if (!replies.containsKey(id)) {
                        send.accept(id);
                        coop.presence.Flight.log("SAVE","COLLECT_PEER","RETURN","INFO",next==0?"FIRST":"RETRY",request,"",id,"","elapsedNs",elapsed,"timeoutMs",2000);
                    }
                    next=elapsed+2_000_000_000L;
                }
                poll.run();
                if (replies.size()<seats.size()) idle.run();
            }
            long elapsedFinal=monotonic.getAsLong()-start;
            if (elapsedFinal>=LIMIT) {
                coop.presence.Flight.log("SAVE","COLLECT_TIMEOUT","CHECK","HOLD","FINAL_LIMIT",request,"","","","elapsedNs",elapsedFinal,"limitNs",LIMIT);
                throw invalid("timeout");
            }
            complete=true;
        coop.presence.Flight.log("SAVE","COLLECT_END","AFTER","OK","ALL_REPLIES",request,"","","","received",replies.size());
        } finally { closed=true; }
    }
    void validate(Map<String,Seat> current) {
        if (!complete || replies.size()!=seats.size() || !seats.keySet().equals(current.keySet())) throw invalid("room");
        seats.forEach((who,seat)->{
            var live=current.get(who);
            if (!seat.lease.equals(live.lease) || seat.generation!=live.generation
                    || live.watermark>replies.get(who).sequence) throw invalid(who);
        });
    }
    private CoopGuestSnapshot heldArchive(Map<String,Object> data,String who,Reply reply) {
        // Only the owner's local hold can attest to an intermediate generation.
        // A normal IMAGE may be from a cold start before the debit. Never label it
        // RECONCILING while substituting H's (possibly different) posted inventory.
        var archived=CoopGuestSnapshotStore.lastComplete(data,who);
        if (!reply.held || !matches(who,archived) ||
                !coop.career.DebrisSaveProof.matches(data,archived,reply.receipt)) {
            coop.util.CoopLog.info(getClass(),"Coop cut PROFILE_VETO request="+request
                    +" seat="+who+" seq="+reply.sequence+" reason=debrisOwnerNotSynced");
            throw invalid(who+" / B16 碎片场原单尚未同步。请本人核对房主归档和货舱，完成回传后重新共同保存。");
        }
        return archived;
    }
    void stage(Map<String,Object> data,BiConsumer<String,Reply> publish) {
        for (var e:replies.entrySet()) {
            var who=e.getKey();var reply=e.getValue();
            if (CoopDebrisFence.busy(data,who)) {
                heldArchive(data,who,reply);
            } else {
                String reason=reply.held?"unexpectedHold":CoopGuestSnapshotStore.saveConflict(data,reply.image);
                if (!reason.isEmpty()) {
                    coop.util.CoopLog.info(CoopSaveExchange.class,"Coop cut PROFILE_VETO request="+request
                            +" seat="+who+" seq="+reply.sequence+" reason="+reason
                            +("cargoRevision".equals(reason) ? " " + CoopGuestFleetImage.cargoLineageForReview(
                                    CoopGuestSnapshotStore.lastComplete(data,who),reply.image) : ""));
                    if ("cargoRevision".equals(reason)) {
                        throw invalid(who+" / cargoRevision 货舱记录与房主留档不一致。请保留各自存档，核对原席位和共同存档批次后再同步。");
                    }
                    throw invalid(who+" / "+reason);
                }
            }
        }
        replies.forEach((who,reply)->{ if (!CoopDebrisFence.busy(data,who)) publish.accept(who,reply); });
    }
    Map<String,Object> proofs(Map<String,Object> data) {
        var evidence=new TreeMap<String,Object>();
        var saved=CoopGuestSnapshotStore.savedPlayers(data,false);
        replies.forEach((who,reply)->{
            boolean busy=CoopDebrisFence.busy(data,who);
            var archived=busy?heldArchive(data,who,reply):saved.get(who);
            if (!matches(who,archived) || !busy && (reply.held || !reply.digest.equals(sha256Text(archived.encodeBody()))))
                throw invalid(who);
            var proof=new ArrayList<Object>(List.of(busy?"RECONCILING":"VERIFIED",sha256Text(seats.get(who).lease),
                    reply.sequence,sha256Text(archived.encodeBody()),acknowledged.get(who)));
            if (!world.isEmpty()) proof.add(sha256Text(world));
            if (busy) proof.add(reply.receipt);
            evidence.put(who,List.copyOf(proof));
        });
        return evidence;
    }
}
