package coop.net;

import coop.save.CoopGuestSnapshot;
import java.util.*;
import static coop.handshake.CoopChecksum.sha256Text;
import static coop.compat.CoopNexCommandLedger.json;

/** The reader of a probe must not keep consuming supplies while the host writes the file.
 * Game-thread only. Never restore a balance from this cache. */
final class CoopGuestCut {
    static final long LIMIT = 60_000L;
    private String session="", binding="", request="", expected="";
    private long opened, sequence;
    private boolean writing;
    // A pause is a short lease, never a permission to write. An expired lease keeps
    // one read-only proof until the host re-attests the exact latest publication.
    private static final long PROOF_LIMIT=180_000L, ROUND=5_000L;
    private boolean parked, recovered;
    private String world="", state="", challenge="", currentLease="";
    // Sequence rejects delayed frames. Also fence recent re-issued probes carrying a
    // fresh transport sequence for an already completed publication in this room.
    private final Set<String> completed=new LinkedHashSet<>();
    private long asked;
    private String originalPlayer="", debrisReceipt="";
    void rememberReceipt(String receipt){debrisReceipt=Objects.requireNonNull(receipt);}
    void verifyReceipt(String receipt){
        if(writing && !debrisReceipt.equals(receipt))
            throw new IllegalStateException("B16 原单在共同保存切点后改变，请核对本人货舱后另存");
    }
    private Map<String,String> domains=Map.of();
    private static Map<String,String> describe(CoopGuestSnapshot image){
        if(image==null)return Map.of();
        var fields= new TreeMap<String,String>();
        String[] lines=image.encodeBody().split("\n");
        fields.put("header",sha256Text(lines[0].replaceFirst("^[0-9]+[|][0-9]+[|]","")));
        for(int n=1;n<lines.length;n++){
            var line=lines[n];
            int index=n-1-image.getCargo().size();
            if(index>=0 && index<image.getShips().size()){
                String[] keys={"id","hull","variant","name","captain","cr","hp","dMods","sMods","builtIn"};
                String[] parts=line.split("[|]",-1);
                for(int i=0;i<parts.length;i++)
                    fields.put("ship"+index+"/"+(i<keys.length?keys[i]:i),sha256Text(parts[i]));
            }else fields.put(n+"/"+line.substring(0,Math.min(2,line.length())),sha256Text(line));
        }
        return fields;
    }
    boolean parked(){return parked;}
    boolean recovered(){return recovered;}
    // Keep the local clock still while awaiting the fresh verdict, never extend
    // authority with the pause. If no verdict arrives, the bounded proof expires.
    boolean awaitingVerdict(long now) {
        return parked && now>=opened && now-opened<PROOF_LIMIT
                && (challenge.isEmpty() || (now>=asked && now-asked<ROUND));
    }
    boolean done(String batch){return completed.contains(batch);}
    void attest(String player,String applied,CoopGuestSnapshot image) {
        originalPlayer=player; world=applied; state=state(image);
        if(Boolean.getBoolean("coop.cutAudit"))domains=describe(image);
    }
    // Include ship loadouts, officers, wallet and artifact proofs. Omit only capture time.
    private static String state(CoopGuestSnapshot image){
        if(image==null)return "";
        return sha256Text(image.encodeBody().replaceFirst("^[0-9]+[|][0-9]+[|]",""));
    }
    void park(){
        coop.presence.Flight.log("SAVE","PARK_CUT","BEFORE","INFO","NO_WRITE_RIGHT",request,"","","","writing",writing);
        if(!request.isEmpty() && !writing){parked=true;challenge="";}
    }
    // A reply may beat the first IMAGE on the new connection. Retire that challenge
    // and ask again after application. Neither the cut time nor the proof is renewed.
    boolean permitChallenge(boolean ready) {
        if (!parked) return false;
        if (!ready) challenge="";
        return ready;
    }
    boolean retained(String room,String player,long now){
        return parked && session.equals(room) && originalPlayer.equals(player)
            && now>=opened && now-opened<PROOF_LIMIT && !state.isEmpty() && !world.isEmpty();
    }
    String ask(String room,String player,String lease,long now){
        if(!retained(room,player,now) || lease==null || lease.isEmpty())return "";
        if(!challenge.isEmpty() && currentLease.equals(lease) && now>=asked && now-asked<ROUND)return "";
        currentLease=lease;asked=now;
        challenge=UUID.randomUUID().toString();
        return challenge;
    }
    boolean awaiting(String room,String player,String lease,String batch,String nonce,long now){
        return retained(room,player,now) && request.equals(batch) && currentLease.equals(lease)
                && !nonce.isEmpty() && nonce.equals(challenge) && now>=asked && now-asked<ROUND;
    }
    boolean confirm(String room,String player,String lease,String batch,String nonce,long now){
        if(!awaiting(room,player,lease,batch,nonce,now))return false;
        parked=false;recovered=true;writing=true;challenge="";
        coop.presence.Flight.log("SAVE","RETAINED_CONFIRM","WRITE","OK","ROUTE_MATCH",request,"",player,"","elapsedMs",now-asked);
        return true;
    }
    void verifyRecovered(String applied,CoopGuestSnapshot image){
        if(!recovered)return;
        if(!world.equals(applied)) {
            coop.util.CoopLog.warn(getClass(),"Coop cut RECHECK_WORLD request="+request+" before="+world+" after="+applied);
            coop.presence.Flight.log("SAVE","RECHECK_WORLD","CHECK","HOLD","DIFFERENT",request,"","","");
        throw new IllegalStateException("重连后世界事件与保存切点不同，请重新同步后另存 "+request);
        }
        if(!state.equals(state(image))) {
            if(!domains.isEmpty()){
                var current=describe(image);var changed=new TreeSet<>(domains.keySet());changed.addAll(current.keySet());
                changed.removeIf(k->Objects.equals(current.get(k),domains.get(k)));
                coop.util.CoopLog.warn(getClass(),"Coop cut RECHECK_ASSETS request="+request+" changed="+changed.stream().limit(20).toList());
            }
            coop.presence.Flight.log("SAVE","RECHECK_ASSETS","CHECK","HOLD","DIFFERENT",request,"","","");
        throw new IllegalStateException("重连后舰队或个人记录与保存切点不同，请重新同步后另存 "+request);
        }
    }
    void finish(){
        coop.presence.Flight.log("SAVE","GUEST_COMPLETE","BEFORE","INFO","NO_DISK_INFERENCE",request,"","","","writing",writing,"parked",parked);
        if(!request.isEmpty() && completed.add(request) && completed.size()>256)
            completed.remove(completed.iterator().next());
        clear();
    }
    String request() {return request;}
    String binding(){return binding;}
    boolean active(){return !parked && !request.isEmpty();}
    boolean writing(){return writing;}
    static String fingerprint(CoopGuestSnapshot image) {
        if(image==null)return "";
        var cargo=image.getCargo().stream().map(s->json(List.of(s.getType(),s.getId(),
                Double.toHexString(s.getQuantity())))).sorted().toList();
        var ships=image.getShips().stream().map(CoopGuestSnapshot.Ship::getFleetMemberId).sorted().toList();
        return sha256Text(json(List.of(image.getCampaignId(),image.getPlayerId(),
                Double.toHexString(image.getCredits()),cargo,ships)));
    }
    boolean newer(String room,long serial) {
        return !writing && serial>0 && (!session.equals(room) || serial>sequence);
    }
    boolean canPrepare(String room,String batch,long serial) {
        return !batch.isEmpty() && newer(room,serial) && (!session.equals(room)
                || !done(batch) && (!parked || !request.equals(batch)));
    }
    boolean start(String room,String batch,String key,long serial,long now,CoopGuestSnapshot image){
        if (writing || batch.isEmpty() || key.isEmpty() || serial<=0) return false;
        if (!session.equals(room)) reset();
        if (binding.equals(key) && active()) {
            if (!request.equals(batch)) return false;
            // An older abort cannot cancel an accepted retry. Do not renew opened.
            sequence=Math.max(sequence,serial);
        coop.presence.Flight.log("SAVE","GUEST_RETRY","READ","INFO","ORIGINAL_LIMIT",request,"","","","seq",serial,"ageMs",now-opened);
            return true;
        }
        if (!canPrepare(room,batch,serial)) return false;
        clear();
        session=room; request=batch; binding=key; opened=now; sequence=serial;
        expected=fingerprint(image);
        coop.presence.Flight.log("SAVE","GUEST_HOLD","START","OK","CUT_ACTIVE",batch,"","","","seq",sequence,"limitMs",LIMIT,"timeMs",now,"assets",coop.presence.Flight.hash("assets",expected));
        return true;
    }
    boolean hold(String room,String player,String lease,long now){
        if(!active())return false;
        if (!session.equals(room) || lease==null || now<opened
                || (recovered ? !currentLease.equals(lease) || !originalPlayer.equals(player)
                              : !CoopSaveExchange.binding(request,player,lease).equals(binding))) {
            // A reconnect can finish between two pumps. Keep only a read-only
            // attestation, never the old writing right. The new peer must answer
            // a fresh challenge for this same host publication and asset image.
            if (!writing && session.equals(room) && originalPlayer.equals(player)
                    && !player.isEmpty() && !state.isEmpty() && !world.isEmpty() && now>=opened) park();
            else if (writing) finish();
            else clear();
            return false;
        }
        if (!writing && now-opened>=LIMIT){coop.presence.Flight.log("SAVE","GUEST_HELD","CHECK","HOLD","ELAPSED",request,"",player,"","ageMs",now-opened);park();return false;}
        return true;
    }
    boolean commit(String room,String batch) {
        if (!active() || writing || !session.equals(room) || !request.equals(batch)) return false;
        writing=true;coop.presence.Flight.log("SAVE","GUEST_ACCEPT","START","OK","WRITE_PENDING",batch,"","","");return true;
    }
    void verify(CoopGuestSnapshot current) {
        if (writing && !expected.isEmpty() && !expected.equals(fingerprint(current)))
            throw new IllegalStateException("个人资产在共同保存切点后发生变化，保留上代，待重新同步 "+request);
    }
    void cancel(String key,long serial) {
        coop.presence.Flight.log("SAVE","GUEST_CANCEL","CHECK","INFO","CHECK_ONLY",request,"","","","parked",parked,"writing",writing,"same",binding.equals(key),"newer",serial>sequence);
        if ((active() || parked) && !writing && binding.equals(key) && serial>sequence) {
            coop.presence.Flight.log("SAVE","GUEST_RELEASE","WRITE","OK","MATCHING_CANCEL",request,"","","","seq",serial);
        sequence=serial;clear();
        }
    }
    void clear(){
        if(!request.isEmpty())coop.presence.Flight.log("SAVE","GUEST_CLEAR","BEFORE","INFO","CLEAR_NOT_VERDICT",request,"","","","writing",writing,"parked",parked);
        request=binding=expected=world=state=challenge=currentLease=originalPlayer=debrisReceipt="";
        writing=parked=recovered=false; domains=Map.of();
    }
    void reset(){clear();session="";completed.clear();sequence=0;}
}
