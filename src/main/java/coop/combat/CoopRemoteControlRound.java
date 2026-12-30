package coop.combat;

import coop.net.CoopNetService;
import coop.net.CoopMessages;
import coop.net.CoopJson;
import coop.session.CoopSessionState;
import coop.handshake.CoopChecksum;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/**
 * One room, one original encounter. A READY here means a rendered, input-capable
 * campaign desk, never an RC8 scene. No desktop, engine or lease crosses rounds.
 * Only the authority enters native combat.
 */
final class CoopRemoteControlRound {
    // A v1 desk has no explicit deployment confirmation and cannot join this experiment.
    static final String MODE="desktop-2";
    final CoopBattleTransition round;
    final boolean host;
    final Set<String> original;
    final Map<String,Seat> seats=new LinkedHashMap<>();
    final Map<String,Long> dropped=new HashMap<>();
    final int budget;
    final String order;
    boolean dispatched, entered, retired, fault;
    // Local control may end before the authoritative round and its return journal.
    boolean localExpired;
    CoopRemoteDesk desk;
    Object dialog,sector,engine;
    String target;
    CoopRemoteCampaignRelease release;
    boolean awaitingDecision(String player){
        var seat=seats.get(player);
        return !retired && !host && !entered && seat!=null && (seat.ready || localExpired) &&
                round.phase()==CoopBattleTransition.Phase.STARTING;
    }
    long next;
    boolean initialPanelSeen, initialPanelReleased, startAvailable;
    private float lastPanelTime=Float.NaN;
    void sawPanel(float elapsed){
        initialPanelSeen=true;
        lastPanelTime=Float.isFinite(elapsed) ? elapsed : Float.NaN;
    }
    void afterPanel(float elapsed){
        if(initialPanelSeen && startAvailable && Float.isFinite(elapsed)
                && Float.isFinite(lastPanelTime) && elapsed>lastPanelTime)initialPanelReleased=true;
    }
    static final class Seat {
        final String id, snapshot;
        final Map<String,Integer> costs;
        String proof, lease;
        long deskUntil=Long.MAX_VALUE;
        long markerFloor=Long.MIN_VALUE;
        long generation;
        boolean ready, accepted, reopen, deploymentDone, expired;
        long inbound=Long.MIN_VALUE, inputFloor, ackFloor=Long.MIN_VALUE, deploymentFloor=Long.MIN_VALUE;

        boolean advanceDesk(long seq) {
            if (seq<=inbound) return false;
            inbound=seq;
            return true;
        }

        void detached(boolean entered) {
            accepted=false;
            reopen=true;
            deploymentDone=false;
            // The historical READY is required by an already dispatched engine.
            if (entered) ready=false;
        }
        Seat(String id,Map<String,Integer> costs,String snapshot) {
            if(costs==null || costs.isEmpty() || snapshot==null || snapshot.isBlank())
                throw new IllegalArgumentException("no verified owned ships or encounter snapshot");
            this.id=id;this.costs=Map.copyOf(costs);this.snapshot=snapshot;
        }
    }
    CoopRemoteControlRound(CoopBattleTransition r,boolean host,int budget,String order) {
        this.round=r;this.host=host;this.budget=budget;this.order=order;
        this.original=Set.copyOf(r.participantPlayerIds());
        if (original.isEmpty() || original.size()>2 || budget<=0 || order==null || order.isBlank())
            throw new IllegalArgumentException("remote control requires H and one or two pilots");
    }
    boolean owns(CoopBattleTransition current){return !retired && current==round && !round.phase().terminal();}
    boolean bound(CoopBattleTransition current){return host && dispatched && owns(current) && !entered;}
    static String lease(CoopSessionState s,String id,boolean host){
        return host?s.peerRegistry().find(id).map(row->row.peerSessionId()).orElse(""):s.peerSessionId();
    }
    long generation(CoopNetService service,String id){return host?service.peerConnectionGeneration(id):service.connectionGeneration();}
    boolean live(CoopSessionState s,CoopNetService n,Seat p) {
        if(retired || p==null || p.lease==null || !round.sessionId().equals(s.sessionId())
                || !round.isParticipant(p.id) || !p.lease.equals(lease(s,p.id,host)))return false;
        if(!host)return p.id.equals(s.localPlayerId()) && round.authorityPlayerId().equals(s.remotePlayerId())
                && s.remoteControlAgreed(s.remotePlayerId()) && n.isConnected() && p.generation==n.connectionGeneration();
        return s.localPlayerId().equals(round.authorityPlayerId()) && s.remoteControlAgreed(p.id)
                && n.isPeerConnected(p.id) && n.isPeerConnectionProven(p.generation,p.id)
                && n.peerConnectionGeneration(p.id)==p.generation;
    }
    void bind(CoopSessionState s,CoopNetService n,Seat p) {
        String token=lease(s,p.id,host);
        if(token==null||token.isBlank())throw new IllegalStateException("no active remote seat");
        p.markerFloor=Long.MIN_VALUE;p.inbound=Long.MIN_VALUE;p.ackFloor=Long.MIN_VALUE;
        p.reopen=false;p.deploymentDone=false;p.inputFloor=0;p.deploymentFloor=Long.MIN_VALUE;
        p.lease=token;p.generation=generation(n,p.id);p.ready=false;p.accepted=false;
        // The link credential itself is never transmitted in a receipt.
        p.proof=proofFor(p,token);
        seats.put(p.id,p);
    }
    private String proofFor(Seat p,String token){
        return CoopChecksum.sha256Text(json(List.of(MODE,round.sessionId(),round.transitionId(),round.battleId(),
                round.authorityPlayerId(),order,p.id,token,p.snapshot,Integer.toString(budget),new TreeMap<>(p.costs))));
    }
    // A lobby reconnect alone does not restore an expired pilot. A late ACTIVE_ACK
    // can race grace expiry on an otherwise healthy link. Only close this overlay.
    void repeatExpiry(CoopSessionState s,CoopNetService n,Seat p,long now) {
        if(!host || !entered || retired || !p.expired || round.isParticipant(p.id)
                || round.phase()!=CoopBattleTransition.Phase.ACTIVE || !original.contains(p.id)
                || !round.sessionId().equals(s.sessionId()) || !s.localPlayerId().equals(round.authorityPlayerId())
                || !s.remoteControlAgreed(p.id) || !n.isPeerConnected(p.id))return;
        long g=generation(n,p.id);
        String token=lease(s,p.id,true);
        if(token==null || token.isBlank() || !n.isPeerConnectionProven(g,p.id))return;
        var body=json(Map.of("mode",MODE,"battle",round.battleId(),"transition",round.transitionId(),
                "seat",p.id,"order",order,"budget",Integer.toString(budget),"proof",proofFor(p,token),
                "action","SEAT_EXPIRED","data",""));
        n.sendToConnection(g,p.id,CoopMessages.remoteControl(round.sessionId(),n.nextSeq(),now,body));
    }
    boolean expirePresentation(CoopSessionState s,CoopNetService n,Seat p,Map<String,Object> f) {
        if(host || retired || localExpired || p==null || !p.id.equals(s.localPlayerId())
                || !round.sessionId().equals(s.sessionId()) || !round.authorityPlayerId().equals(s.remotePlayerId())
                || !s.remoteControlAgreed(s.remotePlayerId()) || !n.isConnected()
                || !addresses(f,p.id) || !"SEAT_EXPIRED".equals(f.get("action"))
                || round.phase()!=CoopBattleTransition.Phase.ACTIVE && round.phase()!=CoopBattleTransition.Phase.STARTING)
            return false;
        String token=lease(s,p.id,false);
        if(token==null || token.isBlank() || !proofFor(p,token).equals(f.get("proof")))return false;
        p.accepted=false;
        localExpired=true;
        return true;
    }
    boolean complete(CoopSessionState s,CoopNetService n) {
        if (!host || retired || fault || !original.equals(round.participantPlayerIds()) || !original.equals(seats.keySet())) return false;
        for(var p:seats.values()) if (!p.ready || !live(s,n,p))return false;
        return true;
    }
    boolean addresses(Map<String,Object> f,String seat) {
        return MODE.equals(f.get("mode")) && round.battleId().equals(f.get("battle"))
                && round.transitionId().equals(f.get("transition")) && seat.equals(f.get("seat"))
                && order.equals(f.get("order")) && Integer.toString(budget).equals(f.get("budget"));
    }
    boolean send(CoopSessionState s,CoopNetService n,Seat p,String action,String data,long now) {
        if(!live(s,n,p))return false;
        var body=json(Map.of("mode",MODE,"battle",round.battleId(),"transition",round.transitionId(),
                "seat",p.id,"order",order,"budget",Integer.toString(budget),"proof",p.proof,"action",action,"data",data));
        var m=CoopMessages.remoteControl(round.sessionId(),n.nextSeq(),now,body);
        return host?n.sendToConnection(p.generation,p.id,m):n.sendToPeerIfConnected(round.authorityPlayerId(),m);
    }
    static Map<String,Object> body(CoopMessages.Message m){
        return CoopJson.parseObject(CoopMessages.parseRemoteControl(m));
    }
    // Expiry revokes this local presentation only. The canonical outcome is H's.
    void detach() {
        if(desk!=null){desk.close();desk=null;}
    }
}
