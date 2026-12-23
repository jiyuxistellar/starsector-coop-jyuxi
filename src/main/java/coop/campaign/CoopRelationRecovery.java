package coop.campaign;

import com.fs.starfarer.api.campaign.*;
import coop.handshake.CoopChecksum;
import coop.net.*;
import coop.session.CoopSessionState;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Campaign-thread anti-entropy for the room's non-player diplomatic standings.
 * Sender-wide TCP numbers include unrelated domains and cannot prove a contiguous history. */
final class CoopRelationRecovery {
    private static final String SCOPE="diplomacySync";
    private static final int HISTORY=64;
    private record Change(String a,String b,float value) {
        List<String> fields(){return List.of(a,b,Float.toString(value));}
        String key(){return CoopFactionRelations.pairKey(a,b);}
    }
    private final Map<String,Change> image=new TreeMap<>();
    private final Deque<Change> recent=new ArrayDeque<>();
    private final Map<String,Long> replied=new HashMap<>();
    private String generation=UUID.randomUUID().toString(), seen="", nonce="", connection="";
    private long revision,applied,nextPoll;
    private boolean needImage=true;
    private boolean importedSites;
    private long lastSites=-1,nextCheck;
    /** Only repair drift against an image already received from this lease and
     * confirmed again by this cut. Never advance a term, a sequence or a cursor here. */
    int checkCut(String expected,String cursor,String lease,SectorAPI sector,
            CoopCampaignReplicator.ReplayGuard guard,CoopFactionRelations ledger){
        if(needImage || seen.isEmpty() || connection.isBlank() || !connection.equals(lease)
                || !cursor.equals(seen+"/"+applied) || expected.length()!=64 || guard.isReplaying())return 0;
        var ids=new TreeSet<String>();
        for(var f:sector.getAllFactions())if(!ids.add(f.getId()))return 0;
        ids.remove(sector.getPlayerFaction().getId());
        var ties=new ArrayList<Object>();
        var actions=new ArrayList<Change>();
        for(String a:ids)for(String b:ids.tailSet(a,false)){
            var c=image.get(CoopFactionRelations.pairKey(a,b));
            if(c==null || !ledger.isKnown(a,b) || ledger.relationship(a,b)!=c.value())return 0;
            ties.add(List.of(a,b,Float.toHexString(c.value()==0f?0f:c.value())));
            var faction=sector.getFaction(a);
            if(faction==null||!CoopFactionRelations.validStanding(faction.getRelationship(b)))return 0;
            if(faction.getRelationship(b)!=c.value())actions.add(new Change(a,b,c.value()));
        }
        if(actions.isEmpty()||image.size()!=ties.size()||!expected.equals(CoopChecksum.sha256Text(json(ties))))return 0;
        guard.begin();
        try {
            for(var c:actions)sector.getFaction(c.a).setRelationship(c.b,c.value);
            for(var c:image.values())if(sector.getFaction(c.a).getRelationship(c.b)!=c.value)
                throw new IllegalStateException("外交切点回读不一致 "+c.key());
            coop.util.CoopLog.info(getClass(),"Coop diplomacy cut readback cursor="+cursor+" repaired="+actions.size());
            return actions.size();
        }catch(RuntimeException|LinkageError e){needImage=true;nextPoll=0;nonce="";throw e;}
        finally{guard.end();}
    }

    // A request's transport sequence says nothing about successful application.
    boolean appliedOn(String lease) {
        return !needImage && !seen.isEmpty() && !connection.isBlank() && connection.equals(lease);
    }
    String confirmedCut(boolean host,String lease) {
        if (host) return generation+"/"+revision;
        if (!appliedOn(lease))
            throw new IllegalStateException("本轮外交快照尚未应用");
        return seen+"/"+applied;
    }

    int applyCutSites(long seq,String cursor,String lease,SectorAPI sector,List<?> rows,
                      CoopCampaignReplicator.ReplayGuard guard,CoopWorldChangeWatcher observer) {
        if(rows.isEmpty() || seq<=lastSites || needImage || !importedSites
                || !confirmedCut(false,lease).equals(cursor))return 0;
        var index=coop.seed.CoopWorldIdentityRegistry.currentOrNull(sector);
        if(index==null)return 0;
        guard.begin();
        try {
            int changed=CoopSiteBaseline.applyCommissions(sector,index,rows,observer);
            lastSites=seq;
            return changed;
        } finally { guard.end(); }
    }
    void clear() {
        image.clear(); recent.clear(); replied.clear(); importedSites=false;
        generation=UUID.randomUUID().toString();
        seen=nonce=connection="";
        lastSites=-1;revision=applied=nextPoll=nextCheck=0;
        needImage=true;
    }
    static boolean tagged(CoopMessages.Message msg) { return CoopMessages.payload(msg).raw().containsKey(SCOPE); }

    // Called from the same economy pass as the native standing detector.
    CoopMessages.Message record(String a,String b,float value,boolean broadcast,String room,long seq,long now) {
        var item=new Change(a,b,value);
        if (!CoopFactionRelations.validStanding(value)) throw new IllegalArgumentException("invalid diplomatic value");
        image.put(item.key(),item);
        if (!broadcast) return null;
        if (recent.size()>=HISTORY) recent.removeFirst();
        recent.addLast(item);
        revision++;
        return packet(room,seq,now,Map.of(SCOPE,"LIVE","term",generation,"start",revision-1,"end",revision,
                "rows",List.of(item.fields()),"factionA",a,"factionB",b,"resultingValue",Float.toString(value)));
    }

    private static CoopMessages.Message packet(String room,long seq,long now,Map<String,Object> body) {
        var payload=new LinkedHashMap<>(body);
        String hash=CoopChecksum.sha256Text(json(List.of(room,body)));
        payload.put("proof",hash);
        String wire=json(payload);
        if (wire.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>440000)
            throw new IllegalStateException("diplomatic snapshot too large");
        return new CoopMessages.Message(CoopMessages.Type.FACTION_REL_DELTA,room,seq,now,wire);
    }
    private static boolean verified(CoopMessages.Message msg) {
        var data=new LinkedHashMap<>(CoopMessages.payload(msg).raw());
        var proof=data.remove("proof");
        return CoopChecksum.sha256Text(json(List.of(msg.sessionId(),data))).equals(proof);
    }
    void poll(CoopMessageTransport net,CoopSessionState room,long now) {
        String lease=room.peerSessionId();
        if (lease==null || lease.isBlank() || !net.isConnected()) return;
        if (!connection.equals(lease)) { nonce=""; nextPoll=0; connection=lease; needImage=true; lastSites=-1; }
        if(now<nextPoll && (needImage||now<nextCheck||!nonce.isEmpty()))return;
        nextCheck=now+1000;
        // Native D diplomacy can change one guest pair without a new host revision.
        // Request the verified full image on drift, never infer agreement from a matching cursor.
        var sector=com.fs.starfarer.api.Global.getSector();
        if(!needImage && sector!=null)for(var entry:image.values()){
            var faction=sector.getFaction(entry.a);
            if(faction==null || faction.getRelationship(entry.b)!=entry.value){
                needImage=true;
                coop.util.CoopLog.info(getClass(),"Coop diplomacy repair pair="+entry.key()+" term="+seen+" after="+applied
                        +" expected="+Float.toHexString(entry.value)+" observed="+(faction==null?"missing":Float.toHexString(faction.getRelationship(entry.b))));
                break;
            }
        }
        if(!needImage && now<nextPoll)return;
        nonce=UUID.randomUUID().toString();
        nextPoll=now+4000;
        net.send(packet(room.sessionId(),net.nextSeq(),now,Map.of(SCOPE,"ASK","lease",lease,"nonce",nonce,
                "after",applied,"term",needImage?"":seen)));
    }
    void reply(CoopMessages.Message msg,CoopMessageTransport net,CoopSessionState room,long now) {
        var p=CoopMessages.payload(msg);
        String guest=msg.senderId();
        var peer=guest==null?null:room.peerRegistry().find(guest).orElse(null);
        if (peer==null || !room.sessionId().equals(msg.sessionId()) || !net.isPeerConnected(guest)
                || !peer.handshakeValidated() || !peer.seedLocked() || !"ASK".equals(p.requiredString(SCOPE))
                || !Objects.equals(peer.peerSessionId(),p.requiredString("lease"))
                || !verified(msg) || p.requiredString("nonce").length()!=36) return;
        if (now<replied.getOrDefault(guest,0L)) return;
        replied.put(guest,now+250);
        long after=p.requiredLong("after");
        boolean snapshot=!generation.equals(p.optionalString("term","")) || after>revision || after<revision-recent.size();
        var batch=snapshot?image.values().stream():recent.stream().skip(recent.size()-(revision-after));
        var rows=batch.map(Change::fields).toList();
        Map<String,Object> response=new LinkedHashMap<>(Map.of(
                SCOPE,snapshot?"IMAGE":"PATCH","lease",peer.peerSessionId(),"nonce",p.requiredString("nonce"),
                "term",generation,"start",snapshot?0L:after,"end",revision,"rows",rows));
        var sector=com.fs.starfarer.api.Global.getSector();
        var index=coop.seed.CoopWorldIdentityRegistry.currentOrNull(sector);
        if(index!=null){
            var sites=CoopSiteBaseline.image(sector,index);
            if(!sites.isEmpty() && json(sites).length()+json(response).length()<330000)response.put("sites",sites);
        }
        net.sendToPeerIfConnected(guest,packet(room.sessionId(),net.nextSeq(),now,response));
    }
    void receive(CoopMessages.Message msg,CoopSessionState room,SectorAPI sector,
                 CoopCampaignReplicator.ReplayGuard guard,CoopFactionRelations ledger,long now,CoopWorldChangeWatcher observer) {
        if (sector==null || !room.sessionId().equals(msg.sessionId()) || !room.remotePlayerId().equals(msg.senderId())
                || !verified(msg)) return;
        var p=CoopMessages.payload(msg);
        String mode=p.requiredString(SCOPE),term=p.requiredString("term");
        boolean live="LIVE".equals(mode),snapshot="IMAGE".equals(mode);
        if (!live && (!snapshot && !"PATCH".equals(mode) || nonce.isEmpty()
                || !nonce.equals(p.requiredString("nonce")) || !room.peerSessionId().equals(p.requiredString("lease")))) return;
        long start=p.requiredLong("start"),end=p.requiredLong("end");
        if (start<0 || end<start || term.isBlank()) return;
        if (term.equals(seen) && (end<applied || live && end==applied)) return;
        if (!snapshot && (needImage || !term.equals(seen) || applied!=start)) {
            if (!live || term.equals(seen) && start>applied) nextPoll=0;
            return;
        }
        if (!(p.raw().get("rows") instanceof List<?> rows) || !snapshot && rows.size()!=end-start
                || live && rows.size()!=1 || snapshot && start!=0) return;
        var player=sector.getPlayerFaction();
        if (player==null) return;
        var changes=new LinkedHashMap<String,Change>();
        for (var item:rows) {
            if (!(item instanceof List<?> row) || row.size()!=3) return;
            var c=new Change((String)row.get(0),(String)row.get(1),Float.parseFloat((String)row.get(2)));
            if (!CoopFactionRelations.validStanding(c.value) || c.a.equals(c.b) || c.a.equals(player.getId())
                    || c.b.equals(player.getId()) || sector.getFaction(c.a)==null || sector.getFaction(c.b)==null
                    || snapshot && changes.containsKey(c.key())) return;
            changes.put(c.key(),c); // Within a batch only the last value of a pair has a native effect.
        }
        guard.begin();
        try {
            for (var c:changes.values()) {
                if (!ledger.newerThan(c.a,c.b,msg.seq())) continue;
                var faction=sector.getFaction(c.a);
                if (faction.getRelationship(c.b)!=c.value) faction.setRelationship(c.b,c.value);
                if (faction.getRelationship(c.b)!=c.value)
                    throw new IllegalStateException("diplomatic readback failed");
                ledger.recordResult(c.a,c.b,c.value,msg.seq());
                image.put(c.key(),c);
            }
            if (snapshot) {
                // A later native callback can change an earlier pair during this very image.
                for (var c:changes.values()) {
                    if(sector.getFaction(c.a).getRelationship(c.b)!=c.value)
                        throw new IllegalStateException("diplomatic image changed "+c.key());
                }
                coop.util.CoopLog.info(getClass(),"Coop diplomacy IMAGE readback term="+term
                        +" end="+end+" seq="+msg.seq()+" pairs="+changes.size());
            }
            seen=term; applied=end; needImage=false;
            if (!live) {
                nonce=""; nextPoll=now+8000;
                if(msg.seq()>lastSites && p.raw().get("sites") instanceof List<?> rowsForSites){
                    var index=coop.seed.CoopWorldIdentityRegistry.currentOrNull(sector);
                    int siteChanges=CoopSiteBaseline.apply(sector,index,rowsForSites,observer,snapshot && !importedSites);
                    if(index!=null && !rowsForSites.isEmpty())importedSites=true;
                    lastSites=msg.seq();
                    if(siteChanges>0)coop.util.CoopLog.info(getClass(),"Coop native sites reconciled="+siteChanges+" revision="+end);
                }
            }
        } catch (RuntimeException|LinkageError uncertain) {
            needImage=true; nextPoll=0; nonce="";
            throw uncertain;
        } finally { guard.end(); }
    }
}
